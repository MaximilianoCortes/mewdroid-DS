/*
 * mew_scan.h - Clean-room PE64 section bounds, SHA-256, AoB pattern scanning,
 * and MSVC x64 RTTI vtable resolution for multi-version / Beta support.
 */
#pragma once
#include <stddef.h>
#include <stdint.h>

typedef struct {
    int      initialized;
    int      is_known_build;    /* Steam build 1.1.21239 */
    int      panel_mem_ok;      /* Direct struct offsets / guest calls verified for this build */

    char     exe_sha256[65];    /* Lowercase hex SHA-256 of Mewgenics.exe */

    /* Dynamic PE section bounds */
    uint64_t image_base;
    uint64_t image_size;
    uint64_t entry;
    uint64_t text_lo, text_hi;
    uint64_t rdata_lo, rdata_hi;
    uint64_t data_lo, data_hi;
    uint64_t pdata_va;
    uint32_t pdata_count;

    /* HLE library overrides (0 = skip, let JIT execute guest code) */
    uint64_t va_dxt5_image;
    uint64_t va_tinfl_decompress;

    /* Direct JIT native offloads (0 = skip) */
    uint64_t va_malloc;
    uint64_t va_malloc_thunk;
    uint64_t va_free;
    uint64_t va_free_thunk;
    uint64_t va_strmap_find;
    uint64_t va_memcmp;

    /* Entry hooks (0 = disabled) */
    uint64_t va_log_hook;
    uint64_t va_turn_hook;
    uint64_t va_housecat_hook;
    uint64_t va_box_hook;
    uint64_t va_box_move;
    uint64_t va_event_hook;
    uint64_t va_titulo_hook;
    uint64_t va_pausa_hook;
    uint64_t va_salir_hook;
    uint64_t va_nulo_1;
    uint64_t va_nulo_2;

    /* Dynamic MSVC RTTI vtables (resolved across 1.1.x & 1.2.x Beta builds) */
    uint64_t vt_character;
    uint64_t vt_player_brain;
    uint64_t vt_corpse_status;
    uint64_t vt_combat_menu;
    uint64_t vt_level;
    uint64_t vt_turn_control;
    uint64_t vt_house;
    uint64_t vt_furniture_grid;
    uint64_t vt_tactics_test;

    /* Panel globals and guest helper calls (valid when panel_mem_ok == 1) */
    uint64_t va_director;
    uint64_t va_est_tabla;
    uint64_t va_faction_table;
    uint64_t va_cat_stats;
    uint64_t va_cat_maxhp;
    uint64_t va_cat_iskitten;
    uint64_t va_room_effects;
    uint64_t va_room_comfort;
} mew_syms_t;

extern mew_syms_t mew_syms;

/* Compute lowercase hex SHA-256 (out must be >= 65 bytes). */
void mew_sha256_hex(const uint8_t *data, size_t len, char out[65]);

/* Initialize mew_syms from a mapped PE64 image (plus raw exe bytes for SHA-256, optional). */
void mew_scan_init(uint64_t base, uint64_t size, uint64_t entry,
                   const uint8_t *raw_exe, size_t raw_len);

/* Lightweight init for pretranslate() when only the unmapped exe buffer is available. */
void mew_scan_resolve_hooks_from_file(const uint8_t *raw_exe, size_t raw_len);

/* Returns 1 if va falls inside an executable section of the loaded PE image. */
static inline int mew_in_text(uint64_t va)
{
    return mew_syms.text_hi > mew_syms.text_lo
        ? (va >= mew_syms.text_lo && va < mew_syms.text_hi)
        : (va >= mew_syms.image_base + 0x1000 && va < mew_syms.image_base + mew_syms.image_size);
}

/* Binary search .pdata for the BeginAddress VA of the function containing va (0 if none). */
uint64_t mew_pdata_func_start(uint64_t va);

/* IDA-style AoB pattern scan ("48 89 ?? 24"). Returns VA ONLY on exact unique match (1 hit). */
uint64_t mew_aob_scan_unique(uint64_t lo, uint64_t hi, const char *pattern);

/* Find primary vtable VA via MSVC x64 RTTI mangled name (e.g. ".?AVCharacter@glaiel@@"). */
uint64_t mew_rtti_find_vtable(const char *mangled_name);

/* Returns 1 if an MSVC ThrowInfo pointer describes std::basic_string<char,...>. */
int mew_throwinfo_is_std_string(uint64_t throw_info_va);
