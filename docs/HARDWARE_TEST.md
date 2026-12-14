# Hardware test plan

Unit tests and CI only check the logic. Whether Galaxy Timer Sync works with the actual Samsung
apps is only shown by this test on paired devices. Run it completely after every release that
changes detection, control or transfer.

The steps use the English UI labels. With a German system language the apps show the German
labels (e.g. *Einstellungen* for *Settings*).

## Preparation

- [ ] Phone and watch updated to the same version (the watch app and the phone app show it under
      "Check for updates")
- [ ] Phone: notification access on
- [ ] Watch: notification access on, accessibility service on
- [ ] Devices connected, watch unlocked
- [ ] All Samsung timers stopped
- [ ] Diagnostics started on the phone (*Settings* → *Open diagnostics* → "Start diagnostics");
      status "Recording on phone and watch"

Note device models, Android/Wear OS versions and versions of the Samsung apps.

## A. Display

| # | Step | Expected |
|---|---|---|
| A1 | Phone: start a timer (e.g. 5 min) in Samsung Clock | Phone card "RUNNING" with remaining time; the watch app shows the phone timer with the same remaining time (± 2 s) |
| A2 | Phone: pause in Samsung Clock | Phone card "PAUSED", remaining time stands still; watch shows "(paused)" with a standing remaining time |
| A3 | Phone: resume | Both count down again |
| A4 | Watch: start a timer in Samsung Timer, leave the app open | Phone card "GALAXY WATCH" keeps counting along |
| A5 | Watch: pause in Samsung Timer | Phone shows "PAUSED" with a standing remaining time |
| A6 | Watch: close Samsung Timer, timer keeps running | Phone still shows a sensible state (possibly without remaining time) |

## B. Control phone → watch

Watch timer running. After every step check the **actual** state on the watch.

| # | Step | Expected |
|---|---|---|
| B1 | Phone (*Diagnostics* screen): "Pause watch timer" | Watch timer paused; phone reports `state_changed` |
| B2 | Phone: "Resume watch timer" | Watch timer running; `state_changed` |
| B3 | Close Samsung Timer on the watch, then repeat B1 | The app opens briefly, timer paused |
| B4 | Phone: "Cancel watch timer" | Watch timer stopped; notification disappears |
| B5 | Let the watch timer run out, wait until it stopped ringing, then "Pause watch timer" on the phone | Phone shows "No timer is running on the watch any more"; the phone's mirror disappears |

## C. Control watch → phone

Phone timer running.

| # | Step | Expected |
|---|---|---|
| C1 | Watch (*Diagnostics* screen): "Pause" | Phone timer paused; watch reports `state_changed` |
| C2 | Watch (*Diagnostics*): "Resume" | Phone timer running; `state_changed` |
| C3 | Watch (*Diagnostics*): "Cancel" | Phone timer stopped |

## D. Diagnostics

| # | Step | Expected |
|---|---|---|
| D1 | Phone: "Stop recording" | After a few seconds "The watch report is here" |
| D2 | "Copy full report" and look at it | `Watch report: OK`, `Session match: true`, `Clock sync` with a value, `Dropped: phone=0, watch=0` |
| D3 | Check the event lines | Commands and `ui_state_changed` changes visible, no per-second repeats |
| D4 | Optional: disconnect watch Bluetooth before D1, reconnect afterwards | Report arrives after the reconnect, or through "Request watch report again" |

## E. Update

| # | Step | Expected |
|---|---|---|
| E1 | "Check for updates" on the current version | "You already have the current version" without download |
| E2 | Watch with Wi-Fi in range: update to a newer version | Status says "over Wi-Fi"; progress bar and percentage run up to 100 %; screen stays on; then the install dialog |
| E3 | Watch Wi-Fi off: update | After at most 10 s "over the phone connection (no Wi-Fi available)"; download still runs with progress |
| E4 | Phone: update to a newer version | Progress bar and percentage, then the install dialog |

## F. Mirror notification

Notifications are allowed in both apps, the switches are on.

