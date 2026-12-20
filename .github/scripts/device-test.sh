#!/usr/bin/env bash
# Runs CaffeineDose on a connected device or emulator and checks that the screen stays on while a
# timer runs (screen state, wake lock, overlay, process, foreground service, notification), and that everything is
# released once it ends. Save only the sampled state and verdicts, never raw device logs.
#
# Use a disposable emulator. The scenarios change the screen timeout, lock settings and overlay permission.
# Usage: device-test.sh <debug APK> [output directory]
set -euo pipefail

apk=$1
out=${2:-device-test}
pkg=io.github.abhik9.caffeinedose.debug
ns=io.github.abhik9.caffeinedose
tile="$pkg/$ns.tile.AwakeTileService"
receiver="$pkg/$ns.automation.AutomationReceiver"
# Short, so that a screen that is not held turns off quickly.
screen_timeout_s=15
failures=0

mkdir -p "$out"
: > "$out/timeline.txt"

device() { adb shell "$@" | tr -d '\r'; }

# Consume the full dump under pipefail. A missing state must fail the check, even after a stop.
wakefulness() { awk -F= '/^ *mWakefulness=/ && !found { print $2; found=1 } END { if (!found) exit 1 }'; }

wake() {
  for _ in 1 2 3 4 5; do
    device input keyevent KEYCODE_WAKEUP
    device wm dismiss-keyguard || true
    sleep 1
    if [ "$(device dumpsys power | wakefulness)" = Awake ]; then return; fi
  done
  echo "Could not wake the device up" | tee -a "$out/summary.txt" >&2
  return 1
}

# Active wake locks only: the dump also lists the history of the wake locks.
held_lock() {
  awk '/Wake Locks: size=/ { active=1; section=1; next }
       /^ *$/ { active=0 }
       active && /CaffeineDose:screen/ { held=1 }
       END { if (!section) exit 1; print held+0 }'
}

click_tile() {
  # The tile must be visible to be clicked.
  device cmd statusbar expand-settings
  sleep 2
  device cmd statusbar click-tile "$tile"
  sleep 1
  device cmd statusbar collapse
}

automation() { # <action> [duration in seconds]
  local extras=()
  if [ $# -gt 1 ]; then extras=(--el duration "$2"); fi
  device am broadcast -n "$receiver" -a "$ns.action.$1" "${extras[@]}" > /dev/null
}

# Bring the app to the foreground so Android permits the automation START, then sample the service with the app in the background.
start_from_app() { # <duration in seconds>
  wake
  device am start -W -n "$pkg/$ns.ui.MainActivity" > /dev/null
  sleep 2
  automation START "$1"
  sleep 1
  device input keyevent KEYCODE_HOME
}

verdict() { # <scenario> <ok> <description>
  if [ "$2" = 1 ]; then
    echo "PASS $1: $3" | tee -a "$out/summary.txt"
  else
    echo "FAIL $1 (expected $3). See timeline.txt" | tee -a "$out/summary.txt"
    failures=$((failures + 1))
  fi
}

# A tile click is asynchronous. The service posts its notification before acquiring the lock.
# Require the screen to stay awake throughout startup, then demand the lock on every sample.
wait_for_hold() {
  local power
  for _ in {1..8}; do
    power=$(device dumpsys power) || return 1
    [ "$(wakefulness <<< "$power")" = Awake ] || return 1
    if [ "$(held_lock <<< "$power")" = 1 ]; then return 0; fi
    sleep 1
  done
  return 1
}

# Sample at one-second intervals plus adb latency for <seconds>, then check <expectation>.
# - held: a timer runs, the screen stays on, held by the service, in the same process (and by the overlay with
#   "overlay"),
# - released: nothing is held and the screen turns off after the usual timeout.
sample() { # <scenario> <seconds> <expectation> [overlay]
  local scenario=$1 seconds=$2 expectation=$3 with_overlay=${4:-}
  local start now power state lock pid foreground notification overlay ok=1 first_pid="" shown=0
  if [ "$expectation" = held ] && ! wait_for_hold; then
    echo "$scenario failed to acquire the wake lock while awake" | tee -a "$out/timeline.txt"
    ok=0
  fi
  start=$(date +%s)
  while now=$(date +%s); [ $((now - start)) -lt "$seconds" ]; do
    # Read screen state and the active lock from the same snapshot.
    power=$(device dumpsys power)
    state=$(wakefulness <<< "$power")
    lock=$(held_lock <<< "$power")
    pid=$(device pidof "$pkg" || true)
    foreground=$(device dumpsys activity services "$pkg" | awk '/isForeground=true/ { found=1 } END { print found+0 }')
    notification=$(device cmd notification list | awk -v key="|$pkg|1|" 'index($0, key) { found=1 } END { print found+0 }')
    overlay=$(device dumpsys window windows | awk '/u0 CaffeineDose}/ { found=1 } END { print found+0 }')
    printf '%-16s t=%3ss screen=%-8s pid=%-6s foreground=%s notification=%s overlay=%s lock=%s\n' \
      "$scenario" $((now - start)) "$state" "${pid:-none}" "$foreground" "$notification" "$overlay" "${lock:-none}" |
      tee -a "$out/timeline.txt"
    if [ "$expectation" = held ]; then
      if [ -z "$first_pid" ]; then first_pid=$pid; fi
      if [ -z "$pid" ] || [ "$pid" != "$first_pid" ] || [ "$state" != Awake ] ||
        [ "$lock" != 1 ] || [ "$foreground" != 1 ] || [ "$notification" != 1 ]; then ok=0; fi
      if [ "$overlay" != 0 ]; then shown=1; fi
    fi
    sleep 1
  done
  case $expectation in
    held)
      if [ -n "$with_overlay" ] && [ "$shown" = 0 ]; then ok=0; fi
      verdict "$scenario" "$ok" "an awake screen, foreground service, notification, wake lock${with_overlay:+ and overlay} in one process"
      ;;
    released)
      # The last sample: the screen must be off, and nothing held.
      if [ "$state" != Asleep ] && [ "$state" != Dozing ]; then ok=0; fi
      if [ "$lock" != 0 ] || [ "$overlay" != 0 ] || [ "$foreground" != 0 ] || [ "$notification" != 0 ]; then ok=0; fi
      verdict "$scenario" "$ok" "screen off with all timer resources released"
      ;;
  esac
}

