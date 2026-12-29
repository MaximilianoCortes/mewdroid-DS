/*
 * w64_jit.c - Clean-room bridge between the Win64 runtime (CPU / eh64 / HLE / SDL3 / GLES)
 * and the on-device Cranelift ARM64/x86-64 JIT backend (libmewjit.a / jit/).
 *
 * Compiled when W64_LAZY_JIT=1 (zero statically lifted game code in the APK).
 */
#ifdef W64_LAZY_JIT
#define _GNU_SOURCE
#include "w64.h"
#include "mew_build.h"
#include "mew_scan.h"
#include "mew_tess.h"
#include "eh64.h"
#include <stddef.h>
#include <stdint.h>
#include <string.h>
#include <sys/stat.h>
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

/* ---- exact C ABI matching jit/src/cpu.rs ---- */
#define SE_OK 0
#define SE_TAIL_PENDING 257
#define SE_RETURN_PREDICTION_CAP64 256

typedef struct {
    uint64_t base, size;
    uint8_t *data;
    int32_t writable, _pad;
} SeRegion;

typedef struct {
    uint64_t guest_return, guest_rsp_after;
    void *host_continuation;
} SeReturnPrediction64;

typedef struct SeCpu SeCpu __attribute__((may_alias));     /* the same memory as a CPU */
typedef int32_t (*SeDispatchFn64)(SeCpu *, uint64_t);
typedef int32_t (*SeNtFn64)(SeCpu *);
typedef int32_t (*SeCpuidFn64)(void *, uint32_t, uint32_t, uint32_t *);
typedef int32_t (*SeXgetbvFn64)(void *, uint32_t, uint64_t *);

struct SeCpu {
    uint64_t r[16];
    uint64_t rip;
    uint64_t flags;
    uint64_t defined_flags;
    uint8_t  xmm[16][16];
    SeRegion *regions;
    size_t   region_count;
    uint64_t steps;
    uint64_t step_limit;
    int32_t  error;
    int32_t  _pad0;
    SeDispatchFn64 dispatch;
    uint32_t call_depth;
    uint32_t call_limit;
    uint64_t gs_base;
    void    *platform_context;
    SeCpuidFn64  cpuid;
    SeXgetbvFn64 xgetbv;
    uint32_t last_error;
    uint32_t mxcsr;
    void    *execution_context;
    void    *safepoint;
    SeReturnPrediction64 return_predictions[SE_RETURN_PREDICTION_CAP64];
    uint32_t return_prediction_depth;
    uint32_t return_prediction_overflow;
    uint64_t return_prediction_hits;
    uint64_t return_prediction_misses;
    const void *call_table;      /* w64_jit_call_table() */
    size_t  *region_count_shared;
};

_Static_assert(sizeof(SeCpu) == 6704, "SeCpu size mismatch with jit/src/cpu.rs");
_Static_assert(offsetof(SeCpu, rip) == 128, "SeCpu.rip offset mismatch");
_Static_assert(offsetof(SeCpu, xmm) == 152, "SeCpu.xmm offset mismatch");
_Static_assert(offsetof(SeCpu, dispatch) == 448, "SeCpu.dispatch offset mismatch");
_Static_assert(offsetof(SeCpu, gs_base) == 464, "SeCpu.gs_base offset mismatch");
_Static_assert(offsetof(SeCpu, call_table) == 6688, "SeCpu.call_table offset mismatch");
_Static_assert(offsetof(SeCpu, mxcsr) == 500, "SeCpu.mxcsr offset mismatch");
/* CPU is the front of SeCpu (cpu64.h); what it has of its own goes where SeCpu keeps return predictions, which this translator does not use */
_Static_assert(offsetof(CPU, rip) == offsetof(SeCpu, rip) && offsetof(CPU, xmm) == offsetof(SeCpu, xmm) && offsetof(CPU, mxcsr) == offsetof(SeCpu, mxcsr)
               && offsetof(CPU, jit_self) == offsetof(SeCpu, execution_context) && offsetof(CPU, cf) == offsetof(SeCpu, return_predictions)
               && sizeof(CPU) < offsetof(SeCpu, return_prediction_depth), "CPU is not the front of SeCpu");
