<p align="center">
  <img src="docs/images/mewdroid-ds-title.png" alt="MewDroid DS!" width="420">
</p>

<p align="center">
  <img src="docs/images/logo.png" alt="MewDroid DS dual-screen handheld emblem" width="160">
</p>

<p align="center">
  <strong>Unofficial Android ARM64 port of <em>Mewgenics</em> — built for dual-screen handhelds with native Steam integration.</strong>
</p>

<p align="center">
  <code>v1.0.6</code> · Clean-Room ARM64 NEON Lazy JIT · Native Steam Cloud, Depot &amp; Achievements · 7-Language Launcher · GPLv3+
</p>

<p align="center">
  <em>Leer en español: <a href="README.es.md">README.es.md</a> · Deutsche Version (upstream): <a href="README.de.md">README.de.md</a></em>
</p>

---

**MewDroid DS** runs the PC version of **Mewgenics** natively on Android (`arm64-v8a`) using a Clean-Room Rust/Cranelift ARM64 NEON Lazy JIT, a custom Win64 C runtime, SDL3, and OpenGL ES — **no Wine, no Box64, no emulator**.

> **Attribution & lineage:**
> **Based on MewDroid Duo by espi0207, https://github.com/espi0207/mewdroid-duo**, which created the live second-screen combat/campaign panel (`panel-web` / `panelkit`), ARM64 NEON JIT & GPU optimizations, and initial launcher. Both projects build upon the foundational work of **zwaetschge** (`mewgenics-android`), who engineered the Win64 runtime, recompiler pipeline, and ARM64 Lazy JIT. Without their work, MewDroid DS would not exist.

> **Tested hardware notice:**
> So far, **MewDroid DS has primarily been tested and tuned on an AYN Thor Pro (12 GB RAM, Snapdragon 8 Gen 2 / Adreno 740)**, running smoothly at **60 fps with both OLED screens active**. While it should also run on other Android ARM64 devices (including single-screen phones and tablets, where the second screen stays disabled), feedback and test reports on other hardware are welcome!

---

## Key Features

### 1. Native Steam Integration (JavaSteam / CM Protocol)
- **Sign in directly from the Launcher** (QR code or Steam credentials — no Web API key required).
- **High-speed direct game download by branch (`v1.0.3+`):** download or update your legally owned `Mewgenics.exe` and `resources.gpak` straight to the handheld using **16 parallel workers across 4 CDN clients** with automatic server failover and lock-free positional I/O, choosing between **Stable** and **Beta** branches.
- **Steam Cloud Sync with Anti-Wipe Guard:** pre-launch pull-only check, post-save debounced push (`%WinAppDataRoaming%` canonical Auto-Cloud path + `CompleteAppUploadBatchBlocking`), interactive conflict dialog with automatic rotating `.zip` backups, and **automatic push lock on Beta builds**.
- **Live Steam Achievements:** announces `CMsgClientGamesPlayed` (AppID `686060`), awaits server-confirmed `ClientStoreUserStatsResponse`, merges achievement bitmasks safely without overwriting existing progress, and queues offline unlocks persistently.

### 2. Dual-Screen Experience, AMOLED Profiles & Physical Controls (AYN Thor)
- **Hand-drawn Mewgenics-inspired Launcher & Loading Scene:** torn-paper menu styling in **7 languages** (English, Español, Deutsch, Français, Italiano, Português, Русский), gamepad-navigable UI, and a 60 fps DS-landing loading animation.
- **Granular Bottom-Screen AMOLED & Power Profiles:** pure black `#000000` AMOLED background **ON by default**, with instant switching between **Normal**, **AMOLED**, **Eco AMOLED**, and **Custom** — letting you independently tune pure black background, passive polling interval (`150 ms` / `320 ms` / `700 ms`, waking in ~45 ms on any touch/button), and quick idle dim seconds (`Never` / `10 s` / `15 s` / `30 s` / `60 s`) **without ever overriding your console brightness slider**.
- **Native Clean Top HUD (`Sin HUD arriba`):** hides the redundant bottom combat bar, status bar, and turn order on the top display via the engine's native `TacticsTest+0xb4` flag — zero cropping, zero fake zoom, working across both **Stable (`1.1.21239`)** and **Butch Jobs (`1.2.21765`)**.
- **In-Game DS Config Hub (⚙️):** live overlay usable mid-combat with customizable 4-way D-Pad combat shortcuts, Right-Stick Aim toggle, Clean Top HUD, Combat Auto-Zoom, Camera Zoom + / −, Panel Power Profile switcher, Steam Achievements & Cloud HUD, and Panel Visual Settings.
- **Clean dedicated Trackpad** + **Real End Turn (`F5`) with exact Mana Regen** + **Lid-Close Auto-Pause & Power-Save**.