| # | Step | Expected |
|---|---|---|
| F1 | Phone: start a timer in Samsung Clock | Watch shows a notification "Phone timer" with a live remaining time; the watch face or the watch's Now Bar shows the ongoing activity (if One UI Watch supports it) |
| F2 | Watch: "Pause" in the notification | Phone timer paused; watch notification shows "Paused" with a standing remaining time and "Resume" |
| F3 | Watch: "Resume", then "Cancel" | Phone timer continues, then ends; notification disappears |
| F4 | Watch: start a timer in Samsung Timer | Phone shows "Watch timer" with a live remaining time in the notification, status bar and Now Bar (possibly needs the developer option "Live notifications for all apps") |
| F5 | Phone: Pause, Resume, Cancel in the notification | Watch timer follows; the notification changes or disappears |
| F6 | Let the timer run to the end | Mirror notification disappears at most a few seconds after the end |
| F7 | Switch off in one app | That app's mirror notification disappears at once and does not come back |

For the report: whether the watch timer appeared in the phone's Now Bar, with or without the
developer option, and whether the watch showed it at the bottom edge.

## G. Home screens, menus and round display

| # | Step | Expected |
|---|---|---|
| G1 | Watch timer running, open the phone app | Home screen like the timer app: name, large remaining time, "Running · ends at …", Pause and Cancel; "Settings" at the bottom |
| G2 | Phone home screen: Pause, Resume, Cancel | Watch timer follows; button switches between Pause and Resume; after Cancel "No timer on the watch" |
| G3 | Phone: revoke notification access as a test, open the app | Home screen shows "Setup incomplete"; *Settings* shows the missing access and leads to the setting |
| G4 | Phone: *Settings* → "Open diagnostics" | Status cards, test controls, diagnostic recording; Back leads to the settings |
| G5 | Phone timer running: on the watch tap the notification or the Now Bar entry | Watch app opens the timer overview with large remaining time, Pause and Cancel |
| G6 | Watch: scroll the list with finger or bezel | Nothing cut off at the edge; "Settings" at the bottom |
| G7 | Watch: *Settings* → "Diagnostics", swipe right twice | Diagnostics appear; swiping leads back to the settings and the timer overview |
| G8 | Watch: toggle "Show phone timer" | State is kept after opening the app again |
| G9 | Phone and watch: system language English, then German (on the phone also per app: Android settings → Apps → Galaxy Timer Sync → Language) | All menus, buttons and notifications follow the language; German only when the language is German |

## H. Timer end and energy

