/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
#define _GNU_SOURCE
#include "w64_own.h"
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <unistd.h>

#define OWN_MAX (64 << 20)   /* a save is under 1 MB; nothing big is ever written by the game */

int w64_own(const char *path)
{
    char tmp[1100];
    struct stat st, now;
    int e = 0, out = -1, in = open(path, O_RDONLY | O_CLOEXEC);
    if (in < 0) return errno;
    if (fstat(in, &st)) e = errno;
    else if (!S_ISREG(st.st_mode)) e = EINVAL;
    else if (st.st_size > OWN_MAX) e = EFBIG;
    else if ((size_t)snprintf(tmp, sizeof tmp, "%s.XXXXXX", path) >= sizeof tmp) e = ENAMETOOLONG;
    else if ((out = mkostemp(tmp, O_CLOEXEC)) < 0) e = errno;
    if (e) { close(in); return e; }

    char *b = malloc(65536);
    off_t done = 0;
    ssize_t n = 0;
    while (b && (n = read(in, b, 65536)) > 0) {
        for (ssize_t o = 0, w; o < n; o += w)
            if ((w = write(out, b + o, (size_t)(n - o))) <= 0) { e = w < 0 ? errno : EIO; break; }
        if (e) break;
        done += n;
    }
    if (!e && !b) e = ENOMEM;
    if (!e && n < 0) e = errno;
    free(b);
    /* whole, and on the disk, before it takes the other's place */
    if (!e && (fstat(in, &now) || done != st.st_size || now.st_size != st.st_size)) e = EIO;
    if (!e) {
        struct timespec t[2] = { st.st_atim, st.st_mtim };
        fchmod(out, 0660);
        futimens(out, t);
        if (fsync(out)) e = errno;
    }
    if (close(out) && !e) e = errno;
    close(in);
    if (!e && rename(tmp, path)) e = errno;
    if (e) unlink(tmp);
    return e;
}
