# GameCore

Native Android gaming companion built with Kotlin and Jetpack Compose.

## Current status
- Game Library scans launchable installed apps and classifies games using Android category metadata plus conservative package/label hints. Manual classification overrides automatic classification and is stored locally.
- Live foreground game recognition uses Android Usage Access, which the user enables explicitly in system settings.
- Root Shell performs a read-only `su -c id` check. Shizuku access detects the manager, shows connection state and requests permission; its UserService runs a small allowlist of commands.
- The dashboard can use your own picture or video as its background (BACKGROUND in the header): one for all games and, optionally, one per game, which wins over the all-games one. Videos play muted and loop, and pause when the screen is not visible. The file you pick is copied into GameCore's private storage (up to 250 MB), so it keeps working if you delete the original, and removing a background deletes the copy. The dashboard centre shows real details of the selected game (version, target API, APK size, install and update dates, and last played when Usage Access is on) plus the saved performance mode, read-only. The mode is changed from the in-game overlay. Live PING / TEMP sit on the left, and the Launch button starts the booster and overlay.

### Game booster
Launching a game from GameCore starts a session. Each step is optional, reports what really happened, and is undone when the session ends.

| Step | What it does | Needs |
| --- | --- | --- |
| Background apps | Asks Android to stop cached processes of user-installed apps, then reports measured available RAM before and after. It can free little or nothing. System apps, the launcher, the keyboard and GameCore are never touched. | nothing |
| Game Mode | Sets Android's per-game Game Mode (performance for Overclock, Diablo and Performance; battery for the two saver modes). Reset to the system default on exit. Experimental, Android 12+. | Shizuku or root |
| Do Not Disturb | Optional, off by default. Priority interruptions only during the session, restored on exit. | Do Not Disturb access |

Options live on the Booster screen (BOOST on the dashboard), which also shows the last session's report.

The session ends when the game has been out of the foreground for 20 seconds, when the overlay is closed, or from the notification's Stop action. If the app dies mid-session, the next start restores Do Not Disturb and Game Mode. Closing detection needs Usage Access; without it the session lasts until you stop the overlay.

Not done, on purpose: no CPU or GPU clock writes, no thermal-limit bypass. Overclock and Diablo request Game Mode performance only; the booster report lists the clocks step as skipped.

### Overlay
Four layouts (Core, Compact, X Mode, Nostalgia). Core's two panels run the full screen height with a hatched chevron edge, the left one drawn into the camera notch. Every layout collapses to one thin glowing line that you can drag anywhere and that remembers its spot; tap it to bring the overlay back. The overlay runs as a foreground service so Android keeps it alive over a game; the dashboard OVERLAY button shows and toggles the real state and starts the overlay as soon as the permission is granted.

**Performance mode** is picked in the overlay (mode cards in Core, the mode chip in the other layouts). It is saved, shown read-only on the dashboard, and applied to the running game through Android's Game Mode when Shizuku or root is available. Each mode has its own colour (Overclock red, Diablo orange, Performance amber, Standard blue, Power Saver green, Ultra Power Saver teal); the overlay fades to it with a sweep down the panel edge, and plays a short startup animation when it opens. Animations follow the system animation setting.

**Readings:** battery, battery temperature and RAM.

**Tools** (Core shows all of them, the other layouts the first six). Everything a tool changes is put back when the session ends.

| Tool | What it does |
| --- | --- |
| Screenshot, Record | Android's capture consent applies. The panels tuck away first so they are not in the picture. Screenshots go to Pictures/GameCore and recordings to Movies/GameCore. |
| Timer | Countdown with presets; vibrates and plays the notification sound at zero. Long press cancels. |
| Stopwatch, Counter | Shown on a small floating readout you can drag. Long press resets. |
| Ping | TCP connect time to `1.1.1.1:443` every few seconds while it is on. No data is sent. |
| Flashlight | Camera torch, no permission needed. |
| Rotation lock, Max brightness | Need "Modify system settings". The previous setting comes back when the session ends. |
| Mute | Mutes the music stream and restores it afterwards. |
| DND, Vibration | Do Not Disturb needs its access grant; vibration switches the ringer mode. |
| Energy Cube (Boost) | Runs the background trim once and reports what was really freed. |

Volume and brightness have sliders. Not available to a normal app, so shown as a dash: FPS, CPU and GPU usage. Small-popup blocking is not built (it needs a notification listener).

Ping on the dashboard is the same TCP connect time and is measured only while the dashboard is on screen.

## Build
Requires JDK 17 and Android SDK Platform 36. Run `./gradlew assembleDebug` (Windows: `gradlew.bat assembleDebug`). The lightweight launcher downloads Gradle 8.13 on first use.

## Principles
- Honest capability reporting; unavailable metrics are not fabricated.
- Manual game classification overrides automatic classification.
- No thermal-limit bypass or fake RAM cleaner.
- Temporary system changes require snapshots, verification, rollback, and restore.