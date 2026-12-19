"""
Logo do Ligeirinho v3 (28/11/2026), no visual novo do app (leve, redondo, azul-marinho e rosa).

Simbolo: pino de localizacao inclinado para a frente (a corrida na sua zona) com tres rastros de
velocidade em rosa (ligeirinho = rapido). Pino branco com o pingo rosa no meio, sobre azul-marinho.
Nome: "ligeirinho" na Comfortaa Bold (a fonte do app), com os pingos dos tres "i" em rosa
(desenhado no app pela WordmarkView, com as mesmas medidas daqui).

O que sai (um desenho so para tudo):
  <res>/drawable/ic_launcher_background.xml   fundo do icone do app (azul com degrade)
  <res>/drawable/ic_launcher_foreground.xml   simbolo do icone do app
  <res>/drawable/ic_launcher_monochrome.xml   icone tematico (Android 13+), uma cor so
  <res>/drawable/logo_ligeirinho.xml          emblema quadrado usado dentro do app
  <res>/drawable/ic_logo_mark.xml             pino do botao flutuante (sem fundo, com borda e sombra)
  <saida>/icone-play-512.png                  icone da Google Play (512 x 512)
  <saida>/imagem-destaque-1024x500.png        imagem de destaque da Google Play
  <saida>/previa-logo.png                     folha de previa (icone, nome, tema claro e escuro)

Uso: python -I tools/icone/logo_v3.py <pasta res do app> <pasta de saida>
"""
import math
import os
import sys

from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
FONT = os.path.join(HERE, '..', '..', 'app', 'src', 'main', 'res', 'font', 'comfortaa_variable.ttf')

# ---------------------------------------------------------------- cores
NAVY_A = '#3D63A8'      # degrade do fundo: canto de cima
NAVY_B = '#22406F'      # degrade do fundo: canto de baixo
NAVY = '#2A4A7F'        # azul da marca (texto do nome)
PINK = '#D6336F'        # rosa da marca (pingo do pino e dos "i")
PINK_LIGHT = '#FF86B3'  # rosa claro (rastros sobre o azul)
PINK_DARK_UI = '#FF88AB'  # rosa no tema escuro do app
NAVY_DARK_UI = '#B2C5FD'  # azul no tema escuro do app
WHITE = '#FFFFFF'

# ---------------------------------------------------------------- desenho (unidades do icone adaptativo: 108)
R = 17.0          # raio da cabeca do pino
TIP = 31.0        # distancia do centro ate a ponta
FILLET = 4.0      # arredondado da ponta
ROT = 14.0        # inclinacao para a frente (graus)
DOT_R = 6.6       # pingo rosa dentro do pino
LINE_W = 4.8      # espessura dos rastros
LINE_GAP = 4.6    # folga entre os rastros e o pino
LINES = [(-6.5, 11.0), (2.0, 16.5), (10.5, 9.0)]   # (altura em relacao ao centro do pino, comprimento)
CENTER = (54.0, 54.6)                             # centro do desenho no icone (um pouco abaixo: o pino pesa em cima)

# pingo do "i" (fracao do tamanho da letra). Na Comfortaa Bold o pingo original fica em x 0,1505 / y 0,7025
# com raio 0,0655; aqui ele e um pouco maior (o pingo rosa e a marca), com a mesma folga ate a haste.
# As mesmas medidas estao na WordmarkView do app.
I_DOT_X = 0.1505
I_DOT_Y = 0.712
I_DOT_R = 0.080
WORD = 'lıgeırınho'   # "ligeirinho" com o i sem pingo
WORD_DOTS = (1, 4, 6)


def rot(p, deg):
    a = math.radians(deg)
    x, y = p
    return (x * math.cos(a) - y * math.sin(a), x * math.sin(a) + y * math.cos(a))


