/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * tinfl_decompress with libdeflate, for the calls that bring everything at once (all of the input, and room for all of the output),
 * which is how the game opens its drawings. Anything else, and anything libdeflate does not accept, goes to miniz from the start, so
 * errors and streams in pieces are answered by the same code as always. After miniz.c and libdeflate.h.
 */
#pragma once

static tinfl_status mew_inflate(tinfl_decompressor *r, const mz_uint8 *in, size_t *in_n, mz_uint8 *out0, mz_uint8 *out, size_t *out_n, mz_uint32 flags)
{
    const mz_uint32 whole = TINFL_FLAG_PARSE_ZLIB_HEADER | TINFL_FLAG_USING_NON_WRAPPING_OUTPUT_BUF;
    if (r->m_state == 0 && (flags & (whole | TINFL_FLAG_HAS_MORE_INPUT)) == whole && out == out0 && *in_n >= 64 && *out_n) {
        static __thread struct libdeflate_decompressor *d;      /* a thread that opens drawings lives as long as the game */
        size_t used, made;
        if (!d) d = libdeflate_alloc_decompressor();
        if (d && libdeflate_zlib_decompress_ex(d, in, *in_n, out, *out_n, &used, &made) == LIBDEFLATE_SUCCESS) {
            /* the sum of the output is the last thing in the stream, and it has been checked */
            const mz_uint8 *a = in + used - 4;
            r->m_check_adler32 = r->m_z_adler32 = (mz_uint32)a[0] << 24 | (mz_uint32)a[1] << 16 | (mz_uint32)a[2] << 8 | a[3];
            r->m_state = 34;                                     /* where tinfl stays once it is done */
            *in_n = used; *out_n = made;
            return TINFL_STATUS_DONE;
        }
    }
    return tinfl_decompress(r, in, in_n, out0, out, out_n, flags);
}
