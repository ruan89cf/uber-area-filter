"""
Icone do Ligeirinho v2 (22/11/2026): redesenho em vetor a partir da arte de referencia
(quadrado azul -> rosa, carro em contorno branco, moto vazada na faixa branca e seta).

O que sai:
  - res/drawable/ic_launcher_background.xml   degrade azul -> rosa (camada de fundo do icone adaptativo)
  - res/drawable/ic_launcher_foreground.xml   carro, faixa com a moto vazada e seta (vetor)
  - res/drawable/ic_launcher_monochrome.xml   mesma forma em uma cor (icone tematico do Android 13+)
  - res/drawable/logo_ligeirinho.xml          o icone em quadrado, para usar dentro do app
  - <previas>/icone-512.png                   icone da Play Store (512 x 512)
  - <previas>/previa_*.png                    como fica no celular (circulo, quadrado arredondado, pequeno)

Uso: python -I icone_v2.py <arte_referencia.jpg> <pasta_previas> <pasta_res_do_app>
Precisa de: pillow, numpy, scipy, potracer.
"""
import os
import sys

import numpy as np
import potrace
from PIL import Image, ImageDraw
from scipy import ndimage as ndi

# Cores da marca (amostradas da arte de referencia)
NAVY = '#24406E'
PLUM = '#7A3270'
PINK = '#E14C86'
ARROW_TOP = '#5A86B8'
ARROW_BOTTOM = '#2B2F68'
MOTO = '#E2508A'


# ---------------------------------------------------------------- camadas da arte

def layers(src):
    im = np.asarray(Image.open(src).convert('RGB')).astype(int)
    mn = im.min(axis=2)
    white = mn > 200
    lab, n = ndi.label(white)
    sizes = ndi.sum(white, lab, range(1, n + 1))
    outside = int(np.argmax(sizes)) + 1          # fundo claro em volta do quadrado
    car = np.zeros_like(white)
    band = np.zeros_like(white)
    for k in range(1, n + 1):
        if k == outside or sizes[k - 1] < 100:
            continue
        m = lab == k
        ys = np.where(m.any(axis=1))[0]
        if ys.min() >= 400 and sizes[k - 1] > 5000:
            band |= m                            # faixa branca com a moto vazada
        else:
            car |= m                             # contorno do carro, janela, farol e tracos de velocidade

    def smooth(m):
        return ndi.gaussian_filter(m.astype(float), 1.1) > 0.5

    car, band = smooth(car), smooth(band)

    # A moto nao tem contorno branco em cima: separa pela cor (rosa) dentro da area dela
    R, B = im[..., 0], im[..., 2]
    H, W = mn.shape
    yy, xx = np.mgrid[0:H, 0:W]
    wall = band | car
    box = (xx >= 330) & (xx <= 690) & (yy >= 415) & (yy <= 612)
    cand = ndi.binary_opening(~wall & box & (R > 120) & (R - B > 20), iterations=2)
    lab2, n2 = ndi.label(cand)
    s2 = ndi.sum(cand, lab2, range(1, n2 + 1))
    moto = lab2 == (int(np.argmax(s2)) + 1)
    # abaixo da borda de baixo da faixa branca ja e o fundo rosa, nao a moto
    bottom = np.full(W, H)
    for x in np.where(band.any(axis=0))[0]:
        bottom[x] = np.where(band[:, x])[0].max()
    moto &= yy <= bottom[None, :]
    moto = ndi.binary_closing(moto, iterations=2)
    holes = ndi.binary_fill_holes(moto) & ~moto
    hl, hn = ndi.label(holes)
    hs = ndi.sum(holes, hl, range(1, hn + 1))
    moto |= np.isin(hl, [i + 1 for i, a in enumerate(hs) if a < 400])
    moto = smooth(moto)
    return car, band, moto


# ---------------------------------------------------------------- vetorizacao