def pin_geometry():
    """Pontos-chave do pino (centro na origem, ponta para baixo, sem inclinacao)."""
    alpha = math.acos(R / TIP)
    tx, ty = R * math.sin(alpha), R * math.cos(alpha)
    ux, uy = (0 - tx) / math.hypot(tx, TIP - ty), (TIP - ty) / math.hypot(tx, TIP - ty)
    ax, ay = 0 - FILLET * ux, TIP - FILLET * uy
    return tx, ty, ax, ay


def pin_path_local():
    tx, ty, ax, ay = pin_geometry()
    return (f'M{tx:.2f},{ty:.2f} L{ax:.2f},{ay:.2f} Q0,{TIP:.2f} {-ax:.2f},{ay:.2f} '
            f'L{-tx:.2f},{ty:.2f} A{R:.2f},{R:.2f} 0 1,1 {tx:.2f},{ty:.2f} Z')


def circle_path(cx, cy, r):
    return f'M{cx - r:.2f},{cy:.2f} A{r:.2f},{r:.2f} 0 1,0 {cx + r:.2f},{cy:.2f} A{r:.2f},{r:.2f} 0 1,0 {cx - r:.2f},{cy:.2f} Z'


def pin_polygon_local(n=96):
    """Contorno do pino em pontos (para desenhar a previa e medir)."""
    tx, ty, ax, ay = pin_geometry()
    pts = []
    a0 = math.atan2(ty, -tx)            # ponto da esquerda
    a1 = math.atan2(ty, tx) - 2 * math.pi  # ponto da direita, dando a volta por cima
    for i in range(n + 1):
        a = a0 + (a1 - a0) * i / n
        pts.append((R * math.cos(a), R * math.sin(a)))
    pts.append((ax, ay))
    for i in range(1, 12):
        t = i / 12
        x = (1 - t) ** 2 * ax + 2 * (1 - t) * t * 0 + t ** 2 * (-ax)
        y = (1 - t) ** 2 * ay + 2 * (1 - t) * t * TIP + t ** 2 * ay
        pts.append((x, y))
    pts.append((-ax, ay))
    return pts


def pin_parts_local(n=48):
    """Pino em duas partes sem emenda: cabeca (circulo) e ponta (poligono convexo que sobrepoe o circulo)."""
    tx, ty, ax, ay = pin_geometry()
    tail = [(tx, ty), (ax, ay)]
    for i in range(1, n):
        t = i / n
        tail.append(((1 - t) ** 2 * ax + t ** 2 * (-ax), (1 - t) ** 2 * ay + 2 * (1 - t) * t * TIP + t ** 2 * ay))
    tail += [(-ax, ay), (-tx, ty)]
    return tail


def fill_pin(draw, to_px, scale, cx, cy, color):
    """Desenha o pino (inclinado) com centro cx,cy (unidades) usando to_px para converter pontos."""
    tail = [rot(p, ROT) for p in pin_parts_local()]
    draw.polygon([to_px(x + cx, y + cy) for x, y in tail], fill=color)
    px, py = to_px(cx, cy)
    r = R * scale
    draw.ellipse([px - r, py - r, px + r, py + r], fill=color)


def compose():
    """Posicao final: centro do pino e os rastros, ja centrados no icone de 108."""
    poly = [rot(p, ROT) for p in pin_polygon_local()]

    def left_edge(y):
        xs = []
        for (x1, y1), (x2, y2) in zip(poly, poly[1:] + poly[:1]):
            if (y1 - y) * (y2 - y) <= 0 and y1 != y2:
                xs.append(x1 + (y - y1) * (x2 - x1) / (y2 - y1))
        return min(xs)

    lines = []
    for dy, length in LINES:
        x2 = left_edge(dy) - LINE_GAP - LINE_W / 2
        lines.append((x2 - length, dy, x2))
    xs = [p[0] for p in poly] + [l[0] - LINE_W / 2 for l in lines]
    ys = [p[1] for p in poly] + [l[1] - LINE_W / 2 for l in lines] + [l[1] + LINE_W / 2 for l in lines]
    cx = CENTER[0] - (min(xs) + max(xs)) / 2
    cy = CENTER[1] - (min(ys) + max(ys)) / 2
    poly_c = [(x + cx, y + cy) for x, y in poly]
    lines_c = [(x1 + cx, y + cy, x2 + cx) for x1, y, x2 in lines]
    far = max(math.hypot(x - 54, y - 54) for x, y in poly_c)
    far = max(far, max(math.hypot(x1 - LINE_W / 2 - 54, y - 54) for x1, y, _ in lines_c))
    return (cx, cy), poly_c, lines_c, far


