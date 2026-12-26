/* DXT5 straight to the GPU, on the drivers that can.
 *
 * The game packs its pictures in atlases compressed as DXT5. OpenGL ES refuses to create them the way the game
 * does (glTexImage3D with a compressed format), so until 0.5.2 every block was decoded to RGBA8, four times the
 * size. With glCompressedTexImage3D the driver takes the blocks as they are.
 *
 * Adreno's driver (seen in a 740 and in a 750) answers GL_INVALID_VALUE to any piece of an array that does not
 * start in the first row, in every compressed format. There the piece goes to a texture of its own, and the GPU
 * copies it to its place. */
#include "gl_s3tc.h"
#include <dlfcn.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include "../../third_party/stb/bcdec.h"

void *gl_host_proc(const char *name);

#define DXT5 0x83F3
enum { SIDE = 16, LAYERS = 3, LAYER = 1, BX = 4, BY = 8 };      /* the block goes to (4, 8) of layer 1, in two levels */
static int g_copy;                                              /* 1: by way of a texture of its own */

/* red to blue with the eight levels of alpha: a wrong order of bytes, bits or rows does not pass for it */
static const uint8_t k_block[16] = { 250, 20, 0x88, 0xC6, 0xFA, 0x77, 0x39, 0x05, 0x00, 0xF8, 0x1F, 0x00, 0xE4, 0x1B, 0xB1, 0x4E };

#define GL(var, name, type) __typeof__(type) var = (__typeof__(type))gl_host_proc(name); if (!var) { *why = name; return 0; }

static int draw_and_compare(const char **why)
{
    GL(err, "glGetError", uint32_t (*)(void));
    GL(gi, "glGetIntegerv", void (*)(uint32_t, int32_t *));
    GL(gs, "glGetStringi", const char *(*)(uint32_t, uint32_t));
    GL(gentex, "glGenTextures", void (*)(int32_t, uint32_t *));
    GL(bindtex, "glBindTexture", void (*)(uint32_t, uint32_t));
    GL(par, "glTexParameteri", void (*)(uint32_t, uint32_t, int32_t));
    GL(mksh, "glCreateShader", uint32_t (*)(uint32_t));
    GL(src, "glShaderSource", void (*)(uint32_t, int32_t, const char *const *, const int32_t *));
    GL(comp, "glCompileShader", void (*)(uint32_t));
    GL(mkpr, "glCreateProgram", uint32_t (*)(void));
    GL(att, "glAttachShader", void (*)(uint32_t, uint32_t));
    GL(link, "glLinkProgram", void (*)(uint32_t));
    GL(prog, "glGetProgramiv", void (*)(uint32_t, uint32_t, int32_t *));
    GL(use, "glUseProgram", void (*)(uint32_t));
    GL(vp, "glViewport", void (*)(int32_t, int32_t, int32_t, int32_t));
    GL(draw, "glDrawArrays", void (*)(uint32_t, int32_t, int32_t));
    GL(rp, "glReadPixels", void (*)(int32_t, int32_t, int32_t, int32_t, uint32_t, uint32_t, void *));
    static const char *vs = "#version 300 es\nvoid main() { gl_Position = vec4(gl_VertexID == 1 ? 3. : -1., gl_VertexID == 2 ? 3. : -1., 0., 1.); }";
    static const char *fs = "#version 300 es\nprecision highp float; precision highp sampler2DArray;\nuniform sampler2DArray t; out vec4 c;\n"
                            "void main() { ivec2 p = ivec2(gl_FragCoord.xy); c = p.x < 16 ? texelFetch(t, ivec3(p, 1), 0) : texelFetch(t, ivec3(p.x - 16, p.y, 1), 1); }";
    int32_t n = 0, ok = 0;
    gi(0x821D /* GL_NUM_EXTENSIONS */, &n);
    for (int32_t i = 0; i < n; i++) {
        const char *e = gs(0x1F03, (uint32_t)i);
        if (e && (!strcmp(e, "GL_EXT_texture_compression_s3tc") || !strcmp(e, "GL_NV_texture_compression_s3tc"))) ok = 1;
    }
    if (!ok) { *why = "the driver does not have it"; return 0; }
    uint32_t t = 0, p = mkpr();
    gentex(1, &t); bindtex(0x8C1A /* GL_TEXTURE_2D_ARRAY */, t);
    par(0x8C1A, 0x2801, 0x2700 /* NEAREST_MIPMAP_NEAREST */); par(0x8C1A, 0x2800, 0x2600); par(0x8C1A, 0x813D /* MAX_LEVEL */, 1);
    gl_s3tc_alloc(1, 0x8C1A, 0, DXT5, 2 * SIDE, 2 * SIDE, LAYERS);
    gl_s3tc_alloc(1, 0x8C1A, 1, DXT5, SIDE, SIDE, LAYERS);
    if (err()) { *why = "the driver does not create the texture"; return 0; }
    for (g_copy = 0; g_copy < 2; g_copy++) {
        for (int l = 0; l < 2; l++) gl_s3tc_upload(0x8C1A, l, BX, BY, LAYER, 4, 4, 1, DXT5, 16, k_block);
        if (!(n = (int32_t)err())) break;
        while (err()) {}
    }
    if (n) { *why = "the driver does not take a block"; return 0; }
    for (int i = 0; i < 2; i++) { uint32_t s = mksh(i ? 0x8B30 : 0x8B31); src(s, 1, i ? &fs : &vs, NULL); comp(s); att(p, s); }
    link(p); prog(p, 0x8B82 /* GL_LINK_STATUS */, &ok);
    if (!ok) { *why = "the test does not compile"; return 0; }
    uint8_t got[2 * SIDE * SIDE * 4], want[SIDE * SIDE * 4];
    memset(got, 0x55, sizeof got); memset(want, 0, sizeof want);
    use(p); vp(0, 0, 2 * SIDE, SIDE); draw(4 /* GL_TRIANGLES */, 0, 3); rp(0, 0, 2 * SIDE, SIDE, 0x1908, 0x1401, got);
    if (err()) { *why = "the test does not draw"; return 0; }
    bcdec_bc3(k_block, want + (BY * SIDE + BX) * 4, SIDE * 4);
    for (int i = 0; i < 2 * SIDE * SIDE; i++) {
        int x = i % (2 * SIDE) % SIDE, y = i / (2 * SIDE), in = x >= BX && x < BX + 4 && y >= BY && y < BY + 4;
        /* zeros are transparent black; the colours in between may be rounded in other ways */
        for (int k = 0; k < 4; k++) if (abs(got[i * 4 + k] - want[(y * SIDE + x) * 4 + k]) > (in ? 6 : 0)) { *why = "what it draws is not what was stored"; return 0; }
    }
    return 1;
}

