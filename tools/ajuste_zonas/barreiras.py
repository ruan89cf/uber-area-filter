# Baixa os tiles vetoriais z14 do OpenFreeMap (mesma fonte do app) na regiao das zonas e extrai as "barreiras":
# linha de trem, rios/canais e vias expressas. Uma borda ajustada nunca atravessa uma barreira.
import json, math, os, sys, time, urllib.request, gzip
import mapbox_vector_tile

sys.stdout.reconfigure(encoding="utf-8")
J = "C:/Users/RuanF/.claude/jobs/d09d6ec5/tmp"
CACHE = J + "/mvt"; os.makedirs(CACHE, exist_ok=True)
UA = {"User-Agent": "FiltroInteligente-previa-zonas/1.0"}
b = json.load(open(os.environ["TEMP"] + "/zonas_backups.json"))
zones = json.loads(b["c1729"]["map_zones_json"])
pts = [tuple(p[:2]) for z in zones for p in z["points"]] + [(z["centerLat"], z["centerLng"]) for z in zones if z["shape"] == "CIRCLE"]

tj = json.loads(urllib.request.urlopen(urllib.request.Request("https://tiles.openfreemap.org/planet", headers=UA), timeout=30).read())
TPL = tj["tiles"][0]
Z = 14
def txy(lat, lng):
    n = 2 ** Z
    return int((lng + 180) / 360 * n), int((1 - math.log(math.tan(math.radians(lat)) + 1 / math.cos(math.radians(lat))) / math.pi) / 2 * n)

# grupos separados (Rio e Caxias) para nao baixar o meio inteiro
groups = [[p for p in pts if p[0] < -22.82], [p for p in pts if p[0] >= -22.82]]
tiles = set()
for g in groups:
    if not g: continue
    la0, la1 = min(p[0] for p in g) - 0.006, max(p[0] for p in g) + 0.006
    ln0, ln1 = min(p[1] for p in g) - 0.006, max(p[1] for p in g) + 0.006
    x0, y0 = txy(la1, ln0); x1, y1 = txy(la0, ln1)
    tiles |= {(x, y) for x in range(x0, x1 + 1) for y in range(y0, y1 + 1)}
print("tiles:", len(tiles))

KEEP = {"rail", "motorway", "trunk"}
lines = []
for (x, y) in sorted(tiles):
    f = f"{CACHE}/{Z}_{x}_{y}.pbf"
    if not os.path.exists(f):
        data = urllib.request.urlopen(urllib.request.Request(TPL.format(z=Z, x=x, y=y), headers=UA), timeout=60).read()
        if data[:2] == b"\x1f\x8b": data = gzip.decompress(data)
        open(f, "wb").write(data); time.sleep(0.1)
    t = mapbox_vector_tile.decode(open(f, "rb").read())
    for lname in ("transportation", "waterway"):
        L = t.get(lname)
        if not L: continue
        ext = L.get("extent", 4096)
        for feat in L["features"]:
            props = feat.get("properties", {})
            cls = props.get("class", "")
            if lname == "transportation" and cls not in KEEP: continue
            if lname == "transportation" and cls == "rail" and props.get("subclass") not in (None, "rail", "light_rail"): continue
            if props.get("brunnel") == "tunnel": continue
            if lname == "waterway" and cls not in ("river", "canal"): continue
            geom = feat["geometry"]
            parts = [geom["coordinates"]] if geom["type"] == "LineString" else (geom["coordinates"] if geom["type"] == "MultiLineString" else [])
            for part in parts:
                ll = []
                for gx, gy in part:
                    # mapbox_vector_tile devolve y com origem embaixo (y_coord_down=False)
                    fx = (x + gx / ext) / 2 ** Z; fy = (y + (ext - gy) / ext) / 2 ** Z
                    lng = fx * 360 - 180
                    lat = math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * fy))))
                    ll.append((round(lat, 7), round(lng, 7)))
                if len(ll) >= 2:
                    lines.append({"tipo": cls if lname == "transportation" else "rio", "nome": props.get("name", ""), "pts": ll,
                                  "ponte": props.get("brunnel") == "bridge"})
json.dump(lines, open(J + "/zonas_ajuste/barreiras.json", "w", encoding="utf-8"), ensure_ascii=False)
from collections import Counter
print(Counter(l["tipo"] for l in lines))
