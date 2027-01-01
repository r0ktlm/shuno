#!/usr/bin/env bash
set -euo pipefail

APP_APK="$(find apks -name 'app-debug.apk' | head -n 1)"
TEST_APK="$(find apks -name 'app-debug-androidTest.apk' | head -n 1)"

if [[ -z "$APP_APK" || -z "$TEST_APK" ]]; then
  echo "ERROR: Debug APKs not found under apks/" >&2
  find apks -maxdepth 4 -print >&2 || true
  exit 1
fi

echo "Installing $APP_APK and $TEST_APK"
adb install -r "$APP_APK"
adb install -r "$TEST_APK"

OUT="$(adb shell am instrument -w -e class app.shuno.voice.EngineInstrumentedTest app.shuno.voice.debug.test/androidx.test.runner.AndroidJUnitRunner)"
echo "$OUT"
echo "$OUT" | grep -q "OK ("
