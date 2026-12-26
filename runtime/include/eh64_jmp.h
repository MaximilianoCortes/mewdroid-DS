/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef ES3_EH64_JMP_H
#define ES3_EH64_JMP_H

#include <stdint.h>
#include <setjmp.h>

/* setjmp for the landing pads. Every call of a function with a handler goes through it, thousands a frame, and bionic's
 * adds a cookie and a checksum of the buffer to each. */
#if defined(__aarch64__)
typedef uint64_t es3_jmp_buf[21];                   /* x19-x30, sp, d8-d15: what AAPCS64 says a call preserves */
int es3_setjmp(es3_jmp_buf jb) __attribute__((returns_twice));
void es3_longjmp(es3_jmp_buf jb) __attribute__((noreturn));     /* es3_setjmp returns 1 */
#else
typedef jmp_buf es3_jmp_buf;
#define es3_setjmp(jb)  _setjmp(jb)
#define es3_longjmp(jb) longjmp(jb, 1)
#endif

/* Define ES3_JMP_IMPL in the one file that carries the code. */
#if defined(__aarch64__) && defined(ES3_JMP_IMPL)
__asm__(
    ".text\n.balign 16\n.globl es3_setjmp\n.hidden es3_setjmp\n.type es3_setjmp, %function\n"
    "es3_setjmp:\n"
    "    hint #34\n"                                /* bti c */
    "    mov x9, sp\n"
    "    stp x19, x20, [x0]\n"
    "    stp x21, x22, [x0, #16]\n"
    "    stp x23, x24, [x0, #32]\n"
    "    stp x25, x26, [x0, #48]\n"
    "    stp x27, x28, [x0, #64]\n"
    "    stp x29, x30, [x0, #80]\n"
    "    str x9, [x0, #96]\n"
    "    stp d8, d9, [x0, #104]\n"
    "    stp d10, d11, [x0, #120]\n"
    "    stp d12, d13, [x0, #136]\n"
    "    stp d14, d15, [x0, #152]\n"
    "    mov w0, #0\n"
    "    ret\n"
    ".size es3_setjmp, . - es3_setjmp\n"
    ".balign 16\n.globl es3_longjmp\n.hidden es3_longjmp\n.type es3_longjmp, %function\n"
    "es3_longjmp:\n"
    "    hint #34\n"
    "    ldp x19, x20, [x0]\n"
    "    ldp x21, x22, [x0, #16]\n"
    "    ldp x23, x24, [x0, #32]\n"
    "    ldp x25, x26, [x0, #48]\n"
    "    ldp x27, x28, [x0, #64]\n"
    "    ldp x29, x30, [x0, #80]\n"
    "    ldr x9, [x0, #96]\n"
    "    ldp d8, d9, [x0, #104]\n"
    "    ldp d10, d11, [x0, #120]\n"
    "    ldp d12, d13, [x0, #136]\n"
    "    ldp d14, d15, [x0, #152]\n"
    "    mov sp, x9\n"
    "    mov w0, #1\n"
    "    ret\n"
    ".size es3_longjmp, . - es3_longjmp\n");
#endif

#endif /* ES3_EH64_JMP_H */
