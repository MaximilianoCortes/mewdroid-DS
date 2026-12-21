/*
 * w64_jit.c - Clean-room bridge between the Win64 runtime (CPU / eh64 / HLE / SDL3 / GLES)
 * and the on-device Cranelift ARM64/x86-64 JIT backend (libmewjit.a / jit/).
 *
 * Compiled when W64_LAZY_JIT=1 (zero statically lifted game code in the APK).
 */
#ifdef W64_LAZY_JIT
#define _GNU_SOURCE
#include "w64.h"
#include "mew_scan.h"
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

typedef struct SeCpu SeCpu;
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

/* Rust exports from jit/src/lib.rs */
extern void w64_jit_set_eh_hook(void *eh_call_fn);
extern void w64_jit_set_log_hook(void *log_fn);
extern void w64_jit_skip_va(uint64_t va);
extern void w64_jit_set_entry_hook(void *entry_hook_fn);
extern void w64_jit_hook_va(uint64_t va);
extern const void *w64_jit_call_table(void);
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

/* ---- register sync between w64 CPU and Cranelift SeCpu ---- */
static inline void sync_w64_to_se(SeCpu *sc, const CPU *c)
{
    memcpy(sc->r, &c->rax, 16 * sizeof(uint64_t));
    sc->rip = c->rip;
    uint64_t fl = 2;
    if (c->cf) fl |= 1;
    if (c->pf) fl |= 4;
    if (c->af) fl |= 16;
    if (c->zf) fl |= 64;
    if (c->sf) fl |= 128;
    if (c->of) fl |= 2048;
    sc->flags = fl;
    sc->defined_flags = 0x8D5;
    memcpy(sc->xmm, c->xmm, 16 * 16);
    sc->mxcsr = c->mxcsr ? c->mxcsr : 0x1F80u;
}

