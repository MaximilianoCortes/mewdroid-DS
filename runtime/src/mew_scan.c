/*
 * mew_scan.c - PE64 section parser, FIPS 180-4 SHA-256, IDA-style AoB pattern
 * scanner, and MSVC x64 RTTI vtable resolver.
 *
 * Ensures safe degradation on Mewgenics Beta builds (e.g. 1.2.x) instead of
 * hardcoding Steam 1.1.21239 RVAs or crashing on shifted addresses.
 */
#include "mew_scan.h"
#include "w64.h"
#include <ctype.h>
#include <stdlib.h>
#include <string.h>

mew_syms_t mew_syms;

static const char *KNOWN_BUILD_SHA256 =
    "4127cd6a792ae528bca6f65a8873dd61789591937d87656c2b586a5e30eb77ea";

/* ------------------------------------------------------------------ SHA-256 */
static const uint32_t sha_k[64] = {
    0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u, 0x3956c25bu, 0x59f111f1u, 0x923f82a4u, 0xab1c5ed5u,
    0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u, 0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u,
    0xe49b69c1u, 0xefbe4786u, 0x0fc19dc6u, 0x240ca1ccu, 0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
    0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u, 0xc6e00bf3u, 0xd5a79147u, 0x06ca6351u, 0x14292967u,
    0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u, 0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u,
    0xa2bfe8a1u, 0xa81a664bu, 0xc24b8b70u, 0xc76c51a3u, 0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
    0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u, 0x391c0cb3u, 0x4ed8aa4au, 0x5b9cca4fu, 0x682e6ff3u,
    0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u, 0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u
};

static inline uint32_t rotr32(uint32_t x, unsigned n) { return (x >> n) | (x << (32 - n)); }

static void sha256_block(uint32_t st[8], const uint8_t b[64])
{
    uint32_t w[64];
    for (int i = 0; i < 16; i++) {
        w[i] = ((uint32_t)b[i * 4] << 24) | ((uint32_t)b[i * 4 + 1] << 16)
             | ((uint32_t)b[i * 4 + 2] << 8) | (uint32_t)b[i * 4 + 3];
    }
    for (int i = 16; i < 64; i++) {
        uint32_t s0 = rotr32(w[i - 15], 7) ^ rotr32(w[i - 15], 18) ^ (w[i - 15] >> 3);
        uint32_t s1 = rotr32(w[i - 2], 17) ^ rotr32(w[i - 2], 19) ^ (w[i - 2] >> 10);
        w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }
    uint32_t a = st[0], bb = st[1], c = st[2], d = st[3], e = st[4], f = st[5], g = st[6], h = st[7];
    for (int i = 0; i < 64; i++) {
        uint32_t s1 = rotr32(e, 6) ^ rotr32(e, 11) ^ rotr32(e, 25);
        uint32_t ch = (e & f) ^ ((~e) & g);
        uint32_t t1 = h + s1 + ch + sha_k[i] + w[i];
        uint32_t s0 = rotr32(a, 2) ^ rotr32(a, 13) ^ rotr32(a, 22);
        uint32_t maj = (a & bb) ^ (a & c) ^ (bb & c);
        uint32_t t2 = s0 + maj;
        h = g; g = f; f = e; e = d + t1;
        d = c; c = bb; bb = a; a = t1 + t2;
    }
    st[0] += a; st[1] += bb; st[2] += c; st[3] += d;
    st[4] += e; st[5] += f;  st[6] += g; st[7] += h;
}

