# RimDroid Dual

**Play RimWorld on a dual-screen Android handheld.** The game runs on the top screen with nothing in
the way, and its whole interface sits on the bottom screen, made for touch and controller. Built for
the **AYN Thor** and **RimWorld 1.7**.

[![Download the app](https://img.shields.io/badge/Download_the_app-2EA043?style=for-the-badge&logo=android&logoColor=white)](https://github.com/TomLucas1996/RimDroidDual/releases/latest)
[![Setup guide](https://img.shields.io/badge/Setup_guide-1F6FEB?style=for-the-badge&logo=readthedocs&logoColor=white)](docs/SETUP.md)
[![Report a problem](https://img.shields.io/badge/Report_a_problem-6E7681?style=for-the-badge&logo=github&logoColor=white)](https://github.com/TomLucas1996/RimDroidDual/issues)
[![Donate](https://img.shields.io/badge/Donate-0070BA?style=for-the-badge&logo=paypal&logoColor=white)](https://paypal.me/TomLucas96)

<p align="center">
  <img src="docs/images/building.gif" width="600" alt="Choosing a wall on the bottom screen and placing it on the top screen"><br>
  <em>Pick on the bottom screen, build on the top screen.</em>
</p>

> [!IMPORTANT]
> The game itself is **not included**. You need your own copy of RimWorld on Steam or GOG; the app can
> download it from your account.

> [!NOTE]
> Built and tested on an AYN Thor with RimWorld 1.7.5. Other dual-screen Android devices may work but
> are untested. Only RimWorld **1.7** is supported, not 1.5 or 1.6.
>
> So far I have only tested the **base game**. I don't own any of the expansions (DLC) yet, so I can't say
> how well they work. If you try one, please [tell me how it went](https://github.com/TomLucas1996/RimDroidDual/issues).

RimDroid Dual is a fork of [RimDroid](https://github.com/udarmolota/RimDroid) by
[udarmolota](https://github.com/udarmolota), who built the launcher that makes RimWorld run on Android.
This fork adds the second screen. It installs next to RimDroid, with its own games and saves.

## Quick start

1. Download the `.apk` file from the [newest release](https://github.com/TomLucas1996/RimDroidDual/releases/latest) on your device and open it to install.
2. In the app, tap **Game**, choose **RimWorld 1.7**, sign in to Steam and tap **Download**.
3. Tap **Create an instance**, then **▶** on its card.

Step by step, with GOG and help for common problems: **[Setup guide](docs/SETUP.md)**.

## What the bottom screen shows

<p align="center">
  <img src="docs/images/tabs.gif" width="480" alt="A tour through all tabs on the bottom screen"><br>
  <em>All tabs, from Architect to the world map.</em>
</p>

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

### In action

<p align="center">
  <img src="docs/images/storage.gif" width="480" alt="Turning off food in one stockpile, then colonists carry it to another"><br>
  <em>Stockpile settings: forbid food in one stockpile, and the colonists carry it to the other.</em>
</p>

<p align="center">
  <img src="docs/images/colonist.gif" width="480" alt="Giving a colonist orders, swapping the weapon and looking through their info"><br>
  <em>Give a colonist orders, swap weapons, and check health, skills and needs.</em>
</p>

## Top screen

Each part of the game's UI on the top screen can be hidden (Options on the bottom screen, all hidden by
default): menu bar, letters, alerts, messages, resources, learning helper, and time / weather / map info.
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

## Problems and ideas

Open an [issue](https://github.com/TomLucas1996/RimDroidDual/issues), or use **Report a bug** in the
app's side menu. Please report problems with RimDroid Dual here and not to the original RimDroid.

## Support the project

RimDroid Dual is free, with no ads. If you enjoy it, you can chip in for a coffee or some Claude tokens 🙂
Donations also go towards buying the RimWorld expansions, so I can test and support them.

[![Donate with PayPal](https://img.shields.io/badge/Donate-PayPal-0070BA?style=for-the-badge&logo=paypal&logoColor=white)](https://paypal.me/TomLucas96)

The launcher underneath is the work of udarmolota, whom you can support on [Ko-Fi](https://ko-fi.com/udarmolota).

## How it works

- **Game side:** `tools/rimworld17/dualbridge` is a .NET startup hook loaded into the game. It reads
  the game's state through reflection (selection, commands, tabs, menus, research, storage …), sends
  it as JSON lines over a local TCP socket (127.0.0.1, token-protected) and runs the commands that
  come back on the game's thread. No game files are changed.
- **App side:** `app/src/main/java/com/rimdroid/dual` draws the bottom screen as an Android
  `Presentation` with native views (`DualUiView`, `DualPanelView`, `DualStorageView`, `DualBillsView`,
  `ResearchGraphView`) and talks to the bridge (`DualUiClient`).
- **Controller:** `app/src/main/java/com/rimdroid/input` (`GamepadHandler`, `GamepadTuning`).

## Build

As RimDroid: the GitHub Actions workflow builds the APK, the bridge included
(`tools/rimworld17/build_dualbridge.sh`). See [docs/RIMDROID_README.md](docs/RIMDROID_README.md#build).

## Credits & license

- [RimDroid](https://github.com/udarmolota/RimDroid) by udarmolota: the launcher this fork is built
  on, and all of its third-party sources (listed in its README and in [NOTICE](NOTICE)).
- You need your own copy of RimWorld. No game files are included.

> Portions of the materials used to create this content / mod are trademarks and / or copyrighted works of
> Ludeon Studios Inc. All rights reserved by Ludeon. This content / mod is not official and is not endorsed
> by Ludeon.

GPL-3.0, as RimDroid: see [LICENSE](LICENSE).
