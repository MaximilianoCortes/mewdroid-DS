/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * mew_dxt.c - stb_dxt's DXT5 with NEON. The game compresses all its drawings as it loads them: a quarter of the work of its first
 * minute. Whole numbers go sixteen pixels at a time; the few sums with decimals are stb_dxt's own, in its order, so that every
 * block comes out the same (tools/mew_dxt_test.c compares them).
 */
#define STB_DXT_STATIC
#define STB_DXT_IMPLEMENTATION
#include "../../third_party/stb/stb_dxt.h"
#include "mew_dxt.h"

#ifndef __aarch64__
void mew_dxt5_image(uint8_t *dst, const uint8_t *src, int w, int h)
{
    size_t row = (size_t)w * 4;
    for (int y = 0; y < h; y += 4)
        for (int x = 0; x < w; x += 4) {
            uint8_t b[64];
            for (int r = 0; r < 4; r++) memcpy(b + 16 * r, src + (size_t)(y + r) * row + (size_t)x * 4, 16);
            stb_compress_dxt_block(dst + (size_t)(y / 4) * row + (size_t)x * 4, b, 1, STB_DXT_NORMAL);
        }
}
#else
#include <arm_neon.h>

typedef struct { uint8x16_t c[3]; } Rgb;
typedef struct { int32x4_t v[4]; } Dots;

/* 16 times 0..7, as 48 bits; 16 times 0..3, as 32 */
static inline uint64_t pack3(uint8x16_t i)
{
    uint16x8_t a = vreinterpretq_u16_u8(i); a = vandq_u16(vorrq_u16(a, vshrq_n_u16(a, 5)), vdupq_n_u16(0x3f));
    uint32x4_t b = vreinterpretq_u32_u16(a); b = vandq_u32(vorrq_u32(b, vshrq_n_u32(b, 10)), vdupq_n_u32(0xfff));
    uint64x2_t c = vreinterpretq_u64_u32(b); c = vorrq_u64(c, vshrq_n_u64(c, 20));
    return (vgetq_lane_u64(c, 0) & 0xffffff) | (vgetq_lane_u64(c, 1) & 0xffffff) << 24;
}
static inline uint32_t pack2(uint8x16_t i)
{
    uint16x8_t a = vreinterpretq_u16_u8(i); a = vandq_u16(vorrq_u16(a, vshrq_n_u16(a, 6)), vdupq_n_u16(0xf));
    uint32x4_t b = vreinterpretq_u32_u16(a); b = vandq_u32(vorrq_u32(b, vshrq_n_u32(b, 12)), vdupq_n_u32(0xff));
    uint64x2_t c = vreinterpretq_u64_u32(b); c = vorrq_u64(c, vshrq_n_u64(c, 24));
    return (uint32_t)(vgetq_lane_u64(c, 0) & 0xffff) | (uint32_t)(vgetq_lane_u64(c, 1) & 0xffff) << 16;
}

static inline uint64_t alpha_block(uint8x16_t a)
{
    int mx = vmaxvq_u8(a), mn = vminvq_u8(a), dist = mx - mn;
    int16x8_t bias = vdupq_n_s16((int16_t)(dist < 8 ? dist - 1 : dist / 2 + 2)), d1 = vdupq_n_s16((int16_t)dist), d2 = vdupq_n_s16((int16_t)(2 * dist)), d4 = vdupq_n_s16((int16_t)(4 * dist));
    uint8x8_t half[2];
    uint8x16_t over = vsubq_u8(a, vdupq_n_u8((uint8_t)mn));
    for (int k = 0; k < 2; k++) {
        int16x8_t v = vreinterpretq_s16_u16(vmovl_u8(k ? vget_high_u8(over) : vget_low_u8(over)));
        v = vmlaq_n_s16(bias, v, 7);
        uint16x8_t m4 = vcgeq_s16(v, d4); v = vsubq_s16(v, vandq_s16(d4, vreinterpretq_s16_u16(m4)));
        uint16x8_t m2 = vcgeq_s16(v, d2); v = vsubq_s16(v, vandq_s16(d2, vreinterpretq_s16_u16(m2)));
        uint16x8_t m1 = vcgeq_s16(v, d1);
        half[k] = vmovn_u16(vorrq_u16(vorrq_u16(vandq_u16(m4, vdupq_n_u16(4)), vandq_u16(m2, vdupq_n_u16(2))), vandq_u16(m1, vdupq_n_u16(1))));
    }
    uint8x16_t i = vcombine_u8(half[0], half[1]);
    i = vandq_u8(vreinterpretq_u8_s8(vnegq_s8(vreinterpretq_s8_u8(i))), vdupq_n_u8(7));
    i = veorq_u8(i, vandq_u8(vcltq_u8(i, vdupq_n_u8(2)), vdupq_n_u8(1)));
    return (uint64_t)mx | (uint64_t)mn << 8 | pack3(i) << 16;
}

