"""Testes unitarios da CLI tools/lab.py e guardas --lab-v2 de tools/replay_phone_shots.py."""
from __future__ import annotations

import json
import struct
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

TOOLS_DIR = Path(__file__).resolve().parent
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

import lab  # noqa: E402
import replay_phone_shots  # noqa: E402


# ---------------------------------------------------------------------------
# Construtores sinteticos de ELF, BundleConfig.pb e AndroidManifest AXML
# ---------------------------------------------------------------------------

def make_synthetic_elf(bits: int, pt_load_aligns: list[int]) -> bytes:
    """Constroi um ELF minimo valido (32-bit ou 64-bit little-endian) com segmentos PT_LOAD."""
    if bits == 64:
        e_phoff = 64
        e_phentsize = 56
        e_phnum = len(pt_load_aligns)
        hdr = bytearray(64)
        hdr[0:4] = b"\x7fELF"
        hdr[4] = 2  # ELF64
        hdr[5] = 1  # little-endian
        hdr[6] = 1  # version
        struct.pack_into("<Q", hdr, 32, e_phoff)
        struct.pack_into("<HH", hdr, 54, e_phentsize, e_phnum)
        phdrs = bytearray()
        for al in pt_load_aligns:
            p = bytearray(56)
            struct.pack_into("<I", p, 0, 1)  # PT_LOAD
            struct.pack_into("<Q", p, 48, al)
            phdrs.extend(p)
        return bytes(hdr + phdrs)
    else:
        e_phoff = 52
        e_phentsize = 32
        e_phnum = len(pt_load_aligns)
        hdr = bytearray(52)
        hdr[0:4] = b"\x7fELF"
        hdr[4] = 1  # ELF32
        hdr[5] = 1  # little-endian
        hdr[6] = 1
        struct.pack_into("<I", hdr, 28, e_phoff)
        struct.pack_into("<HH", hdr, 42, e_phentsize, e_phnum)
        phdrs = bytearray()
        for al in pt_load_aligns:
            p = bytearray(32)
            struct.pack_into("<I", p, 0, 1)  # PT_LOAD
            struct.pack_into("<I", p, 28, al)
            phdrs.extend(p)
        return bytes(hdr + phdrs)


def _pb_varint(val: int) -> bytes:
    out = bytearray()
    while True:
        b = val & 0x7F
        val >>= 7
        if val:
            out.append(b | 0x80)
        else:
            out.append(b)
            break
    return bytes(out)


def _pb_ld(field_num: int, payload: bytes) -> bytes:
    return _pb_varint((field_num << 3) | 2) + _pb_varint(len(payload)) + payload


def _pb_v(field_num: int, val: int) -> bytes:
    return _pb_varint((field_num << 3) | 0) + _pb_varint(val)


def make_synthetic_bundle_config_pb(enabled: bool, alignment_enum: int) -> bytes:
    uncomp = _pb_v(1, 1 if enabled else 0) + _pb_v(2, alignment_enum)
    opts = _pb_ld(2, uncomp)
    return _pb_ld(2, opts)


def make_synthetic_proto_manifest(version_name: str, version_code: int, include_live_sim: bool = False) -> bytes:
    attrs = [
        _pb_ld(2, b"versionName") + _pb_ld(3, version_name.encode("utf-8")),
        _pb_ld(2, b"versionCode") + _pb_ld(3, str(version_code).encode("utf-8")),
    ]
    children = []
    if include_live_sim:
        act_attr = _pb_ld(2, b"name") + _pb_ld(3, b"com.ligeirinho.filtrocorridas.sim.LiveSimulatorActivity")
        act_elem = _pb_ld(3, b"activity") + _pb_ld(4, act_attr)
        children.append(_pb_ld(5, _pb_ld(1, act_elem)))
    manifest_elem = _pb_ld(3, b"manifest") + b"".join(_pb_ld(4, a) for a in attrs) + b"".join(children)
    return _pb_ld(1, manifest_elem)