### 3. ARM64 JIT, GPU & Battery Optimizations (Zero Visual Compromise)
- **ARM64 NEON Lazy JIT:** 90+ SSE/SSE2 packed instructions lowered natively to ARM64 NEON, direct call linking, compare-branch fusion, LSE atomics, vectorized `REP STOS`/`MOVS`, and SHA-256 indexed per-build cache (`user/jit_cache/<sha256>/`).
- **50% Less GPU Work in Fights + TBDR Bandwidth Savings:** 16-bit (`RGBA16F`) floor lighting, 4,600+ redundant GL calls/frame eliminated via `gl_state.c` + `gl_es.c` bind-state caching (`glUseProgram`/`glViewport`/`glScissor`/`glBindTexture`/`glBindBuffer`/`glBindFramebuffer`), Adreno/Mali `glInvalidateFramebuffer(GL_DEPTH, GL_STENCIL)` tile discard before swap, self-tested hardware S3TC/DXT5 (`gl_s3tc.c`), Adreno staging buffer `glBufferSubData`, persistent GLES shader binary cache, and optional **Picture detail** & **Light effects** settings.
- **Native ARM64 Hot-Path Replacements & Zero-Waste Idle Loops:** `libtess2` polygon tessellator, `libdeflate 1.25` zlib decompression, NEON DXT5 compression, host audio mix + silence/unity/straight-stereo fast paths, lock-free small-block pool, lock-free `SDL_GetPerformanceCounter`, 256 KB sequential readahead, per-object `CLOCK_MONOTONIC` condvars, ADPF (`APerformanceHintManager`), C-side FNV-1a panel deduplication, 0 Hz idle bottom-panel timers, paused hidden touch-pill timer, and 0.2 Hz idle Steam callback polling.

---

## Roadmap

- **`v1.0.0` (Completed):** First playable milestone — full MewDroid DS rebrand, Steam integration (Depot download, Cloud, Achievements), Beta branch support, native Clean Top HUD, and live in-game DS Config Hub.
- **`v1.0.1` (Completed — QoL + Steam Cloud Reliability):** Comprehensive Steam Cloud fix (`%WinAppDataRoaming%` path, `CompleteAppUploadBatchBlocking`, `FlushFileBuffers`/`-journal`/rename commit hooks, WAL snapshots & offline save migration), manual *Sync Cloud Now* with interactive conflict dialog, local `.zip` save backup export/restore, and lid-close auto-pause/power-save.
- **`v1.0.2` (Completed — Power Efficiency & Anti-Wipe):** Per-object `CLOCK_MONOTONIC` condvars, zero busy-waits, 70% less `SDL_DelayPrecise` spin, selective hardware S3TC, throttled `mew_housecat_hook`, vectorized JIT `REP STOS`/`MOVS`, first-launch Cloud anti-wipe protection, and server-confirmed Steam Achievements sync.
- **`v1.0.3` (Completed — Upstream 0.6.1 Sync, 16-Worker Steam Downloader, 7-Language UI, Granular AMOLED Profiles & Persistent Signing):** Full sync of upstream ARM64 NEON JIT / GPU / runtime optimizations (`mewdroid-duo` up to `0.6.1`), Adreno TBDR depth/stencil discard, extended GL state cache, 0 Hz idle bottom-panel timers, 16-worker 4-CDN Steam Depot Downloader, complete 7-language start menu, granular AMOLED/Eco profiles, GPLv3+ compliance, and persistent release signing for seamless Obtainium updates.
- **`v1.0.4` (Completed — Deep System Audit, Full Butch Jobs 1.2.21765 Parity & Zero-Waste Runtime):** Full dynamic `mew_build` panel/HUD compatibility for Butch Jobs `1.2.21765`, unlisted Beta JIT crash guard, deterministic sorted mod loading, GLES `glBindTexture`/`glBindBuffer` bind cache, lock-free `SDL_GetPerformanceCounter`, zero-alloc FNV-1a panel dedup + combat idle backoff, 25× fewer idle Steam CM3 wakeups, zero hidden touch-pill wakeups/GC churn, and ~6–8 MB loading bitmap RAM reclaim.
- **`v1.0.5` (Completed — Regression Fix, FBO Bind Cache & Audio DSP Fast Paths):** Resolved `glDeleteProgram`/`glLinkProgram` export collision so persistent GPU shader binary caching + `gl_state` invalidation always run deterministically, added GLES `glBindFramebuffer` bind-state cache, unity-gain/muted-bus/straight-stereo fast paths in `mew_natives.c`, and 3× fewer render-thread thermal Binder IPCs.
- **`v1.0.6` (Current — Save Loading Fix, Centered Cat Paws & No-Scroll Setup UX):** Fixed `ISteamUser::BLoggedOn()` returning `0` on boot + early `W64_STEAM_ID` env fallback so downloaded Steam Cloud saves always load, replaced off-center paw vectors with mathematically centered `(12, 12)` geometry + uniform `86 dp` steppers, and compacted the left panel when game files are missing so Steam Download & Import buttons are 100% visible without scrolling.

---

## Install and Play

