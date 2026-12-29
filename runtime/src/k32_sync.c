/*
 * k32_sync.c - kernel32: heaps, virtual memory, critical sections, SRW locks,
 * condition variables, init-once, events/mutexes/semaphores, waits, threads,
 * TLS/FLS, SLists, thread pool work, time.
 */
#define _GNU_SOURCE
#include "w64_pool.h"
#include "w64.h"
#include "mew_scan.h"
#include <errno.h>
#include <pthread.h>
#include <sched.h>
#include <setjmp.h>
#include <stdatomic.h>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>

#define TRUE_ 1
#define WAIT_OBJECT_0   0u
#define WAIT_TIMEOUT    0x102u
#define WAIT_FAILED     0xFFFFFFFFu
#define INFINITE_       0xFFFFFFFFu
#define ERROR_INVALID_HANDLE 6
#define ERROR_NOT_ENOUGH_MEMORY 8
#define ERROR_ALREADY_EXISTS 183

uint64_t w64_thread_id(void);

/* ------------------------------------------------------------------ heap */
#define QUAR_MAX_BLOCK 4096u    /* largest block of the per-thread quarantine and cache */
/* 16-byte header holding the size, so HeapSize/HeapReAlloc are exact and the
 * returned block stays 16-aligned like the Win64 heap. */
#define HHDR 16
/* Tail slack: guest code reads a few bytes past its buffers (bit readers fetching whole words).
 * Harmless on the Windows heap; Android's allocator puts guard pages behind large blocks. */
#define HTAIL(n) ((n) >= 1024 ? 64 : 0)
/* What a block outside the arena really takes: the size rounded up to 16, so any two blocks of one size class
 * (HCLS) are interchangeable and a freed one can be handed out again as it is (tcache below). */
#define HCLS(n)  (((n) + 15) >> 4)
#define HROUND(n) (HCLS(n) << 4)
#define HBLK(n)  (HROUND(n) + HHDR + HTAIL(HROUND(n)))
/* ---- big blocks in a memfd arena (W64_LOWMEM; default on Android) ----
 * Samsung kills a foreground app above ~4 GB of *anonymous* memory; shared memory pages are
 * accounted separately, are still swappable, and never touch the flash like a file would.
 * Page runs of 64 KB granules, first fit, coalescing free list; freed runs are punched out so
 * the pages go back to the system at once. */
#include <sys/syscall.h>
#include <linux/falloc.h>
#include <fcntl.h>
#define GRAN      (64u << 10)
#define ARENA     (48ull << 30)
static uint8_t *g_arena;
static int g_arena_fd = -1, g_arena_state;      /* 0 = untried, 1 = on, -1 = off */
static struct run { uint64_t start, len; } *g_free;
static int g_nfree, g_capfree;
static pthread_mutex_t g_arena_mu = PTHREAD_MUTEX_INITIALIZER;
static uint64_t g_arena_live;
/* Dynamic memory profile based on device physical RAM (sysconf(_SC_PHYS_PAGES)):
 * Low (<6 GB): 16 MB warm cache, 64 KB arena cutoff, 256 KB per-thread tcache
 * Mid (6-10 GB): 48 MB warm cache, 128 KB arena cutoff, 512 KB per-thread tcache
 * High (>=10 GB, e.g. AYN Thor 12/16 GB): 128 MB warm cache, 256 KB arena cutoff, 1024 KB tcache */
#define WARM_CAP_SLOTS 64
static size_t g_big_min = (64u << 10);
static int g_warm_max_slots = 16;
static uint64_t g_warm_max_run = (2u << 20);
static uint64_t g_warm_max_total = (16u << 20);
static size_t g_tc_max_bytes = (256u << 10);
static int g_mem_profile_init = 0;
static struct run g_warm[WARM_CAP_SLOTS];
static int g_nwarm;
static uint64_t g_warm_bytes;

static void init_mem_profile(void)
{
    if (g_mem_profile_init) return;
    g_mem_profile_init = 1;
    long pages = sysconf(_SC_PHYS_PAGES);
    long psize = sysconf(_SC_PAGE_SIZE);
    uint64_t ram_mb = (pages > 0 && psize > 0) ? ((uint64_t)pages * (uint64_t)psize) >> 20 : 0;
    const char *tier = "low";
    if (ram_mb >= 10000) {
        tier = "high";
        g_big_min = (256u << 10);
        g_warm_max_slots = 64;
        g_warm_max_run = (16u << 20);
        g_warm_max_total = (128u << 20);
        g_tc_max_bytes = (1024u << 10);
    } else if (ram_mb >= 6000) {
        tier = "mid";
        g_big_min = (128u << 10);
        g_warm_max_slots = 32;
        g_warm_max_run = (4u << 20);
        g_warm_max_total = (48u << 20);
        g_tc_max_bytes = (512u << 10);
    }
    w64_log("[mem] detected %llu MB RAM -> profile=%s (warm=%llu MB/%d slots, big_min=%zu KB, tcache=%zu KB)",
            (unsigned long long)ram_mb, tier, (unsigned long long)(g_warm_max_total >> 20),
            g_warm_max_slots, g_big_min >> 10, g_tc_max_bytes >> 10);
}

static int arena_on(void)
{
    int st = __atomic_load_n(&g_arena_state, __ATOMIC_ACQUIRE);
    if (st) return st > 0;
    pthread_mutex_lock(&g_arena_mu);
    if (!(st = g_arena_state)) {
        init_mem_profile();
        const char *e = getenv("W64_LOWMEM");
#ifdef __ANDROID__
        int want = !e || atoi(e) != 0;
#else
        int want = e && atoi(e) != 0;
#endif
        st = -1;
        if (want) {
            int fd = (int)syscall(__NR_memfd_create, "w64heap", 0u);
            if (fd >= 0 && ftruncate(fd, (off_t)ARENA) == 0) {
                void *b = mmap(NULL, ARENA, PROT_READ | PROT_WRITE, MAP_SHARED | MAP_NORESERVE, fd, 0);
                if (b != MAP_FAILED) {
                    __atomic_store_n(&g_arena, (uint8_t *)b, __ATOMIC_RELAXED); g_arena_fd = fd; st = 1;
                    g_capfree = 1024; g_free = malloc(sizeof *g_free * (size_t)g_capfree);
                    g_free[0].start = 0; g_free[0].len = ARENA / GRAN; g_nfree = 1;
                    w64_log("[lowmem] big allocations (>= %zu KB) in a %llu GB memfd arena", g_big_min >> 10, (unsigned long long)(ARENA >> 30));
                }
            }
            if (st < 0) w64_log("[lowmem] memfd arena unavailable (%s)", strerror(errno));
        }
        __atomic_store_n(&g_arena_state, st, __ATOMIC_RELEASE);
    }
    pthread_mutex_unlock(&g_arena_mu);
    return st > 0;
}
static int in_arena(const void *p)
{
    const uint8_t *a = __atomic_load_n(&g_arena, __ATOMIC_RELAXED);
    return a && (const uint8_t *)p >= a && (const uint8_t *)p < a + ARENA;
}
static void arena_put_free_locked(uint64_t st, uint64_t len)
{
    int i = 0;
    while (i < g_nfree && g_free[i].start < st) i++;
    if (g_nfree + 1 > g_capfree) { g_capfree *= 2; g_free = realloc(g_free, sizeof *g_free * (size_t)g_capfree); }
    memmove(&g_free[i + 1], &g_free[i], sizeof *g_free * (size_t)(g_nfree - i));
    g_free[i].start = st; g_free[i].len = len; g_nfree++;
    if (i + 1 < g_nfree && g_free[i].start + g_free[i].len == g_free[i + 1].start) {
        g_free[i].len += g_free[i + 1].len;
        memmove(&g_free[i + 1], &g_free[i + 2], sizeof *g_free * (size_t)(g_nfree - i - 2)); g_nfree--;
    }
    if (i > 0 && g_free[i - 1].start + g_free[i - 1].len == g_free[i].start) {
        g_free[i - 1].len += g_free[i].len;
        memmove(&g_free[i], &g_free[i + 1], sizeof *g_free * (size_t)(g_nfree - i - 1)); g_nfree--;
    }
}
static void *arena_alloc(size_t bytes, int zero)
{
    uint64_t need = (bytes + GRAN - 1) / GRAN;
    pthread_mutex_lock(&g_arena_mu);
    /* First try an exact-size warm run (already mapped in RAM, zero page faults). */
    for (int i = g_nwarm - 1; i >= 0; i--) {
        if (g_warm[i].len == need) {
            uint64_t st = g_warm[i].start;
            g_warm_bytes -= need * GRAN;
            g_warm[i] = g_warm[--g_nwarm];
            g_arena_live += need * GRAN;
            pthread_mutex_unlock(&g_arena_mu);
            uint8_t *p = g_arena + st * GRAN;
            if (zero) memset(p, 0, bytes);
            return p;
        }
    }
    for (int i = 0; i < g_nfree; i++)
        if (g_free[i].len >= need) {
            uint64_t st = g_free[i].start;
            g_free[i].start += need; g_free[i].len -= need;
            if (!g_free[i].len) { memmove(&g_free[i], &g_free[i + 1], sizeof *g_free * (size_t)(g_nfree - i - 1)); g_nfree--; }
            g_arena_live += need * GRAN;
            pthread_mutex_unlock(&g_arena_mu);
            return g_arena + st * GRAN;
        }
    pthread_mutex_unlock(&g_arena_mu);
    return NULL;
}
static void arena_free(void *p, size_t bytes)
{
    uint64_t st = (uint64_t)((uint8_t *)p - g_arena) / GRAN, len = (bytes + GRAN - 1) / GRAN;
    uint64_t rbytes = len * GRAN;
    uint64_t punch_st = st, punch_len = len;
    int do_punch = 1;
    pthread_mutex_lock(&g_arena_mu);
    g_arena_live -= rbytes;
    if (rbytes <= g_warm_max_run) {
        if (g_nwarm < g_warm_max_slots && g_warm_bytes + rbytes <= g_warm_max_total) {
            g_warm[g_nwarm].start = st; g_warm[g_nwarm].len = len; g_nwarm++;
            g_warm_bytes += rbytes;
            do_punch = 0;
        } else if (g_nwarm > 0 && g_warm_bytes - g_warm[0].len * GRAN + rbytes <= g_warm_max_total) {
            /* Evict oldest warm slot and keep this fresher run warm */
            punch_st = g_warm[0].start; punch_len = g_warm[0].len;
            g_warm_bytes = g_warm_bytes - punch_len * GRAN + rbytes;
            memmove(&g_warm[0], &g_warm[1], sizeof g_warm[0] * (size_t)(g_nwarm - 1));
            g_warm[g_nwarm - 1].start = st; g_warm[g_nwarm - 1].len = len;
        }
    }
    if (!do_punch) { pthread_mutex_unlock(&g_arena_mu); return; }
    pthread_mutex_unlock(&g_arena_mu);
    fallocate(g_arena_fd, FALLOC_FL_PUNCH_HOLE | FALLOC_FL_KEEP_SIZE, (off_t)(punch_st * GRAN), (off_t)(punch_len * GRAN));
    pthread_mutex_lock(&g_arena_mu);
    arena_put_free_locked(punch_st, punch_len);
    pthread_mutex_unlock(&g_arena_mu);
}
uint64_t w64_arena_live(void) { return g_arena_live; }

