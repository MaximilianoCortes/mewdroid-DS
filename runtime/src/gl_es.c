/*
 * gl_es.c - desktop GL 3.2 core on an OpenGL ES 3.1+ context.
 *
 * Every function here is registered for both modes and falls through to the
 * plain thunk on a desktop context. On ES:
 *  - shaders: GLSL 150 -> ESSL 3.10 (glsl_xlate.cpp), type from glCreateShader
 *  - calls ES lacks: glPolygonMode/glPointSize/glBindFragDataLocation (no-op),
 *    glClearDepth/glDepthRange (float variants), glDrawBuffer -> glDrawBuffers,
 *    glMapBuffer -> glMapBufferRange, caps ES rejects in glEnable/glDisable
 *  - texture formats: unsized/BGRA/desktop-only combinations -> ES ones
 */
#include "sdl_bridge.h"
#include "mew_scan.h"
#include <pthread.h>
#include <sys/stat.h>
#define BCDEC_IMPLEMENTATION
#include "../../third_party/stb/bcdec.h"

void *gl_host_proc(const char *name);
void w64_glstate_forget(void);
static int es_bind_cache_on(void);
char *w64_glsl_to_essl(const char *src, int gl_type, int es_version);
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
#define DESKTOP(name) do { static w64_fn f_; if (!f_) f_ = thunk(name); f_(c); return; } while (0)
#define HOST(var, name, type) static __typeof__(type) var; if (!var) var = (__typeof__(type))gl_host_proc(name)

/* ---------------------------------------------------------------- shaders + persistent disk cache */
#define MAX_SH 65536
#define MAX_PR 16384
#define MAX_PR_SH 4
static uint16_t g_sh_type[MAX_SH];
static char g_sh_hash[MAX_SH][65]; /* SHA-256 hex of raw desktop GLSL source */
static uint32_t g_pr_sh[MAX_PR][MAX_PR_SH];
static uint8_t g_pr_sh_n[MAX_PR];
static int g_shcache_init = 0;
static int g_shcache_on = 0;
static int g_progbin_ok = 0;
static char g_shcache_dir[1024];
static char g_drv_key[65];
static uint32_t g_essl_hits, g_essl_misses, g_bin_hits, g_bin_misses;

static void shcache_init_once(void)
{
    if (g_shcache_init) return;
    g_shcache_init = 1;
    if (getenv("W64_NO_SHADER_CACHE")) {
        w64_log("[gl-es] shader cache disabled (W64_NO_SHADER_CACHE)");
        return;
    }
    const char *env_dir = getenv("W64_SHADER_CACHE_DIR");
    if (env_dir && *env_dir) {
        snprintf(g_shcache_dir, sizeof g_shcache_dir, "%s", env_dir);
    } else if (w64_userdir[0]) {
        snprintf(g_shcache_dir, sizeof g_shcache_dir, "%s/shader_cache", w64_userdir);
    } else {
        return;
    }
    mkdir(g_shcache_dir, 0775);

    /* Compute driver fingerprint so GPU driver / OS updates automatically invalidate old binaries */
    HOST(gs, "glGetString", const char *(*)(uint32_t));
    HOST(gi, "glGetIntegerv", void (*)(uint32_t, int32_t *));
    const char *vend = gs ? gs(0x1F00 /* GL_VENDOR */) : "";
    const char *rend = gs ? gs(0x1F01 /* GL_RENDERER */) : "";
    const char *ver  = gs ? gs(0x1F02 /* GL_VERSION */) : "";
    char fp[512];
    int fplen = snprintf(fp, sizeof fp, "v1|%s|%s|%s", vend ? vend : "", rend ? rend : "", ver ? ver : "");
    if (fplen < 0) fplen = 0;
    if ((size_t)fplen >= sizeof fp) fplen = (int)sizeof fp - 1;
    mew_sha256_hex((const uint8_t *)fp, (size_t)fplen, g_drv_key);

    int32_t nfmt = 0;
    if (gi) gi(0x87FE /* GL_NUM_PROGRAM_BINARY_FORMATS */, &nfmt);
    void *p_get = gl_host_proc("glGetProgramBinary");
    if (!p_get) p_get = gl_host_proc("glGetProgramBinaryOES");
    void *p_put = gl_host_proc("glProgramBinary");
    if (!p_put) p_put = gl_host_proc("glProgramBinaryOES");
    g_progbin_ok = (nfmt > 0 && p_get && p_put) ? 1 : 0;
    g_shcache_on = 1;
    w64_log("[gl-es] shader cache active: dir=%s drv=%.12s prog_binary=%s (%d formats)",
            g_shcache_dir, g_drv_key, g_progbin_ok ? "on" : "off", nfmt);
}

static void es_glCreateShader(CPU *c)
{
    HOST(p, "glCreateShader", uint32_t (*)(uint32_t));
    uint32_t t = AU(0), id = p(t);
    if (id < MAX_SH) { g_sh_type[id] = (uint16_t)t; g_sh_hash[id][0] = 0; }
    RET(id);
}

static void es_glDeleteShader(CPU *c)
{
    if (!w64_gles) DESKTOP("glDeleteShader");
    HOST(p, "glDeleteShader", void (*)(uint32_t));
    uint32_t id = AU(0);
    if (id < MAX_SH) { g_sh_type[id] = 0; g_sh_hash[id][0] = 0; }
    if (p) p(id);
    RETV();
}

static void es_glCreateProgram(CPU *c)
{
    if (!w64_gles) DESKTOP("glCreateProgram");
    HOST(p, "glCreateProgram", uint32_t (*)(void));
    uint32_t id = p ? p() : 0;
    if (id < MAX_PR) g_pr_sh_n[id] = 0;
    RET(id);
}

static void unif_cache_invalidate(uint32_t prog);

static void es_glDeleteProgram(CPU *c)
{
    if (!w64_gles) DESKTOP("glDeleteProgram");
    w64_glstate_forget();
    HOST(p, "glDeleteProgram", void (*)(uint32_t));
    uint32_t id = AU(0);
    unif_cache_invalidate(id);
    if (id < MAX_PR) g_pr_sh_n[id] = 0;
    if (p) p(id);
    RETV();
}

static void es_glAttachShader(CPU *c)
{
    if (!w64_gles) DESKTOP("glAttachShader");
    HOST(p, "glAttachShader", void (*)(uint32_t, uint32_t));
    uint32_t prog = AU(0), sh = AU(1);
    if (prog < MAX_PR && sh < MAX_SH) {
        int found = 0;
        for (int i = 0; i < g_pr_sh_n[prog]; i++) if (g_pr_sh[prog][i] == sh) found = 1;
        if (!found && g_pr_sh_n[prog] < MAX_PR_SH) g_pr_sh[prog][g_pr_sh_n[prog]++] = sh;
    }
    if (p) p(prog, sh);
    RETV();
}

static void es_glDetachShader(CPU *c)
{
    if (!w64_gles) DESKTOP("glDetachShader");
    HOST(p, "glDetachShader", void (*)(uint32_t, uint32_t));
    uint32_t prog = AU(0), sh = AU(1);
    if (prog < MAX_PR) {
        for (int i = 0; i < g_pr_sh_n[prog]; i++) {
            if (g_pr_sh[prog][i] == sh) {
                g_pr_sh[prog][i] = g_pr_sh[prog][--g_pr_sh_n[prog]];
                break;
            }
        }
    }
    if (p) p(prog, sh);
    RETV();
}

static const char *essl_cache_tag(void)
{
    static const char *tag = NULL;
    if (!tag) {
        const char *e = getenv("W64_EFFECTS");
        tag = (e && !strcmp(e, "light")) ? "v2l" : "v2f";
    }
    return tag;
}

char *w64_gl_translate_shader(const char *src, uint32_t shader)
{
    shcache_init_once();
    int type = shader < MAX_SH ? g_sh_type[shader] : 0;
    int eff_type = type ? type : 0x8B31;
    const char *etag = essl_cache_tag();
    char key[65];
    size_t slen = strlen(src);
    mew_sha256_hex((const uint8_t *)src, slen, key);
    if (shader < MAX_SH) {
        /* Prefix g_sh_hash with etag so program binary cache keys also separate v2f vs v2l */
        snprintf(g_sh_hash[shader], sizeof g_sh_hash[shader], "%s_%.60s", etag, key);
    }

    /* Fast path: check cached ESSL 3.10 translation on disk to skip glslang + SPIRV-Cross */
    if (g_shcache_on) {
        char path[1200];
        snprintf(path, sizeof path, "%s/essl_%s_%x_%.32s.glsl", g_shcache_dir, etag, (unsigned)eff_type, key);
        FILE *f = fopen(path, "rb");
        if (f) {
            fseek(f, 0, SEEK_END);
            long sz = ftell(f);
            fseek(f, 0, SEEK_SET);
            if (sz > 8 && sz < (1 << 20)) {
                char *buf = malloc((size_t)sz + 1);
                if (buf && fread(buf, 1, (size_t)sz, f) == (size_t)sz) {
                    buf[sz] = 0;
                    fclose(f);
                    g_essl_hits++;
                    return buf;
                }
                free(buf);
            }
            fclose(f);
        }
    }

    char *r = w64_glsl_to_essl(src, eff_type, 310);
    if (!r) {
        w64_log("[gl-es] shader %u (type %#x) not translated; source follows\n%s", shader, type, src);
        return NULL;
    }
    g_essl_misses++;
    if (g_shcache_on) {
        char tmp[1220], dst[1200];
        snprintf(dst, sizeof dst, "%s/essl_%s_%x_%.32s.glsl", g_shcache_dir, etag, (unsigned)eff_type, key);
        snprintf(tmp, sizeof tmp, "%s.tmp", dst);
        FILE *f = fopen(tmp, "wb");
        if (f) {
            fwrite(r, 1, strlen(r), f);
            fclose(f);
            rename(tmp, dst);
        }
    }
    static int dump_init = 0;
    static const char *dump_dir = NULL;
    if (!dump_init) { dump_dir = getenv("W64_SHADER_DUMP"); dump_init = 1; }
    if (dump_dir) {
        static int n;
        char fn[1024];
        snprintf(fn, sizeof fn, "%s/es_%03d_%u.glsl", dump_dir, n++, shader);
        FILE *f = fopen(fn, "w"); if (f) { fputs(r, f); fclose(f); }
    }
    return r;
}

typedef struct {
    uint32_t magic;
    uint32_t format;
    uint32_t length;
    uint32_t reserved;
} prog_bin_hdr_t;
#define PROG_BIN_MAGIC 0x4250574Du /* "MWPB" */

