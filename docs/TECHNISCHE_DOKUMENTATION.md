# Galaxy Timer Sync – technische Dokumentation

Stand dieser Dokumentation: 10.12.2026  
Dokumentierter Quellstand: Branch `claude/practical-bell-vqvpjd` (Pausenstatus/Restzeit auf dem Handy, ruhigere Diagnose; noch nicht auf Gerätehardware getestet)  
App-Version im Quellstand: `0.1.10`, VersionCode `11`

## 1. Zweck und Projektstatus

Galaxy Timer Sync ist eine experimentelle Android-/Wear-OS-Brücke zwischen den originalen Samsung-Timer-Benachrichtigungen auf Smartphone und Galaxy Watch. Die Samsung-Uhr-App und die Samsung-Clock-App bleiben installiert und werden nicht ersetzt.

Das Projekt liest Timer-Zustände aus den Benachrichtigungen der Samsung-Pakete und überträgt kompakte Zustandsdaten zwischen den gekoppelten Geräten. Zusätzlich kann ein Gerät versuchen, eine passende, aktuell verfügbare Samsung-Benachrichtigungsaktion auf dem jeweils anderen Gerät auszulösen.

**Wichtige Abgrenzung:** Das Projekt ist noch kein vollständig validierter Timer-Synchronisierer. Insbesondere das zuverlässige Pausieren/Fortsetzen/Abbrechen in beide Richtungen muss auf den konkreten Samsung-Versionen getestet werden. Das Erstellen oder Starten eines Timers auf dem jeweils anderen Gerät ist nicht implementiert. Es wird keine undokumentierte Samsung-Start-API vorausgesetzt.

## 2. Module und Paketstruktur

| Modul | Anwendung | Aufgabe |
|---|---|---|
| `phone` | Smartphone | Samsung-Clock-Benachrichtigungen lesen, Timer-Zustand anzeigen, Befehle an die Watch senden, gemeinsame Diagnose zusammenstellen, Updates prüfen |
| `wear` | Galaxy Watch | Samsung-Watch-Timer-Benachrichtigungen lesen, Timer-Zustand anzeigen, Befehle ans Handy senden, Accessibility-Oberfläche beobachten, Watch-Diagnose liefern |

Wichtige Quellcodedateien:

### Smartphone

- `phone/.../MainActivity.kt`: Oberfläche, Statuskarten, Timer-Steuerung, Diagnoseaufzeichnung und Kopieren des gemeinsamen Berichts.
- `phone/.../TimerNotificationListener.kt`: Notification Listener für Samsung Clock; liest Benachrichtigungstexte, Aktionen und Chronometerdaten.
- `phone/.../WearableConnectionListenerService.kt`: Empfang des Watch-Berichts und des Startstatus (Zeitabgleich), Wiederholung offener Steuerbefehle.
- `phone/.../DiagnosticLog.kt`: SQLite-basierter Ereignisspeicher.
- `phone/.../ReleaseUpdater.kt`: manuelle Prüfung und Installation neuer GitHub-Release-APKs.
- `phone/.../TimerStateLogic.kt`: Android-unabhängige Timerlogik (Laufstatus aus Aktionen, Restzeit aus Chronometer bzw. Samsung-Text, eingefrorener Countdown bei Pause, Befehlszuordnung); per JVM-Unit-Tests abgedeckt.

### Watch

- `wear/.../MainActivity.kt`: Watch-Oberfläche, Verbindung, Timer-Steuerung, Updateprüfung und Accessibility-Status.
- `wear/.../TimerNotificationListener.kt`: Notification Listener für den Samsung-Watch-Timer; liest unter anderem Samsungs `customDisplayBundle`, Chronometer- und RemoteViews-Informationen.
- `wear/.../SamsungTimerAccessibilityService.kt`: beobachtet den Accessibility-Baum der originalen Samsung-Timer-Oberfläche und übermittelt lesbare Zustandsdaten.
- `wear/.../TimerAccessibilityParser.kt`: wandelt deutsche/englische Countdown-Texte und einzelne Ziffern-Views in Millisekunden um, leitet den Laufstatus aus Pause-/Resume-Steuerelementen ab und bildet den Zustandsschlüssel für die gedrosselte Diagnose.
- `wear/.../TimerStateLogic.kt`: Android-unabhängige Anzeige-/Befehlslogik der Watch (eingefrorener Countdown bei Pause, Befehlszuordnung).
- `wear/.../WearableConnectionListenerService.kt`: Diagnosebefehle, kompakter Watch-Abschlussbericht, Einzelübertragung und Empfangsbestätigung.
- `wear/.../DiagnosticLog.kt`: SQLite-basierter Ereignisspeicher auf der Watch.
- `wear/.../ReleaseUpdater.kt`: manuelle Release-Prüfung und Installation der Watch-APK.

