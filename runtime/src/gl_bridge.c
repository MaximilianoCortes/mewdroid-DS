/*
 * gl_bridge.c - OpenGL boundary: opengl32 imports, wglGetProcAddress, the few
 * GL entry points that need more than argument marshaling, and frame capture.
 *
 * The game renders with desktop GL 3.2 core (GLSL 150) through GLEW. On a
 * desktop host the calls go straight to the host driver. On OpenGL ES hosts
 * (Android) gl_es.c rewrites shaders and the desktop-only calls.
 */
#define _GNU_SOURCE
#include "sdl_bridge.h"
#include <SDL3/SDL.h>
#include <stdlib.h>
#include <string.h>
#include <sched.h>
#include <stdio.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <time.h>
#include <unistd.h>
#include <dlfcn.h>

typedef struct { const char *name; w64_fn fn; } gl_thunk_t;
extern const gl_thunk_t gl_thunks[];
extern const unsigned gl_thunk_count;

const char *w64_current_hostfn(void);
void *gl_host_proc(const char *name)
{
    void *p = (void *)SDL_GL_GetProcAddress(name);
    return p;
}

static w64_fn gl_thunk(const char *name)
{
    int lo = 0, hi = (int)gl_thunk_count - 1;
    while (lo <= hi) {
        int m = (lo + hi) / 2, r = strcmp(name, gl_thunks[m].name);
        if (!r) return gl_thunks[m].fn;
        if (r < 0) hi = m - 1; else lo = m + 1;
    }
    return NULL;
}

uint64_t w64_gl_proc(const char *name)
{
    uint64_t r = w64_hostfn_named("OPENGL32.dll", name);     /* hand-written first */
    if (r) return r;
    w64_fn f = gl_thunk(name);
    if (!f || !gl_host_proc(name)) {
        if (w64_trace >= 2) w64_log("[gl] no entry point %s", name);
        return 0;
    }
    return w64_hostfn(name, f);
}

int w64_glcheck;
void gl_check(const char *n)
{
    static uint32_t (*ge)(void);
    static const char *seen[256];
    static int ns;
    if (!ge) ge = (uint32_t (*)(void))gl_host_proc("glGetError");
    uint32_t e = ge();
    if (!e) return;
    for (int i = 0; i < ns; i++) if (seen[i] == n) return;
    if (ns < 256) seen[ns++] = n;
    w64_log("[gl-err] %s -> %#x", n, e);
}

static void wglGetProcAddress_(CPU *c) { RET(w64_gl_proc(AS(0))); }
static void wglGetCurrentDC_(CPU *c) { RET(0x1234); }

/* ------------------------------------------------------------------ strings */
typedef const uint8_t *(*PFN_glGetString)(uint32_t);
typedef const uint8_t *(*PFN_glGetStringi)(uint32_t, uint32_t);
static void glGetString_(CPU *c)
{
    static PFN_glGetString p;
    if (!p) p = (PFN_glGetString)gl_host_proc("glGetString");
    uint32_t name = AU(0);
    if (w64_gles) {
        if (name == 0x1F02) RET((uintptr_t)"3.3.0 (W64 on OpenGL ES)");          /* GL_VERSION */
        if (name == 0x8B8C) RET((uintptr_t)"3.30");                              /* GL_SHADING_LANGUAGE_VERSION */
    }
    const uint8_t *s = p(name);
    if (w64_trace) w64_log("[gl] glGetString(%#x) = %s", name, s ? (const char *)s : "(null)");
    RET((uintptr_t)s);
}
/* Extensions the guest must not see: W64_HIDE_EXT (comma list) plus, on ES hosts, nothing
 * extra - an ES driver reports ES extension names the desktop game does not look for. */
