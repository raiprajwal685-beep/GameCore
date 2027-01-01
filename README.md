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

**Clock floors and refresh rate (Diablo and Overclock, root only).** Reads the CPU clusters and the GPU frequency range from the kernel, raises each one's minimum clock (Diablo: the first real step at or above 90% of the top clock; Overclock: the top clock) and reads every value back. Asks the screen for its highest refresh rate from 90 to 120 Hz. Every original value is recorded first and put back when the game ends, when the battery reaches 44 C or Android reports thermal throttling, or at the next start if the app was killed.

Not done, on purpose: no raising of a clock ceiling, nothing past the phone's stock top clock (Overclock means the stock maximum held, not clocks beyond stock), no thermal files touched, no thermal-limit bypass. A clock floor keeps the clocks high; it does not set a usage percentage, which depends on the game. Android can only limit a game's frame rate, never raise it, so the game's own FPS setting decides how high it renders; GameCore sets the display to 120 Hz so the game is able to reach it. The GPU is only raised when the phone has a standard GPU frequency file (Qualcomm and most Mali phones); phones that use private MediaTek files get the CPU only, and the booster report says so.

### Overlay
Seven layouts (Core, Compact, X Mode, Nostalgia, Neon Frame, Energy Rail, Orbit). Tap the layout button for the list, or long-press it to jump to the next one. Core's two panels run the full screen height with a hatched chevron edge, the left one drawn into the camera notch. **Neon Frame** is a purple glowing visor rim drawn around the whole screen, as if you were looking out of a helmet: only the purple rim is drawn (no blue or cyan parts, no panels) and the middle stays clear, so the game shows through and touches pass straight to it. Inside the rim float thin holographic dials, like the display inside a helmet: a GPU dial on the left and a CPU dial on the right (ticks and an arc that light up to the value, a ring with three dashes turning slowly, the number in the middle), a small RAM panel under the left dial and a battery panel under the right one, and the frame rate in a half dial in the bottom dome (full at 120). The dials lean a little toward the middle like the glass they sit on. A dial with no reading stays dark and shows a dash; a GPU clock is marked CLOCK ONLY and never drawn as a load. Two groups of tools sit along the bottom (the last one opens the Toolbox). A small control strip holds the three layout buttons (Compact, X Mode, Nostalgia), the mode, and the collapse and close buttons; drag it and it remembers its spot (it starts at the top centre). The rim pulses slowly, a band of light sweeps along it every few seconds, and an extra sweep plays when the performance mode changes. **Energy Rail** puts one slim rail on each screen edge (frame rate on the left, battery on the right); tap a rail and a flyout opens with the tools on the left or volume, brightness, the switches and live numbers on the right. **Orbit** is one round hub showing the frame rate inside a CPU ring; tap it and the mode, tools and layout buttons fan out around it. Neon Frame, Energy Rail and Core need landscape and fall back to Compact in portrait. Every layout reaches every tool: Core and Compact list all 13, X Mode and Energy Rail scroll through them, Neon Frame scrolls a tool row, and Nostalgia, Orbit and Neon Frame have a grid button that opens the **Toolbox**, one scrollable window with all the tools, the three switches, volume, brightness and the live numbers. Every layout collapses to one thin glowing line that you can drag anywhere and that remembers its spot; tap it to bring the overlay back. The overlay runs as a foreground service so Android keeps it alive over a game; the dashboard OVERLAY button shows and toggles the real state and starts the overlay as soon as the permission is granted.

**Overlay for any game.** With the OVERLAY switch on, GameCore watches which app is in front and, when it is a game (the same rule as the Games list, including your own manual choices), starts the booster session and shows the overlay's slim line, however the game was opened: home screen, app drawer or GameCore's Launch button. The panels stay tucked away until you tap the line. When the game leaves the screen for 20 seconds the session ends, everything is restored, and GameCore waits for the next game. The overlay's close button hides it for the current game only while the switch is on; the notification's Stop action, or switching OVERLAY off on the dashboard, turns it off for good. The switch is remembered and GameCore re-arms it when you open the app. It needs "Display over other apps" and Usage access (the OVERLAY button opens that setting if it is missing). Some phone makers stop background services to save battery; if the overlay does not appear, allow GameCore to run in the background in the phone's battery settings.

