# Entwicklung und Release

## Voraussetzungen

| Werkzeug | Version |
|---|---|
| JDK | 17 (Temurin empfohlen) |
| Android SDK | Plattform 35, Build-Tools 35.0.0 |
| Gradle | über den Wrapper (`./gradlew`, Gradle 8.9) |
| Android Gradle Plugin / Kotlin | 8.7.3 / 2.0.21 (`build.gradle.kts`) |

Android Studio (Ladybug oder neuer) kann das Projekt direkt öffnen. Ohne Android Studio den
SDK-Pfad in `local.properties` setzen (`sdk.dir=/pfad/zum/sdk`); die Datei wird nicht eingecheckt.

Die Build-Tools-Version ist in allen Modulen auf `35.0.0` festgelegt (`buildToolsVersion`),
damit lokale Umgebung, CI und Release dieselben Werkzeuge verwenden und das Android Gradle
Plugin keine zusätzliche Version nachlädt.

## Projektstruktur

```
├── common/                 gemeinsame Android-Library (de.timersync.common)
├── phone/                  Smartphone-App (de.timersync.phone)
├── wear/                   Watch-App (de.timersync.wear)
├── docs/                   Dokumentation
├── .github/workflows/      verify.yml (CI), build.yml (Release)
├── gradle.properties       u. a. App-Version beider Apps
├── .release-request.json   löst ein Release aus (siehe unten)
└── CHANGELOG.md
```

Details zu den Klassen: [ARCHITEKTUR.md](ARCHITEKTUR.md).

## Bauen und testen

```bash
./gradlew testDebugUnitTest            # alle JVM-Unit-Tests
./gradlew :phone:assembleDebug         # Debug-APK Handy
./gradlew :wear:assembleDebug          # Debug-APK Watch
./gradlew assembleRelease              # Release-APKs (siehe Signierung)
```

Debug-Builds werden mit dem Standard-Debug-Schlüssel signiert. Sie lassen sich **nicht** über
eine aus einem Release installierte App installieren (andere Signatur) und verbinden sich auch
nicht mit einer Release-App auf dem anderen Gerät. Zum Testen beide Geräte mit Debug-Builds
bespielen.

Installation per ADB:

```bash
adb -s <handy> install -r phone/build/outputs/apk/debug/phone-debug.apk
adb -s <watch> install -r wear/build/outputs/apk/debug/wear-debug.apk
```

### Tests

Getestet wird die Android-unabhängige Logik mit JUnit 4 auf der JVM:

| Testklasse | Modul | Inhalt |
|---|---|---|
| `TimerStateLogicTest` | common | Restzeit aus Chronometer und Samsung-Text, Laufstatus aus Aktionen, eingefrorener Countdown, Befehlszuordnung, Formatierung |
| `AppVersionTest` | common | Versionsvergleich für den Updater |
| `DownloadProgressTest` | common | Prozentwert und Text der Download-Anzeige |
| `DiagnosticReportTest` | phone | Zeitabgleich, Verdichtung und Format des kompakten Berichts |
| `TimerAccessibilityParserTest` | wear | Countdown-Texte, Ziffern-Views, Laufstatus, Zustandsschlüssel der Diagnose |

Nicht automatisch getestet sind Notification Listener, Accessibility-Klicks, Data-Layer-Transport
und Oberflächen; dafür gibt es den [Hardware-Testplan](HARDWARETEST.md).

Neue Logik möglichst als reine Kotlin-Funktion (ohne Android-Klassen) schreiben und dort testen.
`org.json` steht in den Phone-Tests über die Testabhängigkeit `org.json:json` zur Verfügung.

## Konventionen

- Kotlin-Code, Kommentare und Bezeichner auf Englisch; Texte der Oberfläche, Diagnosemeldungen
  und Dokumentation auf Deutsch.