static int ext_hidden(const char *e)
{
    static int init = 0;
    static const char *h = NULL;
    if (!init) { h = getenv("W64_HIDE_EXT"); init = 1; }
    if (!h || !e) return 0;
    size_t n = strlen(e);
    for (const char *p = h; (p = strstr(p, e)); p += n)
        if ((p == h || p[-1] == ',') && (p[n] == 0 || p[n] == ',')) return 1;
    return 0;
}
static void glGetStringi_(CPU *c)
{
    static PFN_glGetStringi p;
    if (!p) p = (PFN_glGetStringi)gl_host_proc("glGetStringi");
    const uint8_t *s = p(AU(0), AU(1));
    if (AU(0) == 0x1F03 /* GL_EXTENSIONS */ && ext_hidden((const char *)s)) {
        if (w64_trace) w64_log("[gl] hiding %s", s);
        s = (const uint8_t *)"GL_W64_hidden_extension";
    }
    RET((uintptr_t)s);
}

/* ------------------------------------------------------------------ shaders */
typedef void (*PFN_glShaderSource)(uint32_t, int32_t, const char *const *, const int32_t *);
char *w64_gl_translate_shader(const char *src, uint32_t shader);   /* gl_es.c; NULL = unchanged */
static void glShaderSource_(CPU *c)
{
    static PFN_glShaderSource p;
    if (!p) p = (PFN_glShaderSource)gl_host_proc("glShaderSource");
    uint32_t sh = AU(0);
    int32_t n = AI(1);
    const char *const *strs = AP(2);
    const int32_t *lens = AP(3);
    size_t tot = 1;
    for (int i = 0; i < n; i++) tot += lens && lens[i] >= 0 ? (size_t)lens[i] : strlen(strs[i]);
    char *all = malloc(tot), *q = all;
    for (int i = 0; i < n; i++) {
        size_t l = lens && lens[i] >= 0 ? (size_t)lens[i] : strlen(strs[i]);
        memcpy(q, strs[i], l); q += l;
    }
    *q = 0;
    static int dumped, dd_init;
    static const char *dd;
    if (!dd_init) { dd = getenv("W64_SHADER_DUMP"); dd_init = 1; }
    if (dd && dumped < 400) {
        char fn[1024];
        snprintf(fn, sizeof fn, "%s/shader_%03d_%u.glsl", dd, dumped++, sh);
        FILE *f = fopen(fn, "w"); if (f) { fputs(all, f); fclose(f); }
    }
    char *t = w64_gles ? w64_gl_translate_shader(all, sh) : NULL;
    const char *src = t ? t : all;
    p(sh, 1, &src, NULL);
    free(t);
    free(all);
    RETV();
}

/* ------------------------------------------------------------------ debug callback */
typedef void (*GLDEBUGPROC_h)(uint32_t, uint32_t, uint32_t, uint32_t, int32_t, const char *, const void *);
typedef void (*PFN_glDebugMessageCallback)(GLDEBUGPROC_h, const void *);
static uint64_t g_dbg_fn, g_dbg_ud;
static void dbg_tramp(uint32_t src, uint32_t type, uint32_t id, uint32_t sev, int32_t len, const char *msg, const void *ud)
{
    (void)ud;
    if (w64_trace) w64_log("[gl-debug] %s", msg);
    if (g_dbg_fn) {
        uint64_t a[7] = { src, type, id, sev, (uint64_t)(uint32_t)len, (uint64_t)(uintptr_t)msg, g_dbg_ud };
        w64_callv(w64_cpu(), g_dbg_fn, 7, a, 0);
    }
}
static void glDebugMessageCallback_(CPU *c)
{
    const char *nm = w64_current_hostfn();
    PFN_glDebugMessageCallback p = (PFN_glDebugMessageCallback)gl_host_proc(nm);
    g_dbg_fn = A(0); g_dbg_ud = A(1);
    if (p) p(g_dbg_fn ? dbg_tramp : NULL, NULL);
    RETV();
}

/* ------------------------------------------------------------------ frame capture + swap */
typedef void (*PFN_glReadPixels)(int32_t, int32_t, int32_t, int32_t, uint32_t, uint32_t, void *);
typedef void (*PFN_glGetIntegerv)(uint32_t, int32_t *);
typedef void (*PFN_glBindFramebuffer)(uint32_t, uint32_t);
static uint64_t g_frames, g_last_shot_ns, g_t0;
uint64_t w64_frame_count(void) { return g_frames; }