def trace(mask):
    """Contornos (potrace) da mascara, em pixels da arte. Cada item: lista de comandos."""
    plist = potrace.Bitmap(~mask).trace(turdsize=12, alphamax=1.0, opticurve=True, opttolerance=0.25)
    curves = []
    for c in plist:
        cmds = [('M', (c.start_point.x, c.start_point.y))]
        for s in c.segments:
            if s.is_corner:
                cmds.append(('L', (s.c.x, s.c.y)))
                cmds.append(('L', (s.end_point.x, s.end_point.y)))
            else:
                cmds.append(('C', (s.c1.x, s.c1.y), (s.c2.x, s.c2.y), (s.end_point.x, s.end_point.y)))
        curves.append(cmds)
    return curves


def arrow_curves():
    """Seta reta e simetrica (a da arte tinha a ponta de baixo torta)."""
    cy = 467.0
    pts = [(636, cy - 35), (722, cy - 35), (722, cy - 64), (810, cy), (722, cy + 64), (722, cy + 35), (636, cy + 35)]
    cmds = [('M', pts[0])] + [('L', p) for p in pts[1:]]
    return [cmds]


def path_data(curves, tf):
    def f(p):
        x, y = tf(p)
        return f'{x:.2f},{y:.2f}'
    out = []
    for cmds in curves:
        for c in cmds:
            if c[0] == 'C':
                out.append('C' + ' '.join(f(p) for p in c[1:]))
            else:
                out.append(c[0] + f(c[1]))
        out.append('Z')
    return ''.join(out)


# ---------------------------------------------------------------- previas (raster)

def flatten(cmds, steps=10):
    pts, cur = [], None
    for c in cmds:
        if c[0] in 'ML':
            cur = c[1]
            pts.append(cur)
        else:
            p0, p1, p2, p3 = cur, c[1], c[2], c[3]
            for i in range(1, steps + 1):
                t = i / steps
                mt = 1 - t
                pts.append((mt ** 3 * p0[0] + 3 * mt * mt * t * p1[0] + 3 * mt * t * t * p2[0] + t ** 3 * p3[0],
                            mt ** 3 * p0[1] + 3 * mt * mt * t * p1[1] + 3 * mt * t * t * p2[1] + t ** 3 * p3[1]))
            cur = p3
    return pts


def raster(curves, tf, size, ss=4):
    """Mascara (0..1) com preenchimento par-impar, supersample ss."""
    acc = np.zeros((size * ss, size * ss), bool)
    for cmds in curves:
        img = Image.new('1', (size * ss, size * ss), 0)
        pts = [(x * ss, y * ss) for x, y in (tf(p) for p in flatten(cmds))]
        if len(pts) > 2:
            ImageDraw.Draw(img).polygon(pts, fill=1)
        acc ^= np.asarray(img, bool)
    return np.asarray(Image.fromarray((acc * 255).astype(np.uint8)).resize((size, size), Image.LANCZOS)) / 255.0


def hex_rgb(h):
    h = h.lstrip('#')
    return np.array([int(h[i:i + 2], 16) for i in (0, 2, 4)], float)


def gradient_img(size, y0, y1, stops):
    """Degrade vertical: stops = [(pos 0..1, '#hex'), ...] entre as linhas y0 e y1 (em pixels)."""
    ys = (np.arange(size) + 0.5 - y0) / max(1e-6, (y1 - y0))
    ys = np.clip(ys, 0, 1)
    pos = np.array([s[0] for s in stops])
    cols = np.array([hex_rgb(s[1]) for s in stops])
    rgb = np.stack([np.interp(ys, pos, cols[:, k]) for k in range(3)], axis=1)
    return np.repeat(rgb[:, None, :], size, axis=1)


BG_STOPS = [(0.0, NAVY), (0.5, PLUM), (1.0, PINK)]
ARROW_STOPS = [(0.0, ARROW_TOP), (1.0, ARROW_BOTTOM)]


def compose(size, tf_motif, car, band, moto, arrow, bg_y0, bg_y1, arrow_y0, arrow_y1):
    img = gradient_img(size, bg_y0, bg_y1, BG_STOPS)
    white = np.array([255.0, 255.0, 255.0])
    for curves, color in ((moto, hex_rgb(MOTO)), (band, white), (arrow, None), (car, white)):
        a = raster(curves, tf_motif, size)[..., None]
        if color is None:
            col = gradient_img(size, arrow_y0, arrow_y1, ARROW_STOPS)
        else:
            col = color
        img = img * (1 - a) + col * a
    return Image.fromarray(np.clip(img, 0, 255).astype(np.uint8))


