# Setup and troubleshooting

## Requirements

- Samsung phone with Samsung Clock, Android 8.0 or newer
- Galaxy Watch with Wear OS 3 or newer and the Samsung Timer app
- Phone and watch paired (Galaxy Wearable) and connected
- For the first installation on the watch: a phone with Android 10+ on the same Wi-Fi as the
  watch (no computer needed), or a computer with [ADB](https://developer.android.com/tools/adb)

The apps are shown in German when the system language (or, on Android 13+, the app's own
language under *Settings → Apps → Galaxy Timer Sync → Language*) is German, and in English
otherwise. Menu paths below use the English labels; the Samsung settings may be named slightly
differently depending on the One UI version.

## 1. Install the apps

Both APKs come from the same [GitHub release](https://github.com/kimlca/GalaxyTimerSync/releases/latest):

| Device | File |
|---|---|
| Phone | `phone-<version>.apk` |
| Watch | `watch-<version>.apk` |

**Both devices must run the same version**, otherwise they do not understand each other (see
[PROTOCOL.md](PROTOCOL.md#compatibility)).

**Phone:** download the APK and open it; Android asks for permission to install apps from this
source. Google Play Protect may warn, because the app does not come from the Play Store and
asks for notification access and an accessibility service. "Install anyway" continues.

**Watch, without a computer (recommended):** the phone app installs the watch app over the
watch's "Wireless debugging" and grants all permissions on the watch in the same go.

1. Watch and phone on the same Wi-Fi; switch on Wi-Fi on the watch.
2. On the watch tap the software version seven times under *Settings → About watch → Software*
   (developer options, needed only once). Then under *Developer options* switch on
   "ADB debugging" and "Wireless debugging", and in there open "Pair new device".
3. Phone app → *Settings → Watch app → Set up watch over Wi-Fi*. The app finds the watch on the
   Wi-Fi itself (address and pairing port). Type only the **six-digit code** from the watch
   and tap **Pair**. The status at the top turns green ("Connected") as soon as the connection
   to the watch works.
4. Tap **Set up everything**: downloads the newest watch app from the release, installs it and
   grants notification access, the accessibility service "Timer control" and the battery
   exemption. The log below shows every step with ✓ or ✗.
5. Afterwards **switch off** "Wireless debugging" on the watch again; that saves battery.

The pairing is kept. For a later update, "Wireless debugging" on and **Set up everything** (or
"Only install / update watch app") is enough, without a new code. The watch lists the phone
under paired devices as "GalaxyTimerSync@<phone model>"; it can be removed there, too.

How it works: adbd on the watch announces Wireless debugging via mDNS/DNS-SD on the Wi-Fi: the
pairing service `_adb-tls-pairing._tcp` only while "Pair new device" is open, and the connect
service `_adb-tls-connect._tcp` while Wireless debugging is on. `adb pair` and
`adb mdns services` on a computer use the same (see
[ARCHITECTURE.md](ARCHITECTURE.md#37-set-up-the-watch-over-wi-fi-adb)).

**Watch, with a computer:** switch on the developer options as above, then:

```bash
adb pair <IP>:<pairing port>      # type the code from the watch
adb connect <IP>:<port>
adb install watch-1.1.10.apk
```

Later updates are installed by both apps themselves via **"Check for updates"**. Android
confirms every installation; the first update check asks for permission to install apps from
Galaxy Timer Sync. Both apps show a progress bar while downloading. The watch downloads over
Wi-Fi when a saved network is in range, otherwise over the phone connection, which takes
noticeably longer. Pre-releases are offered as well.

## 2. Permissions

### Phone: notification access (required)

Open the app → "Open notification access" → switch on **Galaxy Timer Sync**. Under *Settings*
(at the bottom of the home screen), "Read Samsung timer" then shows a green "Notification access
active". If a permission is missing, the home screen shows "Setup incomplete".

### Phone: accessibility service "Read Samsung Clock" (optional)

While the Samsung Clock app is open on the phone, Samsung hides its timer notification. Without
this accessibility service the phone timer then disappears from the watch. With it, the app
reads the remaining time straight from the open Clock app.

App *Settings* → "Read Samsung Clock app (optional)" → *Open accessibility* → *Installed apps*
→ switch on "Galaxy Timer Sync – Read Samsung Clock". If the switch is greyed out: *App info* of
Galaxy Timer Sync → menu ⋮ → "Allow restricted settings", then try again. The service only
receives events of the Samsung Clock app.

### Watch: notification access (required)

If the watch was set up via *Set up watch over Wi-Fi*, this is already done (as is the
accessibility service below). Wear OS often offers no settings screen for it. With ADB:

```bash
adb shell cmd notification allow_listener de.timersync.phone/de.timersync.wear.TimerNotificationListener
```

The package name is `de.timersync.phone` on both devices; that is on purpose (see
[ARCHITECTURE.md](ARCHITECTURE.md#6-design-decisions)). Afterwards the watch app's *Settings*
show "✓ active" for "Read Samsung Timer". While the access is missing, tapping that row shows
the command right on the watch.

### Watch: accessibility service (recommended)

Without it the phone gets no reliable remaining time from the watch, and commands to the watch
only work when Samsung offers matching notification actions.

In the watch app under *Settings* tap "Timer control" and switch on **Galaxy Timer Sync –
Control Samsung Timer** under *Accessibility*. If the setting is missing on the watch:

```bash
# Careful: overwrites the list of accessibility services that are already on.
adb shell settings get secure enabled_accessibility_services
adb shell settings put secure enabled_accessibility_services de.timersync.phone/de.timersync.wear.SamsungTimerAccessibilityService
adb shell settings put secure accessibility_enabled 1
```

If other services are already on, append the new entry to the output of the first command,
separated by `:`.

The service is limited to the Samsung Timer app. It reads its screen and taps Pause, Resume or
Cancel only on an explicit command from the phone.

### Both: allow notifications (recommended)

On first start both apps ask for permission to post notifications. With it, the phone shows a
running watch timer and the watch shows a running phone timer as a notification of their own,
with Pause, Resume and Cancel. To turn that off, use "Watch timer as notification" (phone) or
"Show phone timer" (watch) in the app.

**Now Bar on the phone:** the notification asks to be shown as an Android 16 Live Update.
Samsung shows such Live Updates of other apps in the Now Bar and the status bar. If the watch
timer does not appear there, switch on **"Live notifications for all apps"** under *Settings →
Developer options*. The name may differ between One UI versions.

The setting **"Samsung timer card in the Now Bar"** (on by default on Samsung phones) shows the
watch timer in the Now Bar like the Samsung Clock app: large ticking remaining time, white
hourglass, Pause as an icon button. The status bar chip shows the remaining time to the second.
It uses undocumented Samsung fields; if the timer disappears from the Now Bar, switch it off.

**Watch:** the phone timer appears there as an Ongoing Activity. Whether One UI Watch shows it
in the Now Bar at the bottom depends on the watch software.

### Both: keep running in the background (recommended)

The app never needs to be opened: Android binds the notification access itself, and messages
from the other device wake it. One UI, however, puts apps that are not opened for a while to
sleep automatically ("Sleeping apps", "Deep sleeping apps"); notification access does not count
as use. So that a timer is still mirrored after days without opening the app:

- **Battery "Unrestricted" (phone only):** in the phone app tap *Settings → Background* and
  confirm. Alternatively *Settings → Apps → Galaxy Timer Sync → Battery → Unrestricted*. Wear OS
  has no such setting, and the watch does not need it: Android binds the notification access
  itself, and Google Play services wake the app for messages from the phone. The watch app
  therefore shows the battery state only as information. (If you want it anyway:
  `adb shell dumpsys deviceidle whitelist +de.timersync.phone` on the watch.)
- **Phone, in addition:** *Settings → Battery → Background usage limits → Never sleeping apps* →
  add Galaxy Timer Sync. The app cannot check this list itself.
- **"Pause app activity if unused" off:** otherwise Android pauses apps that were not opened
  for months. From Android 13 on this is usually already taken care of: Android never pauses
  apps with notification access. The switch (on Samsung "Manage app if unused") is then greyed
  out and off, and the app shows "Protected" or "off (system)". Otherwise the row "Do not pause
  when unused" on the phone leads to the setting. The watch has no such switch; there the
  notification access alone protects the app.

If something is missing, the phone's home screen says so. The watch shows only missing
permissions on its home screen ("Check setup"); the background hints are only under
*Settings → Background* there.

## 3. First function test

1. Start a Samsung timer on the phone: the watch app shows it on its home screen ("Phone timer").
2. Start a Samsung timer on the watch and open the Samsung Timer app once: the phone app shows
   it on its home screen ("Watch timer") with the remaining time counting down.
3. Only then try the controls. Detailed procedure: [HARDWARE_TEST.md](HARDWARE_TEST.md).

## Troubleshooting

| Symptom | Possible cause and fix |
|---|---|
| *Set up watch over Wi-Fi* does not find the watch | Watch and phone not on the same Wi-Fi, watch Wi-Fi off, or "Wireless debugging" off. Guest networks and some routers block mDNS between devices; then use a computer. |
| "Wrong or expired code" | The code is only valid while "Pair new device" is open on the watch. Open the dialog again and type the new code. |
| "The watch does not know this phone yet" | The pairing was removed on the watch, or the app data on the phone was cleared. Pair again. |
| "The watch does not answer" | Seen right after switching on Wireless debugging: the watch's Wi-Fi or screen was still asleep. Keep the watch screen on and try again. |
| "Installation refused: Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE …]" | The watch has a version with a different signature (e.g. a debug build). Uninstall it first. |
| Card stays at "No … detected yet" | Notification access is missing on that device. Grant it and reopen the app; if needed restart the timer so Samsung posts the notification again. |
| No data from the other device | Devices not connected, different app versions, or notification access missing on the other device (message reception runs there as well). |
| Watch remaining time "not readable" | Accessibility service off, or the Samsung Timer app not opened since the timer started. |
| Command reports `no_action` | Samsung offers no matching action right now; also switch on accessibility on the watch. |
| Command reports `timer_window_open_timeout` | The Samsung Timer app was opened, but its window was not recognised in time. Unlock the watch and try again. |
| "No timer is running on the watch any more" (`no_timer`) | The phone still showed a watch timer that had already ended. The display on the phone is cleared. |
| `no_state_change_observed` | No clear state change seen within 4–5 s. Check the actual state on the device; the message does not prove a failure. |
| Phone timer shows status "unknown" | The action labels of the Samsung notification were not recognised (e.g. a system language other than German/English). Record diagnostics and check the report (line `Aktionen=`). |
| Watch report missing | Tap "Request watch report again", unlock the watch and keep it connected. |
| Update check fails | Check the device's internet connection; GitHub limits anonymous API requests to 60 per hour. |
| Watch does not download over Wi-Fi | The status line names the route ("over Wi-Fi" or "over the phone connection"). Switch on Wi-Fi on the watch and save the network there once. |
| Update "Installation failed" | APK with a different signature (e.g. your own debug build installed): uninstall the app and install the release APK again. |

If a problem cannot be narrowed down: record diagnostics and read the report as described in
[DIAGNOSTICS.md](DIAGNOSTICS.md).