static void capture(SDL_Window *w, const char *path)
{
    static PFN_glReadPixels rp;
    static PFN_glGetIntegerv gi;
    static PFN_glBindFramebuffer bf;
    if (!rp) { rp = (PFN_glReadPixels)gl_host_proc("glReadPixels"); gi = (PFN_glGetIntegerv)gl_host_proc("glGetIntegerv"); bf = (PFN_glBindFramebuffer)gl_host_proc("glBindFramebuffer"); }
    int pw = 0, ph = 0;
    SDL_GetWindowSizeInPixels(w, &pw, &ph);
    if (pw <= 0 || ph <= 0) return;
    int32_t fbo = 0, pack = 0;
    gi(0x8CAA /* GL_READ_FRAMEBUFFER_BINDING */, &fbo);
    gi(0x88ED /* GL_PIXEL_PACK_BUFFER_BINDING */, &pack);
    bf(0x8CA8 /* GL_READ_FRAMEBUFFER */, 0);
    uint8_t *px = malloc((size_t)pw * ph * 4);
    rp(0, 0, pw, ph, 0x1908 /* GL_RGBA */, 0x1401, px);
    bf(0x8CA8, (uint32_t)fbo);
    FILE *f = fopen(path, "wb");
    if (f) {
        fprintf(f, "P6\n%d %d\n255\n", pw, ph);
        uint8_t *row = malloc((size_t)pw * 3);
        for (int y = ph - 1; y >= 0; y--) {
            for (int x = 0; x < pw; x++) memcpy(row + 3 * x, px + 4 * ((size_t)y * pw + x), 3);
            fwrite(row, 3, (size_t)pw, f);
        }
        free(row);
        fclose(f);
    }
    free(px);
}

/* ---- W64_FRAMESTAT=<cap> (the launcher's "Performance report"): every 5 s, where the game thread's time goes ----
 * One [perf] line per window: frame rate, how busy the game thread was (CPU time / wall time), time spent inside
 * SDL_GL_SwapWindow (the driver waiting for the GPU or the display), the whole process's CPU, which cores the game
 * thread ran on and their clock at that moment, and a one-word guess of what held the frame rate back. */
static int g_fstat = -1, g_fcap;
static struct { uint64_t t0, cpu0, pcpu0, frames, swap_ns, swap_max, frame_max, last; uint32_t core[32]; uint64_t sys0; long flt0; } g_fs;
static uint64_t ts_ns(clockid_t id) { struct timespec t; clock_gettime(id, &t); return (uint64_t)t.tv_sec * 1000000000ull + (uint64_t)t.tv_nsec; }
/* The calling thread's time inside the kernel, and its major page faults: memory that had to come back from
 * swap, or from a file while loading. Android
 * swaps to compressed RAM, so on a phone short of memory that work shows up as a busy CPU, not as waiting. */