## 3. Timer-Datenfluss

### 3.1 Erkennung

Die Listener filtern auf die Samsung-Pakete:

- Smartphone: `com.sec.android.app.clockpackage`
- Watch: `com.samsung.android.watch.timer`

Bei einer passenden Benachrichtigung werden – soweit Samsung sie bereitstellt – Titel, Text, sekundäre Informationen, Benachrichtigungs-ID/-Key, Zeitstempel, Aktionen, Chronometerstatus und weitere technische Extras erfasst.

Die Watch liest zusätzlich Samsungs private `customDisplayBundle/nowBarData`-Daten, unter anderem:

- `cardContents` für den angezeigten Timertext,
- `cardChronometerIsRunning` für den Laufstatus,
- `cardChronometerRemoteView` und `expandChronometerRemoteView`,
- die Chronometer-Basiszeit und mögliche RemoteViews-Aktionskandidaten.

Die Restzeit aus einem laufenden RemoteViews-Chronometer wird aus der Basiszeit und `SystemClock.elapsedRealtime()` berechnet (die Basis eines `Chronometer`-Views ist eine elapsedRealtime-Zeit). Die Accessibility-Beobachtung ist ein unabhängiger zusätzlicher Pfad, wenn die Timer-Oberfläche auf der Watch entsprechende UI-Ereignisse liefert.

Auf dem Smartphone gilt:

- Restzeit: Bei einem Countdown-Chronometer der Benachrichtigung ist `Notification.when` das Ziel als Wanduhrzeit; die Restzeit ist daher `when − System.currentTimeMillis()`. (Bis 0.1.9 wurde fälschlich mit `elapsedRealtime()` gerechnet.) Ohne Chronometer wird Samsungs `secondaryInfo` gelesen, z. B. `24 Min. 47 Sek.` oder `1 Std. 5 Min.`.
- Laufstatus: Samsung bietet entweder eine Pause-Aktion (Timer läuft) oder eine Fortsetzen-Aktion (Timer pausiert) an. Daraus setzt der Listener `status` (`running`/`paused`/`unknown`) und `timerChronometerRunning`. Sind keine oder beide Aktionen vorhanden, bleibt der Status `unknown`.
- Anzeige: Ein pausierter Timer wird in Handy- und Watch-App mit eingefrorener Restzeit angezeigt, statt weiter herunterzuzählen.

### 3.2 Transport

Die Geräte kommunizieren über die Google Play Services Wear OS Data Layer (MessageClient/NodeClient). Timerzustände und Befehle werden als JSON-Nachrichten über Pfade wie `/timer/state` und `/timer/command` ausgetauscht.

Der Transport setzt eine gekoppelte, erreichbare Watch und ein erreichbares Smartphone voraus. Das Auffinden eines verbundenen Nodes und das erfolgreiche Senden einer Nachricht bedeuten noch nicht, dass Samsung den Timerzustand tatsächlich geändert hat.

### 3.3 Timer-Aktionen und Verifikation

Unterstützte Befehlsnamen sind:

- `pause`
- `resume`
- `cancel`

Die Listener bevorzugen aktuell erfasste Notification-Actions und auf der Watch erkannte RemoteViews-PendingIntents. Veraltete Aktionsreferenzen werden nach einer begrenzten Zeit verworfen. Unbekannte RemoteViews-Aktionen werden protokolliert, aber nicht blind ausgeführt.