int gl_s3tc_works(const char **why)
{
    typedef void *P;
    void *lib = dlopen("libEGL.so", RTLD_NOW);
    if (!lib) lib = dlopen("libEGL.so.1", RTLD_NOW);
    *why = "no EGL";
    if (!lib) return 0;
#define EGL(var, name, type) __typeof__(type) var = (__typeof__(type))dlsym(lib, name); if (!var) return 0;
    EGL(curdpy, "eglGetCurrentDisplay", P (*)(void));
    EGL(curctx, "eglGetCurrentContext", P (*)(void));
    EGL(cursrf, "eglGetCurrentSurface", P (*)(int32_t));
    EGL(choose, "eglChooseConfig", uint32_t (*)(P, const int32_t *, P *, int32_t, int32_t *));
    EGL(mkctx, "eglCreateContext", P (*)(P, P, P, const int32_t *));
    EGL(mkpb, "eglCreatePbufferSurface", P (*)(P, P, const int32_t *));
    EGL(make, "eglMakeCurrent", uint32_t (*)(P, P, P, P));
    EGL(rmctx, "eglDestroyContext", uint32_t (*)(P, P));
    EGL(rmsrf, "eglDestroySurface", uint32_t (*)(P, P));
    P dpy = curdpy(), ctx = curctx(), dr = cursrf(0x3059 /* EGL_DRAW */), rd = cursrf(0x305A /* EGL_READ */), cfg = NULL, c = NULL, s = NULL;
    static const int32_t want[] = { 0x3040 /* RENDERABLE_TYPE */, 0x40 /* ES3 */, 0x3033 /* SURFACE_TYPE */, 1 /* PBUFFER */,
                                    0x3024, 8, 0x3023, 8, 0x3022, 8, 0x3021, 8, 0x3038 };
    static const int32_t es3[] = { 0x3098 /* CONTEXT_CLIENT_VERSION */, 3, 0x3038 }, size[] = { 0x3057, 2 * SIDE, 0x3056, SIDE, 0x3038 };
    int32_t n = 0;
    int ok = 0;
    *why = "no context for the test";
    if (!dpy || !ctx || !choose(dpy, want, &cfg, 1, &n) || n < 1) return 0;
    c = mkctx(dpy, cfg, NULL, es3);
    s = c ? mkpb(dpy, cfg, size) : NULL;
    if (s && make(dpy, s, s, c)) {
        ok = draw_and_compare(why);
        if (!make(dpy, dr, rd, ctx)) abort();          /* the game's context cannot be left behind */
    }
    if (s) rmsrf(dpy, s);
    if (c) rmctx(dpy, c);
    if (ok) *why = g_copy ? "by way of a copy" : "directly";
    return ok;
}