def make_synthetic_axml_manifest(version_name: str, version_code: int, include_live_sim: bool = False) -> bytes:
    strings = ["manifest", "versionCode", "versionName", version_name]
    if include_live_sim:
        strings.append("com.ligeirinho.filtrocorridas.sim.LiveSimulatorActivity")
    # UTF-8 string pool
    encoded = bytearray()
    offsets = []
    for s in strings:
        offsets.append(len(encoded))
        b = s.encode("utf-8")
        encoded.append(len(s))
        encoded.append(len(b))
        encoded.extend(b)
        encoded.append(0)
    while len(encoded) % 4 != 0:
        encoded.append(0)
    strings_start = 28 + 4 * len(strings)
    sp_size = strings_start + len(encoded)
    sp = bytearray()
    sp.extend(struct.pack("<HHI", 0x0001, 28, sp_size))
    sp.extend(struct.pack("<IIIII", len(strings), 0, 1 << 8, strings_start, 0))
    for o in offsets:
        sp.extend(struct.pack("<I", o))
    sp.extend(encoded)

    # Start element <manifest versionCode=... versionName=...>
    # 2 attrs * 20 bytes = 40 bytes
    se_size = 36 + 40
    se = bytearray()
    se.extend(struct.pack("<HHI", 0x0102, 16, se_size))
    se.extend(struct.pack("<II", 1, 0xFFFFFFFF))  # lineNumber, comment
    se.extend(struct.pack("<II", 0xFFFFFFFF, 0))  # ns, name="manifest"
    se.extend(struct.pack("<HHHHHH", 20, 20, 2, 0, 0, 0))
    # attr 0: versionCode (type 0x10 = int_dec)
    se.extend(struct.pack("<IIIHBBI", 0xFFFFFFFF, 1, 0xFFFFFFFF, 8, 0, 0x10, version_code))
    # attr 1: versionName (type 0x03 = string)
    se.extend(struct.pack("<IIIHBBI", 0xFFFFFFFF, 2, 3, 8, 0, 0x03, 3))

    total = 8 + len(sp) + len(se)
    return struct.pack("<HHI", 0x0003, 8, total) + bytes(sp) + bytes(se)


def write_aligned_apk(apk_path: Path, axml: bytes, so_map: dict[str, bytes]) -> None:
    """Grava APK sintetico com entradas .so nao-comprimidas alinhadas em 16 KB."""
    with zipfile.ZipFile(apk_path, "w") as zf:
        zf.writestr("AndroidManifest.xml", axml, compress_type=zipfile.ZIP_DEFLATED)
        for name, data in so_map.items():
            # Calcula padding de extra field para alinhar data_offset % 16384 == 0
            cur_pos = zf.fp.tell()
            base_hdr = 30 + len(name.encode("utf-8"))
            rem = (cur_pos + base_hdr) % 16384
            pad = (16384 - rem) % 16384
            zi = zipfile.ZipInfo(name)
            zi.compress_type = zipfile.ZIP_STORED
            if pad:
                zi.extra = b"\x00" * pad
            zf.writestr(zi, data)


# ---------------------------------------------------------------------------
# Testes
# ---------------------------------------------------------------------------

