#!/usr/bin/env python3
"""Lector de GON y tabla de habilidades para el panel de la segunda pantalla (lo usa panel_assets.py).

Lee data/abilities/*.gon y data/ability_templates/*.gon (formato GON de Glaiel Games: «clave valor»,
bloques {…} y listas […]), resuelve variant_of / template y saca de cada habilidad: nombre y
descripción en español (data/text/combined.csv), maná, clase, tipo de icono y fotograma del icono.

uso: panel_habilidades.py <carpeta data> <ability_frames.tsv> <salida.json> [columna de idioma]
La salida lleva textos del juego: es para la copia propia, nunca para el repo.
"""
import csv, glob, json, os, re, sys

TOKEN = re.compile(r'"(?:[^"\\]|\\.)*"|[{}\[\]]|[^\s{}\[\]"]+')


def strip_comments(s):
    out, i, n, q = [], 0, len(s), False
    while i < n:
        ch = s[i]
        if ch == '"':
            q = not q
        if not q and s.startswith('//', i):
            j = s.find('\n', i)
            i = n if j < 0 else j
            continue
        if not q and s.startswith('/*', i):
            j = s.find('*/', i + 2)
            i = n if j < 0 else j + 2
            continue
        out.append(ch)
        i += 1
    return ''.join(out)


def parse(text):
    toks = TOKEN.findall(strip_comments(text))
    pos = 0

    def val(t):
        return t[1:-1] if t.startswith('"') else t

    def obj(end):
        nonlocal pos
        o = {}
        while pos < len(toks) and toks[pos] != end:
            k = val(toks[pos]); pos += 1
            if pos >= len(toks):
                break
            t = toks[pos]
            if t == '{':
                pos += 1; v = obj('}'); pos += 1
            elif t == '[':
                pos += 1; v = arr(); pos += 1
            else:
                v = val(t); pos += 1
            o[k] = v  # clave repetida: gana la última
        return o

    def arr():
        nonlocal pos
        a = []
        while pos < len(toks) and toks[pos] != ']':
            t = toks[pos]
            if t == '{':
                pos += 1; a.append(obj('}')); pos += 1
            elif t == '[':
                pos += 1; a.append(arr()); pos += 1
            else:
                a.append(val(t)); pos += 1
        return a

    return obj(None)


def merge(base, over):
    out = dict(base)
    for k, v in over.items():
        if isinstance(v, dict) and isinstance(out.get(k), dict):
            out[k] = merge(out[k], v)
        else:
            out[k] = v
    return out


def main():
    data, frames_tsv, out_path = sys.argv[1:4]
    col = sys.argv[4] if len(sys.argv) > 4 else 'sp'      # columna de combined.csv: sp, en…
    raw = {}
    for f in sorted(glob.glob(os.path.join(data, 'abilities', '*.gon'))):
        for k, v in parse(open(f, encoding='utf-8-sig').read()).items():
            if isinstance(v, dict):
                v['_file'] = os.path.basename(f)
                raw[k] = v
    templates = {}
    for f in sorted(glob.glob(os.path.join(data, 'ability_templates', '*.gon'))):
        for k, v in parse(open(f, encoding='utf-8-sig').read()).items():
            if isinstance(v, dict):
                templates[k] = v

    loc = {}
    with open(os.path.join(data, 'text', 'combined.csv'), encoding='utf-8-sig', newline='') as fh:
        for row in csv.DictReader(fh):
            k = row.get('KEY')
            if k:
                loc[k] = (row.get(col) or row.get('en') or '').strip()

    frames = {}
    for line in open(frames_tsv, encoding='utf-8'):
        n, label = line.rstrip('\n').split('\t')
        frames.setdefault(label, int(n))

    cache = {}

    def resolved(name, depth=0):
        if name in cache:
            return cache[name]
        a = raw.get(name, {})
        base = {}
        if depth < 12 and a.get('variant_of') in raw:
            base = resolved(a['variant_of'], depth + 1)
        t = a.get('template') or base.get('template')
        if t in templates:
            base = merge(templates[t], base)
        r = merge(base, a)
        cache[name] = r
        return r

    def text(key):
        s = loc.get(key, '') if key else ''
        s = re.sub(r'&nbsp;', ' ', s)
        return s

    # emblema del marco, como en el juego: el que diga la habilidad o, si no dice nada, el de su plantilla
    emblema = {'movement': 'move teleport swap leave return jump_move', 'spawn': 'spawn', 'buff': 'self_buff multihit_self_buff',
               'melee': 'melee_attack melee_spell dash_attack trample_dash jump_attack tile_targeted_melee_attack',
               'ranged': 'ranged_attack lobbed_attack throw_attack straightshot_attack laser', 'magic': 'spell', 'debuff': 'targeted_status'}
    emblema = {t: e for e, ts in emblema.items() for t in ts.split()}
    otros = {'attack': 'melee', 'move': 'movement'}

    def elementos(v):
        if isinstance(v, dict):
            for k, x in v.items():
                if k in ('elements', 'element'):
                    yield from ([x] if isinstance(x, str) else [e for e in x if isinstance(e, str)])
                else:
                    yield from elementos(x)
        elif isinstance(v, list):
            for x in v:
                yield from elementos(x)

    def lim(d):
        c = bool(re.search(r'una vez por combate|once per battle', d, re.I))
        u = bool(re.search(r'una vez por turno|once per turn', d, re.I))
        return 'c' if c and not u else 't' if u and not c else None

    out = {}
    for name in raw:
        a = resolved(name)
        meta = a.get('meta', {}) if isinstance(a.get('meta'), dict) else {}
        cost = a.get('cost', {}) if isinstance(a.get('cost'), dict) else {}
        icon = frames.get(name) or frames.get(raw[name].get('variant_of', ''))
        if not icon:  # «Spin2», «Heathens2»…: la versión mejorada usa el icono de la normal
            base = re.sub(r'\d+$', '', name)
            icon = frames.get(base) or frames.get(raw.get(base, {}).get('variant_of', ''))
        icon = icon or None
        out[name] = {
            'nombre': text(meta.get('name')),
            'desc': text(meta.get('desc')),
            'mana': cost.get('mana'),
            'clase': meta.get('class'),
            'tipo': (lambda t: otros.get(t, t))(meta.get('type_icon') or a.get('type_icon') or emblema.get(a.get('template'))),
            'elementos': list(dict.fromkeys(e.lower() for e in elementos(a)))[:3],
            'icono': icon,
            # límite de usos, como lo cuenta su texto («una vez por combate/turno», «once per battle/turn»): «c» o «t»;
            # el panel apaga la carta al usarla. Si dice las dos cosas (Kamehameha), nada. (El bloque «cost» no vale:
            # «cantrip» lo llevan también habilidades sin límite.)
            'lim': lim(text(meta.get('desc'))),
            'archivo': a.get('_file'),
        }
    json.dump(out, open(out_path, 'w', encoding='utf-8'), ensure_ascii=False, indent=1, sort_keys=True)
    con_nombre = sum(1 for v in out.values() if v['nombre'])
    con_icono = sum(1 for v in out.values() if v['icono'])
    print(f'{len(out)} habilidades · {con_nombre} con nombre ({col}) · {con_icono} con icono')


if __name__ == '__main__':
    main()
