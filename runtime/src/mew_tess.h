/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
/* libtess2 on the host, for the game's calls (mew_tess.c). One shape at a time in each thread. */
#pragma once
#include <stdint.h>

struct mew_tess_result {
    const float *vertices;          /* x, y */
    const int32_t *indices, *elements;      /* elements: three vertices each */
    int32_t nvertices, nelements;
};
/* A contour of n points for the game's object `owner`, which had `seen` until now. 0: no memory. */
int mew_tess_add(uint64_t owner, uint32_t seen, int cdt, int reverse, const float *xy, int32_t n);
/* The triangles of all of them, valid until mew_tess_done, which always has to follow. 0: nothing, as tessTesselate. */
int mew_tess_run(uint64_t owner, uint32_t seen, const float *normal, struct mew_tess_result *r);
void mew_tess_done(void);
