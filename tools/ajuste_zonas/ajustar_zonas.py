# Ajusta as bordas das zonas do motorista para incluir as ruas que ele quis marcar.
# Regra (so AUMENTA, nunca corta):
#  1) Em cada lado da zona, acha a rua que o lado segue (a que corre junto da linha por boa parte dela) e
#     inclui os dois lados dessa rua (menos vias expressas como a Av. Brasil: so o lado de dentro).
#  2) Ruas quase inteiras dentro (>= 75%) com pontinha fora (ate 60 m) entram inteiras.
#  3) Cada endereco incluido fica a pelo menos 45 m da borda (o app exige 40 m para aceitar numero exato).
#  4) Nunca avanca para bairros que hoje estao fora (cobertura < 15%): Mare, Alemao, Bras de Pina etc.
import json, gzip, glob, math, os, sys, unicodedata, collections
from shapely.geometry import Polygon, Point, LineString, mapping
from shapely.ops import unary_union

sys.stdout.reconfigure(encoding="utf-8")
ROOT = "C:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter"
OUT = "C:/Users/RuanF/.claude/jobs/d09d6ec5/tmp/zonas_ajuste"
os.makedirs(OUT, exist_ok=True)
TARGET = 43.0      # profundidade desejada (o app aceita numero exato a partir de 40 m)
SIMPLIFY = float(os.environ.get("SIMPLIFY", "9"))
DISK = TARGET + SIMPLIFY + 1.0  # raio que garante TARGET mesmo depois de simplificar (uma vez, ate SIMPLIFY m)
EXPRESS = ("avenida brasil", "linha amarela", "governador carlos lacerda", "linha vermelha",
           "presidente joao goulart", "washington luiz", "rodovia", "viaduto", "passarela", "via expressa")

BLOCKED = ("uranos", "noguchi", "beira mar", "leopoldo bulhoes", "washington luiz", "vila operaria", "caxias shopping")

def norm(s):
    s = unicodedata.normalize("NFD", s or "").encode("ascii", "ignore").decode().lower()
    return " ".join(s.split())

b = json.load(open(os.environ["TEMP"] + "/zonas_backups.json"))
cur = json.loads(b["atual"]["map_zones_json"])
old = json.loads(b["c1729"]["map_zones_json"])
names_cur = {z["name"] for z in cur}
zones = cur + [z for z in old if z["name"] not in names_cur]   # Zona 1-3 atuais + Zona 4-6 das 17:29

allpts = [tuple(p[:2]) for z in zones for p in z["points"]] + [(z["centerLat"], z["centerLng"]) for z in zones if z["shape"] == "CIRCLE"]
lat0 = sum(p[0] for p in allpts) / len(allpts)
lng0 = sum(p[1] for p in allpts) / len(allpts)
KX = 111320 * math.cos(math.radians(lat0)); KY = 110574.0
def xy(lat, lng): return ((lng - lng0) * KX, (lat - lat0) * KY)
def ll(x, y): return (lat0 + y / KY, lng0 + x / KX)

def zone_geom(z):
    if z["shape"] == "CIRCLE":
        x, y = xy(z["centerLat"], z["centerLng"])
        return Point(x, y).buffer(z["radiusMeters"], 64)
    g = Polygon([xy(p[0], p[1]) for p in z["points"]])
    return g if g.is_valid else g.buffer(0)

geoms = {z["name"]: zone_geom(z) for z in zones}
allowed = [z for z in zones if z["mode"] == "ALLOWED"]
U0 = unary_union([geoms[z["name"]] for z in allowed])
minx, miny, maxx, maxy = U0.bounds
pad = 500

# Enderecos do IBGE na regiao
pts = []  # (x, y, rua, bairro, numero)
for f in glob.glob(ROOT + "/app/build/cnefe_index/*/*.json.gz"):
    for core, es in json.loads(gzip.decompress(open(f, "rb").read())).items():
        for e in es:
            for n, la, ln in e["p"]:
                x, y = xy(la, ln)
                if minx - pad <= x <= maxx + pad and miny - pad <= y <= maxy + pad:
                    pts.append((x, y, e["s"], e.get("d") or "?", n))
print("enderecos na regiao:", len(pts))

# Cobertura por bairro (quanto de cada bairro ja esta dentro das zonas)
tot = collections.Counter(); ins = collections.Counter()
for x, y, s, d, n in pts:
    tot[d] += 1
    if U0.contains(Point(x, y)): ins[d] += 1
cover = {d: ins[d] / tot[d] for d in tot}
ok_bairro = {d for d in tot if cover[d] >= 0.15 and tot[d] >= 30 and not any(k in norm(d) for k in BLOCKED)}
def blocked_street(s): return any(k in norm(s) for k in BLOCKED)
# Enderecos de bairros que hoje estao fora e sao recusados (>= 40 m fora): a borda nova nao pode chegar a 40 m deles
from shapely.strtree import STRtree
def _d0(x, y):
    p = Point(x, y); d = U0.boundary.distance(p)
    return d if U0.contains(p) else -d
