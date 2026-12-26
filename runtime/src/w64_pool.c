/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
#define _GNU_SOURCE
#include <pthread.h>
#include <stdint.h>
#include <string.h>
#include <sys/mman.h>
#include "w64_pool.h"

#define PIECE  (64u << 10)
#define REGION (4u << 20)
enum { SPARE = 64, WORTH = 2048 };

struct link;
/* one cache line each: two threads that use different sizes do not get in each other's way */
static struct { pthread_mutex_t mu; struct link *first; } __attribute__((aligned(128))) g_lists[POOL_CLASSES] =
    { [0 ... POOL_CLASSES - 1] = { .mu = PTHREAD_MUTEX_INITIALIZER } };
static pthread_mutex_t g_mu = PTHREAD_MUTEX_INITIALIZER;
static struct pool_piece g_region, g_spare[SPARE];
static int g_nspare;

/* A bundle is a chain of up to POOL_BATCH blocks: in the 16 bytes before the game's data, where k32_sync.c keeps the size of a block
 * in use, each has the next one, and the first also the next bundle. So the lock is only held to put or take one pointer; walking the
 * chain, which is not in this core's cache, happens outside. (With it inside, the threads of the loader waited for each other
 * 400,000 times in a start, and it was slower than Android's allocator.) */
struct link { struct link *block, *bundle; };
_Static_assert(sizeof(struct link) == 16, "fits before the data");

static void lock(pthread_mutex_t *m)
{
    for (int i = 0; i < 64; i++) {
        if (!pthread_mutex_trylock(m)) return;
#if defined(__aarch64__)
        __asm__ volatile("isb");                /* a short wait; "yield" does nothing on these cores */
#elif defined(__x86_64__)
        __builtin_ia32_pause();
#endif
    }
    pthread_mutex_lock(m);
}

int w64_pool_take(size_t c, void **out)
{
    if (!__atomic_load_n(&g_lists[c].first, __ATOMIC_RELAXED)) return 0;        /* nothing there: not worth the lock */
    lock(&g_lists[c].mu);
    struct link *b = g_lists[c].first;
    if (b) __atomic_store_n(&g_lists[c].first, b->bundle, __ATOMIC_RELAXED);
    pthread_mutex_unlock(&g_lists[c].mu);
    int n = 0;
    for (; b && n < POOL_BATCH; b = b->block) out[n++] = b;
    return n;
}

void w64_pool_give(size_t c, void *const *blocks, int n)
{
    for (; n > 0; blocks += POOL_BATCH, n -= POOL_BATCH) {
        int m = n < POOL_BATCH ? n : POOL_BATCH;
        struct link *f = blocks[0];
        for (int i = 0; i < m; i++) ((struct link *)blocks[i])->block = i + 1 < m ? blocks[i + 1] : NULL;
        lock(&g_lists[c].mu);
        f->bundle = g_lists[c].first;
        __atomic_store_n(&g_lists[c].first, f, __ATOMIC_RELAXED);
        pthread_mutex_unlock(&g_lists[c].mu);
    }
}

static int new_piece(struct pool_piece *p)
{
    int ok = 1;
    lock(&g_mu);
    if (g_nspare) *p = g_spare[--g_nspare];
    else {
        if (g_region.at == g_region.end) {
            void *m = mmap(NULL, REGION, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
            if (m == MAP_FAILED) ok = 0;
            else g_region = (struct pool_piece){ m, (unsigned char *)m + REGION };
        }
        if (ok) { *p = (struct pool_piece){ g_region.at, g_region.at + PIECE }; g_region.at += PIECE; }
    }
    pthread_mutex_unlock(&g_mu);
    return ok;
}

void *w64_pool_cut(struct pool_piece *p, size_t c)
{
    size_t need = POOL_BLOCK(c);
    while ((size_t)(p->end - p->at) < need) if (!new_piece(p)) return NULL;     /* loses what was left, under 1 KB */
    void *b = p->at;
    p->at += need;
    return b;
}

void w64_pool_end(struct pool_piece *p)
{
    if (p->end - p->at >= WORTH) {
        pthread_mutex_lock(&g_mu);
        if (g_nspare < SPARE) g_spare[g_nspare++] = *p;
        pthread_mutex_unlock(&g_mu);
    }
    *p = (struct pool_piece){ 0 };
}
