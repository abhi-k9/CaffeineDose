# Privacy policy

CaffeineDose has no Internet permission, analytics, ads or remote crash reporting. It keeps the active timer
in memory. Settings and local diagnostic files are private to the app and excluded from Android backup
and device transfer. Uninstalling the app removes these local files.

## What other apps and people can see

- The timer notification and widgets can show the end time. Android controls what appears on the lock screen.
- **Allow other apps to control the timer** is on by default. Any installed app can send timer commands.
  The receiver does not return settings or logs. Turn this option off to ignore external commands.
- Keeping the screen awake can delay automatic locking. Lock the device before leaving it unattended.

## Diagnostics and exports

**Record diagnostics** is off in release builds and on in debug builds by default. It records timestamps,
timer commands and outcomes, screen and battery events, permission state, service activity and error types.
Two rotating files hold up to 256 KiB each. Turning recording off stops new entries. **Clear log** deletes
both local files. Older versions could record exception messages and stack traces. Clear old logs before
recording a new session if you want to exclude those entries.

**Export log** adds device make and model, app and Android versions, settings, power and notification state,
screen timeout and recent process exit times and reasons where available. This can reveal when you used
the device. Review the report before sharing it. The file goes to the storage provider you choose, which
may sync to a cloud account. Clearing the log or uninstalling CaffeineDose leaves exported copies intact.

## Permissions

| Permission | Purpose |
| --- | --- |
| Notifications | Show the timer and its controls. |
| Promoted notifications | Request a Live Update on Android 16 QPR2 or later. Android decides whether to show it. |
| Prevent phone from sleeping | Hold the screen wake lock while the timer runs. |
| Foreground service and special use | Keep the timer active when other apps are visible. |
| Display over other apps (optional) | Attach a transparent, non-interactive window on devices that ignore the wake lock. |

For questions, use the [issue tracker](https://github.com/abhi-k9/CaffeineDose/issues). Issues are public.