protect_pts = [Point(x, y) for x, y, s, d, n in pts if (d not in ok_bairro or blocked_street(s)) and _d0(x, y) <= -40]
PROTECT = unary_union([p.buffer(40 + SIMPLIFY + 1.5, 12) for p in protect_pts]) if protect_pts else None
print("enderecos protegidos (bairros de fora / ruas bloqueadas):", len(protect_pts))
# Barreiras (trem, rios, vias expressas): a borda nova nunca passa para o outro lado delas
_bar = json.load(open(OUT + "/barreiras.json", encoding="utf-8"))
_lines = unary_union([LineString([xy(a, c) for a, c in l["pts"]]) for l in _bar])
BARRIER = _lines.buffer(1.5, 4)
BARRIER_THIN = _lines.buffer(0.5, 2)
print("barreiras:", len(_bar))
print("bairros que podem crescer:", sorted(ok_bairro))

by_street = collections.defaultdict(list)
for i, p in enumerate(pts): by_street[p[2]].append(i)

def depth_u(geom, x, y):
    p = Point(x, y)
    d = geom.boundary.distance(p)
    return d if geom.contains(p) else -d

def depth(geom, x, y):
    p = Point(x, y)
    d = geom.exterior.distance(p) if geom.geom_type == "Polygon" else geom.boundary.distance(p)
    return d if geom.contains(p) else -d