/* Release idle warm memfd arena pages back to the OS via FALLOC_FL_PUNCH_HOLE.
 * aggressive=0: settle down to a 32 MB steady-state warm working set (after boot & House load).
 * aggressive=1: release all idle warm runs (Android onTrimMemory / background / lid-close). */
size_t w64_arena_trim(int aggressive)
{
    if (__atomic_load_n(&g_arena_state, __ATOMIC_ACQUIRE) <= 0 || g_arena_fd < 0) return 0;
    uint64_t keep_budget = aggressive ? 0ull : (32ull << 20);
    struct run drop[WARM_CAP_SLOTS];
    int ndrop = 0;
    uint64_t reclaimed = 0;

    pthread_mutex_lock(&g_arena_mu);
    while (g_nwarm > 0 && g_warm_bytes > keep_budget && ndrop < WARM_CAP_SLOTS) {
        /* Evict oldest warm runs first (FIFO) */
        drop[ndrop++] = g_warm[0];
        uint64_t rb = g_warm[0].len * GRAN;
        g_warm_bytes -= rb;
        reclaimed += rb;
        g_nwarm--;
        if (g_nwarm > 0) memmove(&g_warm[0], &g_warm[1], sizeof g_warm[0] * (size_t)g_nwarm);
    }
    pthread_mutex_unlock(&g_arena_mu);

    for (int i = 0; i < ndrop; i++) {
        fallocate(g_arena_fd, FALLOC_FL_PUNCH_HOLE | FALLOC_FL_KEEP_SIZE,
                  (off_t)(drop[i].start * GRAN), (off_t)(drop[i].len * GRAN));
    }
    if (ndrop > 0) {
        pthread_mutex_lock(&g_arena_mu);
        for (int i = 0; i < ndrop; i++) arena_put_free_locked(drop[i].start, drop[i].len);
        pthread_mutex_unlock(&g_arena_mu);
        w64_log("[mem] arena trim (aggressive=%d): reclaimed %llu MB (%d runs, warm left %llu MB)",
                aggressive, (unsigned long long)(reclaimed >> 20), ndrop,
                (unsigned long long)(g_warm_bytes >> 20));
    }
    return (size_t)reclaimed;
}

#define IN_POOL(n) ((n) <= QUAR_MAX_BLOCK && HCLS(n) < POOL_CLASSES)
_Static_assert(POOL_BLOCK(7) == HBLK((size_t)7 << 4) && POOL_BLOCK(POOL_CLASSES - 1) == HBLK((size_t)(POOL_CLASSES - 1) << 4), "the same block sizes");
static void *tcache_get(size_t cls);
static void *pool_alloc(size_t cls, int *fresh);
static void *heap_alloc(size_t n, int zero)
{
    if (n <= QUAR_MAX_BLOCK) {
        int fresh = 0;
        uint8_t *t = tcache_get(HCLS(n));
        if (!t && IN_POOL(n) && !(t = pool_alloc(HCLS(n), &fresh))) return NULL;
        if (t) {
            memcpy(t, &n, sizeof n);
            memset(t + 8, 0, 8);
            if (zero && !fresh) memset(t + HHDR, 0, n);
            return t + HHDR;
        }
    }
    if (n >= g_big_min && arena_on()) {
        uint8_t *a = arena_alloc(n + HHDR + HTAIL(n), zero); /* fresh/punched pages read as zero; warm cache zeroes if requested */
        if (a) { memcpy(a, &n, sizeof n); memset(a + 8, 0, 8); return a + HHDR; }
    }
    uint8_t *p = zero ? calloc(1, HBLK(n)) : malloc(HBLK(n));
    if (!p) return NULL;
    memcpy(p, &n, sizeof n);
    memset(p + 8, 0, 8);
    return p + HHDR;
}
static size_t heap_size(void *q) { size_t n; memcpy(&n, (uint8_t *)q - HHDR, sizeof n); return n; }
/* live accounting per guest caller (W64_ALLOCLOG): callers in the header's spare 8 bytes */
#define LIVE_N 8192
static struct { uint64_t ra; int64_t bytes, count; } g_live[LIVE_N];
static pthread_mutex_t g_live_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_live_on = -1;
static void live_add(uint64_t ra, int64_t n)
{
    pthread_mutex_lock(&g_live_mu);
    uint32_t h = (uint32_t)((ra * 0x9E3779B97F4A7C15ull) >> 51) % LIVE_N;
    for (int k = 0; k < LIVE_N; k++, h = (h + 1) % LIVE_N)
        if (g_live[h].ra == ra || !g_live[h].ra) { g_live[h].ra = ra; g_live[h].bytes += n; g_live[h].count += n > 0 ? 1 : -1; break; }
    pthread_mutex_unlock(&g_live_mu);
}
void w64_live_dump(void)
{
    int64_t tot = 0;
    int idx[LIVE_N], m = 0;
    pthread_mutex_lock(&g_live_mu);
    for (int i = 0; i < LIVE_N; i++) if (g_live[i].ra) { idx[m++] = i; tot += g_live[i].bytes; }
    for (int i = 0; i < m; i++) for (int j = i + 1; j < m; j++) if (g_live[idx[j]].bytes > g_live[idx[i]].bytes) { int t = idx[i]; idx[i] = idx[j]; idx[j] = t; }
    extern uint64_t w64_vmem_live;
    w64_log("[live] heap total %lld MB in %d callers; VirtualAlloc live %llu MB; memfd arena %llu MB", (long long)(tot >> 20), m,
            (unsigned long long)(w64_vmem_live >> 20), (unsigned long long)(g_arena_live >> 20));
    for (int i = 0; i < m && i < 15; i++)
        w64_log("[live] %6lld MB %8lld blocks  caller %#llx", (long long)(g_live[idx[i]].bytes >> 20), (long long)g_live[idx[i]].count, (unsigned long long)g_live[idx[i]].ra);
    pthread_mutex_unlock(&g_live_mu);
}
/* Small-block FIFO quarantine ring (<= 4 KB, 512 slots / 1 MB per thread) + w64_pool.c lock-free pool. */
#define QUAR_SLOTS     512
#define QUAR_MAX_BYTES (1024u * 1024u)
#define TC_CLASSES     (QUAR_MAX_BLOCK / 16 + 1)
#define TC_SLOTS       24
#define TC_MAX_BYTES   (256u * 1024u)
struct quar {
    void *raw[QUAR_SLOTS]; uint16_t cls[QUAR_SLOTS]; int head, cnt; size_t total;
    size_t tc_total; uint8_t tc_n[TC_CLASSES]; void *tc[TC_CLASSES][TC_SLOTS];
    struct pool_piece piece;
};
#define CLS_BLK(c) HBLK((size_t)(c) << 4)
static __thread struct quar *t_quar;
static struct { _Alignas(64) uintptr_t tp; struct quar *q; } g_quar_of[64];
#define QUAR_TP()     ((uintptr_t)__builtin_thread_pointer())
#define QUAR_PLACE(t) (((t) >> 12 ^ (t) >> 18) & 63)
static inline struct quar *quar_now(void)
{
    uintptr_t t = QUAR_TP();
    unsigned i = QUAR_PLACE(t);
    return __atomic_load_n(&g_quar_of[i].tp, __ATOMIC_RELAXED) == t ? g_quar_of[i].q : t_quar;
}
static void quar_set(struct quar *q)
{
    uintptr_t t = QUAR_TP(), none = 0;
    unsigned i = QUAR_PLACE(t);
    t_quar = q;
    if (q) {
        if (__atomic_compare_exchange_n(&g_quar_of[i].tp, &none, t, 0, __ATOMIC_ACQUIRE, __ATOMIC_RELAXED) || none == t) g_quar_of[i].q = q;
    } else if (__atomic_load_n(&g_quar_of[i].tp, __ATOMIC_RELAXED) == t) {
        g_quar_of[i].q = NULL;
        __atomic_store_n(&g_quar_of[i].tp, 0, __ATOMIC_RELEASE);
    }
}
static pthread_key_t g_quar_key;
static pthread_once_t g_quar_once = PTHREAD_ONCE_INIT;
static void tcache_put(struct quar *q, void *old, size_t oc)
{
    if (oc < POOL_CLASSES) {
        if (q->tc_n[oc] == TC_SLOTS) {
            q->tc_n[oc] -= POOL_BATCH;
            w64_pool_give(oc, q->tc[oc] + q->tc_n[oc], POOL_BATCH);
        }
        q->tc[oc][q->tc_n[oc]++] = old;
        return;
    }
    size_t ob = CLS_BLK(oc);
    if (q->tc_n[oc] < TC_SLOTS && q->tc_total + ob <= g_tc_max_bytes) { q->tc[oc][q->tc_n[oc]++] = old; q->tc_total += ob; }
    else free(old);
}
static void quar_drop(void *p)
{
    struct quar *q = p;
    for (int k = 0; k < q->cnt; k++) { int i = (q->head + k) % QUAR_SLOTS; tcache_put(q, q->raw[i], q->cls[i]); }
    for (size_t c = 0; c < TC_CLASSES; c++) {
        if (c < POOL_CLASSES) w64_pool_give(c, q->tc[c], q->tc_n[c]);
        else for (int k = 0; k < q->tc_n[c]; k++) free(q->tc[c][k]);
    }
    w64_pool_end(&q->piece);
    if (t_quar == q) quar_set(NULL);
    free(q);
}
static void quar_key_init(void) { init_mem_profile(); pthread_key_create(&g_quar_key, quar_drop); }