def shape_mask(size, kind):
    m = Image.new('L', (size * 4, size * 4), 0)
    d = ImageDraw.Draw(m)
    s4 = size * 4
    if kind == 'circle':
        d.ellipse([0, 0, s4 - 1, s4 - 1], fill=255)
    elif kind == 'squircle':
        d.rounded_rectangle([0, 0, s4 - 1, s4 - 1], radius=int(s4 * 0.30), fill=255)
    else:
        d.rounded_rectangle([0, 0, s4 - 1, s4 - 1], radius=int(s4 * 0.12), fill=255)
    return m.resize((size, size), Image.LANCZOS)


# ---------------------------------------------------------------- arquivos

def vector(viewport, body, size_dp=108, long_path=True):
    # long_path: o tracado da moto passa de 800 letras de proposito (marca); o Android desenha uma vez e guarda
    tools_ns = '<vector xmlns:tools="http://schemas.android.com/tools" ' if long_path else '<vector '
    ignore = '\n    tools:ignore="VectorPath"' if long_path else ''
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<!-- Gerado por tools/icone/icone_v2.py: nao edite a mao -->\n'
        f'{tools_ns}xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    xmlns:aapt="http://schemas.android.com/aapt"\n'
        f'    android:width="{size_dp}dp"\n    android:height="{size_dp}dp"\n'
        f'    android:viewportWidth="{viewport}"\n    android:viewportHeight="{viewport}"{ignore}>\n'
        f'{body}</vector>\n'
    )


def grad_fill(x0, y0, x1, y1, stops):
    items = ''.join(f'            <item android:offset="{p}" android:color="#FF{c.lstrip("#")}" />\n' for p, c in stops)
    return (
        '        <aapt:attr name="android:fillColor">\n'
        f'            <gradient android:type="linear" android:startX="{x0}" android:startY="{y0}"'
        f' android:endX="{x1}" android:endY="{y1}">\n'
        f'{items}'
        '            </gradient>\n'
        '        </aapt:attr>\n'
    )


def path_xml(data, fill=None, gradient=None, indent='    '):
    if gradient:
        return (f'{indent}<path android:fillType="evenOdd"\n{indent}    android:pathData="{data}">\n'
                f'{gradient}{indent}</path>\n')
    return f'{indent}<path android:fillType="evenOdd" android:fillColor="{fill}"\n{indent}    android:pathData="{data}" />\n'


