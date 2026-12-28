/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
/* The game cuts every shape of its SWF drawings into triangles with libtess2 while it loads: about half of all the
 * translated code of a start. That library is free software, so here it is compiled for the host instead. w64_jit.c
 * (nat_tess_add, nat_tess_run) sends the game's calls here; the game's own tesselator object only gets the result.
 *
 * The version is the one in the game (libtess2 1.0.2, commit fc52516) with its sums in the order that the game's compiler
 * left them (one place, VertexWeights in sweep.c), so every vertex comes out with the same bits.
 * tools/mew_tess_test.c runs the game's own bytes on x86-64 against this file. */
#include <setjmp.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "mew_tess.h"

/* setjmp only covers running out of memory; the plain one asks the kernel for the signal mask in every call */
#undef setjmp
#undef longjmp
#define setjmp(e) _setjmp(e)
#define longjmp(e, v) _longjmp(e, v)
#ifndef NDEBUG
#define NDEBUG
#endif
#include "../libtess2/tess.h"
#include "../libtess2/bucketalloc.c"
#include "../libtess2/dict.c"
#include "../libtess2/geom.c"
#undef Swap
#include "../libtess2/mesh.c"
#include "../libtess2/priorityq.c"
#include "../libtess2/sweep.c"
#include "../libtess2/tess.c"

/* ---- memory: one after another, all given back at once when the shape is done ---- */
enum { CHUNK = 1 << 20, HEAD = 16 };
typedef struct chunk { struct chunk *next; size_t size, used; uint64_t pad; } chunk_t;
_Static_assert(sizeof(chunk_t) % 16 == 0, "blocks are aligned to 16");

typedef struct {
    chunk_t        *mem;            /* the newest first; the last one stays for the next shape */
    TESStesselator *tess;           /* NULL: no contour yet */
    uint64_t        owner;          /* the game's object these contours are for, */
    uint32_t        points;         /* and how many points it has been told about */
} work_t;
static __thread work_t t_work;

static void *mem_alloc(void *u, unsigned n)
{
    work_t *w = u;
    size_t need = (((size_t)n + 15) & ~(size_t)15) + HEAD;
    if (!w->mem || w->mem->size - w->mem->used < need) {
        size_t size = need > CHUNK - sizeof(chunk_t) ? need : CHUNK - sizeof(chunk_t);
        chunk_t *c = malloc(sizeof *c + size);
        if (!c) return NULL;
        *c = (chunk_t){ .next = w->mem, .size = size };
        w->mem = c;
    }
    uint8_t *p = (uint8_t *)(w->mem + 1) + w->mem->used;
    w->mem->used += need;
    memcpy(p, &n, sizeof n);
    return p + HEAD;
}
static void *mem_realloc(void *u, void *old, unsigned n)
{
    unsigned had = 0;
    if (old) memcpy(&had, (uint8_t *)old - HEAD, sizeof had);
    if (old && n <= had) return old;
    void *p = mem_alloc(u, n);
    if (p && old) memcpy(p, old, had);
    return p;
}
static void mem_free(void *u, void *p) { (void)u; (void)p; }

static void forget(work_t *w)
{
    chunk_t *keep = NULL;
    for (chunk_t *c = w->mem, *next; c; c = next) {
        next = c->next;
        if (!keep && c->size == CHUNK - sizeof(chunk_t)) { keep = c; c->next = NULL; c->used = 0; }
        else free(c);
    }
    *w = (work_t){ .mem = keep };
}

static TESStesselator *tess_new(work_t *w)
{
    /* smaller buckets than the 512 it takes by default: most shapes have a few dozen points. The result does not depend on it */
    TESSalloc a = { mem_alloc, mem_realloc, mem_free, w, 128, 128, 64, 64, 64, 0 };
    return tessNewTess(&a);
}

/* `seen`: the points that the game's object says it has. Another number than ours means that the contours kept here are
 * from an object that was thrown away, at the same address. */
int mew_tess_add(uint64_t owner, uint32_t seen, int cdt, int reverse, const float *xy, int32_t n)
{
    work_t *w = &t_work;
    if (w->tess && (w->owner != owner || w->points != seen)) forget(w);
    if (!w->tess) {
        if (seen || !(w->tess = tess_new(w))) { forget(w); return 0; }
        w->owner = owner;
    }
    w->tess->processCDT = cdt;
    w->tess->reverseContours = reverse;
    tessAddContour(w->tess, 2, xy, 2 * sizeof(float), n);
    if (n > 0) w->points += (uint32_t)n;
    return !w->tess->outOfMemory;
}

int mew_tess_run(uint64_t owner, uint32_t seen, const float *normal, struct mew_tess_result *r)
{
    work_t *w = &t_work;
    memset(r, 0, sizeof *r);
    if (!w->tess || w->owner != owner || w->points != seen) { forget(w); return 0; }
    if (!tessTesselate(w->tess, TESS_WINDING_ODD, TESS_POLYGONS, 3, 2, normal)) return 0;
    r->vertices = tessGetVertices(w->tess);
    r->indices = tessGetVertexIndices(w->tess);
    r->nvertices = tessGetVertexCount(w->tess);
    r->elements = tessGetElements(w->tess);
    r->nelements = tessGetElementCount(w->tess);
    return 1;
}

void mew_tess_done(void) { forget(&t_work); }

void mew_tess_trim(void)
{
    if (t_work.tess) return;
    for (chunk_t *c = t_work.mem, *next; c; c = next) {
        next = c->next;
        free(c);
    }
    t_work.mem = NULL;
}
