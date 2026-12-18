#!/usr/bin/env python3
"""Engancha el inicio de turno para investigar el panel v4 (AYN Thor).

Inserta una llamada a mew_turn_hook(rcx) al principio de L_00014010A9B0, la función que escribe
"BEGIN TURN: " en el registro; rcx es la unidad que empieza turno. El volcado solo se hace con
`setprop debug.mew.volcar 1` (ver android/native/android_main.c). Idempotente.
"""
import pathlib, sys
gen = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else 'gen')
f = gen / 'recomp_funcs_0012.c'
s = f.read_text()
if 'mew_turn_hook' in s:
    print('ya estaba parcheado'); sys.exit(0)
head = 'void L_00014010A9B0(CPU *c_)\n{\n'
assert s.count(head) == 1, 'no encuentro L_00014010A9B0'
s = s.replace(head, 'void mew_turn_hook(uint64_t unit);\n' + head + '    mew_turn_hook(c_->rcx);\n', 1)
f.write_text(s)
print('parcheado', f)