**Performance mode** is picked in the overlay (mode cards in Core, the mode chip in the other layouts). It is saved, shown read-only on the dashboard, and applied to the running game through Android's Game Mode when Shizuku or root is available. Each mode has its own colour (Overclock red, Diablo orange, Performance amber, Standard blue, Power Saver green, Ultra Power Saver teal); the overlay fades to it with a sweep down the panel edge, and plays a short startup animation when it opens. Animations follow the system animation setting.

**Overclock and Diablo** are the two modes made for rooted phones. With root they apply with no question. Without root, GameCore asks once whether to run them on Shizuku only, and remembers the answer. Both request Android's Game Mode performance (root or Shizuku). With root they also raise the CPU and GPU minimum clocks and the refresh rate (see the Clock floors row above), so Shizuku-only gets Game Mode performance and nothing more.

**Shizuku:** GameCore connects by itself once Shizuku is running and GameCore is allowed (the readers, Game Mode and the footer dot depend on that connection). The dots at the bottom left of the dashboard are green when root or Shizuku really works and red otherwise; tap one to see why or to ask for access.

**Readings:** battery, battery temperature and RAM. With Shizuku or root also FPS, frame time, CPU load and GPU load, see below.

**Tools** (Core shows all of them, the other layouts the first six). Everything a tool changes is put back when the session ends.