static uint64_t thread_sys_ns(long *faults)
{
    struct rusage r;
    if (getrusage(RUSAGE_THREAD, &r) != 0) { *faults = 0; return 0; }
    *faults = r.ru_majflt;
    return (uint64_t)r.ru_stime.tv_sec * 1000000000ull + (uint64_t)r.ru_stime.tv_usec * 1000ull;
}
static long cpu_khz(int cpu, const char *what)
{
    char p[96], v[32] = ""; snprintf(p, sizeof p, "/sys/devices/system/cpu/cpu%d/cpufreq/%s", cpu, what);
    FILE *f = fopen(p, "r"); if (!f) return -1;
    if (!fgets(v, sizeof v, f)) v[0] = 0;
    fclose(f); return v[0] ? atol(v) : -1;
}
static void fstat_start(uint64_t now)
{
    const char *e = getenv("W64_FRAMESTAT");
    g_fstat = e && *e && strcmp(e, "0") != 0;
    if (!g_fstat) return;
    g_fcap = atoi(e);
    char b[512]; size_t o = 0; int n = 0;
    for (int i = 0; i < 32 && o < sizeof b - 24; i++) {
        long k = cpu_khz(i, "cpuinfo_max_freq");
        if (k < 0) continue;
        o += (size_t)snprintf(b + o, sizeof b - o, " %d:%ld", i, k / 1000); n++;
    }
    w64_log("[perf] report on (cap %d); %ld cores online, max MHz per core:%s", g_fcap, sysconf(_SC_NPROCESSORS_ONLN), n ? b : " (not readable)");
    g_fs.t0 = g_fs.last = now; g_fs.cpu0 = ts_ns(CLOCK_THREAD_CPUTIME_ID); g_fs.pcpu0 = ts_ns(CLOCK_PROCESS_CPUTIME_ID);
    g_fs.sys0 = thread_sys_ns(&g_fs.flt0);
}
static void fstat_frame(uint64_t now)
{
    int core = sched_getcpu();
    if (core >= 0 && core < 32) g_fs.core[core]++;
    uint64_t ft = now - g_fs.last; g_fs.last = now;
    if (ft > g_fs.frame_max) g_fs.frame_max = ft;
    g_fs.frames++;
    uint64_t wall = now - g_fs.t0;
    if (wall < 5000000000ull) return;
    uint64_t cpu = ts_ns(CLOCK_THREAD_CPUTIME_ID), pcpu = ts_ns(CLOCK_PROCESS_CPUTIME_ID);
    double fps = g_fs.frames * 1e9 / (double)wall, busy = 100.0 * (double)(cpu - g_fs.cpu0) / (double)wall;
    double proc = 100.0 * (double)(pcpu - g_fs.pcpu0) / (double)wall;
    double frame = (double)wall / 1e6 / (double)g_fs.frames, swap = (double)g_fs.swap_ns / 1e6 / (double)g_fs.frames;
    long flt; uint64_t sys = thread_sys_ns(&flt);
    double kern = 100.0 * (double)(sys - g_fs.sys0) / (double)wall, pageins = (double)(flt - g_fs.flt0) / (double)g_fs.frames;
    char cores[256]; size_t o = 0;
    for (int i = 0; i < 32 && o < sizeof cores - 32; i++) {
        if (!g_fs.core[i]) continue;
        long k = cpu_khz(i, "scaling_cur_freq");
        o += (size_t)snprintf(cores + o, sizeof cores - o, " %d:%d%%@%ld", i, (int)(100 * g_fs.core[i] / g_fs.frames), k > 0 ? k / 1000 : 0);
    }
    const char *limit = g_fcap > 0 && fps >= g_fcap * 0.95 ? "cap"           /* nothing to fix: it holds the cap */
                      : busy >= 80.0 ? "cpu"                                 /* the game thread never rests */
                      : swap >= frame * 0.35 ? "gpu" : "wait";               /* the driver holds it / it waits on something else */
    w64_log("[perf] %.1f fps | limit %s | game thread %.0f%% busy (%.0f%% in the kernel, %.1f page-ins a frame) | process CPU %.0f%% | frame %.1f ms avg, %.1f worst | swap %.1f ms avg, %.1f worst | cores (share@MHz):%s",
            fps, limit, busy, kern, pageins, proc, frame, (double)g_fs.frame_max / 1e6, swap, (double)g_fs.swap_max / 1e6, o ? cores : " ?");
    memset(&g_fs, 0, sizeof g_fs);
    g_fs.t0 = g_fs.last = now; g_fs.cpu0 = cpu; g_fs.pcpu0 = pcpu; g_fs.sys0 = sys; g_fs.flt0 = flt;
}

/* ---- Performance hint (Android 13+, ADPF) + Thermal Headroom feedback ----
 * A hint session tells Android, every frame, how much CPU the game thread used against the
 * frame budget (1 s / frame cap). We target 95% of the budget so Snapdragon 8 Gen 2 DVFS stays
 * on low-voltage energy-efficient OPPs whenever frame CPU work is well under budget, while
 * smoothly relaxing to 103% if AThermal headroom >= 0.82 to avoid thermal throttling cliffs.
 * W64_NO_HINT=1 turns it off. */
static struct {
    int state;
    void *s;
    void *tm;
    int (*report)(void *, int64_t);
    int (*update_target)(void *, int64_t);
    float (*thermal_headroom)(void *, int32_t);
    uint64_t cpu_last;
    uint64_t report_next_ns;
    uint64_t pref_ns;
    int64_t  work_max;
    uint64_t thermal_next_ns;
    int target_fps;
    int pending_fps;
    int thermal_relaxed;
    int64_t cur_target_ns;
} g_hint;