static struct quar *quar_mine(void)
{
    struct quar *q = quar_now();
    if (q) return q;
    pthread_once(&g_quar_once, quar_key_init);
    if (!(q = calloc(1, sizeof *q))) return NULL;
    quar_set(q);
    pthread_setspecific(g_quar_key, q);
    return q;
}

static void *tcache_get(size_t cls)
{
    struct quar *q = quar_now();
    if (!q || !q->tc_n[cls]) return NULL;
    if (cls >= POOL_CLASSES) q->tc_total -= CLS_BLK(cls);
    return q->tc[cls][--q->tc_n[cls]];
}

static void *pool_alloc(size_t cls, int *fresh)
{
    struct quar *q = quar_mine();
    if (!q) return NULL;
    int n = w64_pool_take(cls, q->tc[cls]);
    if (n) {
        q->tc_n[cls] = (uint8_t)(n - 1);
        return q->tc[cls][n - 1];
    }
    *fresh = 1;
    return w64_pool_cut(&q->piece, cls);
}

static void quar_free_small(void *raw, size_t cls)
{
    struct quar *q = quar_mine();
    if (!q) { if (cls < POOL_CLASSES) w64_pool_give(cls, &raw, 1); else free(raw); return; }
    size_t bytes = CLS_BLK(cls);
    while (q->cnt > 0 && (q->cnt >= QUAR_SLOTS || q->total + bytes > QUAR_MAX_BYTES)) {
        void *old = q->raw[q->head];
        size_t oc = q->cls[q->head], ob = CLS_BLK(oc);
        q->total -= ob;
        q->head = (q->head + 1) % QUAR_SLOTS;
        q->cnt--;
        tcache_put(q, old, oc);
    }
    int tail = (q->head + q->cnt) % QUAR_SLOTS;
    q->raw[tail] = raw;
    q->cls[tail] = (uint16_t)cls;
    q->cnt++;
    q->total += bytes;
}

static void heap_free(void *q)
{
    if (!q) return;
    size_t n = heap_size(q);
    if (g_live_on > 0) { uint64_t ra; memcpy(&ra, (uint8_t *)q - 8, 8); if (ra) live_add(ra, -(int64_t)n); }
    if (in_arena(q)) { arena_free((uint8_t *)q - HHDR, n + HHDR + HTAIL(n)); return; }
    if (n <= QUAR_MAX_BLOCK) { quar_free_small((uint8_t *)q - HHDR, HCLS(n)); return; }
    free((uint8_t *)q - HHDR);
}
static void *heap_realloc(void *q, size_t n, int zero)
{
    if (!q) return heap_alloc(n, zero);
    size_t old = heap_size(q);
    if (old <= QUAR_MAX_BLOCK && n <= QUAR_MAX_BLOCK && HCLS(n) == HCLS(old)) {
        memcpy((uint8_t *)q - HHDR, &n, sizeof n);
        if (zero && n > old) memset((uint8_t *)q + old, 0, n - old);
        return q;
    }
    if (in_arena(q) || (n >= g_big_min && arena_on()) || (old <= QUAR_MAX_BLOCK && n > old) || IN_POOL(old) || IN_POOL(n)) {
        uint8_t *nq = heap_alloc(n, zero);
        if (!nq) return NULL;
        memcpy(nq - 8, (uint8_t *)q - 8, 8);                    /* keep the caller tag */
        memcpy(nq, q, old < n ? old : n);
        if (zero && n > old) memset(nq + old, 0, n - old);
        uint64_t ra = 0;
        memcpy((uint8_t *)q - 8, &ra, 8);                       /* moved: no live accounting on the old block */
        heap_free(q);
        return nq;
    }
    uint8_t *p = realloc((uint8_t *)q - HHDR, HBLK(n));
    if (!p) return NULL;
    memcpy(p, &n, sizeof n);
    if (zero && n > old) memset(p + HHDR + old, 0, n - old);
    return p + HHDR;
}
void *w64_heap_alloc(size_t n) { return heap_alloc(n, 0); }
void  w64_heap_free(void *p) { heap_free(p); }
void *w64_heap_realloc(void *p, size_t n) { return heap_realloc(p, n, 0); }

#define PROCESS_HEAP 0x0000000000150000ull
static void GetProcessHeap_(CPU *c) { RET(PROCESS_HEAP); }
static void HeapCreate_(CPU *c) { RET(w64_handle_new(H_HEAP, NULL)); }
static void HeapDestroy_(CPU *c) { w64_handle_close(A(0)); RET(1); }
static size_t g_alloclog = (size_t)-1;
static uint64_t g_big_total;
static void alloclog(CPU *c, const char *fn, size_t n)
{
    if (g_alloclog == (size_t)-1) g_alloclog = getenv("W64_ALLOCLOG") ? (size_t)atoll(getenv("W64_ALLOCLOG")) : 0;
    if (!g_alloclog || n < g_alloclog) return;
    g_big_total += n;
    /* guest return address chain: [rsp] is the caller of HeapAlloc (usually malloc), walk a little */
    uint64_t ra[4] = { 0 };
    int k = 0;
    uint64_t top = w64_teb ? rd64((uint64_t)(uintptr_t)w64_teb + TEB_STACK_BASE) : 0;
    for (uint64_t p = c->rsp; k < 4 && p < c->rsp + 0x400 && p + 8 <= top; p += 8) {
        uint64_t v = rd64(p);
        if (mew_in_text(v)) ra[k++] = v;
    }
    w64_log("[alloc] %s %zu MB (total big %llu MB) from %llx %llx %llx %llx", fn, n >> 20, (unsigned long long)(g_big_total >> 20),
            (unsigned long long)ra[0], (unsigned long long)ra[1], (unsigned long long)ra[2], (unsigned long long)ra[3]);
}
/* the guest code that asked: first image return address above the CRT allocator frames */
static uint64_t stack_top(void) { return w64_teb ? rd64((uint64_t)(uintptr_t)w64_teb + TEB_STACK_BASE) : 0; }
static uint64_t guest_caller(CPU *c)
{
    int k = 0;
    uint64_t top = stack_top();
    for (uint64_t p = c->rsp; p < c->rsp + 0x300 && p + 8 <= top; p += 8) {
        uint64_t v = rd64(p);
        if (mew_in_text(v) && (!mew_syms.is_known_build || !(v >= 0x140D3E000ull && v < 0x140D70000ull))) return v;   /* skip CRT malloc/new */
        if (++k > 96) break;
    }
    return rd64(c->rsp);
}
static void HeapAlloc_(CPU *c)
{
    alloclog(c, "HeapAlloc", (size_t)A(2));
    if (g_live_on < 0) g_live_on = getenv("W64_ALLOCLOG") != NULL;
    void *p = heap_alloc((size_t)A(2), (AU(1) & 8) != 0);
    if (p && g_live_on > 0) { uint64_t ra = guest_caller(c); memcpy((uint8_t *)p - 8, &ra, 8); live_add(ra, (int64_t)A(2)); }
    if (!p) w64_set_last_error(ERROR_NOT_ENOUGH_MEMORY);
    RET((uintptr_t)p);
}
static void HeapFree_(CPU *c) { heap_free(AP(2)); RET(1); }
static void HeapReAlloc_(CPU *c)
{
    uint32_t fl = AU(1);
    void *q = AP(2);
    size_t n = (size_t)A(3);
    if ((fl & 0x10) && q && n > heap_size(q)) RET(0);     /* HEAP_REALLOC_IN_PLACE_ONLY */
    if (g_live_on > 0 && q) { uint64_t ra; memcpy(&ra, (uint8_t *)q - 8, 8); if (ra) live_add(ra, (int64_t)n - (int64_t)heap_size(q)); }
    RET((uintptr_t)heap_realloc(q, n, (fl & 8) != 0));
}
static void HeapSize_(CPU *c) { void *q = AP(2); RET(q ? heap_size(q) : (uint64_t)-1); }
static void HeapValidate_(CPU *c) { RET(1); }
static void HeapCompact_(CPU *c) { RET(1 << 20); }

