#!/usr/bin/env python3
"""Resume los eventos de aventura del juego (data/events/*.gon) para el panel de abajo.

Para cada evento: título y, por cada opción, el texto del botón, la característica que comprueba («stat») y un
resumen corto en español de lo que puede pasar si sale bien o mal (lo normal y lo raro). Lo usa panel_bundle.py;
también se puede lanzar suelto para ver el resultado:  tools/eventos.py work/panel-assets [Evento]

Formato .gon: clave valor | clave { … } | clave [ … ]; las claves se repiten (varias recompensas seguidas), así
que aquí cada objeto es una lista de pares, no un diccionario.
"""
import glob, json, os, re, sys

TOKEN = re.compile(r'"(?:[^"\\]|\\.)*"|[{}\[\]]|[^\s{}\[\]"]+')


def sin_comentarios(t):
    t = re.sub(r'/\*.*?\*/', '', t, flags=re.S)   # bloques /* … */ (en classes.gon)
    return re.sub(r'//[^\n]*', '', t)


def parse(texto):
    toks = TOKEN.findall(sin_comentarios(texto))
    pos = 0

    def val(t):
        return t[1:-1] if t.startswith('"') else t

    def obj(fin):
        nonlocal pos
        o = []
        while pos < len(toks) and toks[pos] != fin:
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
            o.append((k, v))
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


def get(o, k, d=None):
    for kk, v in o if isinstance(o, list) else []:
        if kk == k:
            return v
    return d


STAT = {'str': 'FUE', 'dex': 'DES', 'con': 'CON', 'int': 'INT', 'spd': 'VEL', 'cha': 'CAR', 'lck': 'SUE'}
BUENOS = {'DivineShield', 'HealthRegenUp', 'AddStartingMana', 'MaxStartingMana', 'DoubleCast', 'AlphaTurns',
          'AddInitiative', 'AllStatsUp', 'RandomStatUp'}


# estados sin texto propio en el juego
SIN_TEXTO = {'ChangeTileUnderCharacterAtStart': ('El suelo cambia bajo el gato', 'The tile under the cat changes'),
             'TempStrengthUp': ('Fuerza temporal', 'Temporary Strength'), 'AlphaTurns': ('Turnos primero', 'Goes first'),
             'MaxStartingMana': ('Maná inicial al máximo', 'Full starting mana'), 'AddStartingMana': ('Maná inicial', 'Starting mana'),
             'AbilityOnBattleStart': ('Usa una habilidad al empezar', 'Uses an ability at the start')}


def pulir(g, b):
    """Retoques a los textos de una opción: «Inteligencia aumentada -3» -> «−3 Inteligencia», y fuera lo raro que ya es seguro."""
    for rama in (g, b):
        for lista in (rama or {}).values():
            for e in lista:
                if re.search(r'(?:aumentad[oa]|Up) -\d', e[1]):
                    e[0] = 'm'
                e[1] = re.sub(r'(\w+) (?:aumentad[oa]|Up) -(\d+)', r'−\2 \1', e[1])
                e[1] = re.sub(r'(\w+) (?:aumentad[oa]|Up) (\d+)', r'+\2 \1', e[1])
                e[1] = re.sub(r'(?<![\w–-])-(\d)', r'−\1', e[1])
        if rama and rama.get('r') and rama.get('c'):
            seguro = [x for _, x in rama['c']]
            rama['r'] = [e for e in rama['r'] if e[1] not in seguro]
            if not rama['r']:
                del rama['r']


def rango(v):
    if isinstance(v, list):
        v = [x for x in v if not isinstance(x, list)]
        return f'{v[0]}–{v[1]}' if len(v) >= 2 and v[0] != v[1] else (v[0] if v else '')
    return v


