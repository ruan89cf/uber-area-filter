#!/usr/bin/env python3
"""
CLI unificada do Laboratorio Offline v2 do Ligeirinho (Python stdlib puro).

Subcomandos:
  python tools/lab.py verify <manifest_ou_jsonl> [--json]
  python tools/lab.py diff <oracle.jsonl> <actual.jsonl> [--strict] [--json]
  python tools/lab.py check-apk <caminho.apk|caminho.aab> [--zipalign <path>] [--expect-release] [--no-external-tools] [--json]
"""
from __future__ import annotations

import argparse
import json
import os
import shutil
import struct
import subprocess
import sys
import zipfile
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

ALLOWED_SCREEN_CLASSES = {
    "offer",
    "multi_offer",
    "continue_prompt",
    "rating",
    "cancelled",
    "in_ride",
    "idle",
    "negative",
    "loading",
    "negotiation",
}

MOTO_PLATFORMS = {"uber_moto", "99_moto", "moto", "uber", "99"}
ABI_64BIT = {"arm64-v8a", "x86_64"}
ABI_32BIT = {"armeabi-v7a", "x86"}

ANDROID_NS_URI = "http://schemas.android.com/apk/res/android"


# ---------------------------------------------------------------------------
# Carregamento JSON / JSONL
# ---------------------------------------------------------------------------

def load_records(path: Path) -> List[Dict[str, Any]]:
    raw = path.read_text(encoding="utf-8-sig").strip()
    if not raw:
        return []
    if path.suffix.lower() == ".jsonl":
        out: List[Dict[str, Any]] = []
        for idx, line in enumerate(raw.splitlines(), start=1):
            ln = line.strip()
            if not ln:
                continue
            try:
                obj = json.loads(ln)
            except json.JSONDecodeError as exc:
                raise ValueError(f"{path}:{idx}: JSON invalido: {exc}") from exc
            if not isinstance(obj, dict):
                raise ValueError(f"{path}:{idx}: entrada JSONL deve ser objeto JSON")
            out.append(obj)
        return out
    parsed = json.loads(raw)
    if isinstance(parsed, list):
        if not all(isinstance(x, dict) for x in parsed):
            raise ValueError(f"{path}: todos os itens do array devem ser objetos JSON")
        return parsed
    if isinstance(parsed, dict) and isinstance(parsed.get("entries"), list):
        return parsed["entries"]
    raise ValueError(f"{path}: formato de manifest nao reconhecido (esperado JSONL, array JSON ou {{entries: []}})")


# ---------------------------------------------------------------------------
# Subcomando: verify
# ---------------------------------------------------------------------------

def _parse_four_sided_rect(rect: Any) -> Optional[Tuple[int, int, int, int]]:
    if isinstance(rect, list) and len(rect) == 4:
        if all(isinstance(v, int) and not isinstance(v, bool) for v in rect):
            return (rect[0], rect[1], rect[2], rect[3])
        return None
    if isinstance(rect, dict):
        keys = ("left", "top", "right", "bottom")
        if all(k in rect and isinstance(rect[k], int) and not isinstance(rect[k], bool) for k in keys):
            return (rect["left"], rect["top"], rect["right"], rect["bottom"])
    return None


