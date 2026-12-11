# Architektur

Dieses Dokument beschreibt den Aufbau von Galaxy Timer Sync: Module, Komponenten,
Datenflüsse und die Gründe für zentrale Entscheidungen. Das Nachrichtenformat steht in
[PROTOKOLL.md](PROTOKOLL.md), die Diagnose in [DIAGNOSE.md](DIAGNOSE.md).

## 1. Grundidee und Abgrenzung

Galaxy Timer Sync ersetzt keine Timer-App. Die Wahrheit über einen Timer liegt immer bei der
originalen Samsung-App des jeweiligen Geräts:

| Gerät | Samsung-App | Paket |
|---|---|---|
| Smartphone | Samsung Clock | `com.sec.android.app.clockpackage` |
| Galaxy Watch | Samsung Timer | `com.samsung.android.watch.timer` |

Galaxy Timer Sync **liest** diesen Zustand, **überträgt** ihn zum anderen Gerät und **löst**
auf ausdrücklichen Befehl Bedienelemente aus, die Samsung selbst anbietet. Es gibt keine
eigene Timerlogik und keine Annahmen über undokumentierte Start-APIs. Deshalb kann ein Timer
auf dem anderen Gerät auch nicht erstellt oder gestartet werden.

## 2. Module

```
GalaxyTimerSync/
├── common/   Android-Library: gemeinsamer Code beider Apps
├── phone/    Smartphone-App
└── wear/     Watch-App (Wear OS)
```

| Modul | Typ | Inhalt |
|---|---|---|
| `:common` | Android-Library | Protokollkonstanten, Diagnosespeicher, Updater, Timerlogik, Berechtigungsprüfungen |
| `:phone` | Android-App | Samsung-Clock-Listener, Handy-Oberfläche, Diagnosesteuerung und -bericht |
| `:wear` | Android-App (Wear OS) | Samsung-Timer-Listener, Accessibility-Dienst, Watch-Oberfläche, Watch-Diagnosebericht |

### `:common` (`de.timersync.common`)

| Klasse | Aufgabe |
|---|---|
| `SyncProtocol` | Alle Namen, die beide Apps teilen: Data-Layer-Pfade, Samsung-Pakete, Preferences-Datei, Capability, Releases-URL |
| `TimerStateLogic` | Android-unabhängige Timerlogik: Laufstatus aus Aktionsbeschriftungen, Restzeit aus Chronometer bzw. Samsung-Text, eingefrorener Countdown bei Pause, Befehlszuordnung, Formatierung |
| `DiagnosticLog` | SQLite-Ereignisspeicher mit Rollpuffer und Diagnosesitzungen |
| `ReleaseUpdater`, `UpdateInstallReceiver` | Manuelle Updateprüfung über GitHub Releases, Download mit Fortschritt (`DownloadProgress`, `showUpdateProgress`) und Installation über `PackageInstaller` |
| `WifiNetwork` | Fordert für den Update-Download auf der Watch WLAN an, statt über den Bluetooth-Proxy des Handys zu laden |
| `AppVersion` | Numerischer Versionsvergleich (`0.1.10` > `0.1.9`) |
| `SystemSettings` | Prüft, ob Benachrichtigungszugriff bzw. Accessibility-Dienst aktiv sind |
| `TimerMirror` | Android-unabhängig: entscheidet aus einem empfangenen Zustand, ob die Spiegel-Benachrichtigung „läuft“, „pausiert“ zeigt oder verschwindet, und ob sich ein erneutes Posten lohnt |
| `TimerCommandSender`, `TimerCommandReceiver` | Gemeinsamer Sendeweg für Pause/Fortsetzen/Abbrechen aus App-Schaltflächen und Benachrichtigungsaktionen |

### `:phone` (`de.timersync.phone`)

