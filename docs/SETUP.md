# Setup guide

From nothing to playing RimWorld on two screens. No PC and no technical knowledge needed.

## What you need

- A **dual-screen Android handheld**. RimDroid Dual is built and tested on the **AYN Thor**.
- **Android 11 or newer**, at least **6 GB of memory** (8 GB or more is better) and about **10 GB of free storage**.
- **RimWorld, bought on Steam or GOG.** The game is not part of the app.
- Wi-Fi for the download.

## 1. Install the app

1. On your handheld, open the [newest release](https://github.com/TomLucas1996/RimDroidDual/releases/latest) in the browser.
2. Open **Assets** at the bottom of the page and tap the file ending in **`.apk`**.
3. Open the downloaded file.
4. Android asks whether your browser may install apps. Allow it, go back and tap **Install**. Android asks this for every app that does not come from the Play Store.

> Only download the app from this page. If Google Play Protect asks to scan the app, you can let it.

## 2. Get the game

### From Steam

1. Open **RimDroid Dual** and tap **Game** at the bottom.
2. Choose **RimWorld 1.7** and leave **Latest build compatible with RimDroid** ticked.
3. Tick the DLC you own, if you want to play with them.
4. Sign in with your Steam account. Approve the sign-in in the Steam app on your phone, or enter the Steam Guard code. Your login goes to Steam and is not stored.
5. Tap **Download**. If Android asks for **All files access**, allow it: the game is saved in the folder `Download/RimDroid`.
6. When the download is done, tap **Create an instance**. An "instance" is simply one installed copy of the game.

If the download stops, start it again. It continues where it left off.

### From GOG

1. Open the side menu (☰) and tap **Sign in to GOG**.
2. Sign in with your GOG email and password, then tap **Check library**.
3. Download RimWorld, then tap **Create an instance**. Make sure it is version **1.7**: older versions run without the bottom-screen interface.

## 3. Play

1. Tap **▶** on the game's card. The first start takes a while; do not press Back while it loads.
2. The game appears on the top screen. Once a colony is loaded, its interface is on the bottom screen.

### First steps

| I want to … | Do this |
|---|---|
| Select something | Move the cursor with the left stick, press **A** |
| Move the camera | Right stick |
| Zoom | **LB** / **RB** |
| Build | Bottom screen → **Architect** → choose a category and an item, then **A** on the top screen |
| Give an order to a colonist | Select them, point at the target, press **R3** (push the right stick in) |
| Go back or cancel | **B** |
| Pause | **Select** |
| Change the game speed | **LT** / **RT** |
| Save, load, quit | **Start** |

The full button list is in the [README](../README.md#controller-classic-layout).

**Is something missing on the top screen?** That is on purpose: the game's own interface is hidden there. Bring parts of it back with **Options** at the top of the bottom screen.

## Update the app

1. Back up your saves: **Import** at the bottom → **Saves** → **Export**.
2. Install the newer `.apk` over the old one. **Do not uninstall the app first**: that deletes your games and saves.

## Something does not work

| Problem | Try this |
|---|---|
| "App not installed" | Check the free storage and download the file again. Did you install a test build of RimDroid Dual before? Back up your saves, then uninstall that build first. |
| The bottom screen shows touch buttons instead of the game's interface | Check that you installed RimWorld **1.7**. Then open the gear on the game's card and turn on **Game UI on the second screen**. |
| The game closes while starting | Card → **⋮** → **Safe start** starts it once without mods. If that works, one of your mods is the cause. |
| It gets slow | Large, old colonies are heavy for any handheld. Use fewer mods, or lower the texture compression setting (gear on the card). |

Still stuck? In the app, open the side menu → **Report a bug**, save the report to a file and attach it to a new [issue](https://github.com/TomLucas1996/RimDroidDual/issues). You need a free GitHub account. Issues are public.

More about mods, saves and settings: the **Wiki** in the app's side menu.