static void GlobalAlloc_(CPU *c) { RET((uintptr_t)heap_alloc((size_t)A(1), (AU(0) & 0x40) != 0)); }
static void GlobalFree_(CPU *c) { heap_free(AP(0)); RET(0); }
static void GlobalLock_(CPU *c) { RET(A(0)); }
static void GlobalUnlock_(CPU *c) { RET(1); }
static void GlobalSize_(CPU *c) { RET(A(0) ? heap_size(AP(0)) : 0); }
static void LocalFree_(CPU *c) { heap_free(AP(0)); RET(0); }
void *w64_local_alloc(size_t n) { return heap_alloc(n, 1); }

/* ------------------------------------------------------------------ virtual memory */
typedef struct vreg { uint64_t base, size; struct vreg *next; } vreg_t;
uint64_t w64_vmem_live;
static vreg_t *g_vregs;
static pthread_mutex_t g_vmu = PTHREAD_MUTEX_INITIALIZER;

static void VirtualAlloc_(CPU *c)
{
    uint64_t addr = A(0), size = (A(1) + 0xFFF) & ~0xFFFull;
    uint32_t type = AU(2);
    if (addr) {
        /* commit inside an existing reservation: already readable/writable */
        pthread_mutex_lock(&g_vmu);
        for (vreg_t *r = g_vregs; r; r = r->next)
            if (addr >= r->base && addr < r->base + r->size) { pthread_mutex_unlock(&g_vmu); RET(addr & ~0xFFFull); }
        pthread_mutex_unlock(&g_vmu);
    }
    if (!(type & 0x3000)) RET(0);
    alloclog(c, "VirtualAlloc", (size_t)size);
    void *p = mmap(addr ? (void *)(uintptr_t)addr : NULL, size, PROT_READ | PROT_WRITE,
                   MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE | (addr ? MAP_FIXED_NOREPLACE : 0), -1, 0);
    if (p == MAP_FAILED) { w64_set_last_error(ERROR_NOT_ENOUGH_MEMORY); RET(0); }
    vreg_t *r = malloc(sizeof *r);
    r->base = (uint64_t)(uintptr_t)p; r->size = size;
    pthread_mutex_lock(&g_vmu);
    w64_vmem_live += size;
    r->next = g_vregs; g_vregs = r;
    pthread_mutex_unlock(&g_vmu);
    RET((uintptr_t)p);
}

static void VirtualFree_(CPU *c)
{
    uint64_t addr = A(0);
    uint32_t type = AU(2);
    if (!(type & 0x8000)) {                 /* MEM_DECOMMIT: zero the pages */
        uint64_t sz = (A(1) + 0xFFF) & ~0xFFFull;
        if (sz) madvise((void *)(uintptr_t)(addr & ~0xFFFull), sz, MADV_DONTNEED);
        RET(1);
    }
    pthread_mutex_lock(&g_vmu);
    for (vreg_t **pp = &g_vregs; *pp; pp = &(*pp)->next)
        if ((*pp)->base == addr) {
            vreg_t *r = *pp; *pp = r->next;
            w64_vmem_live -= r->size;
            pthread_mutex_unlock(&g_vmu);
            munmap((void *)(uintptr_t)r->base, r->size);
            free(r);
            RET(1);
        }
    pthread_mutex_unlock(&g_vmu);
    RET(0);
}

/* ------------------------------------------------------------------ critical sections */
/* CRITICAL_SECTION (40 bytes): DebugInfo slot holds the host mutex,
 * RecursionCount (+0x8 LockCount is left alone, +0xC RecursionCount),
 * OwningThread (+0x10) mirrored for code that peeks. */
static pthread_mutex_t g_cs_init_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t *cs_mutex(uint64_t cs)
{
    uint64_t raw = __atomic_load_n((uint64_t *)(uintptr_t)cs, __ATOMIC_ACQUIRE);
    pthread_mutex_t *m = (pthread_mutex_t *)(uintptr_t)raw;
    if (m && raw != ~0ull) return m;
    pthread_mutex_lock(&g_cs_init_mu);
    raw = __atomic_load_n((uint64_t *)(uintptr_t)cs, __ATOMIC_RELAXED);
    m = (pthread_mutex_t *)(uintptr_t)raw;
    if (!m || raw == ~0ull) {
        m = malloc(sizeof *m);
        pthread_mutexattr_t a;
        pthread_mutexattr_init(&a);
        pthread_mutexattr_settype(&a, PTHREAD_MUTEX_RECURSIVE);
        pthread_mutex_init(m, &a);
        pthread_mutexattr_destroy(&a);
        __atomic_store_n((uint64_t *)(uintptr_t)cs, (uint64_t)(uintptr_t)m, __ATOMIC_RELEASE);
    }
    pthread_mutex_unlock(&g_cs_init_mu);
    return m;
}
static void InitializeCriticalSection_(CPU *c) { memset(AP(0), 0, 40); cs_mutex(A(0)); RETV(); }
static void InitializeCriticalSectionAndSpinCount_(CPU *c) { memset(AP(0), 0, 40); cs_mutex(A(0)); RET(1); }
static void InitializeCriticalSectionEx_(CPU *c) { memset(AP(0), 0, 40); cs_mutex(A(0)); RET(1); }
static void EnterCriticalSection_(CPU *c)
{
    uint64_t cs = A(0);
    pthread_mutex_lock(cs_mutex(cs));
    wr32(cs + 0xC, rd32(cs + 0xC) + 1);
    wr64(cs + 0x10, c->hot ? c->hot->tid : w64_thread_id());
    RETV();
}
static void TryEnterCriticalSection_(CPU *c)
{
    uint64_t cs = A(0);
    if (pthread_mutex_trylock(cs_mutex(cs))) RET(0);
    wr32(cs + 0xC, rd32(cs + 0xC) + 1);
    wr64(cs + 0x10, c->hot ? c->hot->tid : w64_thread_id());
    RET(1);
}
static void LeaveCriticalSection_(CPU *c)
{
    uint64_t cs = A(0);
    uint32_t r = rd32(cs + 0xC);
    if (r) wr32(cs + 0xC, r - 1);
    if (r <= 1) wr64(cs + 0x10, 0);
    pthread_mutex_unlock(cs_mutex(cs));
    RETV();
}
static void DeleteCriticalSection_(CPU *c)
{
    pthread_mutex_t *m = (pthread_mutex_t *)(uintptr_t)__atomic_exchange_n((uint64_t *)(uintptr_t)A(0), 0, __ATOMIC_ACQ_REL);
    if (m && (uint64_t)(uintptr_t)m != ~0ull) { pthread_mutex_destroy(m); free(m); }
    RETV();
}

/* ------------------------------------------------------------------ monotonic condvar helper */
static void init_mono_cond(pthread_cond_t *cv)
{
    pthread_condattr_t ca;
    pthread_condattr_init(&ca);
    pthread_condattr_setclock(&ca, CLOCK_MONOTONIC);
    pthread_cond_init(cv, &ca);
    pthread_condattr_destroy(&ca);
}

/* ------------------------------------------------------------------ SRW locks + condition variables */
typedef struct { pthread_mutex_t m; pthread_cond_t cv; int readers, writer, wwait; } srw_t;
typedef struct { pthread_mutex_t m; pthread_cond_t cv; uint64_t seq; } cond_t;
static pthread_mutex_t g_lazy_mu = PTHREAD_MUTEX_INITIALIZER;

