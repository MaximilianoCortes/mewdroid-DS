#!/usr/bin/env python3
"""Dibuja panel-web/terreno.svg: la tierra que hay bajo la colina del título (fondo del panel sin partida cargada).
Dibujo propio, sin nada del juego. Siempre sale igual (semilla fija).  uso: tools/terreno_titulo.py"""
import math, os, random
R = random.Random(7)
W, H, T = 1240, 1080, '#120c0d'
sal = []


def curva(ps, cerrada=False):
    """Camino suave que pasa por todos los puntos (Catmull-Rom)."""
    n = len(ps); g = (lambda i: ps[i % n]) if cerrada else (lambda i: ps[max(0, min(n - 1, i))])
    d = f'M{ps[0][0]:.0f} {ps[0][1]:.0f}'
    for i in range(n if cerrada else n - 1):
        a, b, c, e = g(i - 1), g(i), g(i + 1), g(i + 2)
        d += 'C%.0f %.0f %.0f %.0f %.0f %.0f' % (b[0] + (c[0] - a[0]) / 6, b[1] + (c[1] - a[1]) / 6,
                                                c[0] - (e[0] - b[0]) / 6, c[1] - (e[1] - b[1]) / 6, c[0], c[1])
    return d + ('Z' if cerrada else '')


def capa(y, amp, color, borde):
    ps = [(x, y + R.uniform(-amp, amp)) for x in range(-60, W + 130, 118)]
    c = curva(ps)
    sal.append(f'<path d="{c}L{W+60} {H+40}L-60 {H+40}Z" fill="{color}"/><path d="{c}" fill="none" stroke="{borde}" stroke-width="7" stroke-linecap="round"/>')


def piedra(x, y, r, color, luz):
    ps = [(x + math.cos(a) * r * R.uniform(.8, 1.15) * 1.25, y + math.sin(a) * r * R.uniform(.75, 1.05) * .85)
          for a in [k * math.tau / 7 for k in range(7)]]
    sal.append(f'<path d="{curva(ps, True)}" fill="{color}" stroke="{T}" stroke-width="{max(4, r * .2):.0f}"/>')
    if r > 13:
        sal.append(f'<path d="M{x-r*.6:.0f} {y-r*.15:.0f}Q{x-r*.35:.0f} {y-r*.5:.0f} {x+r*.15:.0f} {y-r*.45:.0f}" fill="none" stroke="{luz}" stroke-width="{r*.2:.0f}" stroke-linecap="round"/>')


def raiz(x, largo, ancho, giro):
    """Raíz que cuelga del césped y se afila, con un par de ramas."""
    ps = [(x + math.sin(k * 1.1 + giro) * 16 + giro * k * 7, 40 + largo * k / 6) for k in range(7)]
    izq = [(px - ancho * (1 - k / 6) - 1, py) for k, (px, py) in enumerate(ps)]
    der = [(px + ancho * (1 - k / 6) + 1, py) for k, (px, py) in enumerate(ps)]
    for k, s in ((2, 1), (3, -1), (4, 1)):
        px, py = ps[k]; L = largo * .2
        sal.append(f'<path d="M{px:.0f} {py:.0f}q{s*L*.6:.0f} {L*.15:.0f} {s*L:.0f} {L*.8:.0f}" fill="none" stroke="{T}" stroke-width="{ancho*.8:.0f}" stroke-linecap="round"/>')
    sal.append(f'<path d="{curva(izq + der[::-1], True)}" fill="#55443a" stroke="{T}" stroke-width="7" stroke-linejoin="round"/>')


def madriguera(ps):
    """Hueco con boca: borde de tierra más clara y negro por dentro."""
    d = curva(ps, True)
    sal.append(f'<path d="{d}" fill="none" stroke="{T}" stroke-width="44"/><path d="{d}" fill="none" stroke="#5a4840" stroke-width="28"/><path d="{d}" fill="#080506" stroke="{T}" stroke-width="9"/>')


sal.append(f'<rect width="{W}" height="{H}" fill="#453731"/>')
capa(300, 20, '#3a2e2b', '#2b2121')
capa(610, 26, '#2f2626', '#211a1b')
capa(865, 22, '#252021', '#191516')
for y0, y1, n, c, l in ((130, 290, 20, '#5b4a41', '#77635a'), (320, 590, 26, '#4c3e3a', '#66554f'),
                        (640, 850, 24, '#3f3535', '#574a49'), (890, 1060, 22, '#353031', '#4b4445')):
    for _ in range(n):
        piedra(R.uniform(15, W - 15), R.uniform(y0, y1), R.choice((5, 6, 7, 9, 12, 18)), c, l)
madriguera([(-60, 770), (90, 742), (255, 752), (352, 812), (345, 902), (235, 940), (80, 925), (-60, 935)])
madriguera([(1300, 640), (1150, 625), (1020, 645), (945, 705), (960, 775), (1060, 808), (1180, 795), (1300, 805)])
raiz(205, 190, 15, -.5); raiz(1010, 150, 12, .6)
# césped: mata oscura con puntas que caen sobre la tierra
p = 'M-20 -20'; x = -20
while x < W + 20:
    w = R.uniform(26, 54); h = R.uniform(58, 112)
    p += f'L{x:.0f} {R.uniform(40, 52):.0f}Q{x+w*.2:.0f} {h*.9:.0f} {x+w*.55:.0f} {h:.0f}Q{x+w*.75:.0f} {h*.75:.0f} {x+w:.0f} {R.uniform(40, 52):.0f}'; x += w
sal.append(f'<path d="{p}L{W+20} -20Z" fill="#2c3b31" stroke="{T}" stroke-width="9" stroke-linejoin="round"/>')
for _ in range(26):
    x = R.uniform(0, W); sal.append(f'<path d="M{x:.0f} {R.uniform(4, 14):.0f}q3 12 {R.uniform(-4, 9):.0f} 25" fill="none" stroke="#40543f" stroke-width="6" stroke-linecap="round"/>')
# sombra hacia los bordes: descansa la vista y gasta menos en la pantalla OLED
sal.append(f'<rect width="{W}" height="{H}" fill="url(#s)"/>')
svg = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {W} {H}"><defs><radialGradient id="s" cx=".5" cy=".42" r=".75">'
       f'<stop offset=".35" stop-color="#0a0606" stop-opacity="0"/><stop offset="1" stop-color="#0a0606" stop-opacity=".72"/></radialGradient></defs>{"".join(sal)}</svg>\n')
f = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'panel-web', 'terreno.svg')
open(f, 'w').write(svg); print('terreno.svg', len(svg) // 1024, 'KB')