static void es_glLinkProgram(CPU *c)
{
    if (!w64_gles) DESKTOP("glLinkProgram");
    w64_glstate_forget();
    HOST(lp, "glLinkProgram", void (*)(uint32_t));
    uint32_t prog = AU(0);
    unif_cache_invalidate(prog);
    shcache_init_once();

    if (!g_shcache_on || !g_progbin_ok || prog >= MAX_PR || g_pr_sh_n[prog] == 0) {
        if (lp) lp(prog);
        RETV();
    }

    /* Build deterministic cache key from driver fingerprint + sorted attached shader (type, sha256) */
    uint32_t shs[MAX_PR_SH];
    int n = g_pr_sh_n[prog];
    int valid = 1;
    for (int i = 0; i < n; i++) {
        shs[i] = g_pr_sh[prog][i];
        if (shs[i] >= MAX_SH || !g_sh_hash[shs[i]][0]) valid = 0;
    }
    if (!valid) { if (lp) lp(prog); RETV(); }
    for (int i = 0; i < n; i++)
        for (int j = i + 1; j < n; j++)
            if (g_sh_type[shs[j]] < g_sh_type[shs[i]]) { uint32_t t = shs[i]; shs[i] = shs[j]; shs[j] = t; }

    char key_in[512];
    size_t off = (size_t)snprintf(key_in, sizeof key_in, "%s", g_drv_key);
    for (int i = 0; i < n && off + 80 < sizeof key_in; i++)
        off += (size_t)snprintf(key_in + off, sizeof key_in - off, "|%x:%s", (unsigned)g_sh_type[shs[i]], g_sh_hash[shs[i]]);
    char pkey[65];
    mew_sha256_hex((const uint8_t *)key_in, off, pkey);

    char bin_path[1200];
    snprintf(bin_path, sizeof bin_path, "%s/prog_%.32s.bin", g_shcache_dir, pkey);

    HOST(gpiv, "glGetProgramiv", void (*)(uint32_t, uint32_t, int32_t *));
    HOST(pparm, "glProgramParameteri", void (*)(uint32_t, uint32_t, int32_t));
    static void (*p_progbin)(uint32_t, uint32_t, const void *, int32_t);
    static void (*p_getbin)(uint32_t, int32_t, int32_t *, uint32_t *, void *);
    if (!p_progbin) {
        p_progbin = (void (*)(uint32_t, uint32_t, const void *, int32_t))gl_host_proc("glProgramBinary");
        if (!p_progbin) p_progbin = (void (*)(uint32_t, uint32_t, const void *, int32_t))gl_host_proc("glProgramBinaryOES");
    }
    if (!p_getbin) {
        p_getbin = (void (*)(uint32_t, int32_t, int32_t *, uint32_t *, void *))gl_host_proc("glGetProgramBinary");
        if (!p_getbin) p_getbin = (void (*)(uint32_t, int32_t, int32_t *, uint32_t *, void *))gl_host_proc("glGetProgramBinaryOES");
    }

    /* 1. Try loading cached GPU program binary */
    FILE *f = fopen(bin_path, "rb");
    if (f && p_progbin && gpiv) {
        prog_bin_hdr_t hdr;
        if (fread(&hdr, sizeof hdr, 1, f) == 1 && hdr.magic == PROG_BIN_MAGIC &&
            hdr.length > 0 && hdr.length < (16u << 20)) {
            void *blob = malloc(hdr.length);
            if (blob && fread(blob, 1, hdr.length, f) == hdr.length) {
                fclose(f); f = NULL;
                p_progbin(prog, hdr.format, blob, (int32_t)hdr.length);
                free(blob);
                int32_t linked = 0;
                gpiv(prog, 0x8B82 /* GL_LINK_STATUS */, &linked);
                if (linked) {
                    g_bin_hits++;
                    if (g_bin_hits == 1 || (g_bin_hits % 25) == 0)
                        w64_log("[gl-es] shader cache stats: prog_bin hits=%u misses=%u | essl hits=%u misses=%u",
                                g_bin_hits, g_bin_misses, g_essl_hits, g_essl_misses);
                    RETV();
                }
            } else {
                free(blob);
            }
        }
        if (f) fclose(f);
    }

    /* 2. Cache miss (or driver rejected stale binary): link normally and save binary */
    if (pparm) pparm(prog, 0x8257 /* GL_PROGRAM_BINARY_RETRIEVABLE_HINT */, 1);
    if (lp) lp(prog);
    g_bin_misses++;

    if (gpiv && p_getbin) {
        int32_t linked = 0, blen = 0;
        gpiv(prog, 0x8B82 /* GL_LINK_STATUS */, &linked);
        if (linked) gpiv(prog, 0x8741 /* GL_PROGRAM_BINARY_LENGTH */, &blen);
        if (linked && blen > 0 && blen < (16 << 20)) {
            void *blob = malloc((size_t)blen);
            if (blob) {
                int32_t out_len = 0;
                uint32_t out_fmt = 0;
                p_getbin(prog, blen, &out_len, &out_fmt, blob);
                if (out_len > 0 && out_len <= blen) {
                    char tmp[1220];
                    snprintf(tmp, sizeof tmp, "%s.tmp", bin_path);
                    FILE *wf = fopen(tmp, "wb");
                    if (wf) {
                        prog_bin_hdr_t hdr = { PROG_BIN_MAGIC, out_fmt, (uint32_t)out_len, 0 };
                        fwrite(&hdr, sizeof hdr, 1, wf);
                        fwrite(blob, 1, (size_t)out_len, wf);
                        fclose(wf);
                        rename(tmp, bin_path);
                    }
                }
                free(blob);
            }
        }
    }
    RETV();
}

/* ---------------------------------------------------------------- no-ops and float variants */
static void es_glPolygonMode(CPU *c) { if (!w64_gles) DESKTOP("glPolygonMode"); RETV(); }
static void es_glPointSize(CPU *c) { if (!w64_gles) DESKTOP("glPointSize"); RETV(); }
static void es_glBindFragDataLocation(CPU *c) { if (!w64_gles) DESKTOP("glBindFragDataLocation"); RETV(); }
static void es_glClearDepth(CPU *c)
{
    if (!w64_gles) DESKTOP("glClearDepth");
    HOST(p, "glClearDepthf", void (*)(float));
    p((float)AD(0));
    RETV();
}
static void es_glDepthRange(CPU *c)
{
    if (!w64_gles) DESKTOP("glDepthRange");
    HOST(p, "glDepthRangef", void (*)(float, float));
    p((float)AD(0), (float)AD(1));
    RETV();
}
static void es_glDrawBuffer(CPU *c)
{
    if (!w64_gles) DESKTOP("glDrawBuffer");
    HOST(p, "glDrawBuffers", void (*)(int32_t, const uint32_t *));
    uint32_t m = AU(0);
    if (m == 0x0404 /* GL_FRONT */ || m == 0x0408 /* FRONT_AND_BACK */) m = 0x0405;   /* GL_BACK */
    p(1, &m);
    RETV();
}
static void es_glMapBuffer(CPU *c)
{
    if (!w64_gles) DESKTOP("glMapBuffer");
    HOST(sz, "glGetBufferParameteri64v", void (*)(uint32_t, uint32_t, int64_t *));
    HOST(mr, "glMapBufferRange", void *(*)(uint32_t, intptr_t, intptr_t, uint32_t));
    uint32_t t = AU(0), acc = AU(1);
    int64_t n = 0;
    sz(t, 0x8764 /* GL_BUFFER_SIZE */, &n);
    uint32_t bits = acc == 0x88B8 ? 0x1 : acc == 0x88B9 ? 0x2 : 0x3;   /* READ_ONLY / WRITE_ONLY / READ_WRITE */
    RET((uintptr_t)mr(t, 0, (intptr_t)n, bits));
}
static int es_cap_ok(uint32_t cap)
{
    switch (cap) {
    case 0x8642: /* PROGRAM_POINT_SIZE */ case 0x8DB9: /* FRAMEBUFFER_SRGB */ case 0x0B20: /* LINE_SMOOTH */
    case 0x0B41: /* POLYGON_SMOOTH */ case 0x809D: /* MULTISAMPLE */ case 0x884F: /* TEXTURE_CUBE_MAP_SEAMLESS */
    case 0x864F: /* DEPTH_CLAMP */ case 0x8861: /* POINT_SPRITE */ case 0x0B10: /* POINT_SMOOTH */
    case 0x2A02: /* POLYGON_OFFSET_LINE */ case 0x2A01: /* POLYGON_OFFSET_POINT */ case 0x0BF2: /* COLOR_LOGIC_OP */
        return 0;
    }
    return 1;
}
static uint32_t es_cap(uint32_t cap) { return cap == 0x8F9D /* PRIMITIVE_RESTART */ ? 0x8D69 : cap; }
int w64_glstate_cap(uint32_t cap, uint32_t on);              /* gl_state.c: the driver already has it so */
static void es_glEnable(CPU *c)
{
    if (!w64_gles) DESKTOP("glEnable");
    HOST(p, "glEnable", void (*)(uint32_t));
    if (es_cap_ok(AU(0)) && !w64_glstate_cap(AU(0), 1)) p(es_cap(AU(0)));
    RETV();
}
static void es_glDisable(CPU *c)
{
    if (!w64_gles) DESKTOP("glDisable");
    HOST(p, "glDisable", void (*)(uint32_t));
    if (es_cap_ok(AU(0)) && !w64_glstate_cap(AU(0), 0)) p(es_cap(AU(0)));
    RETV();
}

/* ---------------------------------------------------------------- S3TC (self-tested via gl_s3tc.c) */
/* The game compresses its texture atlases to DXT5 itself and creates them the desktop way:
 * glTexImage3D with a compressed internal format and no data, then glCompressedTexSubImage3D.
 * Where the driver passes the startup render self-test (gl_s3tc.c, working around Adreno 740/750
 * array sub-upload quirks), the storage is made with glCompressedTexImage* and blocks go directly
 * to the GPU (~190 MB VRAM saved). Elsewhere, or with W64_NO_S3TC=1, blocks decode to RGBA8. */
#include "gl_s3tc.h"
static int g_s3tc = -1;
static int has_s3tc(void)
{
    if (g_s3tc >= 0) return g_s3tc;
    const char *why = "W64_NO_S3TC";
    const char *no = getenv("W64_NO_S3TC");
    int force_off = no && *no && strcmp(no, "0") != 0;
    g_s3tc = force_off ? 0 : gl_s3tc_works(&why);
    if (g_s3tc) w64_log("[gl-es] DXT textures go to the GPU as they are, %s", why);
    else w64_log("[gl-es] DXT textures decoded to RGBA8: %s", why);
    return g_s3tc;
}
static int is_dxt(uint32_t f) { return (f >= 0x83F0 && f <= 0x83F3) || (f >= 0x8C4C && f <= 0x8C4F); }
static int dxt_bytes(uint32_t f) { return (f == 0x83F0 || f == 0x83F1 || f == 0x8C4C || f == 0x8C4D) ? 8 : 16; }
static uint32_t pbo_bound(void)
{
    HOST(gi, "glGetIntegerv", void (*)(uint32_t, int32_t *));
    int32_t b = 0;
    gi(0x88EF /* GL_PIXEL_UNPACK_BUFFER_BINDING */, &b);
    return (uint32_t)b;
}
/* Source bytes of an upload: client memory, or mapped from the bound unpack buffer. Returns a
 * pointer valid until unmap_src(). */