| Tool | What it does |
| --- | --- |
| Screenshot, Record | Android's capture consent applies; on Android 14 and newer GameCore asks for the whole screen, so there is no "share one app" picker (a single-app share only mirrors that app and gave no picture). The consent screen opens first and the panels tuck away right after, so they are not in the picture. Screenshots go to Pictures/GameCore and recordings to Movies/GameCore. Every stage says what happened (started, saved, or the reason it failed), and the recording size is picked from what the phone's video encoder supports. |
| Timer | Countdown with presets; vibrates and plays the notification sound at zero. Long press cancels. |
| Stopwatch, Counter | Shown on a small floating readout you can drag. Long press resets. |
| FPS readout | Floating FPS, frame time, CPU and GPU line you can drag, for when the panels are tucked away. Needs Shizuku or root. |
| Lock readout | Pins the floating readout where it is and lets every tap go through it to the game. Tap the tool again to unlock and drag it. Needs a readout (FPS, Timer, Stopwatch, Counter or Ping) to be showing. |
| Ping | TCP connect time to `1.1.1.1:443` every few seconds while it is on. No data is sent. |
| Flashlight | Camera torch, no permission needed. |
| Rotation lock, Max brightness | Need "Modify system settings". The previous setting comes back when the session ends. |
| Mute | Mutes the music stream and restores it afterwards. |
| DND, Vibration | Do Not Disturb needs its access grant; vibration switches the ringer mode. |
| Energy Cube (Boost) | Runs the background trim once and reports what was really freed. |
| Readout report | Collects what this phone exposes for FPS and GPU (device and chip, which GPU files exist, the game's surface names, the first rows of frame data) and saves it as `GameCore-readout-<time>.txt` in your Downloads folder (Android 10 and newer, no permission needed) as well as copying it to the clipboard, so it can be attached to a chat. It is in the Toolbox of every layout. Read-only: it changes nothing on the phone. Run it while the game is on screen. |

Volume and brightness have sliders. Small-popup blocking is not built (it needs a notification listener).

### FPS, frame time, CPU and GPU load

Android does not let a normal app read these (since Android 8), so GameCore reads them through the same two privileged paths as the booster: Shizuku first, then root. With neither, or when the phone does not expose a value, the readout is a dash and tapping it says why. A number is never made up.

| Reading | Where it comes from |
| --- | --- |
| FPS, frame time | SurfaceFlinger's frame timestamps for the game's surface (`dumpsys SurfaceFlinger --latency`). FPS is the frames shown in the newest second, frame time the average gap between them, "worst" the longest gap (a stutter shows up there). A paused game reads 0. Needs the game's package, which GameCore knows for any game while the overlay switch is on (see Overlay for any game). All the game's surfaces are tried and the busiest one wins; if a phone leaves the usual frame column empty, the other two columns are used. The age of the newest frame is only compared with the app's clock once a fresh frame has shown the two clocks agree; otherwise a game counts as paused when its newest frame stops moving between two looks. |
| FPS counter method | When `--latency` gives no frames, the game's own frame counter from SurfaceFlinger's time statistics (`dumpsys SurfaceFlinger --timestats -dump`, read-only, nothing is switched on) is read twice and the growth divided by the time between. Used before the whole-screen count. It works only on phones that keep those statistics; the format is the one Android's source prints and is not yet confirmed on a phone. |
| FPS fallback | If a phone gives no frame data for the game's own surface (or never lists it), GameCore counts how often the whole screen was updated (`service call SurfaceFlinger 1013`, a read-only counter) and shows that as FPS. The frame line then says SCREEN instead of FRAME, and the tap explanation says so. It follows the game closely, but it is a whole-screen count, not the game's own. |
| CPU load | Difference between two `/proc/stat` readings: overall load and the busiest core. The first reading after a pause says "measuring". |
| GPU load | A vendor load file when the phone has one the shell may read (Adreno `kgsl`, Mali, Exynos and MediaTek paths, including wildcard folders such as `/sys/devices/platform/*mali*`). If none of the fixed files has one, a read-only scan of the GPU folders looks for files with a load-style name (utilization, busy, load and a few more) and accepts one only when its first number is 0 to 100; the Readout report lists the GPU folder contents so a missing file name can be added. |
| GPU clock | When the phone has no GPU load file, the GPU clock in MHz is shown instead (for example 614M, with MHz under it), read from the usual clock files (`kgsl`, `devfreq`, Samsung and MediaTek paths). A clock is not a load, so it is never shown as a percentage; the gauge fills as a share of the highest clock the phone lists. If there is no clock file either, it stays a dash with the reason. |

Only a fixed list of read-only commands can run; the one free argument, a surface name, must pass a strict character check. Sampling happens about every 1.5 s, only while the panels are open or the FPS readout is on and the screen is on.

**Checked so far:** the parsers and the sampling logic run against sample output on a computer (210 checks, including the clock floors and their safety checks, reading the app in front, stutter, paused games, wrong clocks, a phone whose SurfaceFlinger clock is far from the app's, rejected input, real-looking surface names, the screen-update fallback, the frame counter method, the GPU folder scan, shell syntax of every probe script and GPU clock units). **Not yet checked on a phone:** the exact text SurfaceFlinger prints differs between Android versions and makers, and some builds report no frames for some surfaces. If that happens on your phone the FPS stays a dash with a reason. The **Readout report** tool copies exactly the output needed to fix it. Version 1.0.16 fixed one such case found by reading the code: surface names on Android 12 and newer contain an `@`, which the safety check rejected, so no frame data was ever requested. Version 1.0.17 removed two more ways to end up with nothing: the age check that threw away every reading on a phone whose frame clock differs from the app's, and the lack of any second method (the screen-update count and the GPU clock above).

Ping on the dashboard is the same TCP connect time and is measured only while the dashboard is on screen.

## Installing updates
A new APK installs over the old one only if both carry the same signing key and the new `versionCode` is higher. CI signs with a fixed key kept encrypted in `signing/` (see `signing/README.md`); the one secret it needs is `GAMECORE_SIGNING_PASSPHRASE` (GitHub repository, Settings, Secrets and variables, Actions). Every CI run prints the APK's certificate fingerprint, and fails if it is not the GameCore key. A run without the secret still builds, with a warning, but its APK cannot update an install made from a different key. Builds signed with a different key (every earlier CI build) must be uninstalled once; that clears the app's settings and permissions.

## Build
Requires JDK 17 and Android SDK Platform 36. Run `./gradlew assembleDebug` (Windows: `gradlew.bat assembleDebug`). The lightweight launcher downloads Gradle 8.13 on first use.

## Principles
- Honest capability reporting; unavailable metrics are not fabricated.
- Manual game classification overrides automatic classification.
- No thermal-limit bypass or fake RAM cleaner.
- Temporary system changes require snapshots, verification, rollback, and restore.