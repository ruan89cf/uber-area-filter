# Desenha as zonas antigas (azul) e ajustadas (verde) sobre o mapa do OpenStreetMap (mesmo mapa usado no app).
import json, math, os, sys, io, time, urllib.request
from PIL import Image, ImageDraw, ImageFont

sys.stdout.reconfigure(encoding="utf-8")
J = "C:/Users/RuanF/.claude/jobs/d09d6ec5/tmp"
OUT = J + "/zonas_ajuste"
TILES = J + "/tiles"; os.makedirs(TILES, exist_ok=True)
b = json.load(open(os.environ["TEMP"] + "/zonas_backups.json"))
cur = json.loads(b["atual"]["map_zones_json"]); old = json.loads(b["c1729"]["map_zones_json"])
names = {z["name"] for z in cur}
before = {z["name"]: z for z in cur + [z for z in old if z["name"] not in names]}
after = {z["name"]: z for z in json.load(open(OUT + "/zonas_novas.json", encoding="utf-8"))}

def ring(z):
    if z["shape"] == "CIRCLE":
        la, ln, r = z["centerLat"], z["centerLng"], z["radiusMeters"]
        return [(la + r / 110574 * math.sin(a * math.pi / 32), ln + r / (111320 * math.cos(math.radians(la))) * math.cos(a * math.pi / 32)) for a in range(64)]
    return [tuple(p[:2]) for p in z["points"]]

def tile_xy(lat, lng, z):
    n = 2 ** z
    x = (lng + 180) / 360 * n
    y = (1 - math.log(math.tan(math.radians(lat)) + 1 / math.cos(math.radians(lat))) / math.pi) / 2 * n
    return x, y

def get_tile(z, x, y):
    f = f"{TILES}/{z}_{x}_{y}.png"
    if not os.path.exists(f):
        req = urllib.request.Request(f"https://tile.openstreetmap.org/{z}/{x}/{y}.png",
                                     headers={"User-Agent": "FiltroInteligente-previa-zonas/1.0"})
        for tent in range(4):
            try:
                data = urllib.request.urlopen(req, timeout=60).read(); break
            except Exception as e:
                print("tile", z, x, y, "tentativa", tent + 1, type(e).__name__); time.sleep(2 + 3 * tent)
        else:
            raise RuntimeError("tile falhou")
        open(f, "wb").write(data); time.sleep(0.1)
    return Image.open(f).convert("RGB")