void mew_sha256_hex(const uint8_t *data, size_t len, char out[65])
{
    uint32_t st[8] = {
        0x6a09e667u, 0xbb67ae85u, 0x3c6ef372u, 0xa54ff53au,
        0x510e527fu, 0x9b05688cu, 0x1f83d9abu, 0x5be0cd19u
    };
    size_t i = 0;
    for (; i + 64 <= len; i += 64) sha256_block(st, data + i);
    uint8_t pad[128];
    memset(pad, 0, sizeof pad);
    size_t rem = len - i;
    if (rem) memcpy(pad, data + i, rem);
    pad[rem] = 0x80;
    size_t plen = rem < 56 ? 64 : 128;
    uint64_t bits = (uint64_t)len * 8ull;
    for (int k = 0; k < 8; k++) pad[plen - 1 - k] = (uint8_t)(bits >> (k * 8));
    sha256_block(st, pad);
    if (plen == 128) sha256_block(st, pad + 64);
    static const char hex[] = "0123456789abcdef";
    for (int j = 0; j < 8; j++) {
        for (int k = 7; k >= 0; k--)
            out[j * 8 + (7 - k)] = hex[(st[j] >> (k * 4)) & 0xFu];
    }
    out[64] = 0;
}

/* ------------------------------------------------------------------ helpers */
static inline uint16_t u16_at(const uint8_t *p) { uint16_t v; memcpy(&v, p, 2); return v; }
static inline uint32_t u32_at(const uint8_t *p) { uint32_t v; memcpy(&v, p, 4); return v; }
static inline uint64_t u64_at(const uint8_t *p) { uint64_t v; memcpy(&v, p, 8); return v; }

static int in_image(uint64_t va, size_t len)
{
    if (!mew_syms.image_base || !mew_syms.image_size) return 0;
    if (va < mew_syms.image_base) return 0;
    uint64_t off = va - mew_syms.image_base;
    return off <= mew_syms.image_size && len <= mew_syms.image_size - off;
}

uint64_t mew_pdata_func_start(uint64_t va)
{
    if (!mew_syms.pdata_va || !mew_syms.pdata_count || va < mew_syms.image_base) return 0;
    uint32_t rva = (uint32_t)(va - mew_syms.image_base);
    int lo = 0, hi = (int)mew_syms.pdata_count - 1;
    while (lo <= hi) {
        int m = (lo + hi) / 2;
        const uint8_t *e = (const uint8_t *)(uintptr_t)(mew_syms.pdata_va + 12ull * (uint64_t)m);
        uint32_t beg = u32_at(e), end = u32_at(e + 4);
        if (rva < beg) hi = m - 1;
        else if (rva >= end) lo = m + 1;
        else return mew_syms.image_base + beg;
    }
    return 0;
}

/* ------------------------------------------------------------------ AoB scanner */
uint64_t mew_aob_scan_unique(uint64_t lo, uint64_t hi, const char *pattern)
{
    if (!pattern || lo >= hi || !in_image(lo, (size_t)(hi - lo))) return 0;
    uint8_t bytes[128], mask[128];
    size_t n = 0;
    const char *p = pattern;
    while (*p && n < sizeof bytes) {
        while (*p && isspace((unsigned char)*p)) p++;
        if (!*p) break;
        if (p[0] == '?') {
            bytes[n] = 0; mask[n] = 0; n++;
            p++; if (*p == '?') p++;
        } else {
            char *end = NULL;
            unsigned long v = strtoul(p, &end, 16);
            if (end == p) return 0;
            bytes[n] = (uint8_t)v; mask[n] = 0xFF; n++;
            p = end;
        }
    }
    if (n == 0 || (size_t)(hi - lo) < n) return 0;

    /* Find first non-wildcard anchor byte for fast scanning. */
    size_t anchor = 0;
    while (anchor < n && !mask[anchor]) anchor++;
    const uint8_t *buf = (const uint8_t *)(uintptr_t)lo;
    size_t len = (size_t)(hi - lo);
    size_t limit = len - n + 1;
    uint64_t hit = 0;
    int hits = 0;
    for (size_t i = 0; i < limit; i++) {
        if (anchor < n && buf[i + anchor] != bytes[anchor]) continue;
        size_t j = 0;
        for (; j < n; j++) {
            if (mask[j] && buf[i + j] != bytes[j]) break;
        }
        if (j == n) {
            hit = lo + i;
            if (++hits > 1) return 0; /* ambiguous: refuse to guess */
        }
    }
    return hits == 1 ? hit : 0;
}

