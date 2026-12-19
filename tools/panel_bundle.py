#!/usr/bin/env python3
"""Arma el paquete del panel de la pantalla de abajo (panel v4) para copiarlo a la consola.

uso: tools/panel_bundle.py <recursos> [salida=work/panel]   (lo llama tools/panel_assets.py, que saca los recursos)

- Código (de este repo): panel-web/.
- Del juego (de la copia propia, extraído por panel_assets.py): dibujos de habilidades, objetos, retratos, clases y
  estados, la letra TikaFont y los textos en español y en inglés → img/, TikaFont.ttf, datos-es.js y datos-en.js.
La salida lleva material del juego: va a work/ (ignorado por git), nunca al repo ni al APK. Se copia con
  tools/panel_push.sh   (adb push suelto no puede crear carpetas en Android/data)
"""
import csv, glob, json, os, re, shutil, sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)


def sin_marco(de, a):
    """Ability picture without the black frame the game draws around it (the panel draws its own)."""
    from PIL import Image
    im = Image.open(de).convert('RGBA'); w, h = im.size
    im.crop((round(w * .0735), round(h * .173), round(w * .9195), round(h * .936))).save(a, optimize=True)


def main():
    assets = sys.argv[1]
    prev = os.path.join(assets, 'fijos')   # letra, vida, maná, borde y características
    out = sys.argv[2] if len(sys.argv) > 2 else os.path.join(ROOT, 'work', 'panel')
    sys.path.insert(0, HERE)

    if os.path.isdir(out):
        shutil.rmtree(out)
    for d in ('img/ab', 'img/obj', 'img/ret', 'img/est', 'img/clase', 'img/casa', 'img/papel'):
        os.makedirs(os.path.join(out, d))
    for f in ('index.html', 'panel.css', 'panel.js', 'gatos.js', 'ingles.js', 'terreno.svg'):
        shutil.copy(os.path.join(ROOT, 'panel-web', f), out)
    shutil.copy(os.path.join(prev, 'TikaFont.ttf'), out)
    for f in glob.glob(os.path.join(prev, 'img', '*.png')):
        n = os.path.basename(f)
        if n in ('vida.png', 'mana.png') or n.startswith('st-'):
            shutil.copy(f, os.path.join(out, 'img', n))

    papeles(assets, os.path.join(out, 'img', 'papel'))
    from panel_art import main as arte
    arte(assets, out)
    for lang, col in (('es', 'sp'), ('en', 'en')):
        idioma(assets, out, lang, col)


# papeles, cintas y celo del juego (imágenes de ui.swf): id → nombre
PAPEL = {1: 'hoja', 112: 'ficha', 151: 'celo', 867: 'celo2', 193: 'nota', 1167: 'cinta', 2973: 'tira', 3629: 'hoja-ancha',
         3634: 'cajas', 3725: 'noche', 3868: 'mancha', 840: 'pata'}