class Resumen:
    def __init__(self, loc, estado, objeto=None, lang='es'):
        self.loc, self.estado, self.objeto = loc, estado, objeto or (lambda k: None)
        self.t = (lambda es, en: en) if lang == 'en' else (lambda es, en: es)
        self.stat = {**({k: k.upper() for k in STAT} if lang == 'en' else STAT), 'random': self.t('al azar', 'random stat')}

    def efectos(self, o, quien=''):
        """Lista de [tono, texto]: tono b = bueno, m = malo, n = neutro."""
        r = []
        if not isinstance(o, list):
            return r
        t_ = self.t
        todos = lambda si: t_(' a todos', ' (everyone)') if si else ''
        for k, v in o:
            if k in ('reward', 'common', 'rare', 'else'):
                r += self.efectos(v, quien)
            elif k == 'conditional_reward':
                r += self.efectos(get(v, 'reward', []), quien)
            elif k in ('random_pool', 'random_pool_consider_luck'):
                partes = [self.efectos(x, quien) for x in (v if isinstance(v, list) else []) if isinstance(x, list)]
                partes = [p for p in partes if p]
                if len(partes) == 1:
                    r += partes[0]
                elif partes:
                    textos = list(dict.fromkeys(', '.join(x for _, x in p[:2]) for p in partes))   # sin repetir la misma
                    if len(textos) == 1:
                        r += partes[0]; continue
                    tonos = {t for p in partes for t, _ in p}
                    tono = 'b' if tonos == {'b'} else 'm' if tonos == {'m'} else 'n'
                    r.append([tono, t_('Una de: ', 'One of: ') + ' / '.join(textos[:4])])
            elif k in ('party_heal', 'heal', 'self_heal'):
                r.append(['b', t_('Cura al equipo', 'Heals the team') if v == '100%' and k == 'party_heal' else t_(f'Cura {v}', f'Heal {v}') + todos(k == 'party_heal')])
            elif k == 'full_heal':
                r.append(['b', t_('Curación completa', 'Full heal')])
            elif k in ('gain_food', 'gain_coins'):
                que = t_('comida', 'food') if k == 'gain_food' else t_('monedas', 'coins')
                t = str(rango(v))
                r.append(['m', f'−{t[1:]} {que}'] if t.startswith('-') else ['b', f'+{t} {que}'])
            elif k in ('damage', 'self_damage', 'party_damage'):
                t = str(rango(v))
                txt = t_('Casi muere', 'Nearly dies') if t in ('99%', '100%') else t_(f'−{t} vida', f'−{t} health')
                r.append(['m', txt + todos(k == 'party_damage')])
            elif k in ('injury', 'party_injury'):
                r.append(['m', t_('Lesión', 'Injury') + todos(k == 'party_injury')])
            elif k in ('heal_injury', 'party_heal_injury'):
                r.append(['b', t_('Cura una lesión', 'Cures an injury')])
            elif k in ('gain_disorder', 'gain_disorder_from_pool', 'party_gain_disorder_from_pool'):
                r.append(['m', t_('Trastorno', 'Disorder') + todos(k.startswith('party'))])
            elif k in ('heal_disorder', 'party_heal_disorder'):
                r.append(['b', t_('Quita un trastorno', 'Removes a disorder')])
            elif k in ('random_mutation', 'mutation', 'random_mutation_from_set', 'party_random_mutation',
                       'party_random_mutation_from_set'):
                r.append(['n', t_('Mutación', 'Mutation') + todos(k.startswith('party'))])
            elif k in ('get_item', 'get_and_equip_item'):
                n = self.objeto(v) if isinstance(v, str) else None
                r.append(['b', n or t_('Objeto', 'Item')])
            elif k in ('get_item_from_pool', 'get_and_equip_item_from_pool', 'get_full_item_set_from_pool'):
                r.append(['b', t_('Objeto al azar', 'Random item')])
            elif k in ('lose_item', 'lose_specific_item', 'lose_item_from_inventory', 'lose_all_equipped_items'):
                r.append(['m', t_('Pierdes un objeto', 'You lose an item')])
            elif k in ('gain_familiar', 'gain_cat_familiar', 'gain_immortal_familiar', 'gain_clone_familiar'):
                r.append(['b', t_('Mascota', 'Familiar')])
            elif k in ('permanent_stats', 'party_permanent_stats', 'party_permanent_stats_exclude_self'):
                quienes = todos(k.startswith('party'))
                for s, n in v if isinstance(v, list) else []:
                    try:
                        n = int(n)
                    except (TypeError, ValueError):
                        continue
                    r.append(['b' if n > 0 else 'm', f'{n:+d} {self.stat.get(s, s.upper())}' + t_(' para siempre', ' permanently') + quienes])
            elif k in ('self_status_next_fight', 'party_status_next_fight'):
                for s, n in v if isinstance(v, list) else []:
                    bueno = s.endswith('Up') or s in BUENOS
                    txt = (self.t(*SIN_TEXTO[s]) if s in SIN_TEXTO else self.estado(s)) + (f' {n}' if isinstance(n, str) and n.lstrip('-').isdigit() else '')
                    r.append(['b' if bueno else 'm', txt + t_(' en el próximo combate', ' next battle') + todos(k.startswith('party'))])
            elif k == 'spawn_unit_next_fight':
                lado = get(v, 'spawn_side') if isinstance(v, list) else None
                r.append(['n', t_('Aparecen cosas a tu lado en el próximo combate', 'Things appear on your side next battle') if lado == 'cats'
                          else t_('Aparecen cosas en el próximo combate', 'Things appear next battle')])
            elif k == 'ally_ambush_next_fights':
                r.append(['b', t_('Atacas primero en los próximos combates', 'You ambush enemies in the next battles')])
            elif k == 'ambush_next_basic_fights':
                r.append(['m', t_('Te emboscan en los próximos combates', 'You get ambushed in the next battles')])
            elif k in ('get_parasite', 'get_parasite_from_pool'):
                r.append(['m', t_('Parásito', 'Parasite')])
            elif k == 'add_weather':
                r.append(['n', t_('Cambia el tiempo', 'The weather changes')])
            elif k == 'level_up':
                r.append(['b', t_('Sube de nivel', 'Levels up')])
            elif k in ('learn_ability', 'learn_ability_from_pool'):
                r.append(['b', t_('Aprende una habilidad', 'Learns an ability')])
            elif k in ('learn_passive', 'learn_passive_from_pool'):
                r.append(['b', t_('Aprende una pasiva', 'Learns a passive')])
            elif k in ('upgrade_ability', 'upgrade_passive'):
                r.append(['b', t_('Mejora una habilidad', 'Upgrades an ability') if k == 'upgrade_ability' else t_('Mejora una pasiva', 'Upgrades a passive')])
            elif k == 'kill':
                r.append(['m', t_('El gato muere', 'The cat dies')])
            elif k == 'leave_party_temporarily':
                r.append(['m', t_('Se va del equipo un tiempo', 'Leaves the team for a while')])
            elif k == 'shop_now':
                r.append(['n', t_('Abre una tienda', 'Opens a shop')])
            elif k == 'battle':
                r.append(['m', t_('Combate', 'Battle')])
            elif k in ('make_old', 'set_age'):
                r.append(['m', t_('Envejece', 'Gets old')])
            elif k.startswith('scramble_'):
                r.append(['n', t_('Baraja sus habilidades', 'Shuffles its abilities')])
            elif k == 'transform_item':
                r.append(['n', t_('Transforma un objeto', 'Transforms an item')])
            elif k in ('copy_items_to_party', 'copy_party_items', 'clone_self_to_party'):
                r.append(['b', t_('Copia para el equipo', 'Copy for the team')])
            elif k == 'global_effect_next_fight':
                hecho = False
                for kk, vv in v if isinstance(v, list) else []:
                    if kk in ('StatusRandomEnemiesOnBattleStart', 'KillEnemyOfTypeAtBattleStart'):
                        est = [self.estado(x) for x, _ in vv if x not in ('count', 'enemy_type')] if isinstance(vv, list) else []
                        r.append(['b', t_('Los enemigos empiezan con ', 'Enemies start with ') + ', '.join(est).lower() if est and kk.startswith('Status')
                                  else t_('Mueren enemigos al empezar el próximo combate', 'Enemies die when the next battle starts')]); hecho = True
                    elif kk == 'CharacterTypeGainsStatusAtBattleStart':
                        r.append(['n', t_('Estados al empezar el próximo combate', 'Status effects when the next battle starts')]); hecho = True
                if not hecho:
                    r.append(['n', t_('Algo cambia en el próximo combate', 'Something changes next battle')])
        # sin repetir
        visto, out = set(), []
        for t in r:
            if t[1] not in visto:
                visto.add(t[1]); out.append(t)
        return out

    def rama(self, o):
        """good/bad → {c: lo normal, r: lo raro}; si no hay common/rare, todo es lo normal."""
        if not isinstance(o, list):
            return None
        rew = get(o, 'reward')
        if rew is None:
            return None
        com, rar = get(rew, 'common'), get(rew, 'rare')
        if com is None and rar is None:
            return {'c': self.efectos(rew) or [['n', self.t('Nada', 'Nothing')]]}
        d = {'c': self.efectos(com or []) or [['n', self.t('Nada', 'Nothing')]]}
        rr = self.efectos(rar or [])
        if rr:
            d['r'] = rr
        return d