Fehlt auf der Watch eine passende Notification-Aktion, gibt es einen gezielten Accessibility-Fallback: Der Dienst sucht in der aktiven Samsung-Timer-Oberfläche nach den bekannten Steuerelementen (unter anderem `pause_btn` und `cancel_btn`) und führt ausschließlich auf dem passenden, aktivierten Element `AccessibilityNodeInfo.ACTION_CLICK` aus. Für Fortsetzen werden die entsprechenden Resume-/Start-/Play-Elemente anhand ihrer Ressourcen-ID oder Beschriftung gesucht. Ist die Samsung-Timer-Oberfläche gerade nicht geöffnet, verwendet der Dienst – sofern die laufende Timer-Benachrichtigung einen `contentIntent` bereitstellt – genau diesen Intent, um die originale Samsung-Timer-Ansicht zu öffnen. Anschließend wartet er kurz auf das Accessibility-Fenster und führt den gezielten Klick aus. In diesem Fallback kann die Samsung-Timer-App kurz in den Vordergrund kommen. Es werden keine Koordinaten-Taps und keine beliebigen UI-Klicks ausgeführt.

Eine erfolgreiche Übergabe eines PendingIntent oder ein von Android akzeptierter Accessibility-Klick ist noch keine Bestätigung der Timeränderung. Soweit ein Chronometerstatus verfügbar ist, wird eine erwartete Zustandsänderung separat beobachtet und als `state_changed` oder `no_state_change_observed` gemeldet. Letzteres beweist nicht, dass Samsung den Befehl ignoriert hat; der Status kann schlicht nicht eindeutig beobachtbar gewesen sein.

## 4. Accessibility auf der Watch

Der Accessibility Service ist auf das Paket `com.samsung.android.watch.timer` beschränkt. Er beobachtet unter anderem Fensterwechsel, Inhaltsänderungen, Scroll- und Fokusereignisse. Die Konfiguration erlaubt das Lesen des Fensterinhalts und der View-IDs.

Die aktuelle Auswertung:

1. holt den Accessibility-Root der aktiven Samsung-Timer-Oberfläche,
2. durchläuft den Baum in Breitensuche,
3. sammelt bis zu 120 Knoten und begrenzt die maximale Tiefe,
4. protokolliert Text, Content Description, View-ID, Bounds, Fokus-/Klickstatus und Accessibility-Aktionen,
5. extrahiert die Timer-Zeit aus einer Beschreibung wie `24 Minute 47 Sekunde` oder aus getrennten Ziffern-Views,
6. speichert den letzten Snapshot lokal; er geht gekürzt in den Watch-Abschlussbericht ein. Der Timerzustand selbst wird separat laufend ans Smartphone gesendet.
7. schreibt nur dann ein Diagnoseereignis (`ui_state_changed`), wenn sich der sichtbare Zustand ändert: Fenster verfügbar, Timerstatus, Laufstatus, Timername oder die Menge der Steuerelemente. Reine Countdown-Ticks erzeugen keine Ereignisse mehr; bis 0.1.9 entstand bei geöffneter Timer-Oberfläche etwa ein Ereignis pro Sekunde, das die begrenzten Diagnosepuffer füllte.

Für einen ausdrücklich vom Smartphone kommenden Timer-Befehl wird der aktuelle Accessibility-Baum zusätzlich nach dem passenden Pause-, Resume- oder Abbrechen-Element durchsucht. Der Klick wird auf dem UI-Thread des Accessibility-Dienstes ausgeführt. Ist kein passendes Fenster oder Steuerelement verfügbar, liefert der Dienst einen konkreten Fehlerstatus zurück, statt einen beliebigen Knoten anzuklicken.

Der Parser liefert `-1`, wenn keine verlässliche Zeit ermittelt werden kann; `0` ist dagegen ein gültiger Wert für einen abgelaufenen Countdown.

Die Aktivierung erfolgt durch den Nutzer in den Android-/Wear-OS-Einstellungen für Bedienungshilfen. Der Dienst ersetzt weder den Samsung Timer noch dessen Bedienoberfläche.

## 5. Gemeinsame Diagnose

### 5.1 Aufzeichnung starten und stoppen

Die Diagnose wird auf dem Smartphone gestartet. Dabei erhält die Sitzung eine eindeutige Sitzungs-ID und der Startbefehl wird an die Watch gesendet. Beide Geräte führen lokale Ereignisprotokolle. Ein kurzer Vorpuffer (30 Sekunden) vor dem Start wird in die Sitzung übernommen. Die Watch bestätigt den Start mit einer Statusnachricht; das Smartphone gleicht daraus beide Uhren ab.

