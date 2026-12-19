#!/usr/bin/env python3
"""Checks that every Spanish text of the panel (T`…` in panel.js, fixed text in index.html) has its translation in
every textos-<lang>.js, with the same gaps {0}, {1}…"""
import html.parser, json, os, re, subprocess, sys

WEB = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'panel-web')
leer = lambda f: open(os.path.join(WEB, f), encoding='utf-8').read()


def plantilla(s, j):
    """Reads a template literal from j (after the backtick): key with {0}, {1}… and where it ends."""
    k, n = '', 0
    while s[j] != '`':
        if s.startswith('${', j):
            j += 2; d = 1; k += '{%d}' % n; n += 1
            while d:
                if s[j] == '`':
                    j = plantilla(s, j + 1)[1]; continue
                if s[j] == '"':
                    j = s.index('"', j + 1)
                d += (s[j] == '{') - (s[j] == '}'); j += 1
        else:
            k += s[j]; j += 1
    return k, j + 1


class Fijos(html.parser.HTMLParser):
    out, saltar = set(), False

    def handle_starttag(self, tag, attrs):
        self.saltar = tag in ('script', 'style', 'title')
        self.out |= {v for a, v in attrs if a in ('aria-label', 'alt') and v}

    def handle_endtag(self, tag):
        self.saltar = False

    def handle_data(self, d):
        if d.strip() and not self.saltar:
            self.out.add(d.strip())


js = leer('panel.js')
claves = {plantilla(js, m.end())[0] for m in re.finditer(r'\bT`', js) if not js[:m.end()].endswith('con T`')}
f = Fijos(); f.feed(leer('index.html')); claves |= f.out
mal = False
for fichero in sorted(f for f in os.listdir(WEB) if re.fullmatch(r'textos-[a-z]+\.js', f)):
    TX = json.loads(subprocess.run(['node', '-e', leer(fichero) + ';console.log(JSON.stringify(TX))'], capture_output=True, text=True, check=True).stdout)
    faltan, sobran = sorted(claves - set(TX)), sorted(set(TX) - claves)
    huecos = [k for k in claves & set(TX) if sorted(re.findall(r'\{\d\}', k)) != sorted(re.findall(r'\{\d\}', TX[k]))]
    vacios = [k for k in claves & set(TX) if not TX[k].strip()]
    print(f'{fichero}: {len(claves)} texts · missing {faltan} · unused {sobran} · different gaps {huecos} · empty {vacios}')
    mal |= bool(faltan or huecos or vacios)
sys.exit(mal)