static inline Dots dots(const Rgb *p, int r, int g, int b)
{
    Dots d;
    for (int k = 0; k < 2; k++) {
        int16x8_t R = vreinterpretq_s16_u16(vmovl_u8(k ? vget_high_u8(p->c[0]) : vget_low_u8(p->c[0])));
        int16x8_t G = vreinterpretq_s16_u16(vmovl_u8(k ? vget_high_u8(p->c[1]) : vget_low_u8(p->c[1])));
        int16x8_t B = vreinterpretq_s16_u16(vmovl_u8(k ? vget_high_u8(p->c[2]) : vget_low_u8(p->c[2])));
        d.v[2 * k] = vmlal_n_s16(vmlal_n_s16(vmull_n_s16(vget_low_s16(R), (int16_t)r), vget_low_s16(G), (int16_t)g), vget_low_s16(B), (int16_t)b);
        d.v[2 * k + 1] = vmlal_high_n_s16(vmlal_high_n_s16(vmull_high_n_s16(R, (int16_t)r), G, (int16_t)g), B, (int16_t)b);
    }
    return d;
}
static inline uint8x16_t narrow(uint32x4_t a, uint32x4_t b, uint32x4_t c, uint32x4_t d)
{ return vuzp1q_u8(vreinterpretq_u8_u16(vuzp1q_u16(vreinterpretq_u16_u32(a), vreinterpretq_u16_u32(b))), vreinterpretq_u8_u16(vuzp1q_u16(vreinterpretq_u16_u32(c), vreinterpretq_u16_u32(d)))); }
/* the first pixel that has it */
static inline int first(const Dots *d, int32_t v)
{
    int32x4_t t = vdupq_n_s32(v);
    uint8x16_t m = narrow(vceqq_s32(d->v[0], t), vceqq_s32(d->v[1], t), vceqq_s32(d->v[2], t), vceqq_s32(d->v[3], t));
    return __builtin_ctzll(vget_lane_u64(vreinterpret_u64_u8(vshrn_n_u16(vreinterpretq_u16_u8(m), 4)), 0)) >> 2;
}

/* stb__MatchColorsBlock */
static inline uint8x16_t match(const Rgb *p, unsigned short c0, unsigned short c1)
{
    unsigned char col[16];
    stb__EvalColors(col, c0, c1);
    int r = col[0] - col[4], g = col[1] - col[5], b = col[2] - col[6], stop[4];
    for (int i = 0; i < 4; i++) stop[i] = col[i * 4] * r + col[i * 4 + 1] * g + col[i * 4 + 2] * b;
    int32x4_t near0 = vdupq_n_s32(stop[1] + stop[3]), half = vdupq_n_s32(stop[3] + stop[2]), near3 = vdupq_n_s32(stop[2] + stop[0]);
    Dots d = dots(p, r, g, b);
    uint32x4_t h[4], lo[4], hi[4];
    for (int k = 0; k < 4; k++) {
        int32x4_t v = vshlq_n_s32(d.v[k], 1);
        h[k] = vcltq_s32(v, half); lo[k] = vcltq_s32(v, near0); hi[k] = vcltq_s32(v, near3);
    }
    uint8x16_t H = narrow(h[0], h[1], h[2], h[3]), L = narrow(lo[0], lo[1], lo[2], lo[3]), U = narrow(hi[0], hi[1], hi[2], hi[3]);
    return vbslq_u8(H, vbslq_u8(L, vdupq_n_u8(1), vdupq_n_u8(3)), vandq_u8(U, vdupq_n_u8(2)));
}

