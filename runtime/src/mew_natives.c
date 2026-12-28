/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
/* Hot functions of Mewgenics (addresses of 1.1.21239; mew_build.c has those of each build) on the host; w64_jit.c (install_natives) calls them straight
 * from translated code. tools/mew_natives_test.c runs the game's own bytes on x86-64 against each of them.
 *
 * 0x140dabee0, memcmp (6077 call sites, ~1.5 % of the game thread): the CRT's returns exactly -1, 0 or 1, compares
 * bytes unsigned, and sets eax only (the upper half of rax is zero, also for -1). */
#include <stdint.h>
#include <string.h>
#if defined(__aarch64__)
#include <arm_neon.h>
#endif

uint32_t mew_memcmp(const void *a, const void *b, size_t n)
{
    if (!n || a == b) return 0;
    const uint8_t *pa = (const uint8_t *)a, *pb = (const uint8_t *)b;
    if (pa[0] != pb[0]) return pa[0] < pb[0] ? 0xFFFFFFFFu : 1u;
    if (n == 1) return 0;
    int r = memcmp(pa + 1, pb + 1, n - 1);
    return r < 0 ? 0xFFFFFFFFu : r > 0;
}

/* 0x140124df0: find a std::string key in one of the game's flat hash maps.
 * 568 call sites, 4-6 % of the game thread in a fight (simpleperf on an AYN Thor, the Performance report on a Mali
 * phone): it scans control bytes 16 at a time with pcmpeqb/pmovmskb, which take several instructions each on ARM.
 *
 * The game's code (MSVC, x64):  iterator *find(map *this, iterator *ret, const std::string *key, uint64_t hash)
 *   map:      +0x00 control bytes, +0x08 slots (40 bytes: a std::string key and 8 bytes of value), +0x18 mask
 *   probing:  start at (hash >> 7) & mask, look for (hash & 0x7f) in 16 control bytes, then +16, +32, … (triangular);
 *             a group holding an empty byte (0x80) ends the search
 *   found:    ret[0] = control + i, ret[1] = slots + 40 * i;   not found: ret[0] = control + mask (ret[1] untouched)
 *   key:      equal size, and the same bytes (MSVC string: inline when its capacity at +0x18 is <= 15, else a pointer)
 */

static inline uint64_t ld64(const uint8_t *p) { uint64_t v; memcpy(&v, p, 8); return v; }
static inline uint32_t ld32(const uint8_t *p) { uint32_t v; memcpy(&v, p, 4); return v; }
static inline uint16_t ld16(const uint8_t *p) { uint16_t v; memcpy(&v, p, 2); return v; }
static inline const uint8_t *str_bytes(const uint8_t *s)
{
    return ld64(s + 0x18) > 15 ? (const uint8_t *)(uintptr_t)ld64(s) : s;
}

static inline int bytes_eq(const uint8_t *a, const uint8_t *b, size_t n)
{
    if (n == 0) return 1;
    if (n <= 16) {
        if (n >= 8) {
            return ld64(a) == ld64(b) && ld64(a + n - 8) == ld64(b + n - 8);
        }
        if (n >= 4) {
            return ld32(a) == ld32(b) && ld32(a + n - 4) == ld32(b + n - 4);
        }
        if (n >= 2) {
            return ld16(a) == ld16(b) && a[n - 1] == b[n - 1];
        }
        return a[0] == b[0];
    }
    return memcmp(a, b, n) == 0;
}

/* One bit per byte of the group that is `v` (x86), or four (NEON has no movemask; narrowing by 4 bits gives a nibble each). */
#if defined(__aarch64__)
#define GROUP_BITS 4
static inline uint64_t group_mask(uint8x16_t gv, uint8x16_t target)
{
    uint8x16_t e = vceqq_u8(gv, target);
    return vget_lane_u64(vreinterpret_u64_u8(vshrn_n_u16(vreinterpretq_u16_u8(e), 4)), 0) & 0x1111111111111111ull;
}
#else
#define GROUP_BITS 1
static inline uint64_t group_is(const uint8_t *g, uint8_t v)
{
    uint64_t m = 0;
    for (int i = 0; i < 16; i++) m |= (uint64_t)(g[i] == v) << i;
    return m;
}
#endif

