# AtmaRecomp

![AtmaRecomp banner](docs/images/banner.svg)

FINAL FANTASY VI (PC, the 2015 Steam release) statically recompiled from its 32-bit x86
`FF6.exe` to native ARM64 Android, with an Atma Weapon-style mod launcher. Supports Android
handhelds and phones, including devices with a second display.

> **This repository contains no game code or data.** You need your own copy of FINAL FANTASY VI
> (the 2015 Steam release, app 382900). The code that runs the game is generated from **your**
> `FF6.exe`; nothing derived from the game is published here.
> Not affiliated with or endorsed by Square Enix. FINAL FANTASY is a trademark of Square Enix.

## Development

AtmaRecomp is developed with AI-assisted coding tools. The libraries and mods it builds on are listed
under [Credits](#credits-and-licenses).

See the [engineering log](docs/NOTES.md) for development and device testing notes, and
[GitHub Releases](https://github.com/GeigeeTech/AtmaRecomp/releases) for APK downloads and release notes.

## What you get

- The game running natively: no emulation, no Wine. The Windows libraries it calls (SDL2,
  OpenGL 1.x, XAudio2, the VS2013 C/C++ runtime, Steam) are answered by native Android code.
- Sound through AAudio and the device's controller: A confirms, B cancels, Y opens the menu,
  X shows the hint. In a battle, X switches Auto Battle and R3 steps the battle speed: 1×, 2×,
  3×, 4×, then back to 1×. A notice in the corner shows the new speed.
- On-screen touch controls in the game's window style for devices without a controller.
- Saves: the five numbered files, Quicksave and Continue, kept in `userdata/` next to your game
  files.
- Save states from the second screen.
- Steam downloads and file repair, automatic achievement sync with a bottom-right unlock popup,
  and Steam Cloud save transfers. See [Steam features](#steam-features).
- An autosave every minute of play, only where the game would let you open its menu. It goes
  into its own file, so your Continue slot and numbered files are never touched.
- Widescreen (16:9) on the field and the world map. Battles and menus keep the game's 3:2.
- Random battles at None, Half, Normal or Double the game's rate.
- A pre-game mod launcher with Atma Weapon's presets, gameplay and graphics options, and
  previews for the game's 75 songs. The catalog is bundled with the launcher.
- Atma Weapon's mods applied without changing your game folder, including `.7z` and `.zip` archives
  layered in the installer's order, code patches to `FF6.exe` (Defilter, Sane UI, sprint shoes and more),
  and its ROM patches (Nightmare, difficulty, Celes restoration).
- Auto battle: the game's own Auto Battle, switched with X in a battle or from the second
  screen. It stays on from battle to battle until you turn it off, and plays battles at 4×.
- On a dual-screen device, a second screen with the party live: levels, HP and MP, status, gil
  and steps, and a deck of buttons (Menu, Save, Load, Battle speed, Battles, Auto).
- A Guide tab on the second screen with a zone-by-zone 100% checklist (bestiary, chests, hidden
  items, map dots), from the fan-made [FF6 100% guide](https://ffvi-perfect-run.web.app/). It works offline.
- Automatic checks for newer stable releases on GitHub, with a setting to turn them off.

## Features in pictures

### Dual-screen play on AYN Thor

![A front-facing Rainbow AYN Thor with FINAL FANTASY VI on top and the Party companion below](docs/images/ayn-thor-dual-screen.svg)

Play on the top screen. Tap a party member on the lower screen to see their HP, MP, and equipment.

### Second-screen companion

![Party tab with live HP and MP, equipment details, and the save and load buttons](docs/images/companion-party.png)

Tap a party member to check stats and gear. Save and load from the bottom row.

### Battle companion

![Battle companion showing Ymir's HP, Wedge's turn, and the OK and Back touch buttons](docs/images/companion-battle.png)

Track enemy HP and confirm your target from the lower screen.

### Launcher

![AtmaRecomp launcher with the Play button, last save, party preview, and main navigation](docs/images/launcher.png)

See your latest save and party before you play, or open mods, save states, and settings.

### Atma Weapon mods

![Mods Options showing the Remastered and Classic SNES presets, mod groups, and Install selection](docs/images/mods-options.png)

Choose a preset or customize individual mod groups, then install your selection.

## Playing

The APK contains the launcher and build tools. The first **Play** lifts `FF6.exe`, `msvcp120.dll`,
and `ftgl.dll` from your game folder and compiles them on the Android device. Later
launches reuse the result. A newly selected executable code patch can trigger a rebuild.

1. Install the APK on an arm64 Android device (Android 10 or later).
2. Get the 2015 Steam release files on the device. Use **Download from Steam…** during setup,
   or copy your whole Steam `Final Fantasy 6` folder from a computer. That includes `FF6.exe`,
   `main.obb`, `msvcp120.dll`, `ftgl.dll`, and the loose `obb/font/` files. The supported
   `FF6.exe` has SHA-1 `235bc6bfaa4950c3fb2e8c1ab70509fd6258e359`.
3. The first launch walks you through setup in three steps:
   - **Game folder:** download from Steam or select the folder you copied.
   - **Preset:** pick one of Atma Weapon's presets, or **Customize mods** to go through the
     option groups one at a time. The catalog and its preview pictures come with the app.
   - **Play:** see what Play will do.
4. Press **Play**. It downloads the mods you chose that are not on the device yet, then builds
   the game. The first build takes several minutes depending on the device. When it starts,
   choose how it runs:
   - **Fast** adjusts the number of workers to the device's CPU and available memory and keeps the screen on.
   - **Screen off** lets the display sleep during the build. When it finishes, the
     game waits for you to press **Start**.

   A canceled build reuses the work already done when you press **Play** again. Later launches
   take a few seconds.

For local development, you can also use `adb push` to copy the game folder to
`/sdcard/Android/data/<application-id>/files/game`.

While you play, the game shows **Saved** in the corner after each autosave. With no input for
three minutes, the screens are allowed to turn off (Settings → Screens turn off).

**Settings while you play.** Swipe in from the left or right edge of the screen, or press L3, and
the game pauses under a settings panel:
- battle speed, random battles, autosave, game volume, frame rate counter, screen timeout, touch
  controls, second-screen companion, and controller bindings;
- each change applies at once and is kept for the next time;
- **Resume** (or B, Start, L3, a tap beside the panel, another swipe) carries on;
- **Leave game** autosaves first where saving is available. If the save fails or takes too long,
  choose **Stay** or **Leave anyway**.

A tab at the right edge shows the swipe until you have opened the panel once. Resolution, aspect
ratio stay in the launcher's Settings because they need a restart. Device sleep pauses game audio.

## Launcher

- **Mods Options** and **Downloaded Mods:** see [Mods](#mods).
- **Save States:** start the game from any save: the game's own saves, the autosave, or a save
  state from the second screen. Save states can be deleted here. The game opens on the save in
  about 4 s, behind a quiet "Loading your save" screen that names it.
- **Settings:** each row says what it does. ◀ ▶ change the value; A opens the list of choices.
  Changes apply the next time the game starts.
  - **Display:** Aspect ratio (Original 3:2, Widescreen 16:9 or Fill screen), Resolution (Lowest
    to Full; lower is cooler and easier on the battery), Frame rate counter, Screens turn off
    (after 3, 10 or 30 minutes without input, or Never).
  - **Controls:**
    - **Controller buttons** opens its own page. Pick a game function (Confirm, Cancel,
      Hint/Auto battle, Menu, L, R, Start, Select, Battle speed), then press the button you want
      for it; the two buttons swap. **Standard layout** puts them all back.
    - **Touch controls** (Without a controller, Always or Never), with their size, opacity and
      vibration.
  - **Gameplay:** Battle speed to start with (1× to 4×), Random battles (None, Half, Normal or
    Double), Autosave (every minute, 5 or 10 minutes, or Off).
  - **Sound:** Game volume, under the system volume.
  - **Second screen:** Companion on or off.
  - **Launcher:** Menu wallpaper, **Check for updates**, Notifications, and Restore default
    settings (mods and saves stay). Update checks are on by default. When a newer stable release
    is available, the launcher shows **Update available** at startup. **View release** opens its
    GitHub page.
- **Game Files:**
  - **Choose game folder**, **Run setup again**, and **Repair game files**. **Repair game files**
    clears downloaded mods and keeps saves.
  - **Download from Steam…**, **Repair from Steam**, **Steam achievements**, and **Steam Cloud saves**.
  - **Sign in to Steam** becomes **Sign out of Steam** while the session is active.
  - **Download build log** and **Download game log**.

## Steam features

These features use **FINAL FANTASY VI (Old ver.)**, Steam App ID `382900`. Steam checks that your
account has access to the 2015 edition. The store page lists it as retired.
[FINAL FANTASY VI (Old ver.) on Steam](https://store.steampowered.com/app/382900/FINAL_FANTASY_VI_Old_ver/)

Open **Game Files → Sign in to Steam**, then scan the QR code and approve the sign-in in the official
Steam Mobile app. Game downloads, repairs, and Cloud Save transfers can also open the sign-in prompt.
Passwords and Steam Guard codes stay with Valve. AtmaRecomp connects directly to Steam and keeps
the temporary sign-in token in memory for the session. After the app closes or the session expires,
scan a fresh QR code.
[Steam Guard QR sign-in](https://help.steampowered.com/en/faqs/view/7EFD-3CAE-64D3-1C31)

- **Download from Steam…** downloads and verifies the game files. If interrupted, choose it again
  to reuse verified files and chunks, even after a fresh sign-in.
- **Repair from Steam** checks the base game against Steam's manifest and fetches missing or damaged
  data. Your saves and launcher-managed mods stay in place.
- **Steam achievements** sync automatically after sign-in. Earned achievements show a brief popup
  in the bottom-right corner of the game screen. If the connection drops, pending unlocks stay on
  the device and sync when the same Steam account reconnects.
- **Steam Cloud saves** transfers the game's save file on request. **Use Steam copy** imports it,
  and **Upload local copy** sends your current save to Steam. A differing copy is backed up in
  `states/cloud-backups/` under the app's files folder before replacement. Launcher Save States
  and the launcher autosave stay on the device.

## Mods

The app ships with the [Atma Weapon 2026](https://www.nexusmods.com/finalfantasy6/mods/2?tab=files)
catalog (its download links) and the 2026.2.2 preview pictures, so there is nothing to import.

1. Open **Mods Options**. Its tabs follow the installer:
   - **Presets:** Remastered or Classic (SNES).
   - **Mod groups:** sprites, portraits, textures, interface and gameplay options.
   - **Music:** each song's arrangement.
   - **Other mods.**

   Choices such as Celes Scene Restoration include every required patch. Highlight a visual
   option to compare it with the original Steam version. **Use selection** saves the
   highlighted choice.

   In **Music**, highlight an arrangement and choose **Preview**. In **Mods Options**, new preview
   downloads are temporary. **Use selection** keeps the chosen arrangement if it was downloaded
   during the preview. Choosing **Original** or **Cancel** clears the temporary copies for that
   song. Previously downloaded arrangements stay available.
2. Choose **Install selection**. The launcher downloads missing files from the catalog and
   reuses files already on the device.
   - **To download** lists what is still missing.
   - **Add mod file** imports a local archive or patch.
   - **Install and play** finishes the setup, then starts the game.
3. **Downloaded Mods** shows only the files on the device. Use **Music → Preview** to hear an
   installed arrangement, or **Delete mods** to remove downloaded files.

Archives are unpacked once and loaded in Atma Weapon's order. The launcher patches a copy of the
ROM from `main.obb`, and the game applies executable patches to its mapped image. Windows-specific
utilities, launcher tweaks, and ReShade require the PC installer.

## Second screen

While the game runs, a secondary display can show the companion. The controller stays with the
game while you touch the companion. Turn it off with **Settings → Second screen → Companion**.

The companion has four parts:
- **Header:** where you are, play time, gil, and the journal book.
- **Party:** down the left side with HP and MP. **«** hides it.
- **Tabs:** six pages beside the party.
- **Deck:** a row of buttons along the bottom.

The tabs:
- **Overview** changes with where you are:
  - **In a battle:** the battle menu by touch: commands, lists, targets, and OK and Back.
  - **On the world map:** the map.
  - **In towns and dungeons:** your items. Tap one, then who gets it, and the game uses it.
- **Party:** tap a member to see their stats, equipment and Esper.
- **Map:** follows your position and heading on the route you have explored this session.
  Drag to pan, pinch to zoom, and tap **Recenter** to follow the party again.
- **Items** and **Key items.**
- **Extras:** battle speed (1× to 4×), random battles, and the collections the game keeps: Espers,
  Bushido, Blitzes, Lores, Rages and Dances.

The journal book lists places visited this session. Tap a place to see its route on the map.

The deck:
- **Menu** opens the game's menu.
- **Save** keeps a save state. It works only where the game would let you open its menu.
- **Load** returns to the latest save state.
- **Battle speed** steps the battle speed (1×, 2×, 3×, 4×), like R3, and shows the current one.
- **Battles** cycles the random-battle rate for this session.
- **Auto** turns the game's Auto Battle on or off, in or out of battle. It always matches the
  game's own Auto Battle button.

## Building

Windows, with the Android SDK, NDK 28.2.13676358, CMake 3.31.6, JDK 17, and Python 3.11 or later.
The build uses no Steam game files on the PC.

```powershell
.\tools\setup.ps1
python tools\prepare_device_kit.py
python tools\prepare_atma_previews.py "path\to\Atma Weapon.exe"
python tools\prepare_guide.py
cd android
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\AtmaRecomp-debug.apk
```

The kit takes LLVM, Python, Capstone, and the Android sysroot from the pinned, checksum-verified
[Android toolchain release](https://github.com/bhuiyah/ff7-recomp-android/releases/tag/v2.0.10).
Run `tools/prepare_device_kit.py` again after changing the runtime or lift tools. To update an existing
installation that uses a custom application ID, build with `-PatmaApplicationId=<installed-id>` and
the same signing key. For local debugging with an existing three-module `gen/`, `assembleDebug -Pff6DesktopLift` embeds that desktop lift.
The desktop-lift APK contains code generated from your copy of the game and is for private use.
`tools/prepare_guide.py` downloads the checklist from the fan-made
[FF6 100% guide](https://ffvi-perfect-run.web.app/) for the companion's Guide tab, so the tab works offline.
That data is not committed. Ask the guide's author before you publish an APK that contains it.

## Known limitations

- The build supports the 2015 Steam `FF6.exe` with the SHA-1 listed above.
- Device testing has covered one dual-screen Android handheld.
- Widescreen has been checked on town and dungeon maps. The world map, map edges and sprites at
  the sides are still being checked.
- The companion map shows your explored route. Floor plans are pending.
- Steam QR code generation and local save validation have been tested. A full authenticated download,
  achievement submission, and a Steam Cloud round trip still need end-to-end verification.

## Credits and licenses

AtmaRecomp is licensed under the GNU General Public License v3.0. [Project license](LICENSE)

### Recompilation and runtime

- **pcrecomp** (MIT) provides the x86 lifter and Windows runtime. [Source](https://github.com/sp00nznet/pcrecomp)
- **FF7Recomp** (GPL-3.0) contributed pcrecomp patches, the on-device lift driver, and the design
  reference for the second screen and Steam workflows. [Source](https://github.com/bhuiyah/ff7-recomp-android)
- **nfsu2-recompiled** (MIT), **SDL2** (zlib), and **gl4es** (MIT) support the Android runtime.
  [nfsu2-recompiled](https://github.com/codepdbh/nfsu2-recompiled) · [SDL2](https://www.libsdl.org/) ·
  [gl4es](https://github.com/ptitSeb/gl4es)
- The on-device build kit includes **LLVM/Clang and LLD** (Apache-2.0 with LLVM exceptions),
  **CPython** (PSF License v2), **Capstone** (BSD-3-Clause), and **pefile** (MIT).
  [LLVM licensing](https://llvm.org/docs/DeveloperPolicy.html#new-llvm-project-license-framework) ·
  [CPython license](https://docs.python.org/3.14/license.html) · [Capstone](https://github.com/capstone-engine/capstone#license) ·
  [pefile license](https://github.com/erocarrera/pefile/blob/master/LICENSE)

### Steam, downloads, and archives

| Component | License | Use |
| --- | --- | --- |
| [JavaSteam](https://github.com/Longi94/JavaSteam/blob/master/LICENSE) | MIT | Local client library for Steam sign-in, downloads, achievements, and Cloud Saves |
| [ZXing](https://github.com/zxing/zxing/blob/master/LICENSE) | Apache-2.0 | Renders Steam Guard QR codes on the device |
| [Protocol Buffers](https://github.com/protocolbuffers/protobuf/blob/main/LICENSE) | BSD-3-Clause | Encodes Steam protocol messages |
| [OkHttp](https://github.com/square/okhttp), [Okio](https://github.com/square/okio), and [Ktor](https://github.com/ktorio/ktor/blob/main/LICENSE) | Apache-2.0 | Networking and I/O |
| [Kotlin](https://github.com/JetBrains/kotlin/blob/master/license/LICENSE.txt) and [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines/blob/master/LICENSE.txt) | Apache-2.0 | Runtime and asynchronous work for Steam libraries |
| [Bouncy Castle](https://www.bouncycastle.org/licence.html) | Bouncy Castle License (MIT-style) | Cryptography for Steam content |
| [zstd-jni](https://github.com/luben/zstd-jni/blob/master/LICENSE) | BSD-2-Clause | Decompresses Steam content |
| [Apache Commons Compress](https://commons.apache.org/proper/commons-compress/), [Commons Lang](https://commons.apache.org/proper/commons-lang/), and [Commons IO](https://commons.apache.org/proper/commons-io/) | Apache-2.0 | Archive handling and utility classes |
| [XZ for Java](https://github.com/tukaani-project/xz-java/blob/v1.10/COPYING) | 0BSD | LZMA and LZMA2 decompression for mods and Steam content |

The Android module lists the pinned versions of the app's direct dependencies.
[Dependency declarations](android/app/build.gradle.kts)

### Game and mod credits

- **Atma Weapon 2026.2.2** supplies the mod catalog and preview artwork used by the launcher.
  Credit goes to Saftle, Nino, and HawkX for the installer, FireHawkX for the Nexus Mods release,
  and the artists, arrangers, and mod authors listed there. Mod archives are downloaded using the
  catalog's links. [Atma Weapon credits and permissions](https://www.nexusmods.com/finalfantasy6/mods/2?tab=description)
- **FFVI_Explore** and **FF6ModManager** are credited as part of the original PC modding workflow.
- **FINAL FANTASY VI** is © Square Enix.
