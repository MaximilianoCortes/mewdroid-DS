# Changelog

All notable changes to **MewDroid DS** are documented here.
Versions prior to `1.0.0` preserve the upstream history from `mewdroid-duo` (`espi0207`) and `mewgenics-android` (`zwaetschge`).

## [Unreleased]
- Future roadmap: per-slot cloud conflict granularity, custom controller profiles, and multi-device verification beyond AYN Thor Pro.

## MewDroid DS 1.2.6 — 2026-12-29
**Progressive-Disclosure House UX (Unified Adaptive Bar) & Clear Origin-Room Visibility When Moving Cats**:
- **Unified Progressive-Disclosure House Bar (`panel-web/index.html`, `panel-web/panel.js`, `panel-web/panel.css`):**
  - Removed the artificial `Simple / Experto` mode toggle from both the House bar and panel Settings; one clean, thumb-friendly 4-button bar (`Todos`, `Aventura`, `Σ ↓ ▾`, `Filtros ▾`, plus `[ × ]` only when filters are active) now naturally scales from zero-clutter casual browsing to multi-stat sorting, breeding shortcuts, and the full advanced notebook on demand.
  - Added `Gatitos` and `Jubilados` directly as removable filter chips in `.cinta-filtros` when selected from `Filtros ▾`.