/* stb__OptimizeColorsBlock */
static inline void ends(const Rgb *p, const int *mn, const int *mx, const int *sum, unsigned short *pmax16, unsigned short *pmin16)
{
    int cov[6], v_r, v_g, v_b;
    float covf[6], vfr, vfg, vfb;
    double magn;
    int16x8_t d[3][2];
    for (int k = 0; k < 3; k++) {
        uint8x8_t mu = vdup_n_u8((uint8_t)((sum[k] + 8) >> 4));
        d[k][0] = vreinterpretq_s16_u16(vsubl_u8(vget_low_u8(p->c[k]), mu)); d[k][1] = vreinterpretq_s16_u16(vsubl_u8(vget_high_u8(p->c[k]), mu));
    }
    for (int k = 0, a = 0; a < 3; a++) for (int b = a; b < 3; b++, k++) {
        int32x4_t s = vmull_s16(vget_low_s16(d[a][0]), vget_low_s16(d[b][0]));
        s = vmlal_high_s16(s, d[a][0], d[b][0]);
        s = vmlal_s16(s, vget_low_s16(d[a][1]), vget_low_s16(d[b][1]));
        cov[k] = vaddvq_s32(vmlal_high_s16(s, d[a][1], d[b][1]));
    }
    for (int i = 0; i < 6; i++) covf[i] = cov[i] / 255.0f;
    vfr = (float)(mx[0] - mn[0]);
    vfg = (float)(mx[1] - mn[1]);
    vfb = (float)(mx[2] - mn[2]);
    for (int iter = 0; iter < 4; iter++) {
        float r = vfr * covf[0] + vfg * covf[1] + vfb * covf[2];
        float g = vfr * covf[1] + vfg * covf[3] + vfb * covf[4];
        float b = vfr * covf[2] + vfg * covf[4] + vfb * covf[5];
        vfr = r; vfg = g; vfb = b;
    }
    magn = STBD_FABS(vfr);
    if (STBD_FABS(vfg) > magn) magn = STBD_FABS(vfg);
    if (STBD_FABS(vfb) > magn) magn = STBD_FABS(vfb);
    if (magn < 4.0f) { v_r = 299; v_g = 587; v_b = 114; }
    else {
        magn = 512.0 / magn;
        v_r = (int)(vfr * magn); v_g = (int)(vfg * magn); v_b = (int)(vfb * magn);
    }
    Dots t = dots(p, v_r, v_g, v_b);
    int lo = first(&t, vminvq_s32(vminq_s32(vminq_s32(t.v[0], t.v[1]), vminq_s32(t.v[2], t.v[3]))));
    int hi = first(&t, vmaxvq_s32(vmaxq_s32(vmaxq_s32(t.v[0], t.v[1]), vmaxq_s32(t.v[2], t.v[3]))));
    uint8_t c[3][16];
    for (int k = 0; k < 3; k++) vst1q_u8(c[k], p->c[k]);
    *pmax16 = stb__As16Bit(c[0][hi], c[1][hi], c[2][hi]);
    *pmin16 = stb__As16Bit(c[0][lo], c[1][lo], c[2][lo]);
}

static inline void flat(const int *sum, unsigned short *max16, unsigned short *min16)
{
    int r = (sum[0] + 8) >> 4, g = (sum[1] + 8) >> 4, b = (sum[2] + 8) >> 4;
    *max16 = (unsigned short)((stb__OMatch5[r][0] << 11) | (stb__OMatch6[g][0] << 5) | stb__OMatch5[b][0]);
    *min16 = (unsigned short)((stb__OMatch5[r][1] << 11) | (stb__OMatch6[g][1] << 5) | stb__OMatch5[b][1]);
}