- Formatierung gemäß `.editorconfig` (4 Leerzeichen, `kotlin.code.style=official`).
- Gemeinsam genutzter Code gehört nach `:common`, nicht in beide Apps kopiert.
- Namen, die beide Apps kennen müssen (Pfade, Pakete, Preferences), nur über `SyncProtocol`.
- Änderungen am Nachrichtenformat in [PROTOKOLL.md](PROTOKOLL.md) und im CHANGELOG festhalten.
- Diagnoseereignisse nur bei Zustandsänderungen schreiben, nie pro Tick oder pro erfolgreicher
  Übertragung (siehe [DIAGNOSE.md](DIAGNOSE.md#speicher-und-grenzen)).

## Continuous Integration

`.github/workflows/verify.yml` läuft bei jedem Push und Pull Request, der Code oder
Build-Dateien ändert, und lässt sich manuell starten:

1. Gradle-Wrapper validieren (`gradle/actions/setup-gradle`)
2. `./gradlew testDebugUnitTest`
3. `./gradlew assembleRelease` (unsigniert; enthält Androids fatale Lint-Prüfungen)

Die Verifikation braucht keine Secrets. Bei Fehlern werden die Testberichte als Artefakt
hochgeladen.

## Versionierung

Die Version beider Apps steht **nur** in `gradle.properties`:

```properties
timersync.versionCode=13
timersync.versionName=0.1.12
```

- `versionCode` bei jedem Release um 1 erhöhen; der Updater installiert nur höhere Codes.
- `versionName` nach [Semantic Versioning](https://semver.org/lang/de/).
- Phone und Watch werden immer gemeinsam mit derselben Version veröffentlicht.

## Signierung

Release-Builds werden nur signiert, wenn `signing/release.jks` existiert; die Passwörter kommen
aus Umgebungsvariablen:

| Variable | Inhalt |
|---|---|
| `SIGNING_STORE_PASSWORD` | Keystore-Passwort |
| `SIGNING_KEY_ALIAS` | Schlüsselalias |
| `SIGNING_KEY_PASSWORD` | Schlüsselpasswort |

`signing/` ist in `.gitignore` und darf nie eingecheckt werden. Im Release-Workflow wird der
Keystore aus dem Secret `SIGNING_KEY_BASE64` wiederhergestellt; die drei Passwörter sind
gleichnamige Repository-Secrets.

**Der Schlüssel darf sich nie ändern.** Android installiert Updates nur mit derselben Signatur,
und die Data Layer verbindet nur gleich signierte Apps. Ein verlorener Schlüssel bedeutet:
Nutzer müssen beide Apps deinstallieren und neu installieren.

## Release

Ein Release entsteht, wenn auf `main` eine Änderung an `.release-request.json` landet.

1. `timersync.versionCode` und `timersync.versionName` in `gradle.properties` erhöhen.
2. Im `CHANGELOG.md` den Abschnitt `## [Unveröffentlicht]` in `## [x.y.z]` umbenennen und einen
   neuen leeren `## [Unveröffentlicht]`-Abschnitt anlegen. Dieser Abschnitt wird zur Release-Notiz.
3. Versionsangabe im README aktualisieren.
4. `.release-request.json` setzen:
   ```json
   {
     "enabled": true,
     "version": "x.y.z",
     "prerelease": false,
     "request_id": "release-<datum>-vx.y.z"
   }
   ```
5. Pull Request nach `main`; die Verifikation muss grün sein.
6. Nach dem Merge baut `.github/workflows/build.yml`:
   - prüft, dass `version` zu `timersync.versionName` passt und das Tag `vx.y.z` noch nicht
     existiert (sonst wird ohne Fehler übersprungen),
   - führt die Unit-Tests aus,
   - baut signierte Release-APKs und prüft die Signatur mit `apksigner`,
   - veröffentlicht `phone-x.y.z.apk` und `watch-x.y.z.apk` als Release `vx.y.z`.
7. Release-Seite prüfen und beide Apps über „Nach Updates suchen“ aktualisieren.

Mit `"prerelease": true` entsteht eine Vorabversion. Der Updater berücksichtigt auch
Vorabversionen, weil er einfach das neueste Release mit passender APK nimmt.

## Bekannte Baustellen

- Die Watch-Oberfläche nutzt Compose for Wear OS (Material 3, `TransformingLazyColumn`), die
  Handy-Oberfläche ist noch aus Plattform-Views im Code aufgebaut (Bausteine in `PhoneUi`).
- Das Watch-Release läuft durch R8 (`isMinifyEnabled`, `isShrinkResources`) mit `-dontobfuscate`
  (`wear/proguard-rules.pro`), damit Diagnoseberichte lesbare Klassennamen behalten. Neue
  Reflection auf eigene Klassen braucht dort eine `-keep`-Regel.
- Einige SharedPreferences-Schlüssel sind noch als Strings in den Klassen verteilt (Übersicht in
  [ARCHITEKTUR.md](ARCHITEKTUR.md#5-gespeicherte-daten)).
- Das Nachrichtenprotokoll ist nicht versioniert.
- Für das Projekt ist noch keine Lizenz festgelegt.