- **Visibility of System Status When Moving a Cat (`panel-web/panel.js`, `panel-web/panel.css`):**
  - Reserved warm Mewgenics yellow/gold highlighting exclusively for the moving cat's true single origin zone (Room, `Afuera`, or `Caja`), removing competing yellow glows from `Dejar fuera` and `Caja` destination states.
  - The selected cat is now always sorted first and spotlighted right inside its yellow origin zone inside a lifted golden medallion with an outgoing `↗` indicator (full dangling pose in rooms/`Afuera`, compact bust spotlight inside `Desván`/`Caja` so nothing clips even in a full 5-room house), paired with outgoing/incoming occupancy deltas (`2→1`, `0→1`, `2→3`).
  - Fixed moving a cat currently in the Adventure Box (`Caja`) so `Caja` (not the cat's previous room) highlights as origin (`Aquí`) and tapping its previous room cleanly moves it out of the Box into that room.
  - Refined Attic (`Desván`) interior clearance and right-sidebar header sizing (`Dejar fuera`, `Sacar de caja`) to eliminate all overlaps and ellipsis truncation in both Normal and AMOLED themes. Zero JIT cache changes (`CACHE_VERSION = 9`).

## MewDroid DS 1.2.5 — 2026-12-28
**Spatially Stable House Navigation (`[Gatos | Mapa]` Persistent Top Bar), Attic Blueprint Fix & Removal of House Startup Power Spikes**:
- **Rock-Solid House Navigation (`panel-web/panel.js`, `panel-web/panel.css`):**
  - Replaced the morphing House/Map headers (and the teleporting `Lista` button) with one permanent `108 px` top navigation bar (`[ Gatos | Mapa ]` segmented switcher + `[ Mover ]` + `[ Sugerir equipo ]` + `[ ⚙ ]`) pinned at the exact same coordinates across Cat List, Room Map, and Move modes in both Normal and AMOLED themes.
  - Aligned the Room Map contextual bar to the exact same `top: 108 px, height: 88 px` slot as the Cat List quick bar (with `Ver todas` when filtered + `Detalles`), added natural `B`-button back-stepping through Move/Map states, and fixed Attic (`Desván`) top padding so the sloped roof polygon never clips the title or cat counter.
- **Eliminated Gameplay Startup Power Spikes (`SteamClientService.kt`, `gl_bridge.c`, `k32_sync.c`):**
  - Removed eager 326-icon HTTPS background prefetching from game startup (`requestAndMergeUserStats()`) so entering the House never triggers 4-way TLS/Wi-Fi + flash I/O bursts during gameplay; achievement artwork now downloads strictly on demand when opening Achievements (or single-icon for live unlock toasts).
  - Delayed gentle post-boot arena trimming to frame `1200` with a `32 MB` steady-state warm keep budget (preventing mid-House-load page-fault bursts) while keeping `CACHE_VERSION = 9` unchanged so updating from `v1.2.3`/`v1.2.4` requires zero JIT cache rebuild.

## MewDroid DS 1.2.4 — 2026-12-28
**Unified Mewgenics Art Direction & Palette Across Launcher Achievements, Bottom-Screen Steam HUD & Top-Screen Unlock Toast**:
- **Native Mewgenics Sketchbook Palette in Launcher Achievements (`SteamUiController.kt`):**
  - Replaced the clashing cold dark-navy and neon-cyan blocks with Mewgenics' authentic matte paper (`#FAF8F2` unlocked cardstock, `#E4E0D7` locked kraft cards, `#DFDBD2` dashed hidden cards), thick charcoal ink (`#1A1614` active tabs & borders), antique brass (`#E5B84B` / `#C6962C` unlocked accents & active sort chip), and moss green (`#4F7B55` / `#3A6140` completion bars, progress counters & unlock dates) so the screen and Mewgenics' own hand-inked Steam artwork blend seamlessly into the Launcher's torn-paper sheet (`#ECEBE6`).
- **Harmonized Bottom-Screen `#steamHud` & Top-Screen Toast (`panel-web/panel.css`, `MewActivity.java`):**
  - Replaced cold Steam navy/cyan in `#steamHud` (both Normal warm night-charcoal `#1b1614` and pure `#000000` AMOLED) and in the top-screen achievement unlock toast with matching Mewgenics warm charcoal/obsidian, cream parchment text (`#f4eee2`), antique brass tabs & unlocked gold strips (`#e5b84b` / `#c6962c`), and moss-green progress bars (`#4f8459` → `#7ec28b`), visually audited at `1240×1080`.

## MewDroid DS 1.2.3 — 2026-12-28
**Steam Achievements Polish (Official Artwork Cache + Native Launcher Page + Redesigned Bottom-Screen HUD) & Upstream `v0.7.0` Engine/Combat Fixes**:

### Official Steam Achievement Artwork & Serious-Product UI Craft
- **Offline Official Steam Artwork Cache (`SteamIconCache.kt`, `SteamClientService.kt`, `MewPanel.java`, `MewActivity.java`):**
  - Fetches official Steam 64×64 achievement artwork (color when unlocked, monochrome gray when locked) from Steam's public CDN with fallback mirror into `filesDir/steam_icons/` + 192-entry `LruCache`, serving icons 100% offline to the Launcher, bottom-screen `#steamHud` (via `WebViewClient.shouldInterceptRequest` on `/steam-icon/`), and top-screen unlock toast.
  - Replaced all raw system emojis across the Launcher, bottom-screen Steam HUD, and top-screen unlock toast with crisp custom vector drawables/SVGs (`ic_steam_trophy`, `ic_steam_lock`, `ic_steam_hidden`) as instant fallbacks when offline.
- **Native Integrated Launcher Achievements Page (`SteamUiController.kt`, `Launcher.java`):**
  - Replaced the cramped Android `AlertDialog` with a full-viewport `PAGE_ACHIEVEMENTS` integrated directly into the Launcher's torn-parchment right sheet, featuring a Steam Deck-styled completion hero card, rounded progress bars, 3 spacious filter tabs (`All` / `Unlocked` / `Locked`), sort chips (`Steam` / `Progress` / `Recent`), 54 dp framed official icons, tap-to-reveal hidden achievements, and a native signed-out state card.
- **Redesigned Bottom-Screen `#steamHud` & Visual Audit Fixes (`panel-web/index.html`, `panel.css`, `panel.js`):**
  - Redesigned the 3.92" (`1240×1080`) Steam HUD with a Steam SVG badge header, live online / amber-beta status indicator, circular refresh & gold test-toast buttons, 1-tap sort toggle (`Steam` / `Progress` / `Recent`), strictly **3 wide thumb-friendly filter tabs** (~388 px each), and 2-column cards with 76×76 artwork badges, razor-straight gold unlock strips, and official progress bars.
  - Fixed AMOLED active tab contrast (`#66c0f4` pill with dark ink on `#000000` AMOLED background), End Turn `+mana`/`+HP` regen pill positioning (`.fin > span[data-pz]` specificity fix so regen pills stay neatly centered inside the arrow sign), and balanced the 5 bottom-right combat utility buttons (`||`, `🔍`, `◇`, `📺`, `⚙`) so icons have generous parchment margins and zero right-edge clipping.

### Upstream `v0.7.0` Engine, Mod Safety & Combat Panel Fixes (Vanilla-First — No Bundled Class Mod Bloat)
- **Lighter Weather Particles (`W64_WEATHER=light` · `w64_weather.c`, `w64_readahead.c`, `k32_file.c`, `Launcher.java`, `MewActivity.java`):**
  - Optional toggle in **Launcher → More options** that reduces rain, snow, and sand particle counts on the fly while reading weather definitions out of `resources.gpak` (saving GPU overdraw in heavy-weather maps without changing the base files).
- **Pause-Menu Crash Fix for >14 Modded Classes (`mew_collars.c`, `mew_build.c`, `mew_find.c`, `w64_jit.c`, `core.c`, `jit/src/cache.rs`):**
  - Ported the dynamic collar-menu expansion hook so players who install extra class mods via the Mod Manager never crash the pause menu (while keeping the APK lean and 100% vanilla without bundling third-party class ZIPs). Bumped `CACHE_VERSION = 9` so the JIT cache refreshes cleanly on first boot.
- **RTTI Player-Control Detection, Familiars, Mech Suits & Bigger Combat Row (`android_main.c`, `panel-web/`):**
  - Replaced name/faction heuristics with live MSVC RTTI brain inspection (`PlayerBrain` / `MountBrain` + AI-takeover passives like Charm, Madness, Rabies, Possessed, Zombie, and `SharkySmellsBlood`) so familiars and Mech Suit mounts show their real cards & portraits, while AI-controlled player cats switch immediately to the allied-green spectator view with mid-turn handover smoothing.
  - Enlarged the combat bottom action row (`bolsa ×1.1`, `mover ×1.07`, `final ×1.05`), added hyphenated label fitting, and fixed empty item slot rendering (`"None"`).
- **7-Language Translations:** Updated all 7 Android `strings.xml` locales (`en`, `es`, `de`, `fr`, `it`, `pt`, `ru`) and all 6 panel translation bundles (`de`, `en`, `fr`, `it`, `pt`, `ru`) with 0 missing keys.

## MewDroid DS 1.2.2 — 2026-12-28
**Steam-Native Full Achievements Screen (with Official Progress Bars), Always-On GL/RAM/NEON Efficiency Optimizations, and Optional Eco Toggles (`FP16` Shaders + `Skip Identical Frames`)**:

### Full Steam-Native Achievements Experience (Launcher + Bottom Screen)
- **Official Schema Progress & Hidden Achievement Support (`SteamSchemaParser.kt`, `SteamSyncDb.kt`, `SteamClientService.kt`, `SteamNativeBridge.kt`):**
  - Parses official Steam schema metadata (`hidden`, `icon`, `icon_gray`, and `progress` stat bindings with `min_val`/`max_val`) from both KeyValues and binary `UserGameStatsSchema_686060.bin`, migrating the local cache DB cleanly to v3.
  - Updates cached Steam stats live as the game reports `SetStatInt`/`SetStatFloat` and primes user stats automatically on sign-in so official achievement progress bars (`X / Y`) stay accurate without adding any non-vanilla game info.
- **Steam-Styled Achievements Screen in Launcher & Bottom-Screen `#steamHud` (`SteamUiController.kt`, `Launcher.java`, `MewPanel.java`, `panel-web/`):**
  - New **Logros de Steam** row right on the Launcher main page (with live `X / Y (Z%)` completion summary) opening a dark Steam-styled modal with overall completion bar, **Perfect Game** gold badge, **All / Unlocked / Locked** filter tabs, live **Refresh**, per-achievement official progress bars, unlock dates, and tap-to-reveal hidden achievements.
  - Upgraded the in-game bottom-screen **Steam HUD** with the exact same dark Steam Deck / Big Picture layout, 2-column achievement cards, progress bars, tap-to-reveal hidden cards, live refresh button, and D-Pad Up/Down scrolling + Left/Right filter tab switching.

### Always-On Efficiency & Memory Optimizations (Zero Visual or Fluidity Tradeoff)
- **Full GL Uniform Deduplication & Driver-Query Elimination (`gl_es.c`, `gl_state.c`):**
  - Expanded per-program uniform deduplication from `glUniform1i` alone to full scalar/vector (`glUniform1i..4i`, `glUniform1iv`, `glUniform1f..4f`, `glUniform1fv..4fv`) and matrix (`glUniformMatrix3fv`, `glUniformMatrix4fv`, `glUniformMatrix2x4fv`) caches.
  - Cached `GL_ARRAY_BUFFER` sizes and `GL_COPY_READ_BUFFER` bindings across uploads to eliminate per-upload `glGetBufferParameteri64v` / `glGetIntegerv` Adreno driver stalls while preserving the Adreno 740 fresh-staging-buffer workaround.
  - Added `glInvalidateFramebuffer` on temporary MSAA resolve FBO attachments immediately after blit.
- **Active Memory Trimming (`k32_sync.c`, `gl_es.c`, `mew_tess.c`, `gl_bridge.c`, `android_main.c`, `MewActivity.java`, `MewPanel.java`):**
  - Added `w64_arena_trim()` (`FALLOC_FL_PUNCH_HOLE`) to return idle warm `memfd` pages to Android after boot (`frame 600` settles the 128 MB boot cache down to 16 MB), on Android `onTrimMemory()`, and immediately on clamshell lid-close pause.
  - Added post-spike DXT/BGRA scratch buffer release (`> 2 MB`), cached 1 MB tessellator chunk release (`mew_tess_trim()`), and WebView cache trimming under memory pressure.
- **ARM64 NEON Native Hot-Loop Speedups (`mew_natives.c`):**
  - Optimized `mew_memcmp` (first-byte fast path), `mew_strmap_find` (hoisted NEON vectors, single 16-byte probe load, inline short-key comparator avoiding PLT calls), and `quiet16` (ARM64 NEON `vmaxvq_u32` audio silence check).

### Opt-In Eco Options (OFF by Default in Launcher → More Options)
- **Selective FP16 Shaders (`W64_FP16=1` · `glsl_xlate.cpp`, `gl_es.c`, `Launcher.java`, `MewActivity.java`):**
  - Optional toggle that keeps `precision highp float` default (all uniforms, UBOs, varyings, `vec2` UVs, timers, `gl_FragCoord`, and `samplerBuffer` stay FP32 — zero atlas shimmer or link mismatch) while lowering color `sampler2D`/`sampler2DArray`, fragment outputs, and safe color temporaries to `mediump` (FP16) with its own separate shader cache tag (`v2fh`/`v2lh`).
- **Skip Identical & Still Frames (`W64_FRAME_SKIP=1` · `gl_es.c`, `gl_bridge.c`, `sdl_bridge.c`, `android_main.c`):**
  - Optional toggle that hashes per-frame draw/uniform/buffer/texture state to skip presenting identical backbuffers (or alternate frames when the scene & camera stay completely still for ≥2.5 s with zero input), discarding redundant FBO-0 tiles on Adreno TBDR and pacing via `clock_nanosleep`, with instant wakeup on any gamepad, touch, mouse, or bottom-panel interaction.
- **7-Language Translations:** Updated all 7 Android `strings.xml` locales (`en`, `es`, `de`, `fr`, `it`, `pt`, `ru`) and all 6 panel translation bundles (`de`, `en`, `fr`, `it`, `pt`, `ru`) with 0 missing keys.

## MewDroid DS 1.2.1 — 2026-12-28
**Finger-First House UX Redesign (Simple / Expert Modes + Torn-Paper Quick Trays) & Crafted AMOLED Dark Edition**:

### Finger-First House Bar & Progressive Disclosure (`panel-web/panel.js`, `panel.css`, `index.html`)
- **Larger, Thumb-Friendly Top Action Bar (`height: 108 px`, buttons `88 px` tall):**
  - Removed redundant `Day` / `Coins` / `Food` counters from the bottom House bar (already shown live on the top screen) so **`Sugerir equipo`**, **`Mover`**, **`Mapa`**, and **`⚙`** expand into 4 spacious, unmistakable Mewgenics torn-paper buttons tailored for the 3.92" bottom screen.
- **No More Cramped 12-Button Spreadsheet Bar (`Simple` vs `Experto` Modes):**
  - **`Simple` (Novice / Aesthetic) Mode (default):** Displays a clean, generous 76 px quick bar with **`Todos`**, **`Aventura`**, **`Orden ▾`**, and a 1-tap **`✦ Experto`** toggle — zero data-science clutter, pure Mewgenics look, and `+20 px` extra height for the 3-column cat grid.
  - **`Experto` (Breeding Power User) Mode:** Displays two giant quick-tray triggers (**`Ordenar ▾`** with live stat/mode icon summary + **`Filtros ▾`** with active category & gold filter counter), a 1-tap **`Simple`** switch, and a chunky `×` reset button when filters are active. Also selectable inside `#ajustes` (`Vista de casa`).
- **Original Mewgenics Torn-Paper Quick Trays (`.qtray`):**
  - Tapping **`Ordenar ▾`** drops a floating torn-paper Quick Sort tray directly over the list (zero scrolling, huge `82 px` thumb tiles): 1-tap presets (`Σ Total`, `Mut.`, `Cría`, `Jóvenes`), a spacious 4×2 multi-stat combo grid with full stat names + icons (tap multiple stats to sum-sort!), `↓ Mayor` / `↑ Menor`, and `Stats: Real / Base` — updating the cat grid live behind the scrim.
  - Tapping **`Filtros ▾`** drops a floating Quick Filter tray with big category tiles (`Todos`, `Aventura`, `Gatitos`, `Jubilados`, `Vagabundos`), 1-tap breeding shortcuts (`Con mutaciones +`, `Sin defectos`, `Sin endogamia`, `Sin trastornos`), and a direct button to open the full **Cuaderno avanzado**. Dismissible via scrim tap or gamepad `B`.

### Crafted AMOLED Dark Edition (`panel-web/panel.css`)
- Kept the outer canvas and headers pure `#000000` for real OLED battery savings while crafting cohesive dark-edition surfaces so elements never float in a black void:
  - Subtle dark-obsidian cat shelf frames (`#0b0909` with crisp `#28221f` borders and `#332c28` bottom rails), warm antique-parchment nameplates (`#dfd7c9` instead of harsh white glare), dark-parchment room tags, warm obsidian top buttons with cream borders (`#141110` / `#453c36`) + gold active highlights, subtle section hairlines, and a bespoke dark-charcoal Quick Tray.
- **Translations:** Updated all 6 panel translation files (`de`, `en`, `fr`, `it`, `pt`, `ru`) with 0 missing keys.

## MewDroid DS 1.2.0 — 2026-12-27
**Full Mod Manager (GameBanana + Nexus `.zip` + Second-Screen Mod Support), Steam Achievement Popups & Sync Hardening, 45/90 FPS + Refresh-Rate Matching, Earlier Saves Recovery, and Zero-Compromise Battery Optimizations**:

### Full Mod Manager, Second-Screen Mod Support & Custom Cat Names (`Mods.java`, `ModLibrary.java`, `ModZip.java`, `CatNames.java`, `panelkit`, `Launcher.java`)
- **In-App Mod Manager (Achievements Stay 100% Enabled):**
  - Mewgenics data mods loaded via `-modpaths` do **not** disable Steam achievements.
  - Browse and 1-tap install verified mods directly from **GameBanana** (HTTPS-only, antivirus-checked, MD5-verified, live search & preview).
  - Import `.zip` mods from **Nexus Mods** or local storage (also supports Android **"Open with" / "Share"** intents and multi-mod pack pickers; safely strips Windows `.dll`/`.exe` files and guides on `.rar`/`.7z`).
  - Toggle any mod ON/OFF cleanly, remove installed mods safely, and automatically back up the active SteamID's saves before launching whenever the active mod set changes.
- **Second-Screen Mod Support (`panelkit`, `Prepare.java`):**
  - Renders mod icons and collars from `_Append_AbilityIcon`, `_Append_PassiveIcon`, and `_Append_ClassCollar` SWFs and loads mod abilities, passives, classes, characters, status tooltips, CSV translations, and palettes on the bottom screen while skipping disabled `_` mod folders (`PANEL_FORMAT = 8`).
- **Custom Cat Names (`CatNames.java`):**
  - Add your own custom cat names (any / male / female) to Mewgenics's random name pool from the Mods page (empty by default).

### Steam Achievements Hardening & Bottom-Right Toast Popup (`MewActivity.java`, `SteamNativeBridge.kt`, `SteamClientService.kt`, `SteamSchemaParser.kt`, `SteamSyncDb.kt`, `steam.c`, `MewPanel.java`)
- **Steam-Style Achievement Unlock Popup (Top Screen, Bottom-Right):**
  - Displays a sleek non-touchable Steam/Mewgenics dark-slate & gold trophy toast in the **bottom-right corner of the main (top) screen** whenever a new achievement unlocks, with localized title + description, queued slide-in/out animations, and `View.GONE` (zero GPU overhead) when idle.
  - Includes a 1-tap **Test popup** (`🏆 Probar aviso`) button inside the bottom-screen Steam HUD and live `🏆 X/Y` achievement progress in the Launcher.
- **Bulletproof Achievement Sync Pipeline:**
  - Serialized all `SetAchievement` / `StoreStats` / stat writes onto a single sequential IO lane in `SteamNativeBridge.kt` to eliminate the `SetAchievement` ↔ `StoreStats` race condition.
  - Enforced strictly monotonic unlock-only semantics (`ClearAchievement` is a safe no-op across C and Kotlin), prevented dropping queued unlocks if schema fetch fails, skipped no-op remote writes for already-unlocked achievements, added localized schema parsing (`latam`/`spanish`/etc.) + direct binary KeyValues fallback parser, and primed achievement stats right after Steam login.

### Upstream `v0.6.2` Visual Fixes, 45/90 FPS + Refresh-Rate Sync & Save Recovery (`gl_es.c`, `SDLSurface.java`, `FrameRate.java`, `SaveManager.java`)
- **Fixed Striped Light Rays (`gl_es.c`):** Added `es_glGetActiveUniform` mapping SPIRV-Cross `_noise` back to `noise` so Caves godrays and noise shaders sample the real noise texture instead of texture unit 0.
- **Fixed Washed-Out White Screen (`SDLSurface.java`):** Disabled Android's default focus highlight on `SDLSurface` after closing the virtual keyboard with a gamepad.
- **45 FPS & 90 FPS + Real Display Refresh-Rate Matching (`FrameRate.java`, `MewActivity.java`, `Launcher.java`):** Select `30`, `45`, `60`, or `90` FPS (on ≥90 Hz panels) with automatic `preferredDisplayModeId` + `Surface.setFrameRate()` matching (`60 Hz` for `30/60`, `90/120 Hz` for `45/90`).
- **Earlier Saves Rollback & Stray PC Save Adoption (`SaveManager.java`, `Launcher.java`):** Browse and restore Mewgenics's own `backups/` copies (showing Day, %, Home/Adventure, and timestamp) and detect/adopt manually-copied PC saves placed outside the active SteamID folder.

### Zero-Compromise Power Efficiency Pass (`android_main.c`, `gl_bridge.c`, `gl_state.c`, `gl_es.c`, `sdl_bridge.c`, `MewPanel.java`, `SteamClientService.kt`)
- **Fixed 120 Hz ADPF Overclock Bug:** Decoupled `nativeSetFrameCap(fps)` from `nativeSetDisplayRefresh(hz)` so Android's ADPF hint always targets your chosen frame cap (30/45/60/90) instead of overclocking Snapdragon prime cores to 120 FPS.
- **ADPF PowerHAL IPC Pacing:** Throttled routine `APerformanceHint_reportActualWorkDuration` reports to the SoC's `preferredUpdateRateNanos` while still reporting immediately on ≥80% frame-budget spikes.
- **Expanded GLES Driver Deduplication:** Added redundant call filtering for `glDepthFunc`, `glCullFace`, `glFrontFace`, `glClearColor`, `glBlendColor`, `glLineWidth`, `glPixelStorei`, plus a 256-entry per-program `glUniform1i`/`glUniform1iv` dedup cache (invalidated on relink/delete/context reset).
- **Tighter Idle Power:** Reduced `SDL_DelayPrecise_` busy-spin tail from `60 µs` → `40 µs`, paused bottom-screen WebView timers in `MewPanel.onStop()`, added 3-tier deep-idle polling backoff (`2200 ms` with instant `45 ms` input wake), and increased Steam CM3 idle callback wait from `5 s` → `15 s`.
- **7-Language Translations:** Added all 60 new launcher strings across `en`, `es`, `de`, `fr`, `it`, `pt`, and `ru` + updated panel translations.

## MewDroid DS 1.1.1 — 2026-12-27
**Compact 3×3 House Cat Grid, Unified Adventure Box List, Cohesive Non-AMOLED Wood Theme & Blueprint Map Polish**:

### More Cats Visible at Once & Unified Adventure Box (`panel.js`, `panel.css`)
- **Single-Line House Top Bar (Saved ~290 px of vertical height):**
  - Replaced the oversized `En casa` ribbon and the 4 static cardboard boxes (`.caseta`) with a single compact Mewgenics torn-paper action line: **`Sugerir equipo`** (with live `N/4` badge when cats are boxed), **`Mover`**, and **`Mapa`** (`appeal`) on the left, plus `Día`, coins, food, boss countdown, and settings on the right.
  - Moved the 2-row multi-stat sort/filter toolbar directly underneath so the scrollable **3-column cat grid** starts at `y = 216 px` and cleanly displays **3 full rows × 3 columns (9 cats)** simultaneously with zero horizontal bleed (`overflow: hidden`) and consistent outer margins.
- **Adventure Box Cats Inside the List (`En la caja`):**
  - Boxed cats now appear as the golden top group **`En la caja N/4`** right inside the same 3-column grid with a gold torn-paper **`En la caja`** top tag, respecting active sort order, search queries, and filters with zero duplicates across `Todos` and `Aventura`.
  - Removed duplicate room names in cat card subtitles (now cleanly showing class / level / status or `Base Σ` instead of repeating the top room tag).

### Cohesive Non-AMOLED Wood Theme & Blueprint Map Visual Fixes (`panel.js`, `panel.css`, `textos-*.js`)
- **Cohesive Non-AMOLED ("Normal") Theme:**
  - Removed the jarring pitch-black horizontal bands (`.caseta .suelo`, `#14100f` toolbar slab, and dark `.cinta-filtros` box) that cut across the vertical wood stripes in non-AMOLED mode.
  - Restyled `.equipo.casa` with matte weathered Mewgenics wood planks + soft vignette, integrated `.herr` as a warm dark timber tray, made active filter chips float transparently over the board, and gave each `.balda` shelf card a clean recessed frame in Normal mode (and crisp charcoal shelf rails in AMOLED mode).
- **Blueprint Map Polish:**
  - Fixed `.mapa-barra` header text wrapping/clipping at the top edge by splitting into a clean single-line prompt (`Toca una sala para filtrar`) + concise subtitle (`N gatos · [appeal] · Etiquetar`).
  - Replaced the faint `TikaFont` Unicode `✎` glyph with a crisp inline SVG pencil icon (`.ic-edit`) on room tag buttons and the map subtitle.
  - Centered the Blueprint house vertically (`.bp-casa`, `.bp-lado`) and enlarged the 1-floor starter house container (`.baja-casa .bp-cuerpo`) to eliminate the awkward empty grid void above the roof on Day 1.
- **Translations:** Updated all 6 translation files (`de`, `en`, `fr`, `it`, `pt`, `ru`) with 0 missing keys.

## MewDroid DS 1.1.0 — 2026-12-27
**Major Native House & Breeding UI Overhaul — Mewgenics Blueprint Map, Custom Room Tags, Multi-Stat & Mutation Sorting, Advanced Filter Notebook, and Reliable Room Teleport Fix**:

### Authentic Mewgenics Blueprint Map & Custom Room Tags (`panel.js`, `panel.css`, `android_main.c`)
- **1:1 Live House Blueprint Layout (Zero Spoilers):**
  - Rebuilt the interactive bottom-screen house map in **Mewgenics's own architectural blueprint style**: slate-blue graph paper with crisp white walls and roof eaves (plus a battery-saving deep-slate midnight blueprint variant when AMOLED mode is active).
  - Exports real-time `FurnitureGrid` world coordinates (`[ox, oy, rw, rh]`) from `android_main.c`, automatically placing **only your currently unlocked rooms** at their exact top-screen floor/column positions with pixel-snapped shared walls and zero spoilers for locked rooms.
  - Each room displays torn-paper nameplates, chunky **TikaFont** cat counts with real `♂`/`♀` icons, live cat busts, authentic off-white torn-paper room stats plaques (`Comfort`, `Stimulation`, `Health`, `Mutation` in black ink), and breeding compatibility / lavender inbreeding warning slips during Move Mode.
- **Custom Room Tags & Labels:**
  - Tap **`✎`** on any room (or **Outside**) inside the map to assign preset Mewgenics tags (`Cría`, `Aventura`, `Mutación`, `Pelea`, `Salud`, `Guardería`, `Jubilados`, `Favoritos`, `Parejas`, `Sin cría`) and/or a custom short note.
  - Room tags persist locally (`mewRoomTags`), gently tint the room on the blueprint, appear on every cat card's **top room tag**, and can be filtered directly in the Advanced Filter Notebook.
- **Critical Native Room-Move Placement Fix (`android/native/android_main.c`):**
  - `serve_room_move()` now positions the cat's world `Transform` (`[cat+0x40]+0x80/+0x88`) safely onto the target room's floor (deterministically spread by cat ID so cats never pile up) before calling `place_cat()` so `FurnitureGrid::enter` reliably accepts moves into every room (including the triangular Attic), and restores its previous coordinates if the engine rejects a move.

### Multi-Stat Combo Sorting, Mutation Sorting & Advanced Filter Notebook (`panel.js`, `panel.css`, `panelkit`, `MewSave.java`, `Prepare.java`)
- **Multi-Stat Combo Sum Sorting & Direction Flip:**
  - Tap **1, 2, 3, or more** stat icons simultaneously (`STR`, `DEX`, `CON`, `INT`, `SPD`, `CHA`, `LCK`) to sort by the **combined sum** of all selected stats (e.g. `STR + INT` highlights both columns in gold and displays a `Σ N` paper slip on every cat card).
  - Added dedicated **`Mut.`** (`evolution.png`) sorting for positive mutations, upgraded **`Cría`** (`heart.png`) breeding score (factoring base stats, positive mutations, birth defects, and inbreeding), **`Base` / `Real`** stat toggle, and a 1-tap **`↓` / `↑`** direction flip button (descending by default; flip to send heavily mutated cats to the bottom).
- **Quick Category Tabs & Top Room Tag on Every Cat Shelf:**
  - 1-tap filter tabs for **Todos**, **Aventura** (adventure-ready), **Gatitos** (kittens), and **Jubilados** (retired) with live counts, plus a taped torn-paper **Room Tag** (`Desván`, `Planta baja · Cría`, `Afuera`) pinned at the top of every cat card.
- **Advanced Filter Notebook (`Filtros`):**
  - Styled as a taped Mewgenics torn-paper notebook with **live search** across cat names, rooms, room tags, mutations, birth defects, and passives.
  - Dynamically aggregates **every mutation, birth defect, passive, and disorder currently present in your house** with cat counts, AND/OR matching (`Todas` / `Alguna`), lavender paper styling for birth defects/disorders, sex/room/room-tag/class/health toggles, and `Base Σ mín.` / `Mutaciones + mín.` steppers with a live `Ver N gatos` count.
- **Full Localized Mutations & Birth Defects Extraction (`panelkit`, `MewSave.java`, `Prepare.java`):**
  - `panelkit` (`PANEL_FORMAT = 7`, auto-regenerated on first boot) now exports the localized `MUT` table (descriptions, stat deltas including `"speed"`, birth-defect flags, shield & divine shield) from your game's `data/mutations/*.gon`; `MewSave.java` now also reads negative fur birth defect IDs.
  - Opening any cat sheet (`leerGato`) now displays authentic **Mewgenics Mutation & Birth Defect Cards** (cream torn paper for positive mutations, lavender torn paper for birth defects) right alongside its stats and abilities.
- **Full 7-Language Localization:** Updated all 6 translation files (`de`, `en`, `fr`, `it`, `pt`, `ru`) with 72 new strings and 0 missing/mismatched keys.

## MewDroid DS 1.0.10 — 2026-12-27
**Native Interactive House Cutaway Map (Zones + Outside Yard + Adventure Box + Room Filter)**:

### Dual-Screen House Map (`panel.js`, `panel.css`, `android_main.c`, `textos-*.js`)
- **Literal Mewgenics House Cross-Section Instead of Generic Buttons (Spoiler-Free):**
  - Replaced the card-grid room list with a hand-inked **interactive cutaway of your current house** showing **only the rooms you have actually unlocked** (zero spoilers for unbuilt floors/expansions), growing naturally from a 1-room starter house up to multi-story + Attic/Basement layouts.
  - Each room zone displays chunky outlined **TikaFont** cat counts (`N` or `N→N+1` with `♂`/`♀` split), **live mini cat busts** peeking inside the room (`+N` when >3), room stats with the game's own icons (`Comfort`, `Stimulation`, `Health`, `Mutation`), and room role / live breeding badges (`Pareja ideal`, `Pareja`, `Riesgo de endogamia`, `Cría`, `Mutación`, `Pelea`, `Salud`).
- **Front Yard (`Afuera`) & Adventure Box (`Caja`) Outside the Front Door:**
  - Added the outdoor yard zone right next to the house showing strays waiting outside and the cardboard **Adventure Box** (`X/4` with live faces of packed cats) — tap to drop/pull cats straight from the box, or tap **Leave outside** (`Dejar fuera`) whenever the game's live outside container (`g_outside_cont`) is active in `android_main.c`.
- **Two-Way Player Flow (Browse/Filter + Move Mode):**
  - Tapping **Map** (`Mapa`) in the house opens the cutaway map in Browse Mode: see your entire house at a glance, check detailed furniture stats, jump straight into **Move Mode**, or tap any room (or **Outside**) to filter the cat list to just that zone with a quick `Map` / `Show all` bar.
  - With **Move Mode** active, tapping any cat grabs it (`dragging` pose + Base Σ & stats) and opens the exact same house cutaway with green/red wall highlights showing the best breeding match, inbreeding warnings, and comfort drops before you tap the target zone and snap straight back to your sorted list.
- **Full 7-Language Localization:** Updated all 6 translation files (`de`, `en`, `fr`, `it`, `pt`, `ru`) with zero missing keys.

## MewDroid DS 1.0.9 — 2026-12-27
**Dual-Screen Move Mode & Breeding Room Manager** + **Zero-Compromise GL & Hook Efficiency Upgrades**:

### Dual-Screen Room Management & Breeding (`android_main.c`, `MewPanel.java`, `panel.js`, `panel.css`, `textos-*.js`)
- **One-Tap Move Mode (`Modo Mover`):**
  - Added a dedicated **Move** toggle button right next to **Rooms** in the house header (plus a **Move to room** action inside every cat's detail sheet).
  - With Move Mode active, tapping any cat immediately grabs it (`dragging` pose) and switches the bottom screen into the **Room Picker** showing all live rooms (with automatic `(large)`/`(small)` disambiguation when Floor 1/2 have both sizes).
  - Tapping a destination room moves the cat directly inside Mewgenics via `place_cat()` (works even when the adventure box is absent) and returns straight back to the cat list while preserving Move Mode, active sort order, class filter, and scroll position.
- **Breeding-First House Info & Sorting:**
  - Added a **`Cría` / `Breed`** sort button to the house toolbar (ranking cats by base stat sum minus inbreeding penalty) and overlaid each cat's **Base Σ** and **inbreeding badge** directly on house shelf cards.
  - Every room card in the Room Picker displays live occupancy (`♂`/`♀` breakdown), live room stats with projected **`−1 comfort` overcrowding warnings** when going over 4 cats, and **live breeding compatibility previews** against the cats currently in that room (`Best mate: Name · Σ`, `Mate: Name · Σ`, `Inbreeding risk with Name`, or `No mate here`).
- **Complete 7-Language Panel Localization:**
  - Translated all Move Mode, breeding, Trackpad, DS Settings Hub, and Steam HUD strings across `de`, `en`, `es`, `fr`, `it`, `pt`, and `ru` (`check_panel_texts.py` 0 missing / 0 mismatched gaps).

### Performance & Power Efficiency (Zero Visual/FPS Compromise)
- **OpenGL ES State Deduplication Fix (`runtime/src/gl_state.c`):**
  - Deduplicated `glBlendFunc()` (`S_BLENDFUNC`) and `glBlendEquation()` (`S_BLENDEQ`) instead of clearing the entire 16-slot GL state cache (`g_known = 0`) on every call.
  - Replaced global cache wipes on `*Separate` / `*i` / `glDeleteVertexArrays` calls with per-bit `INVAL_MASK` invalidations, dramatically increasing GL call skipping and reducing Adreno driver CPU overhead.
- **Direct-Mapped `glGetUniformLocation` Cache (`runtime/src/gl_es.c`):**
  - Added a 256-slot FNV-1a uniform location cache (invalidated on `glLinkProgram` / `glDeleteProgram`) to eliminate repeated driver string lookups.
- **Smarter House/Combat Native Hook (`android/native/android_main.c`):**
  - Paused background full-roster house stat scanning during active combat (`asa_viva(&g_nivel)`) where `nativeLive()` already drives the UI.
  - Skipped redundant guest RTTI virtual calls for cats already inside known `FurnitureGrid` rooms, exported live cat-to-room mappings (`"h": {...}`) in `nativeGatos()`, and increased idle house poll interval from `1.0 s` to `2.5 s` with instant `g_gr_urgent` wake-up after any box or room move.

## MewDroid DS 1.0.8 — 2026-12-26
Fixed **bottom-screen language desync** when changing language in the Launcher or inside the game's menu:

### Fixes
- **SteamID-Aware Game Settings (`GameSettings.java`, `Launcher.java`, `MewActivity.java`):**
  - `Launcher` and `MewActivity` now read and write `settings.txt` for the active signed-in `SteamID64` (instead of falling back to the legacy offline `FAKE_ID` folder) and synchronize `current_language`, `prev_steam_language`, and `framerate_cap` across existing profiles so the Launcher, game, and second screen never drift out of sync.
- **Live Second-Screen Language Detection & Reload (`MewPanel.java`):**
  - `MewPanel` now resolves `settings.txt` from the active `SteamID64` and monitors `settings.txt` for changes (`lastModified()` check every 2 s, zero file I/O while unchanged). Changing the language inside Mewgenics's own start screen or settings menu now hot-reloads the bottom panel immediately into the matching language without restarting the game.

## MewDroid DS 1.0.7 — 2026-12-26
Steam Cloud **sync loop fix, Day-0 anti-wipe hardening, save-progress visibility in Launcher, and full save/Cloud diagnostic logs**:

### Fixes & Hardening
- **Fixed `test00.sav` Infinite Re-Download Loop (`SteamCloudManager.kt`):**
  - Unified remote and local save filtering via `isSyncableSaveName` / `isSyncableRemoteSave` (excluding `test00.sav` and `/backups/` subfolders on both sides) so Steam Cloud sync no longer re-downloads `test00.sav` (`↓1 ↑0`) on every sync or churns the rotating `cloud_backups/` zips.
- **Hardened Day-0 / Empty-Save Anti-Wipe Protection (`SteamCloudManager.kt`):**
  - Automatic background sync (`hasDirtyLocalSaves`, `inspectSyncPlan`, `pushSaves`) now refuses to upload unplayed Day-0 (`<= 32 KB`) skeleton saves even if a Day-0 save was previously pulled from Steam Cloud, and blocks shrinking any larger remote save to `<= 32 KB` without explicit user conflict resolution.
  - Prioritized exact active `<SteamID64>` canonical `%WinAppDataRoaming%` paths in `selectBestRemoteByBase()`.
- **Campaign Progress & Empty-Slot Detection in Launcher (`MewSave.java`, `SaveManager.java`, `strings.xml`):**
  - Slot summaries under **Saves** now display parsed progress (`Day X, Y cats`) or clearly flag unplayed Day-0 `32 KB` files (`Day 0 / empty`) across all 7 languages using a cached read-only copy.
- **Full Steam Cloud & Local Save Diagnostics (`SteamCloudManager.kt`, `LogExporter.java`, `runtime/src/k32_file.c`):**
  - `listRemoteFiles()` now writes the complete Steam Cloud file inventory (paths, byte sizes, timestamps, `persist` states, SHA-1 prefixes) to `cloud_sync.log`.
  - `LogExporter` now appends a `=== Local Saves Inventory ===` section covering all `<SteamID64>/saves/` folders, parsed Day/cats, and `cloud_backups/`.
  - `runtime/src/k32_file.c` now logs every native `.sav` open (`path`, `disp`, `wr`, `fd`, byte size or `errno`) to `runtime.log`.

## MewDroid DS 1.0.6 — 2026-12-26
Critical **Save Loading Fix (Steam `BLoggedOn` + early `W64_STEAM_ID`) + Symmetric Cat-Paw Alignment + Zero-Scroll Missing-Files Launcher UX**:

### Fixes
- **Fixed Game Showing "No Data" Despite Downloaded Cloud Saves (`runtime/src/steam.c`, `SteamNativeBridge.kt`, `SteamClientService.kt`, `MewActivity.java`):**
  - `SteamNativeBridge.attachToNative()` previously initialized native `g_logged_on` to `false` until the async Steam CM3 login finished, causing `ISteamUser::BLoggedOn()` to return `0` during game boot (and offline) so Mewgenics ignored the Steam user's save directory (`<SteamID64>/saves/steamcampaign01.sav`).
  - Now `ISteamUser::BLoggedOn()` and `ISteamFriends::GetPersonaState()` always report logged-on (matching PC Steam Offline Mode), and `MewActivity.branchEnv()` exports `W64_STEAM_ID` / `W64_STEAM_PERSONA` before `SDLActivity.onCreate()` so the C runtime is guaranteed to have the active SteamID64 from instruction 0.
- **Fixed Off-Center / Crooked Cat Paws in Start Menu (`ic_mew_paw_dark.xml`, `ic_mew_paw.xml`, `Launcher.java`):**
  - Replaced the off-center SVG arc paths in `ic_mew_paw_dark.xml` (previously bounded at `x=2.6..17.5, y=6.8..21.6`, which shifted up/down and left/right when rotated 180°) with mathematically centered `(12, 12)` symmetric paw geometry (and centered `ic_mew_paw.xml` at `(16, 16)`).
  - Unified stepper value width (`86 dp`) across Branch, Language, and FPS so all left paws, right paws, and checkboxes align in exact vertical columns.
- **Improved First-Launch / Missing-Files UX (`Launcher.java`):**
  - When game files are not yet installed, the left panel now hides the disabled **Play** button and compacts the logo/emblem so the missing-files notice, **Download / Update from Steam**, and **Import game data** buttons are **100% visible above the fold with zero scrolling**.

## MewDroid DS 1.0.5 — 2026-12-26
Post-audit **regression fix + extra zero-compromise GPU/audio/render-thread optimizations**:

### Regression Fix
- **Fixed `glDeleteProgram` / `glLinkProgram` export collision (`runtime/src/gl_state.c`, `runtime/src/gl_es.c`):** Removed duplicate `glDeleteProgram` and `glLinkProgram` registrations from `gl_state.c` (which raced with `gl_es.c` at equal constructor priority `101` and could silently shadow the persistent GPU shader binary cache or skip `S_PROG` invalidation) and now call `w64_glstate_forget()` directly inside `es_glDeleteProgram` and `es_glLinkProgram`.

### Optimizations (Zero Visual or Feel Compromise)
- **GLES Framebuffer Bind-State Cache (`runtime/src/gl_es.c`):** Deduplicated redundant `glBindFramebuffer` calls (`GL_FRAMEBUFFER`, `GL_DRAW_FRAMEBUFFER`, `GL_READ_FRAMEBUFFER`) with safe invalidation on frame swap (`w64_gl_es_forget`) and `glDeleteFramebuffers` / `glDeleteFramebuffersEXT`.
- **Audio DSP Fast Paths (`runtime/src/mew_natives.c`):**
  - `mew_snd_gain`: instant skip when `g == 1.0f` (unity gain = bit-exact no-op, zero buffer read/write).
  - `mew_snd_mix`: instant skip on muted zero-gain buses (`ll==lr==rl==rr==0`) and a half-ALU, zero-shuffle vector fast path for standard un-cross-panned stereo (`lr == 0 && rl == 0`).
- **3× Fewer Render-Thread Thermal Binder IPCs (`runtime/src/gl_bridge.c`):** Raised `AThermal_getThermalHeadroom` polling interval in `hint_frame()` from `10 s` to `30 s`, cutting periodic synchronous Binder stalls on the game thread by 67% with identical ADPF thermal protection.

## MewDroid DS 1.0.4 — 2026-12-26
Deep system-wide audit — **Butch Jobs `1.2.21765` full panel/HUD parity, JIT crash guard, GLES bind-state deduplication, lock-free performance clock, and zero-waste background wakeups** *(first seamless in-place Obtainium update over `v1.0.3`)*:

### Compatibility & Stability Fixes
- **Full Butch Jobs DLC (`1.2.21765`) Panel & Clean Top HUD Compatibility (`runtime/src/mew_scan.c`, `android/native/android_main.c`, `Prepare.java`):**
  - Replaced hardcoded Stable `1.1.21239` ECS type IDs, vtable addresses, and combat offsets (`T_COMBATMENU`, `T_LEVEL`, `T_TURNCONTROL`, `T_HOUSE`, `T_FURNITUREGRID`, `T_HOUSECAT`, `T_TACTICSTEST`, `selection`, `prepared`, `result`) with dynamic `mew_build` dispatch so **both** Stable `1.1.21239` and Butch Jobs `1.2.21765` get full live combat/house panel data, adventure-box actions, and Clean Top HUD.
  - Bumped `PANEL_FORMAT` (`5` → `6`) so existing installs automatically refresh `files/panel/` with Butch Jobs artwork.
- **Unlisted Beta / Custom Build Crash Guard (`runtime/src/w64_jit.c`):** Guarded `box_serve()` against `mew_build == NULL` using `g_hooks` / `mew_syms` fallback so unlisted Beta executables never NULL-deref when interacting with the adventure box.
- **Deterministic Mod Load Order (`android/native/android_main.c`):** Switched `-modpaths` folder discovery from filesystem-order `readdir()` to sorted `scandir(..., alphasort)` with buffer-overflow protection.

### Runtime, GPU & Battery Optimizations (Zero Visual Compromise)
- **GLES Texture & Buffer Bind-State Cache (`runtime/src/gl_es.c`, `runtime/src/gl_bridge.c`):** Deduplicated redundant `glBindTexture` (`GL_TEXTURE_2D` / `GL_TEXTURE_2D_ARRAY` per texture unit) and global `glBindBuffer(GL_ARRAY_BUFFER)` calls (leaving VAO-local `GL_ELEMENT_ARRAY_BUFFER` untouched), with safe invalidation on frame swap (`w64_gl_es_forget`, also fixing `g_active_tex_enum` drift), context switch, `glDeleteTextures`, `glDeleteBuffers`, and internal TBO prep.
- **Lock-Free `SDL_GetPerformanceCounter` (`runtime/src/sdl_bridge.c`):** Replaced per-call `pthread_mutex_lock`/`unlock` in `game_clock()` with acquire/release atomics (`__atomic_load_n` / `__atomic_store_n`), eliminating hundreds of mutex operations per frame on the hot render/physics loop.
- **Zero-Alloc Combat Panel Deduplication & Adaptive Thinking Backoff (`android/native/android_main.c`, `MewPanel.java`):**
  - Added 64-bit FNV-1a hashing in `nativeLive(force)` returning a 1-byte `"="` unchanged sentinel instead of allocating and passing 4–10 KB JSON strings over JNI every poll when nothing changed.
  - Fixed `MewPanel.frame()` keeping active polling pinned while thinking in combat (`return changed || inCombat` → `return changed`), allowing adaptive idle backoff while preserving instant ~45 ms wakeup on any touch, gamepad input, or turn change.
- **25× Fewer Idle Steam Wakeups (`SteamClientService.kt`):** Raised JavaSteam `runWaitCallbacks` idle timeout from `200 ms` (5 Hz) to `5000 ms` (0.2 Hz) — incoming Steam packets still wake immediately via `BlockingQueue.poll`.
- **Zero Hidden Touch-Pill Wakeups & `GradientDrawable` GC Churn (`MewActivity.java`):** Stopped the `180 ms` `syncTask` loop whenever the touch pill is hidden during gamepad play and cached `(rm, mh)` state in `syncPillState()` so `styleBtn()` only allocates drawables when button states actually change.
- **Freed ~6–8 MB Native Bitmap RAM After Loading (`MewLoadingSceneView.java`):** Recycled loading background and DS emblem bitmaps in `onDetachedFromWindow()` and hoisted per-frame `posCow`/`posTux` arrays out of `onDraw()`.

## MewDroid DS 1.0.3 — 2026-12-26
Major **Upstream Sync (`mewdroid-duo` up to `0.6.1`) + Battery/GPU Overhaul + 4× Faster Steam Depot Downloader + Full 7-Language Start Menu + Granular AMOLED Profiles + Persistent Release Signing (Obtainium)**:

### Upstream Performance & Compatibility Sync (`espi0207/mewdroid-duo` → `0.6.1`)
- **ARM64 JIT NEON + Direct Calls + Compare-Branch Fusion (`jit/`):** Lowered 90+ SSE/SSE2 packed instructions natively to ARM64 NEON, linked translated calls directly (replacing indirect dispatch), fused compare+branch pairs, and enabled ARMv8.1+ LSE atomics while keeping MewDroid DS's per-build SHA-256 cache isolation and vectorized `REP STOS`/`MOVS`.
- **50% Less GPU Work in Fights + Expanded GLES State Cache + Adreno TBDR Discard (`runtime/src/gl_*.c`, `glsl_xlate.cpp`):**
  - Switched floor lighting render target from `RGBA32F` to `RGBA16F` (halving fight lighting bandwidth).
  - Eliminated 4,600+ redundant GL calls/frame via `gl_state.c` (extended in MewDroid DS to also cache `glUseProgram`, `glViewport`, and `glScissor`).
  - Added Adreno/Mali TBDR `glInvalidateFramebuffer(GL_DEPTH, GL_STENCIL)` right before `SDL_GL_SwapWindow` (`w64_gles_discard_default_ds`) to eliminate ~500 MB/s of dead GMEM→LPDDR5 depth/stencil writes every second with zero visual change.
  - Added self-tested hardware S3TC/DXT5 (`gl_s3tc.c`), Adreno fresh-staging-buffer `glBufferSubData`, `no_work_for_nothing` shader skip, and Launcher toggles for **Picture detail** (`Light` / `Smooth edges` / `As on PC`) and **Light effects** (`W64_EFFECTS=light`).
- **Native ARM64 Hot-Path Replacements & Stability (`runtime/src/`):**
  - Native ARM64 `libtess2` polygon tessellator (`mew_tess.c`), `libdeflate 1.25` zlib decompression (`mew_inflate.h`), NEON DXT5 compressor (`mew_dxt.c`), host sound mixing + `quiet16` silence skip (`mew_natives.c`), lock-free small-block allocator (`w64_pool.c`), 256 KB sequential readahead (`w64_readahead.c`), case-insensitive path resolver (`path_ci.c`), universal code-signature scanner (`mew_find.c`), VC++ 2019 C++ exception unwinding (`eh64.c`), background clock freeze (`sdl_bridge.c`), and `0.6.1` external save ownership crash fix (`w64_own.c`).
  - Android 14+ SQLite `ANY` compatibility in `MewSave.java`, byte-for-byte `ISO_8859_1` `settings.txt` preservation in `GameSettings.java`, atomic `.part` file swap in `GameImporter.java`, Butch Jobs DLC (`1.2.21765`) panel drawings (`panelkit/`), and auto-hiding R/M touch pill while a controller is used.

### Faster Steam Downloads, Granular AMOLED Profiles, 7-Language UI & Fixes
- **4× Faster Steam Depot Downloader (`SteamDepotDownloader.kt`):** Upgraded from 4 serialized chunks to **16 fixed parallel workers** across **4 independent CDN clients** with top-4 lowest-load server routing & automatic failover, lock-free positional `FileChannel` `pread`/`pwrite`, reusable per-worker 1 MB buffers, and 15× faster blocked Adler32 verification.
- **Granular Bottom-Screen AMOLED & Power Profiles (`Launcher.java`, `MewPanel.java`, `panel-web/`):**
  - Pure black `#000000` AMOLED background is now **ON by default** (**AMOLED** profile).
  - Switch between **Normal**, **AMOLED** (default), **Eco AMOLED**, or **Custom** (auto-selected when toggling individual controls): Pure black AMOLED background (`ON`/`OFF`), Passive panel polling interval (`150 ms` Fast / `320 ms` Balanced / `700 ms` Eco — with instant ~45 ms wake on touch/button and clear turn-based feel explanation), and Quick idle dim timeout (`Never` / `10 s` / `15 s` / `30 s` / `60 s`).
  - **Never overrides hardware screen brightness** — your console brightness slider stays 100% under your control.
  - Added demand-driven zero-Hz idle animation timers (`gatos.js` + `SINFIN` clock in `panel.js`) so WebView wakes up 0 times/sec while dimmed or in Eco AMOLED.
  - Enemy cards never overlap your party row (`encajarRival`) and raw `{placeholder}` tokens are stripped (`sinHuecos`).
- **Full 7-Language Start Menu Internationalization:** Complete translations (190 strings each) across **English, Español, Deutsch, Français, Italiano, Português (Brasil), and Русский**.
- **Fixed Launcher Cat Paw Alignment:** Centered all right-hand paw indicators, stepper paws, checkboxes, and radio circles inside uniform `34 dp` slots so rows align vertically to the pixel.
- **Persistent Release Signing Key (Obtainium Fix):** Official GitHub Releases from `v1.0.3` onward are signed with a persistent release keystore so Obtainium and manual updates install cleanly in-place without ever losing your Steam session, saves, or 5.1 GB game files. *(Note: upgrading from `v1.0.2` or earlier requires one clean reinstall after syncing/backing up saves; every update after `v1.0.3` is seamless.)*
- **License:** Adopted **GPLv3+** (`LICENSE`, `NOTICE.md`, `LICENSE-MIT.txt`) in compliance with upstream `mewdroid-duo` `0.5.2+`.

## MewDroid DS 1.0.2 — 2026-12-26
Full **Power-Efficiency & Under-the-Hood Optimization** pass (zero visual quality compromise at 60 fps) plus bulletproof **Steam Cloud Anti-Wipe** & **Steam Achievements** confirmation fixes (includes all `v1.0.1` QoL & Cloud fixes):

### Power Efficiency & Performance (Zero Visual Loss)
- **Eliminated worker-thread thundering-herd wakeups (`runtime/src/k32_sync.c`):** Each waitable event/semaphore/thread object now owns its own `CLOCK_MONOTONIC` condition variable (`wobj_t.cv`) instead of broadcasting a single global `g_wcv` to all ~24 sleeping worker/audio threads on every `SetEvent` / `ReleaseSemaphore`.
- **Eliminated remaining busy-waits & fixed runtime leaks (`runtime/src/k32_sync.c`, `runtime/src/sdl_bridge.c`):**
  - Replaced `InitOnceBeginInitialize` `usleep(50)` busy-polling with a zero-CPU condvar wait.
  - Replaced `usleep` in `Sleep_` with overflow-safe `clock_nanosleep(CLOCK_MONOTONIC)` and switched SRW/condvar timeouts from `CLOCK_REALTIME` to vDSO `CLOCK_MONOTONIC`.
  - Fixed leaks in `CloseThreadpoolWork_` (`tpw_t` + mutex/condvar), `CreateThread_` / `SubmitThreadpoolWork_` (`pthread_attr_destroy`), and `cs_mutex` (`pthread_mutexattr_destroy`).
  - Reduced `SDL_DelayPrecise_` tail spin window by **70%** (`200 µs` → `60 µs`) with ARM64 `yield`, cutting active CPU spin burn and giving Android ADPF cleaner low-load readings so Snapdragon 8 Gen 2 DVFS stays on low-voltage efficiency OPPs.
  - Gated the legacy per-sample FP64 audio RMS probe (`SDL_PutAudioStreamData_`) behind `W64_AUDIO_PROBE=1`, removing per-buffer audio stream locking & floating-point scanning during normal play.
  - Only invalidate the `SDL_GetWindowSizeInPixels` cache on actual window/display events instead of every empty `SDL_PollEvent`.
- **Selective hardware S3TC/DXT5 for `GL_TEXTURE_2D` + zero-alloc DXT decode (`runtime/src/gl_es.c`, `runtime/src/gl_bridge.c`):**
  - Plain `GL_TEXTURE_2D` DXT1/DXT3/DXT5 textures now upload directly to Adreno hardware (`GL_EXT_texture_compression_s3tc`, verified on first 2D allocation; `W64_NO_S3TC=1` forces fallback), cutting VRAM & GPU texture bandwidth by **4×–8×** with zero visual loss, while keeping safe CPU RGBA8 decode for `GL_TEXTURE_2D_ARRAY` atlases (avoiding the Adreno 740/840 array sub-upload bug).
  - Replaced per-upload `malloc`/`free` in CPU `dxt_decode` and BGRA swizzling with reusable per-thread scratch buffers plus a zero-copy direct decode fast path when dimensions are multiples of 4.
  - Deduplicated redundant `glActiveTexture` driver calls (reset safely on context switches), cached per-frame `getenv()` lookups, suppressed idle 5 s `[fps]` flash log flushes unless diagnostics/trace are active, and refined ADPF target headroom (`95%` / `103%` thermal relax at `>= 0.82`).
- **Reduced second-screen hook overhead (`android/native/android_main.c`, `runtime/src/input_script.c`):**
  - Throttled `mew_housecat_hook` `process_vm_readv` liveness checks from every cat every frame (~3,000 syscalls/s in the house) to once every 30 frames (~2 syscalls/s).
  - Early-out `mew_frame_hook` before `clock_gettime` when the bottom panel is inactive, switched `panel_interesting` to SIMD `memmem`, and throttled debug property polling (`debug.mew.inject` / `debug.mew.caja`).
- **ARM64 JIT hot-path tuning (`jit/src/memory.rs`):**
  - Vectorized `REP STOSQ` / `REP STOSD` / `REP STOSW` / `REP STOSB` zero/uniform fills via `core::ptr::write_bytes` and lowered the `REP MOVS` fast-copy threshold (with safe forward overlap handling), speeding up MSVC struct zeroing and copies without breaking existing JIT caches.

### Steam Cloud Anti-Wipe & Steam Achievements Confirmation Fixes
- **Bulletproof first-launch anti-wipe guard (`SteamSessionStore.kt`, `SteamCloudManager.kt`, `SteamUiController.kt`):**
  - Tracks per-account `initialCloudPullSteamId` — automatic background pushes (`scheduleDebouncedPush`, `onActivityStop`, `SteamCloudWorker`, `syncAfterGameReturn`) are **hard-blocked** until an initial Cloud query/pull succeeds for that SteamID64.
  - Pre-launch sync is strictly **pull-only** (plus interactive conflict dialog); a fresh install can never push first or overwrite an existing PC Cloud save.
  - Aborts `pushSaves()` immediately if `listRemoteFiles()` fails (never assumes Cloud is empty on RPC errors) and refuses to auto-push freshly created empty Day 0 / 0-cat skeleton saves.
- **Confirmed Steam Achievements sync (`SteamClientService.kt`, `SteamNativeBridge.kt`):**
  - Registered a custom `ClientMsgHandler` for `EMsg.ClientStoreUserStatsResponse` and `EMsg.ClientStatsUpdated` so achievement/stat writes (`CMsgClientStoreUserStats2`) now await real Steam server confirmation, update `crc_stats` after every unlock (fixing multi-achievement sessions), automatically refresh & retry once on `stats_out_of_date`, temporarily announce `CMsgClientGamesPlayed(686060)` during background flushes, and only remove unlocks from the offline SQLite queue once Steam confirms `EResult.OK`.
  - Added a 2.5 s debounced auto-flush on native achievement/stat changes so unlocks sync promptly even if the game delays `StoreStats()`.

## MewDroid DS 1.0.1 — 2026-12-26
Critical **Steam Cloud synchronization** fixes (AYN Thor ↔ PC) plus Quality of Life (QoL) upgrades:

### Steam Cloud Sync Fixes (Root-Cause Audit)
- **Fixed Beta push lock blocking official Steam updates:** `GameProfile.isCloudPushBlocked()` now only locks Cloud push on the isolated Beta profile or an explicitly installed non-`public` Steam Beta branch (previously, any official Steam patch changing `Mewgenics.exe`'s SHA-256 away from `1.1.21239` silently blocked all Cloud uploads!).
- **Fixed canonical Steam Auto-Cloud remote path:** Uploads now always target Mewgenics' official SteamDB UFS rule (`%WinAppDataRoaming%Glaiel Games/Mewgenics/<SteamID64>/saves/<name>.sav`) even when Steam Cloud is initially empty (previously fell back to `"saves/<name>.sav"`, which Windows Steam never mapped to `%APPDATA%`). Duplicate legacy `"saves/..."` remote keys are also ignored in favor of the canonical `%WinAppDataRoaming%` entry.
- **Fixed Steam Cloud upload batch protocol:**
  - `BeginAppUploadBatch` now sends a persistent per-device `client_id` and installed `app_build_id`.
  - Uses **`CompleteAppUploadBatchBlocking`** (awaited synchronously) instead of a fire-and-forget notification so Steam actually commits the upload batch and advances `app_change_number`.
  - Verifies `ClientCommitFileUpload.file_committed`, handles SHA-1 server-side deduplication (`blockRequestsList.isEmpty()`), and cleans up block upload HTTP headers (`Content-Length` / `User-Agent`).
- **Fixed in-game save commit triggers & SQLite WAL snapshots:** `runtime/src/k32_file.c` now triggers debounced Cloud push on `FlushFileBuffers`, rollback `-journal` deletion, and `MoveFileExW` / `CopyFileExW` / `FileRenameInfo` onto `.sav` files (not only `CloseHandle`), and `SteamCloudManager.readConsistentSaveBytes()` checkpoints a temporary copy when a non-empty `-wal` sidecar is present.
- **Fixed multi-process CM3 session races & CAS deadlocks:** `MewActivity.onStop()` flushes saves immediately over `:game`'s active CM3 connection, `SteamCloudWorker` skips connecting when already synced, `Launcher.onResume()` pushes dirty saves on return, and CAS-blocked conflicts now surface clearly instead of falsely reporting `"Steam Cloud already up to date"`.
- **Offline save migration & Cloud diagnostics:** Detects saves left under the offline fallback SteamID (`76561197960265729`) after signing in to Steam and offers 1-tap migration; writes persistent Cloud sync logs (`steam/cloud_sync.log`) included in exported diagnostic logs.

### Quality of Life (`v1.0.1` Roadmap)
- **Manual *Sync Cloud Now* with Interactive Conflict Dialog:** Available directly from the Launcher's Saves section and Steam dialog (as well as pre-launch). Inspects both device and Steam Cloud saves (showing size, timestamp, and campaign Day/cat count) and lets you choose *Upload device save* or *Download Cloud save* with automatic pre-overwrite `.zip` backups.
- **Local `.zip` Save Backup Export & Restore:** Export all local `.sav` slots into a single `.zip` archive from Launcher → More options → Saves, or restore either an external `.zip` file or any automatic rotating backup (`user/cloud_backups/saves_*.zip`) with full SQLite3 integrity validation.
- **Lid-Close Auto-Pause & Power-Save:** Enabled by default (`PREF_LID_AUTOPAUSE`, toggleable in Launcher & DS Config Hub). Monitors `ACTION_SCREEN_OFF`, display power state, and `Sensor.TYPE_HINGE_ANGLE` (API 30+) to pause the game, drop `FLAG_KEEP_SCREEN_ON`, power down the bottom screen, and flush Steam Cloud automatically when closing the clamshell lid.
- **Bottom Screen AMOLED Eco Dim Mode:** Toggleable in Launcher & live inside the DS Config Hub (`Modo Eco AMOLED`). Forces pure `#000000` backgrounds, pauses idle animations, lowers hardware `Presentation` window brightness (`24%` active / `4%` idle), slows panel polling (`260ms`/`800ms`), and dims rapidly after `15 s` of inactivity.

## MewDroid DS 1.0.0 — 2026-12-22
First complete playable milestone of **MewDroid DS** (fork of `espi0207/mewdroid-duo`, based on `zwaetschge`'s `mewgenics-android`). Tested and tuned on **AYN Thor Pro (12 GB RAM, Snapdragon 8 Gen 2 / Adreno 740)** running at **60 fps dual-screen at ~4.5 W**.

### Steam Integration (JavaSteam / CM Protocol)
- Direct Steam sign-in from the Launcher (QR code or credentials) without needing a Web API key.
- Direct depot download of `Mewgenics.exe` and `resources.gpak` from your own Steam library, selectable by branch (**Stable** or **Beta**).
- **Steam Cloud Sync:** pre-launch pull and post-save debounced push with SHA-1 conflict checks, automatic rotating `.zip` backups, and automatic push lock when running Beta builds.
- **Live Steam Achievements:** `CMsgClientGamesPlayed` (AppID `686060`), bitmask-safe stat/achievement merging without overwriting existing progress, and persistent offline unlock queue.

### Beta & Multi-Version Support
- SHA-256 indexed Lazy JIT cache (`user/jit_cache/<sha256>/`) so game updates and Beta builds coexist cleanly.
- Dynamic AoB / RTTI pattern scanning (`runtime/src/mew_scan.c`) with safe fallback across binary versions.
- Isolated game and save profiles for **Stable** and **Beta** branches.

### Dual-Screen Experience & Physical Controls (AYN Thor)
- Complete visual redesign: **MewDroid DS!** branding with dual-screen cat artwork, hand-drawn torn-paper Mewgenics-style Launcher, adaptive DS icon, and 60 fps DS-landing loading animation.
- **Native Clean Top HUD (`Sin HUD arriba`):** hides redundant top-screen combat bar, status bar, and turn order via the engine's native `TacticsTest+0xb4` flag (zero zoom/cropping).
- **In-Game DS Config Hub (⚙️):** replaces the bottom-bar achievements icon with a live mid-combat config overlay:
  - Live customizable 4-way D-Pad combat shortcuts (defaults: `▲ Move`, `▼ Abilities`, `◀ End Turn`, `▶ Basic Attack`), cleanly isolated from top-screen D-Pad input while selecting actions and automatically handed back while aiming.
  - **Right-Stick Aim (`Stick der. apunta`):** live toggle swapping Right Stick ↔ Left Stick so you can aim on the top screen with your right thumb while navigating the bottom screen with the D-Pad.
  - Live toggles for Clean Top HUD, Combat Auto-Zoom, Camera Zoom + / −, Steam Achievements & Cloud HUD, and Panel Visual Settings.
- Cleaned up Trackpad overlay (touch pad + Left/Right Click only).
- Fixed End Turn (`F5`) across real Steam account profiles, added exact engine-computed mana regen (`+X`) on the End Turn banner, and upgraded passives contrast/readability.

### Snapdragon 8 Gen 2 / Adreno 740 Foundations
- Synced 60 Hz refresh rate when the second display is active (120 Hz unlocked in single-screen mode).
- Persistent GLES shader binary cache (`GL_OES_get_program_binary`), dynamic memory profile, and `APerformanceHintManager` (ADPF).

## MewDroid Duo 0.4.3
- **Fix: long-press the icon → Options did nothing** (issue #2). The shortcut was declared in a resource file where Android does not fill in the app id, so it pointed at an app that does not exist, with any launcher. The app now creates the shortcut itself when it starts; it opens the start menu even with "Open the game directly" on, and with the game still open.
- **Performance hints (Android 13 and newer).** Every frame the game thread tells Android how much CPU it used against the time a frame may take (1 s / frame cap), through the system's hint API for games. Phones keep the clock low unless something asks: in a report from a POCO M3 Pro the game thread was 92-99 % busy with its fast cores at 1788 of 2200 MHz, sometimes 985, and no heat. Where the phone supports hints it can now raise the clock while a fight is behind. Not measurable on an AYN Thor, whose CPU profile caps the clock; the `[hint]` line in the log says whether it is on. `W64_NO_HINT=1` turns it off.
- Two more of the game's hottest little functions run on the host: the lookup in its string-keyed hash maps (568 call sites; it scanned 16 bytes at a time with SSE instructions that take several on ARM) and `memcmp`. Both checked against the game's own code run on a PC (160,000 lookups, 400,000 comparisons: no difference). The gain is small, about a point of the game thread in a fight.
- The frame limiter's wait sleeps once and spins at most 0.2 ms, instead of SDL's 1 ms steps plus a spin as long as the worst oversleep seen.
- The log has a `[turno]` line with the time each unit's turn starts, so a report shows how long turns take.
- Tried and left out: `update_rate 30` with the 30 fps cap. It would cut the game thread's work by a third (66 → 46 % of a core on the Thor), but the game's logic moves in fixed steps, so everything ran at half speed (enemy turns took twice as long).

## MewDroid Duo 0.4.2
- A little less CPU in fights: the game's `malloc` and `free` run directly on the host instead of going through translated code and the import bridge, and each thread keeps small freed blocks for reuse (up to 256 KB). In the same fight on an AYN Thor (lowest CPU profile, 30 fps cap) their share of the game thread went from ~12 % to ~4 %, and the thread's total load from about 74 % to 70 % of a core.
- **Performance report fix: the profiler's list for the game thread was misleading.** Between two calls out of the game it kept naming the function that made the last one, so `free` and `malloc` (0x140d4cb24, 0x140d6d1f8) could show up with more than half of the time. It now reads the thread's real program counter, and names the port's and the system's own functions too ("host …").
- The `[perf]` line also says how much of the game thread's time is spent in the kernel, and how many memory pages a frame had to come back from swap (or from a file, while loading).

## MewDroid Duo 0.4.1
- One screen is fine: MewDroid Duo runs on any ordinary Android phone, tablet or single-screen handheld. The second screen is only an extra for devices that have one (the README now says so at the top).
- **Performance report** (More options → Diagnostics, off by default), so a slow device can be looked into without ADB. With it on, `runtime.log` gets, every 5 s, a `[perf]` line (frame rate; whether the cap, the CPU or the GPU holds it back; how busy the game thread is; the whole process's CPU; time waiting on the driver; which cores the game thread ran on and their clock) and a `[diag]` line (Android's thermal state, free memory, the game's memory in RAM and in swap). It also turns on the runtime's sampling profiler (`W64_PROF`, now with a separate list for the game thread) and the import call counts (`W64_GLSTAT`). **Export log** sends all of it; the header names the chip, the RAM, the frame cap and whether the report was on.
- Profiler fix: game code called back from inside an import (SDL_RunApp runs the whole game loop) was counted as time in that import, so the game thread showed up as "SDL_RunApp". Its own functions now show.
- Tried and left out: turning off the game's `texture_compression` (the port decodes DXT back to RGBA8 anyway) loads a fight a little faster on an AYN Thor but keeps ~1.2 GB more in memory, too much for phones with 6 GB; `texture_scale_small 0.5` saves only ~170 MB; a sleep-then-short-spin replacement for SDL_DelayPrecise changed nothing measurable (the game thread really is busy: ~75 % of a fast core in a fight at 30 fps on the Thor's lowest CPU profile).

## MewDroid Duo 0.4.0
- **Passives on the panel**, each in its own slot with the game's drawing, on the map and in fights; tap one to read it.
- **End turn from the panel works on a new installation**: the app gives the game's End turn action a key (F5) on the first start if it has none. The button greys out while the game would not take it.
- Fix: retired cats were worked out from the wrong byte of the save. The panel now reads what the game uses (the flag behind the crown before the name), live; in a long save this moved dozens of cats between "Ready for adventure" and "Retired". "Ultra retired" follows the game's rule for defending the house too.
- Strays still outside are marked as such ("Stray, outside the house") and can still go on an adventure.
- Fix: after coming back from another app on the adventure map, the panel could stay in the last fight and show its numbers (a stat raised for that fight, the abilities from before levelling up) instead of the real ones.
- Fix: items defined as a variant of another (the tutorial's stick, cursed and irradiated items, 29 in all) were missing from the panel.
- Fix: the abilities a cat was born with (what its kittens inherit) were listed as if it could use them; a newly learnt ability shows on the map.
- **The second screen works in the Lazy JIT build**, the one that carries nothing from the game. The app makes its drawings and texts on the device from your `resources.gpak` (`panelkit/`, Rust); no PC step.
- **The whole game is translated before the first start**, once, with a progress bar (~55,500 functions). The translated code is faster too: XMM registers live in variables, calls, switches and division are inline, and calls out of the game look up no thread-local storage. At the 30 fps cap on an AYN Thor it takes about the same CPU as the AOT build.
- **No more drop to 8 fps on your turn.** On an AYN Thor with the lowest CPU profile, version 0.3.7 fell to 8 fps whenever it was the player's turn. It now holds the 30 fps cap, on your turn and on the enemies'. The first minute after loading a fight still runs at 24-27 fps.
- Translator fixes: the overflow flag of shifts by one; a test against the real instructions (400,000 snippets of the game, 392 kinds) finds no difference.
- Loading screen with the logo instead of a black screen.
- A black screen under the panel stops what was on that display (a front end with an animated wallpaper kept drawing unseen and heated the device).
- Its own app id, so it installs next to the original port.
- Fix: importing a PC save failed on Android 13 and older ("Invalid save database"): the game's tables are STRICT, which the system's SQLite there cannot read. The save is now checked on a copy and stored byte for byte.
- Fix: exporting a save could leave an empty file if Android closed the app while the file picker was open.
- After going to another app and back in the middle of a fight, the panel still knows each cat and the abilities already used.
- The panel shows only what the game itself says (`docs/second-screen.md`): when a fight, an event or the house starts and ends, the turn order, who is a boss, the stats, health and rooms.
- Fix: the basic attack and Move stay greyed out once used, and come back if something in the game gives them back.
- Fix: the panel could end a fight with enemies still standing, and show an injured cat as fallen.
- Fix: health and mutation were swapped in the room sheet.
- Every enemy with a portrait in the game has it in the panel, including bosses and champions.
- Fix: on a new installation, or with several saves, the panel could read a save other than the one being played.
- Fix: the end-of-fight summary came out without cats if the panel had dimmed.
- The end-of-fight summary closes by itself, and breaking a rock no longer counts as a kill.
- Optional companion panel on a second display, in the game's language: English, Spanish, French, German, Italian, Portuguese or Russian (`docs/second-screen.md`). It uses the game's own translation, and its Cyrillic font for Russian.
- The panel is drawn with the game's own art: attack plates, collar tags, paper signs and animated cats (`panel-web/DESIGN.md`).
- The panel follows the ability the game has selected (read from `PlayerBrain`), so cancelling with B or Esc, or picking an ability on the top screen, shows below too. Cancel no longer sends Esc when nothing is selected (that opened the pause menu). Items use the key of their type (weapon 2, trinket/food 3); self-use items get the second press the game needs.
- Items show how many uses they have left (ability +0x38, read live), with a tag like the game's.
- Self-cast abilities (Play Dead, Burgeoning Barrier…) ask for confirmation: the first press arms them (read from `PlayerBrain+0x3f8`) and the panel shows Use / Cancel; Cancel disarms them without opening the pause menu. An ability the game refuses (no target in range) returns to the cards.
- Buttons in the aim view only react if the finger went down on them: the click that follows a tap on a card no longer picks the button that appears under it.
- Each ability card takes the colour of its class (collarless ones in grey, borrowed ones in their own class colour).
- On the adventure view, a cat is shown as fallen only if its current health is 0, not because it fell in the previous fight.
- `tools/save_lab.py`: copies a save and edits it for tests (item uses, ability slots).
- Downed cats show how many hits their body can still take ("Body 2/3", the number on the game's skull: the corpse status at `Character+0xe78`, stacks at +0x5c). A cat whose body is destroyed is shown as dead, in the team strip, the end-of-fight summary and the adventure view.
- Once-per-battle and once-per-turn abilities (54 and 73 of them, read from their own text) grey out after use with "Already used this battle/turn". The game does not mark them in memory, so the panel follows its log ("Trigger Ability <id>").
- Warning when a downed cat's body can take only one more hit, and its bar turns red.
- All of a cat's injuries are shown, not just the last one: the save keeps their sum in the third stat block.
- Empty item slot when a cat carries no usable item.
- The dimmed panel no longer shows a text.
- Fix: a downed cat's skipped turn could give its name to another unit (end-of-fight summary showed "Bisso 0/36"), and the summary could leave out cats the memory scan missed.
- Statuses (poison, bruise, brace…) with the game's own icons and numbers: next to the turn order for the cat that plays, on the enemy's page and over each cat in the team strip. Tap the row to read what each one does. They are read live from the status list at `Character+0xe78`; which icon goes with each comes from the game's own table.
- New name and look, MewDroid Duo: own logo (a cat whose two panels are the two screens), adaptive icon and start menu. It sets the game's language (the menu follows it) and the 30/60 fps cap in `settings.txt`, the second-screen panel and "Open the game directly"; a long press on the icon, then Options, always shows the menu. Works with a gamepad. New Spanish texts. The app id is unchanged, so data and saves stay.
- First run: the chosen language is kept (without `prev_steam_language` the game went back to English).
- Fix: the system bars stayed over the game when the previous window had hidden them (Android 13).
- Faster start-up: the small-block free quarantine is per thread now; one shared lock made HeapFree a quarter of the CPU while ~24 loader threads ran. The title screen comes up about 3 s sooner on the Thor (19.8 s vs 23 s, three runs each) and one of the two frozen stretches is gone.
- The panel no longer shows a warning on top of the end-of-fight summary.
- `tools/save_lab.py`: `--objeto` and `--lesiones` for test saves. `setprop debug.mew.registro 1` copies the game lines the panel receives to runtime.log.
- Panel requests for the adventure box expire when there is no box; a late one could close the game in the morning.
- Guard against a null pointer read when the adventure box picks up a cat at the end of the night.
- The game gets the same window and GL context back when it recreates its window (Android allows only one).
- `SDL_GetWindowSizeInPixels` is cached within a frame.
- Mods in `files/game/mods/` are passed to the game with `-modpaths`.
- The logs of the last five sessions are kept.

## 0.3.7 — 2026-12-10
- **Qualcomm Adreno Battle-Turn TBO Stall Fix (Issue #12):**
  - `runtime/src/gl_es.c`: Restricted the `v0.3.5`/`v0.3.6` `glBufferData(GL_TEXTURE_BUFFER, ...)` → `glTexBuffer` re-attach workaround strictly to ARM Mali GPUs (or drivers that reject initial `glTexBuffer` with `0x501`/`0x502`).
  - On Qualcomm Adreno (e.g. Adreno 840 / Snapdragon 8 Elite, Adreno 7xx/6xx), `glBufferData` on `GL_TEXTURE_BUFFER` now passes straight through without invalidating the TBO descriptor or triggering driver flushes on every turn-overlay update, while preserving 100% of the Mali-G52/G57 fix (#9).

## 0.3.6 — 2026-12-10
- **Mali-G52/G57 Per-Texture-Unit TBO Tracking Fix (Issue #9):**
  - `runtime/src/gl_es.c`: Tracked `glActiveTexture` (`GL_TEXTURE0..31`) and replaced the single global `g_bound_tbo_tex` scalar with a per-unit `g_bound_tbo_tex[32]` array.
  - Fixes a `v0.3.5` regression where `es_glBufferData(GL_TEXTURE_BUFFER, ...)` restored a TBO handle from a *different* texture unit onto the currently active texture unit, causing intermittent screen glitches and lighting shifts during gameplay on Mali-G52.
  - Also records TBO links before the `texbuf_is_seen` fast-path return in `es_glTexBuffer` so re-bound TBO buffers stay tracked with zero `glGetError()` overhead.

## 0.3.2 — 2026-12-09
- **Mali-G57 / Valhall `glTexBuffer` regression fix & Steam `1.1` shader hardening:**
  - `runtime/src/gl_es.c`: `glTexBuffer{,ARB,EXT,OES}` and `glTexBufferRange{,EXT,OES}` now execute
    directly first (matching `v0.3.0` behavior on drivers such as Mali-G57 MC2 where pre-binding
    `GL_TEXTURE_BUFFER` could corrupt `bitmap_atlas_info`); only if the driver rejects an unbound
    handle with `GL_INVALID_OPERATION` (`0x502`) and `!glIsBuffer(buf)` is the buffer materialized
    via `GL_ARRAY_BUFFER` (`0x8892`) and retried once with diagnostic logging.
  - `runtime/src/glsl_xlate.cpp`: Generalized `rewrite_for_mali()` to split **all** `mat2x4`
    inter-stage varyings (in any `struct` or standalone `in`/`out`) into plain `vec4` pairs and log
    a warning if any `mat2x4` varying remains in emitted ESSL — protecting against Steam `1.1`+
    shader changes on ARM Mali Valhall GPUs.
- **1-Tap Export Log (GitHub) via Android SAF:**
  - Added **Export Log (GitHub)** / **Log für GitHub exportieren** (`ACTION_CREATE_DOCUMENT`) with
    a diagnostic header (APK/mode, device/ABI, render resolution, active GLES renderer) and
    teardown-spam filtering, localized in English and German.

## 0.3.1 — 2026-12-05
- **Mali `glTexBuffer` fix (Issues #3 & #7, credit: `LukeValen`):**
  - OpenGL ES 3.2 on ARM Mali strictly rejects `glTexBuffer` / `glTexBufferRange` with
    `GL_INVALID_OPERATION` when passed a bare `glGenBuffers()` handle that has never been bound
    with `glBindBuffer(GL_TEXTURE_BUFFER, buf)` yet (desktop GL accepts it).
  - `runtime/src/gl_es.c` now intercepts `glTexBuffer{,ARB,EXT,OES}` and
    `glTexBufferRange{,EXT,OES}` and materializes any unbound buffer object via `glBindBuffer`
    first, restoring full texture-buffer rendering on Mali GPUs alongside the `0.2.4` shader fixes.
- **Full English + German Launcher Localization (Issue #7):**
  - Added Android string resources in English (default, `res/values/strings.xml`) and German
    (`res/values-de/strings.xml`) across `Launcher`, `GameImporter`, and `SaveManager` so the app
    automatically matches the device language.
  - Added a one-tap **Clear JIT cache** button in the Lazy JIT launcher.

## 0.3.0 — 2026-12-04
- **Clean-Room On-Device Cranelift ARM64 Lazy JIT (`--lazy` / `W64_LAZY_JIT=1`):**
  - Added a clean-room Rust `jit/` crate (`iced-x86 1.22` + `cranelift-codegen 0.138`) that decodes
    and JIT-compiles functions directly from the user's own `Mewgenics.exe` on-device to native
    ARM64 machine code — **zero lifted game code** in the APK (`libmain.so` shrinks from ~78 MB to
    ~12 MB, allowing clean-room APK distribution with zero copyrighted game bytes).
  - **Dynamic Win64 PE Import Binding:** Resolves all 456 PE imports at load time directly from
    `Mewgenics.exe`'s Import Directory (`DataDirectory[1]`), removing the single-SHA-256 build lock
    so any Win64 Steam update of `Mewgenics.exe` can run.
  - **Persistent ASLR-safe On-Device Code Cache:** Compiled functions are cached in
    `user/jit_cache/mewjit-v1-aarch64-<sha16>.bin` and reloaded across restarts in ~200 ms
    (7,578 cached functions reloaded in 191 ms on Galaxy Tab S8 Ultra; 100–120 FPS).
  - **Mega-Function Chunking & C++ EH Support:** Functions > 1,024 instructions (such as 256 KB C++
    static initializers) are cleanly chunked with lazy `SE_TAIL_PENDING` transitions while preserving
    Win64 `.pdata` C++ exception-handling landing pads across chunks.
  - **Hot Host Overrides Preserved:** `stb_dxt` and `miniz` native C overrides remain active on
    matching Steam builds via `w64_jit_skip_va`.
  - **Launcher UI:** Displays `Clean-Room Lazy JIT für Android (v0.3.0)` and live on-device
    `JIT-Cache` size; validates any Win64 PE32+ `Mewgenics.exe` on import.
  - **Expert AOT Mode Intact:** Classic static C recompilation (`tools/build.sh /game/Mewgenics.exe`)
    continues to work unchanged alongside `--lazy`.

## 0.2.4 — 2026-12-04
- **SteamFriends018 crash fix (Issue #5):** Fixed an off-by-one in the `ISteamFriends` vtable stub
  where `GetFriendCount` (`#2`) returned `1` instead of `0` and `GetFriendPersonaName` (`#6`)
  returned `NULL`, causing a reproducible null-pointer `SIGSEGV` once the game queries Steam
  friends.
- **Mali-G615 / Dimensity 8300 white-screen fix (Issues #2 & #3):** Split `mat2x4 color_xform`
  inside `struct vertex` into two `vec4` varyings and enabled SPIRV-Cross I/O block flattening
  (`force_flattened_io_blocks`) so no `struct` or non-square matrix varyings cross the VS→FS
  boundary on ARM Mali Valhall drivers; also guarded `log2(0)` in `mip_level()`.
- **Clean `:game` process isolation & crash diagnostics (Issue #6):** `MewActivity` now runs in its
  own `:game` process and always terminates cleanly on exit so relaunching never collides with a
  stale `0x140000000` mapping; if the game exits unexpectedly, the launcher now shows a clear note
  pointing to `user/runtime.log` instead of looking like missing game files.

## 0.2.3 — 2026-12-02
- **Caves crash fix (Mali / Dimensity & all OpenGL ES drivers):** `GL_RGBA16F` HDR framebuffers in
  Caves were created with desktop-style `GL_UNSIGNED_BYTE` type, which OpenGL ES rejects with
  `GL_INVALID_OPERATION` (`0x502`), leaving an incomplete FBO (`0x506`) that crashed Mali drivers
  before battle. Float textures (`RGBA16F`, `RGBA32F`, `RGB16F`, `R/RG16F/32F`) and float
  renderbuffers now use valid ES types/caps and MSAA sample clamping; `uniform sampler2D noise`
  (renamed to `_noise` by SPIRV-Cross in Caves godrays & vignette shaders) is now resolved cleanly.
- **Smoother rain & battles:** Eliminated per-blit `glGetIntegerv`/`glGetError` pipeline stalls on
  non-MSAA framebuffers, added a 16 MB warm cache in the memfd arena to prevent `fallocate` +
  page-fault stutter on transient particle/combat buffers, and added a 1280 px Performance render
  preset alongside 1920 px Standard and Native resolution.
- **PC Save Import & Export:** Import `.sav` files from Steam (`steamcampaign01..03.sav`) into any
  slot right in the launcher (with automatic backup & `owner_steamid` alignment), plus export back
  to PC.
- **Easy Right-Click & Middle-Click (Tactical View):** Added a compact draggable/collapsible
  floating `R` / `M` helper pill (tap `R` for one-shot right-click, long-press `R` to lock; tap `M`
  to toggle middle-click / tactical view) plus 3-finger tap for middle-click and wider 2-finger
  right-click timing.

## 0.2.2 — 2026-11-24
- DXT texture atlases are decoded to RGBA8 on every OpenGL ES driver. Drivers that expose S3TC
  (Adreno 840, Galaxy Z Fold8) showed battles without floor and with broken scenery, because the
  game allocates compressed atlases with `glTexImage3D`, which ES does not allow.

## 0.2.1
- "Save and Quit to Desktop" exits cleanly (two CRT atexit thunks were missing from the lift).
- x87 control-word instructions of the CRT are handled.
- Game data is also found in the app's OBB folder (`Android/obb/ch.plum.mewgenics/`).

## 0.2.0
- Renders at up to 1920 px width and lets the compositor scale (storage/inventory screens 22 → 60+
  fps on a 2960×1848 tablet); launcher option for full resolution.
- Reliable finger drags (cats, items, collars), first tap previews / second tap confirms.
- Relaunching from the home screen returns to the running game.
- Short-lived game threads free their memory.
- Lifter: functions after `ret`/`int3` padding are found (fixed a crash in the first battle).

## 0.1.0
- First Android build: boot, menus, saves, map, first battle; low-memory profile and memfd arena so
  the game stays under vendor memory limits; GLSL 150 → ESSL translation; DXT decode; touch → mouse.