report = {}
new_geoms = {}
WANTED = {}
for z in zones:
    name = z["name"]; G = geoms[name]
    if z["shape"] != "POLYGON" or z["mode"] != "ALLOWED":
        new_geoms[name] = G; report[name] = {"ruas": [], "obs": "círculo: mantido como está"}
        continue
    ring = list(G.exterior.coords)
    ccw = G.exterior.is_ccw
    want = set(); why = collections.defaultdict(set)
    # 1) rua seguida por cada lado
    for i in range(len(ring) - 1):
        (ax, ay), (bx, by) = ring[i], ring[i + 1]
        L = math.hypot(bx - ax, by - ay)
        if L < 25: continue
        ux, uy = (bx - ax) / L, (by - ay) / L
        nx, ny = (uy, -ux) if ccw else (-uy, ux)   # normal para fora
        cand = collections.defaultdict(list)
        for j, (x, y, s, d, n) in enumerate(pts):
            t = (x - ax) * ux + (y - ay) * uy
            if t < -15 or t > L + 15: continue
            sd = (x - ax) * nx + (y - ay) * ny
            if -60 <= sd <= 60: cand[s].append((t, sd, j))
        best = None
        for s, lst in cand.items():
            if len(lst) < 3: continue
            iv = sorted((max(0, t - 12), min(L, t + 12)) for t, _, _ in lst)
            cov = 0; cs, ce = iv[0]
            for a2, b2 in iv[1:]:
                if a2 > ce: cov += ce - cs; cs, ce = a2, b2
                else: ce = max(ce, b2)
            cov += ce - cs
            frac = cov / L
            med = sorted(sd for _, sd, _ in lst)[len(lst) // 2]
            if frac >= 0.45 and abs(med) <= 40 and (best is None or frac > best[0]):
                best = (frac, s, lst)
        if not best: continue
        frac, s, lst = best
        if blocked_street(s): continue
        express = any(k in norm(s) for k in EXPRESS)
        for t, sd, j in lst:
            if express and sd > 0: continue           # via expressa: so o lado de dentro
            if pts[j][3] not in ok_bairro and not G.contains(Point(pts[j][0], pts[j][1])): continue
            want.add(j); why[s].add("segue a borda")
    # 2) ruas quase inteiras dentro com pontinha fora
    for s, idxs in by_street.items():
        near = [j for j in idxs if G.distance(Point(pts[j][0], pts[j][1])) <= 400]
        if len(near) < 4: continue
        inside = [j for j in near if G.contains(Point(pts[j][0], pts[j][1]))]
        if len(inside) / len(near) < 0.75: continue
        if any(k in norm(s) for k in EXPRESS) or blocked_street(s): continue
        for j in near:
            if j in inside: continue
            if G.distance(Point(pts[j][0], pts[j][1])) <= 60 and pts[j][3] in ok_bairro:
                want.add(j); why[s].add("pontinha fora")
    # so precisa crescer onde o endereco ainda nao esta fundo o bastante (na uniao das zonas)
    need = [j for j in want if depth(U0, pts[j][0], pts[j][1]) < TARGET]
    WANTED[name] = need
    if need:
        disks = unary_union([Point(pts[j][0], pts[j][1]).buffer(DISK, 24) for j in need])
        grown = unary_union([G, disks]).buffer(22, 16).buffer(-22, 16)
        if PROTECT is not None:
            grown = unary_union([G, grown.difference(PROTECT)])
        if grown.geom_type == "MultiPolygon":
            grown = unary_union([g for g in grown.geoms if g.intersects(G) or g.distance(G) < 1])
        if grown.geom_type == "MultiPolygon":
            grown = max(grown.geoms, key=lambda g: g.area)
        grown = Polygon(grown.exterior)
        # so fica o crescimento do lado da zona (o que passou de trem/rio/via expressa sai)
        growth = grown.difference(G).difference(BARRIER)
        pieces = list(growth.geoms) if hasattr(growth, "geoms") else ([growth] if not growth.is_empty else [])
        keep = [pc for pc in pieces if pc.area > 30 and pc.distance(G) < 0.8]
        fin = unary_union([G] + keep).buffer(0.6, 4).buffer(-0.6, 4)
        fin = unary_union([fin, G])
        if fin.geom_type == "MultiPolygon":
            fin = max(fin.geoms, key=lambda g: g.area)
        fin = Polygon(fin.exterior)
        # menos pontos (mais facil de mexer no mapa), sem nunca cruzar trem/rio/via expressa e sem cortar a zona
        best = fin
        for tol in (SIMPLIFY, SIMPLIFY * 0.7, SIMPLIFY * 0.5, SIMPLIFY * 0.3, 1.5):
            cand = unary_union([Polygon(fin.exterior).simplify(tol, preserve_topology=True), G])
            if cand.geom_type != "Polygon":
                continue
            best = Polygon(cand.exterior); break
        new_geoms[name] = best
    else:
        new_geoms[name] = G
    added_streets = sorted({pts[j][2] for j in need})
    report[name] = {"ruas": added_streets, "motivos": {s: sorted(why[s]) for s in added_streets}, "enderecos": len(need)}

U1 = unary_union([new_geoms[z["name"]] for z in allowed])
# Verificacoes: so aumentou; enderecos desejados com folga; bairros proibidos nao ganharam enderecos
for z in zones:
    n = z["name"]; G0 = geoms[n]; G1 = new_geoms[n]
    grew = G1.area / G0.area - 1
    lost = G0.difference(G1).area
    report[n].update({"area_km2_antes": round(G0.area / 1e6, 3), "area_km2_depois": round(G1.area / 1e6, 3),
                      "cresceu_%": round(100 * grew, 1), "area_perdida_m2": round(lost, 1),
                      "pontos_antes": len(z["points"]), "pontos_depois": (len(G1.exterior.coords) - 1) if z["shape"] == "POLYGON" else 0})
def cls(dp): return "aceita" if dp >= 40 else ("rejeita" if dp <= -40 else "duvida")
trans = collections.defaultdict(collections.Counter); bad = collections.Counter()
for x, y, s, d, n in pts:
    a = cls(depth_u(U0, x, y)); c = cls(depth_u(U1, x, y))
    if a != c: trans[d][a + "->" + c] += 1
    if c == "aceita" and a != "aceita" and d not in ok_bairro: bad[(d, s)] += 1
print("\nMUDANCAS por bairro (aceita = >=40 m dentro; duvida = perto da borda; rejeita = >=40 m fora):")
for d, cc in sorted(trans.items(), key=lambda kv: -sum(kv[1].values())):
    print(f"  {d:26s} {'OK ' if d in ok_bairro else 'FORA'} {dict(cc)}")
print("bairros de fora que passariam a ACEITAR:", dict(bad) or "nenhum")
_want_all = [j for z in zones for j in WANTED.get(z["name"], [])]
_dmin = [depth_u(U1, pts[j][0], pts[j][1]) for j in _want_all]
print("enderecos desejados:", len(_want_all), "| ficam aceitos (>=40 m):", sum(1 for d in _dmin if d >= 40), "| ainda na duvida:", sum(1 for d in _dmin if d < 40))
gained = collections.Counter(); newly_in = collections.Counter()
shallow = 0
for x, y, s, d, n in pts:
    p = Point(x, y)
    a, c = U0.contains(p), U1.contains(p)
    if c and not a: newly_in[d] += 1
for d, c in newly_in.most_common(): gained[d] = c
print("enderecos que passam a ficar dentro, por bairro:", dict(gained))

# Saida: zonas no formato do app (lista de zonas), com os pontos novos
out_zones = []
for z in zones:
    z2 = dict(z)
    if z["shape"] == "POLYGON" and z["mode"] == "ALLOWED":
        coords = list(new_geoms[z["name"]].exterior.coords)[:-1]
        z2["points"] = [[round(ll(x, y)[0], 7), round(ll(x, y)[1], 7)] for x, y in coords]
    out_zones.append(z2)
json.dump(out_zones, open(OUT + "/zonas_novas.json", "w", encoding="utf-8"), ensure_ascii=False)
json.dump({"lat0": lat0, "lng0": lng0, "report": report, "ganho_por_bairro": dict(gained)},
          open(OUT + "/relatorio.json", "w", encoding="utf-8"), ensure_ascii=False, indent=1)
for n, r in report.items():
    print(f"\n{n}: {r.get('area_km2_antes')} -> {r.get('area_km2_depois')} km² (+{r.get('cresceu_%')}%), "
          f"pontos {r.get('pontos_antes')} -> {r.get('pontos_depois')}, perdeu {r.get('area_perdida_m2')} m²")
    if r.get("obs"): print("  ", r["obs"])
    for s in r.get("ruas", [])[:60]: print("   +", s, r["motivos"].get(s))