static const uint8_t *map_src(const void *data, size_t n, uint32_t *pbo)
{
    *pbo = pbo_bound();
    if (!*pbo) return data;
    HOST(mr, "glMapBufferRange", void *(*)(uint32_t, intptr_t, intptr_t, uint32_t));
    return mr(0x88EC /* GL_PIXEL_UNPACK_BUFFER */, (intptr_t)(uintptr_t)data, (intptr_t)n, 0x1 /* MAP_READ */);
}
static void unmap_src(uint32_t pbo)
{
    if (!pbo) return;
    HOST(um, "glUnmapBuffer", uint8_t (*)(uint32_t));
    HOST(bb, "glBindBuffer", void (*)(uint32_t, uint32_t));
    um(0x88EC);
    bb(0x88EC, 0);
}
static void rebind_pbo(uint32_t pbo)
{
    if (!pbo) return;
    HOST(bb, "glBindBuffer", void (*)(uint32_t, uint32_t));
    bb(0x88EC, pbo);
}

/* Reusable per-thread scratch buffers for CPU DXT decode and BGRA swizzle (zero per-upload malloc/free churn). */
static __thread uint8_t *t_dxt_out, *t_dxt_tmp;
static __thread size_t t_dxt_out_cap, t_dxt_tmp_cap;
static uint8_t *scratch_ensure(uint8_t **buf, size_t *cap, size_t need)
{
    if (need > *cap) {
        size_t next = need < 65536 ? 65536 : need;
        uint8_t *p = realloc(*buf, next);
        if (!p) return NULL;
        *buf = p;
        *cap = next;
    }
    return *buf;
}
/* decode w x h (x d) of DXT blocks into a tightly packed RGBA8 scratch buffer (valid until next call) */
static uint8_t *dxt_decode_scratch(uint32_t fmt, const uint8_t *src, int w, int h, int d)
{
    int depth = d > 0 ? d : 1;
    int bw = (w + 3) / 4, bh = (h + 3) / 4, pw = bw * 4, ph = bh * 4, bs = dxt_bytes(fmt);
    size_t out_sz = (size_t)w * (size_t)h * 4 * (size_t)depth;
    uint8_t *out = scratch_ensure(&t_dxt_out, &t_dxt_out_cap, out_sz);
    if (!out) return NULL;
    /* Fast zero-copy path: dimensions are multiples of 4 (99%+ of atlases) -> decode straight into out! */
    if (w == pw && h == ph) {
        int pitch = w * 4;
        for (int z = 0; z < depth; z++) {
            uint8_t *slice = out + (size_t)z * (size_t)w * (size_t)h * 4;
            for (int by = 0; by < bh; by++) {
                const uint8_t *row_b = src + ((size_t)z * (size_t)bw * (size_t)bh + (size_t)by * (size_t)bw) * (size_t)bs;
                uint8_t *row_dst = slice + (size_t)by * 4 * (size_t)pitch;
                for (int bx = 0; bx < bw; bx++) {
                    const uint8_t *b = row_b + (size_t)bx * (size_t)bs;
                    uint8_t *dst = row_dst + (size_t)bx * 16;
                    if (bs == 8) bcdec_bc1(b, dst, pitch);
                    else if (fmt == 0x83F2 || fmt == 0x8C4E) bcdec_bc2(b, dst, pitch);
                    else bcdec_bc3(b, dst, pitch);
                }
            }
        }
        return out;
    }
    uint8_t *tmp = scratch_ensure(&t_dxt_tmp, &t_dxt_tmp_cap, (size_t)pw * (size_t)ph * 4);
    if (!tmp) return NULL;
    for (int z = 0; z < depth; z++) {
        for (int by = 0; by < bh; by++)
            for (int bx = 0; bx < bw; bx++) {
                const uint8_t *b = src + ((size_t)z * (size_t)bw * (size_t)bh + (size_t)by * (size_t)bw + (size_t)bx) * (size_t)bs;
                uint8_t *dst = tmp + ((size_t)by * 4 * (size_t)pw + (size_t)bx * 4) * 4;
                if (bs == 8) bcdec_bc1(b, dst, pw * 4);
                else if (fmt == 0x83F2 || fmt == 0x8C4E) bcdec_bc2(b, dst, pw * 4);
                else bcdec_bc3(b, dst, pw * 4);
            }
        for (int y = 0; y < h; y++)
            memcpy(out + ((size_t)z * (size_t)h + (size_t)y) * (size_t)w * 4, tmp + (size_t)y * (size_t)pw * 4, (size_t)w * 4);
    }
    return out;
}
static void es_glCompressedTexSubImage3D(CPU *c)
{
    if (!w64_gles || !is_dxt(AU(8))) DESKTOP("glCompressedTexSubImage3D");
    if (has_s3tc()) { gl_s3tc_upload(AU(0), AI(1), AI(2), AI(3), AI(4), AI(5), AI(6), AI(7), AU(8), AI(9), AP(10)); RETV(); }
    HOST(p, "glTexSubImage3D", void (*)(uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t, uint32_t, uint32_t, const void *));
    uint32_t tgt = AU(0), fmt = AU(8);
    int32_t lvl = AI(1), x = AI(2), y = AI(3), z = AI(4), w = AI(5), h = AI(6), d = AI(7), size = AI(9);
    uint32_t pbo;
    const uint8_t *src = map_src(AP(10), (size_t)size, &pbo);
    if (!src) { w64_log("[gl-es] compressed upload: cannot read source"); rebind_pbo(pbo); RETV(); }
    uint8_t *rgba = dxt_decode_scratch(fmt, src, w, h, d);
    unmap_src(pbo);
    if (rgba) p(tgt, lvl, x, y, z, w, h, d, 0x1908, 0x1401, rgba);
    rebind_pbo(pbo);
    RETV();
}
static void es_glCompressedTexSubImage2D(CPU *c)
{
    uint32_t tgt = AU(0), fmt = AU(6);
    if (!w64_gles || has_s3tc() || !is_dxt(fmt)) DESKTOP("glCompressedTexSubImage2D");
    HOST(p, "glTexSubImage2D", void (*)(uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, uint32_t, uint32_t, const void *));
    int32_t lvl = AI(1), x = AI(2), y = AI(3), w = AI(4), h = AI(5), size = AI(7);
    uint32_t pbo;
    const uint8_t *src = map_src(AP(8), (size_t)size, &pbo);
    if (!src) { rebind_pbo(pbo); RETV(); }
    uint8_t *rgba = dxt_decode_scratch(fmt, src, w, h, 1);
    unmap_src(pbo);
    if (rgba) p(tgt, lvl, x, y, w, h, 0x1908, 0x1401, rgba);
    rebind_pbo(pbo);
    RETV();
}
static void es_glCompressedTexImage2D(CPU *c)
{
    uint32_t tgt = AU(0), fmt = AU(2);
    if (!w64_gles || has_s3tc() || !is_dxt(fmt)) DESKTOP("glCompressedTexImage2D");
    HOST(p, "glTexImage2D", void (*)(uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, uint32_t, uint32_t, const void *));
    int32_t lvl = AI(1), w = AI(3), h = AI(4), size = AI(6);
    uint32_t pbo = 0;
    const uint8_t *src = AP(7) || pbo_bound() ? map_src(AP(7), (size_t)size, &pbo) : NULL;
    uint8_t *rgba = src ? dxt_decode_scratch(fmt, src, w, h, 1) : NULL;
    if (src) unmap_src(pbo);
    p(tgt, lvl, 0x8058, w, h, 0, 0x1908, 0x1401, rgba);
    if (src) rebind_pbo(pbo);
    RETV();
}
static void es_glCompressedTexImage3D(CPU *c)
{
    if (!w64_gles || has_s3tc() || !is_dxt(AU(2))) DESKTOP("glCompressedTexImage3D");
    HOST(p, "glTexImage3D", void (*)(uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t, uint32_t, uint32_t, const void *));
    uint32_t tgt = AU(0), fmt = AU(2);
    int32_t lvl = AI(1), w = AI(3), h = AI(4), d = AI(5), size = AI(7);
    uint32_t pbo = 0;
    const uint8_t *src = AP(8) || pbo_bound() ? map_src(AP(8), (size_t)size, &pbo) : NULL;
    uint8_t *rgba = src ? dxt_decode_scratch(fmt, src, w, h, d) : NULL;
    if (src) unmap_src(pbo);
    p(tgt, lvl, 0x8058, w, h, d, 0, 0x1908, 0x1401, rgba);
    if (src) rebind_pbo(pbo);
    RETV();
}
static void es_glTexStorage3D(CPU *c)
{
    if (!w64_gles || has_s3tc() || !is_dxt(AU(2))) DESKTOP("glTexStorage3D");
    HOST(p, "glTexStorage3D", void (*)(uint32_t, int32_t, uint32_t, int32_t, int32_t, int32_t));
    w64_log("[gl-es] glTexStorage3D DXT %#x %dx%dx%d -> RGBA8", AU(2), AI(3), AI(4), AI(5));
    p(AU(0), AI(1), 0x8058, AI(3), AI(4), AI(5));
    RETV();
}
static void es_glTexStorage2D(CPU *c)
{
    if (!w64_gles || has_s3tc() || !is_dxt(AU(2))) DESKTOP("glTexStorage2D");
    HOST(p, "glTexStorage2D", void (*)(uint32_t, int32_t, uint32_t, int32_t, int32_t));
    p(AU(0), AI(1), 0x8058, AI(3), AI(4));
    RETV();
}

/* ---------------------------------------------------------------- ES float/FBO caps */
static int g_caps_done, g_cbuf_float, g_cbuf_half, g_float_lin;
static int g_msaa_seen;
static uint32_t g_draw_fb, g_read_fb;
static int g_draw_fb_known, g_read_fb_known;

static void init_es_caps(void)
{
    if (g_caps_done) return;
    HOST(gi, "glGetIntegerv", void (*)(uint32_t, int32_t *));
    HOST(gs, "glGetStringi", const char *(*)(uint32_t, uint32_t));
    int32_t n = 0;
    gi(0x821D /* GL_NUM_EXTENSIONS */, &n);
    for (int32_t i = 0; i < n; i++) {
        const char *e = gs(0x1F03, (uint32_t)i);
        if (!e) continue;
        if (!strcmp(e, "GL_EXT_color_buffer_float")) g_cbuf_float = 1;
        else if (!strcmp(e, "GL_EXT_color_buffer_half_float")) g_cbuf_half = 1;
        else if (!strcmp(e, "GL_OES_texture_float_linear")) g_float_lin = 1;
    }
    g_caps_done = 1;
    w64_log("[gl-es] caps: cbuf_float=%d cbuf_half=%d float_linear=%d", g_cbuf_float, g_cbuf_half, g_float_lin);
}

