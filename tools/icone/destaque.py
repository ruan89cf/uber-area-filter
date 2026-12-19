"""
Imagem de destaque da Google Play (1024 x 500): icone + nome estilizado + frase (sem marcas de outras empresas).
Uso: python -I destaque.py <icone-512.png> <Montserrat-BlackItalic-merged.ttf> <saida.png>
(o icone-512.png sai do icone_v2.py; a fonte sai do Google Fonts, ver marca_nome.py)
"""
import os
import sys

from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import marca_nome  # noqa: E402

FONT_DIR = os.path.join(HERE, '..', '..', 'app', 'src', 'main', 'res', 'font')
INK = (0x11, 0x11, 0x14)
MUTED = (0x45, 0x45, 0x4D)


def rounded(img, radius_frac=0.22):
    m = Image.new('L', (img.width * 4, img.height * 4), 0)
    ImageDraw.Draw(m).rounded_rectangle([0, 0, m.width - 1, m.height - 1], radius=int(m.width * radius_frac), fill=255)
    out = img.convert('RGBA')
    out.putalpha(m.resize(img.size, Image.LANCZOS))
    return out


def build(icon_path, font_path, out_path):
    W, H = 1024, 500
    img = Image.new('RGB', (W, H), (255, 255, 255))
    d = ImageDraw.Draw(img)

    icon = rounded(Image.open(icon_path).convert('RGB').resize((250, 250), Image.LANCZOS))
    img.paste(icon, (62, 125), icon)

    paths, box = marca_nome.build(font_path)
    name = marca_nome.render(paths, box, 62, marca_nome.LIGHT, (255, 255, 255))
    x = 352
    img.paste(name, (x, 168))

    f1 = ImageFont.truetype(os.path.join(FONT_DIR, 'inter_semibold.ttf'), 33)
    f2 = ImageFont.truetype(os.path.join(FONT_DIR, 'inter_medium.ttf'), 29)
    d.text((x + 6, 262), 'Filtro de ofertas de corrida', font=f1, fill=INK)
    d.text((x + 6, 306), 'para motoristas de aplicativo', font=f2, fill=MUTED)
    img.save(out_path)
    return out_path


if __name__ == '__main__':
    print(build(sys.argv[1], sys.argv[2], sys.argv[3]))
