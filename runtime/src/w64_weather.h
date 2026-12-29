#pragma once
/* Fewer weather particles, for phones where rain, snow or a sandstorm drops the frame rate (issue #14).
 *
 * The game describes each cloud of particles in text, data/particles.gon and data/particles2d.gon inside resources.gpak, and
 * "emit_rate" is how many are born each second. Here the ones of the weather are given a lower number as the game reads them. The
 * new number takes the room of the old one, so nothing in the file moves, and the file on disk is never written.
 * What the weather does (damage, wind, water, lightning) is in other files, which are not touched. */
#include <stddef.h>
#include <sys/types.h>

typedef struct { off_t at; unsigned char len; char s[12]; } w64_edit;       /* these bytes in place of those at `at` */
typedef struct { int n; off_t lo, hi; w64_edit e[64]; } w64_edits;          /* in order; all of them in [lo, hi) */

/* The edits for one text that starts at `at` in the file. */
void w64_weather_text(w64_edits *x, const char *text, size_t n, off_t at);
/* The edits for a resources.gpak, or NULL if there is nothing to change. Free with free(). */
w64_edits *w64_weather_gpak(int fd);
/* `n` bytes of the file, read from `at`, are in dst. */
void w64_edits_apply(const w64_edits *x, void *dst, off_t at, size_t n);
