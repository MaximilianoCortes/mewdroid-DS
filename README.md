<p align="center">
  <img src="docs/images/mewdroid-ds-title.png" alt="MewDroid DS!" width="420">
</p>

<p align="center">
  <img src="docs/images/logo.png" alt="MewDroid DS emblem featuring Choclo and Alba inside a dual-screen handheld" width="160">
</p>

<p align="center">
  <strong>Unofficial Android ARM64 port of <em>Mewgenics</em> — built for dual-screen handhelds with native Steam integration.</strong>
</p>

<p align="center">
  <code>v1.0.2</code> · Clean-Room Lazy JIT (ARM64) · Native Steam Cloud &amp; Achievements · Beta Branch Support · MIT License
</p>

<p align="center">
  <em>Leer en español: <a href="README.es.md">README.es.md</a> · Deutsche Version (upstream): <a href="README.de.md">README.de.md</a></em>
</p>

---

**MewDroid DS** runs the PC version of **Mewgenics** natively on Android (`arm64-v8a`) using a Clean-Room Rust/Cranelift Lazy JIT, a custom Win64 C runtime, SDL3, and OpenGL ES — **no Wine, no Box64, no emulator**.

> **Fork lineage & credits:**
> This repository is a fork of [**espi0207/mewdroid-duo**](https://github.com/espi0207/mewdroid-duo), which created the live second-screen combat/campaign panel (`panel-web` / `panelkit`) and initial launcher. Both projects build upon the foundational work of **zwaetschge** (`mewgenics-android`), who engineered the Win64 runtime, recompiler pipeline, and ARM64 Lazy JIT. Without their work, MewDroid DS would not exist.

> **Tested hardware notice (`v1.0.0`):**
> So far, **MewDroid DS has only been tested and tuned on an AYN Thor Pro (12 GB RAM, Snapdragon 8 Gen 2 / Adreno 740)**, where it runs at **60 fps with both screens active at ~4.5 W** during normal gameplay. While it should also run on other Android ARM64 devices (including single-screen phones and tablets, where the second screen stays disabled), compatibility outside the **AYN Thor Pro 12 GB** has not been verified yet. Feedback and test reports are welcome!

---

## What's New in MewDroid DS `v1.0.0`

`v1.0.0` marks the **first complete, playable milestone** of the fork:

### 1. Native Steam Integration (JavaSteam / CM Protocol)
- **Sign in directly from the Launcher** (QR code or Steam credentials — no Web API key required).
- **Direct game download by branch:** download your legally owned `Mewgenics.exe` and `resources.gpak` straight to the handheld, choosing between **Stable** and **Beta** branches.
- **Steam Cloud Sync:** pre-launch pull and post-save debounced push with SHA-1 conflict checks, automatic rotating `.zip` backups, and **automatic push lock on Beta builds** so testing betas never risks your main save.
- **Live Steam Achievements:** announces `CMsgClientGamesPlayed` (AppID `686060`), merges achievement bitmasks safely without overwriting existing progress, and queues offline unlocks persistently until you reconnect.

### 2. Beta & Multi-Version Support
- **SHA-256 indexed JIT cache (`user/jit_cache/<sha256>/`):** switch game updates or Beta builds cleanly without corrupting cached ARM64 code.
- **Dynamic AoB / RTTI pattern scanning:** runtime hooks and panel memory readers adapt dynamically across binary updates with safe degradation instead of hardcoded crashes.
- **Isolated data profiles:** separate game/save profiles for **Stable** (`files/game`, `files/user`) and **Beta** branches.

### 3. Dual-Screen Experience & Physical Controls (AYN Thor)
- **Hand-drawn Mewgenics-inspired Launcher & Loading Scene:** torn-paper menu styling, gamepad-navigable UI, and a 60 fps DS-landing loading animation starring **Choclo & Alba**.
- **Native Clean Top HUD (`Sin HUD arriba`):** hides the redundant bottom combat bar, status bar, and turn order on the top display via the engine's native `TacticsTest+0xb4` flag — zero cropping, zero fake zoom.
- **In-Game DS Config Hub (⚙️):** live overlay on the bottom screen usable mid-combat:
  - **Customizable 4-way D-Pad combat shortcuts** (editable live & persisted): defaults to `▲ Move`, `▼ Abilities`, `◀ End Turn`, `▶ Basic Attack` (one or two taps right step straight onto Items). D-Pad focus stays isolated in the bottom panel while choosing actions and hands back seamlessly to the top screen while aiming.
  - **Right-Stick Aim (`Stick der. apunta`):** live toggle swapping Right Stick ↔ Left Stick so you can navigate the bottom panel with the D-Pad and aim on the top screen with your right thumb (while the Left Stick pans the camera).
  - Live toggles for **Clean Top HUD**, **Combat Auto-Zoom**, **Camera Zoom + / −**, **Steam Achievements & Cloud HUD**, and **Panel Visual Settings**.
- **Clean dedicated Trackpad:** uncluttered touch pad + Left/Right Click buttons for edge cases.
- **Real End Turn (`F5`) + exact Mana Regen:** displays the engine-computed End Turn mana gain (`+X`) directly on the End Turn banner, plus higher-contrast readable passive pills.

### 4. Snapdragon 8 Gen 2 / Adreno 740 Foundations
- **Synced 60 Hz dual-screen refresh rate** (120 Hz unlocked in single-screen mode).
- Persistent GLES shader binary cache (`GL_OES_get_program_binary`), dynamic memory profile, and `APerformanceHintManager` (ADPF).

---

## Meet Choclo & Alba (Assets Easter Egg)

<p align="center">
  <img src="docs/images/choclo-and-alba.jpg" alt="Choclo (white cat with yellow collar) and Alba (grey cat with green collar) drawn in Mewgenics style" width="520">
</p>

As a personal touch in this fork, the app icon, launcher emblem, and loading animation feature the author's two real-life cats reimagined in *Mewgenics*' thick-marker hand-drawn style:

- **Choclo** — the white spotted cat with the **yellow collar** (top DS screen).
- **Alba** — the grey cat with the **green collar** (bottom DS screen).

---

## Roadmap

- **`v1.0.0` (Completed):** First playable milestone — full MewDroid DS rebrand, Steam integration (Depot download, Cloud, Achievements), Beta branch support, native Clean Top HUD, and live in-game DS Config Hub.
- **`v1.0.1` (Completed — Quality of Life + Steam Cloud Reliability):** Comprehensive Steam Cloud fix (canonical `%WinAppDataRoaming%` Auto-Cloud path, `CompleteAppUploadBatchBlocking`, `client_id`/`app_build_id`, unblocking patched `public` builds, `FlushFileBuffers`/`-journal`/rename commit hooks, WAL snapshots & offline save migration), manual *Sync Cloud Now* with interactive conflict dialog, local `.zip` save backup export/restore from the Launcher, lid-close auto-pause/power-save, and AMOLED Eco Dim mode for the bottom screen.
- **`v1.0.2` (Current — Power Efficiency & Under-the-Hood Performance, Zero Visual Compromise):** Eliminated worker-thread thundering-herd wakeups (`wobj_t` per-object `CLOCK_MONOTONIC` condvars), removed busy-waits & runtime leaks, cut `SDL_DelayPrecise` spin by 70% with ARM64 `yield`, gated per-sample audio probe, enabled selective hardware S3TC/DXT5 for `GL_TEXTURE_2D` on Adreno 740 + zero-alloc DXT decode, cut `mew_housecat_hook` syscalls from ~3,000/s to ~2/s, vectorized JIT `REP STOS`/`MOVS`, hardened first-launch Cloud anti-wipe protection, and added server-confirmed `ClientStoreUserStatsResponse` Steam Achievements sync.

---

## Install and Play

1. Install `MewDroid-DS-1.0.2.apk` from [Releases](../../releases) (or build it yourself below):
   ```sh
   adb install -r out/MewDroid-DS-1.0.2.apk
   ```
   *(The APK keeps `io.github.espi0207.mewdroidduo` as its default `applicationId` so existing `mewdroid-duo` users can update in-place without losing data; set `MEW_APP_ID` at build time if you want a separate side-by-side install.)*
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

This compiles `jit/` and `panelkit/` (`libmewjit.a`), links `libmain.so` with zero game code, and writes `out/MewDroid-DS-1.0.2.apk`.

### Expert AOT Static Recompilation (Steam build `1.1.21239`)

```sh
docker run --rm -v "$PWD":/w -v "/path/to/steamapps/common/Mewgenics":/game:ro \
  mewgenics-build tools/build.sh /game/Mewgenics.exe
```

To sign with your own keystore, pass `-e MEW_KEYSTORE=... -e MEW_KEYSTORE_PASSWORD=... -e MEW_KEY_ALIAS=... -e MEW_KEY_PASSWORD=...`.

---

## Architecture & Repository Layout

- `jit/` — Clean-room Rust x86-64 → ARM64 Lazy JIT (`iced-x86` + `cranelift-codegen`), SHA-256 disk cache, Win64 `.pdata` exception handling.
- `runtime/` — Custom Win64 C runtime (PE loader, TEB/PEB/TLS, kernel32, SDL3 dynapi thunks, OpenGL → GLES 3.1 + GLSL 150 → ESSL 3.10 translator, dynamic AoB scanner, Steam JNI backend).
- `android/` — Android Launcher, 60 fps Choclo & Alba loading scene, JavaSteam integration (CM login, Depot downloader, Cloud sync, Achievements), `MewActivity` & dual-screen `MewPanel` (`Presentation`).
- `panel-web/` & `panelkit/` — Second-screen live combat/campaign UI, customizable D-Pad & DS Config Hub, and on-device sprite/text extractor.
- `host/` — Linux debug host (Xvfb + Mesa) with mock Steam backend for desktop testing.
- `docs/second-screen.md` — Deep dive on how the live second screen reads game state.
- `port/RECOMP_STATUS.md` — Port status and verification ledger.

---

## Disclaimers

### AI-Assisted Development Disclosure
This fork (`MewDroid DS`) was developed with extensive **AI assistance** across engineering, refactoring, Steam protocol integration, Android/WebView UI, reverse-engineering offset analysis, and the generation/stylization of the custom **Choclo & Alba** mascot artwork. Every change was directed, reviewed, compiled, and iteratively tested on real hardware (**AYN Thor Pro 12 GB**) by the author.

### Legal & Copyright Notice
**Nothing from *Mewgenics* is included or distributed in this repository or its releases.** You must provide `Mewgenics.exe` and `resources.gpak` from your own legally purchased Steam copy.

*Mewgenics* is © Glaiel Games / Edmund McMillen and Tyler Glaiel. This is an unofficial fan/community technical port and is **not affiliated with, endorsed by, or supported by Glaiel Games or Valve/Steam**.

---

## License

The code in this repository is **MIT licensed** (see [`LICENSE`](LICENSE)):
- © 2026 **zwaetschge** (original `mewgenics-android` port)
- © 2026 **espi0207** (`mewdroid-duo` second screen & launcher)
- © 2026 **Maximiliano Cortés** (`MewDroid DS` changes)

Third-party components and licenses are listed in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md). The game, its executable, and its assets remain the sole property of their respective owners.
