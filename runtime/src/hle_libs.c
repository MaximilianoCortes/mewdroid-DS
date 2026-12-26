/*
 * hle_libs.c - host implementations of hot library code the game links statically.
 *
 * tinfl_decompress (miniz, 0x140B8FF30): inflates every zlib-compressed SWF bitmap at start-up
 * (1815 of them); lifted it is the single hottest function. The guest's mz_inflate keeps the
 * tinfl_decompressor inside its own state block and touches only m_state (tinfl_init) and
 * m_check_adler32, which sit at the same offsets in every miniz version, so the host decoder
 * can own the rest of the structure.
 */
#define MINIZ_NO_STDIO
#define MINIZ_NO_ARCHIVE_APIS
#define MINIZ_NO_TIME
#define MINIZ_NO_ZLIB_COMPATIBLE_NAMES
#include "../../third_party/miniz/miniz.c"
#include "w64.h"
#include "mew_build.h"
#include <stddef.h>
#include "../../third_party/libdeflate-1.25/libdeflate.h"
#include "mew_inflate.h"
#include "mew_dxt.h"

void w64_add_override(uint64_t va, w64_fn fn, const char *name);

_Static_assert(sizeof(tinfl_decompressor) <= 0x2af8, "host tinfl_decompressor must fit the guest's slot");
_Static_assert(offsetof(tinfl_decompressor, m_check_adler32) == 0x1c, "m_check_adler32 offset");

/* tinfl_status tinfl_decompress(tinfl_decompressor *r, const mz_uint8 *pIn_buf_next, size_t *pIn_buf_size,
 *     mz_uint8 *pOut_buf_start, mz_uint8 *pOut_buf_next, size_t *pOut_buf_size, const mz_uint32 decomp_flags) */
static void hle_tinfl_decompress(CPU *c)
{
    tinfl_status st = mew_inflate((tinfl_decompressor *)AP(0), (const mz_uint8 *)AP(1), (size_t *)AP(2),
                                       (mz_uint8 *)AP(3), (mz_uint8 *)AP(4), (size_t *)AP(5), AU(6));
    RET((uint32_t)(int32_t)st);
}

/* 0x140A24760: DXT5-compress a w x h RGBA image (stb_dxt inlined by the game's atlas code).
 * rcx = dest, rdx = src (w*4 bytes per row), r8d = w, r9d = h; blocks row-major, 16 bytes each,
 * a block row in dest is w*4 bytes. The game calls the colour block with mode left in r8 from the
 * previous call; the normal mode is used here. */
static void hle_dxt5_image(CPU *c)
{
    mew_dxt5_image(AP(0), AP(1), AI(2), AI(3));
    RETV();
}

void hle_libs_init(void)
{
    if (mew_fast->dxt5) w64_add_override(mew_fast->dxt5, hle_dxt5_image, "DXT5 image compressor (stb_dxt)");
    if (mew_fast->tinfl) w64_add_override(mew_fast->tinfl, hle_tinfl_decompress, "tinfl_decompress (miniz)");
}
