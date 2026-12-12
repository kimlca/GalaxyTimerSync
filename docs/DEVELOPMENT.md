# Development and release

## Requirements

| Tool | Version |
|---|---|
| JDK | 17 (Temurin recommended) |
| Android SDK | Platform 35, build tools 35.0.0 |
| Gradle | through the wrapper (`./gradlew`, Gradle 8.9) |
| Android Gradle Plugin / Kotlin | 8.7.3 / 2.0.21 (`build.gradle.kts`) |

Android Studio (Ladybug or newer) can open the project directly. Without Android Studio, set the
SDK path in `local.properties` (`sdk.dir=/path/to/sdk`); the file is not checked in.

The build tools version is fixed to `35.0.0` in all modules (`buildToolsVersion`), so the local
environment, CI and release use the same tools and the Android Gradle Plugin does not download
another version.

## Project structure

```
├── common/                 shared Android library (de.timersync.common)
├── phone/                  phone app (de.timersync.phone)
├── wear/                   watch app (de.timersync.wear)
├── docs/                   documentation
├── .github/workflows/      verify.yml (CI), build.yml (release)
├── gradle.properties       among others the app version of both apps
├── .release-request.json   triggers a release (see below)
├── CHANGELOG.md
└── LICENSE                 GNU GPL v3.0
```

Details on the classes: [ARCHITECTURE.md](ARCHITECTURE.md).

## Build and test

```bash
./gradlew testDebugUnitTest            # all JVM unit tests
./gradlew :phone:assembleDebug         # debug APK phone
./gradlew :wear:assembleDebug          # debug APK watch
./gradlew assembleRelease              # release APKs (see Signing)
```

Debug builds are signed with the standard debug key. They **cannot** be installed over an app
installed from a release (different signature), and they do not connect to a release app on the
other device. For testing, put debug builds on both devices.

Installation over ADB:

```bash
adb -s <phone> install -r phone/build/outputs/apk/debug/phone-debug.apk
adb -s <watch> install -r wear/build/outputs/apk/debug/wear-debug.apk
```

### Tests

The Android-independent logic is tested with JUnit 4 on the JVM:

| Test class | Module | Contents |
|---|---|---|
| `TimerStateLogicTest` | common | Remaining time from chronometer and Samsung text, running state from actions, frozen countdown, command mapping, formatting |
| `PhoneRemainingTrackerTest` | common | Remaining time of phone timers across start, pause, resume and added time |
| `TimerMirrorTest` | common | Mirror decision (running, paused, gone), when posting again is worth it, natural end and repeats |
| `ClockScreenParserTest` | common | Reading the timer screen of the Samsung Clock app |
| `TimerCommandSenderTest` | common | Feedback texts for command results, in German and English |
| `AppVersionTest` | common | Version comparison for the updater |
| `DownloadProgressTest` | common | Percentage and text of the download display, in German and English |
| `DiagnosticReportTest` | phone | Clock alignment, condensing and format of the compact report |
| `AdbProtocolTest`, `Spake2Test`, `WatchSetupCommandsTest` | phone | ADB pairing and protocol against a simulated watch, SPAKE2 against BoringSSL's tables, setup commands |
| `TimerAccessibilityParserTest` | wear | Countdown texts, digit views, running state, state key of the diagnostics |

Notification listeners, accessibility clicks, Data Layer transport and screens are not tested
automatically; for those there is the [hardware test plan](HARDWARE_TEST.md).

Write new logic as a plain Kotlin function (without Android classes) where possible and test it
there. `org.json` is available in the phone tests through the test dependency `org.json:json`.
UI texts depend on the language: tests that check them set `Lang.forceGerman` and reset it in
`@After`.

## Conventions

