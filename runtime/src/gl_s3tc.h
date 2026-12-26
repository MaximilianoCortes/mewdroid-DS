#pragma once
#include <stdint.h>
/* 1 if the driver stores and draws DXT5 texture arrays on OpenGL ES. It is not asked, it is seen: a small
 * texture is made, filled in part, drawn and compared, in a context of its own that the game's never notices.
 * *why gets a word for the log. */
int gl_s3tc_works(const char **why);
/* Storage for a DXT texture without data, which ES only gives through glCompressedTexImage3D/2D. */
void gl_s3tc_alloc(int layered, uint32_t tgt, int32_t lvl, uint32_t fmt, int32_t w, int32_t h, int32_t d);
/* glCompressedTexSubImage3D, by the way that the driver takes. The texture is the one bound. */
void gl_s3tc_upload(uint32_t tgt, int32_t lvl, int32_t x, int32_t y, int32_t z, int32_t w, int32_t h, int32_t d, uint32_t fmt, int32_t size, const void *data);
