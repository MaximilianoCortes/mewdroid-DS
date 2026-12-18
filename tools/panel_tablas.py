#!/usr/bin/env python3
"""Tablas de objetos, enemigos, pasivas y palabras clave (estados) para el panel (lo usa panel_assets.py).

uso: panel_tablas.py <carpeta data> <carpeta salida> [portraits_symbols.txt] [columna de idioma]
Escribe objetos.json, enemigos.json, pasivas.json y palabras.json con los textos en español.
La salida lleva textos del juego: es para la copia propia, nunca para el repo.
"""
import csv, glob, json, os, re, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from panel_habilidades import parse  # noqa: E402  (mismo lector de GON)


def cargar(patron):
    out = {}
    for f in sorted(glob.glob(patron)):
        for k, v in parse(open(f, encoding='utf-8-sig').read()).items():
            if isinstance(v, dict):
                v['_file'] = os.path.basename(f)
                out[k] = v
    return out


def main():
    data, salida = sys.argv[1], sys.argv[2]
    col = sys.argv[4] if len(sys.argv) > 4 else 'sp'      # columna de combined.csv: sp, en…
    retratos = set()
    if len(sys.argv) > 3:
        retratos = {l.split()[1] for l in open(sys.argv[3]) if len(l.split()) > 1}

    loc = {}
    with open(os.path.join(data, 'text', 'combined.csv'), encoding='utf-8-sig', newline='') as fh:
        for row in csv.DictReader(fh):
            if row.get('KEY'):
                loc[row['KEY']] = (row.get(col) or row.get('en') or '').replace('&nbsp;', ' ').strip()
    t = lambda k: loc.get(k, '') if isinstance(k, str) else ''

    # --- objetos: arma, comida (abalorio consumible), cuello, cabeza, cara
    objetos = {}
    for k, v in cargar(os.path.join(data, 'items', '*.gon')).items():
        if 'kind' not in v:
            continue
        objetos[k] = {
            'nombre': t(v.get('name')), 'desc': t(v.get('desc')), 'tipo': v.get('kind'),
            'fotograma': int(v['frame']) if str(v.get('frame', '')).isdigit() else None,
            'habilidad': v.get('ability'), 'consumible': v.get('consumable') == 'true',
            'usos': v.get('durability'), 'rareza': v.get('rarity'),
        }
        if isinstance(v.get('aux'), str):   # «Obtiene {aux} de maná»: cada objeto tiene su cifra
            objetos[k]['desc'] = objetos[k]['desc'].replace('{aux}', v['aux'])

    # --- enemigos (y jefes): nombre, descripción, vida, habilidades, retrato
    enemigos = {}
    for k, v in cargar(os.path.join(data, 'characters', '*.gon')).items():
        g = v.get('graphics', {}) if isinstance(v.get('graphics'), dict) else {}
        props = v.get('properties', {}) if isinstance(v.get('properties'), dict) else {}
        ab = v.get('abilities', {}) if isinstance(v.get('abilities'), dict) else {}
        hechizos = ab.get('spells', [])
        hechizos = hechizos if isinstance(hechizos, list) else [hechizos]
        mc = g.get('movieclip')
        mc = mc[0] if isinstance(mc, list) and mc else mc
        mc = mc if isinstance(mc, str) else None
        enemigos[k] = {
            'nombre': t(g.get('name')), 'desc': t(g.get('tooltip')),
            'vida': props.get('health'), 'mueve': props.get('movement'), 'bando': props.get('faction'),
            'ataque': ab.get('attack'), 'hechizos': [h for h in hechizos if isinstance(h, str)],
            'retrato': (mc + 'Portrait') if mc and (mc + 'Portrait') in retratos else None,
            'archivo': v['_file'], 'gato': g.get('custom_cat_data') if g.get('movieclip') == '_CAT' else None,
        }

    # --- pasivas de gato
    pasivas = {}
    for k, v in cargar(os.path.join(data, 'passives', '*.gon')).items():
        pasivas[k] = {'nombre': t(v.get('name')), 'desc': t(v.get('desc')), 'clase': v.get('class')}

    # --- palabras clave / estados (veneno, sangrado, aturdido…)
    palabras = {}
    for k, v in parse(open(os.path.join(data, 'keyword_tooltips.gon'), encoding='utf-8-sig').read()).items():
        if not isinstance(v, dict):
            continue
        desc = v.get('tooltip') or v.get('tooltip_stackless') or v.get('tooltip_stacks') or v.get('tooltip_stacks_pos')
        palabras[k] = {'nombre': t(v.get('name')), 'desc': t(desc), 'alias': v.get('alias'),
                       'icono': int(v['icon_frame']) if str(v.get('icon_frame', '')).isdigit() else None}

    for nombre, tabla in (('objetos', objetos), ('enemigos', enemigos), ('pasivas', pasivas), ('palabras', palabras)):
        json.dump(tabla, open(os.path.join(salida, nombre + '.json'), 'w', encoding='utf-8'),
                  ensure_ascii=False, indent=1, sort_keys=True)
        print(f'{nombre}: {len(tabla)} · {sum(1 for x in tabla.values() if x.get("nombre"))} con nombre ({col})')
    print('enemigos con retrato:', sum(1 for x in enemigos.values() if x['retrato']))


if __name__ == '__main__':
    main()