static srw_t *srw_of(uint64_t p)
{
    srw_t *s = (srw_t *)(uintptr_t)__atomic_load_n((uint64_t *)(uintptr_t)p, __ATOMIC_ACQUIRE);
    if (s) return s;
    pthread_mutex_lock(&g_lazy_mu);
    s = (srw_t *)(uintptr_t)rd64(p);
    if (!s) {
        s = calloc(1, sizeof *s);
        pthread_mutex_init(&s->m, NULL);
        init_mono_cond(&s->cv);
        __atomic_store_n((uint64_t *)(uintptr_t)p, (uint64_t)(uintptr_t)s, __ATOMIC_RELEASE);
    }
    pthread_mutex_unlock(&g_lazy_mu);
    return s;
}
static cond_t *cond_of(uint64_t p)
{
    cond_t *s = (cond_t *)(uintptr_t)__atomic_load_n((uint64_t *)(uintptr_t)p, __ATOMIC_ACQUIRE);
    if (s) return s;
    pthread_mutex_lock(&g_lazy_mu);
    s = (cond_t *)(uintptr_t)rd64(p);
    if (!s) {
        s = calloc(1, sizeof *s);
        pthread_mutex_init(&s->m, NULL);
        init_mono_cond(&s->cv);
        __atomic_store_n((uint64_t *)(uintptr_t)p, (uint64_t)(uintptr_t)s, __ATOMIC_RELEASE);
    }
    pthread_mutex_unlock(&g_lazy_mu);
    return s;
}
static void srw_lock_x(srw_t *s)
{
    pthread_mutex_lock(&s->m);
    s->wwait++;
    while (s->writer || s->readers) pthread_cond_wait(&s->cv, &s->m);
    s->wwait--;
    s->writer = 1;
    pthread_mutex_unlock(&s->m);
}
static void srw_lock_s(srw_t *s)
{
    pthread_mutex_lock(&s->m);
    while (s->writer || s->wwait) pthread_cond_wait(&s->cv, &s->m);
    s->readers++;
    pthread_mutex_unlock(&s->m);
}
static void srw_unlock_x(srw_t *s)
{
    pthread_mutex_lock(&s->m);
    s->writer = 0;
    pthread_cond_broadcast(&s->cv);
    pthread_mutex_unlock(&s->m);
}
static void srw_unlock_s(srw_t *s)
{
    pthread_mutex_lock(&s->m);
    if (s->readers > 0) s->readers--;
    if (!s->readers) pthread_cond_broadcast(&s->cv);
    pthread_mutex_unlock(&s->m);
}
static void AcquireSRWLockExclusive_(CPU *c) { srw_lock_x(srw_of(A(0))); RETV(); }
static void AcquireSRWLockShared_(CPU *c) { srw_lock_s(srw_of(A(0))); RETV(); }
static void ReleaseSRWLockExclusive_(CPU *c) { srw_unlock_x(srw_of(A(0))); RETV(); }
static void ReleaseSRWLockShared_(CPU *c) { srw_unlock_s(srw_of(A(0))); RETV(); }
static void TryAcquireSRWLockExclusive_(CPU *c)
{
    srw_t *s = srw_of(A(0));
    pthread_mutex_lock(&s->m);
    int ok = !s->writer && !s->readers;
    if (ok) s->writer = 1;
    pthread_mutex_unlock(&s->m);
    RET(ok);
}

static int timed_wait_deadline(pthread_cond_t *cv, pthread_mutex_t *m, const struct timespec *deadline, int inf)
{
    if (inf) return pthread_cond_wait(cv, m);
    return pthread_cond_timedwait(cv, m, deadline);
}
static void make_deadline(struct timespec *ts, uint32_t ms)
{
    clock_gettime(CLOCK_MONOTONIC, ts);
    ts->tv_sec += ms / 1000;
    ts->tv_nsec += (long)(ms % 1000) * 1000000L;
    if (ts->tv_nsec >= 1000000000L) { ts->tv_sec++; ts->tv_nsec -= 1000000000L; }
}

static void SleepConditionVariableSRW_(CPU *c)
{
    cond_t *cv = cond_of(A(0));
    srw_t *s = srw_of(A(1));
    uint32_t ms = AU(2), shared = AU(3) & 1;
    struct timespec dl;
    int inf = (ms == INFINITE_);
    if (!inf && ms > 0) make_deadline(&dl, ms);
    pthread_mutex_lock(&cv->m);
    uint64_t seq = cv->seq;
    if (shared) srw_unlock_s(s); else srw_unlock_x(s);
    int to = (ms == 0);
    while (cv->seq == seq && !to) to = timed_wait_deadline(&cv->cv, &cv->m, &dl, inf) == ETIMEDOUT;
    pthread_mutex_unlock(&cv->m);
    if (shared) srw_lock_s(s); else srw_lock_x(s);
    if (to) { w64_set_last_error(1460 /* ERROR_TIMEOUT */); RET(0); }
    RET(1);
}
static void WakeConditionVariable_(CPU *c)
{
    cond_t *cv = cond_of(A(0));
    pthread_mutex_lock(&cv->m); cv->seq++; pthread_cond_signal(&cv->cv); pthread_mutex_unlock(&cv->m);
    RETV();
}
static void WakeAllConditionVariable_(CPU *c)
{
    cond_t *cv = cond_of(A(0));
    pthread_mutex_lock(&cv->m); cv->seq++; pthread_cond_broadcast(&cv->cv); pthread_mutex_unlock(&cv->m);
    RETV();
}

/* INIT_ONCE: 0 = fresh, 1 = running, 2 = done (condvar-backed wait, zero spin/polling) */
static pthread_mutex_t g_io_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_io_cv = PTHREAD_COND_INITIALIZER;
static void InitOnceBeginInitialize_(CPU *c)
{
    uint64_t *p = (uint64_t *)AP(0);
    uint32_t fl = AU(1);
    uint64_t pend = A(2);
    uint64_t v = __atomic_load_n(p, __ATOMIC_ACQUIRE);
    if (v == 2) { if (pend) wr32(pend, 0); if (A(3)) wr64(A(3), 0); RET(1); }
    if (fl & 1) { w64_set_last_error(31); RET(0); }     /* INIT_ONCE_CHECK_ONLY, not done */
    pthread_mutex_lock(&g_io_mu);
    for (;;) {
        v = __atomic_load_n(p, __ATOMIC_ACQUIRE);
        if (v == 2) {
            pthread_mutex_unlock(&g_io_mu);
            if (pend) wr32(pend, 0); if (A(3)) wr64(A(3), 0); RET(1);
        }
        uint64_t z = 0;
        if (v == 0 && __atomic_compare_exchange_n(p, &z, 1, 0, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE)) {
            pthread_mutex_unlock(&g_io_mu);
            if (pend) wr32(pend, 1);
            RET(1);
        }
        pthread_cond_wait(&g_io_cv, &g_io_mu);
    }
}
static void InitOnceComplete_(CPU *c)
{
    uint64_t *p = (uint64_t *)AP(0);
    pthread_mutex_lock(&g_io_mu);
    __atomic_store_n(p, (AU(1) & 4) ? 0 : 2, __ATOMIC_RELEASE);   /* INIT_ONCE_INIT_FAILED */
    pthread_cond_broadcast(&g_io_cv);
    pthread_mutex_unlock(&g_io_mu);
    RET(1);
}

/* ------------------------------------------------------------------ waitable objects */
typedef struct {
    int kind;                    /* H_EVENT, H_MUTEX, H_SEM, H_THREAD */
    int manual, signaled;        /* event */
    int32_t count, max;          /* semaphore */
    uint64_t owner; int rec;     /* mutex */
    int exited; uint32_t code;   /* thread */
    pthread_t th;
    pthread_cond_t cv;           /* per-object condvar: eliminates thundering-herd wakeups */
    int waiters;                 /* threads currently sleeping in WaitForSingleObject on this object */
} wobj_t;
static pthread_mutex_t g_wmu = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_wcv;
static pthread_once_t g_wcv_once = PTHREAD_ONCE_INIT;
static int g_multi_waiters;
static void wcv_init_once(void) { init_mono_cond(&g_wcv); }
static inline void wcv_ensure(void) { pthread_once(&g_wcv_once, wcv_init_once); }

static wobj_t *wobj_new(int kind)
{
    wcv_ensure();
    wobj_t *o = calloc(1, sizeof *o);
    o->kind = kind;
    init_mono_cond(&o->cv);
    return o;
}

static wobj_t *wobj(uint64_t h)
{
    int t = w64_handle_type(h);
    if (t == H_EVENT || t == H_MUTEX || t == H_SEM || t == H_THREAD) return w64_handle_get(h, t);
    return NULL;
}