# The emulator reports a completed boot before every system service answers.
service_ready() { [[ $(device service check "$1") == *": found" ]]; }

for attempt in {1..60}; do
  if service_ready power && service_ready input && service_ready window && service_ready notification; then
    break
  fi
  if [ "$attempt" = 60 ]; then
    echo "Android system services did not become ready" >&2
    exit 1
  fi
  sleep 3
done
sleep 10

api=$(device getprop ro.build.version.sdk)
echo "Android API $api" | tee "$out/summary.txt"

adb install -r "$apk" > /dev/null
if [ "$api" -ge 33 ]; then device pm grant "$pkg" android.permission.POST_NOTIFICATIONS; fi
device settings put global stay_on_while_plugged_in 0
device svc power stayon false
device settings put system screen_off_timeout $((screen_timeout_s * 1000))
device locksettings set-disabled true || true
device cmd statusbar add-tile "$tile" || true
started=$(device date +%s).000

# Without timer, the screen turns off after the timeout: checks that the device and this script behave as expected.
wake
sample baseline 25 released

start_from_app 300
sample app 40 held
automation STOP
sample app-stopped 25 released

wake
click_tile
sample tile 40 held
click_tile
sample tile-stopped 25 released

# The screen is held until the timer ends, then turns off after the usual timeout.
# Allow time for service startup on slow images and for the normal screen timeout after expiry.
start_from_app 45
sample expiring 25 held
sample expired 45 released

# With "Display over other apps": the invisible window keeps the screen on too, for devices ignoring the wake lock.
device appops set "$pkg" SYSTEM_ALERT_WINDOW allow
start_from_app 300
sample overlay 30 held overlay
automation STOP
sample overlay-stopped 25 released
device appops set "$pkg" SYSTEM_ALERT_WINDOW default

# Scope the crash check to this package and run. Do not clear the device log or print its contents.
crash_free=$(device logcat -b crash -d -T "$started" -v raw |
  awk -v process="Process: $pkg," 'index($0, process) { crashed=1 } END { print crashed ? 0 : 1 }')
verdict crashes "$crash_free" "no app crashes during the scenarios"

echo "Failures: $failures" | tee -a "$out/summary.txt"
exit $((failures > 0 ? 1 : 0))