1. Install `MewDroid-DS-1.0.6.apk` from [Releases](../../releases) (or track updates via **Obtainium**):
   ```sh
   adb install -r out/MewDroid-DS-1.0.6.apk
   ```
   - **Obtainium & seamless updates (`v1.0.3+`):** Starting with `v1.0.3`, official Releases are signed with a persistent release key so every future update installs in-place **without losing your Steam login, saves, or 5.1 GB game files**. *(If you are coming from `v1.0.2` or earlier, back up/sync your saves once, uninstall the old debug-signed APK, and install cleanly — after that, updates are seamless.)*
   - *(The APK keeps `io.github.espi0207.mewdroidduo` as its default `applicationId`; set `MEW_APP_ID` at build time if you want a separate side-by-side install.)*
2. Supply your own legal copy of **Mewgenics** (`Mewgenics.exe` + `resources.gpak`, ~5.1 GB):
   - **Option 1 (Built-in):** Sign in to your Steam account inside the Launcher and download your copy directly (Stable or Beta).
   - **Option 2 (Manual copy):** Tap **Import game data** in the Launcher, or copy both files to `Android/data/io.github.espi0207.mewdroidduo/files/game/`.
3. Open **MewDroid DS** and tap **Play**. On first launch for a given `Mewgenics.exe` hash, the Lazy JIT translates the executable to ARM64 (~30–45 s on an AYN Thor Pro) and caches it in `user/jit_cache/<sha256>/`.

---

## Building from Source

### Clean-Room Lazy JIT APK (Recommended — no `Mewgenics.exe` needed at build time)

```sh
git clone https://github.com/MaximilianoCortes/mewdroid-DS.git && cd mewdroid-DS
docker build -t mewgenics-build docker/
docker run --rm -v "$PWD":/w mewgenics-build tools/build.sh --lazy
```

This compiles `jit/` and `panelkit/` (`libmewjit.a`), links `libmain.so` with zero game code, and writes `out/MewDroid-DS-1.0.3.apk`.

### Expert AOT Static Recompilation

```sh
docker run --rm -v "$PWD":/w -v "/path/to/steamapps/common/Mewgenics":/game:ro \
  mewgenics-build tools/build.sh /game/Mewgenics.exe
```

To sign with your own keystore, pass `-e MEW_KEYSTORE=... -e MEW_KEYSTORE_PASSWORD=... -e MEW_KEY_ALIAS=... -e MEW_KEY_PASSWORD=...`.

---

## Architecture & Repository Layout

- `jit/` — Clean-room Rust x86-64 → ARM64 NEON Lazy JIT (`iced-x86` + `cranelift-codegen`), direct-call linking, SHA-256 disk cache, Win64 `.pdata` exception handling.
- `runtime/` — Custom Win64 C runtime (PE loader, TEB/PEB/TLS, kernel32, lock-free pool, readahead, `libtess2`, `libdeflate`, NEON DXT5, SDL3 dynapi thunks, OpenGL → GLES 3.1 + GLSL 150 → ESSL 3.10 translator, GL state cache, dynamic code-signature scanner, Steam JNI backend).
- `android/` — Android Launcher (7 languages), 60 fps loading scene, JavaSteam integration (CM3 login, 16-worker Depot downloader, Cloud sync, Achievements), `MewActivity` & dual-screen `MewPanel` (`Presentation`).
- `panel-web/` & `panelkit/` — Second-screen live combat/campaign UI, customizable D-Pad & DS Config Hub, and on-device sprite/text extractor.
- `host/` — Linux debug host (Xvfb + Mesa) with mock Steam backend for desktop testing.
- `docs/second-screen.md` — Deep dive on how the live second screen reads game state.
- `port/RECOMP_STATUS.md` — Port status and verification ledger.

---

## Disclaimers

### AI-Assisted Development Disclosure
This fork (`MewDroid DS`) was developed with extensive **AI assistance** across engineering, refactoring, Steam protocol integration, Android/WebView UI, reverse-engineering offset analysis, and custom artwork stylization. Every change was directed, reviewed, compiled, and iteratively tested on real hardware (**AYN Thor Pro 12 GB**) by the author.

### Legal & Copyright Notice
**Nothing from *Mewgenics* is included or distributed in this repository or its releases.** You must provide `Mewgenics.exe` and `resources.gpak` from your own legally purchased Steam copy.

*Mewgenics* is © Glaiel Games / Edmund McMillen and Tyler Glaiel. This is an unofficial fan/community technical port and is **not affiliated with, endorsed by, or supported by Glaiel Games or Valve/Steam**.

---

## License

From `v1.0.3` onward, **MewDroid DS** as a whole is free software under the **GNU General Public License v3.0 or later (GPLv3+)** (see [`LICENSE`](LICENSE) and [`NOTICE.md`](NOTICE.md)):
- **Based on MewDroid Duo by espi0207, https://github.com/espi0207/mewdroid-duo**
- © 2026 **zwaetschge** (original `mewgenics-android` port, MIT — see [`LICENSE-MIT.txt`](LICENSE-MIT.txt))
- © 2026 **espi0207** (`mewdroid-duo` second screen, NEON JIT & GPU optimizations)
- © 2026 **Maximiliano Cortés** (`MewDroid DS` changes)

Third-party components and licenses are listed in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md). The game, its executable, and its assets remain the sole property of their respective owners.
