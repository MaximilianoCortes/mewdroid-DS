/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
#pragma once
/* Makes `path` a file that this app can write: the same bytes, date and name, in a file of its own. For one that somebody
 * copied in from outside (a cable, a file manager), which the app can read and not write. 0, or an errno and nothing changed. */
int w64_own(const char *path);