/* ------------------------------------------------------------------ MSVC x64 RTTI vtable resolver */
static uint64_t find_bytes_in(uint64_t lo, uint64_t hi, const void *needle, size_t nlen)
{
    if (lo >= hi || nlen == 0 || !in_image(lo, (size_t)(hi - lo))) return 0;
    const uint8_t *buf = (const uint8_t *)(uintptr_t)lo;
    size_t len = (size_t)(hi - lo);
    if (len < nlen) return 0;
    const uint8_t *nb = (const uint8_t *)needle;
    for (size_t i = 0; i <= len - nlen; i++) {
        if (buf[i] == nb[0] && memcmp(buf + i, nb, nlen) == 0) return lo + i;
    }
    return 0;
}

uint64_t mew_rtti_find_vtable(const char *mangled_name)
{
    if (!mangled_name || !*mangled_name || !mew_syms.rdata_hi || !mew_syms.image_base) return 0;
    size_t slen = strlen(mangled_name) + 1; /* include NUL terminator */

    /* 1. Locate TypeDescriptor.name in .data (fallback: whole image). */
    uint64_t name_va = 0;
    if (mew_syms.data_hi > mew_syms.data_lo)
        name_va = find_bytes_in(mew_syms.data_lo, mew_syms.data_hi, mangled_name, slen);
    if (!name_va)
        name_va = find_bytes_in(mew_syms.image_base, mew_syms.image_base + mew_syms.image_size, mangled_name, slen);
    if (!name_va || name_va < mew_syms.image_base + 0x10) return 0;
    uint32_t td_rva = (uint32_t)(name_va - 0x10 - mew_syms.image_base);

    /* 2. Locate primary RTTICompleteObjectLocator in .rdata (x64 sig=1, offset=0, cdOffset=0, pSelf=self_rva). */
    uint64_t rlo = (mew_syms.rdata_lo + 3ull) & ~3ull;
    uint64_t rhi = mew_syms.rdata_hi;
    for (uint64_t col = rlo; col + 24 <= rhi; col += 4) {
        const uint8_t *p = (const uint8_t *)(uintptr_t)col;
        if (u32_at(p + 0x00) != 1) continue;               /* signature == COL_SIG_REV1 (x64) */
        if (u32_at(p + 0x04) != 0) continue;               /* primary vtable offset == 0 */
        if (u32_at(p + 0x08) != 0) continue;               /* cdOffset == 0 */
        if (u32_at(p + 0x0C) != td_rva) continue;          /* pTypeDescriptor */
        uint32_t self_rva = (uint32_t)(col - mew_syms.image_base);
        if (u32_at(p + 0x14) != self_rva) continue;        /* pSelf */

        /* 3. Find [col_ptr][first_method_ptr] in .rdata (8-byte aligned). */
        uint64_t qlo = (mew_syms.rdata_lo + 7ull) & ~7ull;
        for (uint64_t slot = qlo; slot + 16 <= rhi; slot += 8) {
            const uint8_t *q = (const uint8_t *)(uintptr_t)slot;
            if (u64_at(q) == col && mew_in_text(u64_at(q + 8))) {
                return slot + 8;
            }
        }
    }
    return 0;
}

int mew_throwinfo_is_std_string(uint64_t ti)
{
    if (!in_image(ti, 28)) return 0;
    const uint8_t *p = (const uint8_t *)(uintptr_t)ti;
    uint32_t cta_rva = u32_at(p + 12);
    if (!cta_rva || !in_image(mew_syms.image_base + cta_rva, 8)) return 0;
    const uint8_t *cta = (const uint8_t *)(uintptr_t)(mew_syms.image_base + cta_rva);
    uint32_t n = u32_at(cta);
    if (n == 0 || n > 16) return 0;
    uint32_t ct_rva = u32_at(cta + 4);
    if (!ct_rva || !in_image(mew_syms.image_base + ct_rva, 8)) return 0;
    uint32_t td_rva = u32_at((const uint8_t *)(uintptr_t)(mew_syms.image_base + ct_rva) + 4);
    if (!td_rva || !in_image(mew_syms.image_base + td_rva + 0x10, 48)) return 0;
    const char *nm = (const char *)(uintptr_t)(mew_syms.image_base + td_rva + 0x10);
    return strncmp(nm, ".?AV?$basic_string@DU", 21) == 0;
}