class LabVerifyTests(unittest.TestCase):

    def test_verify_golden_moto_fixture_file(self):
        golden = TOOLS_DIR.parent / "app" / "src" / "test" / "resources" / "lab" / "moto_minimo.jsonl"
        self.assertTrue(golden.is_file(), f"Golden fixture ausente: {golden}")
        recs = lab.load_records(golden)
        res = lab.verify_records(recs)
        self.assertTrue(res["ok"], f"Erros no moto_minimo.jsonl: {res['errors']}")
        self.assertGreaterEqual(res["count"], 6)
        self.assertIn("uber_moto", res["platforms"])
        self.assertIn("99_moto", res["platforms"])

    def test_verify_rejects_bad_rect_missing_fields_and_duplicates(self):
        bad = [
            {
                "id": "dup",
                "platform": "ifood_beta",
                "screenClass": "offer",
                "screenWidth": 1080,
                "screenHeight": 2400,
                "ocrLines": [{"text": "R$ 10,00", "rect": [500, 100, 200, 150]}],  # left >= right
                "expected": {"isRideOffer": True},
            },
            {
                "id": "dup",
                "platform": "",
                "screenClass": "invalid_class",
                "ocrLines": [{"text": "X", "rect": [1, 2, 3]}],  # 3 lados apenas
                "expected": {},
            },
        ]
        res = lab.verify_records(bad)
        self.assertFalse(res["ok"])
        joined = "\n".join(res["errors"])
        self.assertIn("rect' invalido", joined)
        self.assertIn("duplicado", joined)
        self.assertIn("screenClass", joined)
        self.assertIn("4 lados", joined)
        self.assertIn("isRideOffer", joined)


class LabDiffTests(unittest.TestCase):

    def test_diff_passes_within_tolerances_and_exact_cents(self):
        oracle = [
            {
                "id": "m1",
                "platform": "99_moto",
                "expected": {
                    "isRideOffer": True,
                    "appSource": "99",
                    "priceCents": 1240,
                    "totalMeters": 8000,
                    "durationSeconds": 1080,
                },
            },
            {
                "id": "m2",
                "platform": "uber_moto",
                "expected": {"isRideOffer": False},
            },
        ]
        actual = [
            {
                "id": "m1",
                "appSource": "99",
                "isRideOffer": True,
                "priceCents": 1240,  # exato
                "totalMeters": 8100,  # +100 m (dentro do limite +-100 m)
                "durationSeconds": 1020,  # -60 s (dentro do limite +-60 s)
            },
            {
                "id": "m2",
                "isRideOffer": False,
            },
        ]
        res = lab.diff_records(oracle, actual, strict=True)
        self.assertTrue(res["ok"], res)
        self.assertEqual(res["fp"], 0)
        self.assertEqual(res["fn"], 0)
        self.assertEqual(res["motoRegressions"], 0)
        self.assertEqual(res["motoGate"], "0/2")
        self.assertEqual(res["priceExactCentsOk"], 1)
        self.assertEqual(res["distanceWithin100mOk"], 1)
        self.assertEqual(res["durationWithin60sOk"], 1)

    def test_diff_fails_moto_gate_on_1_cent_or_101m_or_61s_or_fp(self):
        oracle = [
            {
                "id": "m1",
                "platform": "uber_moto",
                "expected": {"isRideOffer": True, "priceCents": 1450, "totalMeters": 8000, "durationSeconds": 960},
            },
            {
                "id": "m2",
                "platform": "99_moto",
                "expected": {"isRideOffer": False},
            },
        ]
        actual = [
            {
                "id": "m1",
                "isRideOffer": True,
                "priceCents": 1451,  # 1 centavo errado -> FAIL
                "totalMeters": 8101,  # 101 m -> FAIL
                "durationSeconds": 1021,  # 61 s -> FAIL
            },
            {
                "id": "m2",
                "isRideOffer": True,  # FP -> FAIL
            },
        ]
        res = lab.diff_records(oracle, actual)
        self.assertFalse(res["ok"])
        self.assertFalse(res["motoGatePassed"])
        self.assertEqual(res["motoRegressions"], 2)
        self.assertEqual(res["fp"], 1)
        self.assertEqual(res["priceMismatches"], 1)
        self.assertEqual(res["distanceMismatches"], 1)
        self.assertEqual(res["durationMismatches"], 1)

    def test_empty_duplicate_error_and_changed_decision_never_pass_moto(self):
        base = {"id": "x", "platform": "uber_moto", "isRideOffer": True, "decision": "ACCEPT"}
        self.assertFalse(lab.diff_records([], [], strict=True)["ok"])
        for actual in ([base, base], [dict(base, decision="REJECT")], [dict(base, error="timeout")]):
            self.assertFalse(lab.diff_records([base], actual, strict=True)["ok"])
        self.assertFalse(lab.diff_records([dict(base, isRideOffer=False)],
                         [dict(base, isRideOffer=False, error="ocr_failed")])["ok"])

    def test_diff_detects_multicard_cross_mix(self):
        oracle = [
            {
                "id": "indrive_1",
                "platform": "indrive_beta",
                "expected": {
                    "isRideOffer": True,
                    "cards": [
                        {"priceCents": 1500, "totalMeters": 4000},
                        {"priceCents": 2200, "totalMeters": 7500},
                    ],
                },
            }
        ]
        actual_mixed = [
            {
                "id": "indrive_1",
                "isRideOffer": True,
                "cards": [
                    {"priceCents": 1500, "totalMeters": 7500},  # misturou distancia do card 2!
                    {"priceCents": 2200, "totalMeters": 4000},
                ],
            }
        ]
        res = lab.diff_records(oracle, actual_mixed)
        self.assertFalse(res["ok"])
        self.assertEqual(res["cardMixErrors"], 1)


