"""Baixa o CNEFE 2022 do IBGE do BRASIL TODO (27 arquivos, um por estado) e gera o indice v2:

  <out>/<UF>/<bloco 00..ff>.json.gz   (256 blocos por estado, pelo nome da rua)
  <out>/municipios.json               (codigo -> nome, UF e centro da cidade)
  <out>/manifest.json

Cada bloco: { nucleo_da_rua: [ {c: cod_municipio, t: tipo, s: nome, d: bairro, b: [o,s,l,n], p: [[num, lat, lng], ...]} ] }
So entram coordenadas de ALTA precisao (NV_GEO_COORD 1 e 2: GPS no proprio imovel).
Numero que aparece espalhado por mais de 200 m na mesma rua/bairro e descartado (seguranca).

Como as linhas do IBGE nao vem agrupadas por cidade, cada estado e feito em 2 passos:
 1) le o arquivo uma vez e separa cada endereco num arquivo temporario por bloco (memoria baixa);
 2) junta bloco por bloco.

Uso:
  python -I tools/build_cnefe_brasil.py [--out app/build/cnefe_index_v2] [--raw app/build/cnefe_raw_uf] [--uf RJ,SP] [--keep]
"""
import argparse
import collections
import csv
import gzip
import io
import json
import math
import pathlib
import re
import sys
import time
import urllib.request
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
import build_cnefe_index as v1  # mesma normalizacao de rua do indice que ja esta no servidor  # noqa: E402

BASE = "https://ftp.ibge.gov.br/Cadastro_Nacional_de_Enderecos_para_Fins_Estatisticos/Censo_Demografico_2022/Arquivos_CNEFE/CSV/"
UA = {"User-Agent": "FiltroInteligente-CNEFE-Builder/1.0"}
UFS = [
    ("11", "RO"), ("12", "AC"), ("13", "AM"), ("14", "RR"), ("15", "PA"), ("16", "AP"), ("17", "TO"),
    ("21", "MA"), ("22", "PI"), ("23", "CE"), ("24", "RN"), ("25", "PB"), ("26", "PE"), ("27", "AL"), ("28", "SE"), ("29", "BA"),
    ("31", "MG"), ("32", "ES"), ("33", "RJ"), ("35", "SP"),
    ("41", "PR"), ("42", "SC"), ("43", "RS"),
    ("50", "MS"), ("51", "MT"), ("52", "GO"), ("53", "DF"),
]
SHARDS = 256
ALLOWED_NV_GEO = {"1", "2"}


def bucket256(core: str) -> str:
    h = 2166136261
    for b in core.encode("utf-8"):
        h ^= b
        h = (h * 16777619) & 0xFFFFFFFF
    return f"{h & (SHARDS - 1):02x}"


def fetch(url: str, timeout=120) -> bytes:
    last = None
    for attempt in range(4):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=timeout) as r:
                return r.read()
        except Exception as e:  # rede instavel: tenta de novo
            last = e
            time.sleep(3 * (attempt + 1))
    raise last


def download(url: str, dest: pathlib.Path):
    if dest.exists() and dest.stat().st_size > 100_000:
        return dest
    tmp = dest.with_suffix(".tmp")
    for attempt in range(4):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=300) as r, open(tmp, "wb") as f:
                while True:
                    chunk = r.read(1 << 20)
                    if not chunk:
                        break
                    f.write(chunk)
            tmp.replace(dest)
            return dest
        except Exception:
            time.sleep(5 * (attempt + 1))
    raise RuntimeError(f"nao consegui baixar {url}")


def city_names(code: str, sigla: str) -> dict:
    """Nome de cada cidade pela lista de arquivos do IBGE ("3301702_DUQUE_DE_CAXIAS.zip")."""
    html = fetch(f"{BASE}Municipio/{code}_{sigla}/").decode("utf-8", "replace")
    out = {}
    for cod, name in re.findall(r'href="(\d{7})_([^"]+)\.zip"', html):
        out[cod] = v1.title_case_pt(name.replace("_", " "))
    return out


