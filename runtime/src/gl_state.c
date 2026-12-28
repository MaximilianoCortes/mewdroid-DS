/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
/* gl_state.c - state calls that change nothing stay out of the driver.
 *
 * Before each of its draws (up to 1,700 a frame in a fight) the game sets masks, stencil, blending and vertex array again,
 * nearly always to what they already were: some 6,000 calls a frame. Here the last value of each is kept, and the driver is
 * only called when it changes. What sets the same state by another door (the ...Separate, ...i and older calls) goes through
 * and makes this forget, so a value kept here is always the one the driver has. OpenGL ES only. W64_GLSTATE=0 turns it off;
 * W64_GLSTAT=1 also says how many were left out. */
#include "sdl_bridge.h"
#include <stdlib.h>
#include <string.h>

extern int w64_gles;
void *gl_host_proc(const char *name);
typedef struct { const char *name; w64_fn fn; } gl_thunk_t;
extern const gl_thunk_t gl_thunks[];
extern const unsigned gl_thunk_count;

static w64_fn thunk(const char *name)
{
    int lo = 0, hi = (int)gl_thunk_count - 1;
    while (lo <= hi) {
        int m = (lo + hi) / 2, r = strcmp(name, gl_thunks[m].name);
        if (!r) return gl_thunks[m].fn;
        if (r < 0) hi = m - 1; else lo = m + 1;
    }
    return NULL;
}

enum {
    S_STENCILMASK, S_COLORMASK, S_DEPTHMASK, S_STENCILFUNC, S_STENCILOP,
    S_BLENDFUNC, S_BLENDEQ, S_VAO, S_PROG, S_VIEWPORT, S_SCISSOR,
    S_DEPTHFUNC, S_CULLFACE, S_FRONTFACE, S_CLEARCOLOR, S_BLENDCOLOR,
    S_LINEWIDTH, S_UNPACK_ALIGN, S_PACK_ALIGN,
    S_CAP, S_N = S_CAP + 5
};
static uint32_t g_val[S_N][4];
static uint32_t g_known;                                    /* a bit for each that is kept (S_N = 24 <= 32) */
static const void *g_owner;                                 /* the thread they were seen from: a context can move, or be another */
static int g_on = -1;
uint64_t w64_glstate_asked, w64_glstate_skipped;

void w64_glstate_forget(void) { g_known = 0; }

uint32_t w64_glstate_cur_prog(void)
{
    if (g_on != 1) return 0;
    if (g_owner != __builtin_thread_pointer()) return 0;
    return (g_known & (1u << S_PROG)) ? g_val[S_PROG][0] : 0;
}

int w64_glstate_scissor_on(void)
{
    if (g_on != 1 || g_owner != __builtin_thread_pointer()) return 1; /* conservative when unknown */
    if (!(g_known & (1u << (S_CAP + 4)))) return 1;
    return g_val[S_CAP + 4][0] != 0;
}

/* 1 if the driver already has it; if not, it is taken note of */
static inline int same(int s, uint32_t a, uint32_t b, uint32_t d, uint32_t e)
{
    const void *me = __builtin_thread_pointer();             /* one instruction; a __thread of the library costs a call */
    if (__builtin_expect(g_on != 1, 0)) {
        if (g_on < 0) { const char *v = getenv("W64_GLSTATE"); g_on = w64_gles && !(v && *v == '0'); }
        if (!g_on) return 0;
    }
    if (__builtin_expect(g_owner != me, 0)) { g_owner = me; g_known = 0; }
    uint32_t *v = g_val[s];
    w64_glstate_asked++;
    if ((g_known >> s & 1) && v[0] == a && v[1] == b && v[2] == d && v[3] == e) { w64_glstate_skipped++; return 1; }
    v[0] = a; v[1] = b; v[2] = d; v[3] = e;
    g_known |= 1u << s;
    return 0;
}

static inline uint32_t f32bits(float f)
{
    uint32_t u;
    memcpy(&u, &f, 4);
    return u;
}

int w64_glstate_cap(uint32_t cap, uint32_t on)
{
    int k;
    switch (cap) {
    case 0x0B44: k = 0; break;                              /* CULL_FACE */
    case 0x0B71: k = 1; break;                              /* DEPTH_TEST */
    case 0x0B90: k = 2; break;                              /* STENCIL_TEST */
    case 0x0BE2: k = 3; break;                              /* BLEND */
    case 0x0C11: k = 4; break;                              /* SCISSOR_TEST */
    default: return 0;
    }
    return same(S_CAP + k, on, 0, 0, 0);
}

/* the thunk of the generated table does the call: the arguments are still where the game put them */
#define KEPT(name, s, a, b, d, e) \
    static void st_##name(CPU *c) { static w64_fn f; if (same(s, a, b, d, e)) RETV(); if (!f) f = thunk(#name); f(c); }
