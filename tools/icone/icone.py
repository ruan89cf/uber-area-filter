"""
Icone do Ligeirinho: estrada em "L" (azul-marinho com faixa branca tracejada) terminando numa seta laranja.
Cores e ideia vindas da logo antiga (moto, estrada, bussola e carro em azul e laranja).
Uma unica geometria gera a previa (PIL) e os VectorDrawable do Android.

Coordenadas no quadro do icone adaptativo do Android: 108 x 108, o celular mostra o centro 72 x 72
e o recorte redondo tem raio 33 em volta do centro (54, 54).
"""
import math, os, sys
from PIL import Image, ImageDraw

NAVY = (0x1C, 0x4B, 0x7D)
ORANGE = (0xE8, 0x69, 0x1E)
WHITE = (255, 255, 255)
DARK = (0x12, 0x12, 0x12)

# ---------------- desenho base (antes de centralizar/escalar) ----------------
ROAD_W0 = 12.5
X0, Y_TOP, Y_FOOT, R_CURVE, X_END = 38.5, 33.0, 70.0, 12.0, 62.5
ARROW0 = [(58.5, 59.0), (76.5, 70.0), (58.5, 81.0), (63.0, 70.0)]
DASH0, GAP0, DASH_W0 = 3.6, 3.3, 2.0
SCALE = 0.9          # deixa folga dentro do circulo
CX = CY = 54.0

OFFX, OFFY = 2.5, -1.5   # equilibrio visual: o "L" tem mais peso embaixo a esquerda

def T(p):
    return (CX + (p[0] - CX) * SCALE + OFFX, CY + (p[1] - CY) * SCALE + OFFY)

ROAD_W, DASH_W = ROAD_W0 * SCALE, DASH_W0 * SCALE
ARROW = [T(p) for p in ARROW0]

def axis(step=0.05):
    """Eixo da estrada: reta para baixo, curva quadratica, reta para a direita (ja transformado)."""
    pts = []
    y = Y_TOP
    while y < Y_FOOT - R_CURVE:
        pts.append((X0, y)); y += step
    p0, c, p1 = (X0, Y_FOOT - R_CURVE), (X0, Y_FOOT), (X0 + R_CURVE, Y_FOOT)
    n = int(R_CURVE * 3 / step)
    for i in range(n + 1):
        t = i / n
        pts.append(((1 - t) ** 2 * p0[0] + 2 * (1 - t) * t * c[0] + t ** 2 * p1[0],
                    (1 - t) ** 2 * p0[1] + 2 * (1 - t) * t * c[1] + t ** 2 * p1[1]))
    x = X0 + R_CURVE
    while x <= X_END:
        pts.append((x, Y_FOOT)); x += step
    return [T(p) for p in pts]

def dash_segments():
    pts = axis(0.02)
    lens = [0.0]
    for i in range(1, len(pts)):
        lens.append(lens[-1] + math.dist(pts[i - 1], pts[i]))
    total = lens[-1]
    segs, pos = [], 4.2 * SCALE
    while pos + DASH0 * SCALE < total - 5.5 * SCALE:
        a, b = pos, pos + DASH0 * SCALE
        seg = [p for p, L in zip(pts, lens) if a <= L <= b]
        if len(seg) >= 2:
            segs.append(seg)
        pos += (DASH0 + GAP0) * SCALE
    return segs

