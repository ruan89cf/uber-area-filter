"""
Nome estilizado LIGEIRINHO (22/11/2026), em vetor.

- Letras: contornos da Montserrat Black Italic (licenca OFL; so os contornos vao para o app, nao a fonte)
- Degrade em duas faixas, como na referencia: azul em cima, rosa embaixo
- Tracos de velocidade antes do L e uma seta saindo do O

O que sai:
  - res/drawable/logo_nome.xml          (fundo claro)
  - res/drawable-night/logo_nome.xml    (fundo escuro: azul e rosa mais claros)
  - <previas>/previa_nome.png

Uso: python -I marca_nome.py <Montserrat-BlackItalic.ttf> <pasta_previas> <pasta_res_do_app>
(a Montserrat Black Italic sai do arquivo variavel do Google Fonts com fontTools.varLib.instancer, wght=900)
"""
import math
import os
import re
import sys

import numpy as np
from fontTools.pens.boundsPen import BoundsPen
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont
from PIL import Image, ImageDraw

LIGHT = [(0.0, '#24406E'), (0.47, '#2E4B80'), (0.53, '#D8437F'), (1.0, '#B5306E')]
DARK = [(0.0, '#A9C4F5'), (0.47, '#A9C4F5'), (0.53, '#FF84B8'), (1.0, '#F26AA5')]
TEXT = 'LIGEIRINH'          # o O vem a parte, com a seta
TRACK = -10                 # aperto entre as letras (unidades da fonte, 1000 = 1 em)
SLANT = math.tan(math.radians(11.3))
CAP = 700                   # altura das maiusculas
TOP = 760                   # linha de cima do desenho (com folga para o O, que passa um pouco)


def glyph(font, gs, ch, dx):
    name = font.getBestCmap()[ord(ch)]
    pen = SVGPathPen(gs)
    gs[name].draw(TransformPen(pen, (1, 0, 0, -1, dx, TOP)))
    bp = BoundsPen(gs)
    gs[name].draw(bp)
    return pen.getCommands(), font['hmtx'][name][0], bp.bounds


def skew_poly(pts):
    """Pontos em unidades da fonte (y para cima, sem inclinacao) -> desenho (y para baixo, inclinado)."""
    return [(x + SLANT * y, TOP - y) for x, y in pts]


def poly_path(pts):
    return 'M' + 'L'.join(f'{x:.1f} {y:.1f}' for x, y in pts) + 'Z'


def build(font_path):
    font = TTFont(font_path)
    gs = font.getGlyphSet()
    x0 = 560                                   # espaco para os tracos antes do L
    paths = []
    cursor = x0
    l_xmin = None
    for i, ch in enumerate(TEXT):
        d, adv, b = glyph(font, gs, ch, cursor)
        if i == 0:
            l_xmin = cursor + b[0]
        paths.append(d)
        cursor += adv + TRACK
    o_path, o_adv, ob = glyph(font, gs, 'O', cursor)
    paths.append(o_path)

    # Seta saindo do O (na altura do meio), inclinada como as letras
    mid = CAP / 2
    o_right = cursor + ob[2] - SLANT * mid    # borda direita do O no meio, sem inclinacao
    base = o_right - 78
    h = 0.64 * CAP
    tip = base + 300
    arrow = skew_poly([(base, mid + h / 2), (tip, mid), (base, mid - h / 2)])
    paths.append(poly_path(arrow))

    # Tracos de velocidade antes do L (mais longo no meio), cortados na inclinacao das letras
    gap, half = 60, 34
    bars, lefts = [], []
    x_end = l_xmin - gap
    for yc, length in ((575, 300), (350, 440), (125, 230)):
        bars.append(poly_path(skew_poly([(x_end - length, yc - half), (x_end, yc - half),
                                         (x_end, yc + half), (x_end - length, yc + half)])))
        lefts.append(x_end - length + SLANT * (yc - half))
    paths = bars + paths

    xmin = min(lefts)
    xmax = tip + SLANT * mid + 4
    return paths, (xmin - 8, TOP - CAP - 24, xmax + 8, TOP + 24)


# ---------------------------------------------------------------- previa (raster)

TOK = re.compile(r'[MLHVQCZ]|-?\d*\.?\d+(?:[eE][-+]?\d+)?')