#define B(i) (AU(i) & 0xFF)                                 /* GLboolean: the rest of the register is noise */
KEPT(glStencilMask, S_STENCILMASK, AU(0), 0, 0, 0)
KEPT(glColorMask, S_COLORMASK, !!B(0), !!B(1), !!B(2), !!B(3))
KEPT(glDepthMask, S_DEPTHMASK, !!B(0), 0, 0, 0)
KEPT(glDepthFunc, S_DEPTHFUNC, AU(0), 0, 0, 0)
KEPT(glCullFace, S_CULLFACE, AU(0), 0, 0, 0)
KEPT(glFrontFace, S_FRONTFACE, AU(0), 0, 0, 0)
KEPT(glStencilFunc, S_STENCILFUNC, AU(0), AU(1), AU(2), 0)
KEPT(glStencilOp, S_STENCILOP, AU(0), AU(1), AU(2), 0)
KEPT(glBlendFuncSeparate, S_BLENDFUNC, AU(0), AU(1), AU(2), AU(3))
KEPT(glBlendFunc, S_BLENDFUNC, AU(0), AU(1), AU(0), AU(1))
KEPT(glBlendEquationSeparate, S_BLENDEQ, AU(0), AU(1), 0, 0)
KEPT(glBlendEquation, S_BLENDEQ, AU(0), AU(0), 0, 0)
KEPT(glClearColor, S_CLEARCOLOR, f32bits(AF(0)), f32bits(AF(1)), f32bits(AF(2)), f32bits(AF(3)))
KEPT(glBlendColor, S_BLENDCOLOR, f32bits(AF(0)), f32bits(AF(1)), f32bits(AF(2)), f32bits(AF(3)))
KEPT(glLineWidth, S_LINEWIDTH, f32bits(AF(0)), 0, 0, 0)
KEPT(glBindVertexArray, S_VAO, AU(0), 0, 0, 0)
KEPT(glUseProgram, S_PROG, AU(0), 0, 0, 0)
KEPT(glViewport, S_VIEWPORT, AU(0), AU(1), AU(2), AU(3))
KEPT(glScissor, S_SCISSOR, AU(0), AU(1), AU(2), AU(3))

static void st_glPixelStorei(CPU *c)
{
    static w64_fn f;
    uint32_t pname = AU(0), param = AU(1);
    if (pname == 0x0CF5u /* GL_UNPACK_ALIGNMENT */ && same(S_UNPACK_ALIGN, param, 0, 0, 0)) RETV();
    if (pname == 0x0D05u /* GL_PACK_ALIGNMENT */ && same(S_PACK_ALIGN, param, 0, 0, 0)) RETV();
    if (!f) f = thunk("glPixelStorei");
    f(c);
}

#define INVAL_MASK(name, mask) static void st_##name(CPU *c) { static w64_fn f; g_known &= ~(uint32_t)(mask); if (!f) f = thunk(#name); f(c); }
INVAL_MASK(glStencilMaskSeparate, 1u << S_STENCILMASK)
INVAL_MASK(glColorMaski, 1u << S_COLORMASK)
INVAL_MASK(glStencilFuncSeparate, 1u << S_STENCILFUNC)
INVAL_MASK(glStencilOpSeparate, 1u << S_STENCILOP)
INVAL_MASK(glBlendFunci, 1u << S_BLENDFUNC)
INVAL_MASK(glBlendFuncSeparatei, 1u << S_BLENDFUNC)
INVAL_MASK(glBlendEquationi, 1u << S_BLENDEQ)
INVAL_MASK(glBlendEquationSeparatei, 1u << S_BLENDEQ)
INVAL_MASK(glEnablei, 0x1Fu << S_CAP)
INVAL_MASK(glDisablei, 0x1Fu << S_CAP)
INVAL_MASK(glDeleteVertexArrays, 1u << S_VAO)

#define ROW(name) { "OPENGL32.dll", #name, st_##name },
static const w64_export_t st_exports[] = {
    ROW(glStencilMask) ROW(glColorMask) ROW(glDepthMask) ROW(glDepthFunc) ROW(glCullFace) ROW(glFrontFace)
    ROW(glStencilFunc) ROW(glStencilOp)
    ROW(glBlendFuncSeparate) ROW(glBlendFunc) ROW(glBlendEquationSeparate) ROW(glBlendEquation)
    ROW(glClearColor) ROW(glBlendColor) ROW(glLineWidth) ROW(glPixelStorei)
    ROW(glBindVertexArray) ROW(glUseProgram) ROW(glViewport) ROW(glScissor)
    ROW(glStencilMaskSeparate) ROW(glColorMaski) ROW(glStencilFuncSeparate) ROW(glStencilOpSeparate)
    ROW(glBlendFunci) ROW(glBlendFuncSeparatei) ROW(glBlendEquationi) ROW(glBlendEquationSeparatei)
    ROW(glEnablei) ROW(glDisablei) ROW(glDeleteVertexArrays)
    { 0 }
};
__attribute__((constructor(101))) static void gl_state_init(void) { w64_register(st_exports); }