void gl_s3tc_alloc(int layered, uint32_t tgt, int32_t lvl, uint32_t fmt, int32_t w, int32_t h, int32_t d)
{
    static void (*p3)(uint32_t, int32_t, uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, const void *);
    static void (*p2)(uint32_t, int32_t, uint32_t, int32_t, int32_t, int32_t, int32_t, const void *);
    if (!p3) p3 = (__typeof__(p3))gl_host_proc("glCompressedTexImage3D");
    if (!p2) p2 = (__typeof__(p2))gl_host_proc("glCompressedTexImage2D");
    size_t bs = fmt == 0x83F0 || fmt == 0x83F1 || fmt == 0x8C4C || fmt == 0x8C4D ? 8 : 16;
    size_t n = (size_t)((w + 3) / 4) * (size_t)((h + 3) / 4) * bs * (size_t)(layered ? d : 1);
    /* not every driver takes NULL here. Pages nobody writes to are all the same page of zeros: they cost no memory */
    void *z = n ? mmap(NULL, n, PROT_READ, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0) : NULL;
    if (z == MAP_FAILED) z = NULL;
    if (layered) p3(tgt, lvl, fmt, w, h, d, 0, (int32_t)n, z);
    else p2(tgt, lvl, fmt, w, h, 0, (int32_t)n, z);
    if (z) munmap(z, n);
}

void gl_s3tc_upload(uint32_t tgt, int32_t lvl, int32_t x, int32_t y, int32_t z, int32_t w, int32_t h, int32_t d, uint32_t fmt, int32_t size, const void *data)
{
    static void (*sub3)(uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t, uint32_t, int32_t, const void *);
    static void (*sub2)(uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, uint32_t, int32_t, const void *);
    static void (*store)(uint32_t, int32_t, uint32_t, int32_t, int32_t);
    static void (*copy)(uint32_t, uint32_t, int32_t, int32_t, int32_t, int32_t, uint32_t, uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t);
    static void (*gen)(int32_t, uint32_t *), (*del)(int32_t, const uint32_t *), (*bind)(uint32_t, uint32_t), (*gi)(uint32_t, int32_t *);
    if (!sub3) {
        copy = (__typeof__(copy))gl_host_proc("glCopyImageSubData");
        sub2 = (__typeof__(sub2))gl_host_proc("glCompressedTexSubImage2D");
        store = (__typeof__(store))gl_host_proc("glTexStorage2D");
        gen = (__typeof__(gen))gl_host_proc("glGenTextures");
        del = (__typeof__(del))gl_host_proc("glDeleteTextures");
        bind = (__typeof__(bind))gl_host_proc("glBindTexture");
        gi = (__typeof__(gi))gl_host_proc("glGetIntegerv");
        sub3 = (__typeof__(sub3))gl_host_proc("glCompressedTexSubImage3D");
    }
    if (!g_copy || !copy || y == 0 || tgt != 0x8C1A) { sub3(tgt, lvl, x, y, z, w, h, d, fmt, size, data); return; }
    int32_t was = 0, to = 0;
    gi(0x8069 /* GL_TEXTURE_BINDING_2D */, &was); gi(0x8C1D /* GL_TEXTURE_BINDING_2D_ARRAY */, &to);
    int32_t one = d > 0 ? size / d : 0;
    for (int32_t i = 0; i < d; i++) {
        uint32_t t = 0;
        gen(1, &t); bind(0x0DE1, t);
        store(0x0DE1, 1, fmt, w, h);
        sub2(0x0DE1, 0, 0, 0, w, h, fmt, one, (const uint8_t *)data + (size_t)i * (size_t)one);    /* data may be an offset in a buffer */
        copy(t, 0x0DE1, 0, 0, 0, 0, (uint32_t)to, tgt, lvl, x, y, z + i, w, h, 1);
        del(1, &t);                                                 /* the driver keeps it until the copy is done */
    }
    bind(0x0DE1, (uint32_t)was);
}