# ---------------------------------------------------------------- vetores do Android
HEADER = '<?xml version="1.0" encoding="utf-8"?>\n'
GEN = 'Gerado por tools/icone/logo_v3.py: nao edite a mao'


def vec_open(size, comment, viewport=None):
    v = viewport or size
    return (HEADER + f'<!-- {comment}. {GEN} -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    xmlns:aapt="http://schemas.android.com/aapt"\n'
            f'    android:width="{size}dp"\n    android:height="{size}dp"\n'
            f'    android:viewportWidth="{v}"\n    android:viewportHeight="{v}">\n')


def gradient_fill(x0, y0, x1, y1):
    return ('        <aapt:attr name="android:fillColor">\n'
            f'            <gradient android:type="linear" android:startX="{x0}" android:startY="{y0}" '
            f'android:endX="{x1}" android:endY="{y1}"\n'
            f'                android:startColor="#FF{NAVY_A[1:]}" android:endColor="#FF{NAVY_B[1:]}" />\n'
            '        </aapt:attr>\n')


def glyph_groups(pin_c, lines_c, mono=False, indent='    '):
    cx, cy = pin_c
    out = []
    if not mono:
        out.append(f'{indent}<!-- sombra suave do pino -->\n'
                   f'{indent}<group android:translateX="{cx:.2f}" android:translateY="{cy + 2.2:.2f}" android:rotation="{ROT}">\n'
                   f'{indent}    <path android:fillColor="#33000000" android:pathData="{pin_path_local()}" />\n'
                   f'{indent}</group>\n')
    out.append(f'{indent}<!-- pino inclinado para a frente, com o pingo no meio -->\n'
               f'{indent}<group android:translateX="{cx:.2f}" android:translateY="{cy:.2f}" android:rotation="{ROT}">\n')
    if mono:
        out.append(f'{indent}    <path android:fillColor="#FF000000" android:fillType="evenOdd"\n'
                   f'{indent}        android:pathData="{pin_path_local()} {circle_path(0, 0, DOT_R)}" />\n')
    else:
        out.append(f'{indent}    <path android:fillColor="#FF{WHITE[1:]}" android:pathData="{pin_path_local()}" />\n'
                   f'{indent}    <path android:fillColor="#FF{PINK[1:]}" android:pathData="{circle_path(0, 0, DOT_R)}" />\n')
    out.append(f'{indent}</group>\n')
    color = '#FF000000' if mono else f'#FF{PINK_LIGHT[1:]}'
    out.append(f'{indent}<!-- rastros de velocidade -->\n')
    for x1, y, x2 in lines_c:
        out.append(f'{indent}<path android:strokeColor="{color}" android:strokeWidth="{LINE_W}" '
                   f'android:strokeLineCap="round"\n{indent}    android:pathData="M{x1:.2f},{y:.2f} L{x2:.2f},{y:.2f}" />\n')
    return ''.join(out)


