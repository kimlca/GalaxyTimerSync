<p align="center"><img src="docs/icon.svg" width="112" height="112" alt="Galaxy Timer Sync" /></p>

# Galaxy Timer Sync

Galaxy Timer Sync is an experimental Android / Wear OS bridge between the **original Samsung
timer apps** on the phone (Samsung Clock) and on the Galaxy Watch (Samsung Timer). The Samsung
apps stay installed and are not replaced: Galaxy Timer Sync reads their state, shows it on the
other device and can pause, resume or cancel the timer there.

| | |
|---|---|
| **Version** | 1.1.0 (versionCode 18, pre-release), see [CHANGELOG](CHANGELOG.md) |
| **Status** | Development / test version. Green CI does not replace a test with a paired Samsung watch. |
| **Platforms** | Phone with Android 8.0+ (API 26), Galaxy Watch with Wear OS 3+ (API 30) |
| **Languages** | English; German when the system language is German |
| **License** | [GNU GPL v3.0](LICENSE) |

## Features

| Feature | Status |
|---|---|
| Show the phone's timer state on the watch (remaining time, running/paused) | done |
| Show the watch's timer state on the phone, live from the Samsung Timer screen | done |
| Pause / resume / cancel the watch timer from the phone | done, tested on device (0.1.10) |
| Pause / resume / cancel the phone timer from the watch | done, tested on device (0.1.10) |
| The other device's timer as a live-counting notification with Pause/Resume/Cancel (phone: Android 16 Live Update for the Now Bar; watch: Ongoing Activity) | done, device test pending |
| Alert when the other device's timer runs out (triggered by the real end there) | done, device test pending |
| Several timers on the phone at once: one is mirrored, "+N more", the end of each timer is reported | done, device test pending |
| Home screen like the timer app (large remaining time, Pause/Resume/Cancel), settings and diagnostics below; watch app for round displays | done, device test pending |
| Battery-friendly: no polling, sends only on changes, throttled accessibility processing | done |
| Joint diagnostic recording on both devices with a compact report | done |
| Updates from GitHub Releases at the tap of a button | done |
| Install and set up the watch app from the phone (Wireless debugging, the watch is found automatically, only the code is typed) | done, tested on device (0.1.14) |
| **Create or start** a timer on the other device | not implemented |

A sent command is not a confirmed timer change. After every command both apps therefore watch
whether the Samsung state really changed and report that result separately.

## How it works (short version)

```mermaid
flowchart LR
    subgraph Phone
        SC[Samsung Clock] -- notification --> PL[Notification listener]
        PL --> PA[Galaxy Timer Sync]
    end
    subgraph Watch
        ST[Samsung Timer] -- notification --> WL[Notification listener]
        ST -- screen --> AS[Accessibility service]
        WL --> WA[Galaxy Timer Sync]
        AS --> WA
    end
    PA <-- "Wear OS Data Layer<br/>state · commands · diagnostics" --> WA
```

- **Read:** Both apps read the timer notifications of the Samsung apps. On the watch an
  accessibility service also reads the visible Samsung Timer screen, because the notification
  there carries no reliable remaining time.
- **Transfer:** States, commands and diagnostic data travel as small messages over the Wear OS
  Data Layer (Google Play services) directly between the paired devices.
- **Control:** The actions Samsung itself offers in the notification are preferred. If they
  are missing on the watch, the accessibility service taps the matching Samsung button (no
  coordinate taps, no other apps).

Details: [Architecture](docs/ARCHITECTURE.md) · [Message protocol](docs/PROTOCOL.md)

## Installation and setup

1. From the [latest release](https://github.com/kimlca/GalaxyTimerSync/releases/latest)
   install `phone-<version>.apk` on the phone. **Both devices must always run the same
   version.**
2. Phone: open the app and allow notification access.
3. Watch: on the watch switch on "Wireless debugging" and open "Pair new device"; on the phone
   go to *Settings → Set up watch over Wi-Fi*, type the code, tap **Pair**, then **Set up
   everything**. This installs the watch app and grants notification access, the
   accessibility service and the battery exemption. A computer with ADB works as well.
4. Start a timer in the Samsung app and check the display first, then the controls.

The full guide with ADB commands and troubleshooting is in [docs/SETUP.md](docs/SETUP.md).
Later updates are installed by each app itself via "Check for updates".

## Documentation

| Document | Contents |
|---|---|
| [Setup & troubleshooting](docs/SETUP.md) | Installation, permissions, ADB, common problems |
| [Architecture](docs/ARCHITECTURE.md) | Modules, components, data flow, design decisions |
| [Message protocol](docs/PROTOCOL.md) | Data Layer paths, payloads, status values, compatibility |
| [Diagnostics](docs/DIAGNOSTICS.md) | Diagnostic recording, storage limits, reading a report |
| [Development & release](docs/DEVELOPMENT.md) | Build, tests, CI, signing, versioning, release |
| [Hardware test plan](docs/HARDWARE_TEST.md) | Test steps on real devices |
| [Changelog](CHANGELOG.md) | Changes per version |

## Development in brief

```bash
./gradlew testDebugUnitTest      # unit tests of all modules
./gradlew assembleDebug          # debug APKs (default debug key)
./gradlew assembleRelease        # release APKs (signed only with signing/release.jks)
```

Requires JDK 17 and the Android SDK (platform 35). More in
[docs/DEVELOPMENT.md](docs/DEVELOPMENT.md).

## Known limits

- Galaxy Timer Sync relies on private, undocumented structures of the Samsung apps
  (notification extras, RemoteViews, view resource IDs). A Samsung firmware update can break
  single features at any time.
- Controlling the watch through accessibility may briefly bring the Samsung Timer app to the
  foreground.
- Without a connected device, states and commands are lost; there is no queue.
- Google Play Protect may warn when installing: the APKs come from GitHub, not from the Play
  Store, and need notification access and an accessibility service.

## Privacy

- The apps need notification access and, on the watch, optionally accessibility access. Only
  the Samsung timer packages are evaluated.
- Timer and diagnostic data are only exchanged between the paired devices; there is no server
  of our own. The update check only queries the GitHub Releases API.
- Diagnostic reports contain device, version and timer details. Check them before sharing.

## Legal

Galaxy Timer Sync is an independent project and is not affiliated with Samsung or Google.
Samsung, Galaxy and Wear OS are trademarks of their respective owners.

Copyright (C) 2026 kimlca

This program is free software: you can redistribute it and/or modify it under the terms of
the GNU General Public License as published by the Free Software Foundation, either version 3
of the License, or (at your option) any later version. It is distributed in the hope that it
will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
or FITNESS FOR A PARTICULAR PURPOSE. See the [LICENSE](LICENSE) file for details.