def verify_records(records: List[Dict[str, Any]]) -> Dict[str, Any]:
    errors: List[str] = []
    seen_ids = set()
    platforms: Dict[str, int] = {}

    if not records:
        errors.append("Manifest/JSONL vazio (0 entradas).")

    for idx, entry in enumerate(records, start=1):
        prefix = f"entry[{idx}]"
        entry_id = entry.get("id")
        if not isinstance(entry_id, str) or not entry_id.strip():
            errors.append(f"{prefix}: campo 'id' obrigatorio e nao-vazio")
            entry_id = f"<missing_{idx}>"
        else:
            if entry_id in seen_ids:
                errors.append(f"{prefix} ({entry_id}): 'id' duplicado")
            seen_ids.add(entry_id)
        prefix = f"entry[{idx}:{entry_id}]"

        platform = entry.get("platform")
        if not isinstance(platform, str) or not platform.strip():
            errors.append(f"{prefix}: campo 'platform' obrigatorio e nao-vazio")
        else:
            platforms[platform] = platforms.get(platform, 0) + 1

        screen_class = entry.get("screenClass")
        if not isinstance(screen_class, str) or screen_class not in ALLOWED_SCREEN_CLASSES:
            errors.append(
                f"{prefix}: 'screenClass' invalido ({screen_class!r}); permitidos: {sorted(ALLOWED_SCREEN_CLASSES)}"
            )

        sw = entry.get("screenWidth")
        sh = entry.get("screenHeight")
        has_dims = sw is not None or sh is not None
        if has_dims:
            if not (isinstance(sw, int) and not isinstance(sw, bool) and sw > 0):
                errors.append(f"{prefix}: 'screenWidth' deve ser inteiro > 0")
            if not (isinstance(sh, int) and not isinstance(sh, bool) and sh > 0):
                errors.append(f"{prefix}: 'screenHeight' deve ser inteiro > 0")

        ocr_lines = entry.get("ocrLines")
        image = entry.get("image")
        if ocr_lines is None and (not isinstance(image, str) or not image.strip()):
            errors.append(f"{prefix}: exige 'ocrLines' (com caixas 4-lados) ou 'image'")

        if ocr_lines is not None:
            if not isinstance(ocr_lines, list) or len(ocr_lines) == 0:
                errors.append(f"{prefix}: 'ocrLines' deve ser lista nao-vazia")
            else:
                if not has_dims:
                    errors.append(f"{prefix}: 'screenWidth' e 'screenHeight' sao obrigatorios com 'ocrLines'")
                for li, line in enumerate(ocr_lines):
                    if not isinstance(line, dict):
                        errors.append(f"{prefix}.ocrLines[{li}]: item deve ser objeto")
                        continue
                    txt = line.get("text")
                    if not isinstance(txt, str) or not txt.strip():
                        errors.append(f"{prefix}.ocrLines[{li}]: 'text' obrigatorio e nao-vazio")
                    rect = _parse_four_sided_rect(line.get("rect"))
                    if rect is None:
                        errors.append(f"{prefix}.ocrLines[{li}]: 'rect' deve ter 4 lados inteiros [l,t,r,b]")
                        continue
                    l, t, r, b = rect
                    if l < 0 or t < 0 or l >= r or t >= b:
                        errors.append(
                            f"{prefix}.ocrLines[{li}]: 'rect' invalido [{l},{t},{r},{b}] (exige 0<=l<r e 0<=t<b)"
                        )
                    if isinstance(sw, int) and sw > 0 and r > sw:
                        errors.append(f"{prefix}.ocrLines[{li}]: rect.right ({r}) > screenWidth ({sw})")
                    if isinstance(sh, int) and sh > 0 and b > sh:
                        errors.append(f"{prefix}.ocrLines[{li}]: rect.bottom ({b}) > screenHeight ({sh})")

        expected = entry.get("expected")
        if not isinstance(expected, dict):
            errors.append(f"{prefix}: objeto 'expected' obrigatorio")
        else:
            if not isinstance(expected.get("isRideOffer"), bool):
                errors.append(f"{prefix}.expected: 'isRideOffer' booleano obrigatorio")
            for int_field in ("priceCents", "pickupMeters", "dropoffMeters", "totalMeters", "durationSeconds"):
                if int_field in expected and expected[int_field] is not None:
                    v = expected[int_field]
                    if not isinstance(v, int) or isinstance(v, bool) or v < 0:
                        errors.append(f"{prefix}.expected.{int_field}: deve ser inteiro >= 0")
            if "cards" in expected:
                cards = expected["cards"]
                if not isinstance(cards, list) or not all(isinstance(c, dict) for c in cards):
                    errors.append(f"{prefix}.expected.cards: deve ser lista de objetos")

    return {
        "ok": len(errors) == 0,
        "count": len(records),
        "platforms": platforms,
        "errors": errors,
    }


# ---------------------------------------------------------------------------
# Subcomando: diff
# ---------------------------------------------------------------------------

def _is_moto_platform(platform: str) -> bool:
    p = (platform or "").strip().lower()
    return p in MOTO_PLATFORMS or p.endswith("_moto")


def _extract_expected(entry: Dict[str, Any]) -> Dict[str, Any]:
    if isinstance(entry.get("expected"), dict):
        return entry["expected"]
    return entry


def _extract_actual(entry: Dict[str, Any]) -> Dict[str, Any]:
    if isinstance(entry.get("actual"), dict):
        return entry["actual"]
    return entry


def _card_signature(card: Dict[str, Any]) -> Tuple[Any, Any]:
    return (card.get("priceCents"), card.get("totalMeters"))


def _check_card_mix(exp_cards: List[Dict[str, Any]], act_cards: List[Dict[str, Any]]) -> Tuple[bool, str]:
    if len(exp_cards) != len(act_cards):
        return True, f"card count mismatch: expected={len(exp_cards)} actual={len(act_cards)}"
    # Verifica mistura cruzada entre cartoes (ex.: preco do cartao A ligado a distancia do cartao B)
    exp_sigs = [_card_signature(c) for c in exp_cards]
    act_sigs = [_card_signature(c) for c in act_cards]
    for i, (ec, ac) in enumerate(zip(exp_cards, act_cards)):
        ep, ed = ec.get("priceCents"), ec.get("totalMeters")
        ap, ad = ac.get("priceCents"), ac.get("totalMeters")
        price_bad = ep is not None and ap != ep
        dist_bad = ed is not None and (ad is None or abs(ad - ed) > 100)
        if price_bad or dist_bad:
            return True, f"card[{i}] mix/mismatch: expected={exp_sigs} actual={act_sigs}"
    return False, ""