const size_t w64_jit_cpu_bytes = sizeof(SeCpu);

/* Rust exports from jit/src/lib.rs */
extern void w64_jit_set_eh_hook(void *eh_call_fn);
extern void w64_jit_set_log_hook(void *log_fn);
extern void w64_jit_skip_va(uint64_t va);
extern void w64_jit_set_entry_hook(void *entry_hook_fn);
extern void w64_jit_clear_hooks(void);
extern void w64_jit_hook_va(uint64_t va);
extern const void *w64_jit_call_table(void);
extern void w64_jit_no_direct(uint64_t va);
extern const void *w64_jit_native(uint64_t va, SeNtFn64 f);
extern int32_t w64_jit_in_same_func(uint64_t func_va, uint64_t target);
extern int32_t w64_jit_step_raw(SeCpu *c, uint64_t target);
extern int32_t w64_jit_init(uint64_t image_base, const uint8_t *image_bytes, size_t image_size, const char *cache_dir);
extern int32_t w64_jit_call(SeCpu *c, uint64_t target);
extern int32_t w64_jit_call_raw(SeCpu *c, uint64_t target);
extern int32_t w64_jit_pretranslate(const uint8_t *exe, size_t exe_len, const char *cache_dir, int32_t threads,
                                    int32_t (*progress)(void *, int32_t, int32_t), void *ctx);
extern void w64_jit_stats(uint64_t *compiled_out, uint64_t *cached_out);

static void jit_log_cb(const char *msg)
{
    if (msg) w64_log("%s", msg);
}

extern void dispatch(CPU *c, uint64_t target);

/* ---- register sync between w64 CPU and Cranelift SeCpu ----
 * For a thread's own CPU both are the same memory and there is nothing to copy: it was done twice for every call to the
 * host, some 20,000 a frame in a fight. Only a copy of a CPU (box_serve, mew_frame_hook) runs on an SeCpu apart. The flags
 * stay out: no function gets or returns anything in them (Win64), and nothing in the host reads them. */
#define SAME(sc, c) ((const void *)(sc) == (const void *)(c))
static inline void flags_clear(SeCpu *sc) { sc->flags = 2; sc->defined_flags = 0x8D5; }
static inline void sync_w64_to_se(SeCpu *sc, const CPU *c)
{
    flags_clear(sc);
    if (SAME(sc, c)) return;
    memcpy(sc->r, &c->rax, 16 * sizeof(uint64_t));
    sc->rip = c->rip;
    memcpy(sc->xmm, c->xmm, 16 * 16);
    sc->mxcsr = c->mxcsr ? c->mxcsr : 0x1F80u;
}

static inline void sync_se_to_w64(CPU *c, const SeCpu *sc)
{
    if (SAME(sc, c)) return;
    memcpy(&c->rax, sc->r, 16 * sizeof(uint64_t));
    c->rip = sc->rip;
    memcpy(c->xmm, sc->xmm, 16 * 16);
    c->mxcsr = sc->mxcsr;
}

/* Baseline x86-64 + SSE2 CPUID so CRT / game code stays on baseline 128-bit SSE2 paths. */
static int32_t se_cpuid_cb(void *ctx, uint32_t leaf, uint32_t subleaf, uint32_t *out)
{
    (void)ctx; (void)subleaf;
    out[0] = out[1] = out[2] = out[3] = 0;
    switch (leaf) {
    case 0:
        out[0] = 1;
        out[1] = 0x756e6547u; /* "Genu" */
        out[3] = 0x49656e69u; /* "ineI" */
        out[2] = 0x6c65746eu; /* "ntel" */
        break;
    case 1:
        out[0] = 0x000306A9u;
        out[1] = 0x00040800u;
        out[2] = 0u;
        out[3] = (1u << 0) | (1u << 4) | (1u << 5) | (1u << 6) | (1u << 8) | (1u << 11)
               | (1u << 15) | (1u << 23) | (1u << 24) | (1u << 25) | (1u << 26);
        break;
    case 0x80000000u:
        out[0] = 0x80000001u;
        break;
    case 0x80000001u:
        out[2] = 1u;
        out[3] = (1u << 29) | (1u << 20) | (1u << 11);
        break;
    default:
        break;
    }
    return 1;
}