def to_polys(d, steps=8):
    toks = TOK.findall(d)
    polys, cur, start, i, cmd = [], [], (0, 0), 0, None
    pt = (0.0, 0.0)
    while i < len(toks):
        t = toks[i]
        if t in 'MLHVQCZ':
            cmd = t
            i += 1
            if cmd == 'Z':
                if cur:
                    polys.append(cur)
                cur = []
                pt = start
            continue
        if cmd == 'M':
            pt = (float(toks[i]), float(toks[i + 1])); i += 2
            if cur:
                polys.append(cur)
            cur, start = [pt], pt
            cmd = 'L'
        elif cmd == 'L':
            pt = (float(toks[i]), float(toks[i + 1])); i += 2
            cur.append(pt)
        elif cmd == 'H':
            pt = (float(toks[i]), pt[1]); i += 1
            cur.append(pt)
        elif cmd == 'V':
            pt = (pt[0], float(toks[i])); i += 1
            cur.append(pt)
        elif cmd == 'Q':
            c1 = (float(toks[i]), float(toks[i + 1])); p2 = (float(toks[i + 2]), float(toks[i + 3])); i += 4
            for k in range(1, steps + 1):
                u = k / steps
                cur.append(((1 - u) ** 2 * pt[0] + 2 * (1 - u) * u * c1[0] + u * u * p2[0],
                            (1 - u) ** 2 * pt[1] + 2 * (1 - u) * u * c1[1] + u * u * p2[1]))
            pt = p2
        elif cmd == 'C':
            c1 = (float(toks[i]), float(toks[i + 1])); c2 = (float(toks[i + 2]), float(toks[i + 3]))
            p3 = (float(toks[i + 4]), float(toks[i + 5])); i += 6
            for k in range(1, steps + 1):
                u = k / steps
                m = 1 - u
                cur.append((m ** 3 * pt[0] + 3 * m * m * u * c1[0] + 3 * m * u * u * c2[0] + u ** 3 * p3[0],
                            m ** 3 * pt[1] + 3 * m * m * u * c1[1] + 3 * m * u * u * c2[1] + u ** 3 * p3[1]))
            pt = p3
        else:
            i += 1
    if cur:
        polys.append(cur)
    return polys


def hex_rgb(h):
    h = h.lstrip('#')
    return np.array([int(h[k:k + 2], 16) for k in (0, 2, 4)], float)


def render(paths, box, height_px, stops, bg):
    x0, y0, x1, y1 = box
    s = height_px / (y1 - y0)
    w = int((x1 - x0) * s)
    ss = 4
    acc = np.zeros((height_px * ss, w * ss), float)
    for d in paths:
        m = np.zeros_like(acc, bool)
        for poly in to_polys(d):
            img = Image.new('1', (w * ss, height_px * ss), 0)
            ImageDraw.Draw(img).polygon([((x - x0) * s * ss, (y - y0) * s * ss) for x, y in poly], fill=1)
            m ^= np.asarray(img, bool)
        acc = np.maximum(acc, m)
    a = np.asarray(Image.fromarray((acc * 255).astype(np.uint8)).resize((w, height_px), Image.LANCZOS)) / 255.0
    ys = ((np.arange(height_px) + 0.5) / s + y0 - (TOP - CAP)) / CAP
    pos = [p for p, _ in stops]
    cols = np.array([hex_rgb(c) for _, c in stops])
    grad = np.stack([np.interp(np.clip(ys, 0, 1), pos, cols[:, k]) for k in range(3)], axis=1)[:, None, :]
    out = np.asarray(bg, float)[None, None, :] * (1 - a[..., None]) + grad * a[..., None]
    return Image.fromarray(out.astype(np.uint8))


# ---------------------------------------------------------------- arquivo do Android

def vector_xml(paths, box, stops, height_dp=28):
    x0, y0, x1, y1 = box
    vw, vh = x1 - x0, y1 - y0
    width_dp = round(height_dp * vw / vh, 1)
    items = ''.join(f'                    <item android:offset="{p}" android:color="#FF{c.lstrip("#")}" />\n' for p, c in stops)
    grad = (
        '            <aapt:attr name="android:fillColor">\n'
        f'                <gradient android:type="linear" android:startX="0" android:startY="{TOP - CAP}"'
        f' android:endX="0" android:endY="{TOP}">\n'
        f'{items}'
        '                </gradient>\n'
        '            </aapt:attr>\n'
    )
    body = ''.join(f'        <path android:pathData="{d}">\n{grad}        </path>\n' for d in paths)
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<!-- Nome estilizado LIGEIRINHO. Gerado por tools/icone/marca_nome.py: nao edite a mao -->\n'
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    xmlns:aapt="http://schemas.android.com/aapt"\n'
        f'    android:width="{width_dp}dp"\n    android:height="{height_dp}dp"\n'
        f'    android:viewportWidth="{vw:.1f}"\n    android:viewportHeight="{vh:.1f}">\n'
        f'    <group android:translateX="{-x0:.1f}" android:translateY="{-y0:.1f}">\n'
        f'{body}'
        '    </group>\n'
        '</vector>\n'
    )


def main():
    font_path, prev_dir, res = sys.argv[1], sys.argv[2], sys.argv[3]
    os.makedirs(prev_dir, exist_ok=True)
    paths, box = build(font_path)
    light = render(paths, box, 160, LIGHT, (255, 255, 255))
    dark = render(paths, box, 160, DARK, (15, 15, 16))
    small = render(paths, box, 28 * 3, LIGHT, (255, 255, 255))
    sheet = Image.new('RGB', (max(light.width, small.width) + 40, light.height * 2 + small.height + 80), (200, 200, 205))
    sheet.paste(light, (20, 20))
    sheet.paste(dark, (20, light.height + 40))
    sheet.paste(small, (20, light.height * 2 + 60))
    sheet.save(os.path.join(prev_dir, 'previa_nome.png'))
    if res != '-':
        os.makedirs(os.path.join(res, 'drawable-night'), exist_ok=True)
        open(os.path.join(res, 'drawable', 'logo_nome.xml'), 'w', encoding='utf-8').write(vector_xml(paths, box, LIGHT))
        open(os.path.join(res, 'drawable-night', 'logo_nome.xml'), 'w', encoding='utf-8').write(vector_xml(paths, box, DARK))
    print('ok', box)


if __name__ == '__main__':
    main()
