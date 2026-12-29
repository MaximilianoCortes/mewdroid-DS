/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
/* The functions of the game that run on the host (w64_jit.c, hle_libs.c), found by their code, for a Mewgenics.exe that
 * mew_identify does not list: another patch or beta. Without this such a build silently ran without any of them (issue #5).
 * A function counts only if all of its code is the same, leaving out the addresses that move between builds, and it is
 * there exactly once. The rest of MewBuild (second screen) needs the real tables and stays 0. */
#include "mew_build.h"
#include <string.h>

enum { MAX_SKIP = 51 };
/* where the address goes in MewBuild, bytes of code, the first four, FNV-1a of the code, 4-byte addresses to leave out */
static const struct { size_t at; uint32_t len, first; uint64_t hash; int nskip; uint16_t skip[MAX_SKIP]; } k_sig[] = {
    /* rows from tools/mew_signatures.py */
    { offsetof(MewBuild, malloc), 94, 0x83485340, 0x27d3c4bba544a5a3ull, 5, { 30, 42, 53, 64, 76 } },
    { offsetof(MewBuild, realloc), 122, 0x245c8948, 0xad52e90783f88bb4ull, 7, { 25, 37, 50, 74, 86, 97, 111 } },
    { offsetof(MewBuild, free), 60, 0x74c98548, 0x12d07ef3cb94656cull, 5, { 18, 24, 34, 41, 48 } },
    { offsetof(MewBuild, strmap_find), 400, 0x245c8948, 0x855bbd4d9e0b08e0ull, 2, { 76, 228 } },
    { offsetof(MewBuild, memcmp), 199, 0x49d12b48, 0x081943fc683dbb91ull, 0, { 0 } },
    { offsetof(MewBuild, memmove), 1645, 0x4cc18b48, 0x0b544196cf4b24acull, 10, { 6, 36, 339, 370, 377, 619, 923,
      1099, 1106, 1295 } },
    { offsetof(MewBuild, dxt5), 458, 0x0fc98545, 0xabf2793c75ac21b8ull, 2, { 234, 330 } },
    { offsetof(MewBuild, tinfl), 5896, 0x244c894c, 0x0bb892eda2554c99ull, 51, { 245, 252, 259, 620, 664, 684, 708,
      787, 857, 967, 1033, 1079, 1106, 1111, 1144, 1798, 1805, 1812, 1993, 2169, 2186, 2194, 2202, 2870, 2918, 2929,
      2938, 2947, 2969, 3191, 3298, 3350, 3427, 3462, 3509, 3527, 3540, 3583, 3604, 3624, 3637, 3668, 3681, 3690,
      3720, 3791, 3799, 3878, 3898, 4612, 4620 } },
    { offsetof(MewBuild, snd_gain), 368, 0x00d2c60f, 0xbb9968b4d756f281ull, 0, { 0 } },
    { offsetof(MewBuild, snd_mix), 505, 0x38ec8348, 0x2f2ed6f73bef12b6ull, 0, { 0 } },
    { offsetof(MewBuild, tess_add), 304, 0x48575640, 0xcae00203169ca891ull, 4, { 29, 115, 138, 195 } },
    { offsetof(MewBuild, tess_run), 439, 0x48c48b48, 0x8b767ba694e2648eull, 11, { 192, 222, 230, 256, 263, 293, 322, 347,
      362, 416, 434 } },
    { offsetof(MewBuild, tess_out), 1027, 0x245c8948, 0x96dfb7a471322997ull, 3, { 409, 860, 965 } },
    { offsetof(MewBuild, tess_mono), 742, 0x245c8948, 0x846cc70018256d0bull, 3, { 408, 595, 666 } },
    { offsetof(MewBuild, tess_sweep), 1230, 0x245c8948, 0xfcc0bf72b0f90764ull, 24, { 105, 124, 175, 208, 293, 350, 387,
      455, 545, 573, 651, 659, 686, 709, 718, 909, 925, 949, 958, 1098, 1134, 1145, 1172, 1225 } },
    { offsetof(MewBuild, tess_check), 1543, 0x48c48b48, 0x8561c3bff6bb7303ull, 23, { 189, 273, 310, 450, 660, 681, 709,
      755, 812, 828, 895, 919, 938, 980, 1015, 1046, 1075, 1171, 1296, 1443, 1498, 1515, 1538 } },
    { offsetof(MewBuild, tess_cross), 1203, 0x245c8948, 0x25d57339beb0e447ull, 12, { 182, 222, 287, 298, 346, 450, 467,
      499, 853, 864, 1019, 1036 } },
    /* the two null guards (w64_jit.c), not counted in the result. Found by ysosrsss in 1.1.21239; elsewhere they may be missing */
    { offsetof(MewBuild, hooks[MEW_MAKE_SOUND]), 590, 0x245c8948, 0x0e1b611b00ea1eadull, 16, { 43, 48, 81, 87, 96, 185, 217,
      312, 355, 388, 467, 483, 495, 511, 538, 551 } },
    { offsetof(MewBuild, hooks[MEW_PLAY_SOUND]), 984, 0x48c48b48, 0x2032a352f4a2a3d2ull, 25, { 67, 128, 149, 183, 219, 254,
      267, 291, 296, 312, 323, 371, 406, 419, 443, 448, 495, 552, 632, 661, 678, 831, 914, 925, 980 } },
    /* the list of classes (mew_collars.c), not counted either */
    { offsetof(MewBuild, hooks[MEW_CLASSES]), 1244, 0x245c8948, 0xf6dff2c8be9333e4ull, 16, { 237, 258, 444, 454, 589, 916, 981, 1066,
      1102, 1114, 1133, 1189, 1221, 1227, 1233, 1239 } },
};