| Klasse | Aufgabe |
|---|---|
| `TimerNotificationListener` | Liest Samsung-Clock-Benachrichtigungen, leitet Restzeit und Laufstatus ab, sendet den Zustand an die Watch. Registriert außerdem den `MessageClient`-Listener für alle `/timer/...`-Nachrichten und führt Befehle der Watch aus. |
| `WearableConnectionListenerService` | Empfängt Startbestätigung und Abschlussbericht der Watch-Diagnose (auch bei geschlossener App) und wiederholt offene Diagnosebefehle nach einer Wiederverbindung. |
| `MainActivity` | Startseite wie die Samsung-Timer-App: Watch-Timer mit Name, großer Restzeit, Endzeit, Pause/Fortsetzen und Abbrechen. Ziel beim Antippen der Benachrichtigung „Uhr-Timer“. Hinweis „Einrichtung unvollständig“ nur bei fehlender Berechtigung; „Einstellungen“ ganz unten. |
| `SettingsActivity` | Einstellungen: Berechtigungen mit Prüfung, Schalter für die Spiegel-Benachrichtigung, Updates, Einstieg in die Diagnose |
| `DiagnosticsActivity` | Diagnosemenü: Statuskarten beider Timer mit allen Rohdaten, Test-Steuerung des Watch-Timers, Diagnose starten/stoppen/kopieren |
| `PhonePermissions` | Gemeinsame Berechtigungsprüfung und -abfrage von Startseite und Einstellungen |
| `PhoneUi` | Gemeinsame Farben und Bausteine (Karten, Überschriften, Schaltflächen, Insets) der Bildschirme |
| `DiagnosticReport` | Erstellt den kompakten gemeinsamen Diagnosebericht |
| `WatchTimerNotification` | Spiegel-Benachrichtigung des Watch-Timers: Countdown-Chronometer, Aktionen, Anfrage als Live Update (Now Bar), ab Android 17 `MetricStyle`, optional Samsungs Timerkarte |
| `ClockAccessibilityService` | Optionale Bedienungshilfe: liest den Timer-Bildschirm der Samsung-Uhr-App, solange diese offen ist (dann gibt es keine Samsung-Benachrichtigung), und tippt dort auf Befehl der Watch auf Pause/Fortsetzen/Abbrechen |
| `WearableConnectionListenerService` | Im Manifest angemeldet: empfängt `/timer/state` der Watch (auch bei beendetem App-Prozess) und Diagnoseberichte |
| `WatchSetupActivity` | „Uhr per WLAN einrichten“: findet die Uhr, koppelt mit dem Code (nur auf Tippen), zeigt per kurzer Testverbindung, ob die Verbindung steht, installiert die Watch-App und setzt ihre Berechtigungen per ADB |
| `adb.AdbDiscovery` | mDNS-Suche (`NsdManager`) nach `_adb-tls-pairing._tcp` und `_adb-tls-connect._tcp`, ohne die Adressen des Handys selbst |
| `adb.AdbPairing`, `adb.Spake2`, `adb.Ed25519` | Kopplung mit Code: TLS 1.3, SPAKE2 (kompatibel zu BoringSSL), AES-128-GCM |
| `adb.AdbClient`, `adb.AdbIdentity` | ADB über TLS (CNXN/STLS/OPEN/WRTE), `shell:` und `exec:cmd package install`; RSA-Schlüssel und selbstsigniertes Zertifikat des Handys |
| `adb.WatchSetupCommands` | Die ADB-Befehle der Einrichtung (Benachrichtigungszugriff, Bedienungshilfe, Akku) |

### `:wear` (`de.timersync.wear`)

| Klasse | Aufgabe |
|---|---|
| `TimerNotificationListener` | Liest Samsung-Timer-Benachrichtigungen einschließlich Samsungs privatem `customDisplayBundle`/`nowBarData` und RemoteViews. Registriert den `MessageClient`-Listener für `/timer/...` und führt Befehle des Handys aus. |
| `SamsungTimerAccessibilityService` | Beobachtet die Oberfläche der Samsung-Timer-App, liest Restzeit und Laufstatus und sendet sie live ans Handy. Klickt auf ausdrücklichen Befehl Pause/Fortsetzen/Abbrechen und öffnet dafür bei Bedarf die Samsung-Timer-App. |
| `TimerAccessibilityParser` | Android-unabhängige Auswertung der Oberfläche: Countdown-Text, Ziffern-Views, Laufstatus, Zustandsschlüssel für die Diagnose |
| `WearableConnectionListenerService` | Im Manifest angemeldet: empfängt `/timer/state` des Handys (auch bei beendetem App-Prozess). Diagnosesitzung auf der Watch: Start bestätigen, Abschlussbericht bauen, senden und bis zur Bestätigung wiederholen |
| `MainActivity` | Oberfläche in Compose for Wear OS (Material 3) für runde Displays. Startseite wie die Samsung-Timer-App: Handy-Timer mit großer Restzeit, Pause/Fortsetzen, Abbrechen; Ziel beim Antippen der Benachrichtigung bzw. des Now-Bar-Eintrags. Darunter „Einstellungen“ (Berechtigungen mit ADB-Hilfe, Schalter „Handy-Timer anzeigen“, Updates) und von dort „Diagnose“ (Test-Steuerung, Samsung-Timer öffnen, Zustandsdetails). |
| `PhoneTimerNotification` | Spiegel-Benachrichtigung des Handy-Timers mit Wear-OS-Ongoing-Activity (Zifferblatt, One UI Watch Now Bar) |

## 3. Datenflüsse

