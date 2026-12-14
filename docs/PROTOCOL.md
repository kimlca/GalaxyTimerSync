# Message protocol

The phone and watch apps exchange messages through the `MessageClient` of the Wear OS Data Layer.
All paths and shared names are defined in `common/.../SyncProtocol.kt`.

## Compatibility

The protocol is **not versioned**. Phone and watch must therefore always run the same app
version. Every change to paths, required fields or status values is a protocol change and belongs
in the [CHANGELOG](../CHANGELOG.md).

| Version | Protocol change |
|---|---|
| 0.1.10 | Phone state contains `status`, `timerChronometerRunning`, `runningStateSource`; watch state also `timerStatus` |
| 0.1.10 | Watch final report as a single message (`/diagnostics/watch/final`), block transfer removed |
| 0.1.12 | New path `/timer/ended`; phone state contains `otherTimers`; `/timer/state` is received by `WearableConnectionListenerService` |
| 0.1.13 | Command `dismiss`; `/timer/ended` with `dismissed`; new values of `remainingSource` on the phone |
| 1.0.1 | Watch: `notification_removed` with `reason` also when the Samsung Timer app shows its presets; command result `no_timer` |

## Overview

| Path | Direction | Payload | Receiver |
|---|---|---|---|
| `/timer/state` | Phone ↔ Watch | JSON: timer state | `WearableConnectionListenerService` (declared in the manifest) |
| `/timer/ended` | Phone ↔ Watch | JSON: a timer has run out | `WearableConnectionListenerService` (declared in the manifest) |
| `/timer/command` | Phone ↔ Watch | Text: `pause`, `resume`, `cancel` or `dismiss` | `TimerNotificationListener` |
| `/timer/command/result` | Answer | JSON: execution result | `TimerNotificationListener` |
| `/timer/command/state` | Answer | JSON: observed state change | `TimerNotificationListener` |
| `/diagnostics/control` | Phone → Watch | JSON: start/stop diagnostics | Watch `WearableConnectionListenerService` |
| `/diagnostics/watch/status` | Watch → Phone | JSON: start confirmation, clock alignment | Phone `WearableConnectionListenerService` |
| `/diagnostics/watch/final` | Watch → Phone | JSON: watch final report | Phone `WearableConnectionListenerService` |
| `/diagnostics/watch/ack` | Phone → Watch | JSON: receipt confirmation | Watch `WearableConnectionListenerService` |
| `/log/request` | Phone → Watch | JSON: request for the permanent log | Watch `WearableConnectionListenerService` |
| `/log/watch` | Watch → Phone | gzip-compressed JSON: the watch's permanent log | Phone `DiagnosticsActivity` (only while it waits) |

All texts are UTF-8. The apps send to all connected nodes (`NodeClient.connectedNodes`); answers
go to the sending node. The capability `galaxy_timer_sync_diagnostics` is used to send open
diagnostic messages again after a reconnect.

## `/timer/state`

Sent when the display on the other side would change (status, name, end time by more than 1.5 s,
number of other timers). Sources are the Samsung notification and, on the watch, also the
Samsung Timer screen. The receiver stores the message unchanged as `remote_state`.

If several timers run on the phone, the message describes one of them, the **main timer**: the one
started last, as long as it exists (so pausing does not switch the displayed timer), otherwise the
running one that ends first. Commands from the watch act on this timer. `otherTimers` gives the
number of the others.

### Common fields

