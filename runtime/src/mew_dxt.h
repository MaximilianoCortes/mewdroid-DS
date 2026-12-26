/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
#pragma once
#include <stdint.h>
/* A w x h RGBA image to DXT5, a row of blocks every w*4 bytes: bit by bit what stb_dxt gives in its normal mode. */
void mew_dxt5_image(uint8_t *dst, const uint8_t *src, int w, int h);