void w64_hint_set_target_fps(int fps)
{
    if (fps < 20) fps = 20;
    if (fps > 144) fps = 144;
    g_hint.pending_fps = fps;
}

static void hint_apply_target(void)
{
    if (!g_hint.s || !g_hint.update_target) return;
    int fps = g_hint.target_fps > 0 ? g_hint.target_fps : 60;
    int pct = g_hint.thermal_relaxed ? 103 : 95;
    int64_t target_ns = (1000000000ll / fps) * pct / 100;
    if (target_ns != g_hint.cur_target_ns) {
        g_hint.update_target(g_hint.s, target_ns);
        g_hint.cur_target_ns = target_ns;
        w64_log("[hint] target updated: %d fps (%.2f ms, thermal_relax=%d)",
                fps, (double)target_ns / 1e6, g_hint.thermal_relaxed);
    }
}

static void hint_frame(uint64_t now_ns)
{
    if (g_hint.state < 0) return;
    if (g_hint.state == 0) {
        g_hint.state = -1;
        if (getenv("W64_NO_HINT")) { w64_log("[hint] off (W64_NO_HINT)"); return; }
        void *lib = dlopen("libandroid.so", RTLD_NOW);
        void *(*mgr)(void) = lib ? (void *(*)(void))dlsym(lib, "APerformanceHint_getManager") : NULL;
        void *(*make)(void *, const int32_t *, size_t, int64_t) =
            lib ? (void *(*)(void *, const int32_t *, size_t, int64_t))dlsym(lib, "APerformanceHint_createSession") : NULL;
        g_hint.report = lib ? (int (*)(void *, int64_t))dlsym(lib, "APerformanceHint_reportActualWorkDuration") : NULL;
        g_hint.update_target = lib ? (int (*)(void *, int64_t))dlsym(lib, "APerformanceHint_updateTargetWorkDuration") : NULL;
        void *(*tm_acq)(void) = lib ? (void *(*)(void))dlsym(lib, "AThermal_acquireManager") : NULL;
        g_hint.thermal_headroom = lib ? (float (*)(void *, int32_t))dlsym(lib, "AThermal_getThermalHeadroom") : NULL;
        if (!mgr || !make || !g_hint.report) { w64_log("[hint] no performance hints on this system (needs Android 13+)"); return; }
        const char *e = getenv("W64_FRAME_CAP");
        int cap = g_hint.pending_fps > 0 ? g_hint.pending_fps : (e ? atoi(e) : 0);
        if (cap <= 0) cap = 60;
        g_hint.target_fps = cap;
        int64_t init_ns = (1000000000ll / cap) * 95 / 100;
        int32_t tid = (int32_t)syscall(SYS_gettid);
        void *m = mgr();
        int64_t (*rate)(void *) = (int64_t (*)(void *))dlsym(lib, "APerformanceHint_getPreferredUpdateRateNanos");
        long long pref = m && rate ? (long long)rate(m) : 0;
        g_hint.s = m ? make(m, &tid, 1, init_ns) : NULL;
        if (!g_hint.s) {
            w64_log("[hint] no performance hint session: %s (manager %s, preferred rate %lld ns, thread %d, target %lld ns)",
                    !m ? "Android gave no hint manager" : pref < 0 ? "this phone's system does not support them" : "Android refused it",
                    m ? "ok" : "none", pref, (int)tid, (long long)init_ns);
            return;
        }
        if (tm_acq && g_hint.thermal_headroom) g_hint.tm = tm_acq();
        g_hint.cur_target_ns = init_ns;
        g_hint.pref_ns = (pref > 0 && pref < 100000000ll) ? (uint64_t)pref : 0;
        g_hint.cpu_last = ts_ns(CLOCK_THREAD_CPUTIME_ID);
        g_hint.report_next_ns = now_ns + g_hint.pref_ns;
        g_hint.thermal_next_ns = now_ns + 30000000000ull;
        g_hint.state = 1;
        w64_log("[hint] ADPF active on game thread: %d fps (%.2f ms target, pref=%.1f ms, thermal_api=%d)",
                cap, (double)init_ns / 1e6, (double)g_hint.pref_ns / 1e6, g_hint.tm != NULL);
        return;
    }
    if (g_hint.pending_fps > 0 && g_hint.pending_fps != g_hint.target_fps) {
        g_hint.target_fps = g_hint.pending_fps;
        hint_apply_target();
    }
    if (g_hint.tm && g_hint.thermal_headroom && now_ns >= g_hint.thermal_next_ns) {
        g_hint.thermal_next_ns = now_ns + 30000000000ull;
        float hr = g_hint.thermal_headroom(g_hint.tm, 10);
        if (hr == hr && hr >= 0.0f) { /* !NaN */
            if (!g_hint.thermal_relaxed && hr >= 0.82f) {
                g_hint.thermal_relaxed = 1;
                hint_apply_target();
            } else if (g_hint.thermal_relaxed && hr <= 0.68f) {
                g_hint.thermal_relaxed = 0;
                hint_apply_target();
            }
        }
    }
    uint64_t cpu = ts_ns(CLOCK_THREAD_CPUTIME_ID);
    int64_t work = (int64_t)(cpu - g_hint.cpu_last);
    g_hint.cpu_last = cpu;
    if (work > g_hint.work_max) g_hint.work_max = work;
    /* Report immediately if work exceeds 80% of target budget, otherwise respect ADPF preferred update rate
     * to avoid hammering PowerHAL Binder IPC on 90 Hz / 120 Hz frames. */
    if (g_hint.work_max > 0 && (now_ns >= g_hint.report_next_ns || g_hint.work_max >= (g_hint.cur_target_ns * 4) / 5)) {
        g_hint.report(g_hint.s, g_hint.work_max);
        g_hint.work_max = 0;
        g_hint.report_next_ns = now_ns + g_hint.pref_ns;
    }
}