def diff_records(
    oracle_records: List[Dict[str, Any]],
    actual_records: List[Dict[str, Any]],
    strict: bool = False,
) -> Dict[str, Any]:
    oracle_by_id = {r["id"]: r for r in oracle_records if isinstance(r.get("id"), str)}
    actual_by_id = {r["id"]: r for r in actual_records if isinstance(r.get("id"), str)}

    missing_ids = sorted(set(oracle_by_id.keys()) - set(actual_by_id.keys()))
    extra_ids = sorted(set(actual_by_id.keys()) - set(oracle_by_id.keys()))

    fp = 0
    fn = 0
    price_checked = 0
    price_ok = 0
    price_mismatches = 0
    dist_checked = 0
    dist_ok = 0
    dist_mismatches = 0
    dur_checked = 0
    dur_ok = 0
    dur_mismatches = 0
    card_mix_errors = 0
    moto_total = 0
    moto_regressions = 0
    details: List[Dict[str, Any]] = []
    per_platform: Dict[str, Dict[str, int]] = {}

    for entry_id, o_rec in oracle_by_id.items():
        platform = str(o_rec.get("platform", "unknown"))
        is_moto = _is_moto_platform(platform)
        pstat = per_platform.setdefault(
            platform,
            {"total": 0, "fp": 0, "fn": 0, "priceMismatches": 0, "distanceMismatches": 0, "durationMismatches": 0, "cardMixErrors": 0, "regressions": 0},
        )
        pstat["total"] += 1
        if is_moto:
            moto_total += 1

        if entry_id not in actual_by_id:
            pstat["regressions"] += 1
            if is_moto:
                moto_regressions += 1
            details.append({"id": entry_id, "platform": platform, "issues": ["missing_in_actual"]})
            continue

        exp = _extract_expected(o_rec)
        act = _extract_actual(actual_by_id[entry_id])
        issues: List[str] = []
        if act.get("error") or actual_by_id[entry_id].get("error"):
            issues.append("processing_error")
        for field in ("decision", "action", "actions", "reason", "isContinuePrompt", "isCancelledScreen",
                      "isInActiveRide", "isRatingScreen", "stopsCount", "hasMultipleStops",
                      "isNegotiable", "acceptTapPoint", "rejectTapPoint", "hasRiskAreaBadge"):
            if field in exp and (field not in act or exp[field] != act[field]):
                issues.append(f"{field} diverged or missing")


        exp_offer = bool(exp.get("isRideOffer", False))
        act_offer = bool(act.get("isRideOffer", False))
        if not exp_offer and act_offer:
            fp += 1
            pstat["fp"] += 1
            issues.append("FP: unexpected isRideOffer=true")
        elif exp_offer and not act_offer:
            fn += 1
            pstat["fn"] += 1
            issues.append("FN: missed isRideOffer=true")

        if exp.get("appSource") is not None and act.get("appSource") != exp.get("appSource"):
            issues.append(f"appSource expected={exp.get('appSource')} actual={act.get('appSource')}")

        if exp.get("priceCents") is not None:
            price_checked += 1
            if act.get("priceCents") == exp.get("priceCents"):
                price_ok += 1
            else:
                price_mismatches += 1
                pstat["priceMismatches"] += 1
                issues.append(f"priceCents expected={exp.get('priceCents')} actual={act.get('priceCents')}")

        for dist_field in ("totalMeters", "pickupMeters", "dropoffMeters"):
            if exp.get(dist_field) is not None:
                dist_checked += 1
                ev = exp[dist_field]
                av = act.get(dist_field)
                if isinstance(av, (int, float)) and not isinstance(av, bool) and abs(av - ev) <= 100:
                    dist_ok += 1
                else:
                    dist_mismatches += 1
                    pstat["distanceMismatches"] += 1
                    issues.append(f"{dist_field} expected={ev} (+-100m) actual={av}")

        if exp.get("durationSeconds") is not None:
            dur_checked += 1
            ev = exp["durationSeconds"]
            av = act.get("durationSeconds")
            if isinstance(av, (int, float)) and not isinstance(av, bool) and abs(av - ev) <= 60:
                dur_ok += 1
            else:
                dur_mismatches += 1
                pstat["durationMismatches"] += 1
                issues.append(f"durationSeconds expected={ev} (+-60s) actual={av}")

        if isinstance(exp.get("cards"), list):
            act_cards = act.get("cards") if isinstance(act.get("cards"), list) else []
            mixed, msg = _check_card_mix(exp["cards"], act_cards)
            if mixed:
                card_mix_errors += 1
                pstat["cardMixErrors"] += 1
                issues.append(f"cardMix: {msg}")

        if issues:
            pstat["regressions"] += 1
            if is_moto:
                moto_regressions += 1
            details.append({"id": entry_id, "platform": platform, "issues": issues})

    complete = (bool(oracle_by_id) and len(oracle_by_id) == len(oracle_records)
                and len(actual_by_id) == len(actual_records) and not extra_ids and not missing_ids)
    moto_gate_passed = complete and moto_regressions == 0
    ok = moto_gate_passed and card_mix_errors == 0
    if strict:
        ok = ok and len(details) == 0

    return {
        "ok": ok,
        "total": len(oracle_by_id),
        "matched": len(oracle_by_id) - len(missing_ids),
        "missingIds": missing_ids,
        "extraIds": extra_ids,
        "fp": fp,
        "fn": fn,
        "priceExactCentsOk": price_ok,
        "priceChecked": price_checked,
        "priceMismatches": price_mismatches,
        "distanceWithin100mOk": dist_ok,
        "distanceChecked": dist_checked,
        "distanceMismatches": dist_mismatches,
        "durationWithin60sOk": dur_ok,
        "durationChecked": dur_checked,
        "durationMismatches": dur_mismatches,
        "cardMixErrors": card_mix_errors,
        "motoTotal": moto_total,
        "motoRegressions": moto_regressions,
        "motoGate": f"{moto_regressions}/{moto_total}",
        "motoGatePassed": moto_gate_passed,
        "perPlatform": per_platform,
        "failures": details,
    }