Beim Stoppen beendet das Smartphone seine Aufzeichnung und fordert den Watch-Abschlussbericht an. Die Watch hält den Transport-Ereignispuffer offen, bis die Empfangsbestätigung angekommen ist.

Die Diagnose wird in SQLite gespeichert. Die Implementierung begrenzt den rollierenden Ereignisbestand auf 100, die Ereignisse je Sitzung auf 150 und hält maximal zwei Sitzungen vor. Überschriebene/verworfene Ereignisse werden gezählt. Erfolgreiche Übertragungen werden nicht protokolliert, nur Fehler; das Protokoll füllt sich dadurch nicht mit eigenem Transportrauschen. Das gilt auch für die Timer-Zustandsübertragung: Das Handy protokolliert je Samsung-Benachrichtigung ein einziges Ereignis und die verbundene Watch nur bei einer Änderung. Die Watch protokolliert empfangene Handy-Zustände nur bei einem Statuswechsel.

### 5.2 Watch-Berichtstransport

Der Watch-Abschlussbericht ist eine einzelne, kleine Nachricht:

1. Die Watch erstellt den Bericht: Geräte-/Versionsangaben, Berechtigungsstatus, gekürzter letzter Accessibility-Snapshot und die letzten 40 Ereignisse (Texte gekürzt).
2. Der Bericht wird bei Bedarf gekürzt, bis er höchstens 40 KiB groß ist; die Zahl der weggelassenen Ereignisse steht im Bericht (`eventsTruncatedForTransfer`).
3. Die Watch speichert den Bericht lokal und sendet ihn an das Smartphone (`/diagnostics/watch/final`).
4. Das Smartphone prüft die Sitzungs-ID, speichert den Bericht dauerhaft und sendet erst danach die Empfangsbestätigung (`/diagnostics/watch/ack`).
5. Die Watch markiert den Bericht als bestätigt und beendet den zusätzlichen Diagnose-Transportpuffer.

Geht der Bericht oder die Bestätigung verloren, sendet die Watch den gespeicherten Bericht nach der nächsten Wiederverbindung erneut; mehrfaches Speichern auf dem Smartphone ist unschädlich. Über „Watch-Bericht erneut anfordern“ in der Smartphone-App kann das manuell ausgelöst werden.

Es gibt keine Blockübertragung, keine Block-Prüfsummen und keine zweistufige Bestätigung mehr. Smartphone und Watch müssen auf derselben Version sein: ältere Watch-Versionen mit Blockübertragung werden vom Smartphone nicht mehr verstanden.

### 5.3 Gemeinsamen Bericht kopieren

Die Schaltfläche zum Kopieren befindet sich in der Smartphone-App. Der Bericht ist kompakt („DIAGNOSE KOMPAKT v2“) und enthält – soweit vorhanden –:

- Geräte-, Android- und App-Versionen beider Geräte,
- Berechtigungsstatus,
- letzten Handy- und Watch-Timerzustand,
- die letzten 40 relevanten Ereignisse beider Geräte in einer zeitlich sortierten Zeitleiste (aufeinanderfolgende gleiche Ereignisse zusammengefasst; Accessibility-Zustandswechsel und -Fehler enthalten, reine Snapshots älterer Watch-Versionen ausgelassen),
- Zeitabgleich und Unsicherheit,
- Zahl verworfener Ereignisse.

Der Bericht wird in die Zwischenablage des Smartphones kopiert. Die Watch ist nicht der Ort, an dem der gemeinsame Bericht kopiert wird.

Diagnoseberichte können Geräte-/Versionsinformationen, Timertexte, Benachrichtigungsmetadaten und technische Ereignisse enthalten. Vor dem Teilen sollte der Inhalt geprüft und bei Bedarf anonymisiert werden.

## 6. Berechtigungen und Einrichtung

### Smartphone

1. Phone-APK installieren.
2. App einmal öffnen.
3. Benachrichtigungszugriff für Galaxy Timer Sync in den Android-Einstellungen aktivieren.
4. Smartphone und Watch über Wear OS/Samsung Galaxy Wearable koppeln und verbinden.
5. Die Original-Samsung-Clock-App unverändert installiert lassen.

### Galaxy Watch