### 3.1 Timerzustand

```mermaid
sequenceDiagram
    participant S as Samsung-App
    participant L as Notification Listener
    participant P as SharedPreferences
    participant O as anderes Gerät
    S->>L: Benachrichtigung gepostet/aktualisiert
    L->>L: Restzeit, Laufstatus, Aktionen ableiten
    L->>P: local_state (vollständig)
    L->>O: /timer/state (gekürzt)
    O->>O: remote_state speichern, Anzeige aktualisieren
```

**Smartphone.** Samsungs Zusatztext `android.ongoingActivityNoti.secondaryInfo`
(z. B. `21 min, 10 s / 16:22`) nennt die **eingestellte Dauer** und die Endzeit auf die Minute,
nicht die Restzeit. `PhoneRemainingTracker` ermittelt die Restzeit deshalb in dieser Reihenfolge:
aus einem Countdown-Chronometer (Standard-Chronometer der Benachrichtigung oder `Chronometer` in
Samsungs RemoteViews), sonst aus dem Verlauf des Timers (Start mit voller Dauer; Pause:
Endzeit minus Zeitpunkt der Pause; Fortsetzen: Zeitpunkt plus gemerkte Restzeit; Zeitpunkt ist
jeweils `StatusBarNotification.postTime`). Läuft der Timer, wird das Ergebnis mit der Endzeit
im Text verglichen; passt es nicht in diese Minute, gilt die Endzeit plus 30 s. Den Laufstatus leitet
die App aus den angebotenen Aktionen ab: Pause vorhanden bedeutet „läuft“, Fortsetzen vorhanden
bedeutet „pausiert“. Samsung Clock veröffentlicht weitere Benachrichtigungen ohne Timerzustand
(Gruppenzusammenfassung, Wecker, klingelnder Timer). Als Timer zählt nur eine Benachrichtigung,
die Pause/Fortsetzen anbietet, einen Countdown-Chronometer hat oder eine lesbare Restzeit zeigt
(`TimerStateLogic.carriesTimerState`). Ist keine solche mehr aktiv, meldet das Handy sofort
„kein Timer“, auch wenn Samsung andere Benachrichtigungen stehen lässt. Bis 0.1.11 hielt eine
übrig gebliebene Zusammenfassung die Spiegelung auf der Watch am Laufen.

**Watch.** Die Benachrichtigung enthält in `customDisplayBundle/nowBarData` unter anderem
`cardChronometerIsRunning` und einen RemoteViews-Chronometer, dessen Basis eine
`elapsedRealtime`-Zeit ist. Zuverlässiger ist die Accessibility-Beobachtung der geöffneten
Samsung-Timer-App: Sie liest den Countdown (`running_timer_layout` oder einzelne Ziffern-Views)
und den Laufstatus (`pause_btn` vs. `resume_btn`). Ein höchstens 5 Sekunden alter
Accessibility-Zustand hat Vorrang vor den Benachrichtigungsdaten.

**Anzeige.** Beide Apps zählen eine laufende Restzeit lokal weiter
(`remainingAtCaptureMs − (jetzt − capturedAtEpochMs)`) und frieren sie bei „pausiert“ ein.

### 3.2 Fernsteuerung

```mermaid
sequenceDiagram
    participant A as Gerät A (Befehl)
    participant B as Gerät B (Samsung-Timer)
    A->>B: /timer/command "pause"
    B->>B: passende Notification-Aktion senden<br/>(Watch: sonst Accessibility-Klick)
    B-->>A: /timer/command/result (z. B. pending_intent_sent)
    B->>B: 4–5 s auf Zustandswechsel warten
    B-->>A: /timer/command/state (state_changed / no_state_change_observed)
```

Reihenfolge auf der Watch:

1. Aktuelle Notification-Aktion oder erkannter RemoteViews-PendingIntent mit passender
   Beschriftung bzw. Ressourcen-ID. Unbekannte PendingIntents werden nie ausgelöst; Aktionen,
   die älter als 10 Minuten sind, gelten als veraltet.
2. Sonst Accessibility: In der aktiven Samsung-Timer-Oberfläche wird genau das passende,
   aktivierte Steuerelement per `ACTION_CLICK` ausgelöst (`pause_btn`, `resume_btn`/`start_btn`/
   `play_btn`, `cancel_btn` oder eindeutige Beschriftung).
3. Ist die Samsung-Timer-App nicht geöffnet, öffnet der Dienst sie über den `contentIntent` der
   Timer-Benachrichtigung (nach 900 ms ersatzweise über die Startaktivität), wartet bis etwa
   6 Sekunden auf das Fenster und klickt dann.

