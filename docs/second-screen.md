# Second-screen companion panel

On devices with two displays (developed and tested on an AYN Thor) the game keeps the main screen and the other one becomes
a touch screen in the style of the game: large attack plates, turn order, health and mana during your turn; your team's live
health during the enemy's; the cats at home, which you can drag into the adventure box; the map team and what each event
option can do. The look is described in [`panel-web/DESIGN.md`](../panel-web/DESIGN.md). Devices with a single screen are not affected: nothing is
shown and no setting changes.

**Experimental.** The panel follows the game's language: Spanish if the game is in Spanish, English for every other language.

## Requirements
- The **AOT** build made from `Mewgenics.exe` 1.1.21239. The panel reads the game through hooks in the lifted code, so the
  Lazy JIT build has no panel.
- A second display that Android reports as such. The layout is drawn at 1240 × 1080 and is scaled and centred on others.
- The panel files, built from your own copy of the game. They contain game art and text, so they are not in this
  repository and not in the APK.

## Set up
```sh
# 1. the APK (see README, option B)
docker run --rm -v "$PWD":/w -v "/path/to/steamapps/common/Mewgenics":/game:ro \
  mewgenics-build tools/build.sh /game/Mewgenics.exe
# 2. the panel files -> work/panel/
docker run --rm -v "$PWD":/w -v "/path/to/steamapps/common/Mewgenics":/game:ro \
  mewgenics-build tools/panel_assets.py /game
# 3. install, start the app once so that its folder exists, then copy the panel
adb install -r out/Mewgenics-Android-AOT-<version>.apk
tools/panel_push.sh
```
The launcher then shows **Second screen** with a checkbox. Turn it off when the second display is a TV or a monitor.

The panel gives "End turn" the F5 key in the game's `settings.txt` if it has no key yet (the game ships without one).

## How it works
| Part | What it does |
|---|---|
| `tools/mew_*_patch.py` | Insert small hook calls into the lifted C (`tools/regen.sh` runs them after the lift) |
| `android/native/android_main.c` | Hooks; reads the active character and all units from game memory; moves cats in and out of the adventure box on the game's own thread |
| `MewPanel.java` | `Presentation` with a WebView; four times a second passes combat log lines and live data to the page, and sends key presses back |
| `MewSave.java` | Reads a **copy** of the save, read-only, whenever it changes (cats, rooms, family, adventure team) |
| `panel-web/` | The page itself. Its own texts are written in Spanish in the code and translated in `ingles.js`; `tools/check_panel_texts.py` (needs Node.js) checks that none is missing |
| `tools/panel_assets.py` | Takes art and text out of `resources.gpak` (JPEXS FFDec) and builds the package with `panel_tablas.py`, `panel_habilidades.py`, `panel_art.py` (cat parts, poses, paper and signs), `eventos.py`, `stat_mods.py` and `panel_bundle.py` |

### Game structures (build 1.1.21239)
`glaiel::Character`, vtable `0x140f12b58`, one every `0xEE0` bytes:

| Offset | Field |
|---|---|
| `+0x0d0` / `+0x0d8` | move ability / basic attack |
| `+0x0e8` / `+0x0f0` | slot count / pointer to ability slots (0–3 cards, 4 item) |
| `+0x248` / `+0x2b0` | `std::string` name key / class |
| `+0x4b0` / `+0x4b4` / `+0x4bc` | health / shield / max health |
| `+0x5a0` / `+0x5bc` | seven base / current stats (str dex con int spd cha lck) |
| `+0xd18` / `+0xd1c` | mana / max mana |
| `+0x4c2` / `+0xcc8` / `+0xe50` | downed / hits its body can take in total / dead for good |
| `+0xe74` / `+0xe78` | how many statuses / pointer to the list of pointers to them |

A status has its character in `+0x38` and the number on its icon in `+0x5c`; its class name (RTTI) says which one it is
(`Bruise`, `Poison`, `CorpseCounter`…). The icon's frame comes from the game's own map at `0x1413c48b0` (name → icon).

Functions hooked: `140952760` (game log line), `14010A9B0` (turn begins), `1401FACC0` (house cat update), `1400AE7C0`
(adventure box update), `140913A90` (event begins), `1401B8A90` (title screen), `140289D90` (pause menu), `14029F2C0` (save and quit).

`setprop debug.mew.volcar 1` writes a memory dump of the active unit to `user/volcados/` each turn, for research.

## Also in this branch (all AOT devices)
- **End-of-night crash guard** (`tools/mew_box_patch.py`): the adventure box can pick up a cat that is not in a scene yet and
  play a sound on it, which read a null pointer. The cat now goes in without the sound and `runtime.log` gets a `[nulo]` line.
- **Box requests expire** (`android_main.c`): on days without an adventure box, a request from the panel used to wait and was
  served the next morning while the cats were still being placed, which could close the game (`dispatch to unknown guest
  address`). It now expires in under a second, and the box and the cat must have been on screen for 20 frames.
- **One window only** (`sdl_bridge.c`): when the game recreates its window to show a warning it gets the same window and context
  back; Android allows only one, and the game used to close.
- **Window size cache** (`sdl_bridge.c`): `SDL_GetWindowSizeInPixels` took 18.6 % of the game thread in the house. On the
  Thor with a low CPU limit the house went from 24 to about 30 fps (30 fps cap).
- **Mods**: every folder in `files/game/mods/` is passed to the game with `-modpaths`. Names that start with `_` or contain spaces are skipped.
- `runtime.log` of the last five sessions is kept as `runtime-1.log` … `runtime-5.log`.
