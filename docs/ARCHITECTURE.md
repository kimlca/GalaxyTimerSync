# Architecture

This document describes how Galaxy Timer Sync is built: modules, components, data flows and the
reasons behind key decisions. The message format is in [PROTOCOL.md](PROTOCOL.md), the
diagnostics in [DIAGNOSTICS.md](DIAGNOSTICS.md).

## 1. Basic idea and scope

Galaxy Timer Sync does not replace a timer app. The truth about a timer always lies with the
original Samsung app of the device:

| Device | Samsung app | Package |
|---|---|---|
| Phone | Samsung Clock | `com.sec.android.app.clockpackage` |
| Galaxy Watch | Samsung Timer | `com.samsung.android.watch.timer` |

Galaxy Timer Sync **reads** this state, **transfers** it to the other device and, on an explicit
command, **triggers** controls that Samsung itself offers. There is no timer logic of its own
and no assumption about undocumented start APIs. That is why a timer cannot be created or
started on the other device.

## 2. Modules

```
GalaxyTimerSync/
├── common/   Android library: code shared by both apps
├── phone/    phone app
└── wear/     watch app (Wear OS)
```

| Module | Type | Contents |
|---|---|---|
| `:common` | Android library | Protocol constants, diagnostic store, updater, timer logic, permission checks, UI language |
| `:phone` | Android app | Samsung Clock listener, phone UI, diagnostic control and report, watch setup over ADB |
| `:wear` | Android app (Wear OS) | Samsung Timer listener, accessibility service, watch UI, watch diagnostic report |

### `:common` (`de.timersync.common`)

| Class | Purpose |
|---|---|
| `SyncProtocol` | All names both apps share: Data Layer paths, Samsung packages, preferences file, capability, releases URL |
| `TimerStateLogic` | Android-independent timer logic: running state from action labels, remaining time from a chronometer or Samsung's text, frozen countdown while paused, command mapping, formatting |
| `DiagnosticLog` | SQLite event store: permanent log (rolling buffer, 7 days, repeats counted) and diagnostic sessions |
| `LogLevel` | Info / warning / error of an event, from its result and text |
| `CrashRecorder` | Stores an uncaught exception in the permanent log before the app ends |
| `LogTransfer` | Packs the watch's permanent log gzip-compressed for one message |
| `ReleaseUpdater`, `UpdateInstallReceiver` | Manual update check via GitHub Releases, download with progress (`DownloadProgress`, `showUpdateProgress`) and installation via `PackageInstaller` |
| `WifiNetwork` | Requests Wi-Fi for the update download on the watch instead of going through the phone's Bluetooth proxy |
| `AppVersion` | Numeric version comparison (`0.1.10` > `0.1.9`) |
| `SystemSettings` | Checks whether notification access or an accessibility service is on |
| `TimerMirror` | Android-independent: decides from a received state whether the mirror notification shows "running", "paused" or goes away, and whether posting again is worth it |
| `TimerCommandSender`, `TimerCommandReceiver` | Shared sending path for Pause/Resume/Cancel from app buttons and notification actions |
| `Lang` | UI language: `Lang.t(de, en)` returns German when the (per-app) language is German, English otherwise |

### `:phone` (`de.timersync.phone`)

