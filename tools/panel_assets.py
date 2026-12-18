#!/usr/bin/env python3
"""Builds the second-screen panel package from your own copy of the game, in one go.

usage: tools/panel_assets.py <resources.gpak | Mewgenics folder> [output=work/panel]

Takes the SWF and data files it needs out of resources.gpak, exports the drawings with JPEXS FFDec (GPL-3,
downloaded once to third_party/dl, pinned by SHA-256) and writes work/panel/. The result contains game art and text:
it is for your own device only and is never part of the repository or the APK. Copy it with tools/panel_push.sh.
Needs Java 11+ and Pillow; the build image (docker/Dockerfile) has both. JAVA picks another java binary.
"""
import collections, concurrent.futures as cf, glob, hashlib, json, os, shutil, struct, subprocess, sys, urllib.request, zipfile, zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
WORK = os.path.join(ROOT, 'work', 'panel-assets')
OUT = os.path.join(WORK, 'out')
FFDEC_URL = 'https://github.com/jindrapetrik/jpexs-decompiler/releases/download/version26.6.0/ffdec_26.6.0.zip'
FFDEC_SHA = '91ca988d223ba111e0c73b70b2c4929e1d042083cae9c5be13bf605c5f5c2615'
SWFS = ('ability_icons', 'catparts', '2d_catanis', 'portraits', 'ui', 'map', 'fonts')
CLASES = ('Colorless', 'Jester', 'Butcher', 'Monk', 'Tinkerer', 'Druid', 'Psychic', 'Necromancer', 'Cleric', 'Thief',
          'Tank', 'Hunter', 'Mage', 'Fighter')
CASA = ('evolution', 'health', 'poop', 'heart', 'stimulation', 'comfort', 'appeal', 'female', 'neutral', 'male')
STATS = ('str', 'dex', 'con', 'int', 'spd', 'cha', 'lck')
PAPEL = (1, 112, 151, 193, 840, 867, 1167, 2973, 3629, 3634, 3725, 3868)      # ui.swf: paper, tape and ribbons
LOGO = 2580      # ui.swf: the title logo has no symbol name


# ---- SWF: just enough to know names, frame labels and what each frame shows ---------------------

