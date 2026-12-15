# GameCore

Native Android gaming companion built with Kotlin and Jetpack Compose.

## Current status
- Game Library scans launchable installed apps and classifies games using Android category metadata plus conservative package/label hints.
- Manual game classification overrides automatic classification and is stored locally.
- Live foreground game recognition uses Android Usage Access. The user must explicitly enable it in system settings.
- Root Shell performs a read-only `su -c id` check and reports whether root shell access is granted. It does not execute arbitrary commands or modify device settings.\n- Shizuku access screen detects the manager/service, displays connection state, and requests Shizuku permission. It does not execute privileged operations yet.

Performance modes, system tuning, live FPS measurement, and overlays remain scaffolding; they do not currently change device settings. Shizuku integration currently covers detection and permission only; hybrid command execution is a separate, unimplemented milestone.

## Build
Requires JDK 17 and Android SDK Platform 36. Run `./gradlew assembleDebug` (Windows: `gradlew.bat assembleDebug`). The lightweight launcher downloads Gradle 8.13 on first use.

## Principles
- Honest capability reporting; unavailable metrics are not fabricated.
- Manual game classification overrides automatic classification.
- No thermal-limit bypass or fake RAM cleaner.
- Temporary system changes require snapshots, verification, rollback, and restore.