| Class | Purpose |
|---|---|
| `TimerNotificationListener` | Reads Samsung Clock notifications, derives remaining time and running state, sends the state to the watch. Also registers the `MessageClient` listener for the `/timer/...` command paths and executes commands from the watch. |
| `WearableConnectionListenerService` | Declared in the manifest: receives `/timer/state` from the watch (even when the app process is not running), the start confirmation and final report of the watch diagnostics, and repeats open diagnostic commands after a reconnect. |
| `MainActivity` | Home screen like the Samsung timer app: watch timer with name, large remaining time, end time, Pause/Resume and Cancel. Target when the "Watch timer" notification is tapped. "Setup incomplete" only when a permission is missing; "Settings" at the bottom. |
| `SettingsActivity` | Settings: permissions with checks, mirror notification switches, watch setup, updates, entry to the diagnostics |
| `DiagnosticsActivity` | Diagnostics menu: status cards of both timers with all raw data, test controls for the watch timer, start/stop/copy diagnostics, notification comparison for the Now Bar |
| `PhonePermissions` | Shared permission check and request for home screen and settings |
| `PhoneUi` | Shared colours and building blocks (cards, headers, buttons, insets) of the screens |
| `DiagnosticReport` | Builds the compact joint diagnostic report |
| `PermanentLogReport` | Builds the text of the copied permanent log (both devices, problems first) |
| `NotificationDump` | Describes notifications (icons, colour, actions, all extras) for the comparison with Samsung's own |
| `WatchTimerNotification` | Mirror notification of the watch timer: countdown chronometer, actions, request as Live Update (Now Bar), `MetricStyle` from Android 17, optionally Samsung's timer card |
| `ClockAccessibilityService` | Optional accessibility service: reads the timer screen of the Samsung Clock app while it is open (there is no Samsung notification then) and, on a command from the watch, taps Pause/Resume/Cancel there |
| `WatchSetupActivity` | "Set up watch over Wi-Fi": finds the watch, pairs with the code (only on tap), shows with a short test connection whether the connection works, installs the watch app and grants its permissions over ADB |
| `adb.AdbDiscovery` | mDNS search (`NsdManager`) for `_adb-tls-pairing._tcp` and `_adb-tls-connect._tcp`, excluding the phone's own addresses |
| `adb.AdbPairing`, `adb.Spake2`, `adb.Ed25519` | Pairing with the code: TLS 1.3, SPAKE2 (compatible with BoringSSL), AES-128-GCM |
| `adb.AdbClient`, `adb.AdbIdentity` | ADB over TLS (CNXN/STLS/OPEN/WRTE), `shell:` and `exec:cmd package install`; RSA key and self-signed certificate of the phone |
| `adb.WatchSetupCommands` | The ADB commands of the setup (notification access, accessibility service, battery) |

### `:wear` (`de.timersync.wear`)

| Class | Purpose |
|---|---|
| `TimerNotificationListener` | Reads Samsung Timer notifications including Samsung's private `customDisplayBundle`/`nowBarData` and RemoteViews. Registers the `MessageClient` listener for `/timer/...` and executes commands from the phone. |
| `SamsungTimerAccessibilityService` | Observes the screen of the Samsung Timer app, reads remaining time and running state and sends them live to the phone. On an explicit command it clicks Pause/Resume/Cancel, opening the Samsung Timer app if needed. Recognises the start screen with presets (no timer). |
| `TimerAccessibilityParser` | Android-independent screen evaluation: countdown text, digit views, running state, state key for the diagnostics |
| `WearableConnectionListenerService` | Declared in the manifest: receives `/timer/state` from the phone (even when the app process is not running). Diagnostic session on the watch: confirm the start, build the final report, send it and repeat until confirmed |
| `MainActivity` | UI in Compose for Wear OS (Material 3) for round displays. Home screen like the Samsung timer app: phone timer with large remaining time, Pause/Resume, Cancel; target when the notification or its Now Bar entry is tapped. Below it "Settings" (permissions with ADB help, "Show phone timer" switch, updates) and from there "Diagnostics" (test controls, open Samsung Timer, state details). |
| `PhoneTimerNotification` | Mirror notification of the phone timer with a Wear OS Ongoing Activity (watch face, One UI Watch Now Bar) |

### UI language

Both apps build their screens in code, so each text sits next to its translation:
`t("Einstellungen", "Settings")`. `Lang` reads `Locale.getDefault()`, which follows the system
language and, on Android 13+, the per-app language (`android:localeConfig` lists `en` and
`de`). Texts the system shows from the manifest (activity titles, service names, the
accessibility description) are resources: `values/` English, `values-de/` German. Notification
channels are created again on every post, which only updates name and description, so they
follow the language. Diagnostic log entries and the diagnostic report stay German; they are
meant for development.