static void es_glBindFramebuffer(CPU *c)
{
    if (!w64_gles) DESKTOP("glBindFramebuffer");
    HOST(p, "glBindFramebuffer", void (*)(uint32_t, uint32_t));
    uint32_t tgt = AU(0), fb = AU(1);
    if (es_bind_cache_on()) {
        if (tgt == 0x8D40 /* GL_FRAMEBUFFER */) {
            if (g_draw_fb_known && g_read_fb_known && g_draw_fb == fb && g_read_fb == fb) RETV();
            g_draw_fb = fb; g_read_fb = fb; g_draw_fb_known = 1; g_read_fb_known = 1;
        } else if (tgt == 0x8CA9 /* GL_DRAW_FRAMEBUFFER */) {
            if (g_draw_fb_known && g_draw_fb == fb) RETV();
            g_draw_fb = fb; g_draw_fb_known = 1;
        } else if (tgt == 0x8CA8 /* GL_READ_FRAMEBUFFER */) {
            if (g_read_fb_known && g_read_fb == fb) RETV();
            g_read_fb = fb; g_read_fb_known = 1;
        }
    } else {
        if (tgt == 0x8D40) { g_draw_fb = fb; g_read_fb = fb; }
        else if (tgt == 0x8CA9) g_draw_fb = fb;
        else if (tgt == 0x8CA8) g_read_fb = fb;
    }
    p(tgt, fb);
    RETV();
}

static void es_glDeleteFramebuffers(CPU *c)
{
    if (!w64_gles) DESKTOP("glDeleteFramebuffers");
    int32_t n = (int32_t)A(0);
    const uint32_t *fbs = (const uint32_t *)(uintptr_t)A(1);
    if (n > 0 && fbs) {
        for (int32_t i = 0; i < n; i++) {
            uint32_t fb = fbs[i];
            if (!fb) continue;
            if (g_draw_fb == fb) { g_draw_fb = 0; g_draw_fb_known = 0; }
            if (g_read_fb == fb) { g_read_fb = 0; g_read_fb_known = 0; }
        }
    }
    HOST(p, "glDeleteFramebuffers", void (*)(int32_t, const uint32_t *));
    if (p) p(n, fbs);
    RETV();
}

/* On tiled mobile GPUs (Adreno/Mali), discarding default-framebuffer depth+stencil right before
 * eglSwapBuffers avoids resolving ~500 MB/s of dead GMEM tiles out to LPDDR5 every second. */
void w64_gles_discard_default_ds(void)
{
    if (!w64_gles || g_draw_fb != 0) return;
    static int on = -1;
    static void (*p_inv)(uint32_t, int32_t, const uint32_t *);
    if (on < 0) {
        const char *v = getenv("W64_DISCARD");
        p_inv = (void (*)(uint32_t, int32_t, const uint32_t *))gl_host_proc("glInvalidateFramebuffer");
        on = (p_inv != NULL) && !(v && *v == '0');
    }
    if (!on) return;
    static const uint32_t att[2] = { 0x1801u /* GL_DEPTH */, 0x1802u /* GL_STENCIL */ };
    p_inv(0x8D40u /* GL_FRAMEBUFFER */, 2, att);
}

/* Direct-mapped uniform location cache and glUniform1i value cache (invalidated on glLinkProgram / glDeleteProgram). */
#define UNIF_CACHE_SZ 256
typedef struct {
    uint32_t prog;
    int32_t  loc;
    char     name[64];
} unif_ent_t;
static unif_ent_t g_unif_cache[UNIF_CACHE_SZ];

#define U1I_CACHE_SZ 256
typedef struct {
    uint32_t prog;
    int32_t  loc;
    int32_t  val;
} u1i_ent_t;
static u1i_ent_t g_u1i_cache[U1I_CACHE_SZ];

uint32_t w64_glstate_cur_prog(void);
static int es_bind_cache_on(void);

static void unif_cache_invalidate(uint32_t prog)
{
    for (int i = 0; i < UNIF_CACHE_SZ; i++)
        if (prog == 0 || g_unif_cache[i].prog == prog) g_unif_cache[i].prog = 0;
    for (int i = 0; i < U1I_CACHE_SZ; i++)
        if (prog == 0 || g_u1i_cache[i].prog == prog) g_u1i_cache[i].prog = 0;
}

static uint32_t unif_hash(uint32_t prog, const char *s)
{
    uint32_t h = 2166136261u ^ prog;
    h *= 16777619u;
    for (; *s; s++) { h ^= (uint8_t)*s; h *= 16777619u; }
    return h;
}

static uint32_t u1i_hash(uint32_t prog, int32_t loc)
{
    uint32_t h = (prog * 2654435761u) ^ ((uint32_t)loc * 2246822519u);
    return (h ^ (h >> 16)) & (U1I_CACHE_SZ - 1u);
}

/* SPIRV-Cross renames `uniform sampler2D noise` -> `_noise` in 6 shaders (including Caves godrays
 * and global noise_and_vignette) to avoid colliding with legacy GLSL/local `noise`. */
static void es_glGetUniformLocation(CPU *c)
{
    if (!w64_gles) DESKTOP("glGetUniformLocation");
    HOST(p, "glGetUniformLocation", int32_t (*)(uint32_t, const char *));
    uint32_t prog = AU(0);
    const char *name = AS(1);
    if (prog && name && name[0]) {
        size_t nlen = strlen(name);
        if (nlen < sizeof g_unif_cache[0].name) {
            uint32_t idx = unif_hash(prog, name) & (UNIF_CACHE_SZ - 1);
            unif_ent_t *e = &g_unif_cache[idx];
            if (e->prog == prog && !strcmp(e->name, name)) RET((uint32_t)e->loc);
            int32_t loc = p(prog, name);
            if (loc < 0 && !strcmp(name, "noise")) loc = p(prog, "_noise");
            e->prog = prog;
            e->loc = loc;
            memcpy(e->name, name, nlen + 1);
            RET((uint32_t)loc);
        }
    }
    int32_t loc = p(prog, name);
    if (loc < 0 && name && !strcmp(name, "noise")) loc = p(prog, "_noise");
    RET((uint32_t)loc);
}

/* The game does not ask for `noise` by name: it enumerates uniforms via glGetActiveUniform and keeps what it knows.
 * `_noise` is unrecognized, so the sampler stayed on unit 0 and light rays rendered striped with whatever texture was there. */
static void es_glGetActiveUniform(CPU *c)
{
    if (!w64_gles) DESKTOP("glGetActiveUniform");
    HOST(p, "glGetActiveUniform", void (*)(uint32_t, uint32_t, int32_t, int32_t *, int32_t *, uint32_t *, char *));
    int32_t *len = (int32_t *)(uintptr_t)A(3);
    char *name = (char *)(uintptr_t)A(6);
    p(AU(0), AU(1), AI(2), len, (int32_t *)(uintptr_t)A(4), (uint32_t *)(uintptr_t)A(5), name);
    if (name && AI(2) >= 7 && !strcmp(name, "_noise")) {
        memcpy(name, "noise", 6);
        if (len) *len = 5;
    }
    RETV();
}

/* Deduplicate redundant glUniform1i(sampler, unit) calls on the currently bound program. */
static void es_glUniform1i(CPU *c)
{
    if (!w64_gles) DESKTOP("glUniform1i");
    int32_t loc = AI(0), val = AI(1);
    uint32_t prog = es_bind_cache_on() ? w64_glstate_cur_prog() : 0;
    if (prog && loc >= 0) {
        u1i_ent_t *e = &g_u1i_cache[u1i_hash(prog, loc)];
        if (e->prog == prog && e->loc == loc && e->val == val) RETV();
        e->prog = prog;
        e->loc = loc;
        e->val = val;
    }
    HOST(p, "glUniform1i", void (*)(int32_t, int32_t));
    if (p) p(loc, val);
    RETV();
}

static void es_glUniform1iv(CPU *c)
{
    if (!w64_gles) DESKTOP("glUniform1iv");
    int32_t loc = AI(0), cnt = AI(1);
    const int32_t *v = (const int32_t *)AP(2);
    uint32_t prog = es_bind_cache_on() ? w64_glstate_cur_prog() : 0;
    if (prog && loc >= 0 && cnt > 0) {
        if (cnt == 1 && v) {
            u1i_ent_t *e = &g_u1i_cache[u1i_hash(prog, loc)];
            if (e->prog == prog && e->loc == loc && e->val == v[0]) RETV();
            e->prog = prog;
            e->loc = loc;
            e->val = v[0];
        } else {
            for (int32_t i = 0; i < cnt && i < 32; i++) {
                u1i_ent_t *e = &g_u1i_cache[u1i_hash(prog, loc + i)];
                if (e->prog == prog && e->loc == loc + i) e->prog = 0;
            }
        }
    }
    HOST(p, "glUniform1iv", void (*)(int32_t, int32_t, const int32_t *));
    if (p) p(loc, cnt, v);
    RETV();
}

static uint32_t es_rb_fmt(uint32_t ifmt)
{
    init_es_caps();
    if (ifmt == 0x881A /* RGBA16F */ && !g_cbuf_float && !g_cbuf_half) return 0x8058;
    if (ifmt == 0x8814 /* RGBA32F */ && !g_cbuf_float) return g_cbuf_half ? 0x881A : 0x8058;
    if (ifmt == 0x881B /* RGB16F */) return (g_cbuf_float || g_cbuf_half) ? 0x881A : 0x8058;
    if (ifmt == 0x8815 /* RGB32F */) return g_cbuf_float ? 0x8814 : (g_cbuf_half ? 0x881A : 0x8058);
    return ifmt;
}

static void es_glRenderbufferStorage(CPU *c)
{
    if (!w64_gles) DESKTOP("glRenderbufferStorage");
    HOST(p, "glRenderbufferStorage", void (*)(uint32_t, uint32_t, int32_t, int32_t));
    p(AU(0), es_rb_fmt(AU(1)), AI(2), AI(3));
    RETV();
}

static void es_glRenderbufferStorageMultisample(CPU *c)
{
    if (!w64_gles) DESKTOP("glRenderbufferStorageMultisample");
    HOST(p, "glRenderbufferStorageMultisample", void (*)(uint32_t, int32_t, uint32_t, int32_t, int32_t));
    HOST(gi, "glGetInternalformativ", void (*)(uint32_t, uint32_t, uint32_t, int32_t, int32_t *));
    int32_t samples = AI(1);
    uint32_t ifmt = es_rb_fmt(AU(2));
    if (samples > 0) {
        g_msaa_seen = 1;
        if (gi) {
            int32_t max_s = 0;
            gi(0x8D41 /* GL_RENDERBUFFER */, ifmt, 0x80A9 /* GL_SAMPLES */, 1, &max_s);
            if (samples > max_s) samples = max_s;
        }
    }
    p(AU(0), samples, ifmt, AI(3), AI(4));
    RETV();
}

