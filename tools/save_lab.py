#!/usr/bin/env python3
"""Partidas de prueba: copia una partida (.sav) y le cambia cosas para probar el panel en situaciones concretas.

Nunca toca el archivo de origen: escribe uno nuevo. Formato de los gatos en docs/second-screen.md y MewSave.java:
la tabla cats(key, data) guarda u32 tamaño + bloque LZ4; dentro, el nombre en UTF-16 desde el byte 20, cadenas
{u64 largo, texto} y, tras «DefaultMove», 5 activas + 4 mejoras, 4 pasivas y el equipo. Cada objeto del equipo:
id, {u64 largo, texto}, i32 usos (−1 = sin límite), i32 contador.

    python3 tools/save_lab.py ORIGEN.sav DESTINO.sav --usos Coriasso:CatnipBig:3 --usos Bisso:TrashCanLid:2
    python3 tools/save_lab.py ORIGEN.sav DESTINO.sav --habilidad Coriasso:3:PlayDead   # hueco 0-4 de las activas
    python3 tools/save_lab.py ORIGEN.sav --ver Coriasso      # enseña habilidades y objetos con sus usos
"""
import argparse, shutil, sqlite3, struct, sys


def lz4_descomprimir(src, tam):
    """Bloque LZ4 sin marco."""
    out, i = bytearray(), 0
    while i < len(src):
        tok = src[i]; i += 1
        n = tok >> 4
        if n == 15:
            while True:
                b = src[i]; i += 1; n += b
                if b != 255: break
        out += src[i:i + n]; i += n
        if i >= len(src) or len(out) >= tam: break
        off = src[i] | src[i + 1] << 8; i += 2
        m = tok & 15
        if m == 15:
            while True:
                b = src[i]; i += 1; m += b
                if b != 255: break
        m += 4
        for _ in range(m): out.append(out[-off])
    return bytes(out[:tam])


def lz4_sin_comprimir(datos):
    """Bloque LZ4 válido con todo como literales (el juego lo descomprime igual; ocupa un poco más)."""
    n = len(datos)
    out = bytearray([(min(n, 15) << 4)])
    if n >= 15:
        r = n - 15
        while r >= 255: out.append(255); r -= 255
        out.append(r)
    return bytes(out) + datos


def cadenas(x):
    """Las cadenas {u64 largo, texto} imprimibles, como las busca MewSave.java: [(posición, texto)]."""
    res, o = [], 0
    while o + 8 < len(x):
        n = struct.unpack_from('<Q', x, o)[0]
        if 2 <= n <= 48 and o + 8 + n <= len(x) and all(32 <= c < 127 for c in x[o + 8:o + 8 + n]):
            res.append((o, x[o + 8:o + 8 + n].decode('ascii'))); o += 8 + n
        else:
            o += 1
    return res


def nombre(x):
    e = 20
    while e + 1 < len(x) and (x[e] or x[e + 1]): e += 2
    return x[20:e].decode('utf-16-le').strip()


def gatos(db):
    for k, data in db.execute('SELECT key, data FROM cats'):
        if not data or len(data) < 8: continue
        tam = struct.unpack_from('<I', data, 0)[0]
        try:
            x = lz4_descomprimir(data[4:], tam)
        except IndexError:
            continue
        if len(x) == tam: yield k, x