class Swf:
    DEF = {2: 'shape', 22: 'shape', 32: 'shape', 83: 'shape', 39: 'sprite', 37: 'text', 11: 'text', 33: 'text',
           6: 'bitmap', 21: 'bitmap', 35: 'bitmap', 36: 'bitmap', 20: 'bitmap'}

    def __init__(self, path):
        d = open(path, 'rb').read()
        if d[:3] == b'CWS':
            d = d[:8] + zlib.decompress(d[8:])
        assert d[:3] in (b'FWS', b'CWS'), f'{path}: not a SWF'
        self.d, self.kind, self.sprites, self.names = d, {}, {}, {}
        for code, p, ln in self.tags(8 + (5 + (d[8] >> 3) * 4 + 7) // 8 + 4, len(d)):
            if code in self.DEF:
                self.kind[self.u16(p)] = self.DEF[code]
            if code == 39:
                self.sprites[self.u16(p)] = (p + 4, p + ln)
            if code in (56, 76):          # ExportAssets / SymbolClass
                q = p + 2
                for _ in range(self.u16(p)):
                    e = d.index(b'\0', q + 2)
                    self.names[d[q + 2:e].decode('utf-8', 'replace')] = self.u16(q)
                    q = e + 1

    def u16(self, p):
        return struct.unpack_from('<H', self.d, p)[0]

    def tags(self, pos, end):
        while pos < end:
            h = self.u16(pos); pos += 2
            code, ln = h >> 6, h & 0x3f
            if ln == 0x3f:
                ln = struct.unpack_from('<I', self.d, pos)[0]; pos += 4
            yield code, pos, ln
            pos += ln
            if code == 0:
                return

    def id(self, name):
        if name not in self.names:
            sys.exit(f'symbol {name!r} not found: this game version is not supported')
        return self.names[name]

    def labels(self, sid):
        """frame label -> frame number, as [(frame, label)]"""
        out, frame = [], 1
        for code, p, _ in self.tags(*self.sprites[sid]):
            if code == 43:
                out.append((frame, self.d[p:self.d.index(b'\0', p)].decode('utf-8', 'replace')))
            elif code == 1:
                frame += 1
        return out

    def frames(self, sid):
        """what every frame places, bottom to top, without text fields: [[ids], …]"""
        dl, out = {}, []
        for code, p, _ in self.tags(*self.sprites[sid]):
            if code in (26, 70):          # PlaceObject2 / 3
                fl, q = self.d[p], p + (1 if code == 26 else 2)
                depth = self.u16(q); q += 2
                if code == 70 and self.d[p + 1] & 0x08:
                    q = self.d.index(b'\0', q) + 1
                if fl & 0x02:
                    dl[depth] = self.u16(q)
            elif code in (28, 5):         # RemoveObject2 / RemoveObject
                dl.pop(self.u16(p + (0 if code == 28 else 2)), None)
            elif code == 1:
                out.append([dl[k] for k in sorted(dl) if self.kind.get(dl[k]) != 'text'])
        return out


# ---- FFDec ---------------------------------------------------------------------------------------

def ffdec():
    d = os.path.join(ROOT, 'third_party', 'dl')
    jar, z = os.path.join(d, 'ffdec', 'ffdec-cli.jar'), os.path.join(d, 'ffdec.zip')
    if os.path.isfile(jar):
        return jar
    os.makedirs(d, exist_ok=True)
    if not os.path.isfile(z):
        print('downloading FFDec…', flush=True)
        urllib.request.urlretrieve(FFDEC_URL, z + '.tmp'); os.replace(z + '.tmp', z)
    if hashlib.sha256(open(z, 'rb').read()).hexdigest() != FFDEC_SHA:
        sys.exit(f'{z}: wrong SHA-256, delete it and try again')
    with zipfile.ZipFile(z) as f:
        f.extractall(os.path.join(d, 'ffdec'))
    return jar


def export(jar, name, swf, ids, fmt, *opts):
    out = os.path.join(OUT, name)
    kinds = ','.join(f.split(':')[0] for f in fmt.split(','))
    cmd = [os.environ.get('JAVA', 'java'), '-Xmx3g', '-Djava.awt.headless=true', '-jar', jar, *opts,
           '-selectid', ','.join(map(str, sorted(ids))), '-format', fmt, '-export', kinds, out,
           os.path.join(WORK, 'swfs', swf + '.swf')]
    r = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    n = sum(len(f) for _, _, f in os.walk(out))
    if r.returncode or not n:
        raise RuntimeError(f'FFDec failed on {name}:\n{r.stdout[-1500:]}')
    print(f'  {name}: {n} files', flush=True)


def one(pattern):
    f = sorted(glob.glob(os.path.join(OUT, pattern)))
    if not f:
        sys.exit(f'missing drawing: {pattern}')
    return f[0]


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    gpak = sys.argv[1]
    if os.path.isdir(gpak):
        gpak = os.path.join(gpak, 'resources.gpak')
    if not os.path.isfile(gpak):
        sys.exit(f'{gpak}: not found')
    out = sys.argv[2] if len(sys.argv) > 2 else os.path.join(ROOT, 'work', 'panel')
    from PIL import Image                 # fail now, not after ten minutes
    jar = ffdec()
    shutil.rmtree(WORK, ignore_errors=True)
    os.makedirs(OUT)

    print('== game files', flush=True)
    for sub in [f'swfs/{s}.swf' for s in SWFS] + ['data/', 'textures/palette.png']:
        subprocess.run([sys.executable, os.path.join(HERE, 'gpak.py'), 'extract', gpak, WORK, sub], check=True)
    swf = {s: Swf(os.path.join(WORK, 'swfs', s + '.swf')) for s in SWFS}
    ui, cat, por, abi = swf['ui'], swf['catparts'], swf['portraits'], swf['ability_icons']

    # item icons: each frame = common layers (background, frame) + its own drawing; keep only the latter
    capas, dibujos = {}, set()
    for n in ('TrinketIcon', 'WeaponIcon', 'NeckItemIcon', 'FaceItemIcon', 'HeadItemIcon'):
        fr = cat.frames(cat.id(n))
        veces = collections.Counter(i for f in fr for i in f)
        capas[n] = {}
        for i, f in enumerate(fr, 1):
            propios = [x for x in f if veces[x] <= 20]
            if propios:
                capas[n][i] = propios; dibujos.update(propios)
    estados = {i: f[0] for i, f in enumerate(ui.frames(ui.id('StatusIcon')), 1) if f}
    retratos = {n: i for n, i in por.names.items() if n.endswith('Portrait') and i in por.sprites}
    icon = lambda names: [ui.id('FontIcon_' + n) for n in names]

    print('== drawings (a few minutes)', flush=True)
    png, both = 'sprite:png', 'shape:png,sprite:png'
    jobs = [
        ('objetos-limpios', 'catparts', dibujos, both, '-zoom', '2'),
        ('estados', 'ui', set(estados.values()), both, '-zoom', '2'),
        ('retratos', 'portraits', set(retratos.values()), png, '-zoom', '2'),
        ('abil', 'ability_icons', [abi.id('AbilityIcon')], png, '-zoom', '4'),
        ('ui', 'ui', icon(CLASES) + [ui.id('ManaIcon'), ui.id('HealthIcon')], png, '-zoom', '2'),
        ('stats', 'ui', icon(STATS), png, '-zoom', '3'),
        ('ui-extra', 'ui', icon(CASA + ('retired',)), png, '-zoom', '4'),
        ('map', 'map', [swf['map'].id('CoinZoomer'), swf['map'].id('FoodZoomer')], png, '-zoom', '2'),
        ('titulo', 'ui', [LOGO], 'sprite:svg', '-select', '1'),
        ('papel', 'ui', PAPEL, 'image:png'),
        ('letras', 'fonts', range(1, 9), 'font:ttf'),
    ]
    with cf.ThreadPoolExecutor(int(os.environ.get('FFDEC_JOBS', '2'))) as ex:
        for f in [ex.submit(export, jar, *j) for j in jobs]:
            f.result()

    # the few fixed pieces, under the names the panel uses
    fijos = os.path.join(WORK, 'fijos')
    os.makedirs(os.path.join(fijos, 'img'))
    shutil.copy(one('letras/1_TikaFont_*.ttf'), os.path.join(fijos, 'TikaFont.ttf'))
    shutil.copy(one('ui/*_HealthIcon/1.png'), os.path.join(fijos, 'img', 'vida.png'))
    shutil.copy(one('ui/*_ManaIcon/1.png'), os.path.join(fijos, 'img', 'mana.png'))
    for k in STATS:
        shutil.copy(one(f'stats/*_FontIcon_{k}/1.png'), os.path.join(fijos, 'img', f'st-{k}.png'))
    shutil.move(os.path.dirname(one('ui-extra/*_FontIcon_retired/1.png')), os.path.join(OUT, 'ui'))
    shutil.copy(one('titulo/*/1.svg'), os.path.join(OUT, 'titulo', 'logo.svg'))
    os.makedirs(os.path.join(OUT, 'estados-por-fotograma'))
    for fotograma, i in estados.items():
        for f in (glob.glob(os.path.join(OUT, 'estados', 'shapes', f'{i}.png'))
                  + glob.glob(os.path.join(OUT, 'estados', 'sprites', f'DefineSprite_{i}', '1.png'))
                  + glob.glob(os.path.join(OUT, 'estados', 'sprites', f'DefineSprite_{i}_*', '1.png')))[:1]:
            shutil.copy(f, os.path.join(OUT, 'estados-por-fotograma', f'{fotograma}.png'))

    print('== tables and package', flush=True)
    W = lambda n: os.path.join(WORK, n)
    json.dump(capas, open(W('obj_capas.json'), 'w'))
    with open(W('ability_frames.tsv'), 'w', encoding='utf-8') as f:
        f.writelines(f'{n}\t{e}\n' for n, e in abi.labels(abi.id('AbilityIcon')))
    with open(W('portraits_symbols.txt'), 'w', encoding='utf-8') as f:
        f.writelines(f'{i} {n}\n' for n, i in sorted(retratos.items()))
    cmds = [['panel_bundle.py', WORK, out]]
    for lang, col in (('en', 'en'), ('es', 'sp')):      # the panel follows the game's language: Spanish or English
        os.makedirs(W(lang))
        cmds[:0] = [['panel_habilidades.py', W('data'), W('ability_frames.tsv'), W(f'{lang}/habilidades.json'), col],
                    ['panel_tablas.py', W('data'), W(lang), W('portraits_symbols.txt'), col]]
    for cmd in cmds:
        subprocess.run([sys.executable, os.path.join(HERE, cmd[0]), *cmd[1:]], check=True)


if __name__ == '__main__':
    main()