def write_vectors(res_dir, pin_c, lines_c):
    d = os.path.join(res_dir, 'drawable')
    files = {}
    files['ic_launcher_background.xml'] = (
        vec_open(108, 'Icone do Ligeirinho (fundo): azul-marinho com degrade suave')
        + '    <path android:pathData="M0,0h108v108h-108z">\n' + gradient_fill(0, 0, 108, 108) + '    </path>\n</vector>\n')
    files['ic_launcher_foreground.xml'] = (
        vec_open(108, 'Icone do Ligeirinho (frente): pino branco inclinado com rastros rosa, centrado na area segura')
        + glyph_groups(pin_c, lines_c) + '</vector>\n')
    files['ic_launcher_monochrome.xml'] = (
        vec_open(108, 'Icone tematico do Ligeirinho (Android 13+): o mesmo desenho numa cor so')
        + glyph_groups(pin_c, lines_c, mono=True) + '</vector>\n')
    files['logo_ligeirinho.xml'] = (
        vec_open(72, 'Emblema do Ligeirinho dentro do app (o mesmo icone, quadrado; o codigo arredonda os cantos)')
        + '    <path android:pathData="M0,0h72v72h-72z">\n' + gradient_fill(0, 0, 72, 72) + '    </path>\n'
        + '    <group android:translateX="-18" android:translateY="-18">\n'
        + glyph_groups(pin_c, lines_c, indent='        ') + '    </group>\n</vector>\n')
    # botao flutuante: so o pino (azul, borda branca, pingo rosa), bom em mapa claro e escuro
    poly = [rot(p, ROT) for p in pin_polygon_local()]
    xs, ys = [p[0] for p in poly], [p[1] for p in poly]
    s = 40.0 / (max(ys) - min(ys))
    mx, my = 24 - s * (min(xs) + max(xs)) / 2, 24.2 - s * (min(ys) + max(ys)) / 2
    files['ic_logo_mark.xml'] = (
        vec_open(48, 'Marca do Ligeirinho no botao flutuante: o pino da logo (azul, borda branca, pingo rosa), fundo transparente')
        + f'    <group android:translateX="{mx:.2f}" android:translateY="{my + 1.8:.2f}" android:scaleX="{s:.4f}" android:scaleY="{s:.4f}" android:rotation="{ROT}">\n'
        + f'        <path android:fillColor="#40000000" android:pathData="{pin_path_local()}" />\n    </group>\n'
        + f'    <group android:translateX="{mx:.2f}" android:translateY="{my:.2f}" android:scaleX="{s:.4f}" android:scaleY="{s:.4f}" android:rotation="{ROT}">\n'
        + f'        <path android:pathData="{pin_path_local()}" android:strokeColor="#FFFFFFFF" android:strokeWidth="{1.9 / s:.2f}">\n'
        + gradient_fill(-12, -18, 12, 30).replace('        <', '            <').replace('            </aapt', '            </aapt')
        + '        </path>\n'
        + f'        <path android:fillColor="#FF{WHITE[1:]}" android:pathData="{circle_path(0, 0, DOT_R + 1.4)}" />\n'
        + f'        <path android:fillColor="#FF{PINK[1:]}" android:pathData="{circle_path(0, 0, DOT_R)}" />\n'
        + '    </group>\n</vector>\n')
    for name, body in files.items():
        with open(os.path.join(d, name), 'w', encoding='utf-8', newline='\n') as fh:
            fh.write(body)
        print('  gravado', name)


# ---------------------------------------------------------------- imagens (previas e Google Play)
SS = 4  # desenha 4x maior e reduz: bordas lisas


def hexrgb(h, a=255):
    h = h.lstrip('#')
    return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), a)


def gradient_square(size):
    a, b = hexrgb(NAVY_A), hexrgb(NAVY_B)
    img = Image.new('RGBA', (size, size))
    px = img.load()
    for y in range(size):
        for x in range(size):
            t = (x + y) / (2 * (size - 1))
            px[x, y] = tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3)) + (255,)
    return img