# ---------------------------------------------------------------------------
# Subcomando: check-apk (ELF 16 KB 64-bit / >=4 KB 32-bit, zipalign, BundleConfig.pb, Manifest)
# ---------------------------------------------------------------------------

def parse_elf_pt_load_alignments(data: bytes) -> Tuple[int, List[int]]:
    """Retorna (bits: 32 ou 64, lista de p_align dos segmentos PT_LOAD)."""
    if len(data) < 52 or data[:4] != b"\x7fELF":
        raise ValueError("Arquivo nao e ELF valido")
    ei_class = data[4]
    ei_data = data[5]
    if ei_class not in (1, 2) or ei_data not in (1, 2):
        raise ValueError(f"Cabecalho ELF nao suportado: class={ei_class}, data={ei_data}")
    endian = "<" if ei_data == 1 else ">"
    aligns: List[int] = []
    if ei_class == 2:
        if len(data) < 64:
            raise ValueError("ELF64 truncado")
        e_phoff = struct.unpack_from(endian + "Q", data, 32)[0]
        e_phentsize, e_phnum = struct.unpack_from(endian + "HH", data, 54)
        for i in range(e_phnum):
            off = e_phoff + i * e_phentsize
            if off + 56 > len(data):
                raise ValueError("Program header ELF64 fora do arquivo")
            p_type = struct.unpack_from(endian + "I", data, off)[0]
            if p_type == 1:  # PT_LOAD
                p_align = struct.unpack_from(endian + "Q", data, off + 48)[0]
                aligns.append(p_align)
        return 64, aligns
    else:
        e_phoff = struct.unpack_from(endian + "I", data, 28)[0]
        e_phentsize, e_phnum = struct.unpack_from(endian + "HH", data, 42)
        for i in range(e_phnum):
            off = e_phoff + i * e_phentsize
            if off + 32 > len(data):
                raise ValueError("Program header ELF32 fora do arquivo")
            p_type = struct.unpack_from(endian + "I", data, off)[0]
            if p_type == 1:  # PT_LOAD
                p_align = struct.unpack_from(endian + "I", data, off + 28)[0]
                aligns.append(p_align)
        return 32, aligns


def _read_varint(buf: bytes, pos: int) -> Tuple[int, int]:
    shift = 0
    val = 0
    while pos < len(buf):
        b = buf[pos]
        pos += 1
        val |= (b & 0x7F) << shift
        if not (b & 0x80):
            return val, pos
        shift += 7
    raise ValueError("Varint truncado")


def _iter_proto_fields(buf: bytes):
    pos = 0
    n = len(buf)
    while pos < n:
        tag, pos = _read_varint(buf, pos)
        field_num = tag >> 3
        wire_type = tag & 0x07
        if wire_type == 0:
            val, pos = _read_varint(buf, pos)
            yield field_num, wire_type, val
        elif wire_type == 1:
            yield field_num, wire_type, buf[pos:pos + 8]
            pos += 8
        elif wire_type == 2:
            length, pos = _read_varint(buf, pos)
            yield field_num, wire_type, buf[pos:pos + length]
            pos += length
        elif wire_type == 5:
            yield field_num, wire_type, buf[pos:pos + 4]
            pos += 4
        else:
            raise ValueError(f"Wire type protobuf nao suportado: {wire_type}")


