#include "mew_build.h"
#include <stddef.h>

const MewBuild *mew_build, *mew_fast;

const MewBuild mew_stable = {
    .hooks = { 0x140952760, 0x14010a9b0, 0x1401facc0, 0x1400ae7c0, 0x140913a90,
               0x1401b8a90, 0x140289d90, 0x14029f2c0, 0x14004eec0, 0x14095b770, 0x1402322b0 },
    .place_cat = 0x1402e88d0, .stats = 0x1400c1820, .max_hp = 0x1400c2360, .kitten = 0x1400d3130,
    .effects = 0x1402eabe0, .comfort = 0x1402ea8c0,
    .character_vt = 0x140f12b58, .brain_vt = 0x140f8aac8, .corpse_vt = 0x140f787a0,
    .menu_vt = 0x141120d40, .level_vt = 0x141120f10, .turn_vt = 0x1411212b0,
    .house_vt = 0x140f10158, .grid_vt = 0x140efcde8, .tactics_vt = 0x140f0f4b8, .mount_vt = 0x141025e08,
    .friends = 0x1413c455e, .statuses = 0x1413c48b0, .campaign = 0x1413dac30,
    .menu = 0x222, .level = 0x4be, .turn = 0x855, .house = 0x446, .grid = 0x3ed, .housecat = 0x448, .tactics = 0x7c7, .mount = 0x525,
    .selection = 0x3d8, .prepared = 0x3f8, .result = 0x1a8,
    .dxt5 = 0x140a24760, .tinfl = 0x140b8ff30,
    .malloc = 0x140d6d1f8, .jmp_malloc = 0x140d4cb40, .realloc = 0x140d6d17c, .free = 0x140d6d140, .jmp_free = 0x140d4cb24,
    .strmap_find = 0x140124df0, .memcmp = 0x140dabee0, .memmove = 0x140dab860,
    .snd_gain = 0x140d8a1f0, .snd_mix = 0x140d8add0,
    .tess_add = 0x140a73a80, .tess_run = 0x140a73bb0, .tess_out = 0x140a734c0, .tess_mono = 0x140a72790,
    .tess_sweep = 0x140b8d3e0, .tess_check = 0x140b8c000, .tess_cross = 0x140b8aef0,
};

/* Butch Jobs, Steam build 27561992. Component IDs come from DeriveComponentWithBoilerplate RTTI. */
static const MewBuild butch_jobs = {
    .hooks = { 0x1409710a0, 0x14010fd30, 0x140205b20, 0x1400b3400, 0x140931d00,
               0x1401bf130, 0x140296ae0, 0x1402abec0, 0x14004f8d0, 0x14097ac50, 0x14023d9d0 },
    .place_cat = 0x1402f5b00, .stats = 0x1400c6480, .max_hp = 0x1400c6fc0, .kitten = 0x1400d7f60,
    .effects = 0x1402f7dd0, .comfort = 0x1402f7af0,
    .character_vt = 0x140f44e40, .brain_vt = 0x140fbd168, .corpse_vt = 0x140fa98a0,
    .menu_vt = 0x141155668, .level_vt = 0x141155750, .turn_vt = 0x141155838,
    .house_vt = 0x140f42268, .grid_vt = 0x140f2eb40, .tactics_vt = 0x140f416b0, .mount_vt = 0x14105af70,
    .friends = 0x1413ff84e, .statuses = 0x1413ffba0, .campaign = 0x141415f50,
    .menu = 0x223, .level = 0x4c1, .turn = 0x85d, .house = 0x448, .grid = 0x3ef, .housecat = 0x44a, .tactics = 0x7cf, .mount = 0x528,
    .selection = 0x3e0, .prepared = 0x400, .result = 0x1b8,
    .dxt5 = 0x140a455e0, .tinfl = 0x140bbc240,
    .malloc = 0x140d99508, .jmp_malloc = 0x140d78e50, .realloc = 0x140d9948c, .free = 0x140d99450, .jmp_free = 0x140d78e34,
    .strmap_find = 0x14012a200, .memcmp = 0x140dd81f0, .memmove = 0x140dd7b70,
    .snd_gain = 0x140db6500, .snd_mix = 0x140db70e0,
    .tess_add = 0x140a94900, .tess_run = 0x140a94a30, .tess_out = 0x140a94340, .tess_mono = 0x140a93610,
    .tess_sweep = 0x140bb96f0, .tess_check = 0x140bb8310, .tess_cross = 0x140bb7200,
};

const MewBuild *mew_identify(uint64_t base, uint32_t size, uint32_t entry_rva, uint32_t timestamp)
{
    if (base != 0x140000000ull) return NULL;
    if (size == 22495232 && entry_rva == 0xd3e8ac) return &mew_stable;
#ifdef W64_LAZY_JIT
    if (size == 22749184 && entry_rva == 0xd6abbc && timestamp == 0x6b28a4d1) return &butch_jobs;
#endif
    return NULL;
}