1. Watch-APK installieren.
2. App öffnen.
3. Benachrichtigungszugriff für Galaxy Timer Sync aktivieren.
4. Für die zusätzliche UI-Beobachtung den Eintrag „Timer-Oberfläche beobachten aktivieren“ verwenden und den Accessibility Service in den Systemeinstellungen einschalten.
5. Die originale Samsung-Timer-App installiert lassen.

Die Accessibility-Berechtigung wird für die Beobachtung des Samsung-Timer-Fensters und für die gezielte Ausführung der drei Timer-Befehle Pause, Fortsetzen und Abbrechen benötigt. Der Dienst ist auf das Samsung-Timer-Paket beschränkt und klickt ausschließlich passend identifizierte Timer-Steuerelemente; er ist keine allgemeine Fernsteuerung beliebiger Oberflächen.

### Updates

Beide Apps besitzen eine manuelle Schaltfläche „Nach Updates suchen“. Der Updater fragt die GitHub-Releases des Repositories ab und sucht nach einem passenden APK-Asset:

- Phone-App: `phone-<version>.apk`
- Watch-App: `watch-<version>.apk`

Die APK wird heruntergeladen und vor der Installation auf Lesbarkeit, Paketnamen und eine höhere VersionCode geprüft. Android verlangt gegebenenfalls, dass der Nutzer Installationen aus dieser App erlaubt und die Installation bestätigt. Es gibt keinen unbeaufsichtigten stillen Installationsvorgang.

## 7. Build, Tests und CI

### Lokale Gradle-Aufgaben

Aus dem Repository-Root:

```bash
gradle :phone:testDebugUnitTest :wear:testDebugUnitTest
gradle :phone:assembleDebug
gradle :wear:assembleDebug
```

Die Unit-Test-Aufgabe kompiliert beide App-Module und führt die vorhandenen JVM-Tests aus:

- Phone: `TimerStateLogicTest` (Restzeit aus Chronometer und Samsung-Text, Laufstatus aus Aktionen, eingefrorener Countdown, Befehlszuordnung, Formatierung).
- Watch: `TimerAccessibilityParserTest` (Countdown-Texte, Ziffern-Views, Laufstatus, Zustandsschlüssel der Diagnose) und `TimerStateLogicTest` (eingefrorener Countdown, Statusauswahl, Befehlszuordnung).

Die Tests decken nur die Android-unabhängige Logik ab; Notification-Listener, Accessibility-Klicks und Data-Layer-Transport sind nicht automatisch getestet.

Für die APK-Aufgaben ist die konfigurierte Signing-Umgebung erforderlich: Keystore unter `signing/release.jks` sowie `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS` und `SIGNING_KEY_PASSWORD`.

### GitHub Actions

- `.github/workflows/verify.yml`: wird bei relevanten Änderungen an App-Quellen/Gradle-Dateien sowie manuell gestartet; kompiliert beide Module und führt `testDebugUnitTest` aus. Sie erstellt keine APKs und keinen Release.
- `.github/workflows/build.yml`: wird nur durch einen Push auf `main` ausgelöst, der `.release-request.json` ändert. Das Release-Request-JSON muss aktiviert sein und zur `versionName` in der Phone-Gradle-Datei passen. Der Workflow führt vor dem Signieren/Packen ebenfalls `gradle :phone:testDebugUnitTest :wear:testDebugUnitTest` aus und veröffentlicht nur bei erfolgreichem Testlauf signierte APKs als GitHub-Release.

### Release-Prozess

1. `versionCode` in beiden Gradle-Dateien erhöhen.
2. `versionName` in beiden Gradle-Dateien identisch setzen.
3. `.release-request.json` auf die neue Version setzen und `enabled: true` aktivieren.
4. Vor dem Release den Verifikationsworkflow erfolgreich abschließen.
5. Nur die Änderung von `.release-request.json` auf `main` löst den bestehenden Release-Workflow aus.
6. Nach Abschluss prüfen, ob beide APK-Assets im Release vorhanden sind und die Signaturprüfung erfolgreich war.

Das Release-Request-Flag bleibt nach einem erfolgreichen Release aktiviert. Daher darf nicht versehentlich ein weiteres Request-Update mit derselben Versionsnummer ausgelöst werden; GitHub kann keinen bestehenden Tag erneut anlegen.