def texto(loc, k):
    t = loc.get(k) or ''
    t = re.sub(r'\[/?[a-z]+(:[^\]]*)?\]', '', t)
    return re.sub(r'\s+', ' ', t).strip()


def eventos(assets, loc, estado, objeto=None, lang='es'):
    R = Resumen(loc, estado, objeto, lang)
    EV = {}
    for f in sorted(glob.glob(os.path.join(assets, 'data', 'events', '*.gon'))):
        if os.path.basename(f) in ('debug_events.gon', 'wip_events.gon'):
            continue
        for nombre, ev in parse(open(f, encoding='utf-8').read()):
            if not isinstance(ev, list):
                continue
            intro, main = get(ev, 'intro'), get(ev, 'main')
            if not isinstance(main, list):
                continue
            ops = []
            for clave, op in get(main, 'options', []) or []:
                if not isinstance(op, list):
                    continue
                d = {'l': texto(loc, get(op, 'label', '')) or clave}
                st = get(op, 'stat')
                if st in STAT:
                    d['st'] = st
                g, b = R.rama(get(op, 'good')), R.rama(get(op, 'bad'))
                pulir(g, b)
                if g and (g.get('c') or g.get('r')):
                    d['g'] = g
                if b and (b.get('c') or b.get('r')) and st in STAT:
                    d['b'] = b
                rq = get(op, 'requirements')
                if rq is not None:
                    # si pide llevar un objeto concreto, se dice cuál (el panel pone su nombre); si no, «pide algo»
                    obj = get(rq, 'cat_has_item_equipped') if isinstance(rq, list) else None
                    d['req'] = obj if isinstance(obj, str) else 1
                ops.append(d)
            if not ops:
                continue
            EV[nombre] = {'t': texto(loc, get(intro, 'title', '')) if isinstance(intro, list) else '', 'o': ops}
    return EV


if __name__ == '__main__':
    import csv
    assets = sys.argv[1]
    loc = {}
    with open(os.path.join(assets, 'data', 'text', 'combined.csv'), encoding='utf-8-sig', newline='') as fh:
        for row in csv.DictReader(fh):
            if row.get('KEY'):
                loc[row['KEY']] = (row.get('sp') or row.get('en') or '').replace('&nbsp;', ' ').strip()
    EV = eventos(assets, loc, lambda s: s)
    if len(sys.argv) > 2:
        print(json.dumps(EV.get(sys.argv[2]), ensure_ascii=False, indent=1))
    else:
        print(len(EV), 'eventos ·', len(json.dumps(EV, ensure_ascii=False)) >> 10, 'KB')
