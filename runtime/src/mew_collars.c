/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
/* At home, the pause menu hangs one collar for each class unlocked, in a drawing with places for 14 (collar0 to collar13). The
 * game has 13; with more, from mods, it asked for a place that is not there and closed. The list it is given stops at 14, the
 * game's own first. Only for the pause menu: the others that ask for the classes get them all. */
#include "cpu64.h"
#include "mew_build.h"
#include <string.h>

extern uint64_t w64_image_base, w64_image_size;

enum { PLACES = 14, STR = 32 };              /* std::string of MSVC: 16 bytes of text or its address, length, capacity */

/* What the pause menu does as soon as it has the list. The other 13 places that ask for it go on in another way. */
static const uint8_t k_pause[19] = { 0x90, 0x0f, 0x57, 0xc0, 0x0f, 0x11, 0x44, 0x24, 0x20, 0x4c, 0x89, 0x64, 0x24, 0x30, 0x4c, 0x89, 0x64, 0x24, 0x38 };

int mew_collars_asked(uint64_t ret)
{
    return ret > w64_image_base && ret + sizeof k_pause < w64_image_base + w64_image_size && !memcmp((const void *)(uintptr_t)ret, k_pause, sizeof k_pause);
}

static int of_game(uint64_t s)
{
    static const char *const k[] = { "Fighter", "Hunter", "Mage", "Tank", "Medic", "Thief", "Necromancer", "Druid", "Psychic", "Tinkerer", "Butcher", "Monk", "Jester" };
    uint64_t n = rd64(s + 16);
    const char *t = (const char *)(uintptr_t)(rd64(s + 24) > 15 ? rd64(s) : s);
    for (unsigned i = 0; i < sizeof k / sizeof *k; i++) if (strlen(k[i]) == n && !memcmp(t, k[i], n)) return 1;
    return 0;
}

/* list: std::vector<std::string>, just filled. What is past the end is not freed: a few bytes, only for names of 16 letters or more. */
void mew_collars_fit(uint64_t list)
{
    uint64_t a = rd64(list), b = rd64(list + 8);
    if (!a || b < a || (b - a) % STR || (b - a) / STR <= PLACES || (b - a) / STR > 1000) return;
    uint64_t put = a;
    for (uint64_t s = a; s < b; s += STR) {
        if (!of_game(s)) continue;
        uint8_t keep[STR];
        memcpy(keep, (void *)(uintptr_t)s, STR);                       /* these strings can be moved: nothing in them points to itself */
        memmove((void *)(uintptr_t)(put + STR), (void *)(uintptr_t)put, s - put);
        memcpy((void *)(uintptr_t)put, keep, STR);
        put += STR;
    }
    wr64(list + 8, a + PLACES * STR);
}
