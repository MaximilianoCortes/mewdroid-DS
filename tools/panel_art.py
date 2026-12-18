#!/usr/bin/env python3
"""Vector art for the second-screen panel: your cats, their 2D animations and the game's own interface pieces.

usage: tools/panel_art.py <assets folder with swfs/ and textures/> <panel folder>   (called by panel_bundle.py)

The game draws cats and menus in greys and tints them with a row of textures/palette.png, so this keeps the greys as
palette columns and lets the page do the same. It reads the SWF shapes directly and writes, under <panel>/arte/:

  ui.js             PIEZA: interface pieces (SVG paths whose greys are classes g0…g15)
  ani.js            PALETA (palette rows), CABEZA (where ears, eyes and mouth go on every head) and ANI (the 2D
                    cat animations: for every frame, which part goes where)
  <part>-<n>.js     the cat parts, TROZO per file; the page only loads the ones your cats are made of

Like the rest of the package it is game art: for your own device only, never for the repository or the APK.
"""
import collections, json, math, os, re, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from panel_assets import Swf

TROZO = 12            # cat parts per file
# part -> (symbol, texture symbol is the child called «tex» of every frame)
PARTES = {'cuerpo': 'CatBody', 'cabeza': 'CatHead', 'cola': 'CatTail', 'pata': 'CatLeg', 'oreja': 'CatEar',
          'ojo': 'CatEye', 'ojod': 'CatEye_Right', 'cerrado': 'CatEyeClosed', 'cerradod': 'CatEyeClosed_Right',
          'ceja': 'CatEyebrow', 'boca': 'CatMouth', 'sonrisa': 'CatMouthSmile', 'abierta': 'CatMouthOpen',
          'gorro': 'HeadItemF', 'gorrob': 'HeadItemB', 'gafas': 'FaceItemF', 'gafasb': 'FaceItemB',
          'collar': 'NeckItemF', 'collarb': 'NeckItemB'}
ANIMACIONES = ('neutral standingIdle sittingIdle layingIdle sleepingIdle oldIdle proudIdle angryIdle scaredIdle '
               'scaredSittingIdle scaredLayingIdle standingToSitting sittingToStanding standingToLaying layingToStanding '
               'sittingToLaying layingToSitting walk run walkTimid walkProud walkOld swat hit cleanSelf stretch scratching '
               'hairballCough licking eating playfulRoll buttWiggle showButt hissing in_box_center in_box_side jumpFull '
               'die dead').split()
# instances the game hides unless the cat is hurt, has its claws out or is old (those two come out on their own)
SIN = {'scars', 'aux', 'greyhair', 'wrinkles'}


# ---- SWF shapes ----------------------------------------------------------------------------------

class Bits:
    def __init__(self, d, p):
        self.d, self.p = d, p * 8

    def u(self, n):
        if not n:
            return 0
        a, b = self.p >> 3, (self.p + n + 7) >> 3
        v = int.from_bytes(self.d[a:b], 'big') >> (b * 8 - self.p - n) & ((1 << n) - 1)
        self.p += n
        return v

    def s(self, n):
        v = self.u(n)
        return v - (1 << n) if n and v >> (n - 1) else v

    def byte(self):
        return (self.p + 7) >> 3


def matrix(d, p):
    b = Bits(d, p)
    a = e = 1.0
    r0 = r1 = 0.0
    if b.u(1):
        n = b.u(5); a = b.s(n) / 65536; e = b.s(n) / 65536
    if b.u(1):
        n = b.u(5); r0 = b.s(n) / 65536; r1 = b.s(n) / 65536
    n = b.u(5)
    tx, ty = b.s(n) / 20, b.s(n) / 20
    return (a, r0, r1, e, tx, ty), b.byte()


def mul(m, n):
    """n first, then m"""
    return (m[0] * n[0] + m[2] * n[1], m[1] * n[0] + m[3] * n[1], m[0] * n[2] + m[2] * n[3], m[1] * n[2] + m[3] * n[3],
            m[0] * n[4] + m[2] * n[5] + m[4], m[1] * n[4] + m[3] * n[5] + m[5])