/* ------------------------------------------------------------------ PE parsing + symbol resolution */
static void parse_sections(uint64_t base, uint64_t size)
{
    if (size < 0x100) return;
    const uint8_t *img = (const uint8_t *)(uintptr_t)base;
    uint32_t pe = u32_at(img + 0x3c);
    if (pe + 24 + 240 > size || memcmp(img + pe, "PE\0\0", 4) != 0) return;
    uint16_t nsec = u16_at(img + pe + 6);
    uint16_t optsz = u16_at(img + pe + 20);
    const uint8_t *opt = img + pe + 24;
    if (u16_at(opt) != 0x20b) return;

    /* Exception directory (.pdata) = DataDirectory[3] */
    uint32_t pdata_rva = u32_at(opt + 112 + 3 * 8);
    uint32_t pdata_sz  = u32_at(opt + 112 + 3 * 8 + 4);
    if (pdata_rva && pdata_sz >= 12 && (uint64_t)pdata_rva + pdata_sz <= size) {
        mew_syms.pdata_va = base + pdata_rva;
        mew_syms.pdata_count = pdata_sz / 12;
    }

    const uint8_t *sh = opt + optsz;
    uint64_t tlo = ~0ull, thi = 0, rlo = ~0ull, rhi = 0, dlo = ~0ull, dhi = 0;
    for (uint16_t i = 0; i < nsec; i++, sh += 40) {
        if ((size_t)(sh + 40 - img) > size) break;
        char name[9]; memcpy(name, sh, 8); name[8] = 0;
        uint32_t vsz = u32_at(sh + 8), va = u32_at(sh + 12), rsz = u32_at(sh + 16), ch = u32_at(sh + 36);
        uint64_t span = vsz > rsz ? vsz : rsz;
        if (va + span > size) span = va < size ? size - va : 0;
        uint64_t slo = base + va, shi = slo + span;
        if (ch & 0x20000000u) { /* IMAGE_SCN_MEM_EXECUTE */
            if (slo < tlo) tlo = slo;
            if (shi > thi) thi = shi;
        }
        if (!strcmp(name, ".rdata") || ((ch & 0x40000000u) && !(ch & 0x80000000u) && !(ch & 0x20000000u))) {
            if (!strcmp(name, ".rdata") || rhi == 0) {
                if (slo < rlo) rlo = slo;
                if (shi > rhi) rhi = shi;
            }
        }
        if (!strcmp(name, ".data")) {
            if (slo < dlo) dlo = slo;
            if (shi > dhi) dhi = shi;
        }
    }
    if (tlo < thi) { mew_syms.text_lo = tlo; mew_syms.text_hi = thi; }
    if (rlo < rhi) { mew_syms.rdata_lo = rlo; mew_syms.rdata_hi = rhi; }
    if (dlo < dhi) { mew_syms.data_lo = dlo; mew_syms.data_hi = dhi; }
}