/* stb__RefineBlock, with the weights looked up sixteen at a time */
static inline void refine(const Rgb *p, const int *sum, uint8x16_t idx, uint32_t mask, unsigned short *pmax16, unsigned short *pmin16)
{
    static const uint8_t W[16] = { 3, 0, 2, 1 }, XX[16] = { 9, 0, 4, 1 }, YY[16] = { 0, 9, 1, 4 }, XY[16] = { 0, 0, 2, 2 };
    if ((mask ^ (mask << 2)) < 4) { flat(sum, pmax16, pmin16); return; }
    uint8x16_t w = vqtbl1q_u8(vld1q_u8(W), idx);
    int xx = vaddvq_u8(vqtbl1q_u8(vld1q_u8(XX), idx)), yy = vaddvq_u8(vqtbl1q_u8(vld1q_u8(YY), idx)), xy = vaddvq_u8(vqtbl1q_u8(vld1q_u8(XY), idx));
    int a[3], b[3];
    for (int k = 0; k < 3; k++) {
        a[k] = vaddvq_u16(vmlal_high_u8(vmull_u8(vget_low_u8(w), vget_low_u8(p->c[k])), w, p->c[k]));
        b[k] = 3 * sum[k] - a[k];
    }
    int At1_r = a[0], At1_g = a[1], At1_b = a[2], At2_r = b[0], At2_g = b[1], At2_b = b[2];
    float f = 3.0f / 255.0f / (xx * yy - xy * xy);
    unsigned short max16, min16;
    max16 = stb__Quantize5((At1_r * yy - At2_r * xy) * f) << 11;
    max16 |= stb__Quantize6((At1_g * yy - At2_g * xy) * f) << 5;
    max16 |= stb__Quantize5((At1_b * yy - At2_b * xy) * f) << 0;
    min16 = stb__Quantize5((At2_r * xx - At1_r * xy) * f) << 11;
    min16 |= stb__Quantize6((At2_g * xx - At1_g * xy) * f) << 5;
    min16 |= stb__Quantize5((At2_b * xx - At1_b * xy) * f) << 0;
    *pmax16 = max16; *pmin16 = min16;
}

/* stb__CompressColorBlock */
static inline uint64_t color_block(const Rgb *p)
{
    int mn[3], mx[3], sum[3];
    unsigned short max16, min16;
    uint32_t mask;
    for (int k = 0; k < 3; k++) { mn[k] = vminvq_u8(p->c[k]); mx[k] = vmaxvq_u8(p->c[k]); sum[k] = vaddlvq_u8(p->c[k]); }
    if (mn[0] == mx[0] && mn[1] == mx[1] && mn[2] == mx[2]) { mask = 0xaaaaaaaa; flat(sum, &max16, &min16); }
    else {
        ends(p, mn, mx, sum, &max16, &min16);
        uint8x16_t idx = vdupq_n_u8(0);
        if (max16 != min16) idx = match(p, max16, min16);
        mask = pack2(idx);
        unsigned short a = max16, b = min16;
        refine(p, sum, idx, mask, &max16, &min16);
        if (a != max16 || b != min16) mask = max16 != min16 ? pack2(match(p, max16, min16)) : 0;
    }
    if (max16 < min16) { unsigned short t = min16; min16 = max16; max16 = t; mask ^= 0x55555555; }
    return (uint64_t)max16 | (uint64_t)min16 << 16 | (uint64_t)mask << 32;
}

void mew_dxt5_image(uint8_t *dst, const uint8_t *src, int w, int h)
{
    size_t row = (size_t)w * 4;
    for (int y = 0; y < h; y += 4) {
        const uint8_t *s = src + (size_t)y * row;
        uint64_t *d = (uint64_t *)(void *)(dst + (size_t)(y / 4) * row);
        for (int x = 0; x < w; x += 4, s += 16, d += 2) {
            uint8x16_t q0 = vld1q_u8(s), q1 = vld1q_u8(s + row), q2 = vld1q_u8(s + 2 * row), q3 = vld1q_u8(s + 3 * row);
            uint8x16_t rb0 = vuzp1q_u8(q0, q1), rb1 = vuzp1q_u8(q2, q3), ga0 = vuzp2q_u8(q0, q1), ga1 = vuzp2q_u8(q2, q3);
            Rgb p = { { vuzp1q_u8(rb0, rb1), vuzp1q_u8(ga0, ga1), vuzp2q_u8(rb0, rb1) } };
            d[0] = alpha_block(vuzp2q_u8(ga0, ga1));
            d[1] = color_block(&p);
        }
    }
}
#endif
