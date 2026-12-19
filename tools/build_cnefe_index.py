"""Baixa o CNEFE 2022 oficial do IBGE (somente Rio de Janeiro e Duque de Caxias) e gera um indice
compactado por blocos (.json.gz) contendo APENAS coordenadas de alta precisao (NV_GEO_COORD 1 e 2).

Uso:
  python tools/build_cnefe_index.py [--out app/build/cnefe_index] [--raw app/build/cnefe_raw]

Dados abertos do IBGE (Censo Demografico 2022 - CNEFE):
  https://ftp.ibge.gov.br/Cadastro_Nacional_de_Enderecos_para_Fins_Estatisticos/Censo_Demografico_2022/Arquivos_CNEFE/CSV/Municipio/33_RJ/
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
import unicodedata
import urllib.request
import zipfile

BASE_URL = (
    "https://ftp.ibge.gov.br/Cadastro_Nacional_de_Enderecos_para_Fins_Estatisticos/"
    "Censo_Demografico_2022/Arquivos_CNEFE/CSV/Municipio/33_RJ/"
)

CITIES = [
    ("3301702_DUQUE_DE_CAXIAS.zip", "duque-de-caxias", "Duque de Caxias"),
    ("3304557_RIO_DE_JANEIRO.zip", "rio-de-janeiro", "Rio de Janeiro"),
]

# Apenas coordenadas de alta precisao do IBGE CNEFE 2022:
# 1 = Endereco - coordenada original do Censo 2022 (GPS coletado no imovel)
# 2 = Endereco - coordenada modificada (multiplas unidades no mesmo numero)
ALLOWED_NV_GEO = {"1", "2"}
NUM_SHARDS = 64

STREET_TYPE_CANON = {
    "rua": "rua", "r": "rua",
    "avenida": "avenida", "av": "avenida", "avda": "avenida",
    "estrada": "estrada", "estr": "estrada", "est": "estrada",
    "travessa": "travessa", "tv": "travessa", "trav": "travessa",
    "praca": "praca", "pca": "praca", "pc": "praca",
    "largo": "largo", "lgo": "largo",
    "alameda": "alameda", "al": "alameda",
    "rodovia": "rodovia", "rod": "rodovia",
    "beco": "beco",
    "viela": "viela",
    "via": "via",
    "ladeira": "ladeira", "ld": "ladeira",
    "servidao": "servidao",
    "caminho": "caminho",
}

TITLE_EXPANSIONS = {
    "dr": "doutor", "dra": "doutora", "drq": "doutora",
    "eng": "engenheiro", "enq": "engenheiro", "engo": "engenheiro",
    "prof": "professor", "profa": "professora",
    "cel": "coronel", "gen": "general", "mal": "marechal",
    "alm": "almirante", "brig": "brigadeiro", "brg": "brigadeiro",
    "cmte": "comandante", "comte": "comandante", "comdte": "comandante", "cmdte": "comandante",
    "pref": "prefeito", "mons": "monsenhor", "pres": "presidente",
    "sen": "senador", "dep": "deputado", "des": "desembargador",
    "cap": "capitao", "ten": "tenente",
    "sgt": "sargento", "srg": "sargento", "srq": "sargento", "sr9": "sargento", "sarg": "sargento",
    "sd": "soldado", "maj": "major", "pe": "padre",
    "sta": "santa", "sto": "santo", "sra": "senhora", "nsa": "nossa", "n": "nossa",
    "visc": "visconde", "cons": "conselheiro", "min": "ministro", "gov": "governador",
    "jr": "junior",
    "dom": "dom", "frei": "frei", "irma": "irma",
}

PHONETIC = {
    "souza": "sousa", "luiz": "luis", "braz": "bras", "teresa": "tereza",
    "walter": "valter", "waldir": "valdir", "ypiranga": "ipiranga", "rodriguez": "rodrigues",
}

CONNECTORS = {"da", "de", "do", "das", "dos", "e", "d"}


def strip_accents(s: str) -> str:
    nfd = unicodedata.normalize("NFD", s)
    return "".join(ch for ch in nfd if unicodedata.category(ch) != "Mn")


def normalize_loose(s: str) -> str:
    t = strip_accents(s).lower()
    t = re.sub(r"[^a-z0-9/ ]", " ", t)
    return re.sub(r"\s+", " ", t).strip()


def street_key_of(name: str):
    tokens = [t for t in normalize_loose(name.replace(".", ". ")).split(" ") if t]
    if not tokens:
        return None
    stype = None
    start = 0
    if tokens[0] in STREET_TYPE_CANON and len(tokens) >= 2:
        stype = STREET_TYPE_CANON[tokens[0]]
        start = 1
    core_tokens = []
    for tok in tokens[start:]:
        tok = TITLE_EXPANSIONS.get(tok, tok)
        tok = PHONETIC.get(tok, tok)
        if tok not in CONNECTORS:
            core_tokens.append(tok)
    core = " ".join(core_tokens).strip()
    if len(core) < 3:
        return None
    return stype, core


def fnv1a_bucket(core: str) -> str:
    h = 2166136261
    for b in core.encode("utf-8"):
        h ^= b
        h = (h * 16777619) & 0xFFFFFFFF
    return f"{h & (NUM_SHARDS - 1):02x}"


def title_case_pt(s: str) -> str:
    lower_words = {"da", "de", "do", "das", "dos", "e"}
    parts = re.sub(r"\s+", " ", s.strip()).split(" ")
    out = []
    for i, w in enumerate(parts):
        lw = w.lower()
        if i > 0 and lw in lower_words:
            out.append(lw)
        else:
            out.append(lw[:1].upper() + lw[1:] if lw else "")
    return " ".join(out)


def haversine_m(lat1: float, lng1: float, lat2: float, lng2: float) -> float:
    r = 6371000.0
    dlat = math.radians(lat2 - lat1)
    dlng = math.radians(lng2 - lng1)
    a = (
        math.sin(dlat / 2) ** 2
        + math.cos(math.radians(lat1)) * math.cos(math.radians(lat2)) * math.sin(dlng / 2) ** 2
    )
    return 2 * r * math.atan2(math.sqrt(a), math.sqrt(max(0.0, 1.0 - a)))


def download_zip(filename: str, raw_dir: pathlib.Path) -> pathlib.Path:
    raw_dir.mkdir(parents=True, exist_ok=True)
    dest = raw_dir / filename
    if dest.exists() and dest.stat().st_size > 1_000_000:
        print(f"  [cache] usando {dest.name} ({dest.stat().st_size / 1048576:.1f} MB)")
        return dest
    url = BASE_URL + filename
    print(f"  [download] {url} ...")
    tmp = dest.with_suffix(".tmp")
    req = urllib.request.Request(url, headers={"User-Agent": "FiltroInteligente-CNEFE-Builder/1.0"})
    with urllib.request.urlopen(req, timeout=180) as resp, open(tmp, "wb") as f:
        while True:
            chunk = resp.read(256 * 1024)
            if not chunk:
                break
            f.write(chunk)
    tmp.replace(dest)
    print(f"  [ok] baixado {dest.name} ({dest.stat().st_size / 1048576:.1f} MB)")
    return dest


def parse_float(v: str):
    if not v:
        return None
    try:
        x = float(v.replace(",", ".").strip())
        return x if math.isfinite(x) else None
    except ValueError:
        return None


def build_city(zip_path: pathlib.Path, city_slug: str, city_display: str, out_dir: pathlib.Path):
    print(f"\n=== Processando {city_display} ({zip_path.name}) ===")
    total_rows = 0
    kept_rows = 0
    skipped_low_prec = 0

    # (core, stype, district_norm) -> {
    #   "display": str, "district": str, "stype": str,
    #   "bbox": [w, s, e, n],
    #   "nums": { num_int: [sum_lat, sum_lng, count, min_lat, max_lat, min_lng, max_lng] }
    # }
    groups = {}

    with zipfile.ZipFile(zip_path, "r") as zf:
        csv_names = [n for n in zf.namelist() if n.lower().endswith(".csv")]
        if not csv_names:
            raise RuntimeError(f"Nenhum CSV dentro de {zip_path}")
        with zf.open(csv_names[0], "r") as raw_stream:
            text_stream = io.TextIOWrapper(raw_stream, encoding="utf-8-sig", errors="replace", newline="")
            reader = csv.DictReader(text_stream, delimiter=";")
            for row in reader:
                total_rows += 1
                nv = (row.get("NV_GEO_COORD") or "").strip()
                if nv not in ALLOWED_NV_GEO:
                    skipped_low_prec += 1
                    continue

                lat = parse_float(row.get("LATITUDE") or "")
                lng = parse_float(row.get("LONGITUDE") or "")
                if lat is None or lng is None or not (-24.0 <= lat <= -20.5 and -45.5 <= lng <= -40.5):
                    continue

                tipo = (row.get("NOM_TIPO_SEGLOGR") or "").strip()
                titulo = (row.get("NOM_TITULO_SEGLOGR") or "").strip()
                nome = (row.get("NOM_SEGLOGR") or "").strip()
                if not nome:
                    continue
                full_raw = " ".join(p for p in (tipo, titulo, nome) if p)
                sk = street_key_of(full_raw)
                if sk is None:
                    continue
                stype, core = sk

                district_raw = (row.get("DSC_LOCALIDADE") or "").strip()
                district_disp = title_case_pt(district_raw) if district_raw else ""
                district_norm = normalize_loose(district_raw) if district_raw else ""

                gkey = (core, stype or "", district_norm)
                g = groups.get(gkey)
                if g is None:
                    g = {
                        "display": title_case_pt(full_raw),
                        "district": district_disp,
                        "stype": stype or "",
                        "bbox": [lng, lat, lng, lat],
                        "nums": {},
                    }
                    groups[gkey] = g
                else:
                    bb = g["bbox"]
                    if lng < bb[0]: bb[0] = lng
                    if lat < bb[1]: bb[1] = lat
                    if lng > bb[2]: bb[2] = lng
                    if lat > bb[3]: bb[3] = lat

                kept_rows += 1
                num_s = (row.get("NUM_ENDERECO") or "").strip()
                if num_s.isdigit():
                    num_i = int(num_s)
                    if 1 <= num_i <= 99999:
                        acc = g["nums"].get(num_i)
                        if acc is None:
                            g["nums"][num_i] = [lat, lng, 1, lat, lat, lng, lng]
                        else:
                            acc[0] += lat
                            acc[1] += lng
                            acc[2] += 1
                            if lat < acc[3]: acc[3] = lat
                            if lat > acc[4]: acc[4] = lat
                            if lng < acc[5]: acc[5] = lng
                            if lng > acc[6]: acc[6] = lng

    # Organiza em 64 shards por bucket de `core`
    shards = collections.defaultdict(lambda: collections.defaultdict(list))
    unique_numbers = 0
    dropped_spread = 0

    for (core, stype, _dnorm), g in groups.items():
        pts = []
        for num_i in sorted(g["nums"].keys()):
            slat, slng, cnt, min_la, max_la, min_ln, max_ln = g["nums"][num_i]
            # Se o mesmo numero espalhar mais de 200 m no mesmo bairro/rua, descarta por seguranca
            if cnt > 1 and haversine_m(min_la, min_ln, max_la, max_ln) > 200.0:
                dropped_spread += 1
                continue
            pts.append([num_i, round(slat / cnt, 5), round(slng / cnt, 5)])
        unique_numbers += len(pts)
        bb = [round(g["bbox"][0], 5), round(g["bbox"][1], 5), round(g["bbox"][2], 5), round(g["bbox"][3], 5)]
        entry = {
            "t": g["stype"],
            "s": g["display"],
            "d": g["district"],
            "b": bb,
            "p": pts,
        }
        shards[fnv1a_bucket(core)][core].append(entry)

    city_dir = out_dir / city_slug
    city_dir.mkdir(parents=True, exist_ok=True)
    total_gz_bytes = 0
    for b_idx in range(NUM_SHARDS):
        b_name = f"{b_idx:02x}"
        payload = json.dumps(shards.get(b_name, {}), ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        gz_bytes = gzip.compress(payload, compresslevel=9)
        (city_dir / f"{b_name}.json.gz").write_bytes(gz_bytes)
        total_gz_bytes += len(gz_bytes)

    stats = {
        "city": city_display,
        "slug": city_slug,
        "totalRows": total_rows,
        "keptHighPrecisionRows": kept_rows,
        "skippedLowPrecisionRows": skipped_low_prec,
        "streetDistrictGroups": len(groups),
        "uniqueNumberedPoints": unique_numbers,
        "droppedWideSpreadNumbers": dropped_spread,
        "totalGzipBytes": total_gz_bytes,
    }
    print(
        f"  linhas={total_rows:,} | alta_prec(NV 1,2)={kept_rows:,} | descartadas_baixa_prec={skipped_low_prec:,}\n"
        f"  ruas/bairros={len(groups):,} | numeros_unicos={unique_numbers:,} | descartados_espalhados={dropped_spread:,}\n"
        f"  tamanho total ({NUM_SHARDS} shards .json.gz) = {total_gz_bytes / 1048576:.2f} MB"
    )
    return stats


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    root = pathlib.Path(__file__).resolve().parents[1]
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(root / "app/build/cnefe_index"))
    ap.add_argument("--raw", default=str(root / "app/build/cnefe_raw"))
    args = ap.parse_args()

    out_dir = pathlib.Path(args.out)
    raw_dir = pathlib.Path(args.raw)
    out_dir.mkdir(parents=True, exist_ok=True)

    manifest = {
        "version": 1,
        "source": "IBGE Censo Demografico 2022 - CNEFE",
        "nvGeoCoordAllowed": sorted(ALLOWED_NV_GEO),
        "shardsPerCity": NUM_SHARDS,
        "cities": {},
    }
    for fname, slug, disp in CITIES:
        zp = download_zip(fname, raw_dir)
        manifest["cities"][slug] = build_city(zp, slug, disp, out_dir)

    (out_dir / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"\nIndice CNEFE 2022 gravado em {out_dir}")


if __name__ == "__main__":
    main()
