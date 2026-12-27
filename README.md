# GameCore

Native Android gaming companion built with Kotlin and Jetpack Compose.

## Current status
- Game Library scans launchable installed apps and classifies games using Android category metadata plus conservative package/label hints. Manual classification overrides automatic classification and is stored locally.
- Live foreground game recognition uses Android Usage Access, which the user enables explicitly in system settings.
- Root Shell performs a read-only `su -c id` check. Shizuku access detects the manager, shows connection state and requests permission; its UserService runs a small allowlist of commands.
- The dashboard saves the selected mode, shows live PING / TEMP and starts the overlay and booster from the Launch button.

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
Four layouts (Core, Compact, X Mode, Nostalgia; Core's two panels run the full screen height with a hatched chevron edge, the left one drawn into the camera notch; every layout collapses to one slim trigger that you can drag anywhere and that remembers its spot, tap it to bring the overlay back) with battery, battery temperature and RAM readings, volume and brightness sliders, DND and vibration switches, screenshot and screen recording (Android's capture consent applies), counter, stopwatch and a Boost button. It runs as a foreground service so Android keeps it alive over a game; the dashboard OVERLAY button shows and toggles the real state and starts the overlay as soon as the permission is granted.

Not available to a normal app, so shown as a dash: FPS, CPU and GPU usage. The "small popups" switch stores a preference only; the notification listener is not built. Timer is not built.

Ping is a TCP connect time to `1.1.1.1:443`, measured only while the dashboard is on screen. No data is sent.

## Build
Requires JDK 17 and Android SDK Platform 36. Run `./gradlew assembleDebug` (Windows: `gradlew.bat assembleDebug`). The lightweight launcher downloads Gradle 8.13 on first use.

## Principles
- Honest capability reporting; unavailable metrics are not fabricated.
- Manual game classification overrides automatic classification.
- No thermal-limit bypass or fake RAM cleaner.
- Temporary system changes require snapshots, verification, rollback, and restore.