#define IS_TESS(k) (k_sig[k].at >= offsetof(MewBuild, tess_add) && k_sig[k].at <= offsetof(MewBuild, tess_cross))

static uint64_t code_hash(const uint8_t *p, uint32_t len, const uint16_t *skip, int nskip)
{
    uint64_t h = 0xcbf29ce484222325ull;
    int k = 0;
    for (uint32_t i = 0; i < len; i++) {
        if (k < nskip && i == skip[k]) { k++; i += 3; continue; }
        h = (h ^ p[i]) * 0x100000001b3ull;
    }
    return h;
}

/* target of the 5-byte jump at text + i */
static uint64_t jmp_target(const uint8_t *text, size_t i, uint64_t va)
{
    int32_t rel;
    memcpy(&rel, text + i + 1, 4);
    return va + i + 5 + (uint64_t)(int64_t)rel;
}

int mew_find_natives(const uint8_t *text, size_t len, uint64_t va, MewBuild *out)
{
    enum { NSIG = sizeof k_sig / sizeof *k_sig };
    static const uint8_t pad[3] = { 0xcc, 0xcc, 0xcc };
    /* jmp_free: mov dword [rsp+16], 0; mov eax, [rsp+16]; jmp free */
    static const uint8_t before_free[12] = { 0xc7, 0x44, 0x24, 0x10, 0, 0, 0, 0, 0x8b, 0x44, 0x24, 0x10 };
    uint64_t at[NSIG] = { 0 }, jm = 0, jf = 0;
    int seen[NSIG] = { 0 }, njm = 0, njf = 0, n = 0;
    memset(out, 0, sizeof *out);
    for (size_t i = 0; i + 4 <= len; i++) {
        uint32_t w;
        memcpy(&w, text + i, 4);
        for (int k = 0; k < NSIG; k++)
            if (w == k_sig[k].first && k_sig[k].len <= len - i
                && code_hash(text + i, k_sig[k].len, k_sig[k].skip, k_sig[k].nskip) == k_sig[k].hash) { at[k] = va + i; seen[k]++; }
    }
    /* libtess2: the host's gives the same bits as this version of it only; with any of them different, the game keeps its own */
    int tess = 1;
    for (int k = 0; k < NSIG; k++) if (IS_TESS(k) && seen[k] != 1) tess = 0;
    for (int k = 0; k < NSIG; k++) if (seen[k] == 1 && (tess || !IS_TESS(k))) {
        memcpy((char *)out + k_sig[k].at, &at[k], 8);
        if (k_sig[k].at >= sizeof out->hooks) n++;      /* hooks come first in MewBuild */
    }
    for (size_t i = 12; i + 8 <= len; i++) {
        if (text[i] != 0xe9 || memcmp(text + i + 5, pad, 3)) continue;
        uint64_t to = jmp_target(text, i, va);
        if (out->malloc && to == out->malloc && !memcmp(text + i - 3, pad, 3)) { jm = va + i; njm++; }
        if (out->free && to == out->free && !memcmp(text + i - 12, before_free, 12)) { jf = va + i - 12; njf++; }
    }
    if (njm == 1) { out->jmp_malloc = jm; n++; }
    if (njf == 1) { out->jmp_free = jf; n++; }
    return n;
}

const MewBuild *mew_build_of(const uint8_t *exe, size_t len)
{
    static MewBuild found;
    uint32_t pe, entry, size, stamp, vsz, va, rsz, raw;
    uint16_t nsec, optsz;
    uint64_t base;
    if (len < 4096) return NULL;
    memcpy(&pe, exe + 0x3c, 4);
    if (pe > 3000) return NULL;
    memcpy(&nsec, exe + pe + 6, 2);
    memcpy(&stamp, exe + pe + 8, 4);
    memcpy(&optsz, exe + pe + 20, 2);
    memcpy(&entry, exe + pe + 40, 4);
    memcpy(&base, exe + pe + 48, 8);
    memcpy(&size, exe + pe + 80, 4);
    const MewBuild *known = mew_identify(base, size, entry, stamp);
    if (known) return known;
    size_t s = (size_t)pe + 24 + optsz;                 /* .text, as in core.c */
    if (!nsec || s + 40 > len) return NULL;
    memcpy(&vsz, exe + s + 8, 4);
    memcpy(&va, exe + s + 12, 4);
    memcpy(&rsz, exe + s + 16, 4);
    memcpy(&raw, exe + s + 20, 4);
    size_t n = rsz < vsz || !vsz ? rsz : vsz;
    if (raw > len || n > len - raw) return NULL;
    mew_find_natives(exe + raw, n, base + va, &found);
    return &found;
}