static void CreateEventW_(CPU *c)
{
    wobj_t *o = wobj_new(H_EVENT);
    o->manual = AI(1) != 0; o->signaled = AI(2) != 0;
    RET(w64_handle_new(H_EVENT, o));
}
static void SetEvent_(CPU *c)
{
    wobj_t *o = wobj(A(0));
    if (!o) RET(0);
    pthread_mutex_lock(&g_wmu);
    o->signaled = 1;
    if (o->waiters > 0) {
        if (o->manual) pthread_cond_broadcast(&o->cv);
        else pthread_cond_signal(&o->cv);
    }
    if (g_multi_waiters > 0) pthread_cond_broadcast(&g_wcv);
    pthread_mutex_unlock(&g_wmu);
    RET(1);
}
static void ResetEvent_(CPU *c)
{
    wobj_t *o = wobj(A(0));
    if (!o) RET(0);
    pthread_mutex_lock(&g_wmu); o->signaled = 0; pthread_mutex_unlock(&g_wmu);
    RET(1);
}
static void CreateMutexW_(CPU *c)
{
    wobj_t *o = wobj_new(H_MUTEX);
    if (AI(1)) { o->owner = w64_thread_id(); o->rec = 1; }
    RET(w64_handle_new(H_MUTEX, o));
}
static void CreateSemaphoreW_(CPU *c)
{
    wobj_t *o = wobj_new(H_SEM);
    o->count = AI(1); o->max = AI(2);
    RET(w64_handle_new(H_SEM, o));
}
static void ReleaseSemaphore_(CPU *c)
{
    wobj_t *o = wobj(A(0));
    if (!o) RET(0);
    int32_t add = AI(1);
    pthread_mutex_lock(&g_wmu);
    if (A(2)) wr32(A(2), (uint32_t)o->count);
    o->count += add;
    if (o->max && o->count > o->max) o->count = o->max;
    if (o->waiters > 0) {
        if (add <= 1) pthread_cond_signal(&o->cv);
        else pthread_cond_broadcast(&o->cv);
    }
    if (g_multi_waiters > 0) pthread_cond_broadcast(&g_wcv);
    pthread_mutex_unlock(&g_wmu);
    RET(1);
}

static int w_ready(wobj_t *o, uint64_t me)
{
    switch (o->kind) {
    case H_EVENT: return o->signaled;
    case H_SEM: return o->count > 0;
    case H_MUTEX: return !o->rec || o->owner == me;
    case H_THREAD: return o->exited;
    }
    return 1;
}
static void w_take(wobj_t *o, uint64_t me)
{
    switch (o->kind) {
    case H_EVENT: if (!o->manual) o->signaled = 0; break;
    case H_SEM: o->count--; break;
    case H_MUTEX: o->owner = me; o->rec++; break;
    }
}

static uint32_t wait_objs(int n, const uint64_t *hs, int all, uint32_t ms)
{
    wobj_t *o[64];
    if (n <= 0 || n > 64) return WAIT_FAILED;
    for (int i = 0; i < n; i++) {
        o[i] = wobj(hs[i]);
        if (!o[i]) {
            if (hs[i] == (uint64_t)-1 || hs[i] == (uint64_t)-2) {
                if (ms == INFINITE_) for (;;) sleep(1000);
                struct timespec ts = { (time_t)(ms / 1000), (long)(ms % 1000) * 1000000L };
                while (clock_nanosleep(CLOCK_MONOTONIC, 0, &ts, &ts) == EINTR) {}
                return WAIT_TIMEOUT;
            }
            w64_set_last_error(ERROR_INVALID_HANDLE);
            return WAIT_FAILED;
        }
    }
    wcv_ensure();
    uint64_t me = w64_thread_id();
    struct timespec dl;
    int inf = (ms == INFINITE_);
    if (!inf && ms > 0) make_deadline(&dl, ms);

    pthread_mutex_lock(&g_wmu);
    if (n == 1) {
        wobj_t *one = o[0];
        for (;;) {
            if (w_ready(one, me)) { w_take(one, me); pthread_mutex_unlock(&g_wmu); return WAIT_OBJECT_0; }
            if (ms == 0) break;
            one->waiters++;
            int r = timed_wait_deadline(&one->cv, &g_wmu, &dl, inf);
            one->waiters--;
            if (r == ETIMEDOUT) {
                if (w_ready(one, me)) { w_take(one, me); pthread_mutex_unlock(&g_wmu); return WAIT_OBJECT_0; }
                break;
            }
        }
        pthread_mutex_unlock(&g_wmu);
        return WAIT_TIMEOUT;
    }

    g_multi_waiters++;
    for (;;) {
        if (all) {
            int ok = 1;
            for (int i = 0; i < n; i++) if (!w_ready(o[i], me)) { ok = 0; break; }
            if (ok) {
                for (int i = 0; i < n; i++) w_take(o[i], me);
                g_multi_waiters--;
                pthread_mutex_unlock(&g_wmu);
                return WAIT_OBJECT_0;
            }
        } else {
            for (int i = 0; i < n; i++)
                if (w_ready(o[i], me)) {
                    w_take(o[i], me);
                    g_multi_waiters--;
                    pthread_mutex_unlock(&g_wmu);
                    return WAIT_OBJECT_0 + (uint32_t)i;
                }
        }
        if (ms == 0) break;
        if (timed_wait_deadline(&g_wcv, &g_wmu, &dl, inf) == ETIMEDOUT) {
            /* re-check once, then time out */
            for (int i = 0; i < n && !all; i++)
                if (w_ready(o[i], me)) {
                    w_take(o[i], me);
                    g_multi_waiters--;
                    pthread_mutex_unlock(&g_wmu);
                    return WAIT_OBJECT_0 + (uint32_t)i;
                }
            break;
        }
    }
    g_multi_waiters--;
    pthread_mutex_unlock(&g_wmu);
    return WAIT_TIMEOUT;
}
static void WaitForSingleObject_(CPU *c) { uint64_t h = A(0); RET(wait_objs(1, &h, 0, AU(1))); }
static void WaitForSingleObjectEx_(CPU *c) { uint64_t h = A(0); RET(wait_objs(1, &h, 0, AU(1))); }
static void WaitForMultipleObjects_(CPU *c)
{
    uint32_t n = AU(0);
    uint64_t hs[64];
    if (n > 64) RET(WAIT_FAILED);
    for (uint32_t i = 0; i < n; i++) hs[i] = rd64(A(1) + 8 * i);
    RET(wait_objs((int)n, hs, AI(2) != 0, AU(3)));
}
int w64_close_waitable(uint64_t h)
{
    wobj_t *o = wobj(h);
    if (!o) return 0;
    w64_handle_close(h);     /* the object leaks deliberately: threads may still signal it */
    return 1;
}

/* ------------------------------------------------------------------ threads */
extern __thread uint64_t w64_preset_tid;
uint64_t w64_alloc_tid(void);
typedef struct {
    uint64_t start, param, tid;
    wobj_t *obj;
    jmp_buf exit_jb;
    uint32_t exit_code;
} thr_t;
static __thread thr_t *t_thr;

/* FLS: index space shared with TLS bookkeeping but values kept per thread here */
#define FLS_MAX 128
static uint64_t g_fls_cb[FLS_MAX];
static int g_fls_used[FLS_MAX];
static __thread uint64_t t_fls[FLS_MAX];
static pthread_mutex_t g_fls_mu = PTHREAD_MUTEX_INITIALIZER;

static void fls_run_callbacks(CPU *c)
{
    for (int i = 0; i < FLS_MAX; i++)
        if (g_fls_used[i] && g_fls_cb[i] && t_fls[i]) {
            uint64_t v = t_fls[i];
            t_fls[i] = 0;
            w64_call(c, g_fls_cb[i], 1, v);
        }
}

static void *thread_main(void *arg)
{
    thr_t *t = arg;
    t_thr = t;
    w64_preset_tid = t->tid;
    CPU *c = w64_cpu();          /* guest stack, TEB, TLS, DLL_THREAD_ATTACH callbacks */
    if (!setjmp(t->exit_jb)) {
        uint64_t r = w64_call(c, t->start, 1, t->param);
        t->exit_code = (uint32_t)r;
    }
    fls_run_callbacks(c);
    w64_thread_detach();
    pthread_mutex_lock(&g_wmu);
    t->obj->exited = 1;
    t->obj->code = t->exit_code;
    if (t->obj->waiters > 0) pthread_cond_broadcast(&t->obj->cv);
    if (g_multi_waiters > 0) pthread_cond_broadcast(&g_wcv);
    pthread_mutex_unlock(&g_wmu);
    t_thr = NULL;
    free(t);
    return NULL;
}