Auf dem Handy gibt es nur Schritt 1 (Samsung-Clock-Benachrichtigungsaktionen).

### 3.3 Diagnose

Beschrieben in [DIAGNOSE.md](DIAGNOSE.md).


### 3.4 Spiegel-Benachrichtigung

Jeder empfangene `/timer/state` des anderen Geräts geht zusätzlich an `WatchTimerNotification`
(Handy) bzw. `PhoneTimerNotification` (Watch). `TimerMirror` bewertet den Zustand:

| Ergebnis | Anzeige |
|---|---|
| läuft | Laufende Benachrichtigung mit Countdown-Chronometer (`setWhen` = Endzeit, `setChronometerCountDown`), Aktionen Abbrechen und Pause (Reihenfolge wie bei Samsung). Das System zählt selbst, die App muss nicht jede Sekunde posten. |
| pausiert | Stehende Restzeit im Text, Aktionen Fortsetzen und Abbrechen |
| beendet/entfernt | Benachrichtigung wird entfernt |
| unklar (keine Restzeit) | Anzeige bleibt unverändert |

Gesendet und neu gepostet wird nur, wenn sich Status, Name oder Endzeit um mehr als 1,5 s ändern
(`TimerMirror.needsUpdate`, auf Sender- und Empfängerseite). Ein Sicherheits-Timeout entfernt eine
laufende Spiegelung kurz nach dem erwarteten Ende, falls keine Nachricht mehr kommt.

- **Handy:** Die Benachrichtigung trägt das Android-16-Extra `android.requestPromotedOngoing`
  (gesetzt als Extra, weil gegen API 35 kompiliert wird) und beantragt damit die Darstellung als
  Live Update. Samsung zeigt Live Updates fremder Apps in der Now Bar; auf One UI ist dafür
  derzeit unter Umständen die Entwickleroption „Live-Benachrichtigungen für alle Apps“ nötig.
  `setLocalOnly(true)` verhindert, dass die Benachrichtigung zur Watch gespiegelt wird.
- **Handy, Android 17:** Zusätzlich `Notification.MetricStyle` (API 37, per Reflection, da gegen
  API 35 kompiliert wird). Kritische Metrik ist die Restzeit (`TimeDifference.forTimer` bzw.
  `forPausedTimer`), die das System groß und tickend in Benachrichtigung, Statusleisten-Chip,
  Sperrbildschirm und Now Bar zeigt; dazu „Ende“ als fester Text. Mit `MetricStyle` entfällt
  der kurze Text für den Chip, weil er sonst statt der Uhr erschiene. Schlägt die Reflection
  fehl, bleibt die Benachrichtigung wie unter Android 16.
- **Handy, Samsung-Timerkarte (experimentell, Standard aus):** Mit dem Schalter in den
  Einstellungen trägt die Benachrichtigung zusätzlich Samsungs private Extras
  `android.ongoingActivityNoti.*` (`style` = 1, `primaryInfo`/`secondaryInfo`,
  `chipExpandedText`, Now-Bar-Varianten und `chronometerRemoteView`, ein RemoteViews-`Chronometer`
  aus `layout/samsung_chronometer.xml` mit Tag `timersync_clock`; dazu `chipIcon` und
  `chipBgColor` für einen einfarbigen Statusleisten-Chip, `nowbarIcon` für die weiße Sanduhr statt
  des bunten App-Symbols und `actionType` = 0 / `actionPrimarySet` = 1 für Symbol-Knöpfe in der
  Now Bar; im Manifest `com.samsung.android.support.ongoing_activity`). Die Schlüssel stammen aus
  zurückentwickelten Samsung-Apps (Uhr, Health), nicht aus einer Samsung-Dokumentation. Sie fordern die Karte an, die
  Samsungs eigener Timer nutzt: große, laufende Restzeit. One UI wertet sie eventuell nur für
  von Samsung freigegebene Apps aus und nimmt die Benachrichtigung damit unter Umständen aus der
  Now Bar; deshalb ist es ein Schalter und nur auf Samsung-Handys sichtbar. Ein normales
  Live Update kann keine große tickende Zahl im Titel zeigen: eigene Layouts
  (`setCustomContentView`) schließen die Hervorhebung als Live Update aus.
- **Watch:** Die Benachrichtigung wird als Ongoing Activity (`androidx.wear:wear-ongoing`)
  veröffentlicht. Deren `Status.TimerPart` zählt auf der `elapsedRealtime`-Uhr; bei Pause wird
  der Zeitpunkt des Anhaltens mitgegeben.
- Die Aktionen der Benachrichtigung schicken über `TimerCommandReceiver` denselben
  `/timer/command` wie die Schaltflächen der App.
