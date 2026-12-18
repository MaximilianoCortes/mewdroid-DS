#!/usr/bin/env python3
"""Engancha el registro del juego para el panel de la pantalla de abajo (AYN Thor).

Inserta una llamada a mew_log_hook(rdx) al principio de L_000140952760, la función por la que
pasa cada línea de logs/debug.log antes de recibir el prefijo "[file: ...; line: N;]".
rdx es el mensaje (std::string de MSVC; r8 es la ruta del .cpp y r9 la línea). Idempotente: se puede volver a lanzar tras tools/regen.sh.
"""
import pathlib, sys
gen = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else 'gen')
f = gen / 'recomp_funcs_0072.c'
s = f.read_text()
if 'mew_log_hook' in s:
    print('ya estaba parcheado'); sys.exit(0)
head = 'void L_000140952760(CPU *c_)\n{\n'
assert s.count(head) == 1, 'no encuentro L_000140952760'
s = s.replace(head, 'void mew_log_hook(const void *msg);\n' + head + '    mew_log_hook((const void *)(uintptr_t)c_->rdx);\n', 1)
f.write_text(s)
print('parcheado', f)