/* ---------------------------------------------------------------- blits */
/* ES rejects depth/stencil bits in a blit whose buffers differ in format (the window surface
 * usually has none) where desktop GL ignores them; log the rest once. */
static void es_glBlitFramebuffer(CPU *c)
{
    if (!w64_gles) DESKTOP("glBlitFramebuffer");
    HOST(p, "glBlitFramebuffer", void (*)(int32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t, uint32_t, uint32_t));
    uint32_t mask = AU(8), filter = AU(9);
    int32_t drawfb = (int32_t)g_draw_fb, readfb = (int32_t)g_read_fb;
    if (drawfb == 0 || readfb == 0) mask &= 0x4000;          /* default framebuffer: colour only */
    if (filter == 0x2601 && (mask & 0x500)) filter = 0x2600; /* LINEAR not allowed for depth/stencil */
    /* Fast path: when MSAA is off (standard on Android) or rects match, avoid glGetError() stalls */
    int need_check = g_msaa_seen && readfb != 0 && mask == 0x4000 &&
                     (AI(0) != AI(4) || AI(1) != AI(5) || AI(2) != AI(6) || AI(3) != AI(7));
    if (!need_check) {
        p(AI(0), AI(1), AI(2), AI(3), AI(4), AI(5), AI(6), AI(7), mask, filter);
        RETV();
    }
    HOST(ge, "glGetError", uint32_t (*)(void));
    ge();
    p(AI(0), AI(1), AI(2), AI(3), AI(4), AI(5), AI(6), AI(7), mask, filter);
    uint32_t e = ge();
    if (e == 0x502 && mask == 0x4000) {
        /* multisampled source: ES resolves only between identical rectangles. Resolve into a
         * single-sample colour buffer first, then copy with offset/scale from there. */
        HOST(gf, "glGenFramebuffers", void (*)(int32_t, uint32_t *));
        HOST(gr, "glGenRenderbuffers", void (*)(int32_t, uint32_t *));
        HOST(br, "glBindRenderbuffer", void (*)(uint32_t, uint32_t));
        HOST(rs, "glRenderbufferStorage", void (*)(uint32_t, uint32_t, int32_t, int32_t));
        HOST(bf, "glBindFramebuffer", void (*)(uint32_t, uint32_t));
        HOST(fr, "glFramebufferRenderbuffer", void (*)(uint32_t, uint32_t, uint32_t, uint32_t));
        static uint32_t tfb, trb;
        static int32_t tw, th;
        int32_t x1 = AI(0) > AI(2) ? AI(0) : AI(2), y1 = AI(1) > AI(3) ? AI(1) : AI(3);
        if (!tfb) { gf(1, &tfb); gr(1, &trb); }
        if (x1 > tw || y1 > th) {
            tw = x1 > tw ? x1 : tw; th = y1 > th ? y1 : th;
            br(0x8D41, trb);
            rs(0x8D41, 0x8058 /* RGBA8 */, tw, th);
            bf(0x8CA9, tfb);
            fr(0x8CA9, 0x8CE0, 0x8D41, trb);
        }
        bf(0x8CA9 /* DRAW_FRAMEBUFFER */, tfb);
        p(AI(0), AI(1), AI(2), AI(3), AI(0), AI(1), AI(2), AI(3), 0x4000, 0x2600);
        bf(0x8CA8 /* READ_FRAMEBUFFER */, tfb);
        bf(0x8CA9, (uint32_t)drawfb);
        p(AI(0), AI(1), AI(2), AI(3), AI(4), AI(5), AI(6), AI(7), 0x4000, filter);
        bf(0x8CA8, (uint32_t)readfb);
        e = ge();
    }
    static int logged;
    if (e && logged++ < 5)
        w64_log("[gl-es] glBlitFramebuffer read %d draw %d src %d,%d-%d,%d dst %d,%d-%d,%d mask %#x filter %#x -> %#x",
                readfb, drawfb, AI(0), AI(1), AI(2), AI(3), AI(4), AI(5), AI(6), AI(7), mask, filter, e);
    RETV();
}

/* ---------------------------------------------------------------- textures */
static void swap_rb(uint8_t *p, size_t npx) { for (size_t i = 0; i < npx; i++) { uint8_t t = p[4 * i]; p[4 * i] = p[4 * i + 2]; p[4 * i + 2] = t; } }
static uint8_t *swizzle_bgra_scratch(const void *data, size_t npx)
{
    uint8_t *t = scratch_ensure(&t_dxt_tmp, &t_dxt_tmp_cap, npx * 4);
    if (!t) return NULL;
    memcpy(t, data, npx * 4);
    swap_rb(t, npx);
    return t;
}

/* internalformat/format/type -> ES-valid; returns 1 if BGRA data must be swizzled */
static int es_tex_fix(uint32_t tgt, int32_t *ifmt, uint32_t *fmt, uint32_t *type, int has_data)
{
    (void)tgt;
    int sw = 0;
    init_es_caps();
    if (is_dxt((uint32_t)*ifmt)) { *ifmt = 0x8058; *fmt = 0x1908; *type = 0x1401; }
    if (*fmt == 0x80E1 /* BGRA */) { *fmt = 0x1908; sw = 1; }
    if (*type == 0x8367 /* UNSIGNED_INT_8_8_8_8_REV */) *type = 0x1401;
    switch (*ifmt) {
    case 0x1903: /* RED */ *ifmt = *type == 0x1406 ? 0x822E /* R32F */ : 0x8229; /* R8 */ break;
    case 0x8227: /* RG */ *ifmt = *type == 0x1406 ? 0x8230 : 0x822B; break;
    case 0x1907: /* RGB */ if (*type == 0x1406) *ifmt = 0x8815; /* RGB32F */ break;
    case 0x1908: /* RGBA */ if (*type == 0x1406) *ifmt = 0x8814; /* RGBA32F */ else if (*type == 0x140B) *ifmt = 0x881A; break;
    case 0x881A: /* RGBA16F: Caves/HDR FBOs pass type=GL_UNSIGNED_BYTE + NULL, illegal in ES (0x502 -> 0x506 FBO crash on Mali!) */
        *fmt = 0x1908;
        if (g_cbuf_float || g_cbuf_half) {
            if (*type != 0x140B && *type != 0x1406) *type = 0x140B; /* GL_HALF_FLOAT */
        } else if (!has_data) {
            *ifmt = 0x8058; *type = 0x1401;
        } else {
            if (*type != 0x140B && *type != 0x1406) *type = 0x140B;
        }
        break;
    case 0x8814: /* RGBA32F: ground lighting is 12x12 sampled 8x/pixel; 16-bit RGBA16F cuts fight GPU time ~50% (<1/255 diff) */
        *fmt = 0x1908;
        if (*type != 0x1406) *type = 0x1406; /* GL_FLOAT */
        *ifmt = 0x881A; /* RGBA16F accepts GL_FLOAT upload and is linearly filterable in core ES 3.0 */
        break;
    case 0x881B: /* RGB16F: not color-renderable in ES */
        if (!has_data) {
            *fmt = 0x1908;
            if (g_cbuf_float || g_cbuf_half) { *ifmt = 0x881A; if (*type != 0x140B && *type != 0x1406) *type = 0x140B; }
            else { *ifmt = 0x8058; *type = 0x1401; }
        } else if (*type != 0x140B && *type != 0x1406) *type = 0x140B;
        break;
    case 0x8815: /* RGB32F */
        if (*type != 0x1406) *type = 0x1406;
        if (!g_float_lin) *ifmt = 0x881B;
        break;
    case 0x822D: /* R16F */ case 0x822F: /* RG16F */
        if (*type != 0x140B && *type != 0x1406) *type = 0x140B;
        break;
    case 0x822E: /* R32F */ case 0x8230: /* RG32F */
        if (*type != 0x1406) *type = 0x1406;
        break;
    case 0x1902: /* DEPTH_COMPONENT */ *ifmt = *type == 0x1406 ? 0x8CAC /* DEPTH32F */ : 0x81A6; /* DEPTH24 */
                 if (*type == 0x1401) *type = 0x1405; break;
    case 0x81A5: /* DEPTH_COMPONENT16 */ if (*type == 0x1406) *ifmt = 0x8CAC; break;
    case 0x81A7: /* DEPTH_COMPONENT32 */ *ifmt = 0x8CAC; *type = 0x1406; break;
    case 0x84F9: /* DEPTH_STENCIL */ *ifmt = 0x88F0; /* DEPTH24_STENCIL8 */ *type = 0x84FA; break;
    case 0x8058: /* RGBA8 */ if (*type != 0x1401) *type = 0x1401; break;
    case 0x8051: /* RGB8 */ break;
    case 0x8C41: /* SRGB8 */ case 0x8C43: /* SRGB8_ALPHA8 */ break;
    }
    if (*ifmt == 0x88F0) { *fmt = 0x84F9; *type = 0x84FA; }
    if (*ifmt == 0x81A6 || *ifmt == 0x81A5 || *ifmt == 0x8CAC) *fmt = 0x1902;
    return sw;
}
static void log_tex_once(const char *fn, int32_t ifmt, uint32_t fmt, uint32_t type)
{
    static uint64_t seen[64];
    static int n;
    uint64_t k = ((uint64_t)(uint32_t)ifmt << 32) ^ ((uint64_t)fmt << 16) ^ type;
    for (int i = 0; i < n; i++) if (seen[i] == k) return;
    if (n < 64) seen[n++] = k;
    w64_log("[gl-es] %s internal %#x format %#x type %#x", fn, ifmt, fmt, type);
}
static void es_glTexImage2D(CPU *c)
{
    if (!w64_gles) DESKTOP("glTexImage2D");
    HOST(p, "glTexImage2D", void (*)(uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, uint32_t, uint32_t, const void *));
    uint32_t tgt = AU(0), fmt = AU(6), type = AU(7);
    int32_t lvl = AI(1), ifmt = AI(2), w = AI(3), h = AI(4), b = AI(5);
    const void *data = AP(8);
    log_tex_once("glTexImage2D", ifmt, fmt, type);
    if (is_dxt((uint32_t)ifmt) && !data && !pbo_bound() && has_s3tc()) { gl_s3tc_alloc(0, tgt, lvl, (uint32_t)ifmt, w, h, 1); RETV(); }
    int sw = es_tex_fix(tgt, &ifmt, &fmt, &type, data != NULL);
    if (sw && data && type == 0x1401 && !pbo_bound()) {
        uint8_t *t = swizzle_bgra_scratch(data, (size_t)w * (size_t)h);
        p(tgt, lvl, ifmt, w, h, b, fmt, type, t ? t : data);
    } else p(tgt, lvl, ifmt, w, h, b, fmt, type, data);
    RETV();
}
static void es_glTexSubImage2D(CPU *c)
{
    if (!w64_gles) DESKTOP("glTexSubImage2D");
    HOST(p, "glTexSubImage2D", void (*)(uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, uint32_t, uint32_t, const void *));
    uint32_t tgt = AU(0), fmt = AU(6), type = AU(7);
    int32_t lvl = AI(1), x = AI(2), y = AI(3), w = AI(4), h = AI(5), dummy = 0;
    const void *data = AP(8);
    int sw = es_tex_fix(tgt, &dummy, &fmt, &type, data != NULL);
    if (sw && data && type == 0x1401 && !pbo_bound()) {
        uint8_t *t = swizzle_bgra_scratch(data, (size_t)w * (size_t)h);
        p(tgt, lvl, x, y, w, h, fmt, type, t ? t : data);
    } else p(tgt, lvl, x, y, w, h, fmt, type, data);
    RETV();
}
static void es_glTexImage3D(CPU *c)
{
    if (!w64_gles) DESKTOP("glTexImage3D");
    HOST(p, "glTexImage3D", void (*)(uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t, uint32_t, uint32_t, const void *));
    uint32_t tgt = AU(0), fmt = AU(7), type = AU(8);
    int32_t lvl = AI(1), ifmt = AI(2), w = AI(3), h = AI(4), d = AI(5), b = AI(6);
    const void *data = AP(9);
    log_tex_once("glTexImage3D", ifmt, fmt, type);
    static int texlog = -1;
    if (texlog < 0) texlog = getenv("W64_TEXLOG") != NULL;
    if (texlog) w64_log("[gl-es] glTexImage3D %dx%dx%d internal %#x", w, h, d, ifmt);
    if (is_dxt((uint32_t)ifmt) && !data && !pbo_bound() && has_s3tc()) { gl_s3tc_alloc(1, tgt, lvl, (uint32_t)ifmt, w, h, d); RETV(); }
    int sw = es_tex_fix(tgt, &ifmt, &fmt, &type, data != NULL);
    if (sw && data && type == 0x1401 && !pbo_bound()) {
        uint8_t *t = swizzle_bgra_scratch(data, (size_t)w * (size_t)h * (size_t)d);
        p(tgt, lvl, ifmt, w, h, d, b, fmt, type, t ? t : data);
    } else p(tgt, lvl, ifmt, w, h, d, b, fmt, type, data);
    RETV();
}
static void es_glTexSubImage3D(CPU *c)
{
    if (!w64_gles) DESKTOP("glTexSubImage3D");
    HOST(p, "glTexSubImage3D", void (*)(uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t, uint32_t, uint32_t, const void *));
    uint32_t tgt = AU(0), fmt = AU(8), type = AU(9);
    int32_t lvl = AI(1), x = AI(2), y = AI(3), z = AI(4), w = AI(5), h = AI(6), d = AI(7), dummy = 0;
    const void *data = AP(10);
    int sw = es_tex_fix(tgt, &dummy, &fmt, &type, data != NULL);
    if (sw && data && type == 0x1401 && !pbo_bound()) {
        uint8_t *t = swizzle_bgra_scratch(data, (size_t)w * (size_t)h * (size_t)d);
        p(tgt, lvl, x, y, z, w, h, d, fmt, type, t ? t : data);
    } else p(tgt, lvl, x, y, z, w, h, d, fmt, type, data);
    RETV();
}
static void es_glTexParameteri(CPU *c)
{
    if (!w64_gles) DESKTOP("glTexParameteri");
    HOST(p, "glTexParameteri", void (*)(uint32_t, uint32_t, int32_t));
    uint32_t pn = AU(1);
    int32_t v = AI(2);
    if (v == 0x2900 /* GL_CLAMP */) v = 0x812F;
    if (pn == 0x8501 /* TEXTURE_LOD_BIAS */) RETV();
    p(AU(0), pn, v);
    RETV();
}

