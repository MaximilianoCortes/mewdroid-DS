# Design of the second-screen panel

**Goal:** the lower screen should feel as if it had shipped with the game, the way a DS or 3DS game uses its touch screen.
It is something to play with, not a dashboard next to the game.

## Principles
1. **Everything is an object from Mewgenics.** Torn paper, tape, signs, collar tags, cardboard boxes, thick black ink. No
   generic cards, pills, shadows or rounded boxes. If a thing has no counterpart in the game, look for one before drawing it.
2. **The cat whose turn it is sets the colour.** The page takes the 16-step palette row the game uses to tint its own menus
   (`--g0` … `--g15`), so the panel changes with each class like the game's HUD does.
3. **Each action has its own shape.** Attacks are big illustrated plates, the basic attack is a smaller one, items are things
   on scraps of paper, Move is a floor tile with a paw, End turn is the wooden arrow sign. They are told apart without reading.
4. **The cats are alive.** They are drawn on `<canvas>` from the game's own parts and poses with their coat, class tint,
   mutations, hats, grey hair and wrinkles. They blink, sit, flinch when hit, lie down when they fall, and sleep at night.
5. **The top screen stays in charge.** The panel never hides information that is needed up there, and after choosing an attack
   it says to aim on the top screen.

## Scenes
| Scene | When | What it is |
|---|---|---|
| Title | no save loaded | the ground under the title hill, with buried items and a cat in its burrow |
| House | the house is on screen | shelves with every cat, the four boxes of the adventure box, rooms, suggested team |
| Night | a day has ended | the house asleep |
| Adventure | choosing collars, map | one plate per cat in the colour of its class |
| Event | an event is open | each option, the stat it uses, your team's values and the outcomes |
| Your turn | combat | Pokémon-like: one to four attacks fill the screen; basic attack, items, Move and End turn below |
| Aiming | an attack is chosen | the attack in large, where to aim, Cancel |
| Enemy turn | combat | a hanging portrait, what it does, and your team with live health |
| Result | combat ends | podium |

## Rules that are easy to break
- **Type:** TikaFont (the game's). Long names shrink to fit (`encajar`, `ajustarLetra`); descriptions are cut at whole words
  (`recortar`), never in the middle of a letter. The full text is always one long press away.
- **Colour:** gold means "best of the group" and nothing else; red numbers are injuries; green and pink tags are yours and theirs.
- **Motion:** `transform` and `opacity` only. Idle animation pauses when the panel dims, can be turned off in the panel's own
  settings, and follows `prefers-reduced-motion`.
- **Budget:** the game comes first. The target is the game's own frame cap with the panel open on a low CPU limit.
- **Engine:** the Thor has WebView 109: no `color-mix()`, no CSS nesting.
- **Slots:** passives sit in square paper slots of their own, after the abilities and before the items, at most 104 px wide; with
  four or more they narrow (never under 72 px) so the status icons keep room for three. Something the game refuses right now
  (End turn while it would not take it, a card without mana) greys out but stays in place.
- **OLED:** the panel dims when it is not used; a touch wakes it up. Turns and new scenes wake it too.
- **Honesty:** if the game does not give a piece of data (the turn order in the first round, an enemy without a portrait), the
  panel leaves it out instead of guessing.

## Files
`index.html` (frame), `panel.css` (look), `panel.js` (views and data), `gatos.js` (drawing and poses of the cats), `textos-*.js`
(the panel's own texts, one file per language), `terreno.svg`. Textures, icons, poses and tables come from `panelkit/`, which reads your own `resources.gpak` on
the device. None of that art is in this repository.