- Beide Apps haben einen Schalter „… als Benachrichtigung / anzeigen“ (Preference
  `mirror_notification_enabled`, Standard an).

**Smartphone, Samsung-Uhr-App geöffnet.** Solange die Uhr-App im Vordergrund ist, entfernt
Samsung seine Timer-Benachrichtigungen. Ist die optionale Bedienungshilfe
`ClockAccessibilityService` aktiv, wertet der Listener das Entfernen erst nach 1,5 s aus: Ist
dann die Uhr-App vorn (`rootInActiveWindow`, nur auf Anfrage), gilt der Timer als
„ausgeblendet“ und bleibt gespiegelt. Die Bedienungshilfe liest den Timer-Bildschirm
(`ClockScreenParser`: größte Zeitanzeige, Pause/Fortsetzen, gewählter Reiter, keine
Stoppuhr-Tasten) und meldet jede Änderung; bei genau einem ausgeblendeten Timer übernimmt der
Listener Restzeit und Status (`remainingSource` = `clock_app_accessibility`). 00:00 gilt als Ende,
ein leerer Timer-Reiter als Abbruch. Befehle der Watch werden dann als Tippen auf die sichtbare
Schaltfläche ausgeführt. Ob die Uhr-App noch vorn ist, prüft der Listener nur, solange ein
Timer ausgeblendet ist, alle 5 s; danach erscheinen Samsungs Benachrichtigungen wieder, und
Timer ohne neue Benachrichtigung gelten nach 3 s als beendet. Ohne Bedienungshilfe gilt das
Entfernen sofort als Ende (Verhalten bis 0.1.12).

### 3.5 Timerende und mehrere Timer

**Timerende.** Das Gerät, auf dem der Samsung-Timer läuft, erkennt das Ende selbst und sendet
`/timer/ended` (siehe [PROTOKOLL.md](PROTOKOLL.md)). Das andere Gerät rechnet das Ende nicht
nach, sondern meldet es erst, wenn diese Nachricht kommt. So passt die Meldung zum echten
Klingeln, auch nach Pause, „+1 min“ oder einem Abbruch kurz vor Schluss.

| Absender | Auslöser |
|---|---|
| Handy | Die Benachrichtigung eines zuletzt laufenden Timers verschwindet oder verliert ihren Timerzustand (Klingel-Benachrichtigung), und seine Endzeit ist jetzt |
| Watch | Die Samsung-Timer-App zeigt 00:00, oder die Timer-Benachrichtigung endet bzw. wird entfernt, und die Endzeit ist jetzt |

**Klingelnden Watch-Timer vom Handy beenden.** Die Meldung „Uhr-Timer abgelaufen“ hat die Aktion
„Beenden“ (Befehl `dismiss`). Die Watch löst eine passende Aktion von Samsungs
Klingel-Benachrichtigung aus, sonst per Bedienungshilfe die Schaltfläche des Klingel-Bildschirms.
Gelingt es, verschwindet die Meldung; sonst zeigt sie „Beenden hat nicht geklappt“. Die Watch
merkt sich nach einem Ablauf die Schlüssel von Samsungs Benachrichtigungen des klingelnden Timers;
sind alle entfernt (auf der Uhr gestoppt oder per „Beenden“), meldet sie `dismissed`, und das
Handy entfernt seine Meldung. Die Gegenrichtung ist nicht nötig: Samsungs eigene
Klingel-Benachrichtigung des Handys erscheint auf der Uhr und lässt sich dort beenden.

Der Empfänger ersetzt die Spiegelung durch die Benachrichtigung „… abgelaufen“ (eigener Kanal
mit hoher Wichtigkeit: Ton auf dem Handy, Vibration auf der Watch). Sie zählt ab dem Ende hoch
und verschwindet beim Antippen, Wegwischen oder nach 5 min. Schalter „Bei Timerende
benachrichtigen“ bzw. „Timerende melden“ (Preference `end_alert_enabled`, Standard an).
Fehlt die Nachricht (keine Verbindung), gibt es keine Meldung; die Spiegelung verschwindet
dann über ihr Sicherheits-Timeout.

**Mehrere Timer.** Samsung Clock auf dem Handy kann mehrere Timer gleichzeitig laufen lassen,
je mit eigener Benachrichtigung. Der Handy-Listener führt alle (`timers`, nach
Benachrichtigungsschlüssel) und spiegelt einen Haupttimer: den zuletzt gestarteten, solange er
existiert; sonst den laufenden mit dem frühesten Ende. Die Watch zeigt ihn mit dem Zusatz
„+N weitere Timer“; Pause/Fortsetzen/Abbrechen wirken auf ihn. Das Ende wird für **jeden** Timer
einzeln gemeldet, auch wenn er gerade nicht gespiegelt wird. Die Samsung-Timer-App der Watch
zeigt einen Timer; sollte sie mehrere Benachrichtigungen haben, gilt die zuletzt gepostete.