/* W64_GLSTAT=1: glCopyTexSubImage2D calls and copied pixels per frame (5 s averages) */
uint64_t w64_frame_count(void);
static void es_glCopyTexSubImage2D(CPU *c)
{
    HOST(p, "glCopyTexSubImage2D", void (*)(uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t));
    static int stat = -1;
    if (stat < 0) stat = getenv("W64_GLSTAT") != NULL;
    int32_t w = AI(6), h = AI(7);
    if (stat) {
        static uint64_t n, px, f0, maxw, maxh;
        uint64_t f = w64_frame_count();
        if (!f0) f0 = f;
        n++; px += (uint64_t)w * (uint64_t)h;
        if ((uint64_t)w * h > maxw * maxh) { maxw = (uint64_t)w; maxh = (uint64_t)h; }
        if (f - f0 >= 300) {
            w64_log("[glstat] glCopyTexSubImage2D %.1f calls/frame, %.2f Mpx/frame, largest %llux%llu",
                    (double)n / (double)(f - f0), (double)px / 1e6 / (double)(f - f0), (unsigned long long)maxw, (unsigned long long)maxh);
            n = px = maxw = maxh = 0; f0 = f;
        }
    }
    p(AU(0), AI(1), AI(2), AI(3), AI(4), AI(5), w, h);
    RETV();
}

/*
 * Mali (and strict GLES 3.2 drivers) can reject glTexBuffer/glTexBufferRange when:
 *   1. `buf` is a bare glGenBuffers() name that has never been bound yet (0x502), OR
 *   2. `buf` has no backing data store yet (GL_BUFFER_SIZE == 0): Mewgenics calls
 *      glTexBuffer(GL_TEXTURE_BUFFER, GL_R32F, buf) BEFORE glBufferData(GL_TEXTURE_BUFFER, ...),
 *      and older Mali Bifrost/Valhall drivers (e.g. Mali-G52 r18p0) validate glTexBuffer
 *      through glTexBufferRange(0, buffer_size) -> GL_INVALID_VALUE (0x501) when size == 0,
 *      leaving `bitmap_atlas_info` completely detached (washing every bitmap sprite white!).
 *   3. Later glBufferData(GL_TEXTURE_BUFFER, ...) reallocates `buf` without re-calling
 *      glTexBuffer, which can leave older Mali TBO descriptors pointing at the old/0-byte store.
 *
 * IMPORTANT (Issue #10): Keep steady-state glTexBuffer/glBindBuffer/glBufferData completely
 * free of glGetError() stalls via an O(1) bitset + TBO-only target checks.
 */
#define TEXBUF_SEEN_MAX 65536u
static uint64_t g_texbuf_seen[TEXBUF_SEEN_MAX / 64u];

typedef struct {
    uint32_t tex;
    uint32_t ifmt;
    uint32_t buf;
} tbo_link_t;
#define TBO_LINK_MAX 16
#define TBO_TEX_UNITS 32
static tbo_link_t g_tbo_links[TBO_LINK_MAX];
static int g_tbo_link_count;
static uint32_t g_bound_tbo_buf;
static uint32_t g_active_tex_unit;
static uint32_t g_active_tex_enum;
static uint32_t g_bound_tbo_tex[TBO_TEX_UNITS];
#define BIND_UNKNOWN UINT32_MAX
static uint32_t g_bound_tex2d[TBO_TEX_UNITS];
static uint32_t g_bound_tex2d_arr[TBO_TEX_UNITS];
static uint32_t g_bound_array_buf = BIND_UNKNOWN;
static int g_bind_cache_on = -1;
static int g_tbo_reattach_needed = -1; /* 1 on ARM Mali or after glTexBuffer 0x501/0x502, 0 on Adreno */

void w64_gl_es_forget(void)
{
    g_active_tex_enum = 0;
    g_bound_array_buf = BIND_UNKNOWN;
    g_draw_fb_known = 0;
    g_read_fb_known = 0;
    for (uint32_t u = 0; u < TBO_TEX_UNITS; u++) {
        g_bound_tex2d[u] = BIND_UNKNOWN;
        g_bound_tex2d_arr[u] = BIND_UNKNOWN;
    }
}

static int es_bind_cache_on(void)
{
    if (g_bind_cache_on < 0) {
        const char *v = getenv("W64_GLSTATE");
        g_bind_cache_on = !(v && *v == '0');
        w64_gl_es_forget();
    }
    return g_bind_cache_on;
}

static int es_needs_tbo_reattach(void)
{
    if (g_tbo_reattach_needed >= 0) return g_tbo_reattach_needed;
    HOST(gs, "glGetString", const char *(*)(uint32_t));
    const char *r = gs ? gs(0x1F01 /* GL_RENDERER */) : NULL;
    g_tbo_reattach_needed = (r && (strstr(r, "Mali") || strstr(r, "MALI") || strstr(r, "mali"))) ? 1 : 0;
    return g_tbo_reattach_needed;
}

static inline int texbuf_is_seen(uint32_t buf)
{
    return buf == 0 || (buf < TEXBUF_SEEN_MAX && ((g_texbuf_seen[buf >> 6] >> (buf & 63u)) & 1ull));
}

static inline void texbuf_mark_seen(uint32_t buf)
{
    if (buf > 0 && buf < TEXBUF_SEEN_MAX)
        g_texbuf_seen[buf >> 6] |= (1ull << (buf & 63u));
}

static void tbo_link_record(uint32_t tex, uint32_t ifmt, uint32_t buf)
{
    if (!tex) return;
    for (int i = 0; i < g_tbo_link_count; i++) {
        if (g_tbo_links[i].tex == tex) {
            if (!buf) {
                g_tbo_links[i] = g_tbo_links[--g_tbo_link_count];
            } else {
                g_tbo_links[i].ifmt = ifmt;
                g_tbo_links[i].buf = buf;
            }
            return;
        }
    }
    if (buf && g_tbo_link_count < TBO_LINK_MAX) {
        g_tbo_links[g_tbo_link_count].tex = tex;
        g_tbo_links[g_tbo_link_count].ifmt = ifmt;
        g_tbo_links[g_tbo_link_count].buf = buf;
        g_tbo_link_count++;
    }
}

static void (*resolve_glTexBuffer(void))(uint32_t, uint32_t, uint32_t)
{
    static void (*p)(uint32_t, uint32_t, uint32_t);
    if (!p) p = (void (*)(uint32_t, uint32_t, uint32_t))gl_host_proc("glTexBuffer");
    if (!p) p = (void (*)(uint32_t, uint32_t, uint32_t))gl_host_proc("glTexBufferEXT");
    if (!p) p = (void (*)(uint32_t, uint32_t, uint32_t))gl_host_proc("glTexBufferOES");
    return p;
}

static void es_glBindBuffer(CPU *c)
{
    if (!w64_gles) DESKTOP("glBindBuffer");
    HOST(p, "glBindBuffer", void (*)(uint32_t, uint32_t));
    uint32_t tgt = AU(0), buf = AU(1);
    if (tgt == 0x8C2A /* GL_TEXTURE_BUFFER */) {
        g_bound_tbo_buf = buf;
    } else if (tgt == 0x8892 /* GL_ARRAY_BUFFER */ && es_bind_cache_on()) {
        /* GL_ARRAY_BUFFER is global (not VAO-local, unlike GL_ELEMENT_ARRAY_BUFFER). */
        if (g_bound_array_buf == buf) RETV();
        g_bound_array_buf = buf;
    }
    if (p) p(tgt, buf);
    RETV();
}