class LabCheckApkTests(unittest.TestCase):

    def test_check_apk_valid_release_64bit_16k_and_32bit_4k(self):
        with tempfile.TemporaryDirectory() as td:
            apk = Path(td) / "app-play-release.apk"
            axml = make_synthetic_axml_manifest("3.55", 77, include_live_sim=False)
            write_aligned_apk(
                apk,
                axml,
                {
                    "lib/arm64-v8a/libvosk.so": make_synthetic_elf(64, [16384, 16384]),
                    "lib/x86_64/libvosk.so": make_synthetic_elf(64, [16384]),
                    "lib/armeabi-v7a/libvosk.so": make_synthetic_elf(32, [4096]),
                    "lib/x86/libvosk.so": make_synthetic_elf(32, [4096]),
                },
            )
            res = lab.check_apk_artifact(apk, expect_release=True, use_external_tools=False)
            self.assertTrue(res["ok"], res)
            self.assertEqual(res["versionName"], "3.55")
            self.assertEqual(res["versionCode"], 77)
            self.assertFalse(res["hasLiveSimulatorActivity"])
            self.assertEqual(res["elfCount"], 4)

    def test_check_apk_fails_on_64bit_4k_elf_and_live_simulator_in_release(self):
        with tempfile.TemporaryDirectory() as td:
            apk = Path(td) / "app-sideload-release.apk"
            axml = make_synthetic_axml_manifest("3.56", 78, include_live_sim=True)
            write_aligned_apk(
                apk,
                axml,
                {
                    "lib/arm64-v8a/libbad.so": make_synthetic_elf(64, [4096]),
                    "lib/armeabi-v7a/libbad32.so": make_synthetic_elf(32, [1024]),
                },
            )
            res = lab.check_apk_artifact(apk, expect_release=True, use_external_tools=False)
            self.assertFalse(res["ok"])
            joined = "\n".join(res["errors"])
            self.assertIn("LiveSimulatorActivity", joined)
            self.assertIn("== 16384", joined)
            self.assertIn(">= 4096", joined)

    def test_check_aab_validates_bundle_config_16k_and_manifest(self):
        with tempfile.TemporaryDirectory() as td:
            aab_ok = Path(td) / "app-play-release.aab"
            with zipfile.ZipFile(aab_ok, "w") as zf:
                zf.writestr("BundleConfig.pb", make_synthetic_bundle_config_pb(True, 2))
                zf.writestr("base/manifest/AndroidManifest.xml", make_synthetic_proto_manifest("3.55", 77, False))
                zf.writestr("base/lib/arm64-v8a/libvosk.so", make_synthetic_elf(64, [16384]))
                zf.writestr("base/lib/armeabi-v7a/libvosk.so", make_synthetic_elf(32, [4096]))
            res_ok = lab.check_apk_artifact(aab_ok, expect_release=True, use_external_tools=False)
            self.assertTrue(res_ok["ok"], res_ok)
            self.assertEqual(res_ok["versionName"], "3.55")
            self.assertEqual(res_ok["versionCode"], 77)
            self.assertTrue(res_ok["bundleConfig"]["is16k"])

            aab_bad = Path(td) / "app-play-release-bad.aab"
            with zipfile.ZipFile(aab_bad, "w") as zf:
                zf.writestr("BundleConfig.pb", make_synthetic_bundle_config_pb(True, 1))  # 4K apenas!
                zf.writestr("base/manifest/AndroidManifest.xml", make_synthetic_proto_manifest("3.55", 77, True))
                zf.writestr("base/lib/arm64-v8a/libvosk.so", make_synthetic_elf(64, [16384]))
            res_bad = lab.check_apk_artifact(aab_bad, expect_release=True, use_external_tools=False)
            self.assertFalse(res_bad["ok"])
            joined = "\n".join(res_bad["errors"])
            self.assertIn("PAGE_ALIGNMENT_16K", joined)
            self.assertIn("LiveSimulatorActivity", joined)