| # | Step | Expected |
|---|---|---|
| H1 | Start a phone timer, then cancel it **in the phone's Samsung Clock app** | Mirror on the watch disappears within a few seconds, without opening the Clock app again |
| H2 | Start a phone timer, cancel it through the phone's Samsung notification | as H1 |
| H3 | Let a phone timer run to the end | Mirror disappears at the latest when it rings |
| H4 | Watch: leave the Samsung Timer app open for 5 min, timer running | Phone always shows the right remaining time; no per-second events in the diagnostic report |
| H5 | "Force stop" the app on phone and watch in app info, then start a timer on the other device | Mirror notification appears without opening an app |
| H6 | Phone: *Settings* → "Samsung timer card in the Now Bar" on (default), start a watch timer | Now Bar (lock screen): large ticking remaining time, white hourglass instead of the colourful app icon, Pause button on the right. Status bar chip: blue, hourglass and the remaining time counting every second, not just an hourglass or a fixed time. If the entry disappears from the Now Bar: note it and switch the option off |
| H7 | Let a phone timer (1 min) run out | Watch vibrates with "Phone timer finished", at the same time as the phone rings; counts up from the end |
| H8 | Let a watch timer (1 min) run out | Phone shows "Watch timer finished" with sound, at the same time as the watch |
| H9 | Cancel a phone timer 10 s before the end | No end alert on the watch |
| H10 | Phone: start two timers (2 min and 1 min) | Watch shows the one started last with "+1 more timer"; Pause acts on it; an alert on the watch for each timer's end |
| H11 | Switch "Notify when the timer ends" / "Alert at timer end" off | No end alert on this device |
| H12 | Start a phone timer, after 30 s pause it on the watch, resume, pause again after another 30 s | At every pause the watch shows the same remaining time as the phone (±1 s), not the set duration |
| H13 | Watch timer running: look at the phone's lock screen and home screen | Now Bar or status bar chip shows the ticking remaining time, not just the name |
| H14 | Phone: accessibility service "Read Samsung Clock" on. Start a phone timer, open the Samsung Clock app, wait 1 min, pause there, resume, close the app | Watch mirror stays the whole time, follows Pause and Resume; after closing the same remaining time as the phone |
| H15 | As H14, but cancel in the open Clock app | Watch mirror disappears, no end alert |
| H16 | As H14, let the timer run out with the Clock app open | Watch shows "Phone timer finished" |
| H17 | Clock app open, press Pause on the watch | Phone timer paused (tap in the app) |
| H18 | Phone: *Background* shows battery "Unrestricted"; watch: battery only as the note "Battery: default …", nothing orange. Both: "Pause when unused: off" or "Protected" / "off (system)" (or the line is missing) | Phone home screen without a note; watch home screen without "Check setup" |
| H19 | Do not open either app for 3 days, then start a timer on the phone and one on the watch | The mirror appears each time without opening an app; diagnostic report shows `connected` |
| H20 | Let a watch timer (1 min) run out, tap **Dismiss** in "Watch timer finished" on the phone | Watch stops ringing, the alert on the phone disappears. Otherwise: the alert shows "Dismiss did not work", copy the diagnostic report (it contains the buttons found) |
| H21 | Let a watch timer run out, stop it on the watch | The alert on the phone disappears |
| H22 | Use normally for a day | Battery use of the watch app in the watch's battery settings unremarkable |
| H23 | Watch timer running, watch screen off (arm down). Cancel it on the phone | Watch screen turns on, the watch timer is cancelled within a few seconds without touching the watch. Diagnostic report: `screen_woken` |
| H24 | Watch timer running with the Samsung card: watch the status bar for 20 s | The chip keeps its width; the icons to its right do not appear and disappear. Otherwise: diagnostics → "Chip width" → "monospace digits" and look again; send "Compare notifications" |
| H25 | Without starting a diagnostic recording: use timers on both devices for a while, then phone *Diagnostics → Copy log (phone + watch)* | Toast "Copied: N entries from the phone, M from the watch"; the text has both devices in one timeline; the error log section shows the counts |
| H26 | Watch out of reach (Bluetooth off on the phone), copy the log | After at most 10 s: "Copied: the phone's log only" with the reason |

## I. Set up the watch over Wi-Fi

| # | Step | Expected |
|---|---|---|
| I1 | Watch: Wireless debugging on, "Pair new device" open. Phone: *Settings → Set up watch over Wi-Fi* | Within a few seconds "Pairing mode found: <IP>:<port>", without typing IP or port |
| I2 | Type the code from the watch, tap "Pair" | Nothing happens after six digits; only "Pair" pairs. "Paired", the watch lists "GalaxyTimerSync@…" under paired devices, the indicator at the top turns green "Connected · <model> · <IP>:<port>" |
| I3 | Type a wrong code | "Wrong or expired code", no pairing |
| I4 | Set up everything | Download with progress, "✓ Watch app … installed" (or "up to date"), three ✓ for the permissions; afterwards the watch app shows all permissions green |
| I5 | Later again: only Wireless debugging on, Set up everything | Connects without a code |
| I6 | Remove the pairing on the watch, Set up everything | "The watch does not know this phone yet …" |
| I7 | The phone itself has Wireless debugging on | The phone does not appear as a target |
| I8 | Paired watch, switch "Wireless debugging" off and on again | Indicator turns grey "Not connected", then through "Checking connection …" back to green "Connected" |

## Record the result

For every failed step: step ID, expected and actual behaviour, and the copied diagnostic report.
How to read the report: [DIAGNOSTICS.md](DIAGNOSTICS.md).