static void CreateThread_(CPU *c)
{
    thr_t *t = calloc(1, sizeof *t);
    t->start = A(2); t->param = A(3); t->tid = w64_alloc_tid();
    t->obj = wobj_new(H_THREAD);
    uint64_t h = w64_handle_new(H_THREAD, t->obj);
    pthread_attr_t at;
    pthread_attr_init(&at);
    pthread_attr_setstacksize(&at, 64u << 20);      /* lifted frames live on the host stack */
    pthread_attr_setdetachstate(&at, PTHREAD_CREATE_DETACHED);
    int err = pthread_create(&t->obj->th, &at, thread_main, t);
    pthread_attr_destroy(&at);
    if (err) {
        w64_handle_close(h);
        pthread_cond_destroy(&t->obj->cv);
        free(t->obj);
        free(t);
        RET(0);
    }
    if (A(5)) wr32(A(5), (uint32_t)t->tid);
    if (w64_trace) w64_log("[thread] start %#llx param %#llx", (unsigned long long)t->start, (unsigned long long)t->param);
    RET(h);
}
static void ExitThread_(CPU *c)
{
    if (t_thr) { t_thr->exit_code = AU(0); longjmp(t_thr->exit_jb, 1); }
    w64_log("ExitThread on a thread not created by CreateThread");
    pthread_exit(NULL);
}
static void FreeLibraryAndExitThread_(CPU *c)
{
    if (t_thr) { t_thr->exit_code = AU(1); longjmp(t_thr->exit_jb, 1); }
    pthread_exit(NULL);
}
static void GetExitCodeThread_(CPU *c)
{
    wobj_t *o = wobj(A(0));
    if (!o) RET(0);
    wr32(A(1), o->exited ? o->code : 259 /* STILL_ACTIVE */);
    RET(1);
}
static void GetCurrentThread_(CPU *c) { RET((uint64_t)-2); }
static void GetCurrentThreadId_(CPU *c) { RET((uint32_t)w64_thread_id()); }
static void GetCurrentProcess_(CPU *c) { RET((uint64_t)-1); }
static void GetCurrentProcessId_(CPU *c) { RET(0x100); }
static void SetThreadPriority_(CPU *c) { RET(1); }
static void Sleep_(CPU *c)
{
    uint32_t ms = AU(0);
    if (ms == 0) {
        sched_yield();
    } else {
        struct timespec ts = { (time_t)(ms / 1000u), (long)(ms % 1000u) * 1000000L };
        while (clock_nanosleep(CLOCK_MONOTONIC, 0, &ts, &ts) == EINTR) {}
    }
    RETV();
}

/* ------------------------------------------------------------------ TLS / FLS */
static int g_tls_used[1088];
static pthread_mutex_t g_tls_mu = PTHREAD_MUTEX_INITIALIZER;
static uint64_t tls_slot_addr(uint32_t i)
{
    uint64_t teb = (uint64_t)(uintptr_t)w64_teb;
    if (i < 64) return teb + TEB_TLS_SLOTS + 8 * i;
    uint64_t ex = rd64(teb + TEB_TLS_EXP);
    if (!ex) { ex = (uint64_t)(uintptr_t)calloc(1024, 8); wr64(teb + TEB_TLS_EXP, ex); }
    return ex + 8 * (uint64_t)(i - 64);
}
static void TlsAlloc_(CPU *c)
{
    pthread_mutex_lock(&g_tls_mu);
    for (uint32_t i = 0; i < 1088; i++)
        if (!g_tls_used[i]) { g_tls_used[i] = 1; pthread_mutex_unlock(&g_tls_mu); RET(i); }
    pthread_mutex_unlock(&g_tls_mu);
    RET(0xFFFFFFFFu);
}
static void TlsFree_(CPU *c) { uint32_t i = AU(0); if (i < 1088) g_tls_used[i] = 0; RET(1); }
static void TlsGetValue_(CPU *c) { uint32_t i = AU(0); w64_set_last_error(0); RET(i < 1088 ? rd64(tls_slot_addr(i)) : 0); }
static void TlsSetValue_(CPU *c) { uint32_t i = AU(0); if (i >= 1088) RET(0); wr64(tls_slot_addr(i), A(1)); RET(1); }

static void FlsAlloc_(CPU *c)
{
    pthread_mutex_lock(&g_fls_mu);
    for (uint32_t i = 1; i < FLS_MAX; i++)
        if (!g_fls_used[i]) { g_fls_used[i] = 1; g_fls_cb[i] = A(0); pthread_mutex_unlock(&g_fls_mu); RET(i); }
    pthread_mutex_unlock(&g_fls_mu);
    RET(0xFFFFFFFFu);
}
static void FlsFree_(CPU *c) { uint32_t i = AU(0); if (i < FLS_MAX) { g_fls_used[i] = 0; g_fls_cb[i] = 0; } RET(1); }
static void FlsGetValue_(CPU *c) { uint32_t i = AU(0); RET(i < FLS_MAX ? t_fls[i] : 0); }
static void FlsSetValue_(CPU *c) { uint32_t i = AU(0); if (i >= FLS_MAX) RET(0); t_fls[i] = A(1); RET(1); }

/* ------------------------------------------------------------------ SList (global lock is enough) */
static pthread_mutex_t g_sl_mu = PTHREAD_MUTEX_INITIALIZER;
static void InitializeSListHead_(CPU *c) { memset(AP(0), 0, 16); RETV(); }
static void InterlockedPushEntrySList_(CPU *c)
{
    pthread_mutex_lock(&g_sl_mu);
    uint64_t head = A(0), e = A(1), old = rd64(head);
    wr64(e, old);
    wr64(head, e);
    wr16(head + 8, (uint16_t)(rd16(head + 8) + 1));
    pthread_mutex_unlock(&g_sl_mu);
    RET(old);
}

/* ------------------------------------------------------------------ thread pool work */
typedef struct { uint64_t cb, ctx; int pending, closed; pthread_mutex_t m; pthread_cond_t cv; } tpw_t;
static void *tp_main(void *arg)
{
    tpw_t *w = arg;
    CPU *c = w64_cpu();
    w64_call(c, w->cb, 3, 0ull, w->ctx, (uint64_t)(uintptr_t)w);
    fls_run_callbacks(c);
    w64_thread_detach();
    pthread_mutex_lock(&w->m);
    w->pending--;
    int free_now = (w->closed && w->pending == 0);
    if (!free_now) pthread_cond_broadcast(&w->cv);
    pthread_mutex_unlock(&w->m);
    if (free_now) {
        pthread_cond_destroy(&w->cv);
        pthread_mutex_destroy(&w->m);
        free(w);
    }
    return NULL;
}
static void CreateThreadpoolWork_(CPU *c)
{
    tpw_t *w = calloc(1, sizeof *w);
    w->cb = A(0); w->ctx = A(1);
    pthread_mutex_init(&w->m, NULL); init_mono_cond(&w->cv);
    RET((uintptr_t)w);
}
static void SubmitThreadpoolWork_(CPU *c)
{
    tpw_t *w = AP(0);
    pthread_mutex_lock(&w->m); w->pending++; pthread_mutex_unlock(&w->m);
    pthread_t th; pthread_attr_t at;
    pthread_attr_init(&at);
    pthread_attr_setstacksize(&at, 64u << 20);
    pthread_attr_setdetachstate(&at, PTHREAD_CREATE_DETACHED);
    int err = pthread_create(&th, &at, tp_main, w);
    pthread_attr_destroy(&at);
    if (err) {
        pthread_mutex_lock(&w->m); w->pending--; pthread_cond_broadcast(&w->cv); pthread_mutex_unlock(&w->m);
    }
    RETV();
}
static void WaitForThreadpoolWorkCallbacks_(CPU *c)
{
    tpw_t *w = AP(0);
    pthread_mutex_lock(&w->m); while (w->pending) pthread_cond_wait(&w->cv, &w->m); pthread_mutex_unlock(&w->m);
    RETV();
}
static void CloseThreadpoolWork_(CPU *c)
{
    tpw_t *w = AP(0);
    if (!w) RETV();
    pthread_mutex_lock(&w->m);
    w->closed = 1;
    int free_now = (w->pending == 0);
    pthread_mutex_unlock(&w->m);
    if (free_now) {
        pthread_cond_destroy(&w->cv);
        pthread_mutex_destroy(&w->m);
        free(w);
    }
    RETV();
}
static void FreeLibraryWhenCallbackReturns_(CPU *c) { RETV(); }

/* ------------------------------------------------------------------ time */
#define EPOCH_DIFF_100NS 116444736000000000ull
static uint64_t filetime_now(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    return EPOCH_DIFF_100NS + (uint64_t)ts.tv_sec * 10000000ull + (uint64_t)ts.tv_nsec / 100;
}
/* 10 MHz ticks since process start, offset by one hour like a freshly booted PC */
uint64_t w64_qpc(void)
{
    static uint64_t t0;
    uint64_t n = w64_now_ns();
    if (!t0) t0 = n;
    return (n - t0) / 100 + 36000000000ull;
}
static void QueryPerformanceCounter_(CPU *c) { wr64(A(0), w64_qpc()); RET(1); }
static void QueryPerformanceFrequency_(CPU *c) { wr64(A(0), 10000000ull); RET(1); }
static void GetTickCount_(CPU *c) { RET((uint32_t)(w64_now_ns() / 1000000ull)); }
static void GetSystemTimeAsFileTime_(CPU *c) { wr64(A(0), filetime_now()); RETV(); }