- Kotlin code, comments, identifiers and documentation in English. UI texts in English and
  German as `t(de, en)` (see [ARCHITECTURE.md](ARCHITECTURE.md#ui-language)); diagnostic
  messages stay German.
- Formatting according to `.editorconfig` (4 spaces, `kotlin.code.style=official`).
- Shared code belongs in `:common`, not copied into both apps.
- Names both apps need to know (paths, packages, preferences) only through `SyncProtocol`.
- Record changes to the message format in [PROTOCOL.md](PROTOCOL.md) and in the CHANGELOG.
- Write diagnostic events only on state changes, never per tick or per successful transfer (see
  [DIAGNOSTICS.md](DIAGNOSTICS.md#storage-and-limits)).

## Continuous integration

`.github/workflows/verify.yml` runs on every push and pull request that changes code or build
files, and can be started manually:

1. Validate the Gradle wrapper (`gradle/actions/setup-gradle`)
2. `./gradlew testDebugUnitTest`
3. `./gradlew assembleRelease` (unsigned; includes Android's fatal lint checks)

The verification needs no secrets. On failure, the test reports are uploaded as an artifact.

## Versioning

The version of both apps is **only** in `gradle.properties`:

```properties
timersync.versionCode=28
timersync.versionName=1.1.10
```

- Increase `versionCode` by 1 for every release; the updater only installs higher codes.
- `versionName` follows [Semantic Versioning](https://semver.org/).
- Phone and watch are always released together with the same version.

## Signing

Release builds are only signed if `signing/release.jks` exists; the passwords come from
environment variables:

| Variable | Contents |
|---|---|
| `SIGNING_STORE_PASSWORD` | Keystore password |
| `SIGNING_KEY_ALIAS` | Key alias |
| `SIGNING_KEY_PASSWORD` | Key password |

`signing/` is in `.gitignore` and must never be checked in. In the release workflow the keystore
is restored from the secret `SIGNING_KEY_BASE64`; the three passwords are repository secrets of
the same names.

**The key must never change.** Android installs updates only with the same signature, and the
Data Layer only connects apps signed the same way. A lost key means: users have to uninstall and
reinstall both apps.

## Release

A release is created when a change to `.release-request.json` lands on `main`.

1. Increase `timersync.versionCode` and `timersync.versionName` in `gradle.properties`.
2. In `CHANGELOG.md` rename the section `## [Unreleased]` to `## [x.y.z]` and add a new empty
   `## [Unreleased]` section. This section becomes the release note.
3. Update the version in the README and the watch APK name in [SETUP.md](SETUP.md).
4. Set `.release-request.json`:
   ```json
   {
     "enabled": true,
     "version": "x.y.z",
     "prerelease": false,
     "request_id": "release-<date>-vx.y.z"
   }
   ```
5. Pull request to `main`; the verification must be green.
6. After the merge, `.github/workflows/build.yml`:
   - checks that `version` matches `timersync.versionName` and that the tag `vx.y.z` does not
     exist yet (otherwise it skips without an error),
   - runs the unit tests,
   - builds signed release APKs and checks the signature with `apksigner`,
   - publishes `phone-x.y.z.apk` and `watch-x.y.z.apk` as release `vx.y.z`.
7. Check the release page and update both apps through "Check for updates".

With `"prerelease": true` a pre-release is created. The updater also takes pre-releases, because
it simply uses the newest release with a matching APK.

## Known gaps

- The watch UI uses Compose for Wear OS (Material 3, `TransformingLazyColumn`); the phone UI is
  still built from platform views in code (building blocks in `PhoneUi`).
- The watch release goes through R8 (`isMinifyEnabled`, `isShrinkResources`) with
  `-dontobfuscate` (`wear/proguard-rules.pro`), so diagnostic reports keep readable class names.
  New reflection on our own classes needs a `-keep` rule there.
- Some SharedPreferences keys are still spread as strings across the classes (overview in
  [ARCHITECTURE.md](ARCHITECTURE.md#5-stored-data)).
- The message protocol is not versioned.
- Diagnostic log entries and the diagnostic report are German only.