def build_uf(code: str, sigla: str, zip_path: pathlib.Path, out_dir: pathlib.Path, names: dict, municipios: dict):
    t0 = time.time()
    tmp_dir = out_dir / "_tmp" / sigla
    tmp_dir.mkdir(parents=True, exist_ok=True)
    handles = {}
    rows = kept = 0
    cent = collections.defaultdict(lambda: [0.0, 0.0, 0])

    # ---------- passo 1: separa cada endereco no seu bloco
    with zipfile.ZipFile(zip_path) as zf:
        name = next(n for n in zf.namelist() if n.lower().endswith(".csv"))
        with zf.open(name) as raw:
            reader = csv.reader(io.TextIOWrapper(raw, encoding="utf-8-sig", errors="replace", newline=""), delimiter=";")
            head = next(reader)
            ix = {h: i for i, h in enumerate(head)}
            iM, iNv, iLa, iLo = ix["COD_MUNICIPIO"], ix["NV_GEO_COORD"], ix["LATITUDE"], ix["LONGITUDE"]
            iTp, iTi, iNo, iNu, iLoc = ix["NOM_TIPO_SEGLOGR"], ix["NOM_TITULO_SEGLOGR"], ix["NOM_SEGLOGR"], ix["NUM_ENDERECO"], ix["DSC_LOCALIDADE"]
            for row in reader:
                rows += 1
                if row[iNv].strip() not in ALLOWED_NV_GEO:
                    continue
                lat = v1.parse_float(row[iLa]); lng = v1.parse_float(row[iLo])
                if lat is None or lng is None or not (-34.0 <= lat <= 5.5 and -74.5 <= lng <= -28.5):
                    continue
                nome = row[iNo].strip()
                if not nome:
                    continue
                full = " ".join(p for p in (row[iTp].strip(), row[iTi].strip(), nome) if p)
                sk = v1.street_key_of(full)
                if sk is None:
                    continue
                stype, core = sk
                muni = row[iM].strip()
                c = cent[muni]; c[0] += lat; c[1] += lng; c[2] += 1
                d_raw = row[iLoc].strip()
                num = row[iNu].strip()
                num_i = int(num) if num.isdigit() and 1 <= int(num) <= 99999 else -1
                b = bucket256(core)
                h = handles.get(b)
                if h is None:
                    h = handles[b] = open(tmp_dir / f"{b}.tsv", "w", encoding="utf-8")
                h.write(f"{muni}\t{core}\t{stype or ''}\t{v1.normalize_loose(d_raw)}\t{d_raw}\t{full}\t{num_i}\t{lat:.6f}\t{lng:.6f}\n")
                kept += 1
    for h in handles.values():
        h.close()

    # ---------- passo 2: junta cada bloco (rua + bairro + cidade) e grava
    uf_dir = out_dir / sigla
    uf_dir.mkdir(parents=True, exist_ok=True)
    points = dropped = groups_n = 0
    size = 0
    for i in range(SHARDS):
        b = f"{i:02x}"
        groups = {}
        f = tmp_dir / f"{b}.tsv"
        if f.exists():
            with open(f, encoding="utf-8") as fh:
                for line in fh:
                    muni, core, stype, dnorm, d_raw, full, num_i, lat, lng = line.rstrip("\n").split("\t")
                    lat = float(lat); lng = float(lng); num_i = int(num_i)
                    key = (muni, core, stype, dnorm)
                    g = groups.get(key)
                    if g is None:
                        g = groups[key] = {"s": v1.title_case_pt(full), "d": v1.title_case_pt(d_raw) if d_raw else "",
                                           "t": stype, "bb": [lng, lat, lng, lat], "n": {}}
                    else:
                        bb = g["bb"]
                        if lng < bb[0]: bb[0] = lng
                        if lat < bb[1]: bb[1] = lat
                        if lng > bb[2]: bb[2] = lng
                        if lat > bb[3]: bb[3] = lat
                    if num_i > 0:
                        a = g["n"].get(num_i)
                        if a is None:
                            g["n"][num_i] = [lat, lng, 1, lat, lat, lng, lng]
                        else:
                            a[0] += lat; a[1] += lng; a[2] += 1
                            if lat < a[3]: a[3] = lat
                            if lat > a[4]: a[4] = lat
                            if lng < a[5]: a[5] = lng
                            if lng > a[6]: a[6] = lng
            f.unlink()
        shard = collections.defaultdict(list)
        for (muni, core, _st, _dn), g in groups.items():
            pts = []
            for n in sorted(g["n"]):
                sl, sg, cnt, mila, mala, milo, malo = g["n"][n]
                if cnt > 1 and v1.haversine_m(mila, milo, mala, malo) > 200.0:
                    dropped += 1
                    continue
                pts.append([n, round(sl / cnt, 5), round(sg / cnt, 5)])
            points += len(pts)
            shard[core].append({"c": int(muni), "t": g["t"], "s": g["s"], "d": g["d"],
                                "b": [round(x, 5) for x in g["bb"]], "p": pts})
        groups_n += len(groups)
        data = gzip.compress(json.dumps(shard, ensure_ascii=False, separators=(",", ":")).encode("utf-8"), compresslevel=9)
        (uf_dir / f"{b}.json.gz").write_bytes(data)
        size += len(data)
    for muni, (sl, sg, cnt) in cent.items():
        municipios[muni] = {"n": names.get(muni, muni), "uf": sigla, "lat": round(sl / cnt, 5), "lng": round(sg / cnt, 5)}
    print(f"  {sigla}: linhas={rows:,} alta_precisao={kept:,} ruas/bairros={groups_n:,} numeros={points:,} "
          f"descartados={dropped:,} tamanho={size / 1048576:.1f} MB ({time.time() - t0:.0f}s)", flush=True)
    return {"rows": rows, "kept": kept, "groups": groups_n, "points": points, "bytes": size}