static volatile int g_gl_trim_req = 0;
void w64_request_gl_trim(void) { __atomic_store_n(&g_gl_trim_req, 1, __ATOMIC_RELEASE); }

void w64_input_tick(SDL_Window *w, uint64_t frame, double secs);   /* host input script */
/* end of every frame, on the game's own thread: the second-screen panel asks the game for its numbers here */
extern void mew_frame_hook(CPU *c) __attribute__((weak));
extern CPU *volatile w64_render_cpu;   /* core.c: the profiler splits this thread out */
extern volatile pid_t w64_render_tid;
static void SDL_GL_SwapWindow_(CPU *c)
{
    if (w64_render_cpu != c) { w64_render_tid = (pid_t)syscall(SYS_gettid); w64_render_cpu = c; }
    if (mew_frame_hook) mew_frame_hook(c);
    SDL_Window *w = AP(0);
    uint64_t now = w64_now_ns();
    if (!g_t0) g_t0 = now;
    g_frames++;
    static int shot_init = 0;
    static const char *shot_dir = NULL;
    static double shot_every = 5.0;
    if (!shot_init) {
        shot_dir = getenv("W64_SHOT_DIR");
        const char *se = getenv("W64_SHOT_EVERY");
        if (se && *se) shot_every = atof(se);
        shot_init = 1;
    }
    if (__builtin_expect(shot_dir != NULL, 0)) {
        if (!g_last_shot_ns || (double)(now - g_last_shot_ns) / 1e9 >= shot_every) {
            char p[1024];
            snprintf(p, sizeof p, "%s/f%06llu_%05.1fs.ppm", shot_dir, (unsigned long long)g_frames, (double)(now - g_t0) / 1e9);
            mkdir(shot_dir, 0777);
            capture(w, p);
            g_last_shot_ns = now;
            w64_log("[shot] %s", p);
        }
        /* on-demand capture: create $W64_SHOT_DIR/req, get $W64_SHOT_DIR/req.ppm */
        if ((g_frames % 10) == 0) {
            char rq[1024], out[1024];
            snprintf(rq, sizeof rq, "%s/req", shot_dir);
            if (access(rq, F_OK) == 0) {
                snprintf(out, sizeof out, "%s/req.ppm.tmp", shot_dir);
                capture(w, out);
                char fin[1024];
                snprintf(fin, sizeof fin, "%s/req.ppm", shot_dir);
                rename(out, fin);
                unlink(rq);
            }
        }
    }
    if (g_fstat < 0) fstat_start(now);
    if (w64_trace || g_fstat) {
        static uint64_t fps_t, fps_n;
        fps_n++;
        if (!fps_t) fps_t = now;
        if (now - fps_t >= 5000000000ull) {
            w64_log("[fps] %.1f (frame %llu)", fps_n * 1e9 / (double)(now - fps_t), (unsigned long long)g_frames);
            fps_t = now; fps_n = 0;
        }
    }
    { void w64_slotstat_report(uint64_t); static uint64_t f0; if (g_frames - f0 >= 300) { w64_slotstat_report(g_frames - f0); f0 = g_frames; } }
    { void w64_apply_render_size(SDL_Window *); if ((g_frames % 60) == 1) w64_apply_render_size(w); }
    w64_input_tick(w, g_frames, (double)(now - g_t0) / 1e9);
    if ((g_frames % 60) == 1) { void w64_sdl_tam_caduca(void); w64_sdl_tam_caduca(); }
    hint_frame(now);
    int trim_req = __builtin_expect(__atomic_load_n(&g_gl_trim_req, __ATOMIC_ACQUIRE), 0)
        ? __atomic_exchange_n(&g_gl_trim_req, 0, __ATOMIC_ACQ_REL) : 0;
    if (__builtin_expect(g_frames == 1200 || trim_req, 0)) {
        extern size_t w64_arena_trim(int aggressive) __attribute__((weak));
        extern void w64_gl_es_trim_scratch(void) __attribute__((weak));
        extern void mew_tess_trim(void) __attribute__((weak));
        if (g_frames == 1200 && w64_arena_trim) w64_arena_trim(0);
        if (w64_gl_es_trim_scratch) w64_gl_es_trim_scratch();
        if (mew_tess_trim) mew_tess_trim();
    }
    extern int w64_frameskip_should_skip(uint64_t frame_no, uint64_t now_ns, int has_shot_dir) __attribute__((weak));
    extern int w64_frameskip_fbo0_cleared(void) __attribute__((weak));
    extern void w64_frameskip_end_frame(void) __attribute__((weak));
    extern void w64_gles_discard_default_all(void) __attribute__((weak));
    static uint64_t g_last_swap_done_ns = 0;
    static uint64_t g_fs_skipped_win = 0, g_fs_win_f0 = 0;
    int skip = w64_frameskip_should_skip ? w64_frameskip_should_skip(g_frames, now, shot_dir != NULL) : 0;
    if (__builtin_expect(skip > 0, 0)) {
        if (w64_frameskip_fbo0_cleared && w64_frameskip_fbo0_cleared() && w64_gles_discard_default_all) {
            w64_gles_discard_default_all();
        } else {
            void w64_gles_discard_default_ds(void);
            w64_gles_discard_default_ds();
        }
        if (w64_frameskip_end_frame) w64_frameskip_end_frame();
        { void w64_glstate_forget(void); w64_glstate_forget(); }
        { extern void w64_gl_es_forget(void) __attribute__((weak)); if (w64_gl_es_forget) w64_gl_es_forget(); }
        g_fs_skipped_win++;
        int cap = g_hint.pending_fps > 0 ? g_hint.pending_fps
                : (g_hint.target_fps > 0 ? g_hint.target_fps : (g_fcap > 0 ? g_fcap : 60));
        uint64_t period_ns = 1000000000ull / (uint64_t)(cap > 0 ? cap : 60);
        uint64_t wake_ns = (g_last_swap_done_ns > 0 ? g_last_swap_done_ns : now) + period_ns;
        if (wake_ns > now + 200000ull) {
            struct timespec ts = { (time_t)(wake_ns / 1000000000ull), (long)(wake_ns % 1000000000ull) };
            clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &ts, NULL);
        }
        g_last_swap_done_ns = w64_now_ns();
        if (g_fstat) fstat_frame(now);
        if ((g_fstat || getenv("W64_GLSTAT")) && g_frames - g_fs_win_f0 >= 300) {
            w64_log("[frameskip] skipped %llu of %llu frames",
                    (unsigned long long)g_fs_skipped_win, (unsigned long long)(g_frames - g_fs_win_f0));
            g_fs_skipped_win = 0; g_fs_win_f0 = g_frames;
        }
        RET(1);
    }
    if (w64_frameskip_end_frame) w64_frameskip_end_frame();
    { void w64_glstate_forget(void); w64_glstate_forget(); }
    { extern void w64_gl_es_forget(void) __attribute__((weak)); if (w64_gl_es_forget) w64_gl_es_forget(); }
    { void w64_gles_discard_default_ds(void); w64_gles_discard_default_ds(); }
    if (!g_fstat) {
        bool r = SDL_GL_SwapWindow(w);
        g_last_swap_done_ns = w64_now_ns();
        RET(r);
    }
    fstat_frame(now);
    uint64_t s0 = w64_now_ns();
    bool r = SDL_GL_SwapWindow(w);
    uint64_t s1 = w64_now_ns();
    g_last_swap_done_ns = s1;
    uint64_t s = s1 - s0;
    g_fs.swap_ns += s; if (s > g_fs.swap_max) g_fs.swap_max = s;
    if (g_frames - g_fs_win_f0 >= 300 && g_fs_skipped_win > 0) {
        w64_log("[frameskip] skipped %llu of %llu frames",
                (unsigned long long)g_fs_skipped_win, (unsigned long long)(g_frames - g_fs_win_f0));
        g_fs_skipped_win = 0; g_fs_win_f0 = g_frames;
    }
    RET(r);
}