static int32_t se_xgetbv_cb(void *ctx, uint32_t xcr, uint64_t *out)
{
    (void)ctx;
    *out = (xcr == 0) ? 0x3ull : 0ull; /* x87 + SSE */
    return 1;
}

/* Called by Cranelift JIT when a guest CALL/JMP lands outside the PE image
 * (HLE sentinels 0xE5E3xxxx, SDL3 dynapi, GLES thunks) or on a skipped host override VA. */
static int32_t se_dispatch_bridge(SeCpu *sc, uint64_t target)
{
    CPU *c = (CPU *)sc->execution_context;
    if (!c) c = w64_cpu();
    if (target >= w64_image_base && target < w64_image_base + w64_image_size && !w64_has_override(target)) {
        const uint8_t *b = (const uint8_t *)(uintptr_t)target;
        int ok_sz = (target + 7 < w64_image_base + w64_image_size);
        int rex = ok_sz && b[0] == 0x48;
        int is_thunk = ok_sz && b[rex] == 0xFF && b[rex + 1] == 0x25;
        if (!is_thunk) {
            sync_se_to_w64(c, sc);
            w64_fatal(c, "[jit] failed to compile guest target %#llx", (unsigned long long)target);
        }
    }
    uint64_t ret_addr = rd64(sc->r[4]);
    sync_se_to_w64(c, sc);
    dispatch(c, target);
    sync_w64_to_se(sc, c);
    sc->rip = ret_addr;
    return SE_OK;
}

/* C++ EH3/EH4 landing-pad wrapper invoked by Cranelift JIT for functions with .pdata EHANDLER/UHANDLER. */
static int32_t w64_jit_eh_call(SeCpu *sc, uint64_t func_va, SeNtFn64 func)
{
    es3_ehframe_t ef;
    es3_jmp_buf jb;
    uint32_t saved_depth = sc->call_depth;
    uint64_t resume_pc = 0;
    CPU *cpu = (CPU *)sc->execution_context;
    es3_ehframe_t **top = cpu && cpu->hot ? cpu->hot->eh_top : es3_eh_top();
    ef = (es3_ehframe_t){ .prev = *top, .jb = &jb, .func = func_va };       /* es3_eh_push */
    *top = &ef;
    for (;;) {
        if (es3_setjmp(jb) == 0) {
            int32_t rc = resume_pc ? w64_jit_step_raw(sc, resume_pc) : func(sc);
            /* Stay inside this EH frame across intra-function chunked tail transitions. */
            while (rc == SE_TAIL_PENDING && sc->error == SE_OK && w64_jit_in_same_func(func_va, sc->rip)) {
                rc = w64_jit_step_raw(sc, sc->rip);
            }
            *top = ef.prev;
            return rc;
        }
        CPU *c = (CPU *)sc->execution_context;
        if (!c) c = w64_cpu();
        sc->call_depth = saved_depth;
        sc->error = SE_OK;
        sync_w64_to_se(sc, c);
        resume_pc = ef.resume;
    }
}

static void skip_override_cb(uint64_t va)
{
    w64_jit_skip_va(va);
}

/* ---- Entry hooks ----
 * The same ones that tools/mew_*_patch.py write into the lifted code of the AOT build: the second-screen panel and the two
 * null guards. The functions live in android/native/android_main.c; weak, so host builds link without them. */
