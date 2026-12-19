# Second-screen companion panel

On devices with two displays (developed and tested on an AYN Thor) the game keeps the main screen and the other one becomes
a touch screen in the style of the game: large attack plates, turn order, health and mana during your turn; your team's live
health during the enemy's; the cats at home, which you can drag into the adventure box; the map team and what each event
option can do. The look is described in [`panel-web/DESIGN.md`](../panel-web/DESIGN.md). Devices with a single screen are not affected: nothing is
shown and no setting changes.

**Experimental.** The panel follows the game's language: English, Spanish, French, German, Italian, Portuguese or Russian. With
the game in Korean, Japanese or Chinese it is in English. Abilities, items, enemies, zones and events come from the game's own
translation; the panel's own labels use the same terms. Russian is drawn with the game's Cyrillic font.

## Requirements
- `Mewgenics.exe` 1.1.21239 (Steam). The panel reads the game's memory through hooks at fixed addresses, so it stays off with
  any other version; the game itself still runs.
- A second display that Android reports as such. The layout is drawn at 1240 × 1080 and is scaled and centred on others.
- Nothing else: the app makes the panel's drawings and texts on the device, from your own `resources.gpak`, the first time you
  play (about 8 seconds on the Thor, 66 MB). They contain game art and text, so they are not in this repository and not in the APK.

## Set up
Install, choose your game files and tap Play. The start menu has a **Second screen** switch; turn it off when the second
display is a TV or a monitor. The drawings are made again if your game files or your mods change.

An AOT build does not carry the generator: with the app installed and opened once, run
`tools/panel_push.sh /path/to/steamapps/common/Mewgenics` on the PC (needs Rust and adb).

The panel gives "End turn" the F5 key in the game's `settings.txt` if it has no key yet (the game ships without one).

## How it works
| Part | What it does |
|---|---|
| `runtime/src/w64_jit.c` | Hooks of the Lazy JIT build: the game functions below call ours on entry |
| `tools/mew_*_patch.py` | The same hooks for the AOT build, written into the lifted C (`tools/regen.sh` runs them after the lift) |
| `android/native/android_main.c` | Hooks; reads the active character and all units from game memory; moves cats in and out of the adventure box on the game's own thread |
| `Prepare.java` | Before the first start: translates the game's code and makes the panel's files, with a progress bar |
| `PanelBack.java` | A black screen under the panel. Without it, whatever was on that display kept drawing unseen: on the Thor, a front end with an animated wallpaper took more than half a core |
| `MewPanel.java` | `Presentation` with a WebView; four times a second passes combat log lines and live data to the page, and sends key presses back |
| `MewSave.java` | Reads a **copy** of the save the game has open, read-only, whenever it changes (cats, rooms, family, adventure team) |
| `panel-web/` | The page itself. Its own texts are written in Spanish in the code and translated in `textos-<language>.js`; `tools/check_panel_texts.py` (needs Node.js) checks that none is missing |
| `panelkit/` | Rust crate, also a command-line tool: reads `resources.gpak`, its SWF drawings and its data files, and writes icons, portraits, cat parts and poses, paper and signs, the fonts and the tables in seven languages. It does the same as the Python and JPEXS FFDec tools it replaces; the texts and the cat art came out identical |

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
| `+0xd10` / `+0xd14` | moves / basic attacks left this turn |
| `+0x240` | its data (`GonObject`; its name, such as `MaggotLord`, at `+0x88`) |
| `+0x290` / `+0x350` | name shown (`std::wstring`) / side |
| `+0xcf4` / `+0xcde` / `+0xcdf` | category (1 small, 2 boss, 3 cat, 4 object) / champion / elite |

A status has its character in `+0x38` and the number on its icon in `+0x5c`; its class name (RTTI) says which one it is
(`Bruise`, `Poison`, `CorpseCounter`…). The icon's frame comes from the game's own map at `0x1413c48b0` (name → icon).

Everything shown must come from a value or a function of the game, never from guessing:
- **Is it still there?** Every component has a serial number in the 8 bytes before it. A pointer is used only while its number
  is the one it had, which is how the game does it. Fight, house and event views open and close with their objects.
- **Which save is open:** the campaign at `0x1413dac30` keeps its file name at `+0x548`. The newest file is not always it: on the first
  start the game writes `test00.sav` after the save has been imported.
- **End of the fight:** `glaiel::Level` `+0x1a8` (won) and `+0x1aa` (lost).
- **Turn order:** the queue of `glaiel::TurnControl` (`+0x118`, current node `+0x128`), skipping who the game skips.
- **Outside fights**, `mew_frame_hook` calls the game's own functions on its own thread, three cats per frame: stats `1400c1820`, maximum
  health `1400c2360`, kitten or not `1400d3130`, and the effects of each room (`FurnitureGrid`, method 35).
- **Retired, ultra retired, stray** (`CatData`, from the cat database at `[0x1413dac30]+0x598`), as `1400aec00` decides who may go on
  an adventure or defend the house:
  - retired: bit 1 of the flags at `+0xbf8`, also what puts `[img:retired]` before its name (`1401faf3c`);
  - ultra retired: a byte under 9 in the list at `+0x8` (`{capacity, count, data}`), which keeps it from defending the house again;
  - stray: a house cat (`HouseCat`, component `0x448`, number at `+0x80`) whose `+0xe8` holds no room (`FurnitureGrid`), the check at
    `1402097b2`. Strays can still go on an adventure.
- **Passives** of each unit: the vector at `Character+0x420` (`0x30` each: `std::string` id, level at `+0x20`), drawn with the game's
  `PassiveIcon` (`swfs/ability_icons.swf`).
- **End turn**: greyed out while `CombatMenu+0x143` says the game will not take it. The button presses the game's own key for it, which
  the app sets to F5 on the first start if the player has none (`GameSettings.endTurnKey`).

In the save (`cats` table, LZ4 block), as the game writes it (`14022f6cd`, `14022fd73`): after the name, an empty string, sex (`+0x58`),
`+0x5c` and the flags (`+0xbf8`, u64); after the class (the last string), level, `+0xc50`, birthday, day of death, the `+0x8` list and
the age stage. The house (`files/house_state`) gives each cat's room; a stray waiting outside has an empty one. Items that are a
`variant_of` another (the tutorial's stick, cursed and irradiated items) take the rest of their data from it, as the game does.
- **Portraits** follow the rule at `1400f1efa`: `override_portrait`, then the character's name, then its movieclip, each with
  `ChampionPortrait` first for a champion.

Not read from a live value: kills and abilities used in the end-of-fight summary (counted from the game's log), level, coins and food
on the map (from the save), inbreeding (worked out from the family tree in the save) and the two recommendations, «Suggest a team» and best pairs.

Functions hooked: `140952760` (game log line), `14010A9B0` (turn begins), `1401FACC0` (house cat update), `1400AE7C0`
(adventure box update), `140913A90` (event begins), `1401B8A90` (title screen), `140289D90` (pause menu), `14029F2C0` (save and quit).

`setprop debug.mew.volcar 1` writes a memory dump of the active unit to `user/volcados/` each turn, for research. `enable_debugconsole true` in the game's `settings.txt` opens its own console with the `` ` `` key (`killall`,
`1hp`, `spawn`, `equip`, `force_next_event`…): use it on a copy of a save to test wins, bosses and events.

## Also in this fork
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
