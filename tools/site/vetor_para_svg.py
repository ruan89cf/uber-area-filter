"""Converte um VectorDrawable do Android (pathData = mesma linguagem do SVG) em SVG inline.

Uso: vetor_para_svg.py <drawable.xml> [id-prefixo]  -> imprime o <svg>
Suporta: path (fillColor, fillType, cor #AARRGGBB), gradiente linear do aapt:attr e group translate/scale.
"""
import sys
import xml.etree.ElementTree as ET

A = '{http://schemas.android.com/apk/res/android}'
src, prefix = sys.argv[1], (sys.argv[2] if len(sys.argv) > 2 else 'g')
root = ET.parse(src).getroot()
vw, vh = root.get(A + 'viewportWidth'), root.get(A + 'viewportHeight')
defs, body, n = [], [], [0]


def color(c):
    if not c:
        return None, 1.0
    c = c.lstrip('#')
    if len(c) == 8:
        return '#' + c[2:], int(c[:2], 16) / 255
    if len(c) == 6:
        return '#' + c, 1.0
    raise ValueError(c)


def walk(el, out):
    for ch in el:
        tag = ch.tag.split('}')[-1]
        if tag == 'group':
            tx, ty = ch.get(A + 'translateX', '0'), ch.get(A + 'translateY', '0')
            sx, sy = ch.get(A + 'scaleX', '1'), ch.get(A + 'scaleY', '1')
            inner = []
            walk(ch, inner)
            out.append(f'<g transform="translate({tx} {ty}) scale({sx} {sy})">' + ''.join(inner) + '</g>')
        elif tag == 'path':
            d = ch.get(A + 'pathData')
            rule = ' fill-rule="evenodd"' if ch.get(A + 'fillType') == 'evenOdd' else ''
            fill, alpha = color(ch.get(A + 'fillColor'))
            grad = next((g for g in ch.iter() if g.tag.split('}')[-1] == 'gradient'), None)
            if grad is not None:
                n[0] += 1
                gid = f'{prefix}{n[0]}'
                stops = ''.join(
                    f'<stop offset="{it.get(A + "offset")}" stop-color="{color(it.get(A + "color"))[0]}"/>'
                    for it in grad if it.tag.split('}')[-1] == 'item')
                defs.append(f'<linearGradient id="{gid}" gradientUnits="userSpaceOnUse" x1="{grad.get(A + "startX")}" '
                            f'y1="{grad.get(A + "startY")}" x2="{grad.get(A + "endX")}" y2="{grad.get(A + "endY")}">{stops}</linearGradient>')
                fill, alpha = f'url(#{gid})', 1.0
            op = f' fill-opacity="{alpha:.3f}"' if alpha < 1 else ''
            out.append(f'<path d="{d}" fill="{fill or "currentColor"}"{op}{rule}/>')


walk(root, body)
svg = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {vw} {vh}" role="img">'
       + (('<defs>' + ''.join(defs) + '</defs>') if defs else '') + ''.join(body) + '</svg>')
sys.stdout.reconfigure(encoding='utf-8')
print(svg)
