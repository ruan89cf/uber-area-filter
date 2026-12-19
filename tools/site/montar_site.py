"""Monta server/lambda/landing.html a partir de tools/site/landing.template.html.

Coloca a logo e o nome do Ligeirinho (os mesmos vetores do app, convertidos para SVG) dentro da pagina.
Uso (na pasta do projeto):  python tools/site/montar_site.py
Depois: powershell -File server/deploy.ps1
"""
import pathlib
import subprocess
import sys
import urllib.parse

ROOT = pathlib.Path(__file__).resolve().parents[2]
TOOL = ROOT / 'tools/site/vetor_para_svg.py'
RES = ROOT / 'app/src/main/res'


def svg(drawable, prefix):
    out = subprocess.run([sys.executable, '-I', str(TOOL), str(drawable), prefix], capture_output=True, text=True,
                         encoding='utf-8', check=True).stdout.strip()
    return out


logo = svg(RES / 'drawable/logo_ligeirinho.xml', 'lg')
nome = svg(RES / 'drawable/logo_nome.xml', 'nm')
nome_noite = svg(RES / 'drawable-night/logo_nome.xml', 'nn')
favicon = 'data:image/svg+xml,' + urllib.parse.quote(svg(RES / 'drawable/logo_ligeirinho.xml', 'fv'))

page = (ROOT / 'tools/site/landing.template.html').read_text(encoding='utf-8')
for key, val in {'{{LOGO_SVG}}': logo, '{{NOME_SVG}}': nome, '{{NOME_NOITE_SVG}}': nome_noite, '{{FAVICON}}': favicon}.items():
    assert page.count(key) == 1, key
    page = page.replace(key, val)
dest = ROOT / 'server/lambda/landing.html'
dest.write_text(page, encoding='utf-8', newline='\n')
print(f'{dest.relative_to(ROOT)}: {len(page.encode()) // 1024} KB')