def main():
    src, prev_dir, res = sys.argv[1], sys.argv[2], sys.argv[3]
    os.makedirs(prev_dir, exist_ok=True)
    car_m, band_m, moto_m = layers(src)
    car, band, moto, arrow = trace(car_m), trace(band_m), trace(moto_m), arrow_curves()

    # Caixa do desenho (pixels da arte): x 281..810, y 329..609
    bx0, bx1, by0, by1 = 281.0, 810.0, 329.0, 609.0
    cx, cy = (bx0 + bx1) / 2, (by0 + by1) / 2

    def tf_for(view, width, ox=0.0, oy=0.0):
        s = width / (bx1 - bx0)
        return lambda p: ((p[0] - cx) * s + view / 2 + ox, (p[1] - cy) * s + view / 2 + oy)

    # ----- icone adaptativo: 108 x 108, so os 72 do meio aparecem; desenho com 64 de largura
    tf_a = tf_for(108, 64.0, ox=0.0, oy=1.0)
    s_a = 64.0 / (bx1 - bx0)
    fg = (path_xml(path_data(moto, tf_a), '#FF' + MOTO.lstrip('#'))
          + path_xml(path_data(band, tf_a), '#FFFFFFFF')
          + path_xml(path_data(arrow, tf_a), gradient=grad_fill(0, round((403 - cy) * s_a + 55, 2), 0,
                                                                round((531 - cy) * s_a + 55, 2), ARROW_STOPS))
          + path_xml(path_data(car, tf_a), '#FFFFFFFF'))
    bg = path_xml('M0,0h108v108h-108z', gradient=grad_fill(54, 18, 54, 90, BG_STOPS))
    mono = (path_xml(path_data(band, tf_a), '#FFFFFFFF') + path_xml(path_data(arrow, tf_a), '#FFFFFFFF')
            + path_xml(path_data(car, tf_a), '#FFFFFFFF'))
    d = os.path.join(res, 'drawable')
    open(os.path.join(d, 'ic_launcher_foreground.xml'), 'w', encoding='utf-8').write(vector(108, fg))
    open(os.path.join(d, 'ic_launcher_background.xml'), 'w', encoding='utf-8').write(vector(108, bg, long_path=False))
    open(os.path.join(d, 'ic_launcher_monochrome.xml'), 'w', encoding='utf-8').write(vector(108, mono))

    # ----- logo dentro do app: quadrado 72 x 72 com o degrade inteiro e o desenho maior
    tf_l = tf_for(72, 56.0, oy=0.5)
    s_l = 56.0 / (bx1 - bx0)
    logo = (path_xml('M0,0h72v72h-72z', gradient=grad_fill(36, 0, 36, 72, BG_STOPS))
            + path_xml(path_data(moto, tf_l), '#FF' + MOTO.lstrip('#'))
            + path_xml(path_data(band, tf_l), '#FFFFFFFF')
            + path_xml(path_data(arrow, tf_l), gradient=grad_fill(0, round((403 - cy) * s_l + 36.5, 2), 0,
                                                                  round((531 - cy) * s_l + 36.5, 2), ARROW_STOPS))
            + path_xml(path_data(car, tf_l), '#FFFFFFFF'))
    open(os.path.join(d, 'logo_ligeirinho.xml'), 'w', encoding='utf-8').write(vector(72, logo, size_dp=72))

    # ----- marca branca do botao flutuante (vai em cima do circulo com o degrade da marca)
    tf_m = tf_for(72, 66.0, oy=1.0)
    mark = (path_xml(path_data(band, tf_m), '#FFFFFFFF') + path_xml(path_data(arrow, tf_m), '#FFFFFFFF')
            + path_xml(path_data(car, tf_m), '#FFFFFFFF'))
    open(os.path.join(d, 'ic_logo_mark.xml'), 'w', encoding='utf-8').write(vector(72, mark, size_dp=48))

    # ----- PNGs: Play Store e previas
    def full_icon(size, width_frac, oy_frac=0.0):
        s = size * width_frac / (bx1 - bx0)
        tf = lambda p: ((p[0] - cx) * s + size / 2, (p[1] - cy) * s + size / 2 + size * oy_frac)
        y_top = (403 - cy) * s + size / 2 + size * oy_frac
        y_bot = (531 - cy) * s + size / 2 + size * oy_frac
        return compose(size, tf, car, band, moto, arrow, 0, size, y_top, y_bot)

    # Sem PNG em mipmap-*: o app exige Android 11+, e todos usam o icone adaptativo (mipmap-anydpi)

    play = full_icon(512, 0.80, 0.01)
    play.save(os.path.join(prev_dir, 'icone-512.png'))

    # como o Android mostra o adaptativo: 108 de tela, 72 visiveis no meio
    big = 432
    s_p = big / 108
    tf_p = lambda p: (tf_a(p)[0] * s_p, tf_a(p)[1] * s_p)
    full = compose(big, tf_p, car, band, moto, arrow, 18 * s_p, 90 * s_p,
                   ((403 - cy) * s_a + 55) * s_p, ((531 - cy) * s_a + 55) * s_p)
    vis = full.crop((int(18 * s_p), int(18 * s_p), int(90 * s_p), int(90 * s_p)))
    sheet = Image.new('RGB', (vis.width * 3 + 80, vis.height + 140), (235, 235, 238))
    for i, kind in enumerate(('circle', 'squircle', 'square')):
        v = vis.copy()
        v.putalpha(shape_mask(vis.width, kind))
        sheet.paste(v, (20 + i * (vis.width + 20), 20), v)
    for j, px in enumerate((48, 72, 96)):
        small = vis.resize((px, px), Image.LANCZOS)
        small.putalpha(shape_mask(px, 'circle'))
        sheet.paste(small, (20 + j * 120, vis.height + 30), small)
    sheet.save(os.path.join(prev_dir, 'previa_icone.png'))
    print('ok', len(car), 'curvas no carro,', len(band), 'na faixa')


if __name__ == '__main__':
    main()
