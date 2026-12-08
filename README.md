# Samsung Timer Sync — Prototype 0.1.0

An experimental two-device bridge for the stock Samsung Clock/Timer notifications. It does not replace Samsung Timer.

## Modules
- `phone`: Android app + notification listener for the Samsung Clock package (`com.sec.android.app.clockpackage`).
- `wear`: Wear OS app + notification listener for Samsung Watch Timer (`com.samsung.android.watch.timer`).
- Both modules exchange timer notification snapshots and remote action commands over the Wear OS Data Layer.

## Important prototype limits
This is an early diagnostic prototype, not a finished synchronizer.

1. It captures notification title/text/action labels and sends a snapshot to the paired device.
2. It attempts to invoke the local Samsung notification action (`Pause`, `Fortsetzen`, `Abbrechen`) when a remote command arrives.
3. It does not yet reliably parse Samsung's private chronometer RemoteViews payload. The referenced Watch Timer Bridge project documents a watch-specific path through `customDisplayBundle/cardChronometerRemoteView`; that implementation needs to be integrated and tested against the phone notification separately.
4. It does not create/start a timer on the other device. Timer creation is not exposed by a documented public Samsung API.
5. Notification action PendingIntents are only available while the corresponding notification is active and the listener process retains them. Android/Samsung may restrict or change these actions.
6. The current command routing is a first test implementation and needs device-side validation, conflict handling, stale-state handling, and reliable peer selection before daily use.

## Build
Open this directory in Android Studio (recent stable version) and allow Gradle sync. Build variants:
- `:phone:assembleDebug`
- `:wear:assembleDebug`

Or push to a GitHub repository and run the included Actions workflow. It uploads both debug APKs as a workflow artifact.

## Install/test order
1. Install `phone-debug.apk` on the Android phone.
2. Install `wear-debug.apk` on the Galaxy Watch using a Wear OS APK installer or ADB.
3. Open each app and grant **Notification access** in system settings.
4. Start a timer on one device and inspect the captured local/remote state in the app.
5. Only after both listeners see the correct Samsung timer actions, test remote pause/resume/cancel.

## Privacy
Notification access is powerful. This prototype filters immediately to the Samsung Clock and Samsung Watch Timer package names and does not upload data to a server. Wear Data Layer messages are exchanged with connected Wear OS devices. Review the code before granting access.

## License note
The project is an independent prototype. It is not affiliated with Samsung or Google. The previously discussed Watch Timer Bridge repository is a separate MIT-licensed project and is not copied into this initial skeleton.
