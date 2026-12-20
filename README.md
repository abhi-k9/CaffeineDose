# <img src="fastlane/metadata/android/en-US/images/icon.png" alt="" width="48" align="top"> CaffeineDose

[![CI](https://github.com/abhi-k9/CaffeineDose/actions/workflows/ci.yml/badge.svg)](https://github.com/abhi-k9/CaffeineDose/actions/workflows/ci.yml)

Keep the screen on for up to 24 hours without changing Android’s screen timeout. Requires Android 8.0 or later.

[Download the latest release](https://github.com/abhi-k9/CaffeineDose/releases/latest) ·
[Verify the APK](#verifying-a-download) · [Build from source](#building) · [Privacy](PRIVACY.md)

## Using the timer

Open CaffeineDose and allow notifications so you can see and stop the timer. Pick a preset or enter hours and
minutes. For 90 minutes, enter 1 hour and 30 minutes. A blank field counts as zero. Correct any highlighted
values or choose a preset to replace them.

- **Quick Settings and widgets** start the default timer (30 minutes initially). Tap again to stop. Long-press
  the tile to open the app. Resize a widget to show more detail.
- **Tap again for longer** changes what a tile or widget tap does. Each tap selects the shortest configured step
  longer than the remaining time rounded up to the next minute. The initial steps are 15 minutes, 1 hour and
  4 hours. Tap after the last step to stop.
- **Launcher shortcuts** appear after you open the app. Long-press its icon for 15 minutes, 1 hour, while charging or stop.
- **While charging** ends when you unplug the charger or after 24 hours. You can add this as the last shortcut step.
  Optional low-battery and Battery Saver limits apply only while unplugged.
- **Notifications** let you stop the timer, extend a timed session or reduce it while more than one reduction step
  remains. On Android 14 and later, dismissing the notification also stops the timer. Android 16 QPR2 and later
  may show it as a Live Update.

Turning the screen off stops the timer by default. An awake screen can delay automatic locking, so lock the
device before leaving it unattended. If the screen still times out during a session, try the optional
**Keep the screen on over other apps** setting. See [how it works](#how-it-works).

## Automation

Tools like [Tasker](https://tasker.joaoapps.com/) or `adb` can control the timer with explicit broadcasts to
`io.github.abhik9.caffeinedose/.automation.AutomationReceiver` for release builds. For a debug build, use
`io.github.abhik9.caffeinedose.debug/io.github.abhik9.caffeinedose.automation.AutomationReceiver`. Any installed app
can send these commands by default. Disable **Allow other apps to control the timer** to ignore broadcasts.

| Action (`io.github.abhik9.caffeinedose.action.…`) | Effect                                                         |
|---------------------------------------------------|----------------------------------------------------------------|
| `START`                                           | Keeps the screen on for `duration` seconds, or the default     |
| `START_WHILE_CHARGING`                            | Keeps the screen on until the charger is unplugged             |
| `UPDATE`                                          | Adds `duration` seconds (can be negative) to the running timer |
| `INCREMENT` / `DECREMENT`                         | Extends / reduces the running timer by the configured step     |
| `TOGGLE`                                          | Starts the default timer, or stops the running one             |
| `STOP`                                            | Stops the running timer                                        |

`START` and `UPDATE` accept a signed `long` (`--el`) or `int` (`--ei`) in seconds, clamped to ±24 hours.
A missing or zero `duration` selects the default for `START` and adds zero for `UPDATE`. A negative `START` or
an UPDATE that uses up the remaining time stops the timer. Other value types are ignored along
with the command. For example, the following starts a ten-minute timer on the release build.

```bash
adb shell am broadcast -n io.github.abhik9.caffeinedose/.automation.AutomationReceiver \
  -a io.github.abhik9.caffeinedose.action.START --el duration 600
```

Android 12 and later can refuse background starts. If that happens, open the app and retry. To adjust
a charging session, stop it or replace it with a timed session.

## Diagnostics

Enable **Record diagnostics**, reproduce the problem and choose **Export log**. Review the report before
sharing it. **Clear log** removes both local files after confirmation. Recording continues until you switch
it off. See [Privacy](PRIVACY.md) for the contents, storage limits and debug defaults.

## How it works

Android’s `FLAG_KEEP_SCREEN_ON` requires a visible window. A [special-use foreground service](https://developer.android.com/develop/background-work/services/fgs/service-types#special-use)
holds a [screen wake lock](https://developer.android.com/reference/android/os/PowerManager#SCREEN_BRIGHT_WAKE_LOCK)
so the timer can work while another app is visible. Some devices ignore this deprecated lock. With optional
overlay permission the service also attaches a transparent, non-interactive 1×1 window that requests
`FLAG_KEEP_SCREEN_ON`. Android releases both when the process dies. A fresh process starts idle.

### Following a timer through the code

1. The app calls `MainViewModel`. The tile and widget share `tapShortcut`. Launcher shortcuts and the automation
   receiver share `Intent.timerCommand` and `Automation.parse`. Only the public receiver checks the automation
   preference. The private `StartActivity` can retry a restricted shortcut from the foreground.
2. `Context.awakeTimer()` connects these entry points to `:core`. `AwakeTimer` checks notification access,
   evaluates the configured battery limits and returns a `StartResult`. It uses elapsed time for deadlines.
   An adjustment samples that clock once so time spent checking permissions cannot extend the timer.
3. `ServiceScreenKeeper` publishes to `AwakeState.timers` only after Android accepts the service request.
   All commands and service callbacks run on the main thread. A queued start carries only its foreground
   requirement. If a stop arrives first, Android still requires a brief foreground notification.
4. `AwakeService.update` applies the latest state to the wake lock, overlay and notification on the main thread.
   The lock times out at the deadline. On release, Android resumes its normal screen timeout. For a 30-minute
   timer with a 10-minute reduction step,
   `DoseNotification` requests a check after 20 minutes to remove the reduce action. The next check ends the timer.
   A delayed dismissal carries its original deadline so `AwakeTimer.end` can ignore it after an extension.
5. The activity counts down to `Timer.deadline`. When Android reports a clock or time zone change, the service
   recalculates the display timestamp (`endsAt`) and refreshes the notification and shortcuts. The elapsed deadline
   also identifies the editor draft, so a clock change preserves an edit in progress.
6. `AwakeTimer.onChange` triggers `refreshShortcuts` after a successful tap. It updates all widgets in one pass.
   Only the open tile needs immediate feedback from `ShortcutHost.render`. The launcher owns the widget views, so
   they can outlive the app process. `AwakeWidget` schedules one non-waking, inexact refresh at the deadline,
   including the safety deadline of a charging session.

### Following a diagnostics event

`DiagnosticsLog.record` captures the message and timestamp on the calling thread. One background writer orders
appends, exports and clears. A crash handler writes under the same file lock before handing control to Android.
Export snapshots the files oldest first and releases the lock before writing to the document provider.
The diagnostics card reads the size independently so each write does not rebuild the main screen state.

## Building

### First debug run

1. Clone the repository and enter the directory containing `gradlew` and `settings.gradle.kts`.

   ```sh
   git clone https://github.com/abhi-k9/CaffeineDose.git
   cd CaffeineDose
   ```

2. Use JDK 25 to match CI. In Android Studio, open this directory, select the Gradle JDK, and install Android SDK
   Platform 37.2, Build-Tools 37.0.0 and Platform-Tools through SDK Manager. For a terminal build, set `JAVA_HOME` to the JDK and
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
| `./gradlew assembleDebug assembleDebugAndroidTest test lint` | Debug and test APKs, JVM tests and Android lint. Kotlin and lint warnings fail the build. |
| `./gradlew connectedDebugAndroidTest` | Compose controls, activity recreation, notification actions, automation extras, service refusal and log handling on Android |

Use the fake clock, keeper and power source in `:core` for policy changes. Use [Android tests](app/src/androidTest/kotlin/io/github/abhik9/caffeinedose)
for framework behavior. CI runs ktlint and builds the Android tests. The manual [Device test workflow](.github/workflows/device-test.yml)
runs them and checks screen timeout, wake lock, service, notification and overlay behavior. To repeat the
[scenarios](.github/scripts/device-test.sh) locally, use a disposable emulator with `adb` on your path.
The script changes lock settings, permissions and the screen timeout.

```sh
.github/scripts/device-test.sh app/build/outputs/apk/debug/app-debug.apk
```

See [Releasing](RELEASING.md) for signing and publishing.

## Verifying a download

Replace `vX.Y.Z` with the release tag. In the directory containing the APK and checksum file, run

```sh
sha256sum --check CaffeineDose-vX.Y.Z.apk.sha256
gh attestation verify CaffeineDose-vX.Y.Z.apk --repo abhi-k9/CaffeineDose
apksigner verify --print-certs CaffeineDose-vX.Y.Z.apk
```

The signing certificate SHA-256 digest should match
`60c28aee88923d9c6896e0debeae30af00f29efa9490e9181e2f8211a1848f34`.

## License

[Apache License 2.0](LICENSE) · [Attribution and project origins](NOTICE)
