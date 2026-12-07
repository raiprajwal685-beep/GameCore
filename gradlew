#!/usr/bin/env sh
set -eu
V=8.13
B="${GRADLE_USER_HOME:-$HOME/.gradle}/gamecore-wrapper"
G="$B/gradle-$V/bin/gradle"
if [ ! -x "$G" ]; then mkdir -p "$B"; command -v curl >/dev/null; command -v unzip >/dev/null; curl -fL "https://services.gradle.org/distributions/gradle-$V-bin.zip" -o "$B/g.zip"; unzip -q -o "$B/g.zip" -d "$B"; fi
exec "$G" "$@"