#define WEAK __attribute__((weak))
extern void mew_log_hook(const void *msg) WEAK;
extern void mew_turn_hook(uint64_t unit) WEAK;
extern void mew_housecat_hook(uint64_t hc) WEAK;
extern void mew_event_hook(uint64_t ev) WEAK;
extern void mew_titulo_hook(void) WEAK;
extern void mew_pausa_hook(void) WEAK;
extern void mew_salir_hook(void) WEAK;
extern int  mew_box_take2(uint64_t box, uint64_t *cat, uint64_t *dest) WEAK;
extern void mew_box_done(uint64_t dest, uint64_t cat, int ok) WEAK;
extern void mew_nulo(uint64_t fn, uint64_t rsp) WEAK;

static const MewBuild *g_hooks;         /* mew_build, or in a build nobody has listed only the null guards that were found */

/* Put a cat in (or out of) the adventure box from the game's own thread; see tools/mew_box_patch.py. */
static void box_serve(SeCpu *sc)
{
    uint64_t cat = 0, dest = 0;
    if (!mew_box_take2(sc->r[1], &cat, &dest)) return;
    CPU *c = (CPU *)sc->execution_context;
    if (!c) c = w64_cpu();
    sync_se_to_w64(c, sc);
    CPU c2 = *c;
    c2.rcx = dest;
    c2.rdx = cat;
    c2.rsp = ((c2.rsp - 0x800ull) & ~0xFull) - 8ull;    /* as after a call: rsp % 16 == 8 */
    uint64_t box_va = g_hooks && g_hooks->hooks[MEW_BOX] ? g_hooks->hooks[MEW_BOX] : mew_syms.va_box_hook;
    uint64_t place_va = mew_build && mew_build->place_cat ? mew_build->place_cat : mew_syms.va_box_move;
    if (!box_va || !place_va) return;
    wr64(c2.rsp, box_va);
    dispatch(&c2, place_va);
    mew_box_done(dest, cat, rd64((cat & 0x00FFFFFFFFFFFFFFull) + 0xe8ull) == dest);
}

/* The list of classes for the pause menu: the game's own function, called from here with another return address so that this does not
 * run again, and then cut to what the menu can draw. */
static void classes_serve(SeCpu *sc, uint64_t va)
{
    uint64_t list = sc->r[2], ret = rd64(sc->r[4]);
    CPU *c = (CPU *)sc->execution_context;
    if (!c) c = w64_cpu();
    sync_se_to_w64(c, sc);
    CPU c2 = *c;
    c2.rsp = ((c2.rsp - 0x800ull) & ~0xFull) - 8ull;    /* as in box_serve */
    wr64(c2.rsp, va);
    dispatch(&c2, va);
    mew_collars_fit(list);
    sc->r[0] = c2.rax;
    sc->rip = ret;
    sc->r[4] += 8;
}

static int32_t jit_entry_hook(SeCpu *sc, uint64_t va)
{
    uint64_t rcx = sc->r[1];
    int hook = 0;
    while (hook < MEW_HOOK_COUNT && g_hooks->hooks[hook] != va) hook++;
    switch (hook) {
    case MEW_LOG: mew_log_hook((const void *)(uintptr_t)sc->r[2]); break;
    case MEW_TURN: mew_turn_hook(rcx); break;
    case MEW_HOUSECAT: mew_housecat_hook(rcx); break;
    case MEW_BOX: box_serve(sc); break;
    case MEW_EVENT: mew_event_hook(rcx); break;
    case MEW_TITLE: mew_titulo_hook(); break;
    case MEW_PAUSE: mew_pausa_hook(); break;
    case MEW_QUIT: mew_salir_hook(); break;
    case MEW_MAKE_SOUND:
    case MEW_PLAY_SOUND:
        if (rcx) break;
        mew_nulo(va, sc->r[4]);                         /* no object: return 0 instead of crashing */
        sc->r[0] = 0;
        sc->rip = rd64(sc->r[4]);
        sc->r[4] += 8;
        return 1;
    case MEW_CLASSES:
        if (!mew_collars_asked(rd64(sc->r[4]))) break;
        classes_serve(sc, va);
        return 1;
    }
    return 0;
}

