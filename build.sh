#!/usr/bin/env bash
# Builds the app and leaves the APK in dist/.
#   ./build.sh            runs the tests and generates the APK
#   ./build.sh install    also installs it on the connected phone or emulator
set -euo pipefail
cd "$(dirname "$0")"

# Finds a JDK 17 or later: JAVA_HOME, ~/.jdks and those of the system.
java_version() { "$1/bin/javac" -version 2>&1 | sed -nE 's/^javac ([0-9]+).*/\1/p'; }
JDK=""
for path in "${JAVA_HOME:-}" "$HOME"/.jdks/* /usr/lib/jvm/*; do
    [ -n "$path" ] && [ -x "$path/bin/javac" ] || continue
    version=$(java_version "$path")
    if [ "${version:-0}" -ge 17 ]; then JDK="$path"; break; fi
done
if [ -z "$JDK" ]; then
    echo "JDK 17 or later not found. Install it with: sudo apt install openjdk-21-jdk-headless" >&2
    exit 1
fi
export JAVA_HOME="$JDK"

SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
if [ ! -f local.properties ]; then
    [ -d "$SDK" ] || { echo "Android SDK not found in $SDK" >&2; exit 1; }
    echo "sdk.dir=$SDK" > local.properties
fi

./gradlew testDebugUnitTest assembleRelease
mkdir -p dist
cp app/build/outputs/apk/release/app-release.apk dist/rs1-iptv.apk
echo "APK ready: $(pwd)/dist/rs1-iptv.apk ($(du -h dist/rs1-iptv.apk | cut -f1))"

if [ "${1:-}" = "install" ]; then
    "$SDK/platform-tools/adb" install -r dist/rs1-iptv.apk
fi
