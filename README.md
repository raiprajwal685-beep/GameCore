# GameCore

Native Android gaming companion built with Kotlin and Jetpack Compose.

## Current status
Game Library v1 scans launchable installed apps, groups them into Games, Normal apps, and Unrecognized, and stores manual classification overrides locally. Automatic game detection uses Android category metadata and may need manual correction.

Performance modes, system tuning, live FPS measurement, and overlays remain scaffolding; they do not currently change device settings.

## Build
Requires JDK 17 and Android SDK Platform 36. Run `./gradlew assembleDebug` (Windows: `gradlew.bat assembleDebug`). The lightweight launcher downloads Gradle 8.13 on first use.

## Principles
- Honest capability reporting; unavailable metrics are not fabricated.
- Manual game classification overrides automatic classification.
- No thermal-limit bypass or fake RAM cleaner.
- Temporary system changes require snapshots, verification, rollback, and restore.