### 3.6 Energieverbrauch

Die Watch darf durch die App möglichst keinen Mehrverbrauch haben. Deshalb gilt:

- **Kein Polling.** Kein Dienst fragt periodisch ab; alles reagiert auf Ereignisse
  (Benachrichtigungen, Accessibility-Ereignisse, Data-Layer-Nachrichten).
- **Countdown zählt das System.** Spiegel-Benachrichtigung, Ongoing Activity und Now Bar nutzen
  Chronometer bzw. `Status.TimerPart`; die App postet nicht jede Sekunde.
- **Senden nur bei Änderung.** Handy und Watch senden `/timer/state` nur, wenn sich die Anzeige auf
  der Gegenseite ändern würde (Status, Name, Endzeit > 1,5 s). Ein laufender Timer erzeugt
  dadurch keine sekündlichen Bluetooth-Nachrichten.
- **Accessibility gedrosselt.** Solange die Samsung-Timer-App offen ist, ändert sich ihr Inhalt
  jede Sekunde. Inhaltsänderungen werden höchstens alle 0,9 s ausgewertet (Klicks und
  Fensterwechsel sofort). Der letzte Schnappschuss liegt im Speicher; in die Preferences
  (für den Diagnosebericht) wird er nur bei einer Zustandsänderung oder alle 30 s geschrieben,
  asynchron mit `apply()`.
- **Bildschirme ticken nur sichtbar.** Die Sekundenanzeige der Apps läuft nur zwischen
  `onResume` und `onPause`; Berechtigungen werden nur beim Öffnen geprüft.
- **WLAN nur für Updates.** Die Watch fordert WLAN ausschließlich während eines Update-Downloads an.
- **Leerlauf:** Ohne laufenden Timer arbeitet die App nur, wenn Android sie für eine
  Benachrichtigung aufruft (fremde Pakete werden sofort verworfen) oder eine Nachricht des
  anderen Geräts kommt. Keine Wakelocks, Alarme, Jobs oder Vordergrunddienste.

**Offener Punkt (bewusst zurückgestellt):** Bei laufendem Timer verarbeitet die Watch jede
Aktualisierung der Samsung-Timer-Benachrichtigung vollständig: RemoteViews werden nachgebaut,
Diagnosedaten per Reflection erfasst, ein großes JSON in `local_state` geschrieben. Wie oft
Samsung die Benachrichtigung aktualisiert, ist nicht gemessen; vermutlich nur bei Änderungen, da
der Chronometer selbst zählt. Falls nötig: Diagnosedaten nur bei geändertem Inhalt oder laufender
Diagnose erfassen und `local_state` nur dann schreiben; auf dem Handy die Chronometer-Suche in
Samsungs RemoteViews nur bei Start bzw. Fortsetzen. Ein Zähler „Samsung-Aktualisierungen pro
Minute“ im Diagnosebericht würde die Frage klären. Der Leerlauf ist davon nicht betroffen.

### 3.7 Uhr per WLAN einrichten (ADB)

Die Handy-App spricht selbst das ADB-Protokoll von „Debugging über WLAN“ (Android 11+), wie
`adb pair`/`adb connect` auf einem Computer. Keine fremde Bibliothek: Die Implementierung folgt
den AOSP-Quellen `packages/modules/adb` (`adb_mdns.h`, `pairing_connection`, `pairing_auth`,
`protocol.txt`) und für SPAKE2 BoringSSLs `crypto/curve25519/spake25519.cc` (Apache-2.0).
libadb-android (Apache-2.0/GPL) diente als Vergleich; ihr SPAKE2-Teil steht unter LGPL und
wird über JitPack verteilt, deshalb ist nichts davon eingebunden.

1. **Finden:** `NsdManager` sucht `_adb-tls-pairing._tcp` und `_adb-tls-connect._tcp`. Eigene
   Adressen des Handys werden verworfen (sonst fände es sein eigenes Wireless Debugging). Bei
   mehreren Geräten wählt der Nutzer aus; die gekoppelte Adresse wird gemerkt. Die Suche läuft
   nur, solange der Bildschirm sichtbar ist.