def render(group, fname, title, max_px=1500):
    pts = [p for n in group for p in ring(after[n]) + ring(before[n])]
    la0, la1 = min(p[0] for p in pts), max(p[0] for p in pts)
    ln0, ln1 = min(p[1] for p in pts), max(p[1] for p in pts)
    padla, padln = 250 / 110574, 250 / 102000
    la0 -= padla; la1 += padla; ln0 -= padln; ln1 += padln
    z = 17
    while z > 12:
        x0, y0 = tile_xy(la1, ln0, z); x1, y1 = tile_xy(la0, ln1, z)
        if (x1 - x0) * 256 <= max_px and (y1 - y0) * 256 <= max_px * 1.4: break
        z -= 1
    x0, y0 = tile_xy(la1, ln0, z); x1, y1 = tile_xy(la0, ln1, z)
    tx0, ty0, tx1, ty1 = int(x0), int(y0), int(x1), int(y1)
    W, H = (tx1 - tx0 + 1) * 256, (ty1 - ty0 + 1) * 256
    base = Image.new("RGB", (W, H), "white")
    for tx in range(tx0, tx1 + 1):
        for ty in range(ty0, ty1 + 1):
            base.paste(get_tile(z, tx, ty), ((tx - tx0) * 256, (ty - ty0) * 256))
    # clareia o mapa para as linhas aparecerem
    base = Image.blend(base, Image.new("RGB", base.size, "white"), 0.25)
    def px(p):
        x, y = tile_xy(p[0], p[1], z)
        return ((x - tx0) * 256, (y - ty0) * 256)
    over = Image.new("RGBA", base.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(over)
    for n in group:
        d.polygon([px(p) for p in ring(after[n])], fill=(22, 163, 74, 70))
    for n in group:
        d.polygon([px(p) for p in ring(before[n])], fill=(255, 255, 255, 60))
    img = Image.alpha_composite(base.convert("RGBA"), over)
    d = ImageDraw.Draw(img)
    if os.environ.get("BARREIRAS"):
        for l in json.load(open(OUT + "/barreiras.json", encoding="utf-8")):
            d.line([px(p) for p in l["pts"]], fill=(220, 38, 38, 255) if l["tipo"] == "rail" else (147, 51, 234, 200), width=2)
    for n in group:
        a = [px(p) for p in ring(after[n])]; d.line(a + [a[0]], fill=(21, 128, 61, 255), width=5)
    for n in group:
        o = [px(p) for p in ring(before[n])]; d.line(o + [o[0]], fill=(37, 99, 235, 255), width=3)
    try:
        font = ImageFont.truetype("C:/Windows/Fonts/arialbd.ttf", 30); small = ImageFont.truetype("C:/Windows/Fonts/arial.ttf", 24)
    except Exception:
        font = small = ImageFont.load_default()
    for n in group:
        r = ring(after[n]); c = (sum(p[0] for p in r) / len(r), sum(p[1] for p in r) / len(r))
        x, y = px(c); d.text((x - 50, y - 15), n, fill=(17, 24, 39, 255), font=font, stroke_width=3, stroke_fill=(255, 255, 255, 255))
    # recorta a area util
    (cx0, cy0), (cx1, cy1) = px((la1, ln0)), px((la0, ln1))
    img = img.crop((int(cx0), int(cy0), int(cx1), int(cy1)))
    leg = Image.new("RGBA", (img.width, 92), (255, 255, 255, 255)); dl = ImageDraw.Draw(leg)
    dl.text((16, 8), title, fill=(17, 24, 39, 255), font=font)
    dl.line([(16, 66), (70, 66)], fill=(37, 99, 235, 255), width=4); dl.text((80, 52), "como está hoje", fill=(55, 65, 81, 255), font=small)
    dl.line([(300, 66), (354, 66)], fill=(21, 128, 61, 255), width=6); dl.text((364, 52), "proposta (verde = o que entra)", fill=(55, 65, 81, 255), font=small)
    dl.text((img.width - 200, 14), "© OpenStreetMap", fill=(107, 114, 128, 255), font=ImageFont.truetype("C:/Windows/Fonts/arial.ttf", 18))
    out = Image.new("RGBA", (img.width, img.height + leg.height), "white")
    out.paste(leg, (0, 0)); out.paste(img, (0, leg.height))
    out.convert("RGB").save(f"{OUT}/{fname}", optimize=True)
    print(fname, out.size, "zoom", z)

def render_crop(group, fname, title, la0, ln0, la1, ln1, z):
    x0, y0 = tile_xy(la1, ln0, z); x1, y1 = tile_xy(la0, ln1, z)
    tx0, ty0, tx1, ty1 = int(x0), int(y0), int(x1), int(y1)
    base = Image.new("RGB", ((tx1 - tx0 + 1) * 256, (ty1 - ty0 + 1) * 256), "white")
    for tx in range(tx0, tx1 + 1):
        for ty in range(ty0, ty1 + 1):
            base.paste(get_tile(z, tx, ty), ((tx - tx0) * 256, (ty - ty0) * 256))
    base = Image.blend(base, Image.new("RGB", base.size, "white"), 0.2).convert("RGBA")
    def px(p):
        x, y = tile_xy(p[0], p[1], z); return ((x - tx0) * 256, (y - ty0) * 256)
    over = Image.new("RGBA", base.size, (0, 0, 0, 0)); d = ImageDraw.Draw(over)
    for n in group: d.polygon([px(p) for p in ring(after[n])], fill=(22, 163, 74, 80))
    img = Image.alpha_composite(base, over); d = ImageDraw.Draw(img)
    for l in json.load(open(OUT + "/barreiras.json", encoding="utf-8")):
        if l["tipo"] == "rail": d.line([px(p) for p in l["pts"]], fill=(220, 38, 38, 255), width=3)
    for n in group:
        a = [px(p) for p in ring(after[n])]; d.line(a + [a[0]], fill=(21, 128, 61, 255), width=5)
        o = [px(p) for p in ring(before[n])]; d.line(o + [o[0]], fill=(37, 99, 235, 255), width=3)
    (cx0, cy0), (cx1, cy1) = px((la1, ln0)), px((la0, ln1))
    img.crop((int(cx0), int(cy0), int(cx1), int(cy1))).convert("RGB").save(f"{OUT}/{fname}")
    print(fname)

if os.environ.get("CROP"):
    la0, ln0, la1, ln1 = map(float, os.environ["CROP"].split(","))
    render_crop(os.environ["GRUPO"].split("|"), os.environ.get("NOME", "recorte.png"), "", la0, ln0, la1, ln1, int(os.environ.get("ZOOM", "17")))
else:
    render(["Zona 1", "Zona 2", "Zona 3", "Zona 6"], "zonas_rio.png", "Rio: Zonas 1, 2, 3 e 6")
    render(["Zona 4", "Zona 5"], "zonas_caxias.png", "Caxias: Zonas 4 e 5")
