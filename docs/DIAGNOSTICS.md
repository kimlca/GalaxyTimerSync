# Diagnostics

The joint diagnostics record on both devices what Galaxy Timer Sync detects, sends and triggers,
and sum it all up in a compact text report on the phone. They are the most important tool to
understand problems on real hardware.

There are two ways to capture a problem:

- **Permanent log (error log):** always on, on both devices, without starting anything. After
  a problem, *Diagnostics → Copy log (phone + watch)* copies the last 7 days of both devices.
- **Diagnostic recording:** started before reproducing a problem; more detail around the moment,
  with clock alignment between the devices and a compact report.

The log entries and the reports are written in German regardless of the UI language; they are
meant for development.

## Permanent log

Every event that the apps record goes into the permanent log as well (the rolling buffer of
`DiagnosticLog`), whether a diagnostic recording runs or not.

| | Phone | Watch |
|---|---|---|
| Kept | 7 days, at most 1000 entries | 7 days, at most 500 entries |
| Size | about 300 KB at most | about 150 KB at most |

**Battery.** The log costs no wake-ups of its own:

- Entries are written only where the app is awake anyway (a command, a state change, an
  error); there are no timers, alarms or background jobs for the log.
- The same event repeated within a minute counts up the existing entry (`×12`) instead of
  adding rows, e.g. a failed transfer while the phone is out of reach.
- Old entries are removed every 50 entries, not on every write.
- The watch sends its log only when the phone asks for it (copying), never in the background.

**Levels.** Each entry is info, warning (`?`) or error (`!`), derived from its result and text
(`LogLevel`): failures, timeouts and crashes are errors; detours such as "Samsung Timer window
not available" or "no timer" are warnings. The diagnostics screen shows the phone's errors and
warnings of the last 7 days and the watch's from the last copy.

**Crashes.** `CrashRecorder` stores an uncaught exception (type, message, first stack frames) as
an error entry `crash` before Android ends the app.

**Copying.** *Copy log (phone + watch)* sends `/log/request` to the watch, which answers with
`/log/watch` (gzip-compressed JSON, see [PROTOCOL](PROTOCOL.md)). Without an answer within
10 s the phone's log is copied alone, with the reason. The text (`PermanentLogReport`):

```text
GALAXY TIMER SYNC | DAUERPROTOKOLL v1
Erstellt: … | Zeitraum: letzte 7 Tage
Handy: model | Android | App | notification access | background
Handy-Protokoll: 412 Einträge, 1 Fehler, 6 Warnungen
Uhr: … | Uhr-Protokoll: 230 Einträge, 0 Fehler, 3 Warnungen

PROBLEME (neueste zuerst):
14.12. 21:32:05 H ! Befehl fehlgeschlagen: pause [timer_control/failed] – … 

VERLAUF (alt → neu, 642 Einträge):
14.12. 21:31:58 H   Handy-Befehl gesendet: pause [timer_control/sent]
14.12. 21:31:59 W ? Samsung-Timer-Oberfläche … [accessibility_observation/window_unavailable] ×4 bis 21:32:30
```

`H` is the phone, `W` the watch. Watch times are taken from the watch's own clock (no clock
alignment as in a diagnostic recording; usually a few seconds at most apart).

## Flow

```mermaid
sequenceDiagram
    participant U as User (phone app)
    participant P as Phone
    participant W as Watch
    U->>P: Start diagnostics
    P->>P: create session "phone-<time>", take over 30 s pre-buffer
    P->>W: /diagnostics/control start
    W->>W: create session, take over 30 s pre-buffer
    W-->>P: /diagnostics/watch/status (clock alignment)
    Note over P,W: operate timers, test commands …
    U->>P: Stop recording
    P->>W: /diagnostics/control stop
    W->>W: build report and store it locally
    W-->>P: /diagnostics/watch/final
    P->>P: store report
    P-->>W: /diagnostics/watch/ack
    U->>P: Copy full report
```

- **Start:** if the watch does not confirm the start, the phone app shows this and sends the start
  again the next time the screen opens or after a reconnect.
- **Stop:** until the report has arrived, the button becomes "Request watch report again".
- **Robustness:** the watch stores its report before sending and sends it again after every
  reconnect until the confirmation arrives. The phone confirms only after storing; storing twice
  does no harm.
- **No matching session:** if the watch does not know the session (e.g. after a reinstall), it
  sends its rolling buffer and sets `watchSessionMatched = false`. The phone app points this out.

## Storage and limits

Events are kept in `timer_diagnostics.db` (SQLite, one per app):