| Field | Type | Meaning |
|---|---|---|
| `source` | `"phone"` / `"watch"` | Sending device |
| `package` | String | Samsung package |
| `status` | String | `running`, `paused`, `finished`, `unknown` or `notification_removed` |
| `timerChronometerRunning` | Boolean or `null` | Is the timer running? `null` = unknown |
| `remainingAtCaptureMs` | Long | Remaining time at capture in ms; `-1` = unknown |
| `capturedAtEpochMs` | Long | Capture time (sender's wall clock) |
| `remainingSource` | String | Origin of the remaining time (see below) |
| `title`, `text`, `secondaryInfo`, … | String | Texts of the Samsung notification |
| `actions` | String | Action labels, separated by ` \| ` |
| `postedAt` | Long | Send time |
| `otherTimers` | Int | Phone only: number of further Samsung timers besides this one (missing = 0) |
| `transportReduced`, `transportOriginalBytes` | | Note that only a selection of the locally stored fields was transferred |

The remaining time at display time is `remainingAtCaptureMs − (now − capturedAtEpochMs)` for a
running timer and `remainingAtCaptureMs` for a paused one. Since the clocks of both devices only
roughly agree, the display on the other device is accurate to a few seconds.

### Values of `remainingSource`

| Value | Device | Source |
|---|---|---|
| `notification_chronometer` | Phone | `Notification.when` of a countdown chronometer |
| `started_with_duration` | Phone | New timer: set duration from Samsung's text from the first post |
| `running_since_last_update` | Phone | Still running: previous end time (plus added time) |
| `paused_from_running` | Phone | Paused: previous end time minus the moment of pausing |
| `paused_unchanged` | Phone | Still paused: remembered remaining time |
| `resumed_after_pause` | Phone | Resumed: moment of resuming plus remembered remaining time |
| `samsung_end_time` | Phone | End time from Samsung's text (`… / 16:22`), ±30 s |
| `clock_app_accessibility` | Phone | Open Samsung Clock app, read through the accessibility service |
| `samsung_remoteviews_chronometer` | Watch | Base of the RemoteViews chronometer in `nowBarData` |
| `accessibility_running_timer_layout` | Watch | Visible Samsung Timer screen |
| `unavailable` | both | No remaining time readable |

### Additional fields

- **Phone:** `runningStateSource` (`notification_action_labels` or `unavailable`),
  `usesChronometer`, `chronometerCountDown`, `chronometerBase` (= `Notification.when`), IDs and
  category of the notification.
- **Watch (notification):** `timerStatus` (instead of `status`), `timerDisplayText`,
  `timerChronometerBaseElapsedRealtime`, `remoteViewActionCandidates`, RemoteViews dumps
  (dropped above 60 KiB).
- **Watch (accessibility):** `accessibilityTimerUi` with countdown description, recognised
  controls and digits.

When the Samsung notification is removed, a state with `status = "notification_removed"` follows.
When the watch's Samsung Timer app shows its start screen with presets and Samsung has no timer
notification, the watch also sends `notification_removed` (with a `reason`); the phone removes its
mirror.

## `/timer/ended`

A timer of the sender has run out. The sender decides this itself, at the moment of the real end:
a timer that was last **running** disappears (Samsung removes the countdown notification or
replaces it with the ringing notification, or the watch's timer app shows 00:00), and its end time
lies between 5 s in the future and 3 min in the past (`TimerMirror.endedNaturally`). If a timer
disappears earlier, it was cancelled; then nothing is sent.

| Field | Type | Meaning |
|---|---|---|
| `source` | `"phone"` / `"watch"` | Sending device |
| `label` | String | Timer name, empty if unknown |
| `endEpochMs` | Long | End time of the timer (sender's wall clock) |
| `detectedAtEpochMs` | Long | Time of detection |
| `dismissed` | Boolean | Watch only: `true` = the ringing timer was stopped; the phone removes its end alert |

`dismiss` (command) stops a ringing watch timer: first a matching action of the Samsung
notification (dismiss, close, stop, end), otherwise through the accessibility service a button or
`ACTION_DISMISS` of the ringing screen. The timer app is not opened for this. Once all Samsung
notifications of the ringing timer are gone, the watch sends `/timer/ended` with
`dismissed: true`.

The watch may report the same end from the notification and the screen. Sender and receiver drop
repeats (same name, end time ±10 s, `TimerMirror.isSameEnd`).

## `/timer/command`

The payload is the plain command as text, **not JSON**: `pause`, `resume`, `cancel` or `dismiss`.
Other values are answered with `invalid_command`.

## `/timer/command/result`

Answer right after the attempt to execute.

| Field | Meaning |
|---|---|
| `command` | Command |
| `status` | Result, see table |
| `action` | Label or resource ID of the triggered element |
| `method` | `notification_action`, `remote_views_pending_intent` or `accessibility_node_action_click` |
| `actionFound`, `pendingIntentSent` | Boolean summary |
| `launchMethod` | Watch accessibility after opening the app only: `notification_content_intent`, `package_launch_intent` or `package_launch_intent_fallback` |
| `detail` | Human-readable explanation |
| `time` | Time |

| `status` | Meaning |
|---|---|
| `pending_intent_sent` | Samsung action triggered; the effect is checked afterwards |
| `accessibility_click_performed` | Watch: click accepted by the system; the effect is checked |
| `accessibility_click_rejected` | Watch: click rejected by the system |
| `no_action` | No matching current action (and on the watch no accessibility result) |
| `stale_action` | Only stale actions (older than 10 minutes) present |
| `send_failed` / `error` | Triggering the action threw an exception |
| `invalid_command` | Unknown command |
| `accessibility_service_unavailable` | Watch: accessibility service not connected |
| `accessibility_window_unavailable` | Watch: Samsung Timer window not available |
| `accessibility_control_not_found` / `_not_clickable` | Watch: control missing or not clickable |
| `accessibility_main_thread_timeout` / `_unavailable`, `accessibility_result_missing` | Watch: internal execution error |
| `timer_launch_failed` | Watch: the Samsung Timer app could not be opened |
| `timer_window_open_timeout` | Watch: app opened, but the window was not available in time |
| `no_timer` | Watch: the Samsung Timer app shows its presets; no timer is running |

## `/timer/command/state`

After `pending_intent_sent` or `accessibility_click_performed` the executing device observes the
Samsung state (watch 4 s, phone 5 s). The watch evaluates both the Samsung notification and the
timer screen read by the accessibility service, because Samsung often does not update the
notification after "Resume".

| `status` | Meaning |
|---|---|
| `state_changed` | Expected change observed (Pause: running → paused; Resume: the reverse; Cancel: notification removed) |
| `no_state_change_observed` | No clear change observed. This does not prove that the command had no effect. |
| `verification_unavailable` | Phone: the initial state was unknown |
| `superseded` | A new command replaced the check |

Fields: `command`, `status`, `verificationSource`, `detail`, `time`. `verificationSource` is
`notification_action_labels` on the phone, `samsung_notification` or `accessibility_timer_ui` on
the watch (`unavailable` if there is no confirmation).

## Send status in the UI

Until the answer arrives, the sending app shows a local status: `sending`, `sent_to_watch` /
`sent_to_phone`, `no_watch_connected` / `no_phone_connected`, `send_failed`,
`connection_lookup_failed`.

## Diagnostic messages

### `/diagnostics/control` (Phone → Watch)

```json
{ "operation": "start", "sessionId": "phone-1765400000000",
  "phoneSentEpochMs": 1765400000000, "phoneElapsedRealtimeMs": 123456789 }
```

`operation` is `start` or `stop`. A repeated `start` of the same session is only confirmed again.
A repeated `stop` sends the stored report again as long as it is not confirmed.

### `/diagnostics/watch/status` (Watch → Phone)

```json
{ "sessionId": "phone-…", "status": "recording",
  "watchEpochMs": 1765400000123, "watchElapsedRealtimeMs": 98765432 }
```

From this the phone computes the clock alignment, see
[DIAGNOSTICS.md](DIAGNOSTICS.md#clock-alignment).

### `/diagnostics/watch/final` (Watch → Phone)

A single message, at most 40 KiB:

| Field | Contents |
|---|---|
| `sessionId` | Session |
| `device`, `android`, `appVersion`, `appVersionCode` | Watch details |
| `notificationListenerAccess`, `accessibilityObserverEnabled` | Permissions |
| `accessibilityObserverSnapshot` | Shortened last accessibility snapshot |
| `events` | Last up to 40 events (texts shortened) |
| `eventsDropped`, `eventsTruncatedForTransfer` | Dropped events, or events left out for the transfer |
| `watchSessionMatched` | `false` if the watch had no matching session and sends its rolling buffer |
| `createdAtEpochMs` | Creation time |

### `/diagnostics/watch/ack` (Phone → Watch)

```json
{ "sessionId": "phone-…", "status": "received" }
```

Sent only after the phone has stored the report permanently.

## Permanent log messages

### `/log/request` (Phone → Watch)

```json
{ "requestId": "<uuid>" }
```

Sent when the user copies the log. The watch answers only then; there is no background sync.

### `/log/watch` (Watch → Phone)

Not plain text: gzip-compressed UTF-8 JSON (`LogTransfer`), at most 90 KiB. If the log does not
fit, the oldest events are left out and counted in `eventsOmitted`.

| Field | Meaning |
|---|---|
| `requestId` | From the request; the phone ignores answers to other requests |
| `device`, `android`, `appVersion`, `appVersionCode` | Watch and app |
| `notificationListenerAccess`, `accessibilityObserverEnabled`, `background` | Setup state |
| `errors`, `warnings` | Counts of the last 7 days (repeats counted) |
| `events` | Permanent log, oldest first: `time`, `device`, `event`, `type`, `action`, `result`, `detail`, `level`, and for repeats `repeat` and `lastTime` |
| `eventsOmitted` | Oldest events left out to fit the message |
| `createdAtEpochMs` | Creation time |
