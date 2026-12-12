# <img src="fastlane/metadata/android/en-US/images/icon.png" alt="" width="48" align="top"> CaffeineDose

[![CI](https://github.com/abhi-k9/CaffeineDose/actions/workflows/ci.yml/badge.svg)](https://github.com/abhi-k9/CaffeineDose/actions/workflows/ci.yml)

CaffeineDose keeps your screen on for a set amount of time, then lets it turn off normally again, without changing your
screen timeout setting.

Download it from the [latest release](https://github.com/abhi-k9/CaffeineDose/releases/latest) (see
[verifying a download](#verifying-a-download)). It is a sibling of [ZzzTimer](https://github.com/abhi-k9/ZzzTimer): where
ZzzTimer acts when the timer *ends*, CaffeineDose holds the screen *while* it runs (see [NOTICE](NOTICE)).

For a first development build, start with [Building](#building).

## Usage

- **Quick Settings tile**: tap to keep the screen on for the default duration, tap again to stop.
- **Home screen widget**: the same as the tile, from the home screen. 1×1 by default, it shows more once resized.
- **Tap again for longer** (optional): each tap on the tile or the widget starts the next, longer step of your choice
  (15 min → 1 h → 4 h by default, possibly "while charging"), and a tap after the last one stops.
- **Launcher shortcuts** (long press on the app icon, once the app has been opened): keep awake for 15 min, 1 h, while
  charging, or stop.
- **Notification** lets you extend, reduce or stop a timer. The reduce action disappears when the remaining time
  reaches your chosen step. Dismissing the notification (available since Android 14) stops the timer. Turning the
  screen off also stops it unless you disable that setting.
- **App** opens from the launcher, a notification tap or a long press on the tile. Choose a preset or enter hours and
  minutes. For 90 minutes, enter 1 hour and 30 minutes. A blank field counts as zero. The maximum is 24 hours.
  Correct any highlighted values or choose a preset to replace them. The cards below the timer control durations,
  shortcuts, battery limits, appearance, automation and diagnostics.

**While charging**: keep the screen on until the charger is unplugged (for at most 24 hours), from the app, with
automation, or as a step of the tile and widget.

**Battery** (optional, in the app settings): let the screen turn off once the battery drops to a level of your choice
(15% by default), or when Battery Saver turns on. Neither applies while the phone is charging.

While the screen is kept on, the device doesn't lock automatically either: stop the timer, or turn the screen off,
before leaving it unattended.

On some phones, e.g. Samsung, the screen turns off anyway unless *Keep the screen on over other apps* is allowed in the
app (see [how it works](#how-it-works)).

## Automation

Tools like [Tasker](https://tasker.joaoapps.com/) or `adb` can control the timer with explicit broadcasts to
`io.github.abhik9.caffeinedose/.automation.AutomationReceiver` for release builds. For a debug build, use
`io.github.abhik9.caffeinedose.debug/io.github.abhik9.caffeinedose.automation.AutomationReceiver`. This can be turned off in the app settings.

| Action (`io.github.abhik9.caffeinedose.action.…`) | Effect                                                         |
|---------------------------------------------------|----------------------------------------------------------------|
| `START`                                           | Keeps the screen on for `duration` seconds, or the default     |
| `START_WHILE_CHARGING`                            | Keeps the screen on until the charger is unplugged             |
| `UPDATE`                                          | Adds `duration` seconds (can be negative) to the running timer |
| `INCREMENT` / `DECREMENT`                         | Extends / reduces the running timer by the configured step     |
| `TOGGLE`                                          | Starts the default timer, or stops the running one             |
| `STOP`                                            | Stops the running timer                                        |

`duration` is a `long` or `int` extra, capped to 24 hours:

```bash
adb shell am broadcast -n io.github.abhik9.caffeinedose/.automation.AutomationReceiver \
  -a io.github.abhik9.caffeinedose.action.START --el duration 600
```

Since Android 12, starting a timer while the app is in the background may be refused (a toast says so): turning off
battery optimization for CaffeineDose lifts this restriction. Changing or stopping a running timer always works.

## Diagnostics

To investigate an issue, turn on **Record diagnostics** in the app settings, reproduce it, then **Export log** to a
file. The log records what the app does and why (timer operations and where they come from, the service, wake lock and
overlay, the screen turning on and off, the power supply, a heartbeat while a timer runs, permissions, crashes), and the
export starts with a snapshot of the app and device state. It is off by default (on in debug builds), capped at about
512 KB, and never leaves the device unless exported (see the [privacy policy](PRIVACY.md)).

**Export log** shows the recorded size as entries arrive. **Clear log** asks for confirmation and deletes both local
log files. If recording is still on, the next event starts a fresh log.

## How it works

- `FLAG_KEEP_SCREEN_ON` only works while one of the app's windows is visible. To keep the screen on over other apps, a
  foreground service ([`specialUse`](https://developer.android.com/develop/background-work/services/fgs/service-types#special-use)
  type, without time limit) holds a deprecated but still supported
  [`SCREEN_BRIGHT_WAKE_LOCK`](https://developer.android.com/reference/android/os/PowerManager#SCREEN_BRIGHT_WAKE_LOCK).
- Some devices ignore that wake lock while the app isn't visible (seen on a Samsung Galaxy S24 Ultra with Android 16).
  With the optional *Display over other apps* permission, the service also shows an invisible, untouchable 1×1 window
  with [`FLAG_KEEP_SCREEN_ON`](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#FLAG_KEEP_SCREEN_ON),
  which the window manager always honors.
- The app keeps the requested timer in process memory. The service owns the wake lock and overlay. Android releases
  both when the process dies, and the next process starts with an idle timer.
- The deadline is tracked on the monotonic `elapsedRealtime` clock: changing the time or time zone doesn't affect it.
  The wake lock times out at the deadline as a safety net, and is released with
  [`ON_AFTER_RELEASE`](https://developer.android.com/reference/android/os/PowerManager#ON_AFTER_RELEASE): the screen then
  turns off after the usual timeout, instead of right away.
- Where the tile or the widget isn't allowed to start a foreground service, it starts it from an invisible activity
  instead. The launcher shortcuts always go through that activity.
- The battery limits and "while charging" follow the system's battery broadcasts, received by the service while a timer
  runs: no extra permission, and nothing runs in between.
- The widgets are updated after every timer change. Should the system end the app while a timer runs, an inexact alarm
  at its deadline still brings them back to the idle state.

### Following a timer through the code

1. A tap in the app reaches `MainViewModel`. The tile and widget share `tapShortcut`, and the automation receiver uses
   `Automation.parse`. Each entry point calls `Context.awakeTimer()` in `CaffeineDose.kt` to connect the same Kotlin
   timer logic to Android.
2. `AwakeTimer` in `:core` reads the current settings, checks notification and power requirements, and computes a
   monotonic deadline. Each adjustment samples elapsed time once. Extending a live timer adds to its deadline, and
   refreshing the notification keeps that deadline. Extending an overdue timed session starts counting from the tap.
   It returns a `StartResult` so the caller can show the timer, request permission or explain a refusal.
3. `ServiceScreenKeeper` publishes the requested timer to the process-wide `AwakeState.timers` flow. On a new start it
   requests a foreground service. If Android refuses the request, the keeper restores the previous timer. A stop clears the
   requested timer immediately. If a foreground start is pending, the service posts its notification before stopping.
4. `AwakeService.update` applies the latest state to the wake lock, overlay and notification on the main thread.
   The lock timeout spans the remaining duration. For a 30-minute timer with a 10-minute reduction step,
   `DoseNotification` requests a check after 20 minutes to remove the reduce action. The next check ends the timer.
   A delayed dismissal carries its original deadline so `AwakeTimer.end` can ignore it after an extension.
5. The activity counts down to `Timer.deadline`. When Android reports a clock or time zone change, the service
   recalculates the display timestamp (`endsAt`) and refreshes the notification and shortcuts. The elapsed deadline
   also identifies the editor draft, so a clock change preserves an edit in progress.
6. `AwakeTimer.onChange` triggers `refreshShortcuts` after a successful tap. It updates all widgets in one pass.
   Only the open tile needs immediate feedback from `ShortcutHost.render`. The launcher owns the widget views, so
   they can outlive the app process. `AwakeWidget` schedules one non-waking, inexact refresh at the deadline,
   including the safety deadline of a charging session.

The core tests use a fake clock, screen keeper and power source. Use them when changing timer policy or duration
boundaries. Use an Android test for behavior that depends on framework identity, activity recreation or system services.

### Following a diagnostics event

`DiagnosticsLog.record` captures the timestamp and message on the calling thread while the event state is available.
One background writer orders appends, exports and clears. A crash handler writes synchronously under the same file
lock because the process may exit before queued work runs. Export copies the two local files oldest first, releases
the lock, then writes to the document provider. The writer publishes the combined file size to `MainViewModel`.
Permission checks run independently when the activity resumes or a timer action reports a missing permission.

To change recording or rotation, start with [DiagnosticsLog.kt](app/src/main/kotlin/io/github/abhik9/caffeinedose/diagnostics/DiagnosticsLog.kt).
[DiagnosticsLogTest.kt](app/src/androidTest/kotlin/io/github/abhik9/caffeinedose/DiagnosticsLogTest.kt) exercises the
real file queue in a temporary directory. [TimerControlsTest.kt](app/src/androidTest/kotlin/io/github/abhik9/caffeinedose/TimerControlsTest.kt)
covers the settings dialogs and activity recreation.

## Building

### First debug run

1. Clone the repository and enter the directory containing `gradlew` and `settings.gradle.kts`.

   ```sh
   git clone https://github.com/abhi-k9/CaffeineDose.git
   cd CaffeineDose
   ```

2. Use JDK 25 to match CI. In Android Studio, open this directory, select the Gradle JDK, and install Android SDK
   Platform 37.0 and Platform-Tools through SDK Manager. For a terminal build, set `JAVA_HOME` to the JDK and
   `ANDROID_HOME` to the SDK directory. On Windows, use `gradlew.bat` for the wrapper commands below.
3. Run the JVM tests and build the debug APK. This step works without a connected device.

   ```sh
   ./gradlew :core:test :app:assembleDebug
   ```

   The APK is at `app/build/outputs/apk/debug/app-debug.apk`. The debug application ID ends in `.debug`, so it can be
   installed alongside the release.
4. Start an emulator (API 26 or newer) or connect a device with USB debugging enabled. Run the `app` configuration
   in Android Studio, or run `./gradlew :app:installDebug` and open CaffeineDose from the launcher. Start a one-minute
   timer. If the app asks for notification permission, grant it and tap the start button again. Press Home and check
   the countdown in the notification. Tap **Stop** to return to the usual screen timeout.

### Where to make a change

| If you are changing… | Start here |
| --- | --- |
| Duration entry and feedback | [TimerCards.kt](app/src/main/kotlin/io/github/abhik9/caffeinedose/ui/TimerCards.kt) holds the draft across rotation. [DurationDraft](core/src/main/kotlin/io/github/abhik9/caffeinedose/core/Durations.kt) validates both fields and the combined duration. |
| When a timer starts, stops or can be adjusted | [AwakeTimer.kt](core/src/main/kotlin/io/github/abhik9/caffeinedose/core/AwakeTimer.kt) and its [JVM tests](core/src/test/kotlin/io/github/abhik9/caffeinedose/core/AwakeTimerTest.kt) |
| How a command reaches Android’s foreground service | [CaffeineDose.kt](app/src/main/kotlin/io/github/abhik9/caffeinedose/CaffeineDose.kt) wires up the core interfaces. [ServiceScreenKeeper.kt](app/src/main/kotlin/io/github/abhik9/caffeinedose/awake/ServiceScreenKeeper.kt) submits the request and [AwakeService.kt](app/src/main/kotlin/io/github/abhik9/caffeinedose/awake/AwakeService.kt) applies it. |
| A preference or a control on the app screen | [SettingsStore.kt](app/src/main/kotlin/io/github/abhik9/caffeinedose/settings/SettingsStore.kt) reads and validates saved values. [MainViewModel.kt](app/src/main/kotlin/io/github/abhik9/caffeinedose/ui/MainViewModel.kt) exposes screen state and [MainScreen.kt](app/src/main/kotlin/io/github/abhik9/caffeinedose/ui/MainScreen.kt) connects it to the cards. |
| Tile, widget or automation behavior | [Shortcuts.kt](app/src/main/kotlin/io/github/abhik9/caffeinedose/shortcut/Shortcuts.kt) handles a tile or widget tap. [Automation.kt](core/src/main/kotlin/io/github/abhik9/caffeinedose/core/Automation.kt) maps public broadcast actions and durations to timer commands. |
| A report from a particular device | [DiagnosticsReport.kt](app/src/main/kotlin/io/github/abhik9/caffeinedose/diagnostics/DiagnosticsReport.kt) builds the device snapshot. [DiagnosticsLog.kt](app/src/main/kotlin/io/github/abhik9/caffeinedose/diagnostics/DiagnosticsLog.kt) records the sequence of events. |

### Checking a change

| Command | What it checks |
| --- | --- |
| `./gradlew :core:test` | Timer rules and duration calculations on the JVM |
| `./gradlew assembleDebug test lint` | Debug APK, unit tests and Android lint. Kotlin and lint warnings fail the build. |
| `./gradlew connectedDebugAndroidTest` | Duration input, dialog recreation, notification actions and dismissal tokens, and diagnostics file ordering on an emulator |

CI also runs ktlint on source changes and zizmor on workflow changes. The **Device test** workflow runs the Android
tests and then samples screen state, wake locks and the foreground service through start, stop and expiry. To repeat
the screen-state scenarios locally, use a disposable emulator. The script changes its lock and screen timeout
settings. [Device workflow](.github/workflows/device-test.yml) · [Scenario script](.github/scripts/device-test.sh)

Signing release builds and publishing releases are described in [RELEASING.md](RELEASING.md).

## Verifying a download

- Signing certificate (SHA-256), checked by `apksigner verify --print-certs`, AppVerifier or Obtainium:
  `60:C2:8A:EE:88:92:3D:9C:68:96:E0:DE:BE:AE:30:AF:00:F2:9E:FA:94:90:E9:18:1E:2F:82:11:A1:84:8F:34`
- Build provenance: `gh attestation verify CaffeineDose-vX.Y.Z.apk --repo abhi-k9/CaffeineDose`
- Checksum: `sha256sum --check CaffeineDose-vX.Y.Z.apk.sha256`

## License

[Apache License 2.0](LICENSE). No Internet permission, no data collected: see the [privacy policy](PRIVACY.md).
