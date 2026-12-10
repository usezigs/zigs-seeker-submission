#!/usr/bin/env bash
set -euo pipefail
umask 077

root="$(cd "$(dirname "$0")/../.." && pwd)"
gradle="${ZIGS_GRADLE:-$root/android/gradlew}"
work="$(mktemp -d)"
staged=0

cleanup() {
  if (( staged )); then
    adb shell run-as app.zigs.android rm -f cache/synthetic-web-setup.json cache/synthetic-native-reply.json \
      cache/synthetic-native-pairing.json cache/synthetic-native-wallet-update.json \
      cache/synthetic-browser-wallet-update.json >/dev/null 2>&1 || true
  fi
  rm -rf "$work"
}
trap cleanup EXIT

cd "$root"
adb get-state >/dev/null
"$gradle" -p android --console=plain :app:assembleDebug :app:assembleDebugAndroidTest \
  > "$work/gradle.log" 2>&1 || {
    tail -25 "$work/gradle.log" | sed -E 's|/Users/[^/[:space:]]+|[home]|g' >&2
    exit 1
  }
adb install -r android/app/build/outputs/apk/debug/app-debug.apk >/dev/null
adb install -r -t android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null

node android/test/mixed/file-setup-cross.mjs create > "$work/browser.json"
staged=1
adb shell -T run-as app.zigs.android sh -c "'mkdir -p cache && cat > cache/synthetic-web-setup.json'" < "$work/browser.json"
adb shell am instrument -w -e class app.zigs.android.FileWalletSetupTest -e webFileFixture 1 \
  app.zigs.android.test/androidx.test.runner.AndroidJUnitRunner > "$work/android.log" 2>&1
if ! rg -q '^OK \(5 tests\)$' "$work/android.log"; then
  tail -28 "$work/android.log" | sed -E 's|/Users/[^/[:space:]]+|[home]|g' >&2
  exit 1
fi
rg '^Time:|^OK ' "$work/android.log"
adb exec-out run-as app.zigs.android cat cache/synthetic-native-reply.json > "$work/reply.json"
adb exec-out run-as app.zigs.android cat cache/synthetic-native-pairing.json > "$work/archive.json"
node android/test/mixed/file-setup-cross.mjs reply "$work/browser.json" "$work/reply.json"
node android/test/mixed/file-setup-cross.mjs archive "$work/archive.json"
adb exec-out run-as app.zigs.android cat cache/synthetic-native-wallet-update.json > "$work/native-update.json"
node android/test/mixed/file-setup-cross.mjs wallet-update "$work/native-update.json" > "$work/web-update.json"
adb shell -T run-as app.zigs.android sh -c "'cat > cache/synthetic-browser-wallet-update.json'" < "$work/web-update.json"
adb shell am instrument -w -e class 'app.zigs.android.FileWalletSetupTest#nativeJournalReopensAndImportsTheBrowserWalletUpdate' \
  -e webWalletUpdate 1 app.zigs.android.test/androidx.test.runner.AndroidJUnitRunner > "$work/web-update.log" 2>&1
if ! rg -q '^OK \(1 test\)$' "$work/web-update.log"; then
  tail -28 "$work/web-update.log" | sed -E 's|/Users/[^/[:space:]]+|[home]|g' >&2
  exit 1
fi
echo "Web and Android verified signed wallet updates in both directions."