static inline void sync_se_to_w64(CPU *c, const SeCpu *sc)
{
    memcpy(&c->rax, sc->r, 16 * sizeof(uint64_t));
    c->rip = sc->rip;
    uint64_t fl = sc->flags;
    c->cf = (fl & 1) != 0;
    c->pf = (fl & 4) != 0;
    c->af = (fl & 16) != 0;
    c->zf = (fl & 64) != 0;
    c->sf = (fl & 128) != 0;
    c->of = (fl & 2048) != 0;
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
    jmp_buf jb;
    uint32_t saved_depth = sc->call_depth;
    uint64_t resume_pc = 0;
    CPU *cpu = (CPU *)sc->execution_context;
    es3_ehframe_t **top = cpu && cpu->hot ? cpu->hot->eh_top : es3_eh_top();
    ef = (es3_ehframe_t){ .prev = *top, .jb = &jb, .func = func_va };       /* es3_eh_push */
    *top = &ef;
    for (;;) {
        if (_setjmp(jb) == 0) {                     /* no signal mask: a system call per guest call otherwise */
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

/* ---- Entry hooks (Steam build 1.1.21239) ----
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

/* Put a cat in (or out of) the adventure box from the game's own thread; see tools/mew_box_patch.py. */
static void box_serve(SeCpu *sc)
{
    if (!mew_syms.va_box_hook || !mew_syms.va_box_move) return;
    uint64_t cat = 0, dest = 0;
    if (!mew_box_take2(sc->r[1], &cat, &dest)) return;
    CPU *c = (CPU *)sc->execution_context;
    if (!c) c = w64_cpu();
    sync_se_to_w64(c, sc);
    CPU c2 = *c;
    c2.rcx = dest;
    c2.rdx = cat;
    c2.rsp = ((c2.rsp - 0x800ull) & ~0xFull) - 8ull;    /* as after a call: rsp % 16 == 8 */
    wr64(c2.rsp, mew_syms.va_box_hook);
    dispatch(&c2, mew_syms.va_box_move);
    mew_box_done(dest, cat, rd64((cat & 0x00FFFFFFFFFFFFFFull) + 0xe8ull) == dest);
}

static int32_t jit_entry_hook(SeCpu *sc, uint64_t va)
{
    uint64_t rcx = sc->r[1];
    if (va == mew_syms.va_log_hook && mew_log_hook) mew_log_hook((const void *)(uintptr_t)sc->r[2]);
    else if (va == mew_syms.va_turn_hook && mew_turn_hook) mew_turn_hook(rcx);
    else if (va == mew_syms.va_housecat_hook && mew_housecat_hook) mew_housecat_hook(rcx);
    else if (va == mew_syms.va_box_hook && mew_box_take2) box_serve(sc);
    else if (va == mew_syms.va_event_hook && mew_event_hook) mew_event_hook(rcx);
    else if (va == mew_syms.va_titulo_hook && mew_titulo_hook) mew_titulo_hook();
    else if (va == mew_syms.va_pausa_hook && mew_pausa_hook) mew_pausa_hook();
    else if (va == mew_syms.va_salir_hook && mew_salir_hook) mew_salir_hook();
    else if ((va == mew_syms.va_nulo_1 || va == mew_syms.va_nulo_2) && !rcx) {
        if (mew_nulo) mew_nulo(va, sc->r[4]);           /* no object: return 0 instead of crashing */
        sc->r[0] = 0;
        sc->rip = rd64(sc->r[4]);
        sc->r[4] += 8;
        return 1;
    }
    return 0;
}

static void install_hooks(void)
{
    if (!mew_log_hook) return;
    uint64_t hooks[] = {
        mew_syms.va_log_hook, mew_syms.va_turn_hook, mew_syms.va_housecat_hook,
        mew_syms.va_box_hook, mew_syms.va_event_hook, mew_syms.va_titulo_hook,
        mew_syms.va_pausa_hook, mew_syms.va_salir_hook, mew_syms.va_nulo_1, mew_syms.va_nulo_2,
    };
    int installed = 0;
    for (size_t i = 0; i < sizeof hooks / sizeof *hooks; i++) {
        if (hooks[i]) {
            if (!installed) w64_jit_set_entry_hook((void *)(uintptr_t)jit_entry_hook);
            w64_jit_hook_va(hooks[i]);
            installed++;
        }
    }
    if (installed) w64_log("[jit] installed %d entry hooks", installed);
}

/* ---- malloc and free of the game's CRT, called straight from translated code ----
 * They only wrap HeapAlloc and HeapFree. Going there takes two or three guest calls, a full register copy each way and
 * the import dispatch. Same heap, so blocks mix freely with HeapAlloc's. */
extern void *w64_heap_alloc(size_t n);
extern void  w64_heap_free(void *p);
static SeNtFn64 g_guest_malloc;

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
static void install_natives(void)
{
    if (getenv("W64_ALLOCLOG") || getenv("W64_NO_OVERRIDES")) return;       /* the allocation log hangs from HeapAlloc */
    int count = 0;
    if (mew_syms.va_malloc) {
        g_guest_malloc = (SeNtFn64)(uintptr_t)w64_jit_native(mew_syms.va_malloc, nat_malloc);
        if (g_guest_malloc) {
            count++;
            if (mew_syms.va_malloc_thunk) { w64_jit_native(mew_syms.va_malloc_thunk, nat_malloc); count++; }
            if (mew_syms.va_free)         { w64_jit_native(mew_syms.va_free, nat_free); count++; }
            if (mew_syms.va_free_thunk)   { w64_jit_native(mew_syms.va_free_thunk, nat_free); count++; }
        }
    }
    if (mew_syms.va_strmap_find) { w64_jit_native(mew_syms.va_strmap_find, nat_strmap_find); count++; }
    if (mew_syms.va_memcmp)      { w64_jit_native(mew_syms.va_memcmp, nat_memcmp); count++; }
    if (count) w64_log("[jit] %d hot native offloads active", count);
}

/* Translate a whole Mewgenics.exe into <cache_dir>, before the first start (menu of the app). */
int mew_pretranslate(const uint8_t *exe, size_t len, const char *cache_dir, int threads,
                     int32_t (*progress)(void *, int32_t, int32_t), void *ctx)
{
    if (len < 4096) return -2;
    mew_scan_resolve_hooks_from_file(exe, len);
    install_hooks();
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
    install_hooks();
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

static __thread SeCpu *t_secpu;

int w64_jit_dispatch(CPU *c, uint64_t target)
{
    if (!g_jit_ready) return 0;
    SeCpu *sc = t_secpu;
    SeCpu local_sc;
    if (!sc) {
        sc = calloc(1, sizeof(SeCpu));
        t_secpu = sc;
    } else {
        /* Nested host->guest callback (e.g. SDL audio callback, TLS callback, catch funclet):
         * use a fresh frame-local SeCpu so outer SeCpu call_depth/error stay intact. */
        memset(&local_sc, 0, offsetof(SeCpu, return_predictions));
        sc = &local_sc;
    }
    sc->dispatch = se_dispatch_bridge;
    sc->cpuid = se_cpuid_cb;
    sc->xgetbv = se_xgetbv_cb;
    sc->call_table = w64_jit_call_table();
    sc->call_limit = 16384;
    sc->step_limit = UINT64_MAX;
    sc->error = SE_OK;
    sc->execution_context = c;
    sc->gs_base = (uint64_t)(uintptr_t)w64_teb;     /* the same for the whole life of the thread */
    sync_w64_to_se(sc, c);

    int32_t rc = w64_jit_call(sc, target);
    sync_se_to_w64(c, sc);
    if (rc != SE_OK) {
        w64_fatal(c, "[jit] execution error rc=%d err=%d target=%#llx rip=%#llx",
                  rc, sc->error, (unsigned long long)target, (unsigned long long)sc->rip);
    }
    return 1;
}
#endif /* W64_LAZY_JIT */