static void ft_to_st(uint64_t ft, uint64_t st)
{
    time_t t = (time_t)((ft - EPOCH_DIFF_100NS) / 10000000ull);
    struct tm tm;
    gmtime_r(&t, &tm);
    uint16_t v[8] = { (uint16_t)(tm.tm_year + 1900), (uint16_t)(tm.tm_mon + 1), (uint16_t)tm.tm_wday, (uint16_t)tm.tm_mday,
                      (uint16_t)tm.tm_hour, (uint16_t)tm.tm_min, (uint16_t)tm.tm_sec, (uint16_t)((ft / 10000) % 1000) };
    memcpy((void *)(uintptr_t)st, v, 16);
}
static uint64_t st_to_ft(uint64_t st)
{
    uint16_t v[8];
    memcpy(v, (void *)(uintptr_t)st, 16);
    struct tm tm = { 0 };
    tm.tm_year = v[0] - 1900; tm.tm_mon = v[1] - 1; tm.tm_mday = v[3];
    tm.tm_hour = v[4]; tm.tm_min = v[5]; tm.tm_sec = v[6];
    time_t t = timegm(&tm);
    return EPOCH_DIFF_100NS + (uint64_t)t * 10000000ull + (uint64_t)v[7] * 10000ull;
}
static void GetSystemTime_(CPU *c) { ft_to_st(filetime_now(), A(0)); RETV(); }
static void FileTimeToSystemTime_(CPU *c) { ft_to_st(rd64(A(0)), A(1)); RET(1); }
static void SystemTimeToFileTime_(CPU *c) { wr64(A(1), st_to_ft(A(0))); RET(1); }
static void SystemTimeToTzSpecificLocalTime_(CPU *c) { memcpy(AP(2), AP(1), 16); RET(1); }
static void GetTimeZoneInformation_(CPU *c) { memset(AP(0), 0, 172); RET(0); }
static void timeBeginPeriod_(CPU *c) { RET(0); }
static void timeEndPeriod_(CPU *c) { RET(0); }

static const w64_export_t k32_sync_exports[] = {
    { "KERNEL32.dll", "GetProcessHeap", GetProcessHeap_ },
    { "KERNEL32.dll", "HeapCreate", HeapCreate_ },
    { "KERNEL32.dll", "HeapDestroy", HeapDestroy_ },
    { "KERNEL32.dll", "HeapAlloc", HeapAlloc_ },
    { "KERNEL32.dll", "HeapFree", HeapFree_ },
    { "KERNEL32.dll", "HeapReAlloc", HeapReAlloc_ },
    { "KERNEL32.dll", "HeapSize", HeapSize_ },
    { "KERNEL32.dll", "HeapValidate", HeapValidate_ },
    { "KERNEL32.dll", "HeapCompact", HeapCompact_ },
    { "KERNEL32.dll", "GlobalAlloc", GlobalAlloc_ },
    { "KERNEL32.dll", "GlobalFree", GlobalFree_ },
    { "KERNEL32.dll", "GlobalLock", GlobalLock_ },
    { "KERNEL32.dll", "GlobalUnlock", GlobalUnlock_ },
    { "KERNEL32.dll", "GlobalSize", GlobalSize_ },
    { "KERNEL32.dll", "LocalFree", LocalFree_ },
    { "KERNEL32.dll", "VirtualAlloc", VirtualAlloc_ },
    { "KERNEL32.dll", "VirtualFree", VirtualFree_ },
    { "KERNEL32.dll", "InitializeCriticalSection", InitializeCriticalSection_ },
    { "KERNEL32.dll", "InitializeCriticalSectionAndSpinCount", InitializeCriticalSectionAndSpinCount_ },
    { "KERNEL32.dll", "InitializeCriticalSectionEx", InitializeCriticalSectionEx_ },
    { "KERNEL32.dll", "EnterCriticalSection", EnterCriticalSection_ },
    { "KERNEL32.dll", "TryEnterCriticalSection", TryEnterCriticalSection_ },
    { "KERNEL32.dll", "LeaveCriticalSection", LeaveCriticalSection_ },
    { "KERNEL32.dll", "DeleteCriticalSection", DeleteCriticalSection_ },
    { "KERNEL32.dll", "AcquireSRWLockExclusive", AcquireSRWLockExclusive_ },
    { "KERNEL32.dll", "AcquireSRWLockShared", AcquireSRWLockShared_ },
    { "KERNEL32.dll", "ReleaseSRWLockExclusive", ReleaseSRWLockExclusive_ },
    { "KERNEL32.dll", "ReleaseSRWLockShared", ReleaseSRWLockShared_ },
    { "KERNEL32.dll", "TryAcquireSRWLockExclusive", TryAcquireSRWLockExclusive_ },
    { "KERNEL32.dll", "SleepConditionVariableSRW", SleepConditionVariableSRW_ },
    { "KERNEL32.dll", "WakeConditionVariable", WakeConditionVariable_ },
    { "KERNEL32.dll", "WakeAllConditionVariable", WakeAllConditionVariable_ },
    { "KERNEL32.dll", "InitOnceBeginInitialize", InitOnceBeginInitialize_ },
    { "KERNEL32.dll", "InitOnceComplete", InitOnceComplete_ },
    { "KERNEL32.dll", "CreateEventW", CreateEventW_ },
    { "KERNEL32.dll", "SetEvent", SetEvent_ },
    { "KERNEL32.dll", "ResetEvent", ResetEvent_ },
    { "KERNEL32.dll", "CreateMutexW", CreateMutexW_ },
    { "KERNEL32.dll", "CreateSemaphoreW", CreateSemaphoreW_ },
    { "KERNEL32.dll", "ReleaseSemaphore", ReleaseSemaphore_ },
    { "KERNEL32.dll", "WaitForSingleObject", WaitForSingleObject_ },
    { "KERNEL32.dll", "WaitForSingleObjectEx", WaitForSingleObjectEx_ },
    { "KERNEL32.dll", "WaitForMultipleObjects", WaitForMultipleObjects_ },
    { "KERNEL32.dll", "CreateThread", CreateThread_ },
    { "KERNEL32.dll", "ExitThread", ExitThread_ },
    { "KERNEL32.dll", "FreeLibraryAndExitThread", FreeLibraryAndExitThread_ },
    { "KERNEL32.dll", "GetExitCodeThread", GetExitCodeThread_ },
    { "KERNEL32.dll", "GetCurrentThread", GetCurrentThread_ },
    { "KERNEL32.dll", "GetCurrentThreadId", GetCurrentThreadId_ },
    { "KERNEL32.dll", "GetCurrentProcess", GetCurrentProcess_ },
    { "KERNEL32.dll", "GetCurrentProcessId", GetCurrentProcessId_ },
    { "KERNEL32.dll", "SetThreadPriority", SetThreadPriority_ },
    { "KERNEL32.dll", "Sleep", Sleep_ },
    { "KERNEL32.dll", "TlsAlloc", TlsAlloc_ },
    { "KERNEL32.dll", "TlsFree", TlsFree_ },
    { "KERNEL32.dll", "TlsGetValue", TlsGetValue_ },
    { "KERNEL32.dll", "TlsSetValue", TlsSetValue_ },
    { "KERNEL32.dll", "FlsAlloc", FlsAlloc_ },
    { "KERNEL32.dll", "FlsFree", FlsFree_ },
    { "KERNEL32.dll", "FlsGetValue", FlsGetValue_ },
    { "KERNEL32.dll", "FlsSetValue", FlsSetValue_ },
    { "KERNEL32.dll", "InitializeSListHead", InitializeSListHead_ },
    { "KERNEL32.dll", "InterlockedPushEntrySList", InterlockedPushEntrySList_ },
    { "KERNEL32.dll", "CreateThreadpoolWork", CreateThreadpoolWork_ },
    { "KERNEL32.dll", "SubmitThreadpoolWork", SubmitThreadpoolWork_ },
    { "KERNEL32.dll", "WaitForThreadpoolWorkCallbacks", WaitForThreadpoolWorkCallbacks_ },
    { "KERNEL32.dll", "CloseThreadpoolWork", CloseThreadpoolWork_ },
    { "KERNEL32.dll", "FreeLibraryWhenCallbackReturns", FreeLibraryWhenCallbackReturns_ },
    { "KERNEL32.dll", "QueryPerformanceCounter", QueryPerformanceCounter_ },
    { "KERNEL32.dll", "QueryPerformanceFrequency", QueryPerformanceFrequency_ },
    { "KERNEL32.dll", "GetTickCount", GetTickCount_ },
    { "KERNEL32.dll", "GetSystemTimeAsFileTime", GetSystemTimeAsFileTime_ },
    { "KERNEL32.dll", "GetSystemTime", GetSystemTime_ },
    { "KERNEL32.dll", "FileTimeToSystemTime", FileTimeToSystemTime_ },
    { "KERNEL32.dll", "SystemTimeToFileTime", SystemTimeToFileTime_ },
    { "KERNEL32.dll", "SystemTimeToTzSpecificLocalTime", SystemTimeToTzSpecificLocalTime_ },
    { "KERNEL32.dll", "GetTimeZoneInformation", GetTimeZoneInformation_ },
    { "WINMM.dll", "timeBeginPeriod", timeBeginPeriod_ },
    { "WINMM.dll", "timeEndPeriod", timeEndPeriod_ },
    { 0 }
};

__attribute__((constructor)) static void k32_sync_init(void) { w64_register(k32_sync_exports); }
