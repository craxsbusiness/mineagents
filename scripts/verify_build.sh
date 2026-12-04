#!/usr/bin/env bash
# Quick local sanity check — run from the repo root.
set -euo pipefail

echo "== Gradle wrapper =="
./gradlew --version

echo "== Unit tests =="
./gradlew testDebugUnitTest --no-daemon --stacktrace

echo "== Assemble Debug APK =="
./gradlew assembleDebug --no-daemon --stacktrace

echo "== APK location =="
find app/build/outputs -name '*.apk' -printf '%p %s bytes\n'

echo "== Done =="