void w64_gl_es_on_context(void)
{
    g_active_tex_unit = 0;
    unif_cache_invalidate(0);
    w64_gl_es_forget();
}

static void es_glActiveTexture(CPU *c)
{
    if (!w64_gles) DESKTOP("glActiveTexture");
    HOST(p, "glActiveTexture", void (*)(uint32_t));
    uint32_t unit = AU(0);
    if (es_bind_cache_on() && unit == g_active_tex_enum) RETV();
    g_active_tex_enum = unit;
    if (unit >= 0x84C0u /* GL_TEXTURE0 */ && unit < 0x84C0u + TBO_TEX_UNITS)
        g_active_tex_unit = unit - 0x84C0u;
    if (p) p(unit);
    RETV();
}

static void es_glBindTexture(CPU *c)
{
    if (!w64_gles) DESKTOP("glBindTexture");
    HOST(p, "glBindTexture", void (*)(uint32_t, uint32_t));
    uint32_t tgt = AU(0), tex = AU(1);
    if (tgt == 0x8C2A /* GL_TEXTURE_BUFFER */ && g_active_tex_unit < TBO_TEX_UNITS) {
        g_bound_tbo_tex[g_active_tex_unit] = tex;
    } else if (g_active_tex_enum != 0 && g_active_tex_unit < TBO_TEX_UNITS && es_bind_cache_on()) {
        if (tgt == 0x0DE1 /* GL_TEXTURE_2D */) {
            if (g_bound_tex2d[g_active_tex_unit] == tex) RETV();
            g_bound_tex2d[g_active_tex_unit] = tex;
        } else if (tgt == 0x8C1A /* GL_TEXTURE_2D_ARRAY */) {
            if (g_bound_tex2d_arr[g_active_tex_unit] == tex) RETV();
            g_bound_tex2d_arr[g_active_tex_unit] = tex;
        }
    }
    if (p) p(tgt, tex);
    RETV();
}

static void es_glDeleteTextures(CPU *c)
{
    if (!w64_gles) DESKTOP("glDeleteTextures");
    int32_t n = (int32_t)A(0);
    const uint32_t *texs = (const uint32_t *)(uintptr_t)A(1);
    if (n > 0 && texs) {
        for (int32_t i = 0; i < n; i++) {
            uint32_t t = texs[i];
            if (!t) continue;
            for (uint32_t u = 0; u < TBO_TEX_UNITS; u++) {
                if (g_bound_tbo_tex[u] == t) g_bound_tbo_tex[u] = 0;
                if (g_bound_tex2d[u] == t) g_bound_tex2d[u] = BIND_UNKNOWN;
                if (g_bound_tex2d_arr[u] == t) g_bound_tex2d_arr[u] = BIND_UNKNOWN;
            }
            for (int j = 0; j < g_tbo_link_count; ) {
                if (g_tbo_links[j].tex == t)
                    g_tbo_links[j] = g_tbo_links[--g_tbo_link_count];
                else
                    j++;
            }
        }
    }
    HOST(p, "glDeleteTextures", void (*)(int32_t, const uint32_t *));
    if (p) p(n, texs);
    RETV();
}

static void es_glDeleteBuffers(CPU *c)
{
    if (!w64_gles) DESKTOP("glDeleteBuffers");
    int32_t n = (int32_t)A(0);
    const uint32_t *bufs = (const uint32_t *)(uintptr_t)A(1);
    if (n > 0 && bufs) {
        for (int32_t i = 0; i < n; i++) {
            uint32_t b = bufs[i];
            if (!b) continue;
            if (b < TEXBUF_SEEN_MAX)
                g_texbuf_seen[b >> 6] &= ~(1ull << (b & 63u));
            if (g_bound_tbo_buf == b) g_bound_tbo_buf = 0;
            if (g_bound_array_buf == b) g_bound_array_buf = BIND_UNKNOWN;
            for (int j = 0; j < g_tbo_link_count; ) {
                if (g_tbo_links[j].buf == b)
                    g_tbo_links[j] = g_tbo_links[--g_tbo_link_count];
                else
                    j++;
            }
        }
    }
    HOST(p, "glDeleteBuffers", void (*)(int32_t, const uint32_t *));
    if (p) p(n, bufs);
    RETV();
}

/* Ensure `buf` is materialized as a real GL buffer object AND has non-zero backing storage.
 * Returns 1 if it materialized the buffer or seeded initial storage (worth retrying glTexBuffer). */
static int es_prepare_tex_buffer(uint32_t buf, int32_t *out_old_sz)
{
    if (out_old_sz) *out_old_sz = -1;
    if (!buf) return 0;
    HOST(is_buf, "glIsBuffer", uint8_t (*)(uint32_t));
    HOST(bind_buf, "glBindBuffer", void (*)(uint32_t, uint32_t));
    HOST(get_int, "glGetIntegerv", void (*)(uint32_t, int32_t *));
    HOST(get_bp, "glGetBufferParameteriv", void (*)(uint32_t, uint32_t, int32_t *));
    HOST(buf_data, "glBufferData", void (*)(uint32_t, intptr_t, const void *, uint32_t));
    if (!is_buf || !bind_buf || !get_int) return 0;
    int was_buf = is_buf(buf) != 0;
    int32_t old_ab = 0;
    get_int(0x8894 /* GL_ARRAY_BUFFER_BINDING */, &old_ab);
    bind_buf(0x8892 /* GL_ARRAY_BUFFER */, buf);
    int32_t sz = 0;
    if (get_bp) get_bp(0x8892, 0x8764 /* GL_BUFFER_SIZE */, &sz);
    if (out_old_sz) *out_old_sz = sz;
    int seeded = 0;
    if (sz <= 0 && buf_data) {
        static const float zero4[4] = { 0.f, 0.f, 0.f, 0.f };
        buf_data(0x8892, (intptr_t)sizeof(zero4), zero4, 0x88E8 /* GL_DYNAMIC_DRAW */);
        seeded = 1;
    }
    bind_buf(0x8892 /* GL_ARRAY_BUFFER */, (uint32_t)old_ab);
    g_bound_array_buf = BIND_UNKNOWN;
    return (!was_buf || seeded) ? 1 : 0;
}

static void es_glBufferData(CPU *c)
{
    if (!w64_gles) DESKTOP("glBufferData");
    HOST(p, "glBufferData", void (*)(uint32_t, intptr_t, const void *, uint32_t));
    uint32_t tgt = AU(0), usage = AU(3);
    intptr_t size = (intptr_t)A(1);
    const void *data = AP(2);
    if (p) p(tgt, size, data, usage);
    if (tgt != 0x8C2A /* GL_TEXTURE_BUFFER */ || !g_bound_tbo_buf || size <= 0 ||
        g_tbo_link_count == 0 || !es_needs_tbo_reattach())
        RETV();
    void (*tb)(uint32_t, uint32_t, uint32_t) = resolve_glTexBuffer();
    HOST(bt, "glBindTexture", void (*)(uint32_t, uint32_t));
    if (!tb || !bt) RETV();
    uint32_t prev_tex = (g_active_tex_unit < TBO_TEX_UNITS) ? g_bound_tbo_tex[g_active_tex_unit] : 0;
    static int reattach_logged = 0;
    HOST(ge, "glGetError", uint32_t (*)(void));
    for (int i = 0; i < g_tbo_link_count; i++) {
        if (g_tbo_links[i].buf != g_bound_tbo_buf) continue;
        if (g_tbo_links[i].tex != prev_tex) bt(0x8C2A, g_tbo_links[i].tex);
        if (reattach_logged < 8 && ge) while (ge() != 0) {}
        tb(0x8C2A, g_tbo_links[i].ifmt, g_tbo_links[i].buf);
        if (reattach_logged < 8) {
            uint32_t err = ge ? ge() : 0;
            if (err == 0) texbuf_mark_seen(g_tbo_links[i].buf);
            w64_log("[gl-es] glBufferData(TBO buf=%u, sz=%ld) -> re-attached tex=%u ifmt=%#x unit=%u prev=%u err=%#x",
                    g_tbo_links[i].buf, (long)size, g_tbo_links[i].tex, g_tbo_links[i].ifmt,
                    g_active_tex_unit, prev_tex, err);
            reattach_logged++;
        }
        if (g_tbo_links[i].tex != prev_tex) bt(0x8C2A, prev_tex);
    }
    RETV();
}

/* The game keeps its shapes in one ~80 MB buffer and appends a few hundred bytes when something is drawn for the first time.
 * Adreno's glBufferSubData copies the whole buffer if the GPU still uses it (~37 ms stutter). Writing through a fresh small
 * staging buffer + glCopyBufferSubData eliminates stutters while avoiding Adreno 740's buffer-rebind corruption bug.
 * W64_SUBCOPY=<bytes>: smallest buffer it is used for (default 1 MB on Adreno, 0 = off). */
static int es_is_adreno(void)
{
    HOST(gs, "glGetString", const char *(*)(uint32_t));
    const char *r = gs ? gs(0x1F01 /* GL_RENDERER */) : NULL;
    return r && (strstr(r, "Adreno") || strstr(r, "ADRENO") || strstr(r, "adreno"));
}
static void es_glBufferSubData(CPU *c)
{
    if (!w64_gles) DESKTOP("glBufferSubData");
    HOST(p, "glBufferSubData", void (*)(uint32_t, intptr_t, intptr_t, const void *));
    HOST(size_of, "glGetBufferParameteri64v", void (*)(uint32_t, uint32_t, int64_t *));
    HOST(gen, "glGenBuffers", void (*)(int32_t, uint32_t *));
    HOST(bind, "glBindBuffer", void (*)(uint32_t, uint32_t));
    HOST(data, "glBufferData", void (*)(uint32_t, intptr_t, const void *, uint32_t));
    HOST(copy, "glCopyBufferSubData", void (*)(uint32_t, uint32_t, intptr_t, intptr_t, intptr_t));
    HOST(del, "glDeleteBuffers", void (*)(int32_t, const uint32_t *));
    HOST(get, "glGetIntegerv", void (*)(uint32_t, int32_t *));
    uint32_t tgt = AU(0);
    intptr_t off = (intptr_t)A(1), n = (intptr_t)A(2);
    const void *src = AP(3);
    static int64_t min = -1;
    if (min < 0) { const char *e = getenv("W64_SUBCOPY"); min = e ? atoll(e) : es_is_adreno() ? 1000000 : 0; }
    int64_t total = 0;
    if (min > 0 && n > 0 && src && (tgt == 0x8892 /* GL_ARRAY_BUFFER */ || tgt == 0x8893 /* GL_ELEMENT_ARRAY_BUFFER */) &&
        size_of && gen && bind && data && copy && del && get)
        size_of(tgt, 0x8764 /* GL_BUFFER_SIZE */, &total);
    if (total < min || total <= 0 || off < 0 || off + n > total) { p(tgt, off, n, src); RETV(); }
    int32_t old = 0;
    get(0x8F36 /* GL_COPY_READ_BUFFER_BINDING */, &old);
    uint32_t stage = 0;
    gen(1, &stage);
    bind(0x8F36, stage);
    data(0x8F36, n, src, 0x88E0 /* GL_STREAM_DRAW */);
    copy(0x8F36, tgt, 0, off, n);
    bind(0x8F36, (uint32_t)old);
    del(1, &stage);
    RETV();
}