def draw_glyph(img, ox, oy, scale, pin_c, lines_c):
    """Desenha o simbolo (unidades do icone de 108) na imagem, com origem ox,oy e escala px/unidade."""
    d = ImageDraw.Draw(img)
    cx, cy = pin_c

    def to_px(x, y):
        return ox + x * scale, oy + y * scale

    shadow = Image.new('RGBA', img.size, (0, 0, 0, 0))
    fill_pin(ImageDraw.Draw(shadow), to_px, scale, cx, cy + 2.2, (0, 0, 0, 51))
    img.alpha_composite(shadow)
    fill_pin(d, to_px, scale, cx, cy, hexrgb(WHITE))
    r = DOT_R * scale
    pcx, pcy = ox + cx * scale, oy + cy * scale
    d.ellipse([pcx - r, pcy - r, pcx + r, pcy + r], fill=hexrgb(PINK))
    w = LINE_W * scale
    for x1, y, x2 in lines_c:
        d.rounded_rectangle([ox + x1 * scale - w / 2, oy + y * scale - w / 2, ox + x2 * scale + w / 2, oy + y * scale + w / 2],
                            radius=w / 2, fill=hexrgb(PINK_LIGHT))


def icon_square(px, pin_c, lines_c, crop=18):
    """Icone quadrado sem mascara mostrando a area visivel (108 - 2*crop unidades)."""
    big = px * SS
    img = gradient_square(big)
    scale = big / (108 - 2 * crop)
    draw_glyph(img, -crop * scale, -crop * scale, scale, pin_c, lines_c)
    return img.resize((px, px), Image.LANCZOS)


def masked(img, shape='squircle'):
    s = img.width * SS
    m = Image.new('L', (s, s), 0)
    dm = ImageDraw.Draw(m)
    if shape == 'circle':
        dm.ellipse([0, 0, s - 1, s - 1], fill=255)
    else:
        dm.rounded_rectangle([0, 0, s - 1, s - 1], radius=int(s * 0.3), fill=255)
    out = img.copy()
    out.putalpha(m.resize(img.size, Image.LANCZOS))
    return out


def word_font(size, weight='Bold'):
    f = ImageFont.truetype(FONT, size)
    f.set_variation_by_name(weight)
    return f


def draw_wordmark(img, x, baseline, size, color, dot_color):
    f = word_font(size)
    d = ImageDraw.Draw(img)
    d.text((x, baseline), WORD, font=f, fill=hexrgb(color), anchor='ls')
    for i in WORD_DOTS:
        pen = x + f.getlength(WORD[:i])
        cx, cy, r = pen + I_DOT_X * size, baseline - I_DOT_Y * size, I_DOT_R * size
        d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=hexrgb(dot_color))
    return f.getlength(WORD)


def text(img, xy, s, size, color, weight='Medium', anchor='la'):
    ImageDraw.Draw(img).text(xy, s, font=word_font(size, weight), fill=hexrgb(color), anchor=anchor)