static void install_hooks(const MewBuild *build)
{
    w64_jit_clear_hooks();
    if (!build || !mew_log_hook) return;
    g_hooks = build;
    w64_jit_set_entry_hook((void *)(uintptr_t)jit_entry_hook);
    for (int i = 0; i < MEW_HOOK_COUNT; i++) if (build->hooks[i]) w64_jit_hook_va(build->hooks[i]);
}

/* ---- malloc, free and realloc of the game's CRT, called straight from translated code ----
 * They only wrap HeapAlloc, HeapFree and HeapReAlloc. Going there takes two or three guest calls, a full register copy each way and
 * the import dispatch. Same heap, so blocks mix freely with HeapAlloc's. */
extern void *w64_heap_alloc(size_t n);
extern void  w64_heap_free(void *p);
extern void *w64_heap_realloc(void *p, size_t n);
static SeNtFn64 g_guest_malloc, g_guest_realloc;

static inline int32_t nat_ret(SeCpu *sc)
{
    sc->rip = rd64(sc->r[4]);
    sc->r[4] += 8;
    return SE_OK;
}
static int32_t nat_free(SeCpu *sc)
{
    w64_heap_free((void *)(uintptr_t)sc->r[1]);
    return nat_ret(sc);
}
static int32_t nat_malloc(SeCpu *sc)
{
    uint64_t n = sc->r[1];
    void *p = n <= 0xFFFFFFFFFFFFFFE0ull ? w64_heap_alloc(n ? n : 1) : NULL;
    if (!p) return g_guest_malloc(sc);      /* too big or no memory: errno and the new handler, as the CRT does it */
    sc->r[0] = (uint64_t)(uintptr_t)p;
    return nat_ret(sc);
}
static int32_t nat_realloc(SeCpu *sc)
{
    uint64_t p = sc->r[1], n = sc->r[2];
    void *q = p && n && n <= 0xFFFFFFFFFFFFFFE0ull ? w64_heap_realloc((void *)(uintptr_t)p, n) : NULL;
    if (!q) return g_guest_realloc(sc);     /* malloc, free or an error: the CRT's own way */
    sc->r[0] = (uint64_t)(uintptr_t)q;
    return nat_ret(sc);
}
/* runtime/src/mew_natives.c: the game's find in its string-keyed hash maps, and its memcmp */
extern uint32_t mew_memcmp(const void *a, const void *b, size_t n);
static int32_t nat_memcmp(SeCpu *sc)
{
    sc->r[0] = mew_memcmp((const void *)(uintptr_t)sc->r[1], (const void *)(uintptr_t)sc->r[2], (size_t)sc->r[8]);
    return nat_ret(sc);
}
extern uint64_t *mew_strmap_find(const uint8_t *map, uint64_t *ret, const uint8_t *key, uint64_t hash);
static int32_t nat_strmap_find(SeCpu *sc)
{
    sc->r[0] = (uint64_t)(uintptr_t)mew_strmap_find((const uint8_t *)(uintptr_t)sc->r[1], (uint64_t *)(uintptr_t)sc->r[2],
                                                    (const uint8_t *)(uintptr_t)sc->r[8], sc->r[9]);
    return nat_ret(sc);
}
/* memcpy and memmove, one function in the game */
static int32_t nat_memmove(SeCpu *sc)
{
    sc->r[0] = sc->r[1];
    memmove((void *)(uintptr_t)sc->r[1], (const void *)(uintptr_t)sc->r[2], (size_t)sc->r[8]);
    return nat_ret(sc);
}
/* the sound engine's two hot loops */
extern void mew_snd_gain(float *p, uint32_t n, float g);
extern int mew_snd_mix(uint32_t frames, const float *in, float *out, const float *m);
static SeNtFn64 g_guest_gain, g_guest_mix;
static int32_t nat_snd_gain(SeCpu *sc)
{
    uint32_t n = (uint32_t)sc->r[2];
    float g;
    memcpy(&g, sc->xmm[2], 4);
    /* the game first goes up to a multiple of 16, without looking at n: with fewer than that, its own */
    if (n < (((16 - (sc->r[1] & 15)) >> 2) & 3) && g_guest_gain) return g_guest_gain(sc);
    mew_snd_gain((float *)(uintptr_t)sc->r[1], n, g);
    return nat_ret(sc);
}
static int32_t nat_snd_mix(SeCpu *sc)
{
    const uint64_t *arg = (const uint64_t *)(uintptr_t)sc->r[4];      /* [0] the return address, [1..4] the callee's, then the fifth */
    if (!mew_snd_mix((uint32_t)sc->r[1], (const float *)(uintptr_t)sc->r[9], (float *)(uintptr_t)arg[5], (const float *)(uintptr_t)arg[6]) && g_guest_mix)
        return g_guest_mix(sc);
    return nat_ret(sc);
}
/* libtess2 (mew_tess.c). The fields of the game's object that somebody looks at, or that say what to do: */
enum { TESS_FAILED = 0x08, TESS_NORMAL = 0x0c, TESS_CDT = 0x40, TESS_REVERSE = 0x44, TESS_RULE = 0x48, TESS_POINTS = 0x70,
       TESS_VERT = 0x78, TESS_IDX = 0x80, TESS_NVERT = 0x88, TESS_ELEM = 0x90, TESS_NELEM = 0x98, TESS_ALLOC = 0xa0,
       TESS_FREE = 0xb0, TESS_USER = 0xb8 };