def run_uf(job):
    """Um estado inteiro (roda num processo separado quando --workers > 1)."""
    code, sigla, out, raw, keep = job
    print(f"=== {sigla}: baixando...", flush=True)
    zp = download(f"{BASE}UF/{code}_{sigla}.zip", pathlib.Path(raw) / f"{code}_{sigla}.zip")
    names = city_names(code, sigla)
    munis = {}
    stats = build_uf(code, sigla, zp, pathlib.Path(out), names, munis)
    if not keep:
        zp.unlink()
    return sigla, stats, munis


# Tamanho aproximado de cada estado (MB do ZIP do IBGE): os maiores comecam primeiro
UF_SIZE = {"SP": 1031, "MG": 512, "BA": 379, "RJ": 322, "RS": 235, "PR": 230, "PE": 144, "CE": 132, "GO": 115,
           "SC": 113, "PA": 98, "MA": 74, "ES": 39, "PB": 38, "MT": 36, "PI": 33, "RN": 32, "AM": 28, "MS": 28,
           "AL": 27, "SE": 19, "DF": 18, "RO": 15, "TO": 14, "AC": 6, "AP": 5, "RR": 4}


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(ROOT / "app/build/cnefe_index_v2"))
    ap.add_argument("--raw", default=str(ROOT / "app/build/cnefe_raw_uf"))
    ap.add_argument("--uf", default="", help="so estes estados (ex.: RJ,SP)")
    ap.add_argument("--keep", action="store_true", help="manter os ZIPs baixados")
    ap.add_argument("--workers", type=int, default=1, help="quantos estados ao mesmo tempo")
    a = ap.parse_args()
    if a.workers > 1:
        return main_parallel(a)
    out = pathlib.Path(a.out); raw = pathlib.Path(a.raw)
    out.mkdir(parents=True, exist_ok=True); raw.mkdir(parents=True, exist_ok=True)
    only = {s.strip().upper() for s in a.uf.split(",") if s.strip()}
    mfile = out / "municipios.json"
    municipios = json.loads(mfile.read_text(encoding="utf-8")) if mfile.exists() else {}
    manifest_f = out / "manifest.json"
    manifest = json.loads(manifest_f.read_text(encoding="utf-8")) if manifest_f.exists() else {
        "version": 2, "source": "IBGE Censo Demografico 2022 - CNEFE", "nvGeoCoordAllowed": sorted(ALLOWED_NV_GEO),
        "shardsPerUf": SHARDS, "ufs": {}}
    for code, sigla in UFS:
        if only and sigla not in only:
            continue
        if sigla in manifest["ufs"] and (out / sigla / "ff.json.gz").exists():
            print(f"  {sigla}: ja feito", flush=True)
            continue
        print(f"=== {sigla}: baixando...", flush=True)
        zp = download(f"{BASE}UF/{code}_{sigla}.zip", raw / f"{code}_{sigla}.zip")
        names = city_names(code, sigla)
        manifest["ufs"][sigla] = build_uf(code, sigla, zp, out, names, municipios)
        mfile.write_text(json.dumps(municipios, ensure_ascii=False), encoding="utf-8")
        manifest_f.write_text(json.dumps(manifest, ensure_ascii=False, indent=1), encoding="utf-8")
        if not a.keep:
            zp.unlink()
    tot = manifest["ufs"].values()
    print(f"\nPRONTO: {len(manifest['ufs'])} estados | {sum(x['kept'] for x in tot):,} enderecos de alta precisao | "
          f"{sum(x['points'] for x in tot):,} numeros | {sum(x['bytes'] for x in tot) / 1048576:.0f} MB | cidades: {len(municipios):,}")