2. **Koppeln:** TLS 1.3 zum Kopplungsport, dann SPAKE2 (Rolle Alice, Namen
   `"adb pair client\0"`/`"adb pair server\0"`) mit Passwort = Code + 64 Bytes
   `SSLSockets.exportKeyingMaterial(label "adb-label\0")`. Aus dem SPAKE2-Schlüssel wird per
   HKDF-SHA256 (`"adb pairing_auth aes-128-gcm key"`) ein AES-128-GCM-Schlüssel; damit tauschen
   beide ihre PeerInfo (8192 Bytes). Unsere enthält den öffentlichen RSA-Schlüssel im
   adb-Format. Ein falscher Code lässt die Entschlüsselung scheitern.
3. **Verbinden:** TCP zum Verbindungsport, `CNXN` → Uhr antwortet `STLS` → TLS 1.3 mit dem
   Zertifikat des Handys → `CNXN` der Uhr. Ohne Kopplung lehnt adbd das Zertifikat ab.
4. **Installieren:** `exec:cmd package install -S <Größe>`, die APK in `WRTE`-Blöcken bis zur
   von der Uhr gemeldeten Größe, jeder mit `OKAY` quittiert; Antwort „Success“. Vorher fragt
   `dumpsys package` die installierte Version ab; ist sie aktuell, entfällt die Installation.
5. **Berechtigungen:** `cmd notification allow_listener`, `settings put secure
   enabled_accessibility_services` (bestehende Dienste bleiben erhalten),
   `dumpsys deviceidle whitelist +de.timersync.phone`.

Schlüssel und Zertifikat liegen in `files/adb/` der Handy-App (wie `~/.android/adbkey`).
Das Zertifikat der Uhr wird nicht geprüft: Das Vertrauen entsteht durch den Code, und adbd
entscheidet anhand unseres Schlüssels. Die Kurvenrechnung ist BigInteger-basiert und nicht
konstant in der Laufzeit; sie läuft einmal pro Kopplung mit einem Einmalschlüssel.
Unit-Tests prüfen die Punkte M und N und Vielfache davon gegen BoringSSLs
Vorberechnungstabellen, Kopplung und ADB-Ablauf gegen eine simulierte Uhr. Gegen eine echte
Uhr ist der Ablauf noch nicht getestet.

## 4. Lebenszyklus und Threads

- **Notification Listener** laufen, solange der Benachrichtigungszugriff erteilt ist; Android
  bindet sie selbstständig. Trennt Android die Bindung (Update, Absturz, Akkuverwaltung des
  Herstellers), fordert `BackgroundHealth` sofort `requestRebind` an, und erneut bei jedem
  späteren Ereignis: Nachricht oder Verbindungsänderung im `WearableListenerService`, Öffnen der
  App (höchstens einmal pro Minute, kein Polling). In einem gerade gestarteten Prozess wird 10 s
  gewartet, weil Android den Listener dann meist ohnehin gerade bindet. Diagnose, Startseite
  und Einstellungen zeigen „erteilt, aber nicht verbunden“. Sie registrieren in `onCreate` einen `MessageClient`-Listener für die
  Befehlspfade (`/timer/command...`). Ohne Benachrichtigungszugriff werden daher auch keine Befehle empfangen.
- **WearableListenerService** werden von Google Play Services nur für die im Manifest
  gefilterten Pfade gestartet (`/timer/state`, Diagnose und Capability-Änderungen), auch bei
  beendetem App-Prozess. Deshalb läuft `/timer/state` über diesen Dienst und nicht über den
  `MessageClient`-Listener des Notification Listeners: Dieser lebt nur im laufenden Prozess,
  und der Spiegel erschiene sonst erst nach dem Öffnen der App.
- `MessageClient`-Callbacks laufen auf dem Main-Thread. Der Accessibility-Klick wird auf dem
  Main-Thread des Dienstes ausgeführt; aus anderen Threads wird er dorthin übergeben.
- `DiagnosticLog` ist synchronisiert und schreibt in eine SQLite-Datenbank pro App.
- `ReleaseUpdater` arbeitet auf einem eigenen Thread und meldet Status und Download-Fortschritt
  auf dem UI-Thread. Es läuft immer nur eine Prüfung gleichzeitig. Während des Downloads bleibt
  der Bildschirm an.
- Auf der Watch fordert der Updater vor dem Download per `ConnectivityManager.requestNetwork` ein
  WLAN-Netz an und wartet bis zu 10 s. Nur die Verbindungen des Updaters laufen darüber
  (`Network.openConnection`); der Rest der App bleibt beim Standardnetz. Ist kein WLAN
  verfügbar, lädt der Updater wie bisher über die Handyverbindung.

## 5. Gespeicherte Daten

Alle Zustände liegen in der SharedPreferences-Datei `sync`, Diagnoseereignisse in der
SQLite-Datenbank `timer_diagnostics.db`. Backups sind deaktiviert (`allowBackup=false`).