/* A function of the game from inside a replacement: below the shadow space of the caller, with a return address of its own. */
static uint64_t guest_fn(SeCpu *sc, uint64_t fn, uint64_t a, uint64_t b)
{
    uint64_t rsp = sc->r[4], rip = sc->rip;
    sc->r[1] = a;
    sc->r[2] = b;
    sc->r[4] = rsp - 0x30;
    wr64(sc->r[4], 0xE5E2FFD0ull);                      /* RET_HOST in eh64.c */
    w64_jit_call(sc, fn);
    sc->r[4] = rsp;
    sc->rip = rip;
    return sc->r[0];
}
static int32_t nat_tess_add(SeCpu *sc)
{
    uint64_t t = sc->r[1];
    int32_t n = (int32_t)rd32(sc->r[4] + 0x28);
    if (!mew_tess_add(t, rd32(t + TESS_POINTS), (int)rd32(t + TESS_CDT), (int)rd32(t + TESS_REVERSE), (const float *)(uintptr_t)sc->r[8], n))
        wr32(t + TESS_FAILED, 1);
    else if (n > 0) wr32(t + TESS_POINTS, rd32(t + TESS_POINTS) + (uint32_t)n);
    return nat_ret(sc);
}
/* a copy of n bytes in the memory that the game gave to this object, usually an arena of its own */
static int tess_give(SeCpu *sc, uint64_t t, unsigned field, const void *from, uint32_t n)
{
    uint64_t p = guest_fn(sc, rd64(t + TESS_ALLOC), rd64(t + TESS_USER), n);
    wr64(t + field, p);
    if (p) memcpy((void *)(uintptr_t)p, from, n);
    return p != 0;
}
static int32_t nat_tess_run(SeCpu *sc)
{
    static const unsigned old[3] = { TESS_VERT, TESS_ELEM, TESS_IDX };
    uint64_t t = sc->r[1], normal = rd64(sc->r[4] + 0x30);
    uint32_t points = rd32(t + TESS_POINTS);
    struct mew_tess_result r;
    float to[3];
    for (int i = 0; i < 3; i++) if (rd64(t + old[i])) {
        guest_fn(sc, rd64(t + TESS_FREE), rd64(t + TESS_USER), rd64(t + old[i]));
        wr64(t + old[i], 0);
    }
    wr32(t + TESS_POINTS, 0);
    wr32(t + TESS_RULE, 0);
    if (normal) memcpy((void *)(uintptr_t)(t + TESS_NORMAL), (const void *)(uintptr_t)normal, sizeof to);
    memcpy(to, (const void *)(uintptr_t)(t + TESS_NORMAL), sizeof to);
    int ok = mew_tess_run(t, points, to, &r) && !rd32(t + TESS_FAILED);
    if (ok) {
        wr32(t + TESS_NELEM, (uint32_t)r.nelements);
        ok = tess_give(sc, t, TESS_ELEM, r.elements, (uint32_t)r.nelements * 12u);
        if (ok) wr32(t + TESS_NVERT, (uint32_t)r.nvertices);
        ok = ok && tess_give(sc, t, TESS_VERT, r.vertices, (uint32_t)r.nvertices * 8u)
                && tess_give(sc, t, TESS_IDX, r.indices, (uint32_t)r.nvertices * 4u);
        if (!ok) wr32(t + TESS_FAILED, 1);
    }
    mew_tess_done();
    sc->r[0] = (uint64_t)ok;
    return nat_ret(sc);
}
enum { NAT_MALLOC, NAT_REALLOC, NAT_GAIN, NAT_MIX, NAT_COUNT = 12 };
static const struct { size_t va; SeNtFn64 fn; } k_natives[NAT_COUNT] = {
    [NAT_MALLOC] = { offsetof(MewBuild, malloc), nat_malloc },
    [NAT_REALLOC] = { offsetof(MewBuild, realloc), nat_realloc },
    [NAT_GAIN] = { offsetof(MewBuild, snd_gain), nat_snd_gain },
    [NAT_MIX] = { offsetof(MewBuild, snd_mix), nat_snd_mix },
    { offsetof(MewBuild, jmp_malloc), nat_malloc },
    { offsetof(MewBuild, free), nat_free },
    { offsetof(MewBuild, jmp_free), nat_free },
    { offsetof(MewBuild, strmap_find), nat_strmap_find },
    { offsetof(MewBuild, memcmp), nat_memcmp },
    { offsetof(MewBuild, memmove), nat_memmove },
    { offsetof(MewBuild, tess_add), nat_tess_add },             /* both or none: mew_find.c */
    { offsetof(MewBuild, tess_run), nat_tess_run },
};
static uint64_t native_va(int i) { return *(const uint64_t *)((const char *)mew_fast + k_natives[i].va); }   /* 0: not in this build */
/* before w64_jit_init: translated code calls these through the table, where install_natives puts the replacement */
static void announce_natives(void)
{
    if (!mew_fast) return;
    for (int i = 0; i < NAT_COUNT; i++) if (native_va(i)) w64_jit_no_direct(native_va(i));
}
static void install_natives(void)
{
    if (!mew_fast) return;
    if (getenv("W64_ALLOCLOG") || getenv("W64_NO_OVERRIDES")) return;       /* the allocation log hangs from HeapAlloc */
    int n = 0;
    for (int i = 0; i < NAT_COUNT; i++) {
        uint64_t va = native_va(i);
        if (!va || (k_natives[i].fn == nat_malloc && i != NAT_MALLOC && !g_guest_malloc)) continue;
        SeNtFn64 game = (SeNtFn64)(uintptr_t)w64_jit_native(va, k_natives[i].fn);
        if (i == NAT_MALLOC) g_guest_malloc = game;
        if (i == NAT_REALLOC) g_guest_realloc = game;
        if (i == NAT_GAIN) g_guest_gain = game;
        if (i == NAT_MIX) g_guest_mix = game;
        if (game) n++;
    }
    if (n == NAT_COUNT) w64_log("[jit] malloc, free, realloc, memcmp, memcpy, the string-map find, the sound mix and the triangles of the drawings run on the host");
    else w64_log("[jit] %d of %d fast functions run on the host", n, NAT_COUNT);
}