def parse_bundle_config_pb(data: bytes) -> Dict[str, Any]:
    """
    Decodifica `BundleConfig.pb` (AOSP config.proto):
      BundleConfig.optimizations (field 2)
        .uncompress_native_libraries (field 2)
          .enabled (field 1, bool)
          .alignment (field 2, enum Alignment: 0=UNSPECIFIED, 1=PAGE_ALIGNMENT_4K, 2=PAGE_ALIGNMENT_16K)
    """
    enabled = False
    alignment_enum = 0
    for fnum, wtype, val in _iter_proto_fields(data):
        if fnum == 2 and wtype == 2:  # optimizations
            for ofnum, owtype, oval in _iter_proto_fields(val):
                if ofnum == 2 and owtype == 2:  # uncompress_native_libraries
                    for ufnum, uwtype, uval in _iter_proto_fields(oval):
                        if ufnum == 1 and uwtype == 0:
                            enabled = bool(uval)
                        elif ufnum == 2 and uwtype == 0:
                            alignment_enum = int(uval)
    names = {0: "PAGE_ALIGNMENT_UNSPECIFIED", 1: "PAGE_ALIGNMENT_4K", 2: "PAGE_ALIGNMENT_16K"}
    return {
        "uncompressNativeLibrariesEnabled": enabled,
        "alignmentEnum": alignment_enum,
        "alignmentName": names.get(alignment_enum, f"UNKNOWN_{alignment_enum}"),
        "is16k": enabled and alignment_enum == 2,
    }


def _decode_axml_string_pool(chunk: bytes) -> List[str]:
    if len(chunk) < 28:
        return []
    string_count, _style_count, flags, strings_start, _styles_start = struct.unpack_from("<IIIII", chunk, 8)
    is_utf8 = bool(flags & (1 << 8))
    offsets = struct.unpack_from(f"<{string_count}I", chunk, 28)
    strings: List[str] = []
    for off in offsets:
        p = strings_start + off
        if p >= len(chunk):
            strings.append("")
            continue
        if is_utf8:
            # char len (1-2 bytes) + byte len (1-2 bytes)
            b0 = chunk[p]
            p += 2 if (b0 & 0x80) else 1
            if p >= len(chunk):
                strings.append("")
                continue
            b1 = chunk[p]
            if b1 & 0x80:
                byte_len = ((b1 & 0x7F) << 8) | chunk[p + 1]
                p += 2
            else:
                byte_len = b1
                p += 1
            strings.append(chunk[p:p + byte_len].decode("utf-8", errors="replace"))
        else:
            u0 = struct.unpack_from("<H", chunk, p)[0]
            if u0 & 0x8000:
                u1 = struct.unpack_from("<H", chunk, p + 2)[0]
                char_len = ((u0 & 0x7FFF) << 16) | u1
                p += 4
            else:
                char_len = u0
                p += 2
            strings.append(chunk[p:p + char_len * 2].decode("utf-16le", errors="replace"))
    return strings


def parse_axml_manifest(data: bytes) -> Dict[str, Any]:
    """Extrai versionName, versionCode e nomes de activities de um AndroidManifest.xml binario (AXML)."""
    if len(data) < 8 or struct.unpack_from("<H", data, 0)[0] != 0x0003:
        raise ValueError("Nao e Android Binary XML (AXML) valido")
    strings: List[str] = []
    version_name: Optional[str] = None
    version_code: Optional[int] = None
    has_live_simulator = False

    pos = 8
    n = len(data)
    while pos + 8 <= n:
        ctype, hdr_size, csize = struct.unpack_from("<HHI", data, pos)
        if csize < 8 or pos + csize > n:
            break
        chunk = data[pos:pos + csize]
        if ctype == 0x0001:  # RES_STRING_POOL_TYPE
            strings = _decode_axml_string_pool(chunk)
            if any("LiveSimulatorActivity" in s for s in strings):
                has_live_simulator = True
        elif ctype == 0x0102:  # RES_XML_START_ELEMENT_TYPE
            if len(chunk) >= 36:
                name_idx = struct.unpack_from("<I", chunk, 20)[0]
                attr_start, attr_size, attr_count = struct.unpack_from("<HHH", chunk, 24)
                elem_name = strings[name_idx] if name_idx < len(strings) else ""
                base = hdr_size + attr_start - 16 if attr_start >= 16 else 36
                if base < 36:
                    base = 36
                for i in range(attr_count):
                    aoff = base + i * attr_size
                    if aoff + 20 > len(chunk):
                        break
                    _ns_idx, aname_idx, raw_val_idx, _vsize, _zero, vtype, vdata = struct.unpack_from("<IIIHBBI", chunk, aoff)
                    aname = strings[aname_idx] if aname_idx < len(strings) else ""
                    if elem_name == "manifest":
                        if aname == "versionCode" and vtype in (0x10, 0x11):
                            version_code = vdata
                        elif aname == "versionName":
                            if raw_val_idx != 0xFFFFFFFF and raw_val_idx < len(strings):
                                version_name = strings[raw_val_idx]
                            elif vtype == 0x03 and vdata < len(strings):
                                version_name = strings[vdata]
        pos += csize

    return {
        "versionName": version_name,
        "versionCode": version_code,
        "hasLiveSimulatorActivity": has_live_simulator,
    }


