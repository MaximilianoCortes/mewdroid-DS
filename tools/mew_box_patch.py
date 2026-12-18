#!/usr/bin/env python3
"""Enganches para mandar gatos a la caja de aventura desde el panel de abajo (AYN Thor).

- L_0001401FACC0 (virtual 10 de glaiel::HouseCat, se llama en cada fotograma por cada gato de casa):
  mew_housecat_hook(this) apunta id del gato ([this+0x80]) -> puntero.
- L_0001400AE7C0 (virtual 10 de glaiel::ButchBox, la caja de aventura): si el panel ha pedido meter un gato,
  llama, desde el hilo del juego, a L_0001402E88D0 («meter en este contenedor», la que usa el juego al soltar un
  gato en la caja): pregunta a la caja con su virtual 31 (L_0001400AED00: mira si está jubilado, si es gatito o si
  tiene estrella y, si vale, lo pone en uno de los 4 huecos [caja+0x100]), lo saca de la casa y deja en [gato+0xe8]
  la caja como su contenedor. Se le pasa una copia de los registros con rcx = caja,
  rdx = gato y la pila 0x800 bytes por debajo, para no pisar nada.

- Sacar de la caja: la misma función con la habitación del gato como destino.
- L_000140913A90 (empieza un evento de aventura, rcx = el evento): mew_event_hook(rcx) para que el panel lea su
  nombre ([evento+0x1a10]) y enseñe las opciones.

Ver android/native/android_main.c (mew_housecat_hook, mew_box_take2, mew_box_done, mew_event_hook) y docs/second-screen.md.
Idempotente.
"""
import pathlib, sys

gen = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else 'gen')


def parchear(nombre, cabecera, antes, dentro):
    f = gen / nombre
    s = f.read_text()
    if dentro.strip() in s:
        print('ya estaba parcheado', f); return
    assert s.count(cabecera) == 1, f'no encuentro {cabecera!r} en {f}'
    s = s.replace(cabecera, antes + cabecera + dentro, 1)
    f.write_text(s)
    print('parcheado', f)


# gato de casa: el «this» va en rcx; esta función no usa c_shadow (recibe «c» directamente)
parchear('recomp_funcs_0018.c', 'void L_0001401FACC0(CPU *c)\n{\n',
         'void mew_housecat_hook(uint64_t hc);\n',
         '    mew_housecat_hook(c->rcx);\n')

# caja de aventura
# ahora sirve para meter (destino = la caja) y para sacar (destino = la habitación del gato)
SERVIR = r'''
int mew_box_take2(uint64_t box, uint64_t *cat, uint64_t *dest);
void mew_box_done(uint64_t dest, uint64_t cat, int ok);
void L_0001402E88D0(CPU *c_);
static void mew_box_serve(CPU *c_)
{
    uint64_t cat = 0, dest = 0;
    if (!mew_box_take2(c_->rcx, &cat, &dest)) return;
    CPU c2 = *c_;
    c2.rcx = dest;
    c2.rdx = cat;
    c2.rsp = ((c_->rsp - 0x800ull) & ~0xFull) - 8ull;   /* como tras un «call»: rsp % 16 == 8 */
    wr64(c2.rsp, 0x1400AE7C0ull);                       /* dirección de vuelta (solo ocupa el hueco) */
    /* «meter en este contenedor» (la que usa el juego al soltar un gato): pregunta al destino (virtual 31), lo saca
       del contenedor de antes y deja en [gato+0xe8] el nuevo. No devuelve nada: ha ido si ese campo es el destino. */
    L_0001402E88D0(&c2);
    mew_box_done(dest, cat, rd64((cat & 0x00FFFFFFFFFFFFFFull) + 0xe8ull) == dest);
}
'''
# empieza un evento de aventura: apuntar el objeto del evento (ver mew_event_hook)
parchear('recomp_funcs_0071.c', 'void L_000140913A90(CPU *c_)\n{\n',
         'void mew_event_hook(uint64_t ev);\n',
         '    mew_event_hook(c_->rcx);\n')
# pantalla de título (L_0001401B8A90 = glaiel::MainMenu::init, la que carga «TitleScreen»: una vez al abrirse) y menú de pausa (virtual 10 de
# glaiel::PauseMenu, en cada fotograma): para que el panel vuelva al logo y no cambie de vista al pausar en casa
parchear('recomp_funcs_0017.c', 'void L_0001401B8A90(CPU *c_)\n{\n',
         'void mew_titulo_hook(void);\n', '    mew_titulo_hook();\n')
parchear('recomp_funcs_0022.c', 'void L_000140289D90(CPU *c_)\n{\n',
         'void mew_pausa_hook(void);\n', '    mew_pausa_hook();\n')
# «Guardar y salir al menú» (crea la QuitToMenuTransition del menú de pausa): el logo sale ya, sin esperar a la intro
parchear('recomp_funcs_0022.c', 'void L_00014029F2C0(CPU *c_)\n{\n',
         'void mew_salir_hook(void);\n', '    mew_salir_hook();\n')
parchear('recomp_funcs_0010.c', 'void L_0001400AE7C0(CPU *c_)\n{\n', SERVIR, '    mew_box_serve(c_);\n')

# Cierre al terminar la noche (18-dic): la caja de aventura mete sola a los gatos sin sitio que caen en su rectángulo
# (L_0001400AE7C0) y, al meterlos (L_0001400AED00), reproduce «Cat_Placed_In_Box» sobre el gato: busca su componente de
# sonido (L_00014004A300) y, si no lo tiene, lo crea con la escena del gato ([[gato+0x18]+8], L_00014004EEC0). Con un
# gato que aún no está en ninguna escena (en pleno cambio de noche a día) esa escena es nula y el juego leía [0+0x4b0].
# Arreglo: L_00014004EEC0 con rcx nulo devuelve 0 (respuesta que ya da cuando no crea nada) y L_00014095B770 (el
# sonido) no hace nada sin objeto. El gato entra en la caja igual, solo que sin sonido. Lo apunta mew_nulo en el registro.
NULO = 'void mew_nulo(uint64_t fn, uint64_t rsp);\n'
parchear('recomp_funcs_0006.c', 'void L_00014004EEC0(CPU *c_)\n{\n', NULO,
         '    if (!c_->rcx) { mew_nulo(0x14004EEC0ull, c_->rsp); c_->rax = 0; c_->rsp += 8; return; }   /* ver mew_box_patch.py */\n')
parchear('recomp_funcs_0072.c', 'void L_00014095B770(CPU *c_)\n{\n', NULO,
         '    if (!c_->rcx) { mew_nulo(0x14095B770ull, c_->rsp); c_->rax = 0; c_->rsp += 8; return; }   /* ver mew_box_patch.py */\n')
