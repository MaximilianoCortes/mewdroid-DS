#include "w64_readahead.h"
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define RA_FILE (1 << 20)       /* smaller files are read as always */
#define RA_MIN  (16 << 10)      /* first block after a jump */
#define RA_MAX  (256 << 10)     /* it doubles up to here while the reads follow one another */
#define RA_BIG  (64 << 10)      /* a read of this size gains nothing: straight from the file */

struct w64_ra {
    pthread_mutex_t mu;         /* the position belongs to the handle, and threads may share it */
    int fd;
    off_t pos;                  /* where the next read starts */
    off_t at;                   /* what of the file is in buf: [at, at + len) */
    size_t len, step;
    unsigned gen;
    w64_edits *edits;           /* or NULL */
    unsigned char *buf;         /* RA_MAX, from the first small read on */
};

static _Atomic unsigned g_gen;
void w64_ra_wrote(void) { atomic_fetch_add_explicit(&g_gen, 1, memory_order_release); }

w64_ra *w64_ra_new(int fd)
{
    struct stat st;
    int fl = fcntl(fd, F_GETFL);
    if (fl < 0 || (fl & O_ACCMODE) != O_RDONLY || fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size < RA_FILE) return NULL;
    off_t pos = lseek(fd, 0, SEEK_CUR);
    w64_ra *r = pos < 0 ? NULL : calloc(1, sizeof *r);
    if (!r) return NULL;
    pthread_mutex_init(&r->mu, NULL);
    r->fd = fd; r->pos = pos; r->step = RA_MIN;
    return r;
}

void w64_ra_free(w64_ra *r)
{
    if (!r) return;
    pthread_mutex_destroy(&r->mu);
    free(r->buf);
    free(r->edits);
    free(r);
}

void w64_ra_edits(w64_ra *r, w64_edits *x) { r->edits = x; }

static ssize_t pread_(int fd, void *p, size_t n, off_t at)
{
    ssize_t k;
    do k = pread(fd, p, n, at); while (k < 0 && errno == EINTR);
    return k;
}

ssize_t w64_ra_read(w64_ra *r, void *dst, size_t n)
{
    size_t done = 0;
    ssize_t k = 0;
    pthread_mutex_lock(&r->mu);
    off_t from = r->pos;
    unsigned gen = atomic_load_explicit(&g_gen, memory_order_acquire);
    if (gen != r->gen) { r->gen = gen; r->len = 0; }
    while (done < n) {
        if (r->pos >= r->at && r->pos < r->at + (off_t)r->len) {
            size_t o = (size_t)(r->pos - r->at), m = r->len - o;
            if (m > n - done) m = n - done;
            memcpy((char *)dst + done, r->buf + o, m);
            done += m; r->pos += (off_t)m;
            continue;
        }
        if (n - done >= RA_BIG || (!r->buf && !(r->buf = malloc(RA_MAX)))) {
            k = pread_(r->fd, (char *)dst + done, n - done, r->pos);
            if (k <= 0) break;
            done += (size_t)k; r->pos += k;
            continue;
        }
        r->step = r->len && r->pos == r->at + (off_t)r->len ? (r->step < RA_MAX ? r->step * 2 : RA_MAX) : RA_MIN;
        size_t want = r->step > n - done ? r->step : n - done;
        r->len = 0;
        k = pread_(r->fd, r->buf, want, r->pos);
        if (k <= 0) break;
        r->at = r->pos; r->len = (size_t)k;
    }
    if (r->edits && done) w64_edits_apply(r->edits, dst, from, done);
    pthread_mutex_unlock(&r->mu);
    return done ? (ssize_t)done : k;
}

off_t w64_ra_seek(w64_ra *r, off_t off, int whence)
{
    struct stat st;
    off_t base = 0, to = -1;
    pthread_mutex_lock(&r->mu);
    if (whence == SEEK_CUR) base = r->pos;
    else if (whence == SEEK_END) base = fstat(r->fd, &st) ? -1 : st.st_size;
    if (base < 0 || __builtin_add_overflow(base, off, &to) || to < 0) { errno = EINVAL; to = -1; }
    else r->pos = to;
    pthread_mutex_unlock(&r->mu);
    return to;
}
