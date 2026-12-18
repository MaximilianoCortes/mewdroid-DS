#!/usr/bin/env python3
"""Qué cambia las características de un gato fuera de combate (lo que el juego suma a las de la partida).

Fuentes (data/ del juego):
- clase: classes/*.gon, bloque stat_mods;
- pasivas y trastornos: passives/*.gon. Bloque «stats» arriba o por nivel
  («1 { stats … }», «2 { … }»), y pasivas fijas dentro de «passives»: AllStatsUpPerDisorder n (+n a todas por cada trastorno), StatMinimum n (ninguna por debajo de n);
- objetos: items/*.gon, atributos sueltos dentro del objeto + lo que den sus pasivas.
Lo que solo pasa en combate no cuenta: disparadores (al matar, al recibir daño…) y estados como AllStatsUp
(Depresión lo usa para bajar a los vecinos en combate; su −1 propio está en «stats»).

Salida: {id: [fue, des, con, int, vel, car, sue]} o, con extras, {id: {"v": [...], "td": n, "min": n}}.
Las pasivas mejoradas van como «id@2». TRAST: ids de trastornos (para AllStatsUpPerDisorder).
Comprobado con Shak: INT 5 − 1 (Luchador) − 8 (Síndrome de Down) = −4 y CAR 7 + 7 = 14, como en el juego."""
import glob, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from eventos import parse, get

ORDEN = ['str', 'dex', 'con', 'int', 'spd', 'cha', 'lck']


def num(x):
    try:
        return int(float(x))
    except (TypeError, ValueError):
        return 0


def fila(pares):
    v = [0] * 7
    for k, x in pares if isinstance(pares, list) else []:
        if k in ORDEN and not isinstance(x, list):
            v[ORDEN.index(k)] += num(x)
    return v


def efecto(blk, items=False):
    """Atributos de un bloque (nivel de pasiva u objeto)."""
    if not isinstance(blk, list):
        return None
    v = fila(blk) if items else fila(get(blk, 'stats'))
    td = mn = 0
    p = get(blk, 'passives')
    for pk, pv in p if isinstance(p, list) else []:
        if isinstance(pv, list):
            continue                      # disparadores de combate
        if pk == 'AllStatsUpPerDisorder':
            td += num(pv)
        elif pk == 'StatMinimum':
            mn = max(mn, num(pv))
    return v, td, mn, p


def guardar(out, k, v, td, mn):
    if not (any(v) or td or mn):
        return
    out[k] = v if not (td or mn) else {'v': v, **({'td': td} if td else {}), **({'min': mn} if mn else {})}


def stat_mods(assets):
    d = os.path.join(assets, 'data')
    out, trast = {}, []
    mods = os.environ.get('MEW_MODS', os.path.join(os.path.dirname(__file__), '..', 'work', 'mods'))
    for f in glob.glob(os.path.join(d, 'classes', '*.gon')) + glob.glob(os.path.join(mods, '*', 'data', 'classes', '*.gon*')):
        for k, v in parse(open(f, encoding='utf-8').read()):
            if isinstance(v, list):
                guardar(out, k, fila(get(v, 'stat_mods')), 0, 0)
    pas = {}
    # (las lesiones de injuries.gon no: al abatir a un gato, el −1 ya va en la 3.ª fila de la partida)
    for f in glob.glob(os.path.join(d, 'passives', '*.gon')):
        for k, v in parse(open(f, encoding='utf-8').read()):
            if not isinstance(v, list):
                continue
            if get(v, 'class') == 'Disorder':
                trast.append(k)
            arriba = efecto(v)
            for nivel, sufijo in (('1', ''), ('2', '@2')):
                e = efecto(get(v, nivel))
                if e is None:
                    if nivel == '2':
                        continue
                    e = arriba
                else:   # el bloque de arriba vale para todos los niveles
                    e = ([a + b for a, b in zip(e[0], arriba[0])], e[1] + arriba[1], max(e[2], arriba[2]), e[3])
                pas[k + sufijo] = e[:3]
                guardar(out, k + sufijo, *e[:3])
    for f in glob.glob(os.path.join(d, 'items', '*.gon')):
        for k, v in parse(open(f, encoding='utf-8').read()):
            e = efecto(v, items=True)
            if e is None or k in out:
                continue
            vv, td, mn, p = e
            for pk, pv in p if isinstance(p, list) else []:
                if pk in pas and not isinstance(pv, list):
                    pv2, ptd, pmn = pas[pk + ('@2' if num(pv) >= 2 and pk + '@2' in pas else '')]
                    vv = [a + b for a, b in zip(vv, pv2)]; td += ptd; mn = max(mn, pmn)
            guardar(out, k, vv, td, mn)
            # «str aux»: el bono es el contador del objeto, que cambia (Meteorito vibrante: 3 → 0). Lo multiplica el panel.
            por = [1 if get(v, s) == 'aux' else 0 for s in ORDEN]
            if any(por):
                fijo = out.get(k, [0] * 7)
                out[k] = {**(fijo if isinstance(fijo, dict) else {'v': fijo}), 'aux': por}
    # mutaciones y defectos de nacimiento (partes del cuerpo): «legs:431» → +2 suerte −1 destreza. Solo el bloque de
    # arriba; lo que va dentro de «passives» es de combate. La app lee las partes de cada gato («mut» en MewSave).
    for f in glob.glob(os.path.join(d, 'mutations', '*.gon')):
        tipo = os.path.basename(f)[:-4]
        for _, sec in parse(open(f, encoding='utf-8', errors='replace').read()):
            for k, v in sec if isinstance(sec, list) else []:
                if isinstance(v, list) and k.lstrip('-').isdigit():
                    guardar(out, f'{tipo}:{k}', fila(v), 0, 0)
    return out, sorted(set(trast))


if __name__ == '__main__':
    m, t = stat_mods(sys.argv[1])
    print(len(m), 'con cambios;', len(t), 'trastornos')
    for k in sys.argv[2:]:
        print(k, m.get(k))
