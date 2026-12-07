# GameCore

Native Android gaming companion built with Kotlin and Jetpack Compose.

## Status
Initial project scaffold and dashboard UI only. No performance tuning, live FPS measurement, or overlay actions are active yet. Those features will be added only after device/API support is verified.

## Build
Requires JDK 17 and Android SDK Platform 36. Run `./gradlew assembleDebug` (Windows: `gradlew.bat assembleDebug`). The lightweight launcher downloads Gradle 8.13 on first use.

## Principles
- Honest capability reporting; unavailable metrics are not fabricated.
- Manual game classification overrides automatic classification.
- No thermal-limit bypass or fake RAM cleaner.
- Temporary system changes require snapshots, verification, rollback, and restore.
