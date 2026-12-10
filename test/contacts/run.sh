#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "$0")/../../.." && pwd)"
work="$(mktemp -d)"
gradle="${ZIGS_GRADLE:-$root/android/gradlew}"
service_pid=
relay_forwarded=0
fixture_forwarded=0
cleanup() {
  if [[ -n "$service_pid" ]]; then kill "$service_pid" 2>/dev/null || true; fi
  if (( relay_forwarded )); then adb reverse --remove tcp:18782 >/dev/null 2>&1 || true; fi
  if (( fixture_forwarded )); then adb reverse --remove tcp:18783 >/dev/null 2>&1 || true; fi
  rm -rf "$work"
}
trap cleanup EXIT

cd "$root"
adb get-state >/dev/null
if adb reverse --list | awk '$2 == "tcp:18782" || $2 == "tcp:18783" { found = 1 } END { exit !found }'; then
  echo "The phone already uses one of the contact fixture ports." >&2
  exit 1
fi

"$gradle" -p android --console=plain :app:assembleDebug :app:assembleDebugAndroidTest > "$work/gradle.log" 2>&1 || {
  echo "Could not build the native Android contact test." >&2
  tail -25 "$work/gradle.log" | sed -E 's#/Users/[^ /]+#[home]#g' >&2
  exit 1
}
node "$root/android/test/contacts/peer.mjs" "$root" "$work" > "$work/peer.log" 2>&1 &
service_pid=$!
for _ in {1..25}; do
  if rg -q '^Isolated contact relay ready$' "$work/peer.log"; then break; fi
  if ! kill -0 "$service_pid" 2>/dev/null; then break; fi
  sleep 1
done
if ! rg -q '^Isolated contact relay ready$' "$work/peer.log"; then
  echo "The isolated web contact peer could not start." >&2
  rg '^[A-Za-z]*Error' "$work/peer.log" | sed -E 's#/Users/[^ /]+#[home]#g' >&2 || true
  exit 1
fi

adb install -r android/app/build/outputs/apk/debug/app-debug.apk >/dev/null
adb install -r -t android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null
adb reverse tcp:18782 tcp:18782 >/dev/null
relay_forwarded=1
adb reverse tcp:18783 tcp:18783 >/dev/null
fixture_forwarded=1
adb shell am instrument -w -e class app.zigs.android.ContactChatTest -e contactFixture 1 \
  app.zigs.android.test/androidx.test.runner.AndroidJUnitRunner > "$work/test.log" 2>&1
if ! rg -q '^OK \(1 test\)$' "$work/test.log"; then
  awk '/^Time:|^Tests run:|^FAILURES|^INSTRUMENTATION_CODE:/{print}' "$work/test.log" >&2
  rg '^(java\.lang\.(AssertionError|IllegalArgumentException|IllegalStateException)|app\.zigs\.android\.WalletFlowError|kotlinx\.coroutines\.TimeoutCancellationException):' \
    "$work/test.log" | sed -E 's#/Users/[^ /]+#[home]#g' | head -3 >&2 || true
  exit 1
fi
echo "Android and web exchanged verified contact messages and Zcash payment requests."