## 8. Bekannte Grenzen und offene Tests

- Samsung kann private Notification-/RemoteViews-Strukturen zwischen One-UI-Versionen ändern.
- Notification-Actions sind nur verfügbar, solange die zugehörige Benachrichtigung aktiv und die PendingIntent-Referenz aktuell ist.
- Reflection auf interne RemoteViews-Felder ist versionsabhängig und nicht durch eine öffentliche Samsung-API garantiert.
- Ein gesendeter Befehl ist nicht automatisch ein bestätigter Timerzustandswechsel.
- Accessibility liefert nur das, was die aktive Samsung-Timer-Oberfläche im Accessibility-Baum veröffentlicht.
- Accessibility-Steuerung setzt voraus, dass Samsung die Timer-Oberfläche und die passenden Steuerelemente im aktiven Accessibility-Fenster bereitstellt. Samsung kann Ressourcen-IDs oder Beschriftungen mit Firmware-Updates ändern.
- Timer-Erstellung und Timer-Start auf dem jeweils anderen Gerät sind nicht implementiert.
- Die vereinfachte Diagnoseübertragung (Einzelnachricht mit Bestätigung) ist nicht durch automatische Tests abgedeckt; der reale Datenaustausch muss auf der gekoppelten Watch/Phone-Hardware geprüft werden.
- Der Handy-Laufstatus wird aus den Beschriftungen der Samsung-Benachrichtigungsaktionen abgeleitet (Pause bzw. Fortsetzen/Weiter/Resume). Andere Beschriftungen ergeben den Status `unknown`.
- CI-Kompilierung und Unit-Tests ersetzen keinen Gerätetest mit den konkreten Samsung-Firmwareständen.

## 9. Empfohlener Hardware-Test nach dem nächsten Update

1. Phone und Watch auf dieselbe neue Version aktualisieren.
2. Auf beiden Geräten Benachrichtigungszugriff prüfen; auf der Watch zusätzlich Accessibility-Beobachtung aktivieren.
3. Diagnoseaufzeichnung am Smartphone starten und warten, bis die Watch den Start bestätigt.
4. Auf der Watch einen Samsung-Timer starten und prüfen, ob der Countdown auf dem Handy fortlaufend aktualisiert wird.
5. Auf dem Handy einen Samsung-Timer starten, in der Samsung-App pausieren und prüfen, ob Handy- und Watch-App „pausiert“ mit stehender Restzeit anzeigen; danach fortsetzen.
6. Vom Handy aus Watch-Timer pausieren, fortsetzen und abbrechen; nach jedem Befehl tatsächlichen Timerzustand kontrollieren.
7. Umgekehrt Watch-Befehle für den Handy-Timer testen.
8. Diagnose stoppen, warten bis der Watch-Bericht angekommen ist (Statustext in der Smartphone-App), und den gemeinsamen Bericht am Smartphone kopieren.
9. Im Bericht auf `Watch report: OK`, `Session match: true` und die Zeile `Clock sync` achten; fehlt der Watch-Bericht, hilft „Watch-Bericht erneut anfordern“. Die Zeitleiste sollte jetzt Steuerereignisse statt sekündlicher Accessibility-Snapshots zeigen.
10. Den vollständigen Bericht zur Auswertung bereitstellen.

## 10. Datenschutz und Sicherheitsnotizen

- Notification Listener haben weitreichenden Zugriff auf Benachrichtigungsinhalte. Galaxy Timer Sync filtert die erfassten Timer-Benachrichtigungen auf die Samsung-Timer-Pakete.
- Timerzustände und Diagnoseereignisse werden zwischen den gekoppelten Geräten über die Wear OS Data Layer übertragen.
- Das Projekt enthält keinen eigenen Server-Upload für Timer- oder Diagnoseinhalte.
- Die manuelle Updateprüfung verbindet sich mit der GitHub Releases API und lädt das passende APK aus dem GitHub-Release herunter.
- Die APK-Installation bleibt von Android-Systembestätigung und der Berechtigung für Installationen aus der App abhängig.
- Vor dem Teilen eines Diagnoseberichts ist zu prüfen, ob Gerätekennungen, Timertexte oder andere persönliche Angaben enthalten sind.