def papeles(assets, dst):
    from PIL import Image
    for i, n in PAPEL.items():
        im = Image.open(os.path.join(assets, 'out', 'papel', f'{i}.png')).convert('RGBA')
        if n == 'cajas':                  # la fila de cajas del inventario: la del medio, abierta
            a = im.getchannel('A').load()
            lleno = [any(a[x, y] for y in range(0, im.height, 3)) for x in range(im.width)]
            tramos, ini = [], None
            for x, v in enumerate(lleno + [False]):
                if v and ini is None:
                    ini = x
                elif not v and ini is not None:
                    tramos.append((ini, x)); ini = None
            ini, fin = tramos[len(tramos) // 2]
            im, n = im.crop((ini, 0, fin, im.height)), 'caja'
            im = im.crop(im.getbbox())
        im.save(os.path.join(dst, n + '.webp'), quality=88, method=6)


def idioma(assets, out, lang, col):
    """Textos en un idioma (col = su columna en combined.csv) → datos-<lang>.js, y los dibujos que usan."""
    from panel_habilidades import parse  # lector de .gon
    J = lambda n: json.load(open(os.path.join(assets, lang, n), encoding='utf-8'))
    hab, obj, ene, pal = J('habilidades.json'), J('objetos.json'), J('enemigos.json'), J('palabras.json')
    capas = json.load(open(os.path.join(assets, 'obj_capas.json')))
    o = os.path.join(assets, 'out')

    # --- habilidades: id → [nombre, descripción, icono, maná, emblema, elementos, clase, límite] (clase: la de su collar o
    #     «Colorless» para las universales; el panel pinta cada carta de ese color)
    abdir = glob.glob(os.path.join(o, 'abil', '*', 'sprites')) or glob.glob(os.path.join(o, 'abil', '*'))
    HAB, iconos = {}, set()
    for k, v in hab.items():
        if v.get('nombre') or v.get('desc'):
            HAB[k] = [v.get('nombre') or '', v.get('desc') or '', v.get('icono'), v.get('mana'), v.get('tipo') or '', v.get('elementos') or [],
                      v.get('clase') or '', v.get('lim') or '']
            if v.get('icono'):
                iconos.add(v['icono'])
    for i in iconos:
        for d in abdir:
            f = os.path.join(d, f'{i}.png')
            if os.path.isfile(f):
                sin_marco(f, os.path.join(out, 'img', 'ab', f'{i}.png'))
                break

    # --- objetos: habilidad wp_X → ficha (si varios usan la misma, gana el que se llama X)
    def dibujo_objeto(tipo, frame):
        sprite = {'weapon': 'WeaponIcon', 'trinket': 'TrinketIcon', 'neck': 'NeckItemIcon', 'face': 'FaceItemIcon',
                  'head': 'HeadItemIcon'}.get(tipo)
        hijos = capas.get(sprite, {}).get(str(frame)) if sprite and frame else None
        if not hijos:
            return None
        h = hijos[0]
        for f in (os.path.join(o, 'objetos-limpios', 'shapes', f'{h}.png'),
                  os.path.join(o, 'objetos-limpios', 'sprites', f'DefineSprite_{h}', '1.png')):
            if os.path.isfile(f):
                return f
        return None
    OBJ = {}
    for k, v in sorted(obj.items()):
        wp = v.get('habilidad')
        if not wp or not v.get('nombre'):
            continue
        if wp in OBJ and wp[3:] != k:
            continue
        f = dibujo_objeto(v.get('tipo'), v.get('fotograma'))
        if f:
            shutil.copy(f, os.path.join(out, 'img', 'obj', f'{k}.png'))
        usos = v.get('usos')
        OBJ[wp] = {'k': k, 'n': v['nombre'], 'd': v.get('desc') or '', 't': v.get('tipo'), 'r': v.get('rareza'),
                   'u': usos if isinstance(usos, (str, int)) else (usos[0] if isinstance(usos, list) and usos else None),
                   'c': bool(v.get('consumible')), 'ic': bool(f)}

    OBJK = {}
    for k, v in sorted(obj.items()):
        if not v.get('nombre'):
            continue
        f = os.path.join(out, 'img', 'obj', f'{k}.png')
        if not os.path.isfile(f):
            g = dibujo_objeto(v.get('tipo'), v.get('fotograma'))
            if g:
                shutil.copy(g, f)
        OBJK[k] = [v['nombre'], v.get('desc') or '', v.get('tipo'), os.path.isfile(f), v.get('fotograma'), v.get('habilidad'), v.get('rareza')]
    pas = J('pasivas.json')
    PAS = {k: [v['nombre'], v.get('desc') or '', v.get('clase')] for k, v in pas.items() if v.get('nombre')}

    # --- enemigos: clave del nombre (ENEMY_LILRAT_NAME) → ficha
    claves = {}
    for f in sorted(glob.glob(os.path.join(assets, 'data', 'characters', '*.gon'))):
        for k, v in parse(open(f, encoding='utf-8-sig').read()).items():
            g = v.get('graphics') if isinstance(v, dict) else None
            if isinstance(g, dict) and isinstance(g.get('name'), str):
                claves.setdefault(g['name'], k)
    retdir = {re.sub(r'^DefineSprite_\d+_', '', os.path.basename(d)): d for d in glob.glob(os.path.join(o, 'retratos', '*'))}
    # enemigos que son gatos: no traen retrato, el juego los monta con las piezas de custom_cats.gon (y el panel también)
    raros = parse(open(os.path.join(assets, 'data', 'custom_cats.gon'), encoding='utf-8-sig').read())
    num = lambda v, d=None: int(v) if str(v).lstrip('-').isdigit() else d

    def piezas(nombre):
        c = raros.get(nombre) if isinstance(nombre, str) else None
        if not isinstance(c, dict) or num(c.get('default_frame')) is None or num(c.get('palette')) is None:
            return None
        base, tex = num(c['default_frame']), num(c.get('texture'), 1)
        cara = num(c.get('default_face'), base)
        dib = [tex, num(c['palette']), -1]
        for p in ('body', 'head', 'tail', 'leg1', 'leg2', 'arm1', 'arm2'):
            dib += [num(c.get(p), base), tex]
        for p in ('lefteye', 'righteye', 'lefteyebrow', 'righteyebrow', 'leftear', 'rightear', 'mouth'):
            dib += [num(c.get(p), base if 'ear' in p else cara), tex if 'ear' in p else 0]
        return dib
    ENE = {}
    for clave, k in claves.items():
        v = ene.get(k)
        if not v or not v.get('nombre'):
            continue
        ret = v.get('retrato')
        if ret and ret in retdir and os.path.isfile(os.path.join(retdir[ret], '1.png')):
            shutil.copy(os.path.join(retdir[ret], '1.png'), os.path.join(out, 'img', 'ret', f'{ret}.png'))
        else:
            ret = None
        ENE[clave] = {'n': v['nombre'], 'd': v.get('desc') or '', 'ret': ret,
                      'ab': [a for a in [v.get('ataque')] + (v.get('hechizos') or []) if a],
                      'b': v.get('bando') or 'enemies'}
        dib = None if ret else piezas(v.get('gato'))
        if dib:
            ENE[clave]['dib'] = dib

    # --- clases: nombre oficial en español, color de su collar (sprite ClassCollar de ui.swf) y su icono
    loc = {}
    with open(os.path.join(assets, 'data', 'text', 'combined.csv'), encoding='utf-8-sig', newline='') as fh:
        for row in csv.DictReader(fh):
            if row.get('KEY'):
                loc[row['KEY']] = (row.get(col) or row.get('en') or '').replace('&nbsp;', ' ').strip()
    colores = {'Fighter': '#B17373', 'Hunter': '#425D3D', 'Mage': '#787899', 'Medic': '#FDFDFD', 'Tank': '#857348',
               'Thief': '#FFFBB5', 'Monk': '#787878', 'Butcher': '#AC4457', 'Druid': '#5B4237', 'Tinkerer': '#97DFCB',
               'Necromancer': '#3E3A3D', 'Psychic': '#645379', 'Jester': '#FFFAFF', 'Colorless': '#909090'}
    icono_clase = {'Medic': 'Cleric'}
    # fila de palette.png con la que el juego tiñe a cada clase (y su menú, si lleva otra)
    filas = {}
    for f in glob.glob(os.path.join(assets, 'data', 'classes', '*.gon')):
        for c, v in parse(open(f, encoding='utf-8-sig').read()).items():
            g = v.get('graphics') if isinstance(v, dict) else None
            if isinstance(g, dict):
                n = g.get('hud_palette') or g.get('palette')
                if isinstance(n, str) and n.isdigit():
                    filas[c] = int(n)
    CLASES = {}
    for c, tinte in colores.items():
        nombre = loc.get(f'CAT_CLASS_{c.upper()}_NAME') or c
        d = glob.glob(os.path.join(o, 'ui', f'DefineSprite_*_FontIcon_{icono_clase.get(c, c)}'))
        if d and os.path.isfile(os.path.join(d[0], '1.png')):
            shutil.copy(os.path.join(d[0], '1.png'), os.path.join(out, 'img', 'clase', f'{c}.png'))
        CLASES[c] = [nombre, tinte, filas.get(c)]
    # clases añadidas por mods (work/mods/<mod>/): nombre del csv del mod, color e icono de su carpeta panel/
    MODS = os.environ.get('MEW_MODS', os.path.join(os.path.dirname(__file__), '..', 'work', 'mods'))
    for mod in sorted(glob.glob(os.path.join(MODS, '*'))):
        for f in glob.glob(os.path.join(mod, 'data', 'text', '*.csv')):
            with open(f, encoding='utf-8-sig', newline='') as fh:
                for row in csv.DictReader(fh):
                    if row.get('KEY'):
                        loc[row['KEY']] = (row.get(col) or row.get('en') or '').strip()
        extra = {}
        if os.path.isfile(os.path.join(mod, 'panel', 'clases.json')):
            extra = json.load(open(os.path.join(mod, 'panel', 'clases.json'), encoding='utf-8'))
        from eventos import parse as gparse, get
        for f in glob.glob(os.path.join(mod, 'data', 'classes', '*.gon*')):
            for c, v in gparse(open(f, encoding='utf-8').read()):
                if not isinstance(v, list) or c in CLASES:
                    continue
                meta = get(v, 'meta')
                clave = get(meta, 'name') if isinstance(meta, list) else None
                CLASES[c] = [loc.get(clave or '', c), (extra.get(c) or {}).get('color', '#909090'), None]
                ic = os.path.join(mod, 'panel', f'{c}.png')
                if os.path.isfile(ic):
                    shutil.copy(ic, os.path.join(out, 'img', 'clase', f'{c}.png'))
    d = glob.glob(os.path.join(o, 'ui', 'DefineSprite_*_FontIcon_retired'))  # icono de «jubilado» del juego
    if d and os.path.isfile(os.path.join(d[0], '1.png')):
        shutil.copy(os.path.join(d[0], '1.png'), os.path.join(out, 'img', 'jubilado.png'))

    # --- características y estados
    ST = [[k, loc.get(f'HOUSE_CAT_INFO_{n}_NAME', k), loc.get(f'HOUSE_CAT_INFO_{n}_DESC', '')]
          for k, n in (('str', 'STR'), ('dex', 'DEX'), ('con', 'CON'), ('int', 'INT'), ('spd', 'SPD'), ('cha', 'CHA'), ('lck', 'LCK'))]
    # los que enseña el juego sobre cada gato: el icono lo dice el propio juego en marcha (lo lee el port), así que van todos
    EST = {k: [v['nombre'], v.get('desc') or ''] for k, v in pal.items() if v.get('nombre')}
    from PIL import Image
    for f in glob.glob(os.path.join(o, 'estados-por-fotograma', '*.png')):
        if Image.open(f).convert('RGBA').getbbox():
            shutil.copy(f, os.path.join(out, 'img', 'est', os.path.basename(f)))
    for n in ('10', '27'):  # escudo y la «Z» del sueño (la siesta del reposo)
        f = os.path.join(o, 'estados-por-fotograma', f'{n}.png')
        if os.path.isfile(f):
            shutil.copy(f, os.path.join(out, 'img', 'est', f'{n}.png'))

    # --- sin partida cargada: logo del juego (ui.swf, sprite 2580 «title», fotograma 1) en blanco y excavado en la tierra
    f = os.path.join(o, 'titulo', 'logo.svg')
    if os.path.isfile(f):
        d = re.search(r'<path d="([^"]+)"', open(f, encoding='utf-8').read())[1]
        capa = lambda **k: '<path d="%s" fill-rule="evenodd" %s/>' % (d, ' '.join(f'{a.replace("_", "-")}="{v}"' for a, v in k.items()))
        borde = lambda c, w: capa(fill=c, stroke=c, stroke_width=w, stroke_linejoin='round', stroke_linecap='round')
        open(os.path.join(out, 'img', 'logo.svg'), 'w').write(
            '<svg xmlns="http://www.w3.org/2000/svg" viewBox="-375 -95 750 195">' + borde('#120c0d', 47) + borde('#5d4a41', 37)
            + borde('#120c0d', 28) + '<g transform="translate(0 5)">' + capa(fill='#8d7f77') + '</g>' + capa(fill='#f4eee4') + '</svg>')

    # --- la casa: iconos (FontIcon_* de ui.swf, exportados a out/ui-extra), qué hace cada estadística y lo que da
    #     cada mueble (data/furniture_effects.gon) → MUE: mueble → [comodidad, estimulación, atractivo, mutación, salud]
    from PIL import Image
    for f in glob.glob(os.path.join(o, 'ui-extra', 'DefineSprite_*_FontIcon_*', '1.png')):
        n = os.path.basename(os.path.dirname(f)).split('FontIcon_')[1]
        im = Image.open(f).convert('RGBA'); im.thumbnail((96, 96), Image.LANCZOS); im.save(os.path.join(out, 'img', 'casa', f'{n}.png'))
    # moneda y comida del contador del mapa (map.swf: CoinZoomer 1275 y FoodZoomer 1272, último fotograma = tamaño real)
    for sprite, nombre in (('1275_CoinZoomer', 'moneda'), ('1272_FoodZoomer', 'comida')):
        fs = sorted(glob.glob(os.path.join(o, 'map', f'DefineSprite_{sprite}', '*.png')),
                    key=lambda f: int(os.path.basename(f)[:-4]))
        if fs:
            im = Image.open(fs[-1]).convert('RGBA'); im = im.crop(im.getbbox()); im.thumbnail((72, 72), Image.LANCZOS)
            im.save(os.path.join(out, 'img', 'casa', f'{nombre}.png'))
    CASA = [[k, limpiar_txt(loc.get(f'KEYWORD_{k.upper()}_NAME', k)), loc.get(f'KEYWORD_{k.upper()}_DESC', '')]
            for k in ('comfort', 'stimulation', 'appeal', 'evolution', 'health')]
    MUE = {}
    fe = parse(open(os.path.join(assets, 'data', 'furniture_effects.gon'), encoding='utf-8').read())
    for k, v in fe.items():
        if isinstance(v, dict):
            fila = [int(float(v.get(x, 0) or 0)) for x in ('Comfort', 'Stimulation', 'Appeal', 'Evolution', 'Health')]
            if any(fila):
                MUE[k] = fila
    ENDO = [loc.get(f'HOUSE_CAT_INFO_INBRED{i}', '') for i in range(5)]
    ZONA = {k[len('AREA_NAME_'):].lower(): v for k, v in loc.items() if k.startswith('AREA_NAME_') and not k.endswith('_BANNER')}
    sys.path.insert(0, HERE)
    from eventos import eventos
    EV = eventos(assets, loc, lambda s: (pal.get(s) or {}).get('nombre') or s,
                 lambda k: (obj.get(k) or {}).get('nombre'), lang)
    from stat_mods import stat_mods
    from eventos import parse as parse_gon
    STMOD, TRAST = stat_mods(assets)
    # lesiones (al caer en combate): nombre en español y qué resta (ya va restado en la partida)
    from stat_mods import fila
    LES = {}
    for k, v in parse_gon(open(os.path.join(assets, 'data', 'injuries.gon'), encoding='utf-8').read()):
        if isinstance(v, list):
            t = next((x for kk, x in v if kk == 'text'), '')
            LES[k] = [loc.get(t.strip('"'), k), fila(next((x for kk, x in v if kk == 'stats'), []))]

    with open(os.path.join(out, f'datos-{lang}.js'), 'w', encoding='utf-8') as fh:
        fh.write('// Generado por tools/panel_bundle.py con textos del juego (solo para la copia propia).\n')
        for n, v in (('HAB', HAB), ('OBJ', OBJ), ('OBJK', OBJK), ('PAS', PAS), ('ENE', ENE), ('CLASES', CLASES), ('ST', ST), ('EST', EST),
                     ('CASA', CASA), ('MUE', MUE), ('ENDO', ENDO), ('ZONA', ZONA), ('EVENTOS', EV),
                     ('STMOD', STMOD), ('TRAST', TRAST), ('LES', LES)):
            fh.write(f'const {n} = {json.dumps(v, ensure_ascii=False, separators=(",", ":"))};\n')
    tam = sum(os.path.getsize(os.path.join(r, f)) for r, _, fs in os.walk(out) for f in fs)
    print(f'{lang}: habilidades {len(HAB)} ({len(iconos)} dibujos) · objetos {len(OBJ)} · enemigos {len(ENE)} · '
          f'clases {len(CLASES)} · estados {len(EST)} · eventos {len(EV)} · muebles {len(MUE)} · {tam >> 20} MB en {out}')


def limpiar_txt(t):
    return re.sub(r'\[[^\]]*\]', '', t).strip()


if __name__ == '__main__':
    main()
