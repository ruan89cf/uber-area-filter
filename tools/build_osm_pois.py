"""
Gera server/lambda/pois_osm.json.gz com estacoes (BRT, Trem SuperVia, Metro),
passarelas, UPAs, hospitais, clinicas, shoppings, mercados, universidades e pracas
da Regiao Metropolitana do Rio de Janeiro direto do OpenStreetMap (custo R$ 0).
"""
import gzip, json, os, re, unicodedata, urllib.request, urllib.parse

# Regiao Metropolitana do Rio de Janeiro (inclui Rio, Caxias, Nova Iguacu, SJM, Nilopolis, Belford Roxo, Niteroi, SG)
BBOX = "-23.08,-43.80,-22.50,-42.95"

# Consultas indexadas por tag (rapidas: < 5s cada, sem regex global em todos os elementos)
QUERIES = [
    f"""[out:json][timeout:45];
(
  nwr["railway"="station"]({BBOX});
  nwr["railway"="halt"]({BBOX});
  nwr["railway"="subway_entrance"]({BBOX});
  nwr["public_transport"="station"]({BBOX});
  nwr["amenity"="bus_station"]({BBOX});
  node["highway"="bus_stop"]["name"~"BRT|Estação|Estacao|Terminal|Passarela",i]({BBOX});
);
out center tags;""",
    f"""[out:json][timeout:45];
(
  nwr["amenity"="hospital"]({BBOX});
  nwr["amenity"="clinic"]({BBOX});
  nwr["amenity"="fire_station"]({BBOX});
  nwr["amenity"="university"]({BBOX});
  nwr["amenity"="college"]({BBOX});
  nwr["shop"="mall"]({BBOX});
  nwr["shop"="supermarket"]({BBOX});
  nwr["shop"="department_store"]({BBOX});
  nwr["place"="square"]["name"]({BBOX});
  way["bridge"="yes"]["name"~"Passarela",i]({BBOX});
);
out center tags;"""
]

ENDPOINTS = [
    "https://overpass-api.de/api/interpreter",
    "https://overpass.kumi.systems/api/interpreter",
    "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
]

def fetch_overpass():
    all_els = []
    for idx, q in enumerate(QUERIES, 1):
        data = urllib.parse.urlencode({"data": q}).encode("utf-8")
        ok = False
        for ep in ENDPOINTS:
            try:
                print(f"Lote {idx}/{len(QUERIES)} em {ep} ...")
                req = urllib.request.Request(ep, data=data, headers={"User-Agent": "LigeirinhoOSMBuilder/1.0"})
                with urllib.request.urlopen(req, timeout=55) as r:
                    res = json.loads(r.read().decode("utf-8"))
                    els = res.get("elements", [])
                    print(f"  -> {len(els)} elementos")
                    all_els.extend(els)
                    ok = True
                    break
            except Exception as e:
                print(f"  Falhou em {ep}: {e}")
        if not ok:
            raise RuntimeError(f"Nenhum servidor Overpass respondeu no lote {idx}")
    return {"elements": all_els}

def norm(s):
    s = unicodedata.normalize("NFD", s or "")
    s = "".join(c for c in s if unicodedata.category(c) != "Mn")
    return re.sub(r"[^a-z0-9]+", " ", s.lower()).strip()

def infer_cat(tags):
    if tags.get("railway") in ("station", "halt", "subway_entrance") or tags.get("public_transport") == "station" or tags.get("amenity") == "bus_station" or tags.get("highway") == "bus_stop":
        return "transit"
    if tags.get("amenity") in ("hospital", "clinic"):
        return "health"
    if tags.get("shop") in ("mall", "supermarket", "department_store"):
        return "shop"
    if tags.get("amenity") in ("university", "college"):
        return "edu"
    if tags.get("amenity") == "fire_station":
        return "civic"
    return "place"

def main():
    raw = fetch_overpass()
    els = raw.get("elements", [])
    print(f"Elementos brutos recebidos: {len(els)}")
    seen = set()
    rows = []
    for el in els:
        tags = el.get("tags") or {}
        name = (tags.get("name") or "").strip()
        if len(name) < 3:
            continue
        lat = el.get("lat") if "lat" in el else (el.get("center") or {}).get("lat")
        lng = el.get("lon") if "lon" in el else (el.get("center") or {}).get("lon")
        if lat is None or lng is None:
            continue
        alt = (tags.get("alt_name") or tags.get("short_name") or tags.get("official_name") or "").strip()
        suburb = (tags.get("addr:suburb") or tags.get("addr:neighbourhood") or "").strip()
        street = (tags.get("addr:street") or "").strip()
        cat = infer_cat(tags)
        # Deduplica por nome normalizado + grade ~150m
        key = (norm(name), round(lat * 700), round(lng * 700))
        if key in seen:
            continue
        seen.add(key)
        # Formato compacto: [name, alt, suburb, street, lat, lng, cat]
        rows.append([name, alt, suburb, street, round(lat, 5), round(lng, 5), cat])

    out_path = os.path.join("server", "lambda", "pois_osm.json.gz")
    with gzip.open(out_path, "wt", encoding="utf-8", compresslevel=9) as fh:
        json.dump(rows, fh, ensure_ascii=False, separators=(",", ":"))
    size_kb = os.path.getsize(out_path) / 1024.0
    print(f"Salvo {len(rows)} POIs unicos em {out_path} ({size_kb:.1f} KB)")

if __name__ == "__main__":
    main()
