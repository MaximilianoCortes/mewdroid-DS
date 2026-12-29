#pragma once
/* Read-ahead for the files the game only reads.
 *
 * The game reads resources.gpak 4 KB at a time, some 200,000 calls when it starts, and more than
 * half of the time of the thread that loads was spent going in and out of the kernel. Here a
 * sequential reader gets its 4 KB out of a block read in one go. What it receives, where the
 * position ends and what the end of the file looks like are those of read() and lseek(). */
#include <stddef.h>
#include <sys/types.h>
#include "w64_weather.h"

typedef struct w64_ra w64_ra;

w64_ra *w64_ra_new(int fd);                             /* NULL: not worth it, use the file as it is */
void w64_ra_free(w64_ra *r);                            /* does not close the file */
ssize_t w64_ra_read(w64_ra *r, void *dst, size_t n);    /* as read(): bytes, 0 at the end, -1 and errno */
off_t w64_ra_seek(w64_ra *r, off_t off, int whence);    /* as lseek() */
void w64_ra_edits(w64_ra *r, w64_edits *x);             /* what is read comes with these changes; r frees them */
void w64_ra_wrote(void);                                /* the game wrote to some file: what is read ahead may be old */