def objetos(x):
    """[(id, posición del i32 de usos, usos)] del equipo."""
    cs = cadenas(x)
    ids = [t for _, t in cs]
    if 'DefaultMove' not in ids: return []
    dm = ids.index('DefaultMove')
    res = []
    for o, t in cs[dm + 14:-1]:
        if t.lower() == 'none': continue
        fin = o + 8 + len(t)
        nl = struct.unpack_from('<Q', x, fin)[0]
        if nl > 64: continue
        p = fin + 8 + nl
        res.append((t, p, struct.unpack_from('<i', x, p)[0]))
    return res


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('origen'); ap.add_argument('destino', nargs='?')
    ap.add_argument('--usos', action='append', default=[], metavar='GATO:OBJETO:N', help='usos de un objeto (−1 = sin límite)')
    ap.add_argument('--habilidad', action='append', default=[], metavar='GATO:HUECO:ID', help='pone una habilidad en un hueco (0 = básico)')
    ap.add_argument('--objeto', action='append', default=[], metavar='GATO:VIEJO:NUEVO', help='cambia un objeto del equipo por otro')
    ap.add_argument('--lesiones', action='append', default=[], metavar='GATO:F,D,C,I,V,CA,S', help='lo que restan sus lesiones (7 cifras ≤ 0)')
    ap.add_argument('--subidas', action='append', default=[], metavar='GATO:F,D,C,I,V,CA,S', help='lo que suma a sus características de nacimiento (niveles)')
    ap.add_argument('--nivel', action='append', default=[], metavar='GATO:N')
    ap.add_argument('--pasiva', action='append', default=[], metavar='GATO:HUECO:ID', help='pone una pasiva en un hueco (0-3)')
    ap.add_argument('--ver', metavar='GATO')
    a = ap.parse_args()
    if a.ver:
        db = sqlite3.connect(f'file:{a.origen}?mode=ro', uri=True)
        for k, x in gatos(db):
            if nombre(x) == a.ver:
                ids = [t for _, t in cadenas(x)]
                dm = ids.index('DefaultMove')
                print(a.ver, 'habilidades:', ids[dm + 1:dm + 10], 'pasivas:', ids[dm + 10:dm + 14])
                print('objetos:', [(t, u) for t, _, u in objetos(x)])
        return
    if not a.destino: ap.error('falta DESTINO')
    shutil.copyfile(a.origen, a.destino)
    db = sqlite3.connect(a.destino)
    cambios = [c.split(':') for c in a.usos]
    habs = [c.split(':') for c in a.habilidad]
    objs = [c.split(':') for c in a.objeto]
    lesi = [c.split(':') for c in a.lesiones]
    lesi = [c + [56, 'lesiones'] for c in lesi] + [c.split(':') + [28, 'subidas'] for c in a.subidas]
    habs += [[g, 9 + int(h), i] for g, h, i in (c.split(':') for c in a.pasiva)]   # van tras las 5 activas y las 4 de nacimiento
    nivs = [c.split(':') for c in a.nivel]
    total = len(cambios) + len(habs) + len(objs) + len(lesi) + len(nivs)
    hechos = 0
    for k, x in list(gatos(db)):
        x = bytearray(x); tocado = False
        for g, obj, n in cambios:
            if nombre(x) != g: continue
            for t, p, u in objetos(x):
                if t == obj:
                    struct.pack_into('<i', x, p, int(n)); tocado = True; hechos += 1
                    print(f'{g}: {obj} {u} → {n} usos')
        for g, hueco, nuevo in habs:
            if nombre(x) != g: continue
            cs = cadenas(bytes(x)); ids = [t for _, t in cs]
            o, viejo = cs[ids.index('DefaultMove') + 1 + int(hueco)]
            # la cadena cambia de largo: lo que va detrás se desplaza (el bloque se lee de forma secuencial)
            x[o:o + 8 + len(viejo)] = struct.pack('<Q', len(nuevo)) + nuevo.encode('ascii')
            tocado = True; hechos += 1
            print(f'{g}: hueco {hueco} {viejo} → {nuevo}')
        for g, viejo, nuevo in objs:
            if nombre(x) != g: continue
            cs = cadenas(bytes(x)); ids = [t for _, t in cs]; dm = ids.index('DefaultMove')
            j = next(i for i in range(dm + 14, len(cs) - 1) if ids[i] == viejo)
            o = cs[j][0]
            x[o:o + 8 + len(viejo)] = struct.pack('<Q', len(nuevo)) + nuevo.encode('ascii')
            tocado = True; hechos += 1
            print(f'{g}: objeto {viejo} → {nuevo}')
        for g, cifras, fila, que in lesi:
            if nombre(x) != g: continue
            v = [int(n) for n in cifras.split(',')]
            cs = cadenas(bytes(x)); ids = [t for _, t in cs]; dm = ids.index('DefaultMove')
            # las 3 × 7 características van 84 bytes antes de una de las cadenas previas a DefaultMove (como MewSave)
            for j in range(dm - 1, max(0, dm - 7), -1):
                c = cs[j][0] - 84; w = struct.unpack_from('<21i', x, c)
                if all(1 <= n <= 30 for n in w[:7]) and all(-30 <= n <= 30 for n in w[7:]): break
            else: sys.exit(f'{g}: no encuentro sus características')
            print(f'{g}: nacimiento {list(w[:7])} · {que} {list(w[fila // 4:fila // 4 + 7])} → {v}')
            struct.pack_into('<7i', x, c + fila, *v); tocado = True; hechos += 1
        for g, n in nivs:
            if nombre(x) != g: continue
            o, cl = cadenas(bytes(x))[-1]; p = o + 8 + len(cl)   # u32 justo tras la clase, la última cadena
            print(f'{g} ({cl}): nivel {struct.unpack_from("<I", x, p)[0]} → {n}')
            struct.pack_into('<I', x, p, int(n)); tocado = True; hechos += 1
        if tocado:
            db.execute('UPDATE cats SET data = ? WHERE key = ?', (struct.pack('<I', len(x)) + lz4_sin_comprimir(bytes(x)), k))
    db.commit(); db.close()
    if hechos != total: sys.exit(f'solo {hechos} de {total} cambios: revisa nombres de gato y objeto (--ver)')


if __name__ == '__main__':
    main()