# ---------------- previa (PIL) ----------------
def render(size, bg=WHITE, mask='circle', road=NAVY, arrow=ORANGE, dash=WHITE, crop=True):
    S = 8
    W = size * S
    view = 72.0 if crop else 108.0
    k = W / view
    off = -18.0 * k if crop else 0.0
    P = lambda p: (p[0] * k + off, p[1] * k + off)
    img = Image.new('RGBA', (W, W), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    if bg is not None:
        if mask == 'circle':
            d.ellipse([0, 0, W - 1, W - 1], fill=bg)
        elif mask == 'rounded':
            d.rounded_rectangle([0, 0, W - 1, W - 1], radius=int(W * 0.22), fill=bg)
        else:
            d.rectangle([0, 0, W, W], fill=bg)
    rw = ROAD_W * k
    # estrada: circulos ao longo do eixo (contorno liso, sem falhas nas juncoes)
    for p in axis(0.15):
        x, y = P(p)
        d.ellipse([x - rw / 2, y - rw / 2, x + rw / 2, y + rw / 2], fill=road)
    d.polygon([P(p) for p in ARROW], fill=arrow)
    if dash is not None:
        dw = DASH_W * k
        for seg in dash_segments():
            for p in seg[::4]:
                x, y = P(p)
                d.ellipse([x - dw / 2, y - dw / 2, x + dw / 2, y + dw / 2], fill=dash)
    return img.resize((size, size), Image.LANCZOS)

def sheet(path):
    W, H = 980, 450
    out = Image.new('RGB', (W, H), (232, 232, 234))
    out.paste(Image.new('RGB', (W // 2, H), (24, 24, 27)), (W // 2, 0))
    for half in (0, 1):
        x = 20 + half * (W // 2)
        im = render(240); out.paste(im, (x, 20), im)
        im = render(120, mask='rounded'); out.paste(im, (x + 260, 20), im)
        im = render(64); out.paste(im, (x + 260, 160), im)
        im = render(40); out.paste(im, (x + 340, 172), im)
        mono = (60, 60, 60) if half == 0 else (225, 225, 230)
        im = render(96, bg=None, road=mono, arrow=mono, dash=None); out.paste(im, (x + 40, 300), im)
        # botao flutuante (circulo escuro com aro branco)
        fb = Image.new('RGBA', (88, 88), (0, 0, 0, 0))
        dfb = ImageDraw.Draw(fb)
        dfb.ellipse([0, 0, 87, 87], fill=(0x12, 0x12, 0x12, 235), outline=(255, 255, 255, 184), width=4)
        im = render(64, bg=None, road=WHITE, arrow=ORANGE, dash=DARK); fb.paste(im, (12, 12), im)
        out.paste(fb, (x + 200, 310), fb)
    out.save(path)

# ---------------- VectorDrawable ----------------
def f(v):
    s = ('%.2f' % v).rstrip('0').rstrip('.')
    return '0' if s in ('-0', '') else s

def road_path():
    a, b = T((X0, Y_TOP)), T((X0, Y_FOOT - R_CURVE))
    c, e, g = T((X0, Y_FOOT)), T((X0 + R_CURVE, Y_FOOT)), T((X_END, Y_FOOT))
    return f"M{f(a[0])},{f(a[1])} L{f(b[0])},{f(b[1])} Q{f(c[0])},{f(c[1])} {f(e[0])},{f(e[1])} L{f(g[0])},{f(g[1])}"

def dash_path():
    parts = []
    for seg in dash_segments():
        a, b = seg[0], seg[-1]
        if abs(a[0] - b[0]) > 0.05 and abs(a[1] - b[1]) > 0.05:  # pedaco na curva: 3 pontos
            m = seg[len(seg) // 2]
            parts.append(f"M{f(a[0])},{f(a[1])} L{f(m[0])},{f(m[1])} L{f(b[0])},{f(b[1])}")
        else:
            parts.append(f"M{f(a[0])},{f(a[1])} L{f(b[0])},{f(b[1])}")
    return ' '.join(parts)

def arrow_path():
    p = ARROW
    return "M" + " L".join(f"{f(x)},{f(y)}" for x, y in p) + " Z"

def hexc(c, a='FF'):
    return '#%s%02X%02X%02X' % (a, c[0], c[1], c[2])

def vector(road, arrow, dash, comment, crop=False, size=108, bg=None):
    """crop=True: viewport 72 (so o centro do quadro), para logo dentro do app e botao flutuante."""
    vp = 72 if crop else 108
    g_open = '    <group android:translateX="-18" android:translateY="-18">\n' if crop else ''
    g_close = '    </group>\n' if crop else ''
    body = ''
    if bg is not None:
        body += f'    <path\n        android:fillColor="{hexc(bg)}"\n        android:pathData="M0,0 L{vp},0 L{vp},{vp} L0,{vp} Z" />\n'
    body += g_open
    body += (f'    <path\n        android:pathData="{road_path()}"\n        android:strokeColor="{hexc(road)}"\n'
             f'        android:strokeWidth="{f(ROAD_W)}"\n        android:strokeLineCap="round"\n        android:strokeLineJoin="round" />\n')
    if dash is not None:
        body += (f'    <path\n        android:pathData="{dash_path()}"\n        android:strokeColor="{hexc(dash)}"\n'
                 f'        android:strokeWidth="{f(DASH_W)}"\n        android:strokeLineCap="round"\n        android:strokeLineJoin="round" />\n')
    body += f'    <path\n        android:fillColor="{hexc(arrow)}"\n        android:pathData="{arrow_path()}" />\n'
    body += g_close
    return (f'<?xml version="1.0" encoding="utf-8"?>\n<!-- {comment} -->\n'
            f'<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            f'    android:width="{size}dp"\n    android:height="{size}dp"\n'
            f'    android:viewportWidth="{vp}"\n    android:viewportHeight="{vp}">\n' + body + '</vector>\n')

if __name__ == '__main__':
    out = sys.argv[1]
    res = sys.argv[2] if len(sys.argv) > 2 else None
    os.makedirs(out, exist_ok=True)
    sheet(os.path.join(out, 'previa_icone.png'))
    play = render(512, mask='square')
    play.convert('RGB').save(os.path.join(out, 'icone_play_512.png'))
    if res:
        w = lambda rel, txt: open(os.path.join(res, rel), 'w', encoding='utf-8').write(txt)
        w('drawable/ic_launcher_foreground.xml', vector(NAVY, ORANGE, WHITE,
          'Icone do Ligeirinho: estrada em L (azul) com seta laranja. Gerado por icone.py'))
        w('drawable/ic_launcher_monochrome.xml', vector((0, 0, 0), (0, 0, 0), None,
          'Icone tematico (Android 13+): mesma forma em uma cor so'))
        w('drawable/logo_ligeirinho.xml', vector(NAVY, ORANGE, WHITE,
          'Logo dentro do app: o mesmo desenho do icone, fundo branco', crop=True, size=72, bg=WHITE))
        w('drawable/ic_logo_mark.xml', vector(WHITE, ORANGE, DARK,
          'Marca do botao flutuante (fundo escuro): estrada branca e seta laranja', crop=True, size=48))
        for name, px in (('mdpi', 48), ('hdpi', 72), ('xhdpi', 96), ('xxhdpi', 144), ('xxxhdpi', 192)):
            render(px, mask='rounded').save(os.path.join(res, f'mipmap-{name}', 'ic_launcher.png'))
    print('ok')