/* ------------------------------------------------------------------ opengl32 imports */
static const char *g_gl11[] = {
    "glDisable", "glCopyTexSubImage2D", "glGetIntegerv", "glStencilMask", "glClearColor", "glClear", "glLineWidth",
    "glPointSize", "glTexParameteri", "glBindTexture", "glDeleteTextures", "glEnable", "glPixelStorei", "glTexImage2D",
    "glViewport", "glBlendFunc", "glDrawArrays", "glPolygonMode", "glColorMask", "glDepthMask", "glStencilFunc",
    "glStencilOp", "glScissor", "glGenTextures", NULL
};
static w64_export_t g_gl_exports[64];

static const w64_export_t gl_manual[] = {
    { "OPENGL32.dll", "wglGetProcAddress", wglGetProcAddress_ },
    { "OPENGL32.dll", "wglGetCurrentDC", wglGetCurrentDC_ },
    { "OPENGL32.dll", "glGetString", glGetString_ },
    { "OPENGL32.dll", "glGetStringi", glGetStringi_ },
    { "OPENGL32.dll", "glShaderSource", glShaderSource_ },
    { "OPENGL32.dll", "glDebugMessageCallback", glDebugMessageCallback_ },
    { "OPENGL32.dll", "glDebugMessageCallbackARB", glDebugMessageCallback_ },
    { "OPENGL32.dll", "glDebugMessageCallbackKHR", glDebugMessageCallback_ },
    { "w64sdl.dll", "SDL_GL_SwapWindow", SDL_GL_SwapWindow_ },
    { 0 }
};



__attribute__((constructor)) static void gl_bridge_init(void)
{
    w64_register(gl_manual);
    int k = 0;
    for (int i = 0; g_gl11[i]; i++) {
        w64_fn f = gl_thunk(g_gl11[i]);
        if (f) { g_gl_exports[k].dll = "OPENGL32.dll"; g_gl_exports[k].name = g_gl11[i]; g_gl_exports[k].fn = f; k++; }
    }
    g_gl_exports[k].name = NULL;
    w64_register(g_gl_exports);
}

extern void w64_gl_es_on_context(void) __attribute__((weak));
void w64_gl_on_context(void)
{
    { void w64_glstate_forget(void); w64_glstate_forget(); }
    if (w64_gl_es_on_context) w64_gl_es_on_context();
    static int once;
    if (once++) return;
    PFN_glGetString p = (PFN_glGetString)gl_host_proc("glGetString");
    if (p) w64_log("[gl] context: %s | %s | %s | GLSL %s", p(0x1F00), p(0x1F01), p(0x1F02), p(0x8B8C));
}
