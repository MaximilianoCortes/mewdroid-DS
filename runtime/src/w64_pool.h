/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
/* Where the small blocks of the game's heap come from (k32_sync.c). While it loads, the game asks for millions of them from
 * a dozen threads and frees few, so the caches of each thread ran dry and nearly every request ended in Android's allocator:
 * its locks and checks were some 10 % of the CPU time of a start (simpleperf, AYN Thor).
 *
 * Each thread cuts new blocks one after another from a piece of memory of its own, with no lock. Freed blocks that no longer
 * fit in the thread's cache go by the dozen to a list for each size that all threads share. They are never given back
 * to the system: other blocks of the same size will use them. */
#pragma once
#include <stddef.h>

enum { POOL_CLASSES = 64, POOL_BATCH = 12 };        /* class c: 16 * c bytes for the game and 16 before them */
#define POOL_BLOCK(c) (((size_t)(c) + 1) << 4)

struct pool_piece { unsigned char *at, *end; };     /* what is left of the thread's own memory; starts as zeros */

/* Up to POOL_BATCH blocks of class c that were used before (what they hold is not touched, but for the first 16 bytes). */
int  w64_pool_take(size_t c, void **out);
void w64_pool_give(size_t c, void *const *blocks, int n);
/* A new block, all zeros. NULL: no memory. */
void *w64_pool_cut(struct pool_piece *p, size_t c);
/* The thread ends: the rest is for the next one. */
void w64_pool_end(struct pool_piece *p);