| Limit | Value |
|---|---|
| Rolling buffer = permanent log (always on) | 7 days; phone 1000, watch 500 events |
| Events per session | 150 (older ones are dropped and counted) |
| Stored sessions | 2 |
| Pre-buffer at start | 30 seconds |
| Events in the watch report | 40, texts shortened, report ≤ 40 KiB |
| Events in the compact report | 40 event groups |

So that the buffers are enough for relevant events, the apps log **changes, not repeats**:

- Samsung notifications: one event when actions, status or remaining time source change, not on
  every update.
- Accessibility: one event (`ui_state_changed`) when window, timer status, running state, timer
  name or controls change, not on every countdown tick.
- Transport: successful transfers are not logged, only errors. The connected watch is only logged
  when it changes.

After the stop, a diagnostic session keeps collecting transport events until the watch report is
confirmed; that way transfer errors at the end also land in the session.

## Event format

| Field | Contents |
|---|---|
| `time` | Device wall-clock time (ms) |
| `elapsedRealtimeMs` | Time since device boot (ms), basis of the clock alignment |
| `device` | `phone` or `watch` |
| `event` | Readable description (German) |
| `type` | Category, e.g. `timer_control`, `timer_sync`, `accessibility_observation`, `diagnostic_session`, `diagnostic_transport`, `timer_ui`, `event` |
| `action` | e.g. command (`pause`) or accessibility event type |
| `result` | Result, e.g. `pending_intent_sent`, `state_changed`, `ui_state_changed`, `failed` |
| `detail` | Additional information |

The status values of the remote control are explained in
[PROTOCOL.md](PROTOCOL.md#timercommandresult).

## Clock alignment

At the start, the phone measures the round trip until the watch's confirmation:

- Phone anchor time = send time + half the round trip
- Offset = phone anchor time − watch wall-clock time at the confirmation
- Uncertainty = half the round trip

In the report, watch events are converted to the phone clock through `elapsedRealtimeMs` relative
to this anchor. Without clock alignment (start not confirmed) each device's wall-clock time is
used. A reboot of a device during the session makes the alignment invalid.

## Reading the compact report

"Copy full report" puts a text like this on the clipboard:

```
GALAXY TIMER SYNC | DIAGNOSE KOMPAKT v2
Session: phone-1765400000000 | Events: H52/W40
Phone: SM-S928B | Android 15/35 | App 0.1.10 (11)
Phone notification access: OK (connected)
Phone background: battery=unrestricted, pauseIfUnused=off (system)
Watch report: OK | Session match: true
Watch: samsung SM-L705F | Android 14 (API 34) | App 0.1.10 (11)
Watch permissions: notification=OK, accessibility=OK (listener connected)
Watch background: battery=default (no setting on watch), pauseIfUnused=off (system)
Clock sync: 412ms +/- 38ms
Dropped: phone=0, watch=0

TIMERS
Phone: pausiert 04:12 | 4 Min. 12 Sek.
Watch: läuft 09:58 | Pasta
Watch UI: 9 Minuten 58 Sekunden | controls=2 | nodes=31

EVENTS (max 40; UI countdown ticks omitted)
14:03:27 H/timer_control pause pressed | Steuerung gedrückt (Handy-App): pause
14:03:28 W/timer_control pause accessibility_click_performed | … | ACTION_CLICK auf pause_btn …
14:03:29 W/accessibility_observation TYPE_WINDOW_CONTENT_CHANGED ui_state_changed | Samsung-Timer-Oberfläche: Status=paused
14:03:29 H/timer_control pause state_changed | Watch-Timer-Zustandsprüfung: pause – state_changed
…
```

| Line | What to look for |
|---|---|
| `Watch report` / `Session match` | `MISSING` or `false`: report missing, or the watch did not know the session |
| `… permissions` / `notification access` | `MISSING` almost always explains missing states. `not connected`: access granted, but Android has not bound the listener; the app requests it again |
| `… background` | `battery=optimized` or `pauseIfUnused=on`: Android or One UI may put the app to sleep after days without use (see [SETUP.md](SETUP.md#both-keep-running-in-the-background-recommended)). `off (system)`: Android exempts the app itself because of the notification access |
| `Clock sync` | `unavailable`: start not confirmed, order between devices uncertain |
| `Dropped` | > 0: session buffer overflowed, older events are missing. The note "older events not sent" is no loss: the watch only sends its newest 40 events. |
| `TIMERS` | Last known state of both timers with the current remaining time |
| Event lines | `time device/type action result \| text \| detail [xN]`; `H` = phone (Handy), `W` = watch, `xN` = N equal events in a row |

The report contains device and version details as well as timer texts (e.g. timer names). Check
it before sharing and shorten it if needed.