/* Translate a whole Mewgenics.exe into <cache_dir>, before the first start (menu of the app). */
extern void mew_scan_resolve_hooks_from_file(const uint8_t *exe, size_t len);
int mew_pretranslate(const uint8_t *exe, size_t len, const char *cache_dir, int threads,
                     int32_t (*progress)(void *, int32_t, int32_t), void *ctx)
{
    const MewBuild *build = mew_build_of(exe, len);
    if (build) {
        install_hooks(build);
    } else if (len >= 4096) {
        mew_scan_resolve_hooks_from_file(exe, len);
    } else {
        return -2;
    }
    return w64_jit_pretranslate(exe, len, cache_dir, threads, progress, ctx);
}

static int g_jit_ready;

int w64_jit_setup(const char *userdir)
{
    if (!w64_image_base || !w64_image_size) return -1;
    char root_cdir[1100], cdir[1200];
    snprintf(root_cdir, sizeof root_cdir, "%s/jit_cache", userdir && *userdir ? userdir : ".");
    mkdir(root_cdir, 0777);
    if (mew_syms.exe_sha256[0]) {
        snprintf(cdir, sizeof cdir, "%s/%s", root_cdir, mew_syms.exe_sha256);
        mkdir(cdir, 0777);
    } else {
        snprintf(cdir, sizeof cdir, "%s", root_cdir);
    }
    w64_jit_set_log_hook((void *)(uintptr_t)jit_log_cb);
    w64_jit_set_eh_hook((void *)(uintptr_t)w64_jit_eh_call);
    w64_for_each_override(skip_override_cb);
    install_hooks(mew_fast);
    announce_natives();
#ifdef __ANDROID__
    char chk[92] = "";
    __system_property_get("debug.mew.jitcheck", chk);
    if (chk[0] == '1') { setenv("MEW_JIT_CHECK", "1", 1); cdir[0] = 0; w64_log("[jit] checking non-volatile registers"); }
#endif
    if (w64_jit_init(w64_image_base, (const uint8_t *)(uintptr_t)w64_image_base,
                     (size_t)w64_image_size, cdir) != 0) {
        w64_log("[jit] w64_jit_init failed");
        return -1;
    }
    install_natives();
    uint64_t comp = 0, cached = 0;
    w64_jit_stats(&comp, &cached);
    w64_log("[jit] Lazy JIT ready (base %#llx size %#llx, %llu cached functions from %s)",
            (unsigned long long)w64_image_base, (unsigned long long)w64_image_size,
            (unsigned long long)cached, cdir);
    g_jit_ready = 1;
    return 0;
}