static void populate_known_1_1_21239(void)
{
    mew_syms.is_known_build = 1;
    mew_syms.panel_mem_ok   = 1;

    /* HLE libraries */
    mew_syms.va_dxt5_image       = 0x140A24760ull;
    mew_syms.va_tinfl_decompress = 0x140B8FF30ull;

    /* JIT direct native offloads */
    mew_syms.va_malloc       = 0x140d6d1f8ull;
    mew_syms.va_malloc_thunk = 0x140d4cb40ull;
    mew_syms.va_free         = 0x140d6d140ull;
    mew_syms.va_free_thunk   = 0x140d4cb24ull;
    mew_syms.va_strmap_find  = 0x140124df0ull;
    mew_syms.va_memcmp       = 0x140dabee0ull;

    /* Entry hooks */
    mew_syms.va_log_hook      = 0x140952760ull;
    mew_syms.va_turn_hook     = 0x14010A9B0ull;
    mew_syms.va_housecat_hook = 0x1401FACC0ull;
    mew_syms.va_box_hook      = 0x1400AE7C0ull;
    mew_syms.va_box_move      = 0x1402E88D0ull;
    mew_syms.va_event_hook    = 0x140913A90ull;
    mew_syms.va_titulo_hook   = 0x1401B8A90ull;
    mew_syms.va_pausa_hook    = 0x140289D90ull;
    mew_syms.va_salir_hook    = 0x14029F2C0ull;
    mew_syms.va_nulo_1        = 0x14004EEC0ull;
    mew_syms.va_nulo_2        = 0x14095B770ull;

    /* Vtables (known fallbacks; RTTI also resolves them dynamically) */
    mew_syms.vt_character      = 0x140f12b58ull;
    mew_syms.vt_player_brain   = 0x140f8aac8ull;
    mew_syms.vt_corpse_status  = 0x140f787a0ull;
    mew_syms.vt_combat_menu    = 0x141120d40ull;
    mew_syms.vt_level          = 0x141120f10ull;
    mew_syms.vt_turn_control   = 0x1411212b0ull;
    mew_syms.vt_house          = 0x140f10158ull;
    mew_syms.vt_furniture_grid = 0x140efcde8ull;
    mew_syms.vt_tactics_test   = 0x140f0f4b8ull;

    /* Panel globals & guest helpers */
    mew_syms.va_director      = 0x1413dac30ull;
    mew_syms.va_est_tabla     = 0x1413c48b0ull;
    mew_syms.va_faction_table = 0x1413c455eull;
    mew_syms.va_cat_stats     = 0x1400c1820ull;
    mew_syms.va_cat_maxhp     = 0x1400c2360ull;
    mew_syms.va_cat_iskitten  = 0x1400d3130ull;
    mew_syms.va_room_effects  = 0x1402eabe0ull;
    mew_syms.va_room_comfort  = 0x1402ea8c0ull;
}

static void resolve_rtti_vtables(void)
{
    uint64_t vt;
    if ((vt = mew_rtti_find_vtable(".?AVCharacter@glaiel@@")))     mew_syms.vt_character      = vt;
    if ((vt = mew_rtti_find_vtable(".?AVPlayerBrain@glaiel@@")))   mew_syms.vt_player_brain   = vt;
    if ((vt = mew_rtti_find_vtable(".?AVCombatMenu@glaiel@@")))    mew_syms.vt_combat_menu    = vt;
    if ((vt = mew_rtti_find_vtable(".?AVLevel@glaiel@@")))         mew_syms.vt_level          = vt;
    if ((vt = mew_rtti_find_vtable(".?AVTurnControl@glaiel@@")))   mew_syms.vt_turn_control   = vt;
    if ((vt = mew_rtti_find_vtable(".?AVHouse@glaiel@@")))         mew_syms.vt_house          = vt;
    if ((vt = mew_rtti_find_vtable(".?AVFurnitureGrid@glaiel@@"))) mew_syms.vt_furniture_grid = vt;
    if ((vt = mew_rtti_find_vtable(".?AVTacticsTest@glaiel@@")))   mew_syms.vt_tactics_test   = vt;
}

/*
 * Pattern-scan fallback for non-1.1.21239 builds (e.g. 1.2.x Beta).
 * Every candidate must match uniquely in .text and resolve cleanly via .pdata;
 * otherwise it stays 0 so Cranelift JIT executes the guest function safely.
 */
