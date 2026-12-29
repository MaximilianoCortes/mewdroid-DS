#include "w64_weather.h"
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

/* Percent of the particles that stay: as few as still look like that weather. Wind is what costs the most, and its dust is almost
 * transparent (3 %), so it is the dust that goes, and the leaves and scraps that show it stay. A name may be in both files. */
static const struct { const char *name; int keep; } g_keep[] = {
    { "Rain", 50 }, { "AcidRain", 60 },
    { "Snow", 50 }, { "SandStorm", 35 }, { "Meteornado", 35 },
    { "WindLeaves", 45 }, { "WindDebris", 45 }, { "WindDust", 10 }, { "WindWisps", 70 },
    { "Fog", 60 }, { "Mist", 60 }, { "DarkFog", 60 },
    { "HeatWave_Particles", 60 }, { "HeatWave_Distortion", 60 },
    { "Firestorm_Fire", 60 }, { "Firestorm_Embers", 60 }, { "Firestorm_Distortion", 60 },
    { "Firenado_Fire", 60 }, { "Firenado_Embers", 60 }, { "BloodRain", 60 },
    /* the house */
    { "RainB", 50 }, { "RainM", 50 }, { "RainF", 50 }, { "TRainB", 35 }, { "TRainM", 35 }, { "TRainF", 35 },
    { "SnowB", 50 }, { "SnowM", 50 }, { "SnowF", 50 }, { "WindLeavesF", 45 }, { "WindLeavesB", 45 },
};

static int keep_of(const char *s, size_t n)
{
    for (size_t i = 0; i < sizeof g_keep / sizeof *g_keep; i++)
        if (strlen(g_keep[i].name) == n && !memcmp(g_keep[i].name, s, n)) return g_keep[i].keep;
    return 0;
}

static int blank(char c) { return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == ','; }

void w64_weather_text(w64_edits *x, const char *t, size_t n, off_t at)
{
    int depth = 0, keep = 0, rate = 0;
    const char *last = NULL; size_t ln = 0;     /* the word before a "{" is the name of what it opens */
    for (size_t i = 0; i < n;) {
        char c = t[i];
        if (blank(c)) { i++; continue; }
        if (c == '/' && i + 1 < n && t[i + 1] == '/') { while (i < n && t[i] != '\n') i++; continue; }
        if (c == '/' && i + 1 < n && t[i + 1] == '*') { for (i += 2; i + 1 < n && !(t[i] == '*' && t[i + 1] == '/');) i++; i += 2; continue; }
        if (c == '"') { for (i++; i < n && t[i] != '"';) i += t[i] == '\\' ? 2 : 1; i++; last = NULL; rate = 0; continue; }
        if (c == '{' || c == '[') { if (depth++ == 0) keep = c == '{' && last ? keep_of(last, ln) : 0; last = NULL; rate = 0; i++; continue; }
        if (c == '}' || c == ']') { if (depth > 0) depth--; last = NULL; rate = 0; i++; continue; }
        size_t j = i;
        while (j < n && !blank(t[j]) && !strchr("{}[]\"", t[j]) && !(t[j] == '/' && j + 1 < n && (t[j + 1] == '/' || t[j + 1] == '*'))) j++;
        if (j == i) { i++; continue; }
        last = t + i; ln = j - i;
        if (rate && ln < sizeof x->e[0].s) {
            long v = 0; size_t k = 0;
            while (k < ln && t[i + k] >= '0' && t[i + k] <= '9') v = v * 10 + (t[i + k++] - '0');
            long to = (v * keep + 50) / 100;
            if (k == ln && to > 0 && to < v && x->n < (int)(sizeof x->e / sizeof *x->e)) {
                w64_edit *e = &x->e[x->n++];
                char num[24]; int d = snprintf(num, sizeof num, "%ld", to);      /* never longer: it is a smaller number */
                e->at = at + (off_t)i; e->len = (unsigned char)ln;
                memset(e->s, ' ', sizeof e->s); memcpy(e->s, num, (size_t)d);
                if (x->n == 1 || e->at < x->lo) x->lo = e->at;
                if (x->n == 1 || e->at + (off_t)ln > x->hi) x->hi = e->at + (off_t)ln;
            }
        }
        rate = depth == 1 && keep && ln == 9 && !memcmp(last, "emit_rate", 9);
        i = j;
    }
}

static int all(int fd, void *p, size_t n, off_t at)
{
    for (size_t d = 0; d < n;) { ssize_t k = pread(fd, (char *)p + d, n - d, at + (off_t)d); if (k <= 0) return 0; d += (size_t)k; }
    return 1;
}

/* u32 count, then for each file u16 length of its name, name, u32 size; the files follow in that order */
w64_edits *w64_weather_gpak(int fd)
{
    static const char *const want[] = { "data/particles.gon", "data/particles2d.gon" };
    struct { off_t at; uint32_t size; } f[2] = { { 0, 0 }, { 0, 0 } };
    enum { MAX = 8 << 20 };
    struct stat st;
    off_t end = fstat(fd, &st) ? 0 : st.st_size;
    size_t n = end > MAX ? MAX : end > 0 ? (size_t)end : 0, p = 4;
    uint32_t count; uint64_t off = 0;
    unsigned char *d = n > 4 ? malloc(n) : NULL;
    w64_edits *x = NULL;
    if (!d || !all(fd, d, n, 0)) goto out;
    memcpy(&count, d, 4);
    for (uint32_t i = 0; i < count; i++) {
        uint16_t l; uint32_t s;
        if (p + 2 > n) goto out;
        memcpy(&l, d + p, 2);
        if (p + 2 + l + 4 > n) goto out;
        memcpy(&s, d + p + 2 + l, 4);
        for (int k = 0; k < 2; k++)
            if (strlen(want[k]) == l && !memcmp(want[k], d + p + 2, l)) { f[k].at = (off_t)off; f[k].size = s; }
        p += 2u + l + 4u; off += s;
    }
    if (!(x = calloc(1, sizeof *x))) goto out;
    for (int k = 0; k < 2; k++) {
        off_t at = f[k].at + (off_t)p;
        char *t = f[k].size && f[k].size < MAX && at + (off_t)f[k].size <= end ? malloc(f[k].size) : NULL;
        if (t && all(fd, t, f[k].size, at)) w64_weather_text(x, t, f[k].size, at);
        free(t);
    }
    if (!x->n) { free(x); x = NULL; }
out:
    free(d);
    return x;
}

void w64_edits_apply(const w64_edits *x, void *dst, off_t at, size_t n)
{
    if (at >= x->hi || at + (off_t)n <= x->lo) return;
    for (int i = 0; i < x->n; i++)
        for (int k = 0; k < x->e[i].len; k++) {
            off_t o = x->e[i].at + k - at;
            if (o >= 0 && o < (off_t)n) ((char *)dst)[o] = x->e[i].s[k];
        }
}