def parse_proto_manifest(data: bytes) -> Dict[str, Any]:
    """
    Extrai versionName, versionCode e presenca de LiveSimulatorActivity do
    `base/manifest/AndroidManifest.xml` em formato protobuf (aapt2 XmlNode) dentro de `.aab`.
    """
    version_name: Optional[str] = None
    version_code: Optional[int] = None
    has_live_simulator = False

    def walk_xml_node(buf: bytes):
        nonlocal version_name, version_code, has_live_simulator
        for fnum, wtype, val in _iter_proto_fields(buf):
            if fnum == 1 and wtype == 2:  # XmlElement
                elem_name = ""
                attrs: List[bytes] = []
                children: List[bytes] = []
                for ef, ew, ev in _iter_proto_fields(val):
                    if ef == 3 and ew == 2:  # name
                        elem_name = ev.decode("utf-8", errors="replace")
                    elif ef == 4 and ew == 2:  # attribute
                        attrs.append(ev)
                    elif ef == 5 and ew == 2:  # child (XmlNode)
                        children.append(ev)
                for abuf in attrs:
                    aname = ""
                    aval = ""
                    compiled_int: Optional[int] = None
                    for af, aw, av in _iter_proto_fields(abuf):
                        if af == 2 and aw == 2:  # name
                            aname = av.decode("utf-8", errors="replace")
                        elif af == 3 and aw == 2:  # value
                            aval = av.decode("utf-8", errors="replace")
                        elif af == 5 and aw == 2:  # compiled_item (Item)
                            for itf, itw, itv in _iter_proto_fields(av):
                                if itf == 7 and itw == 2:  # prim (Primitive)
                                    for pf, pw, pv in _iter_proto_fields(itv):
                                        if pf in (4, 5) and pw == 0:  # int_decimal_value / int_hexadecimal_value
                                            compiled_int = int(pv)
                    if "LiveSimulatorActivity" in aval:
                        has_live_simulator = True
                    if elem_name == "manifest":
                        if aname == "versionName" and aval:
                            version_name = aval
                        elif aname == "versionCode":
                            if compiled_int is not None:
                                version_code = compiled_int
                            elif aval.isdigit():
                                version_code = int(aval)
                for ch in children:
                    walk_xml_node(ch)

    walk_xml_node(data)
    return {
        "versionName": version_name,
        "versionCode": version_code,
        "hasLiveSimulatorActivity": has_live_simulator,
    }


def _find_zipalign(override: Optional[str] = None) -> Optional[str]:
    if override:
        return override if Path(override).is_file() else None
    found = shutil.which("zipalign")
    if found:
        return found
    local_app = os.environ.get("LOCALAPPDATA", "")
    if local_app:
        bt_dir = Path(local_app) / "Android" / "Sdk" / "build-tools"
        if bt_dir.is_dir():
            candidates = sorted(bt_dir.glob("*/zipalign*"), reverse=True)
            for c in candidates:
                if c.is_file():
                    return str(c)
    return None


def _check_zip_so_offsets_16k(apk_path: Path) -> List[str]:
    """Verifica em Python puro que bibliotecas .so nao-comprimidas tem offset de dados multiplo de 16384."""
    issues: List[str] = []
    with zipfile.ZipFile(apk_path, "r") as zf:
        raw_fp = apk_path.open("rb")
        try:
            for info in zf.infolist():
                if not info.filename.endswith(".so"):
                    continue
                if info.compress_type != zipfile.ZIP_STORED:
                    issues.append(f"{info.filename}: .so comprimida (compress_type={info.compress_type}), exige STORED")
                    continue
                raw_fp.seek(info.header_offset)
                lhdr = raw_fp.read(30)
                if len(lhdr) < 30 or lhdr[:4] != b"PK\x03\x04":
                    issues.append(f"{info.filename}: local file header ZIP invalido")
                    continue
                fname_len, extra_len = struct.unpack_from("<HH", lhdr, 26)
                data_offset = info.header_offset + 30 + fname_len + extra_len
                if data_offset % 16384 != 0:
                    issues.append(f"{info.filename}: ZIP data offset {data_offset} nao alinhado em 16 KB (mod={data_offset % 16384})")
        finally:
            raw_fp.close()
    return issues


