# RimDroidDual

**RimDroidDual** is a fork of [RimDroid](https://github.com/udarmolota/RimDroid) by
[udarmolota](https://github.com/udarmolota) for **dual-screen Android handhelds** such as the
**AYN Thor**. The game runs on the top screen with no UI on it; the whole game UI is rebuilt natively
on the bottom screen and laid out for touch and controller.

> [!NOTE]
> Everything else (installing RimWorld, mods, renderer settings) works as in RimDroid. Its README
> is kept in [docs/RIMDROID_README.md](docs/RIMDROID_README.md).

> [!WARNING]
> Work in progress. Built and tested on an AYN Thor with **RimWorld 1.7.5** (the native .NET engine).
> Other devices with a second screen should work but are untested.

## What the bottom screen shows

- **Top row:** game speed, pause, messages (orange while unread), weather & date, map overlays, Options, Esc (game menu)
- **Tabs:** Architect, Work, Schedule, Assign, Animals, Research, Wildlife, Quests, Factions, History
- **Architect:** categories with the game's own icons (most used first: Orders, Zones, Structure,
  Floors, Furniture …), designators as tiles, rotate and cancel while placing
- **Selection:**
  - a colonist: their commands in one row, their info below (needs, skills, health …)
  - a stockpile or shelf: its commands, and its storage settings below (priority, hit points,
    quality, the tree of what it may store)
  - a work table: its commands, and its bills below (add, repeat mode, count, pause, order, delete;
    Details opens the game's own dialog on the top screen)
  - anything else: its commands as tiles
- **Research:** the research tree as a graph, scrollable both ways
- **Float menus and dialogs** (right-click options, events, quests) as lists
- **Overview** when nothing is selected: date and weather, letters, alerts, messages, resources
- **Game menu:** resume, save, load, options, quit

## Top screen

Each part of the game's UI on the top screen can be hidden (Options on the bottom screen, all hidden by
default): menu bar, letters, alerts, resources, learning helper, and time / weather / map info.
The closest camera zoom can be set there too.

## Controller (classic layout)

| Button | Action |
|---|---|
| A | Select / place; walls, floors, zones and orders: press to start dragging, press again to place |
| B | Back: closes what is open on the bottom screen, cancels placing or the selection |
| X | Next colonist (closes menus on the bottom screen) |
| Y | Next tab on the bottom screen; after the last, back to the overview |
| Option (Select) | Pause / resume |
| R3 | Orders (right click), with a colonist or group selected |
| L3 | Shift (queue orders, add to a selection) |
| LT / RT | Game speed down / up; rotate while placing |
| LB / RB | Zoom |
| Start | Game menu on the bottom screen |
| Left / right stick | Cursor / camera |

Cursor speed, acceleration and deadzone are set in Options. The earlier RimDroid layout (triggers as
mouse buttons) can still be chosen there.

## How it works

- **Game side:** `tools/rimworld17/dualbridge` is a .NET startup hook loaded into the game. It reads
  the game's state through reflection (selection, commands, tabs, menus, research, storage …), sends
  it as JSON lines over a local TCP socket (127.0.0.1, token-protected) and runs the commands that
  come back on the game's thread. No game files are changed.
- **App side:** `app/src/main/java/com/rimdroid/dual` draws the bottom screen as an Android
  `Presentation` with native views (`DualUiView`, `DualPanelView`, `DualStorageView`,
  `ResearchGraphView`) and talks to the bridge (`DualUiClient`).
- **Controller:** `app/src/main/java/com/rimdroid/input` (`GamepadHandler`, `GamepadTuning`).

## Build

As RimDroid: the GitHub Actions workflow builds the APK, the bridge included
(`tools/rimworld17/build_dualbridge.sh`). See [docs/RIMDROID_README.md](docs/RIMDROID_README.md#build).

## Credits & license

- [RimDroid](https://github.com/udarmolota/RimDroid) by udarmolota: the launcher this fork is built
  on, and all of its third-party sources (listed in its README and in [NOTICE](NOTICE)).
- RimWorld is © Ludeon Studios. This project is not affiliated with or endorsed by Ludeon Studios;
  you need your own copy of the game.

GPL-3.0, as RimDroid: see [LICENSE](LICENSE).