uint64_t *mew_strmap_find(const uint8_t *map, uint64_t *ret, const uint8_t *key, uint64_t hash)
{
    const uint8_t *ctrl = (const uint8_t *)(uintptr_t)ld64(map);
    const uint8_t *slots = (const uint8_t *)(uintptr_t)ld64(map + 8);
    uint64_t mask = ld64(map + 0x18), pos = (hash >> 7) & mask, step = 0;
    uint8_t h2 = (uint8_t)(hash & 0x7f);
    uint64_t ksize = ld64(key + 0x10);
    const uint8_t *kbytes = str_bytes(key);
#if defined(__aarch64__)
    const uint8x16_t vh2 = vdupq_n_u8(h2);
    const uint8x16_t vempty = vdupq_n_u8(0x80);
#endif
    for (;;) {
        const uint8_t *g = ctrl + pos;
#if defined(__aarch64__)
        uint8x16_t gv = vld1q_u8(g);
        uint64_t hit = group_mask(gv, vh2);
#else
        uint64_t hit = group_is(g, h2);
#endif
        for (; hit; hit &= hit - 1) {
            uint64_t i = (pos + (uint64_t)(__builtin_ctzll(hit) / GROUP_BITS)) & mask;
            const uint8_t *s = slots + 40 * i;
            if (ld64(s + 0x10) != ksize) continue;
            if (!bytes_eq(str_bytes(s), kbytes, ksize)) continue;
            ret[0] = (uint64_t)(uintptr_t)(ctrl + i);
            ret[1] = (uint64_t)(uintptr_t)s;
            return ret;
        }
#if defined(__aarch64__)
        if (group_mask(gv, vempty)) {
#else
        if (group_is(g, 0x80)) {
#endif
            ret[0] = (uint64_t)(uintptr_t)(ctrl + mask);
            return ret;
        }
        step += 16;
        pos = (pos + step) & mask;
    }
}

/* The two loops where the sound engine spends most of its thread: two thirds of it on an AYN Thor, and that thread was using more
 * than the game's own in the title screen. The game does the second one a float at a time.
 *
 * 0x140d8a1f0: void gain(float *p, uint32_t n, float g), p[i] *= g.
 * 0x140d8add0: void mix(uint32_t frames, ?, ?, const float *in, float *out, const float m[4]), stereo into stereo:
 *   out[L] += in[R]*m[1] + in[L]*m[0];  out[R] += in[R]*m[3] + in[L]*m[2]
 * The same products and sums in the same order, four at a time, so the result is the same to the last bit
 * (but a -0 can stay -0 where silence is added). Nothing here may be fused (-ffp-contract=off). */
typedef float f4 __attribute__((vector_size(16)));
static inline f4 ldf4(const float *p) { f4 v; memcpy(&v, p, 16); return v; }
static inline void stf4(float *p, f4 v) { memcpy(p, &v, 16); }
/* Nearly all the game hands over is silence: in a fight, 99 of 100 samples of the first and 97 of the second are +0 in blocks.
 * Those are only read: +0 times a gain that is neither negative nor infinite is +0, and adding nothing changes nothing. */
#if defined(__aarch64__)
static inline int quiet16(const float *p)
{
    uint32x4_t a = vld1q_u32((const uint32_t *)p);
    uint32x4_t b = vld1q_u32((const uint32_t *)(p + 4));
    uint32x4_t c = vld1q_u32((const uint32_t *)(p + 8));
    uint32x4_t d = vld1q_u32((const uint32_t *)(p + 12));
    return vmaxvq_u32(vorrq_u32(vorrq_u32(a, b), vorrq_u32(c, d))) == 0;
}
#else
typedef uint64_t u2 __attribute__((vector_size(16)));
static inline int quiet16(const float *p)
{
    u2 a, b, c, d;
    memcpy(&a, p, 16); memcpy(&b, p + 4, 16); memcpy(&c, p + 8, 16); memcpy(&d, p + 12, 16);
    a |= b | c | d;
    return !(a[0] | a[1]);
}
#endif

void mew_snd_gain(float *p, uint32_t n, float g)
{
    if (!n || g == 1.0f) return;
    const f4 k = { g, g, g, g };
    const int quiet = __builtin_isfinite(g) && !__builtin_signbit(g);
    uint32_t i = 0;
    for (; n - i >= 16; i += 16) {
        if (quiet && quiet16(p + i)) continue;
        f4 a = ldf4(p + i) * k, b = ldf4(p + i + 4) * k, c = ldf4(p + i + 8) * k, d = ldf4(p + i + 12) * k;
        stf4(p + i, a); stf4(p + i + 4, b); stf4(p + i + 8, c); stf4(p + i + 12, d);
    }
    for (; n - i >= 4; i += 4) stf4(p + i, ldf4(p + i) * k);
    for (; i < n; i++) p[i] *= g;
}

/* 0 and nothing done: one lies half on top of the other, and there the game's own order of reads and writes counts */
int mew_snd_mix(uint32_t frames, const float *in, float *out, const float *m)
{
    size_t n = frames, i = 0;
    uintptr_t a = (uintptr_t)in, b = (uintptr_t)out;
    if (a != b && a < b + 8 * n && b < a + 8 * n) return 0;
    if (!n) return 1;
    const float ll = m[0], lr = m[1], rl = m[2], rr = m[3];
    if (ll == 0.f && lr == 0.f && rl == 0.f && rr == 0.f) return 1;
    const int quiet = __builtin_isfinite(ll) && __builtin_isfinite(lr) && __builtin_isfinite(rl) && __builtin_isfinite(rr);
    if (lr == 0.f && rl == 0.f) {
        /* Standard un-cross-panned stereo (most buses): half the vector ops, zero shuffles. */
        const f4 ks = { ll, rr, ll, rr };
#define MIX2S(k) { stf4(out + 2 * i + (k), ldf4(in + 2 * i + (k)) * ks + ldf4(out + 2 * i + (k))); }
        for (; n - i >= 8; i += 8) { if (quiet && quiet16(in + 2 * i)) continue; MIX2S(0) MIX2S(4) MIX2S(8) MIX2S(12) }
        for (; n - i >= 2; i += 2) MIX2S(0)
#undef MIX2S
        if (i < n) {
            out[2 * i] += in[2 * i] * ll;
            out[2 * i + 1] += in[2 * i + 1] * rr;
        }
        return 1;
    }
    const f4 kl = { ll, rl, ll, rl }, kr = { lr, rr, lr, rr };
#define MIX2(k) { f4 v = ldf4(in + 2 * i + (k)); \
                  stf4(out + 2 * i + (k), (__builtin_shufflevector(v, v, 1, 1, 3, 3) * kr + __builtin_shufflevector(v, v, 0, 0, 2, 2) * kl) \
                                          + ldf4(out + 2 * i + (k))); }
    for (; n - i >= 8; i += 8) { if (quiet && quiet16(in + 2 * i)) continue; MIX2(0) MIX2(4) MIX2(8) MIX2(12) }
    for (; n - i >= 2; i += 2) MIX2(0)
#undef MIX2
    if (i < n) {
        float l = in[2 * i], r = in[2 * i + 1];
        float x = r * lr + l * ll + out[2 * i], y = r * rr + l * rl + out[2 * i + 1];
        out[2 * i] = x; out[2 * i + 1] = y;
    }
    return 1;
}