def check_apk_artifact(
    artifact_path: Path,
    zipalign_bin: Optional[str] = None,
    expect_release: Optional[bool] = None,
    use_external_tools: bool = True,
) -> Dict[str, Any]:
    if not artifact_path.is_file():
        raise FileNotFoundError(f"Artefato nao encontrado: {artifact_path}")

    ext = artifact_path.suffix.lower()
    if ext not in (".apk", ".aab"):
        raise ValueError(f"Extensao nao suportada ({ext}): esperado .apk ou .aab")

    is_aab = ext == ".aab"
    if expect_release is None:
        expect_release = "debug" not in artifact_path.name.lower()

    errors: List[str] = []
    elf_results: List[Dict[str, Any]] = []
    bundle_cfg_info: Optional[Dict[str, Any]] = None
    manifest_info: Dict[str, Any] = {"versionName": None, "versionCode": None, "hasLiveSimulatorActivity": False}
    zipalign_info: Dict[str, Any] = {"checked": False, "passed": True, "tool": None, "details": ""}

    with zipfile.ZipFile(artifact_path, "r") as zf:
        names = zf.namelist()

        # 1) Manifest: versionName / versionCode + LiveSimulatorActivity
        if is_aab:
            if "base/manifest/AndroidManifest.xml" not in names:
                errors.append("base/manifest/AndroidManifest.xml ausente no .aab")
            else:
                try:
                    manifest_info = parse_proto_manifest(zf.read("base/manifest/AndroidManifest.xml"))
                except Exception as exc:
                    errors.append(f"Falha ao ler manifest proto do AAB: {exc}")
        else:
            if "AndroidManifest.xml" not in names:
                errors.append("AndroidManifest.xml ausente no .apk")
            else:
                try:
                    manifest_info = parse_axml_manifest(zf.read("AndroidManifest.xml"))
                except Exception as exc:
                    errors.append(f"Falha ao ler AndroidManifest.xml (AXML): {exc}")

        if expect_release and manifest_info.get("hasLiveSimulatorActivity"):
            errors.append("LiveSimulatorActivity PRESENTE no manifest de release (proibido!)")

        # 2) BundleConfig.pb (AAB)
        if is_aab:
            if "BundleConfig.pb" not in names:
                errors.append("BundleConfig.pb ausente no .aab")
            else:
                bundle_cfg_info = parse_bundle_config_pb(zf.read("BundleConfig.pb"))
                if not bundle_cfg_info["is16k"]:
                    errors.append(
                        f"BundleConfig.pb sem PAGE_ALIGNMENT_16K (enabled={bundle_cfg_info['uncompressNativeLibrariesEnabled']}, "
                        f"alignment={bundle_cfg_info['alignmentName']})"
                    )

        # 3) ELF PT_LOAD alignment por ABI (64-bit == 16384; 32-bit >= 4096)
        so_prefix = "base/lib/" if is_aab else "lib/"
        so_files = sorted(n for n in names if n.startswith(so_prefix) and n.endswith(".so"))
        for so_name in so_files:
            parts = so_name[len(so_prefix):].split("/")
            abi = parts[0] if len(parts) >= 2 else "unknown"
            try:
                bits, aligns = parse_elf_pt_load_alignments(zf.read(so_name))
            except Exception as exc:
                errors.append(f"{so_name}: falha ao inspecionar ELF: {exc}")
                continue
            if not aligns:
                errors.append(f"{so_name}: nenhum segmento PT_LOAD encontrado")
                continue

            if abi in ABI_64BIT:
                ok_elf = all(a == 16384 for a in aligns)
                req = "== 16384"
            elif abi in ABI_32BIT:
                ok_elf = all(a >= 4096 for a in aligns)
                req = ">= 4096"
            else:
                ok_elf = all(a >= 4096 for a in aligns)
                req = ">= 4096"

            elf_results.append({
                "file": so_name,
                "abi": abi,
                "bits": bits,
                "ptLoadAligns": sorted(set(aligns)),
                "requirement": req,
                "ok": ok_elf,
            })
            if not ok_elf:
                errors.append(f"{so_name} ({abi}): PT_LOAD p_align={sorted(set(aligns))} violou requisito {req}")

    # 4) zipalign -c -P 16 4 (APK)
    if not is_aab:
        resolved_za = _find_zipalign(zipalign_bin) if use_external_tools else None
        if resolved_za:
            proc = subprocess.run(
                [resolved_za, "-c", "-P", "16", "4", str(artifact_path)],
                capture_output=True,
                text=True,
            )
            passed = proc.returncode == 0
            zipalign_info = {
                "checked": True,
                "passed": passed,
                "tool": resolved_za,
                "details": (proc.stdout + proc.stderr).strip()[:300],
            }
            if not passed:
                errors.append(f"zipalign -c -P 16 4 falhou (rc={proc.returncode}): {zipalign_info['details']}")
        else:
            zip_issues = _check_zip_so_offsets_16k(artifact_path)
            zipalign_info = {
                "checked": True,
                "passed": len(zip_issues) == 0,
                "tool": "python-zip-offset-16k",
                "details": "; ".join(zip_issues) if zip_issues else "uncompressed .so offsets 16 KB aligned",
            }
            errors.extend(zip_issues)

    return {
        "ok": len(errors) == 0,
        "artifact": str(artifact_path),
        "type": "aab" if is_aab else "apk",
        "expectRelease": expect_release,
        "versionName": manifest_info.get("versionName"),
        "versionCode": manifest_info.get("versionCode"),
        "hasLiveSimulatorActivity": manifest_info.get("hasLiveSimulatorActivity", False),
        "zipalign": zipalign_info,
        "bundleConfig": bundle_cfg_info,
        "elfCount": len(elf_results),
        "elf": elf_results,
        "errors": errors,
    }