def main_parallel(a):
    import multiprocessing as mp
    out = pathlib.Path(a.out); raw = pathlib.Path(a.raw)
    out.mkdir(parents=True, exist_ok=True); raw.mkdir(parents=True, exist_ok=True)
    only = {s.strip().upper() for s in a.uf.split(",") if s.strip()}
    mfile = out / "municipios.json"
    manifest_f = out / "manifest.json"
    municipios = json.loads(mfile.read_text(encoding="utf-8")) if mfile.exists() else {}
    manifest = json.loads(manifest_f.read_text(encoding="utf-8")) if manifest_f.exists() else {
        "version": 2, "source": "IBGE Censo Demografico 2022 - CNEFE", "nvGeoCoordAllowed": sorted(ALLOWED_NV_GEO),
        "shardsPerUf": SHARDS, "ufs": {}}
    jobs = [(code, sigla, str(out), str(raw), a.keep) for code, sigla in UFS
            if (not only or sigla in only) and not (sigla in manifest["ufs"] and (out / sigla / "ff.json.gz").exists())]
    jobs.sort(key=lambda j: -UF_SIZE.get(j[1], 0))
    t0 = time.time()
    with mp.Pool(processes=a.workers) as pool:
        for sigla, stats, munis in pool.imap_unordered(run_uf, jobs):
            manifest["ufs"][sigla] = stats
            municipios.update(munis)
            mfile.write_text(json.dumps(municipios, ensure_ascii=False), encoding="utf-8")
            manifest_f.write_text(json.dumps(manifest, ensure_ascii=False, indent=1), encoding="utf-8")
            print(f"  ({len(manifest['ufs'])}/27 estados prontos, {time.time() - t0:.0f}s)", flush=True)
    tot = manifest["ufs"].values()
    print(f"\nPRONTO: {len(manifest['ufs'])} estados | {sum(x['kept'] for x in tot):,} enderecos de alta precisao | "
          f"{sum(x['points'] for x in tot):,} numeros | {sum(x['bytes'] for x in tot) / 1048576:.0f} MB | cidades: {len(municipios):,}")


if __name__ == "__main__":
    main()