class ReplayLabV2SafetyTests(unittest.TestCase):

    def test_lab_v2_refuses_missing_or_physical_serial_and_missing_dir(self):
        with self.assertRaises(ValueError):
            replay_phone_shots.validate_lab_v2_args(None, "shots")
        with self.assertRaises(ValueError):
            replay_phone_shots.validate_lab_v2_args("ZY22G86PHYS", "shots")
        with self.assertRaises(ValueError):
            replay_phone_shots.validate_lab_v2_args("emulator-5554", None)
        serial, d = replay_phone_shots.validate_lab_v2_args("emulator-5554", "shots")
        self.assertEqual(serial, "emulator-5554")
        self.assertEqual(d, Path("shots"))

    def test_lab_v2_never_runs_forbidden_adb_commands_and_invokes_sim_lab_v2(self):
        recorded: list[tuple[str, tuple[str, ...]]] = []

        class FakeProc:
            def __init__(self, rc: int = 0, stdout: str = ""):
                self.returncode = rc
                self.stdout = stdout
                self.stderr = ""

        def fake_adb(serial, *args, check=True, binary=False):
            recorded.append((serial, args))
            joined = " ".join(args)
            if "ready.json" in joined:
                return FakeProc(0, json.dumps({"ready": True, "mode": "lab_v2"}))
            if "lab_v2_done.json" in joined:
                return FakeProc(0, json.dumps({"done": True, "mode": "lab_v2", "total": 1, "offers": 1, "errors": 0}))
            return FakeProc(0, "")

        with tempfile.TemporaryDirectory() as td:
            shots = Path(td) / "shots"
            shots.mkdir()
            (shots / "frame1.png").write_bytes(b"\x89PNG\r\n\x1a\nfakepng")
            out_dir = Path(td) / "out"

            summary = replay_phone_shots.run_lab_v2(
                serial="emulator-5554",
                shots_dir=shots,
                work_dir=out_dir,
                install_apk=True,
                adb_fn=fake_adb,
            )
            self.assertTrue(summary["done"])
            self.assertEqual(summary["mode"], "lab_v2")

        all_cmds = [" ".join(a) for _, a in recorded]
        self.assertTrue(all(s == "emulator-5554" for s, _ in recorded))
        for cmd in all_cmds:
            self.assertNotIn(" -g ", f" {cmd} ")
            self.assertNotIn("appops", cmd)
            self.assertNotIn("settings put", cmd)
            self.assertNotIn("rm -rf", cmd)
            self.assertNotIn("/ride_shots", cmd)
        self.assertTrue(any("SIM_LAB_V2" in c for c in all_cmds), f"SIM_LAB_V2 nao disparado: {all_cmds}")
        self.assertTrue(any("--ez lab_v2 true" in c for c in all_cmds), f"lab_v2 extra ausente: {all_cmds}")


if __name__ == "__main__":
    unittest.main()