UNO = (1, 0, 0, 1, 0, 0)


class Arte(Swf):
    """Swf + shape outlines + what every frame of a sprite places, with names, matrices and masks."""

    def __init__(self, path):
        super().__init__(path)
        d = self.d
        self.off = {self.u16(p): (c, p) for c, p, _ in self.tags(8 + (5 + (d[8] >> 3) * 4 + 7) // 8 + 4, len(d))
                    if c in (2, 22, 32, 83)}
        self._t, self._f = {}, {}

    def full(self, sid):
        if sid in self._t:
            return self._t[sid]
        d, dl, out = self.d, {}, []
        for code, p, _ in self.tags(*self.sprites[sid]):
            if code in (26, 70):
                fl, f2, q = d[p], d[p + 1] if code == 70 else 0, p + (1 if code == 26 else 2)
                dep = self.u16(q); q += 2
                if code == 70 and (f2 & 8 or (f2 & 16 and fl & 2)):
                    q = d.index(b'\0', q) + 1
                o = dict(dl.get(dep, {})) if fl & 1 else {}
                if fl & 2:
                    o['id'] = self.u16(q); q += 2
                if fl & 4:
                    o['m'], q = matrix(d, q)
                if fl & 8:                # colour transform: only skipped
                    b = Bits(d, q); a1, m1, n = b.u(1), b.u(1), b.u(4); b.u(n * 4 * (a1 + m1)); q = b.byte()
                if fl & 16:
                    q += 2
                if fl & 32:
                    e = d.index(b'\0', q); o['name'] = d[q:e].decode('utf-8', 'replace'); q = e + 1
                if fl & 64:
                    o['clip'] = self.u16(q)
                dl[dep] = o
            elif code in (28, 5):
                dl.pop(self.u16(p + (0 if code == 28 else 2)), None)
            elif code == 1:
                out.append(sorted(dl.items()))
        self._t[sid] = out
        return out

    # -- one shape: [(fill rgba | None, line (width, rgba) | None, [closed runs of segments])]
    def forma(self, i):
        if i not in self._f:
            self._f[i] = self._forma(*self.off[i])
        return self._f[i]

    def _forma(self, code, p):
        d, alfa = self.d, code >= 32
        u16 = self.u16

        def rgba(p, a):
            return (d[p], d[p + 1], d[p + 2], d[p + 3] if a else 255), p + (4 if a else 3)

        def grad(p, a, focal):
            n = d[p] & 15; p += 1
            st = []
            for _ in range(n):
                c, p = rgba(p + 1, a); st.append(c)
            return st[len(st) // 2], p + (2 if focal else 0)

        def fills(p):
            n = d[p]; p += 1
            if n == 255 and code >= 22:
                n = u16(p); p += 2
            out = []
            for _ in range(n):
                t = d[p]; p += 1
                if t == 0:
                    c, p = rgba(p, alfa)
                elif t in (16, 18, 19):
                    _, p = matrix(d, p); c, p = grad(p, alfa, t == 19)
                else:                     # bitmap: not used by the pieces we take
                    _, p = matrix(d, p + 2); c = None
                out.append(c)
            return out, p

        def lines(p):
            n = d[p]; p += 1
            if n == 255:
                n = u16(p); p += 2
            out = []
            for _ in range(n):
                w = u16(p) / 20; p += 2
                if code == 83:
                    f1 = d[p]; p += 2
                    if (f1 >> 4 & 3) == 2:
                        p += 2
                    if f1 & 8:
                        t = d[p]
                        if t == 0:
                            c, p = rgba(p + 1, True)
                        else:
                            _, p = matrix(d, p + 1); c, p = grad(p, True, t == 19)
                    else:
                        c, p = rgba(p, True)
                else:
                    c, p = rgba(p, alfa)
                out.append((w, c))
            return out, p

        def rect(p):
            b = Bits(d, p); n = b.u(5); [b.s(n) for _ in range(4)]
            return b.byte()

        p = rect(p + 2)
        if code == 83:
            p = rect(p) + 1
        fs, p = fills(p)
        ls, p = lines(p)
        b = Bits(d, p); nf, nl = b.u(4), b.u(4)
        x = y = f0 = f1 = l = 0
        res, ed, led = [], {}, {}

        def flush():
            for i in sorted(ed):
                segs = ed[i]
                st = collections.defaultdict(list)
                for k, s in enumerate(segs):
                    st[s[0]].append(k)
                libre, runs = [True] * len(segs), []
                for k in range(len(segs)):
                    if not libre[k]:
                        continue
                    libre[k] = False
                    run = [segs[k]]
                    while run[-1][-1] != run[0][0]:
                        j = next((j for j in st[run[-1][-1]] if libre[j]), None)
                        if j is None:
                            break
                        libre[j] = False; run.append(segs[j])
                    runs.append(run)
                if fs[i - 1]:
                    res.append((fs[i - 1], None, runs))
            for i in sorted(led):
                runs = []
                for s in led[i]:
                    if runs and runs[-1][-1][-1] == s[0]:
                        runs[-1].append(s)
                    else:
                        runs.append([s])
                res.append((None, ls[i - 1], runs))
            ed.clear(); led.clear()

        while True:
            if not b.u(1):
                fl = b.u(5)
                if not fl:
                    break
                if fl & 1:
                    n = b.u(5); x = b.s(n); y = b.s(n)
                if fl & 2:
                    f0 = b.u(nf)
                if fl & 4:
                    f1 = b.u(nf)
                if fl & 8:
                    l = b.u(nl)
                if fl & 16:
                    flush(); p = b.byte(); fs, p = fills(p); ls, p = lines(p)
                    b = Bits(d, p); nf, nl = b.u(4), b.u(4)
                continue
            if b.u(1):
                n = b.u(4) + 2
                if b.u(1):
                    dx, dy = b.s(n), b.s(n)
                elif b.u(1):
                    dx, dy = 0, b.s(n)
                else:
                    dx, dy = b.s(n), 0
                s = ((x, y), (x + dx, y + dy))
            else:
                n = b.u(4) + 2
                cx, cy = x + b.s(n), y + b.s(n)
                s = ((x, y), (cx, cy), (cx + b.s(n), cy + b.s(n)))
            x, y = s[-1]
            if f1:
                ed.setdefault(f1, []).append(s)
            if f0:
                ed.setdefault(f0, []).append(s[::-1])
            if l:
                led.setdefault(l, []).append(s)
        flush()
        return res

    # -- a frame, flattened: ('f', rgba, runs) ('l', width, rgba, runs) ('c', runs) … ('z',) and ('t', matrix)
    def ops(self, sid, f=1, m=UNO, sin=SIN, tex=False, d=0):
        if sid in self.off:
            k = math.sqrt(abs(m[0] * m[3] - m[1] * m[2])) or 1
            for c, l, runs in self.forma(sid):
                r = [[tuple(punto(m, q) for q in s) for s in run] for run in runs]
                yield ('f', c, r) if c else ('l', max(l[0] * k, .5), l[1], r)
            return
        if sid not in self.sprites or d > 8:
            return
        fr = self.full(sid)
        if not fr:
            return
        clips = []
        for dep, v in fr[min(f, len(fr)) - 1]:
            while clips and dep > clips[-1]:
                clips.pop(); yield ('z',)
            if v.get('name') in sin or 'id' not in v:
                continue
            n = mul(m, v.get('m', UNO))
            if tex and v.get('name') == 'tex':
                yield ('t', n); continue
            hijos = self.ops(v['id'], 1, n, sin, tex, d + 1)
            if 'clip' in v:
                yield ('c', [r for o in hijos if o[0] == 'f' for r in o[2]]); clips.append(v['clip'])
            else:
                yield from hijos
        for _ in clips:
            yield ('z',)


def punto(m, q):
    x, y = q[0] / 20, q[1] / 20
    return (m[0] * x + m[2] * y + m[4], m[1] * x + m[3] * y + m[5])


def trazo(runs, esc=10, cerrar=True):
    """relative SVG path in integers (1/esc px): short, and Path2D reads it as it is"""
    o, ux, uy = [], 0, 0
    r = lambda v: int(round(v * esc))
    for run in runs:
        x, y = map(r, run[0][0])
        o.append(f'M{x} {y}'); ult = ''
        for s in run:
            n = [v for q in s[1:] for v in (r(q[0]) - x, r(q[1]) - y)]
            x, y = x + n[-2], y + n[-1]
            if not any(n):
                continue
            c = 'l' if len(s) == 2 else 'q'
            t = ''.join((' ' if i and v >= 0 else '') + str(v) for i, v in enumerate(n))
            o.append((c if c != ult else '' if t[0] == '-' else ' ') + t); ult = c
        if cerrar and run[0][0] == run[-1][-1]:
            o.append('z')
    return ''.join(o)


def gris(c):
    """palette column of a grey, or None"""
    return round(c[0] / 17) if c[0] == c[1] == c[2] else None


def color(c):
    g = gris(c)
    if g is not None and c[3] == 255:
        return g
    return '#%02x%02x%02x' % c[:3] + ('' if c[3] == 255 else '%02x' % c[3])


def compacto(ops, caja=False):
    out, xs, ys = [], [], []
    for o in ops:
        if caja and o[0] in 'flc':
            g = o[1] * 5 if o[0] == 'l' else 0
            for run in o[-1]:
                for q in run:
                    for x, y in q:
                        xs += (x * 10 - g, x * 10 + g); ys += (y * 10 - g, y * 10 + g)
        if o[0] == 'f':
            t = trazo(o[2])
            if len(t) > 8:
                out.append([color(o[1]), t])
        elif o[0] == 'l':
            out.append([color(o[2]), trazo(o[3], cerrar=False), round(o[1] * 10)])
        elif o[0] == 'c':
            out.append(['c', trazo(o[1])])
        elif o[0] == 'z':
            out.append(['z'])
        else:
            m = o[1]
            out.append(['t'] + [round(v, 3) for v in m[:4]] + [round(v * 10) for v in m[4:]])
    if caja and xs:                       # first of all, what it takes up: x, y, width, height
        x, y = math.floor(min(xs)), math.floor(min(ys))
        out.insert(0, [x, y, math.ceil(max(xs)) - x, math.ceil(max(ys)) - y])
    return out


J = lambda o: json.dumps(o, separators=(',', ':'))


# ---- cats ----------------------------------------------------------------------------------------

def gatos(swfs, out):
    w = Arte(os.path.join(swfs, 'catparts.swf'))
    total = 0

    def escribir(parte, marcos):
        nonlocal total
        trozos = collections.defaultdict(lambda: (dict(), [], dict()))
        for n, o in marcos:
            idx, lista, vistos = trozos[(n - 1) // TROZO]
            t = J(o)
            if t == '[]':
                continue
            if t not in vistos:
                vistos[t] = len(lista); lista.append(t)
            idx[n] = vistos[t]
        for k, (idx, lista, _) in trozos.items():
            if idx:
                s = f'TROZO("{parte}",{J(idx)},[{",".join(lista)}])\n'
                total += len(s)
                open(os.path.join(out, f'{parte}-{k}.js'), 'w', encoding='utf-8').write(s)

    for parte, simbolo in PARTES.items():
        if simbolo not in w.names:
            continue
        sid = w.id(simbolo)
        fr = w.full(sid)
        escribir(parte, ((i, compacto(w.ops(sid, i, tex=True), True)) for i in range(1, len(fr) + 1)))
        tex = next((v['id'] for _, v in fr[0] if v.get('name') == 'tex'), None)
        if tex:
            escribir('pelo-' + parte, ((i, compacto(w.ops(tex, i))) for i in range(1, len(w.full(tex)) + 1)))
        if parte == 'cabeza':             # old cats: grey hair and wrinkles, ten of each, drawn over the head's fur
            for nombre, capa in (('canas', 'greyhair'), ('arrugas', 'wrinkles')):
                cid = next(v['id'] for f in w.full(tex) for _, v in f if v.get('name') == capa)
                escribir(nombre, ((i, compacto(w.ops(cid, i))) for i in range(1, 11)))

    # where things go on every head: [ear x2, eye x2, mouth, hat, neck, glasses] as x, y (1/10 px) and mirrored or not
    sitios = ('lear', 'rear', 'leye', 'reye', 'mouth', 'ahead', 'aneck', 'aface')
    cab = []
    for f in w.full(w.id('CatHeadPlacements')):
        por = {}
        for _, v in f:
            por.setdefault(v.get('name'), v)
        fila = []
        for s in sitios:
            m = por.get(s, {}).get('m')
            fila += [round(m[4] * 10), round(m[5] * 10)] if m else [None, None]
            if m and s in ('lear', 'rear', 'leye', 'reye') and (m[0] < 0) != (s[0] == 'r'):
                fila[-2:] = [None, None]
        cab.append(fila)
    return cab, total


def animaciones(swfs):
    a = Arte(os.path.join(swfs, '2d_catanis.swf'))
    gato = a.id('FlatCat')
    marcos, etiquetas = a.full(gato), {n: f for f, n in a.labels(gato)}
    parte = {'tail': 0, 'body': 1, 'leg1': 2, 'leg2': 3, 'arm1': 4, 'arm2': 5}
    res = {}
    for nombre in ANIMACIONES:
        if nombre not in etiquetas:
            continue
        pl = marcos[etiquetas[nombre] - 1]
        uno = len(pl) == 1 and pl[0][1]['id'] in a.sprites and len(a.full(pl[0][1]['id'])) > 1
        base = pl[0][1].get('m', UNO) if uno else UNO
        fr = a.full(pl[0][1]['id']) if uno else [pl]
        out = []
        for f in fr[::2]:                 # 30 -> 15 drawings per second
            fila = []
            for _, v in f:
                n = v.get('name') or ''
                k = parte.get(n)
                if n.startswith('head'):  # 6 side, 7 side with eyes shut, 8 facing you, 9 facing you with eyes shut
                    k = 6 + ('closed' in n) + 2 * ('center' in n)
                if k is None:
                    continue
                m = mul(base, v.get('m', UNO))
                fila += [k] + [round(x * 100) for x in m[:4]] + [round(x * 10) for x in m[4:]]
            out.append(fila)
        res[nombre] = out
    return res


# ---- interface -----------------------------------------------------------------------------------

def interfaz(swfs):
    u = Arte(os.path.join(swfs, 'ui.swf'))
    P = {}

    def pieza(nombre, sid, f=1, sin=SIN):
        s, xs, ys = [], [], []
        for o in u.ops(sid, f, sin=sin):
            if o[0] not in 'fl':
                continue
            runs = o[-1]
            g = o[2] if o[0] == 'l' else o[1]
            for r in runs:
                for q in r:
                    for x, y in q:
                        xs.append(x); ys.append(y)
            col, al = gris(g), f' opacity="{g[3] / 255:.2f}"' if g[3] < 255 else ''
            v = '%02x%02x%02x' % g[:3]
            t = trazo(runs, cerrar=o[0] == 'f')
            if o[0] == 'f':
                s.append(f'<path {f"class=g{col}" if col is not None else f"fill=#{v}"}{al} d="{t}"/>')
            else:
                s.append(f'<path {f"class=s{col}" if col is not None else f"fill=none stroke=#{v}"}{al} '
                         f'stroke-width={round(o[1] * 10)} d="{t}"/>')
        if xs:
            x, y = min(xs), min(ys)
            P[nombre] = [round(x * 10), round(y * 10), round((max(xs) - x) * 10), round((max(ys) - y) * 10), ''.join(s)]

    def hijo(sid, nombre, f=1):
        return next(v['id'] for _, v in u.full(sid)[f - 1] if v.get('name') == nombre)

    def capas(sid, f=1):
        return [v['id'] for _, v in u.full(sid)[f - 1]]

    menu = u.id('CombatMenu')
    hechizo, fin, mover, bg = (hijo(menu, n) for n in ('bSpell0', 'bEnd', 'bMove', 'bg'))
    marco = hijo(hechizo, 'shell')
    tipo, elem = hijo(marco, 'type'), hijo(marco, 'element0')
    for f, n in u.labels(tipo):
        pieza('tipo-' + n, tipo, f)
    for f, n in u.labels(elem):
        pieza('elem-' + n.lower(), elem, f)
    for f, n in u.labels(bg):
        pieza('fondo-' + n, bg, f)
    flecha = capas(fin)[0]
    pieza('fin', flecha, 1, {'manaregen', 'hpregen'})
    regen = hijo(flecha, 'manaregen')
    pieza('placa', capas(regen)[0])
    pieza('mover', hijo(mover, 'shell'), 1, {'damage_icon', 'damage', 'element0', 'element1', 'element2', 'mana'})
    caja = hijo(u.id('StatusMenu'), 'portrait_box')
    icono = hijo(caja, 'class_icon')
    for f, n in u.labels(icono):
        pieza('collar-' + n, icono, f)
    pieza('gatera', hijo(caja, 'bg'))
    pieza('escudo', hijo(caja, 'shieldicn'))
    pieza('escudo-sagrado', hijo(caja, 'holyshieldicn'))
    pieza('vida', u.id('HealthIcon'))
    pieza('mana', u.id('ManaIcon'))
    pieza('espiral', next(v['id'] for _, v in u.full(marco)[1] if v['id'] in u.sprites and not v.get('name')))
    for n, s in (('aliado', 'TurnOrderPortraitAlly'), ('enemigo', 'TurnOrderPortraitEnemy'), ('jefe', 'TurnOrderPortraitBoss')):
        for f in (1, 2, 3):
            pieza(f'turno-{n}-{f}', u.id(s), f, {'portrait', 'indicator'})
    pieza('indicador', hijo(u.id('TurnOrderPortraitAlly'), 'indicator'))
    pieza('ronda', u.id('TurnOrderRoundEnd'))
    for n in ('Fighter', 'circle', 'square', 'triangle', 'star2', 'sword', 'shield2', 'heart', 'elite', 'champion'):
        pieza('icono-' + n, u.id('FontIcon_' + n))
    pieza('estandarte', u.id('CombatMessage_Begin'), 40)
    pieza('raton', u.id('MewCursor'))
    pieza('diana', u.id('TargetCursor'))
    return P


def main(assets, out):
    swfs, dst = os.path.join(assets, 'swfs'), os.path.join(out, 'arte')
    os.makedirs(dst, exist_ok=True)
    from PIL import Image
    im = Image.open(os.path.join(assets, 'textures', 'palette.png')).convert('RGB')
    pal = [''.join('%02x%02x%02x' % im.getpixel((x, y)) for x in range(16)) for y in range(im.height)]
    cab, n = gatos(swfs, dst)
    ani = animaciones(swfs)
    with open(os.path.join(dst, 'ani.js'), 'w') as fh:
        fh.write(f'const PALETA={J(pal)};\nconst CABEZA={J(cab)};\nconst ANI={J(ani)};\nconst TROZO_N={TROZO};\n')
    ui = interfaz(swfs)
    with open(os.path.join(dst, 'ui.js'), 'w') as fh:
        fh.write(f'const PIEZA={J(ui)};\n')
    print(f'  art: {len(ui)} interface pieces, {len(ani)} cat animations, {n / 1e6:.1f} MB of cat parts')


if __name__ == '__main__':
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(*sys.argv[1:])