def feature_graphic(path, pin_c, lines_c):
    W, H = 1024, 500
    img = Image.new('RGBA', (W * SS // 2, H * SS // 2))
    top, bot = hexrgb('#F8FAFF'), hexrgb('#DCE4FA')
    d = ImageDraw.Draw(img)
    for y in range(img.height):
        t = y / (img.height - 1)
        d.line([(0, y), (img.width, y)], fill=tuple(int(top[i] + (bot[i] - top[i]) * t) for i in range(3)) + (255,))
    k = SS // 2
    icon = masked(icon_square(232 * k, pin_c, lines_c))
    img.alpha_composite(icon, (84 * k, 134 * k))
    draw_wordmark(img, 372 * k, 262 * k, 108 * k, NAVY, PINK)
    text(img, (376 * k, 300 * k), 'Só as corridas que valem a pena', 34 * k, '#414450')
    img = img.resize((W, H), Image.LANCZOS).convert('RGB')
    img.save(path, optimize=True)


def preview_sheet(path, pin_c, lines_c):
    W, H = 1280, 900
    img = Image.new('RGBA', (W, H), hexrgb('#FFFFFF'))
    d = ImageDraw.Draw(img)
    text(img, (48, 40), 'Ligeirinho · logo nova', 34, NAVY, 'Bold')
    text(img, (48, 88), 'Pino inclinado para a frente (sua zona) com rastros de velocidade. Pingos dos "i" em rosa.', 20, '#414450')
    # fundos de tela claro e escuro com o icone
    for i, (bg, fg) in enumerate([('#E9EEF8', '#15171F'), ('#121319', '#E0E2EA')]):
        x0 = 48 + i * 600
        d.rounded_rectangle([x0, 140, x0 + 560, 420], radius=36, fill=hexrgb(bg))
        for j, shape in enumerate(['squircle', 'circle']):
            ic = masked(icon_square(150, pin_c, lines_c), shape)
            img.alpha_composite(ic, (x0 + 80 + j * 230, 180))
            text(img, (x0 + 155 + j * 230, 352), 'Ligeirinho', 22, fg, 'Bold', 'ma')
    # nome com o emblema, no tema claro e no escuro
    for i, (bg, ink, dot) in enumerate([('#F8FAFF', NAVY, PINK), ('#121319', NAVY_DARK_UI, PINK_DARK_UI)]):
        x0 = 48 + i * 600
        d.rounded_rectangle([x0, 450, x0 + 560, 640], radius=36, fill=hexrgb(bg))
        em = masked(icon_square(112, pin_c, lines_c))
        img.alpha_composite(em, (x0 + 40, 489))
        draw_wordmark(img, x0 + 176, 572, 62, ink, dot)
    # icone tematico (uma cor) e marca do botao flutuante
    d.rounded_rectangle([48, 670, 1208, 860], radius=36, fill=hexrgb('#ECEEF8'))
    mono = Image.new('RGBA', (150 * SS, 150 * SS), hexrgb('#DAE2FC'))
    scale = mono.width / 72
    md = ImageDraw.Draw(mono)
    cx, cy = pin_c
    fill_pin(md, lambda x, y: ((x - 18) * scale, (y - 18) * scale), scale, cx, cy, hexrgb('#2D3449'))
    r = DOT_R * scale
    md.ellipse([(cx - 18) * scale - r, (cy - 18) * scale - r, (cx - 18) * scale + r, (cy - 18) * scale + r], fill=hexrgb('#DAE2FC'))
    w = LINE_W * scale
    for x1, y, x2 in lines_c:
        md.rounded_rectangle([(x1 - 18) * scale - w / 2, (y - 18) * scale - w / 2, (x2 - 18) * scale + w / 2, (y - 18) * scale + w / 2],
                             radius=w / 2, fill=hexrgb('#2D3449'))
    img.alpha_composite(masked(mono.resize((150, 150), Image.LANCZOS), 'circle'), (96, 690))
    text(img, (270, 740), 'Ícone temático (Android 13+): o mesmo desenho em uma cor', 22, '#414450')
    text(img, (270, 780), 'O botão flutuante usa só o pino, com borda branca para aparecer no mapa', 22, '#414450')
    img.convert('RGB').save(path, optimize=True)


def main():
    res_dir, out_dir = sys.argv[1], sys.argv[2]
    os.makedirs(out_dir, exist_ok=True)
    pin_c, poly_c, lines_c, far = compose()
    print(f'centro do pino {pin_c[0]:.2f},{pin_c[1]:.2f} · ponto mais longe do centro {far:.1f} (area segura: 33)')
    if far > 33:
        raise SystemExit('o desenho passou da area segura do icone')
    write_vectors(res_dir, pin_c, lines_c)
    masked(icon_square(512, pin_c, lines_c), 'squircle')
    icon_square(512, pin_c, lines_c).convert('RGB').save(os.path.join(out_dir, 'icone-play-512.png'), optimize=True)
    feature_graphic(os.path.join(out_dir, 'imagem-destaque-1024x500.png'), pin_c, lines_c)
    preview_sheet(os.path.join(out_dir, 'previa-logo.png'), pin_c, lines_c)
    print('  imagens em', out_dir)


if __name__ == '__main__':
    main()
