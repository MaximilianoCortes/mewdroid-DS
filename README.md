<img src="docs/images/logo.png" alt="MewDroid Duo: a cat with two screens" width="112" align="left">

# MewDroid Duo: Mewgenics for Android

**An unofficial port, with an optional second screen. Bring your own copy of the game.**
<br clear="left">

MewDroid Duo runs the PC version of **Mewgenics** on Android (arm64) with its own small Win64 runtime, SDL3 and OpenGL ES — no
emulator, no Wine, no Box64. On devices with two displays, such as the AYN Thor, the other screen shows your cards, the
turn order and your cats, and you can play from it ([`docs/second-screen.md`](docs/second-screen.md)).

> **One screen is fine.** It runs on any ordinary Android phone, tablet or single-screen handheld. The second screen is
> only an extra for devices that have one: without it the game plays exactly as in the original port, nothing is missing
> and nothing needs setting up.

It is a fork of zwaetschge's `mewgenics-android`, which did the port itself: the runtime, the recompiler setup and the
JIT (the original repository is no longer on GitHub). Without that work this project would not exist.

<img src="docs/images/duo-play.webp" alt="A fight on an AYN Thor: a card is picked on the bottom screen and aimed on the top one" width="540">

[Video, 29 seconds](https://github.com/espi0207/mewdroid-duo/releases/download/v0.4.0/mewdroid-duo.mp4)

## What MewDroid Duo adds

- **A second screen you play from.** In a fight it shows the cards of the cat whose turn it is, with cost, description and
  whether it can be used; tap one, pick the target above, or cancel. It also has Move, End Turn, the item, the turn order,
  passives and statuses.
- **It is live, and it comes from the game.** Health, mana, stats, turn order and events are read from the running game, not
  guessed from the picture. If the game does not give a value, the panel leaves it out.
- **More than fights.** Your team on the adventure map, what each event option can do and which cat takes it, the summary
  after a fight, and the cats at home, which you can drag into the adventure box.
- **Seven languages:** English, Spanish, French, German, Italian, Portuguese and Russian. The panel follows the game's
  language and uses the game's own translation.
- **No more drop to 8 fps on your turn.** On an AYN Thor with the lowest CPU profile, version 0.3.7 of the original port fell
  to 8 fps whenever it was the player's turn. Version 0.4.0 holds the 30 fps cap there. The first minute after loading a
  fight still runs at 24–27 fps.
- **A start menu** with the language, the frame-rate cap and a switch for the second screen, usable with a gamepad.

Two modes are supported:
- **Clean-Room Lazy JIT (`--lazy`, default / recommended, the APK in Releases):** A small Rust translator (`iced-x86` +
  **Cranelift**) turns **your own** `Mewgenics.exe` into ARM64 code on the device. The whole game is translated once,
  before the first start, with a progress bar (half a minute on an AYN Thor with a low CPU limit) and kept in
  `user/jit_cache/`. The APK (6 MB) contains **no game code and no game assets**.
- **Expert AOT Static Recompilation:** Translates `Mewgenics.exe` to C ahead of time with `pcrecomp`
  and compiles natively with the Android NDK on your own machine (for `1.1.21239`).

**Nothing from the game is distributed here.** You supply `Mewgenics.exe` and `resources.gpak` from
**your own** Steam copy on the device. Mewgenics is © Glaiel Games / Edmund McMillen and Tyler
Glaiel; this project is not affiliated with or endorsed by them.

*Deutsche Version: [README.de.md](README.de.md)*

## Screenshots

Taken on an AYN Thor. The save was edited to show four high-level cats.

<table>
  <tr>
    <td width="50%"><img src="docs/images/panel-cards.jpg" alt="Ability cards of a Tank; the ones without enough mana are greyed out"><br><sub>Cards in the colour of the cat's class. What it cannot pay for is greyed out</sub></td>
    <td width="50%"><img src="docs/images/panel-aim.jpg" alt="Aiming Prayer: cost, mana left and Cancel"><br><sub>Aiming: the mana you will have left, and Cancel</sub></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/images/panel-enemy.jpg" alt="Enemy turn: what the enemy does and the health of your team"><br><sub>The enemy's turn: what it does, and how your team is</sub></td>
    <td width="50%"><img src="docs/images/panel-battle-over.jpg" alt="Summary after a fight: each cat with its health, kills and abilities used"><br><sub>After a fight: how each cat came out of it</sub></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/images/panel-event.jpg" alt="An event: the cat that takes it and its options"><br><sub>An event: who takes it and each option, with the stat it checks and what can happen if the game has any</sub></td>
    <td width="50%"><img src="docs/images/panel-home.jpg" alt="The house: the adventure box and all the cats with their stats"><br><sub>At home: the adventure box and every cat with its stats</sub></td>
  </tr>
</table>

<img src="docs/images/duo-map.jpg" alt="The adventure map above and the team below" width="620">

The same panel with the game in Russian, German and French:

<img src="docs/images/panel-languages.jpg" alt="The ability cards in Russian, German and French" width="900">

<img src="docs/images/start-menu.jpg" alt="Start menu: language, frames per second, second screen, open the game directly" width="620">

## Status

Playable. Verified on device: boot, menus, saves, the tutorial battle, map events, inventory,
boss fight, the house (breeding, End Day / night / next day, kittens), adventures with class
collars and equipment, suspend/resume, "Save and Quit". Details and evidence: [`port/RECOMP_STATUS.md`](port/RECOMP_STATUS.md).

| Device | GPU | Result |
|---|---|---|
| AYN Thor (Android 13, two screens) | Adreno 740 | 30 fps cap, also with the lowest CPU profile; tested with MewDroid Duo |
| Galaxy Tab S8 Ultra (Android 16) | Adreno 730 | 60–120 fps, reported by the original port |
| Galaxy Z Fold8 (Android 17) | Adreno 840 | 120 fps, reported by the original port |

Requirements: arm64 Android 10+, OpenGL ES 3.1, ~8 GB RAM or more (the game uses ~3.5 GB with the
built-in low-memory profile), ~6 GB free storage for the game data.

## Build

### Option A: Clean-Room Lazy JIT APK (recommended, no EXE needed at build time)

Or download the prebuilt clean-room APK from [GitHub Releases](../../releases) — it contains zero
game code and works with your Steam `Mewgenics.exe` on-device.

```sh
git clone <this repository> mewgenics-android && cd mewgenics-android
docker build -t mewgenics-build docker/                     # Rust + NDK + Android SDK
docker run --rm -v "$PWD":/w mewgenics-build tools/build.sh --lazy
```

This compiles `jit/` and `panelkit/` (`libmewjit.a`), links `libmain.so` (no lifted code), and writes
`out/MewDroid-Duo-<version>.apk`.

### Option B: Expert AOT Static Recompilation (requires Steam build `1.1.21239`)

You need the Steam build the AOT lift settings target: `Mewgenics.exe` **1.1.21239**, SHA-256
`4127cd6a792ae528bca6f65a8873dd61789591937d87656c2b586a5e30eb77ea`, Docker, and ~20 GB of disk.

```sh
docker run --rm -v "$PWD":/w -v "/path/to/steamapps/common/Mewgenics":/game:ro \
  mewgenics-build tools/build.sh /game/Mewgenics.exe
```

`tools/build.sh` fetches the pinned third-party sources (`tools/fetch_deps.sh`), catalogues and lifts
the executable to C (`gen/`, ~56,000 functions), compiles everything for arm64 (30–60 minutes the
first time) and writes `out/MewDroid-Duo-AOT-<version>.apk`. To sign with your own key set
`MEW_KEYSTORE`, `MEW_KEYSTORE_PASSWORD`, `MEW_KEY_ALIAS`, `MEW_KEY_PASSWORD` (pass them with `-e`).

## Install and play

1. Install the APK from [Releases](../../releases), or your own: `adb install -r out/MewDroid-Duo-<version>.apk`. It has its
   own app id, so it lives next to the original port and does not touch its data.
   It is also in [Recompa](https://recompa.app), and [Obtainium](https://github.com/ImranR98/Obtainium) can install it
   and keep it updated: add `https://github.com/espi0207/mewdroid-duo` as an app.
2. Put `Mewgenics.exe` and `resources.gpak` (5.1 GB) from your Steam folder on the device — either
   in the start menu with "Import game data" (pick the Mewgenics folder), or copy both files to
   `Android/data/io.github.espi0207.mewdroidduo/files/game/` or `Android/obb/io.github.espi0207.mewdroidduo/`.
3. Open "MewDroid Duo" and tap "Play". The first time it prepares the game from your copy (a progress bar; under a
   minute on an AYN Thor) and then builds the texture atlases (~30 s).

Touch controls: tap = click (on a battle tile the first tap previews the move, the second confirms —
the game's own hover-then-click), drag with one finger = drag (cats into the house, items),
two-finger tap = right click, three-finger tap = middle click (tactical view), Android back = Escape
(pause menu). A compact draggable/collapsible floating **R / M** helper pill (enabled by default in
More options) makes right-click (tap `R` for one-shot right click, long-press `R` to lock) and
middle-click / tactical view (tap `M` to toggle) effortless with one thumb.

The start menu speaks the language you pick for the game (its texts are in English, Spanish and German) and sets the
frame-rate cap, 30 or 60; 30 is recommended. Turn on **Open the game directly** to skip it; a long press on the icon,
then **Options**, brings it back. **More options** has the picture size (960, 1280 or 1920 px wide, or the full
display), the touch buttons, saves, game files and logs. On Android a low-memory profile is forced in `settings.txt`
(`texture_scale_big 0.5`, `curve_resolution 2.5`, smaller sound cache, no MSAA), because some vendors
kill foreground apps above ~4 GB of anonymous memory. Saves live in
`Android/data/io.github.espi0207.mewdroidduo/files/user/` and can be imported from PC (`steamcampaign01..03.sav`)
or exported from **More options**.

If the game runs slowly on your device, turn on **Performance report** at the end of **More options**, play the slow
part for a minute or two, then tap **Export log** and attach the file to an issue. Every 5 seconds it records whether the
CPU or the GPU holds the frame rate back, which cores the game ran on and at what clock, the temperature state and the
free memory, plus a sampling profile of the game thread. It is off by default and slows the game a little while on.

## How it works

- **Execution (Lazy JIT or AOT):**
  - *Lazy JIT (`jit/`, `runtime/src/w64_jit.c`):* Clean-room Rust crate using `iced-x86` and
    `cranelift-codegen` compiles x86-64 functions directly from the mapped PE image to native ARM64
    machine code: all ~55,500 of them before the first start (`pretranslate.rs`), anything new on demand. With Win64 `.pdata`
    C++ exceptions and a disk cache that works at any address.
  - *Expert AOT Lift:* [pcrecomp](https://github.com/sp00nznet/pcrecomp)'s `generate64` (pinned,
    plus [`tools/patches/pcrecomp-mewgenics.patch`](tools/patches/pcrecomp-mewgenics.patch)) turns
    every function into C; `tools/directcalls.py` and `tools/shadowcpu.py` make direct calls and
    keep the register file in locals for speed.
- **Runtime** (`runtime/src`): PE loader at the preferred base, TEB/PEB/TLS, the kernel32 surface
  the CRT and game use, Win32 GUI stubs, Steam API stubs (there is no Steam on Android),
  Win64-varargs printf, host replacements for the hottest library code (miniz, stb_dxt).
- **SDL**: the game links SDL 3.2.12 statically *with dynapi*; the runtime answers
  `SDL_DYNAPI_entry` and fills its jump table with thunks to the real SDL3 on Android.
- **OpenGL → GLES**: 3,293 generated GL thunks (Khronos `gl.xml`); GLSL 150 shaders are translated to
  ESSL 3.10 at run time with glslang + SPIRV-Cross; DXT textures are decoded to RGBA8; blit, cap and
  format differences are handled in `gl_es.c`.
- **Android app** (`android/`): launcher (data import, options) + an SDL activity; touch → mouse
  mapping with right click and drag support lives in `runtime/src/sdl_bridge.c`.

Repository layout: `jit/` clean-room Cranelift ARM64 Lazy JIT crate · `panelkit/` the second screen's art, made on the
device · `panel-web/` the second screen's page · `runtime/` Win64 runtime ·
`tools/` catalog, lift passes, generators, build scripts · `config/` per-build AOT lift settings ·
`host/` Linux debug host · `android/` the app · `docker/` build image · `port/RECOMP_STATUS.md`
status/evidence · `AGENTS.md` developer notes.

## Development

A Linux debug host (Xvfb + Mesa, desktop GL or GLES) runs the same runtime and lifted code:
`tools/build_host_deps.sh`, `tools/build_stale.sh`, `tools/hostlink.sh`, then
`GAME_DIR=/path/to/Mewgenics tools/hostrun.sh <name> <seconds>`. Debug switches (`W64_*`
environment variables: tracing, GL error checks, profiler, scripted input, frame capture) and the
device workflow are described in [`AGENTS.md`](AGENTS.md).

## License

The code in this repository is MIT licensed (see [`LICENSE`](LICENSE)): © zwaetschge for the original port, © espi0207 for the
changes in MewDroid Duo. Third-party components and
their licenses: [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md). The game, its code and its data
are not covered and remain the property of their owners.
