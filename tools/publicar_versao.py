"""Publica o APK de release no servidor (aparece no painel em Atualizacoes e chega aos usuarios).

Uso:
  python tools/publicar_versao.py --notas "O que mudou" [--obrigatoria] [--apk caminho.apk] [--escondida]

Le versionCode/versionName de app/build.gradle.kts, calcula o SHA-256, envia direto para o S3
por link temporario e libera a versao. --escondida envia sem liberar (voce libera no painel).
"""
import argparse
import hashlib
import json
import pathlib
import re
import shutil
import subprocess
import sys
import urllib.request

API = "https://d07z412uu9.execute-api.sa-east-1.amazonaws.com"
ROOT = pathlib.Path(__file__).resolve().parents[1]


def admin(path, body, token):
    req = urllib.request.Request(API + "/admin/api/" + path, data=json.dumps(body).encode(), method="POST",
                                 headers={"Content-Type": "application/json", "X-Admin-Token": token})
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return json.load(r)
    except urllib.error.HTTPError as e:
        return json.load(e)


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser()
    ap.add_argument("--notas", required=True)
    ap.add_argument("--obrigatoria", action="store_true")
    ap.add_argument("--escondida", action="store_true")
    ap.add_argument("--apk", default=str(ROOT / "app/build/outputs/apk/sideload/release/app-sideload-release.apk"))
    a = ap.parse_args()

    gradle_file = ROOT / "app/build.gradle.kts"
    gradle = gradle_file.read_text(encoding="utf-8")
    code = int(re.search(r"versionCode\s*=\s*(\d+)", gradle).group(1))
    name = re.search(r'versionName\s*=\s*"([^"]+)"', gradle).group(1)
    apk = pathlib.Path(a.apk)
    if not apk.exists():
        sys.exit(f"Erro: APK não encontrado em {apk}")
    # Evita publicar um APK antigo gerado antes da ultima alteracao em build.gradle.kts
    if apk.stat().st_mtime + 1 < gradle_file.stat().st_mtime:
        sys.exit("Erro: o APK é mais antigo que app/build.gradle.kts! Compile novamente (assembleSideloadRelease) antes de publicar.")
    # Se aapt2 existir no Android SDK, confere se o versionCode dentro do APK bate com o build.gradle.kts
    aapt2_hits = sorted(pathlib.Path.home().glob("AppData/Local/Android/Sdk/build-tools/*/aapt2.exe"))
    if aapt2_hits:
        try:
            out = subprocess.check_output([str(aapt2_hits[-1]), "dump", "badging", str(apk)], text=True, encoding="utf-8", errors="replace")
            m = re.search(r"versionCode='(\d+)'", out)
            if m and int(m.group(1)) != code:
                sys.exit(f"Erro: APK tem versionCode={m.group(1)}, mas build.gradle.kts tem versionCode={code}! Recompile antes de publicar.")
        except Exception:
            pass
    # Arquiva mapping.txt do R8 por versionCode (para desofuscar travamentos em producao)
    mapping_src = ROOT / "app/build/outputs/mapping/sideloadRelease/mapping.txt"
    if mapping_src.exists():
        mapping_dir = ROOT / "dist/mappings"
        mapping_dir.mkdir(parents=True, exist_ok=True)
        shutil.copy2(mapping_src, mapping_dir / f"mapping-v{code}-{name}.txt")
        print(f"Mapping R8 salvo em dist/mappings/mapping-v{code}-{name}.txt")
    data = apk.read_bytes()
    sha = hashlib.sha256(data).hexdigest()
    token = (ROOT / "server/secrets/admin_token.txt").read_text().strip()
    print(f"Versão {name} ({code}) · {len(data) / 1048576:.1f} MB · {'OBRIGATÓRIA' if a.obrigatoria else 'opcional'}")

    j = admin("version-new", {"versionCode": code, "versionName": name, "notes": a.notas,
                              "mandatory": a.obrigatoria, "sha256": sha, "replace": True}, token)
    if not j.get("ok"):
        sys.exit("Erro: " + j.get("message", str(j)))
    put = urllib.request.Request(j["uploadUrl"], data=data, method="PUT")
    with urllib.request.urlopen(put, timeout=600) as r:
        if r.status >= 300:
            sys.exit(f"Falha no envio ({r.status})")
    j = admin("version-done", {"versionCode": code, "sha256": sha, "active": not a.escondida}, token)
    if not j.get("ok"):
        sys.exit("Erro: " + j.get("message", str(j)))
    print("Publicada" + (" (escondida: libere no painel)" if a.escondida else " e liberada para os usuários."))


if __name__ == "__main__":
    main()