## 3. Data flows

### 3.1 Timer state

```mermaid
sequenceDiagram
    participant S as Samsung app
    participant L as Notification listener
    participant P as SharedPreferences
    participant O as other device
    S->>L: notification posted/updated
    L->>L: derive remaining time, running state, actions
    L->>P: local_state (full)
    L->>O: /timer/state (compact)
    O->>O: store remote_state, update display
```

**Phone.** Samsung's extra text `android.ongoingActivityNoti.secondaryInfo`
(e.g. `21 min, 10 s / 16:22`) names the **set duration** and the end time to the minute, not
the remaining time. `PhoneRemainingTracker` therefore determines the remaining time in this
order: from a countdown chronometer (the notification's standard chronometer or a
`Chronometer` in Samsung's RemoteViews), otherwise from the timer's history (start with the
full duration; pause: end time minus the moment of pausing; resume: moment plus the remembered
remaining time; the moment is always `StatusBarNotification.postTime`). While the timer runs,
the result is compared with the end time in the text; if it does not fall in that minute, the
end time plus 30 s applies. The running state is derived from the offered actions: Pause present
means "running", Resume present means "paused". Samsung Clock posts further notifications
without timer state (group summary, alarm, ringing timer). Only a notification that offers
Pause/Resume, has a countdown chronometer or shows a readable remaining time counts as a timer
(`TimerStateLogic.carriesTimerState`). When none is left, the phone reports "no timer"
immediately, even if Samsung keeps other notifications. Up to 0.1.11 a leftover summary kept the
mirror on the watch running.

**Watch.** The notification carries, in `customDisplayBundle/nowBarData`, among others
`cardChronometerIsRunning` and a RemoteViews chronometer whose base is an `elapsedRealtime`
time. More reliable is the accessibility observation of the open Samsung Timer app: it reads the
countdown (`running_timer_layout` or single digit views) and the running state (`pause_btn` vs.
`resume_btn`). An accessibility state at most 5 seconds old takes precedence over the
notification data. If the Samsung Timer app shows its start screen with presets
(`preset_*`, no countdown, no Pause/Resume) and Samsung has no timer notification, the watch
sends "no timer", so the phone drops a mirror whose end it missed.

**Display.** Both apps count a running remaining time down locally
(`remainingAtCaptureMs − (now − capturedAtEpochMs)`) and freeze it while "paused".

### 3.2 Remote control

```mermaid
sequenceDiagram
    participant A as Device A (command)
    participant B as Device B (Samsung timer)
    A->>B: /timer/command "pause"
    B->>B: send matching notification action<br/>(watch: otherwise accessibility click)
    B-->>A: /timer/command/result (e.g. pending_intent_sent)
    B->>B: wait 4–5 s for a state change
    B-->>A: /timer/command/state (state_changed / no_state_change_observed)
```

Order on the watch:

0. On the watch, if its screen is off, `ScreenWaker` first turns it on for up to 8 s
   (`SCREEN_BRIGHT_WAKE_LOCK | ACQUIRE_CAUSES_WAKEUP`, permissions `WAKE_LOCK` and
   `TURN_SCREEN_ON`; diagnostic result `screen_woken`). Otherwise a command from the phone only
   took effect once the wearer raised the wrist: the Samsung Timer app's window does not appear
   with the screen off.
1. Current notification action or recognised RemoteViews PendingIntent with a matching label or
   resource ID. Unknown PendingIntents are never triggered; actions older than 10 minutes count
   as stale.
2. Otherwise accessibility: in the active Samsung Timer screen exactly the matching, enabled
   control is triggered with `ACTION_CLICK` (`pause_btn`, `resume_btn`/`start_btn`/`play_btn`,
   `cancel_btn` or an unambiguous label).
3. If the Samsung Timer app is not open, the service opens it via the timer notification's
   `contentIntent` (after 900 ms, as a fallback, via its launcher activity with the same flags as
   a tap on the app icon, so a running timer stays on screen), waits up to about 6 seconds for
   the window and then clicks. If the app opens on its presets and Samsung shows no timer
   notification, the result is `no_timer` and the phone drops its mirror.

On the phone only step 1 exists (Samsung Clock notification actions), plus the Clock app's
buttons through the optional accessibility service while the Clock app is open.

### 3.3 Diagnostics

Described in [DIAGNOSTICS.md](DIAGNOSTICS.md).

### 3.4 Mirror notification

Every `/timer/state` received from the other device also goes to `WatchTimerNotification`
(phone) or `PhoneTimerNotification` (watch). `TimerMirror` evaluates the state:

| Result | Display |
|---|---|
| running | Ongoing notification with a countdown chronometer (`setWhen` = end time, `setChronometerCountDown`), actions Cancel and Pause (order as in Samsung's app). The system counts by itself; the app does not post every second. On the phone the title carries the remaining minutes ("28 min left") and is posted again once a minute, because Samsung's Now Bar on the lock screen shows the title instead of the ticking clock. |
| paused | Remaining time standing still in the text, actions Resume and Cancel |
| finished/removed | Notification is removed |
| unclear (no remaining time) | Display stays unchanged |

Sending and posting again happen only when status, name or end time change by more than 1.5 s
(`TimerMirror.needsUpdate`, on sender and receiver side). A safety timeout removes a running
mirror shortly after the expected end if no message comes any more.

- **Phone:** the notification carries the Android 16 extra `android.requestPromotedOngoing`
  (set as an extra because the app compiles against API 35) and thereby asks to be shown as a
  Live Update. Samsung shows Live Updates of other apps in the Now Bar; on One UI this may
  currently need the developer option "Live notifications for all apps". `setLocalOnly(true)`
  keeps the notification from being bridged to the watch.
- **Phone, Android 17:** additionally `Notification.MetricStyle` (API 37, through reflection,
  since the app compiles against API 35). The critical metric is the remaining time
  (`TimeDifference.forTimer` or `forPausedTimer`), which the system shows large and ticking in
  the notification, status bar chip, lock screen and Now Bar; plus "Ends" as fixed text. With
  `MetricStyle` the short critical text for the chip is left out, because it would otherwise
  replace the clock. If the reflection fails, the notification stays as on Android 16.
- **Phone, Samsung timer card (on by default on Samsung phones):** with the switch in the settings
  the notification also carries Samsung's private extras `android.ongoingActivityNoti.*`
  (`style` = 1, `primaryInfo`/`secondaryInfo`, `chipExpandedText`, Now Bar variants and
  `chronometerRemoteView`, a RemoteViews `Chronometer` from `layout/samsung_chronometer.xml` with
  tag `timersync_clock`; also `chipIcon` and `chipBgColor` for a solid status bar chip,
  `nowbarIcon` for the white hourglass instead of the colourful app icon, and `actionType` = 0 /
  `actionPrimarySet` = 1 for icon buttons in the Now Bar; in the manifest
  `com.samsung.android.support.ongoing_activity`). The keys come from reverse-engineered Samsung
  apps (Clock, Health), not from Samsung documentation. They ask for the card Samsung's own timer
  uses: a large, ticking remaining time. One UI may honour them only for apps Samsung approved
  and may take the notification out of the Now Bar; that is why it is a switch and only visible
  on Samsung phones. A normal Live Update cannot show a large ticking number in the title:
  custom layouts (`setCustomContentView`) rule out promotion as a Live Update.
  As soon as the card is set (`style` = 1), One UI draws the status bar chip itself and shows
  only the fixed `chipExpandedText`; without it just the icon (tested in 1.1.4), never Android's
  ticking Live Update chip. By default the app therefore writes the remaining time to the second
  into `chipExpandedText`, padded at its end so the chip keeps one width while the digits
  change (`FixedWidthText.pad`): a mix of hair, six-per-em and four-per-em spaces (U+200A,
  U+2006, U+2005) brings every text to the width it would have with the widest digit in every
  place plus three hair spaces, within about 3 units at 100 px (about 1 px in the chip). A word
  joiner (U+2060, invisible, not whitespace) ends the text so that a trim cannot remove the
  padding. The digits themselves stay untouched: spaces between the digits (1.1.8) or before
  the colon (1.1.9) looked odd. It is measured in the font the status bar draws in
  (`ChipFont`, chosen anew on every post): if the app's `Typeface.DEFAULT` is not stock Roboto,
  the user picked a font style of their own, which every app and the status bar use, so that
  font; otherwise Samsung's system font, the family "sec" (One UI 8: OneUISans); without it
  `Typeface.DEFAULT`. A font whose digits all have one width (Roboto) gets no padding. 1.1.6
  and 1.1.7 measured in Roboto only and so never padded anything (measured on the S26 Ultra:
  every digit 56 px at 100 px). The diagnostics button "Chip width" switches to Unicode
  monospace digits, to no compensation, or forces the Samsung font or the app font; "Compare notifications" adds the measured widths (`chipFont`). The app posts
  the notification again every second while the screen is on
  (`PowerManager.isInteractive`); with the screen off it does not post, and the main-thread
  handler does not run while the phone sleeps. The diagnostics can switch to test variants:
  A (remaining minutes as chip text, once a minute), B (exactly like Samsung Clock: no Live
  Update request, no `MetricStyle`, no chip text), C (Live Update without `MetricStyle` and chip
  text). Samsung Clock's own chip ticks by a means not found yet.
- **Watch:** the notification is published as an Ongoing Activity (`androidx.wear:wear-ongoing`).
  Its `Status.TimerPart` counts on the `elapsedRealtime` clock; while paused, the moment of
  stopping is passed along.
- The notification's actions send the same `/timer/command` through `TimerCommandReceiver` as
  the app's buttons.
- Both apps have a switch "Watch timer as notification" / "Show phone timer" (preference
  `mirror_notification_enabled`, on by default).

**Phone, Samsung Clock app open.** While the Clock app is in the foreground, Samsung removes its
timer notifications. If the optional accessibility service `ClockAccessibilityService` is on,
the listener evaluates the removal only after 1.5 s: if the Clock app is in front then
(`rootInActiveWindow`, only on request), the timer counts as "hidden" and stays mirrored. The
accessibility service reads the timer screen (`ClockScreenParser`: largest time display,
Pause/Resume, selected tab, no stopwatch buttons) and reports every change; with exactly one
hidden timer the listener takes over remaining time and status (`remainingSource` =
`clock_app_accessibility`). 00:00 counts as the end, an empty timer tab as cancelled. Commands
from the watch are then carried out as taps on the visible button. Whether the Clock app is
still in front is checked only while a timer is hidden, every 5 s; afterwards Samsung's
notifications reappear, and timers without a new notification count as finished after 3 s.
Without the accessibility service the removal counts as the end right away (behaviour up to
0.1.12). A removal within 10 s after the app sent "cancel" to that timer always counts as the
cancel, even if Clock comes to the front at the same moment. A timer tab with several times
but without Pause/Resume and with Start is the preset list of the empty tab, i.e. "no timer".

### 3.5 Timer end and several timers

**Timer end.** The device on which the Samsung timer runs detects the end itself and sends
`/timer/ended` (see [PROTOCOL.md](PROTOCOL.md)). The other device does not compute the end, but
only alerts when this message arrives. That way the alert matches the real ringing, even after a
pause, "+1 min" or a cancel shortly before the end.

| Sender | Trigger |
|---|---|
| Phone | The notification of a timer that was last running disappears or loses its timer state (ringing notification), and its end time is now |
| Watch | The Samsung Timer app shows 00:00, or the timer notification ends or is removed, and the end time is now |

**Dismiss a ringing watch timer from the phone.** The "Watch timer finished" alert has the action
"Dismiss" (command `dismiss`). The watch triggers a matching action of Samsung's ringing
notification, otherwise the button of the ringing screen through the accessibility service. If it
works, the alert goes away; otherwise it shows "Dismiss did not work". After a timer ran out, the
watch remembers the keys of Samsung's notifications of the ringing timer; once all are removed
(stopped on the watch or by "Dismiss"), it reports `dismissed` and the phone removes its alert.
The other direction is not needed: Samsung's own ringing notification of the phone appears on the
watch and can be dismissed there.

The receiver replaces the mirror with the "… finished" notification (own channel with high
importance: sound on the phone, vibration on the watch). It counts up from the end and goes away
when tapped, swiped, or after 5 min. Switch "Notify when the timer ends" / "Alert at timer end"
(preference `end_alert_enabled`, on by default). If the message is missing (no connection),
there is no alert; the mirror then goes away through its safety timeout.

**Several timers.** Samsung Clock on the phone can run several timers at once, each with its own
notification. The phone listener keeps all of them (`timers`, by notification key) and mirrors
one main timer: the one started last, as long as it exists; otherwise the running one that ends
first. The watch shows it with the addition "+N more timers"; Pause/Resume/Cancel act on it. The
end is reported for **every** timer, even if it is not mirrored at the moment. The watch's
Samsung Timer app shows one timer; should it have several notifications, the one posted last
counts.

### 3.6 Energy use

The app should add as little battery drain on the watch as possible. Therefore:

- **No polling.** No service queries periodically; everything reacts to events (notifications,
  accessibility events, Data Layer messages).
- **The system counts the countdown.** Mirror notification, Ongoing Activity and Now Bar use a
  chronometer or `Status.TimerPart`; the app does not post every second. Exception on the
  phone: with the Samsung card it posts the mirror every second while the screen is on, because
  One UI's chip only shows a fixed text; without the card once a minute for the title. Neither
  costs anything on the watch.
- **Send only on change.** Phone and watch send `/timer/state` only when the display on the other
  side would change (status, name, end time > 1.5 s). A running timer therefore causes no
  per-second Bluetooth messages.
- **Throttled accessibility.** While the Samsung Timer app is open, its content changes every
  second. Content changes are evaluated at most every 0.9 s (clicks and window changes at once).
  The last snapshot is kept in memory; it is written to the preferences (for the diagnostic
  report) only on a state change or every 30 s, asynchronously with `apply()`.
- **Screens tick only while visible.** The apps' per-second display runs only between `onResume`
  and `onPause`; permissions are only checked when opening.
- **Wi-Fi only for updates.** The watch requests Wi-Fi only during an update download.
- **Idle:** without a running timer the app only works when Android calls it for a notification
  (other packages are dropped at once) or a message from the other device arrives. No wakelocks,
  alarms, jobs or foreground services.

**Open point (deliberately postponed):** with a running timer the watch processes every update of
the Samsung Timer notification fully: RemoteViews are rebuilt, diagnostic data captured through
reflection, a large JSON written to `local_state`. How often Samsung updates the notification is
not measured; probably only on changes, since the chronometer counts by itself. If needed:
capture diagnostic data only on changed content or during a diagnostic recording and write
`local_state` only then; on the phone search Samsung's RemoteViews for the chronometer only on
start or resume. A counter "Samsung updates per minute" in the diagnostic report would settle the
question. Idle is not affected.

### 3.7 Set up the watch over Wi-Fi (ADB)

The phone app speaks the ADB protocol of "Wireless debugging" (Android 11+) itself, like
`adb pair`/`adb connect` on a computer. No third-party library: the implementation follows the
AOSP sources `packages/modules/adb` (`adb_mdns.h`, `pairing_connection`, `pairing_auth`,
`protocol.txt`) and, for SPAKE2, BoringSSL's `crypto/curve25519/spake25519.cc` (Apache-2.0).
libadb-android (Apache-2.0/GPL) served for comparison; its SPAKE2 part is under the LGPL and is
distributed via JitPack, which is why none of it is included.

1. **Find:** `NsdManager` searches for `_adb-tls-pairing._tcp` and `_adb-tls-connect._tcp`. The
   phone's own addresses are dropped (otherwise it would find its own Wireless debugging). With
   several devices the user chooses; the paired address is remembered. The search runs only
   while the screen is visible.
2. **Pair:** TLS 1.3 to the pairing port, then SPAKE2 (role Alice, names
   `"adb pair client\0"`/`"adb pair server\0"`) with password = code + 64 bytes of
   `SSLSockets.exportKeyingMaterial(label "adb-label\0")`. From the SPAKE2 key, HKDF-SHA256
   (`"adb pairing_auth aes-128-gcm key"`) derives an AES-128-GCM key; with it both sides exchange
   their PeerInfo (8192 bytes). Ours contains the public RSA key in adb format. A wrong code makes
   the decryption fail. Pairing starts only when the user taps "Pair".
3. **Connect:** TCP to the connect port, `CNXN` → watch answers `STLS` → TLS 1.3 with the phone's
   certificate → `CNXN` of the watch. Without pairing adbd rejects the certificate. The screen
   runs a short test connection (8 s read timeout) once per connect port, after pairing and on
   tap, and shows "Connected" with model and address, "Not paired" or "Watch does not answer".
4. **Install:** `exec:cmd package install -S <size>`, the APK in `WRTE` chunks up to the size the
   watch reports, each acknowledged with `OKAY`; answer "Success". Before that `dumpsys package`
   reads the installed version; if it is current, the installation is skipped.
5. **Permissions:** `cmd notification allow_listener`, `settings put secure
   enabled_accessibility_services` (existing services are kept),
   `dumpsys deviceidle whitelist +de.timersync.phone`, `appops set de.timersync.phone
   TURN_SCREEN_ON allow` (an unknown operation on older watches counts as done).

Key and certificate are stored in `files/adb/` of the phone app (like `~/.android/adbkey`). The
watch's certificate is not checked: trust comes from the code, and adbd decides by our key. The
curve arithmetic is BigInteger-based and not constant-time; it runs once per pairing with a
one-time key. Unit tests check the points M and N and multiples of them against BoringSSL's
precomputed tables, and pairing and the ADB flow against a simulated watch. On real devices
(Galaxy S26 Ultra, Galaxy Watch Ultra 2, Android 17) pairing, installation and permissions work since
0.1.14.

## 4. Lifecycle and threads

- **Notification listeners** run as long as notification access is granted; Android binds them
  by itself. If Android drops the binding (update, crash, the manufacturer's battery
  management), `BackgroundHealth` requests `requestRebind` at once, and again on every later
  event: a message or connection change in the `WearableListenerService`, opening the app (at
  most once a minute, no polling). In a process that just started it waits 10 s, because Android
  usually binds the listener right then anyway. Diagnostics, home screen and settings show
  "granted, but not connected". The listeners register a `MessageClient` listener for the command
  paths (`/timer/command...`) in `onCreate`. Without notification access no commands are
  received either.
- **WearableListenerService** is started by Google Play services only for the paths filtered in
  the manifest (`/timer/state`, diagnostics and capability changes), even when the app process is
  not running. That is why `/timer/state` goes through this service and not through the
  notification listener's `MessageClient` listener: that one only lives in the running process,
  and the mirror would otherwise only appear after opening the app.
- `MessageClient` callbacks run on the main thread. The accessibility click runs on the
  service's main thread; from other threads it is handed over there.
- `DiagnosticLog` is synchronised and writes to one SQLite database per app.
- `ReleaseUpdater` works on a thread of its own and reports status and download progress on the
  UI thread. Only one check runs at a time. The screen stays on during the download.
- On the watch the updater requests a Wi-Fi network with `ConnectivityManager.requestNetwork`
  before downloading and waits up to 10 s. Only the updater's connections use it
  (`Network.openConnection`); the rest of the app stays on the default network. Without Wi-Fi the
  updater downloads over the phone connection as before.

## 5. Stored data

All states are in the SharedPreferences file `sync`, diagnostic events in the SQLite database
`timer_diagnostics.db`. Backups are off (`allowBackup=false`).

| Key | Device | Contents |
|---|---|---|
| `local_state` | both | last own timer state (JSON, full) |
| `remote_state` | both | last timer state of the other device (JSON, compact) |
| `last_watch_command_result`, `last_watch_command_state_result` | phone | the watch's answers to phone commands |
| `last_phone_to_watch_command_send_status` | phone | send status of the last phone command |
| `last_watch_to_phone_command_result`, `..._state_result` | both | result of watch→phone commands (on the phone: executed; on the watch: received) |
| `last_watch_to_phone_command_send_status` | watch | send status of the last watch command |
| `last_phone_command_result`, `last_phone_command_state_result` | watch | result of phone commands on the watch |
| `accessibility_last_snapshot`, `accessibility_last_snapshot_at` | watch | last accessibility snapshot of the Samsung Timer screen |
| `diagnostic_*`, `watch_session_report` | both | diagnostic session, clock alignment, watch report (see [DIAGNOSTICS.md](DIAGNOSTICS.md)) |
| `watch_setup` (own file) | phone | `paired_host` of the watch set up over Wi-Fi |

## 6. Design decisions

| Decision | Reason |
|---|---|
| Phone and watch app share the `applicationId` (`de.timersync.phone`) | The Wear OS Data Layer only connects apps with the same package name and signature. The Kotlin packages (`de.timersync.phone`/`.wear`) still differ. |
| Both APKs always have the same version | The message protocol is not versioned. The version is therefore set only once, in `gradle.properties`. |
| Notification actions before accessibility | Actions are the interface Samsung intends and need no visible screen. Accessibility is only a fallback for missing actions. |
| Accessibility clicks only clearly recognised elements | No coordinate taps, no other apps (`packageNames` is limited to Samsung Timer), only on an explicit command. |
| Command and confirmation are separate | A sent PendingIntent or an accepted click does not yet prove a timer change. |
| Diagnostics log state changes, not ticks | The buffers are deliberately small (100/150 events); per-second events would push out the relevant ones. |
| Updater instead of a store | The project is not distributed through a store. The installation remains an Android installation the user confirms. |
| ADB setup implemented in-house instead of libadb-android | No JitPack dependency, no LGPL code, no native libraries; the phone APK grows by only about 35 KB. Only pairing, connection, `shell:` and installation are needed. |
| Phone with platform views, watch with Compose for Wear OS | The phone needs no AndroidX. On the watch only Compose for Wear OS (Material 3) handles clipping at the round edge cleanly; R8 still keeps the APK at about 2.8 MB. |
| Texts as `t(de, en)` pairs instead of string resources | The screens are built in code; keeping both languages side by side keeps them in step. Only texts the system reads from the manifest are resources. |
| GNU GPL v3.0 | Free software with copyleft: changes that are distributed stay open. |

## 7. Known technical risks

- **Private Samsung structures:** `customDisplayBundle`, `nowBarData`, `secondaryInfo`,
  RemoteViews fields (through reflection) and resource IDs of the timer screen are not
  documented and may change with any firmware update.
- **Labels:** mapping actions to commands relies on German and English labels (`Pause`,
  `Fortsetzen`/`Weiter`/`Resume`, `Abbrechen`/`Cancel`/`Stop`). Other system languages are not
  recognised.
- **ADB setup:** depends on the watch's Wireless debugging and on mDNS in the Wi-Fi. Some routers
  and guest networks block mDNS between devices; the computer remains as a fallback. From
  Android 17 a newer `targetSdk` might require a local network permission (currently
  `targetSdk` 35).
- **Connection:** messages are not queued. If the other device cannot be reached, a state or
  command is lost; the user sees the send status. A missed "timer ended" state is corrected when
  the Samsung Timer app on the watch is opened (by the user or by a command).