static void es_glTexBuffer(CPU *c)
{
    if (!w64_gles) DESKTOP("glTexBuffer");
    void (*p)(uint32_t, uint32_t, uint32_t) = resolve_glTexBuffer();
    uint32_t tgt = AU(0), ifmt = AU(1), buf = AU(2);
    if (p) {
        uint32_t cur_tex = (g_active_tex_unit < TBO_TEX_UNITS) ? g_bound_tbo_tex[g_active_tex_unit] : 0;
        if (!cur_tex) {
            HOST(gi, "glGetIntegerv", void (*)(uint32_t, int32_t *));
            int32_t t = 0;
            if (gi) gi(0x8C2C /* GL_TEXTURE_BINDING_BUFFER */, &t);
            cur_tex = (uint32_t)t;
        }
        tbo_link_record(cur_tex, ifmt, buf);
        if (texbuf_is_seen(buf)) {
            p(tgt, ifmt, buf);
            RETV();
        }
        HOST(ge, "glGetError", uint32_t (*)(void));
        if (ge) while (ge() != 0) {}
        p(tgt, ifmt, buf);
        uint32_t err = ge ? ge() : 0;
        static int logged = 0;
        int32_t old_sz = -1;
        if ((err == 0x501 /* GL_INVALID_VALUE */ || err == 0x502 /* GL_INVALID_OPERATION */) &&
            es_prepare_tex_buffer(buf, &old_sz)) {
            g_tbo_reattach_needed = 1;
            p(tgt, ifmt, buf);
            uint32_t err2 = ge ? ge() : 0;
            if (err2 == 0) texbuf_mark_seen(buf);
            if (logged < 8) {
                w64_log("[gl-es] glTexBuffer(tgt=%#x, ifmt=%#x, buf=%u, tex=%u): err=%#x -> prepared(old_sz=%d), retry err=%#x",
                        tgt, ifmt, buf, cur_tex, err, old_sz, err2);
                logged++;
            }
        } else {
            if (err == 0) texbuf_mark_seen(buf);
            if (logged < 4 || (err && logged < 12)) {
                w64_log("[gl-es] glTexBuffer(tgt=%#x, ifmt=%#x, buf=%u, tex=%u) -> err=%#x",
                        tgt, ifmt, buf, cur_tex, err);
                logged++;
            }
        }
    }
    RETV();
}

static void es_glTexBufferRange(CPU *c)
{
    if (!w64_gles) DESKTOP("glTexBufferRange");
    static void (*p)(uint32_t, uint32_t, uint32_t, intptr_t, intptr_t);
    if (!p) p = (void (*)(uint32_t, uint32_t, uint32_t, intptr_t, intptr_t))gl_host_proc("glTexBufferRange");
    if (!p) p = (void (*)(uint32_t, uint32_t, uint32_t, intptr_t, intptr_t))gl_host_proc("glTexBufferRangeEXT");
    if (!p) p = (void (*)(uint32_t, uint32_t, uint32_t, intptr_t, intptr_t))gl_host_proc("glTexBufferRangeOES");
    uint32_t tgt = AU(0), ifmt = AU(1), buf = AU(2);
    intptr_t off = (intptr_t)A(3), sz = (intptr_t)A(4);
    if (p) {
        if (texbuf_is_seen(buf)) {
            p(tgt, ifmt, buf, off, sz);
            RETV();
        }
        HOST(ge, "glGetError", uint32_t (*)(void));
        if (ge) while (ge() != 0) {}
        p(tgt, ifmt, buf, off, sz);
        uint32_t err = ge ? ge() : 0;
        static int logged = 0;
        int32_t old_sz = -1;
        if ((err == 0x501 /* GL_INVALID_VALUE */ || err == 0x502 /* GL_INVALID_OPERATION */) &&
            es_prepare_tex_buffer(buf, &old_sz)) {
            p(tgt, ifmt, buf, off, sz);
            uint32_t err2 = ge ? ge() : 0;
            if (err2 == 0) texbuf_mark_seen(buf);
            if (logged < 8) {
                w64_log("[gl-es] glTexBufferRange(tgt=%#x, ifmt=%#x, buf=%u, off=%ld, sz=%ld): err=%#x -> prepared(old_sz=%d), retry err=%#x",
                        tgt, ifmt, buf, (long)off, (long)sz, err, old_sz, err2);
                logged++;
            }
        } else {
            if (err == 0) texbuf_mark_seen(buf);
            if (logged < 4 || (err && logged < 12)) {
                w64_log("[gl-es] glTexBufferRange(tgt=%#x, ifmt=%#x, buf=%u, off=%ld, sz=%ld) -> err=%#x",
                        tgt, ifmt, buf, (long)off, (long)sz, err);
                logged++;
            }
        }
    }
    RETV();
}

static const w64_export_t es_exports[] = {
    { "OPENGL32.dll", "glBindFramebuffer", es_glBindFramebuffer },
    { "OPENGL32.dll", "glBindFramebufferEXT", es_glBindFramebuffer },
    { "OPENGL32.dll", "glDeleteFramebuffers", es_glDeleteFramebuffers },
    { "OPENGL32.dll", "glDeleteFramebuffersEXT", es_glDeleteFramebuffers },
    { "OPENGL32.dll", "glGetUniformLocation", es_glGetUniformLocation },
    { "OPENGL32.dll", "glGetActiveUniform", es_glGetActiveUniform },
    { "OPENGL32.dll", "glUniform1i", es_glUniform1i },
    { "OPENGL32.dll", "glUniform1iv", es_glUniform1iv },
    { "OPENGL32.dll", "glRenderbufferStorage", es_glRenderbufferStorage },
    { "OPENGL32.dll", "glRenderbufferStorageMultisample", es_glRenderbufferStorageMultisample },
    { "OPENGL32.dll", "glCopyTexSubImage2D", es_glCopyTexSubImage2D },
    { "OPENGL32.dll", "glCreateShader", es_glCreateShader },
    { "OPENGL32.dll", "glDeleteShader", es_glDeleteShader },
    { "OPENGL32.dll", "glCreateProgram", es_glCreateProgram },
    { "OPENGL32.dll", "glDeleteProgram", es_glDeleteProgram },
    { "OPENGL32.dll", "glAttachShader", es_glAttachShader },
    { "OPENGL32.dll", "glDetachShader", es_glDetachShader },
    { "OPENGL32.dll", "glLinkProgram", es_glLinkProgram },
    { "OPENGL32.dll", "glPolygonMode", es_glPolygonMode },
    { "OPENGL32.dll", "glPointSize", es_glPointSize },
    { "OPENGL32.dll", "glBindFragDataLocation", es_glBindFragDataLocation },
    { "OPENGL32.dll", "glClearDepth", es_glClearDepth },
    { "OPENGL32.dll", "glDepthRange", es_glDepthRange },
    { "OPENGL32.dll", "glDrawBuffer", es_glDrawBuffer },
    { "OPENGL32.dll", "glMapBuffer", es_glMapBuffer },
    { "OPENGL32.dll", "glEnable", es_glEnable },
    { "OPENGL32.dll", "glDisable", es_glDisable },
    { "OPENGL32.dll", "glTexImage2D", es_glTexImage2D },
    { "OPENGL32.dll", "glTexSubImage2D", es_glTexSubImage2D },
    { "OPENGL32.dll", "glTexImage3D", es_glTexImage3D },
    { "OPENGL32.dll", "glTexSubImage3D", es_glTexSubImage3D },
    { "OPENGL32.dll", "glTexParameteri", es_glTexParameteri },
    { "OPENGL32.dll", "glCompressedTexSubImage3D", es_glCompressedTexSubImage3D },
    { "OPENGL32.dll", "glCompressedTexSubImage2D", es_glCompressedTexSubImage2D },
    { "OPENGL32.dll", "glCompressedTexImage2D", es_glCompressedTexImage2D },
    { "OPENGL32.dll", "glCompressedTexImage3D", es_glCompressedTexImage3D },
    { "OPENGL32.dll", "glTexStorage3D", es_glTexStorage3D },
    { "OPENGL32.dll", "glTexStorage2D", es_glTexStorage2D },
    { "OPENGL32.dll", "glBlitFramebuffer", es_glBlitFramebuffer },
    { "OPENGL32.dll", "glBindBuffer", es_glBindBuffer },
    { "OPENGL32.dll", "glBindBufferARB", es_glBindBuffer },
    { "OPENGL32.dll", "glBufferData", es_glBufferData },
    { "OPENGL32.dll", "glBufferDataARB", es_glBufferData },
    { "OPENGL32.dll", "glBufferSubData", es_glBufferSubData },
    { "OPENGL32.dll", "glBufferSubDataARB", es_glBufferSubData },
    { "OPENGL32.dll", "glActiveTexture", es_glActiveTexture },
    { "OPENGL32.dll", "glActiveTextureARB", es_glActiveTexture },
    { "OPENGL32.dll", "glBindTexture", es_glBindTexture },
    { "OPENGL32.dll", "glBindTextureEXT", es_glBindTexture },
    { "OPENGL32.dll", "glDeleteTextures", es_glDeleteTextures },
    { "OPENGL32.dll", "glDeleteTexturesEXT", es_glDeleteTextures },
    { "OPENGL32.dll", "glDeleteBuffers", es_glDeleteBuffers },
    { "OPENGL32.dll", "glDeleteBuffersARB", es_glDeleteBuffers },
    { "OPENGL32.dll", "glTexBuffer", es_glTexBuffer },
    { "OPENGL32.dll", "glTexBufferARB", es_glTexBuffer },
    { "OPENGL32.dll", "glTexBufferEXT", es_glTexBuffer },
    { "OPENGL32.dll", "glTexBufferOES", es_glTexBuffer },
    { "OPENGL32.dll", "glTexBufferRange", es_glTexBufferRange },
    { "OPENGL32.dll", "glTexBufferRangeEXT", es_glTexBufferRange },
    { "OPENGL32.dll", "glTexBufferRangeOES", es_glTexBufferRange },
    { 0 }
};

/* registered before gl_bridge's import table so these win in w64_find */
__attribute__((constructor(101))) static void gl_es_init(void) { w64_register(es_exports); }
