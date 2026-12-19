"""
Puxa os prints LIMPOS (sem card do Ligeirinho) e a telemetria captures.jsonl direto do
celular via cabo USB (adb pull) e executa TODAS as corridas reais ao vivo no Simulador
do Emulador Android 17 (Medium_Phone_API_37.0).

Uso:
  python tools/replay_phone_shots.py --dir <pasta_com_ride_shots_ja_puxada>
  python tools/replay_phone_shots.py --lab-v2 --serial emulator-5554 --dir <pasta_local>
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
import time
from datetime import datetime
from pathlib import Path

ADB = Path(os.environ["LOCALAPPDATA"]) / "Android" / "Sdk" / "platform-tools" / "adb.exe"
EMU = Path(os.environ["LOCALAPPDATA"]) / "Android" / "Sdk" / "emulator" / "emulator.exe"
PKG = "com.ligeirinho.filtrocorridas"
PHONE_SHOTS = f"/sdcard/Android/data/{PKG}/files/ride_shots"
EMU_SERIAL = "emulator-5554"
DEV_SIM_DIR = f"/sdcard/Android/data/{PKG}/files/sim_replay"
ROOT = Path(__file__).resolve().parent.parent
DEBUG_APK = ROOT / "app" / "build" / "outputs" / "apk" / "sideload" / "debug" / "app-sideload-debug.apk"


def run_adb(serial, *args, check=True, binary=False):
    cmd = [str(ADB)] + (["-s", serial] if serial else []) + list(args)
    r = subprocess.run(cmd, capture_output=True, text=not binary)
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)} falhou: {r.stderr}")
    return r


def find_physical_device():
    r = run_adb(None, "devices")
    for ln in r.stdout.splitlines()[1:]:
        parts = ln.split()
        if len(parts) >= 2 and parts[1] == "device" and not parts[0].startswith("emulator-"):
            return parts[0]
    return None


def pull_from_phone(out_dir: Path):
    serial = find_physical_device()
    if not serial:
        raise RuntimeError("Nenhum celular fisico conectado via ADB. Conecte o cabo USB com Depuracao USB ativa ou passe --dir.")
    out_dir.mkdir(parents=True, exist_ok=True)
    print(f"Puxando prints limpos + captures.jsonl do celular ({serial})...")
    run_adb(serial, "pull", PHONE_SHOTS, str(out_dir))
    return out_dir / "ride_shots"


def build_manifest_from_shots(shots_dir: Path, work_dir: Path):
    frames_dir = work_dir / "frames"
    frames_dir.mkdir(parents=True, exist_ok=True)
    captures_file = shots_dir / "captures.jsonl"

    traffic_by_fp = {}
    records = []
    if captures_file.exists():
        for ln in captures_file.read_text(encoding="utf-8", errors="ignore").splitlines():
            ln = ln.strip()
            if not ln:
                continue
            try:
                obj = json.loads(ln)
            except Exception:
                continue
            if obj.get("kind") == "traffic":
                fp = obj.get("fingerprint", "")
                if fp:
                    traffic_by_fp[fp] = obj
            else:
                records.append(obj)

    manifest = []
    seen_files = set()
    for idx, rec in enumerate(records):
        fname = rec.get("file", "")
        src = shots_dir / fname
        if not fname or not src.exists():
            continue
        seen_files.add(fname)
        shutil.copy2(src, frames_dir / fname)
        step = {
            "id": f"real_{idx+1:03d}_{src.stem}",
            "label": (rec.get("pickup") or rec.get("kind") or src.stem)[:34],
            "kind": rec.get("kind", "offer"),
            "app": rec.get("app", "99"),
            "image": f"frames/{fname}",
            "inActiveRide": bool(rec.get("inActiveRide", False)),
            "deltaSec": 20,
        }
        if rec.get("driverLat") is not None and rec.get("driverLng") is not None:
            step["driverLat"] = rec["driverLat"]
            step["driverLng"] = rec["driverLng"]
        if rec.get("pickLat") is not None and rec.get("pickLng") is not None:
            step["pickLat"] = rec["pickLat"]
            step["pickLng"] = rec["pickLng"]
        if rec.get("dropLat") is not None and rec.get("dropLng") is not None:
            step["dropLat"] = rec["dropLat"]
            step["dropLng"] = rec["dropLng"]
        tr = traffic_by_fp.get(rec.get("fingerprint", ""))
        if tr and tr.get("trafficMinutes") is not None:
            step["trafficMinutes"] = tr["trafficMinutes"]
            if tr.get("realPickupKm") is not None:
                step["trafficPickupKm"] = tr["realPickupKm"]
            if tr.get("realRideKm") is not None:
                step["trafficRideKm"] = tr["realRideKm"]
        manifest.append(step)

    # Inclui tambem eventuais prints soltos (.jpg/.png) sem linha no captures.jsonl
    for img in sorted(shots_dir.glob("*.jpg")) + sorted(shots_dir.glob("*.png")):
        if img.name in seen_files:
            continue
        shutil.copy2(img, frames_dir / img.name)
        manifest.append({
            "id": f"shot_{img.stem}",
            "label": img.stem[:34],
            "kind": "offer",
            "app": "99",
            "image": f"frames/{img.name}",
            "inActiveRide": False,
            "deltaSec": 20,
        })

    (work_dir / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    return manifest


def ensure_emulator(avd="Medium_Phone_API_37.0"):
    r = run_adb(None, "devices")
    if EMU_SERIAL not in r.stdout:
        print(f"Iniciando emulador {avd}...")
        subprocess.Popen([str(EMU), "-avd", avd, "-no-audio", "-no-boot-anim", "-gpu", "auto"],
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for _ in range(90):
            time.sleep(1.5)
            chk = run_adb(EMU_SERIAL, "shell", "getprop", "sys.boot_completed", check=False)
            if chk.stdout.strip() == "1":
                break
        time.sleep(2.0)


def validate_lab_v2_args(serial, shots_dir):
    """Guardas estritas do modo --lab-v2: exige emulador explicito e pasta local (nunca celular fisico)."""
    if not serial or not str(serial).strip():
        raise ValueError("--lab-v2 exige --serial emulator-* explicito (nunca omite serial).")
    clean_serial = str(serial).strip()
    if not clean_serial.startswith("emulator-"):
        raise ValueError(
            f"--lab-v2 recusa aparelho fisico ou serial nao-emulador: '{clean_serial}'. "
            "Use explicitamente --serial emulator-XXXX."
        )
    if not shots_dir or not str(shots_dir).strip():
        raise ValueError("--lab-v2 exige --dir <pasta_local> explicito e NUNCA faz adb pull do celular.")
    return clean_serial, Path(shots_dir)


def run_lab_v2(serial: str, shots_dir: Path, work_dir: Path, install_apk: bool = False, adb_fn=None):
    """
    Executa replay offline isolado via LabV2Runner (SIM_LAB_V2):
    - Exige --serial emulator-* e --dir local (nunca puxa do celular).
    - NUNCA executa install -g, appops, settings put ou rm -rf.
    - Grava resultados em pasta remota dedicada sem mutar uber_area_filter_prefs.
    """
    clean_serial, src_dir = validate_lab_v2_args(serial, shots_dir)
    if adb_fn is None:
        adb_fn = run_adb

    work_dir = Path(work_dir)
    work_dir.mkdir(parents=True, exist_ok=True)
    manifest = build_manifest_from_shots(src_dir, work_dir)
    if not manifest:
        raise RuntimeError(f"Nenhum print encontrado em {src_dir}")

    run_tag = datetime.now().strftime("%Y%m%d_%H%M%S")
    remote_dir = f"/sdcard/Android/data/{PKG}/files/lab_v2_{run_tag}"

    if install_apk:
        # Sem -g (nunca concede permissoes implicitas)
        adb_fn(clean_serial, "install", "-r", str(DEBUG_APK))

    adb_fn(clean_serial, "shell", "mkdir", "-p", f"{remote_dir}/frames", f"{remote_dir}/out")
    adb_fn(clean_serial, "push", str(work_dir / "manifest.json"), f"{remote_dir}/manifest.json")
    adb_fn(clean_serial, "push", str(work_dir / "frames"), f"{remote_dir}/")

    adb_fn(clean_serial, "shell", "am", "force-stop", PKG, check=False)
    adb_fn(
        clean_serial, "shell", "am", "start",
        "-n", f"{PKG}/com.ligeirinho.filtrocorridas.sim.LiveSimulatorActivity",
        "--es", "sim_dir", remote_dir,
        "--ez", "lab_v2", "true",
    )

    def wait_remote(path: str, timeout: float = 30.0):
        t0 = time.time()
        while time.time() - t0 < timeout:
            r = adb_fn(clean_serial, "shell", f"[ -f '{path}' ] && cat '{path}'", check=False)
            if r.returncode == 0 and r.stdout.strip():
                return r.stdout
            time.sleep(0.25)
        return None

    if not wait_remote(f"{remote_dir}/out/ready.json", timeout=25.0):
        raise RuntimeError("LiveSimulatorActivity (Lab v2) nao ficou pronta")

    adb_fn(
        clean_serial, "shell", "am", "broadcast",
        "-a", f"{PKG}.SIM_LAB_V2",
        "-p", PKG,
        "--es", "sim_dir", remote_dir,
    )

    done_raw = wait_remote(f"{remote_dir}/out/lab_v2_done.json", timeout=max(60.0, len(manifest) * 8.0))
    if not done_raw:
        raise RuntimeError("LabV2Runner nao concluiu dentro do timeout")

    out_jsonl = work_dir / "lab_v2_results.jsonl"
    out_done = work_dir / "lab_v2_done.json"
    out_done.write_text(done_raw, encoding="utf-8")
    adb_fn(clean_serial, "pull", f"{remote_dir}/out/lab_v2_results.jsonl", str(out_jsonl))
    return json.loads(done_raw)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", help="Pasta local contendo ride_shots (obrigatorio em --lab-v2)")
    ap.add_argument("--zones", help="Caminho para zones.json.gz (opcional, apenas modo legado)")
    ap.add_argument("--out", default=str(ROOT / "build" / "sim_replay"), help="Pasta de saida dos prints e relatorio")
    ap.add_argument("--lab-v2", action="store_true", help="Modo Laboratorio v2 isolado (exige --serial emulator-* e --dir)")
    ap.add_argument("--serial", help="Serial ADB do emulador (obrigatorio em --lab-v2, deve comecar com emulator-)")
    ap.add_argument("--install-apk", action="store_true", help="Instala APK debug sem -g antes de rodar --lab-v2")
    args = ap.parse_args()

    if args.lab_v2:
        try:
            summary = run_lab_v2(
                serial=args.serial,
                shots_dir=args.dir,
                work_dir=Path(args.out),
                install_apk=args.install_apk,
            )
        except ValueError as e:
            print(f"[ERRO LAB-V2] {e}", file=sys.stderr)
            sys.exit(2)
        print(f"Lab v2 concluido (isolado): {json.dumps(summary, ensure_ascii=False)}")
        return

    work_dir = Path(args.out)
    work_dir.mkdir(parents=True, exist_ok=True)
    if not args.dir:
        print(
            "[AVISO DE SEGURANCA] --dir omitido no modo legado: puxando prints do celular fisico via ADB pull. "
            "Para replay offline seguro sem tocar no celular, use --lab-v2 --serial emulator-5554 --dir <pasta>.",
            file=sys.stderr,
        )
    shots_dir = Path(args.dir) if args.dir else pull_from_phone(work_dir / "pulled")
    manifest = build_manifest_from_shots(shots_dir, work_dir)
    if not manifest:
        print("Nenhum print encontrado em", shots_dir)
        sys.exit(1)
    print(f"Preparadas {len(manifest)} cenas REAIS limpas para o Simulador Ao Vivo!")

    if args.zones and Path(args.zones).exists():
        shutil.copy2(args.zones, work_dir / "zones.json.gz")

    ensure_emulator()
    run_adb(EMU_SERIAL, "install", "-r", "-g", str(DEBUG_APK))
    run_adb(EMU_SERIAL, "shell", "appops", "set", PKG, "SYSTEM_ALERT_WINDOW", "allow")
    run_adb(EMU_SERIAL, "shell", "settings", "put", "secure", "immersive_mode_confirmations", "confirmed", check=False)
    run_adb(EMU_SERIAL, "shell", "rm", "-rf", DEV_SIM_DIR)
    run_adb(EMU_SERIAL, "shell", "mkdir", "-p", f"{DEV_SIM_DIR}/frames", f"{DEV_SIM_DIR}/out")
    if (work_dir / "zones.json.gz").exists():
        run_adb(EMU_SERIAL, "push", str(work_dir / "zones.json.gz"), f"{DEV_SIM_DIR}/zones.json.gz")
    run_adb(EMU_SERIAL, "push", str(work_dir / "manifest.json"), f"{DEV_SIM_DIR}/manifest.json")
    run_adb(EMU_SERIAL, "push", str(work_dir / "frames"), f"{DEV_SIM_DIR}/")

    run_adb(EMU_SERIAL, "shell", "am", "force-stop", PKG, check=False)
    time.sleep(0.4)
    run_adb(EMU_SERIAL, "shell", "am", "start", "-n", f"{PKG}/com.ligeirinho.filtrocorridas.sim.LiveSimulatorActivity",
            "--es", "sim_dir", DEV_SIM_DIR)

    def wait_remote(p, timeout=20.0):
        t0 = time.time()
        while time.time() - t0 < timeout:
            r = run_adb(EMU_SERIAL, "shell", f"[ -f '{p}' ] && cat '{p}'", check=False)
            if r.returncode == 0 and r.stdout.strip():
                return r.stdout
            time.sleep(0.25)
        return None

    if not wait_remote(f"{DEV_SIM_DIR}/out/ready.json"):
        raise RuntimeError("LiveSimulatorActivity nao ficou pronta")

    cap_dir = work_dir / "captures"
    cap_dir.mkdir(exist_ok=True)
    results = []
    for i, st in enumerate(manifest):
        if st.get("driverLat") is not None and st.get("driverLng") is not None:
            run_adb(EMU_SERIAL, "emu", "geo", "fix", f"{st['driverLng']:.6f}", f"{st['driverLat']:.6f}", check=False)
        run_adb(EMU_SERIAL, "shell", "am", "broadcast", "-a", f"{PKG}.SIM_STEP", "-p", PKG, "--ei", "index", str(i), check=False)
        raw = wait_remote(f"{DEV_SIM_DIR}/out/step_{i}.json", timeout=15.0)
        res = json.loads(raw) if raw else {"id": st["id"], "error": "timeout"}
        results.append(res)
        cap = run_adb(EMU_SERIAL, "exec-out", "screencap", "-p", check=False, binary=True)
        if cap.returncode == 0 and len(cap.stdout) > 5000:
            (cap_dir / f"{i:03d}_{st['id']}.png").write_bytes(cap.stdout)
        print(f"[{i+1:03d}/{len(manifest)}] {st['id']:28s} -> {res.get('decision', res.get('screenType'))} / {res.get('action', '-')}")

    run_adb(EMU_SERIAL, "shell", "am", "broadcast", "-a", f"{PKG}.SIM_FINISH", "-p", PKG, check=False)
    (work_dir / "results.json").write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"Concluido! Capturas salvas em: {cap_dir}")


if __name__ == "__main__":
    main()