# ---------------------------------------------------------------------------
# CLI entrypoint
# ---------------------------------------------------------------------------

def main(argv: Optional[List[str]] = None) -> int:
    ap = argparse.ArgumentParser(prog="lab.py", description="CLI do Laboratorio Offline v2 do Ligeirinho")
    sub = ap.add_subparsers(dest="cmd", required=True)

    p_ver = sub.add_parser("verify", help="Valida entradas JSONL/manifest v2")
    p_ver.add_argument("manifest", type=Path)
    p_ver.add_argument("--json", action="store_true")

    p_diff = sub.add_parser("diff", help="Compara oracle vs actual (FP, FN, centavos, +-100m, +-60s, 0 card mix, gate Moto 0/N)")
    p_diff.add_argument("oracle", type=Path)
    p_diff.add_argument("actual", type=Path)
    p_diff.add_argument("--strict", action="store_true")
    p_diff.add_argument("--json", action="store_true")

    p_apk = sub.add_parser("check-apk", help="Inspeciona APK/AAB (zipalign 16K, ELF 64b=16384 / 32b>=4096, BundleConfig.pb, release manifest)")
    p_apk.add_argument("artifact", type=Path)
    p_apk.add_argument("--zipalign", default=None)
    p_apk.add_argument("--expect-release", dest="expect_release", action="store_true", default=None)
    p_apk.add_argument("--allow-debug", dest="expect_release", action="store_false")
    p_apk.add_argument("--no-external-tools", action="store_true")
    p_apk.add_argument("--json", action="store_true")

    args = ap.parse_args(argv)

    if args.cmd == "verify":
        try:
            records = load_records(args.manifest)
            res = verify_records(records)
        except Exception as exc:
            res = {"ok": False, "count": 0, "platforms": {}, "errors": [str(exc)]}
        if args.json:
            print(json.dumps(res, ensure_ascii=False, indent=2))
        else:
            status = "OK" if res["ok"] else "FAIL"
            print(f"[verify] {status} — {res['count']} entradas, plataformas={res['platforms']}")
            for e in res["errors"]:
                print(f"  - {e}")
        return 0 if res["ok"] else 1

    if args.cmd == "diff":
        o_recs = load_records(args.oracle)
        a_recs = load_records(args.actual)
        res = diff_records(o_recs, a_recs, strict=args.strict)
        if args.json:
            print(json.dumps(res, ensure_ascii=False, indent=2))
        else:
            status = "OK" if res["ok"] else "FAIL"
            print(
                f"[diff] {status} — matched={res['matched']}/{res['total']} "
                f"FP={res['fp']} FN={res['fn']} "
                f"price={res['priceExactCentsOk']}/{res['priceChecked']} "
                f"dist100m={res['distanceWithin100mOk']}/{res['distanceChecked']} "
                f"dur60s={res['durationWithin60sOk']}/{res['durationChecked']} "
                f"cardMix={res['cardMixErrors']} motoGate={res['motoGate']}"
            )
            for f in res["failures"]:
                print(f"  - {f['id']} ({f['platform']}): {', '.join(f['issues'])}")
        return 0 if res["ok"] else 1

    if args.cmd == "check-apk":
        res = check_apk_artifact(
            artifact_path=args.artifact,
            zipalign_bin=args.zipalign,
            expect_release=args.expect_release,
            use_external_tools=not args.no_external_tools,
        )
        if args.json:
            print(json.dumps(res, ensure_ascii=False, indent=2))
        else:
            status = "OK" if res["ok"] else "FAIL"
            print(
                f"[check-apk] {status} ({res['type'].upper()}) — "
                f"versionName={res['versionName']} versionCode={res['versionCode']} "
                f"LiveSimulatorActivity={res['hasLiveSimulatorActivity']} "
                f"elfCount={res['elfCount']}"
            )
            if res["type"] == "apk":
                za = res["zipalign"]
                print(f"  zipalign: passed={za['passed']} tool={za['tool']}")
            elif res["bundleConfig"]:
                bc = res["bundleConfig"]
                print(f"  BundleConfig.pb: enabled={bc['uncompressNativeLibrariesEnabled']} alignment={bc['alignmentName']}")
            for e in res["errors"]:
                print(f"  - ERRO: {e}")
        return 0 if res["ok"] else 1

    return 2


if __name__ == "__main__":
    sys.exit(main())