static void secpu_init(SeCpu *sc, CPU *c)
{
    sc->dispatch = se_dispatch_bridge;
    sc->cpuid = se_cpuid_cb;
    sc->xgetbv = se_xgetbv_cb;
    sc->call_table = w64_jit_call_table();
    sc->call_limit = 16384;
    sc->step_limit = UINT64_MAX;
    sc->execution_context = c;
    sc->gs_base = (uint64_t)(uintptr_t)w64_teb;     /* the same for the whole life of the thread */
}

int w64_jit_dispatch(CPU *c, uint64_t target)
{
    if (!g_jit_ready) return 0;
    SeCpu apart, *sc = (SeCpu *)c;
    /* The host may be inside a call from the game already (an SDL callback, a TLS callback, a catch funclet): the depth and
     * the error of that one are put back at the end. If an exception leaves through here, w64_jit_eh_call puts its own. */
    int32_t error = SE_OK;
    uint32_t depth = 0;
    if (c->jit_self == c) {
        if (!sc->dispatch) secpu_init(sc, c);
        error = sc->error; depth = sc->call_depth;
        sc->error = SE_OK; sc->call_depth = 0;
        if (!sc->mxcsr) sc->mxcsr = 0x1F80u;
    } else {
        sc = &apart;
        memset(sc, 0, offsetof(SeCpu, return_predictions));
        secpu_init(sc, c);
    }
    sync_w64_to_se(sc, c);

    int32_t rc = w64_jit_call(sc, target);
    sync_se_to_w64(c, sc);
    if (rc != SE_OK) {
        w64_fatal(c, "[jit] execution error rc=%d err=%d target=%#llx rip=%#llx",
                  rc, sc->error, (unsigned long long)target, (unsigned long long)sc->rip);
    }
    sc->error = error; sc->call_depth = depth;
    return 1;
}
#endif /* W64_LAZY_JIT */