| Schlüssel | Gerät | Inhalt |
|---|---|---|
| `local_state` | beide | letzter eigener Timerzustand (JSON, vollständig) |
| `remote_state` | beide | letzter Timerzustand des anderen Geräts (JSON, gekürzt) |
| `last_watch_command_result`, `last_watch_command_state_result` | Phone | Rückmeldungen der Watch zu Handy-Befehlen |
| `last_phone_to_watch_command_send_status` | Phone | Sendestatus des letzten Handy-Befehls |
| `last_watch_to_phone_command_result`, `..._state_result` | beide | Ergebnis von Watch→Handy-Befehlen (auf dem Handy: ausgeführt; auf der Watch: empfangen) |
| `last_watch_to_phone_command_send_status` | Watch | Sendestatus des letzten Watch-Befehls |
| `last_phone_command_result`, `last_phone_command_state_result` | Watch | Ergebnis von Handy-Befehlen auf der Watch |
| `accessibility_last_snapshot`, `accessibility_last_snapshot_at` | Watch | letzter Accessibility-Snapshot der Samsung-Timer-Oberfläche |
| `diagnostic_*`, `watch_session_report` | beide | Diagnosesitzung, Zeitabgleich, Watch-Bericht (siehe [DIAGNOSE.md](DIAGNOSE.md)) |

## 6. Designentscheidungen

| Entscheidung | Begründung |
|---|---|
| Phone- und Watch-App haben dieselbe `applicationId` (`de.timersync.phone`) | Die Wear OS Data Layer verbindet nur Apps mit gleichem Paketnamen und gleicher Signatur. Die Kotlin-Pakete (`de.timersync.phone`/`.wear`) unterscheiden sich trotzdem. |
| Beide APKs immer mit derselben Version | Das Nachrichtenprotokoll ist nicht versioniert. Die Version steht deshalb nur einmal in `gradle.properties`. |
| Benachrichtigungsaktionen vor Accessibility | Aktionen sind die von Samsung vorgesehene Schnittstelle und brauchen keine sichtbare Oberfläche. Accessibility ist nur ein Fallback für fehlende Aktionen. |
| Accessibility klickt nur eindeutig erkannte Elemente | Keine Koordinaten-Taps, keine anderen Apps (`packageNames` ist auf Samsung Timer beschränkt), nur auf ausdrücklichen Befehl. |
| Befehl und Bestätigung getrennt | Ein gesendeter PendingIntent oder ein angenommener Klick beweist noch keine Timeränderung. |
| Diagnose protokolliert Zustandsänderungen, keine Ticks | Die Puffer sind bewusst klein (100/150 Ereignisse); sekündliche Ereignisse würden die relevanten verdrängen. |
| Updater statt Play Store | Das Projekt wird nicht über einen Store verteilt. Die Installation bleibt eine vom Nutzer bestätigte Android-Installation. |
| ADB-Einrichtung selbst implementiert statt libadb-android | Keine JitPack-Abhängigkeit, kein LGPL-Code, keine nativen Bibliotheken; die Handy-APK wächst nur um rund 35 KB. Gebraucht werden nur Kopplung, Verbindung, `shell:` und Installation. |
| Handy mit Plattform-Views, Watch mit Compose for Wear OS | Das Handy kommt ohne AndroidX aus. Auf der Watch löst nur Compose for Wear OS (Material 3) das Abschneiden am runden Rand sauber; R8 hält die APK trotzdem bei rund 2,8 MB. |

## 7. Bekannte technische Risiken

- **Private Samsung-Strukturen:** `customDisplayBundle`, `nowBarData`, `secondaryInfo`,
  RemoteViews-Felder (per Reflection) und Ressourcen-IDs der Timer-Oberfläche sind nicht
  dokumentiert und können sich mit jedem Firmware-Update ändern.
- **Beschriftungen:** Die Zuordnung von Aktionen zu Befehlen basiert auf deutschen und
  englischen Beschriftungen (`Pause`, `Fortsetzen`/`Weiter`/`Resume`, `Abbrechen`/`Cancel`/
  `Stop`). Andere Sprachen werden nicht erkannt.
- **ADB-Einrichtung:** Hängt von „Debugging über WLAN“ der Uhr und mDNS im WLAN ab. Manche
  Router und Gastnetze blockieren mDNS zwischen Geräten; dann bleibt der Weg über den Computer.
  Ab Android 17 könnte eine neuere `targetSdk` eine Berechtigung für das lokale Netzwerk
  verlangen (derzeit `targetSdk` 35).
- **Verbindung:** Nachrichten werden nicht zwischengespeichert. Ist das andere Gerät nicht
  erreichbar, geht ein Zustand oder Befehl verloren; der Nutzer sieht den Sendestatus.