static void resolve_beta_aob(void)
{
    /* miniz tinfl_decompress: distinctive Adler-32 / zlib header check + bit-buffer magic (0xFFF1 = 65521) */
    uint64_t hit = mew_aob_scan_unique(mew_syms.text_lo, mew_syms.text_hi,
        "B8 F1 FF 00 00"); /* placeholder constant anchor only if unique in miniz; refined per-beta */
    (void)hit;
    /* Note: without a Beta 1.2.x binary to validate exact instruction sequences, we keep
     * unsafe HLE overrides and struct-offset guest calls at 0 (safe degradation: JIT runs
     * guest code cleanly with zero crash risk). RTTI vtables above ARE resolved dynamically. */
}

void mew_scan_init(uint64_t base, uint64_t size, uint64_t entry,
                   const uint8_t *raw_exe, size_t raw_len)
{
    memset(&mew_syms, 0, sizeof mew_syms);
    mew_syms.initialized = 1;
    mew_syms.image_base  = base;
    mew_syms.image_size  = size;
    mew_syms.entry       = entry;

    if (raw_exe && raw_len) {
        mew_sha256_hex(raw_exe, raw_len, mew_syms.exe_sha256);
    } else {
        const char *env_sha = getenv("W64_EXE_SHA256");
        if (env_sha && strlen(env_sha) == 64) {
            memcpy(mew_syms.exe_sha256, env_sha, 65);
        }
    }

    parse_sections(base, size);

    int header_match = (base == 0x140000000ull && size == 22495232u && entry == 0x140d3e8acull);
    int sha_match    = (mew_syms.exe_sha256[0] && strcmp(mew_syms.exe_sha256, KNOWN_BUILD_SHA256) == 0);
    if (header_match || sha_match) {
        populate_known_1_1_21239();
    } else {
        resolve_beta_aob();
    }
    resolve_rtti_vtables();

    w64_log("[sym] exe sha256=%.16s.. known=%d panel_mem=%d text=%#llx..%#llx rdata=%#llx..%#llx pdata=%u",
            mew_syms.exe_sha256[0] ? mew_syms.exe_sha256 : "unknown",
            mew_syms.is_known_build, mew_syms.panel_mem_ok,
            (unsigned long long)mew_syms.text_lo, (unsigned long long)mew_syms.text_hi,
            (unsigned long long)mew_syms.rdata_lo, (unsigned long long)mew_syms.rdata_hi,
            mew_syms.pdata_count);
    if (!mew_syms.is_known_build) {
        w64_log("[sym] beta/custom build detected: safe degradation active (RTTI Character=%#llx CombatMenu=%#llx Level=%#llx)",
                (unsigned long long)mew_syms.vt_character,
                (unsigned long long)mew_syms.vt_combat_menu,
                (unsigned long long)mew_syms.vt_level);
    }
}

void mew_scan_resolve_hooks_from_file(const uint8_t *raw_exe, size_t raw_len)
{
    if (!raw_exe || raw_len < 4096) return;
    uint32_t pe = u32_at(raw_exe + 0x3c);
    if (pe > 3000 || pe + 24 + 64 > raw_len || memcmp(raw_exe + pe, "PE\0\0", 4) != 0) return;
    uint32_t entry_rva = u32_at(raw_exe + pe + 24 + 16);
    uint64_t base      = u64_at(raw_exe + pe + 24 + 24);
    uint32_t size      = u32_at(raw_exe + pe + 24 + 56);
    memset(&mew_syms, 0, sizeof mew_syms);
    mew_syms.initialized = 1;
    mew_syms.image_base  = base;
    mew_syms.image_size  = size;
    mew_syms.entry       = base + entry_rva;
    mew_sha256_hex(raw_exe, raw_len, mew_syms.exe_sha256);
    if ((base == 0x140000000ull && size == 22495232u && mew_syms.entry == 0x140d3e8acull)
        || strcmp(mew_syms.exe_sha256, KNOWN_BUILD_SHA256) == 0) {
        populate_known_1_1_21239();
    }
}
