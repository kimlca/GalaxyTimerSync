# Einrichtung und Fehlerbehebung

## Voraussetzungen

- Samsung-Smartphone mit Samsung Clock, Android 8.0 oder neuer
- Galaxy Watch mit Wear OS 3 oder neuer und der Samsung-Timer-App
- Handy und Watch gekoppelt (Galaxy Wearable) und verbunden
- Für die Erstinstallation auf der Watch: Handy ab Android 10 im selben WLAN wie die Uhr
  (ohne Computer), oder ein Rechner mit [ADB](https://developer.android.com/tools/adb)

## 1. Apps installieren

Beide APKs stammen aus demselben [GitHub-Release](https://github.com/kimlca/GalaxyTimerSync/releases/latest):

| Gerät | Datei |
|---|---|
| Handy | `phone-<version>.apk` |
| Watch | `watch-<version>.apk` |

**Beide Geräte müssen dieselbe Version haben**, sonst verstehen sie sich nicht (siehe
[PROTOKOLL.md](PROTOKOLL.md#kompatibilität)).

**Handy:** APK herunterladen und öffnen; Android fragt nach der Erlaubnis, Apps aus dieser
Quelle zu installieren.

**Watch, ohne Computer (empfohlen):** Die Handy-App installiert die Watch-App über „Debugging
über WLAN“ der Uhr und setzt dabei gleich alle Berechtigungen auf der Uhr.

1. Uhr und Handy ins selbe WLAN; auf der Uhr WLAN einschalten.
2. Auf der Uhr *Einstellungen → Info zur Uhr → Software* siebenmal auf die Softwareversion
   tippen (Entwickleroptionen, nur einmal nötig). Dann unter *Entwickleroptionen*
   „ADB-Debugging“ und „Debugging über WLAN“ einschalten und darin „Neues Gerät koppeln“
   öffnen.
3. Handy-App → *Einstellungen → Uhr-App → Uhr per WLAN einrichten*. Die App findet die Uhr im
   WLAN selbst (Adresse und Kopplungsport). Nur den **sechsstelligen Code** von der Uhr
   eingeben und **Koppeln** tippen. Die Anzeige oben zeigt grün „Verbunden“, sobald die
   Verbindung zur Uhr steht.
4. **Alles einrichten** tippen: lädt die neueste Watch-App aus dem Release, installiert sie
   und setzt Benachrichtigungszugriff, Bedienungshilfe „Timer-Bedienung“ und die
   Akku-Ausnahme. Das Protokoll unten zeigt jeden Schritt mit ✓ oder ✗.
5. Danach auf der Uhr „Debugging über WLAN“ wieder **ausschalten**; das spart Akku.

Die Kopplung bleibt gespeichert. Für ein späteres Update reicht „Debugging über WLAN“ an und
**Alles einrichten** (oder „Nur Watch-App installieren“), ohne neuen Code. Die Uhr zeigt das
Handy unter den gekoppelten Geräten als „GalaxyTimerSync@<Handymodell>“; dort lässt es sich
auch wieder entfernen.

Wie das funktioniert: adbd auf der Uhr kündigt „Debugging über WLAN“ per mDNS/DNS-SD im WLAN an,
den Kopplungsdienst `_adb-tls-pairing._tcp` aber nur, solange „Neues Gerät koppeln“ offen ist,
und den Verbindungsdienst `_adb-tls-connect._tcp`, solange Debugging über WLAN an ist. Dasselbe
nutzt `adb pair` bzw. `adb mdns services` auf dem Computer (siehe
[ARCHITEKTUR.md](ARCHITEKTUR.md#37-uhr-per-wlan-einrichten-adb)).

**Watch, mit Computer:** Entwickleroptionen wie oben einschalten, dann:

```bash
adb pair <IP>:<Kopplungsport>      # Code von der Watch eingeben
adb connect <IP>:<Port>
adb install watch-0.1.14.apk
```

Spätere Updates installieren beide Apps selbst über **„Nach Updates suchen“**. Android
bestätigt jede Installation; die erste Updateprüfung fragt nach der Erlaubnis, Apps aus Galaxy
Timer Sync zu installieren. Während des Downloads zeigen beide Apps einen Fortschrittsbalken.
Die Watch lädt über WLAN, wenn ein gespeichertes Netz in Reichweite ist, sonst über die
Handyverbindung; das dauert spürbar länger.

## 2. Berechtigungen

### Handy: Benachrichtigungszugriff (erforderlich)

App öffnen → „Benachrichtigungszugriff verwalten“ → **Galaxy Timer Sync** einschalten.
Unter *Einstellungen* (ganz unten auf der Startseite) steht bei „Samsung-Timer lesen“ danach ein
grünes „Benachrichtigungszugriff aktiv“. Fehlt eine Berechtigung, zeigt die Startseite den Hinweis
„Einrichtung unvollständig“.

### Handy: Bedienungshilfe „Samsung-Uhr lesen“ (optional)

Solange die Samsung-Uhr-App auf dem Handy offen ist, blendet Samsung seine
Timer-Benachrichtigung aus. Ohne diese Bedienungshilfe verschwindet der Handy-Timer dann von der
Watch. Mit ihr liest die App die Restzeit direkt aus der geöffneten Uhr-App.

*Einstellungen* der App → „Samsung-Uhr-App lesen (optional)“ → *Bedienungshilfen öffnen* →
*Installierte Apps* → „Galaxy Timer Sync – Samsung-Uhr lesen“ einschalten. Ist der Schalter
ausgegraut: *App-Info* von Galaxy Timer Sync → Menü ⋮ → „Eingeschränkte Einstellungen
zulassen“, dann erneut versuchen. Der Dienst erhält nur Ereignisse der Samsung-Uhr-App.

### Watch: Benachrichtigungszugriff (erforderlich)

Wurde die Uhr über *Uhr per WLAN einrichten* eingerichtet, ist das schon erledigt (ebenso die
Bedienungshilfe unten). Wear OS bietet dafür oft keinen Einstellungsdialog. Per ADB:

```bash
adb shell cmd notification allow_listener de.timersync.phone/de.timersync.wear.TimerNotificationListener
```

Der Paketname ist auf beiden Geräten `de.timersync.phone`; das ist Absicht (siehe
[ARCHITEKTUR.md](ARCHITEKTUR.md#6-designentscheidungen)). In den *Einstellungen* der Watch-App
steht danach bei „Samsung-Timer lesen“ „✓ aktiv“. Solange die Freigabe fehlt, zeigt ein Tipp auf
diesen Eintrag den Befehl direkt auf der Uhr an.

### Watch: Accessibility-Dienst (empfohlen)

Ohne ihn gibt es auf dem Handy keine verlässliche Watch-Restzeit, und Befehle an die Watch
funktionieren nur, wenn Samsung passende Benachrichtigungsaktionen anbietet.

In der Watch-App unter *Einstellungen* „Timer-Bedienung“ antippen und unter *Bedienungshilfen*
**Galaxy Timer Sync – Samsung-Timer steuern** einschalten. Falls die Einstellung auf der Uhr fehlt:

```bash
# Achtung: überschreibt die Liste bereits aktiver Bedienungshilfen.
adb shell settings get secure enabled_accessibility_services
adb shell settings put secure enabled_accessibility_services de.timersync.phone/de.timersync.wear.SamsungTimerAccessibilityService
adb shell settings put secure accessibility_enabled 1
```

Sind bereits andere Dienste aktiv, die Ausgabe des ersten Befehls mit `:` an den neuen Eintrag
anhängen.

Der Dienst ist auf die Samsung-Timer-App beschränkt. Er liest deren Oberfläche und tippt nur auf
ausdrücklichen Befehl vom Handy auf Pause, Fortsetzen oder Abbrechen.

### Beide: Benachrichtigungen erlauben (empfohlen)

Beim ersten Start fragen beide Apps nach der Erlaubnis, Benachrichtigungen zu senden. Damit
zeigt das Handy einen laufenden Timer der Uhr und die Uhr einen laufenden Timer des Handys als
eigene Benachrichtigung mit Pause, Fortsetzen und Abbrechen an. Wer das nicht möchte, schaltet
es in der jeweiligen App mit „Uhr-Timer als Benachrichtigung“ bzw. „Handy-Timer anzeigen“ aus.

**Now Bar auf dem Handy:** Die Benachrichtigung beantragt die Darstellung als Android-16-Live-
Update. Samsung zeigt solche Live Updates fremder Apps in der Now Bar und Statusleiste. Erscheint
der Uhr-Timer dort nicht, unter *Einstellungen → Entwickleroptionen* die Option
**„Live-Benachrichtigungen für alle Apps“** einschalten. Die Bezeichnung kann je nach One-UI-
Version abweichen.

**Uhr:** Dort erscheint der Handy-Timer als laufende Aktivität (Ongoing Activity). Ob One UI
Watch sie in der Now Bar am unteren Rand zeigt, hängt von der Watch-Software ab.

### Beide: Hintergrund absichern (empfohlen)

Die App muss nie geöffnet werden: Android bindet den Benachrichtigungszugriff selbst, und
Nachrichten des anderen Geräts wecken sie. One UI legt Apps, die man länger nicht öffnet, aber
automatisch schlafen („Inaktive Apps“, „Apps im Tiefschlaf“); der Benachrichtigungszugriff zählt
dabei nicht als Nutzung. Damit ein Timer auch nach Tagen ohne Öffnen der App gespiegelt wird:

- **Akku „Nicht eingeschränkt“ (nur Handy):** In der Handy-App unter *Einstellungen →
  Hintergrund* antippen und bestätigen. Alternativ *Einstellungen → Apps → Galaxy Timer Sync →
  Akku → Nicht eingeschränkt*. Wear OS hat dafür keine Einstellung, und die Watch braucht sie
  nicht: Android bindet den Benachrichtigungszugriff selbst, und Google Play-Dienste wecken die
  App für Nachrichten vom Handy. Die Watch-App zeigt den Akku deshalb nur als Information.
  (Wer es trotzdem will: `adb shell dumpsys deviceidle whitelist +de.timersync.phone` auf der
  Uhr.)
- **Handy zusätzlich:** *Einstellungen → Akku → Hintergrund-Nutzungsbeschränkungen → Apps, die nie
  in den Standby-Modus versetzt werden* → Galaxy Timer Sync hinzufügen. Diese Liste kann die App
  nicht selbst prüfen.
- **„App-Aktivität pausieren, wenn nicht verwendet“ aus:** Android pausiert sonst Apps, die
  Monate nicht geöffnet wurden. Ab Android 13 ist das meist schon erledigt: Apps mit
  Benachrichtigungszugriff pausiert Android nie. Der Schalter (bei Samsung „App verwalten, wenn
  ungenutzt“) ist dann ausgegraut und aus, und die App zeigt „Geschützt“ bzw. „aus (vom System)“.
  Sonst führt die Zeile „Nicht pausieren, wenn ungenutzt“ auf dem Handy in die Einstellung. Auf der
  Uhr gibt es keinen solchen Schalter; dort schützt allein der Benachrichtigungszugriff.

Fehlt etwas davon, weist die Startseite des Handys darauf hin. Die Watch zeigt auf der Startseite
nur fehlende Berechtigungen („Einrichtung prüfen“); die Hintergrund-Hinweise stehen dort nur unter
*Einstellungen → Hintergrund*.

## 3. Erster Funktionstest

1. Auf dem Handy einen Samsung-Timer starten: Die Watch-App zeigt ihn unter „HANDY-TIMER“.
2. Auf der Watch einen Samsung-Timer starten und die Samsung-Timer-App einmal öffnen: Die
   Handy-App zeigt ihn unter „GALAXY WATCH“ mit laufender Restzeit.
3. Erst danach die Steuerung ausprobieren. Ausführlicher Ablauf: [HARDWARETEST.md](HARDWARETEST.md).

## Fehlerbehebung

| Symptom | Mögliche Ursache und Lösung |
|---|---|
| *Uhr per WLAN einrichten* findet die Uhr nicht | Uhr und Handy nicht im selben WLAN, WLAN der Uhr aus, oder „Debugging über WLAN“ aus. Gastnetze und manche Router blockieren mDNS zwischen Geräten; dann den Weg über den Computer nehmen. |
| „Code falsch oder abgelaufen“ | Der Code gilt nur, solange „Neues Gerät koppeln“ auf der Uhr offen ist. Dialog neu öffnen, neuen Code eingeben. |
| „Die Uhr kennt dieses Handy noch nicht“ | Die Kopplung wurde auf der Uhr entfernt oder die App-Daten auf dem Handy gelöscht. Neu koppeln. |
| „Installation abgelehnt: Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE …]“ | Auf der Uhr ist eine anders signierte Version (z. B. ein Debug-Build). Diese zuerst deinstallieren. |
| Karte bleibt bei „Noch kein … erkannt“ | Benachrichtigungszugriff auf dem betreffenden Gerät fehlt. Zugriff erteilen, App neu öffnen; ggf. Timer neu starten, damit Samsung die Benachrichtigung neu postet. |
| Keine Daten vom anderen Gerät | Geräte nicht verbunden, unterschiedliche App-Versionen oder Benachrichtigungszugriff fehlt auf dem anderen Gerät (dort läuft auch der Nachrichtenempfang). |
| Watch-Restzeit „nicht auslesbar“ | Accessibility-Dienst aus oder Samsung-Timer-App seit dem Start nicht geöffnet. |
| Befehl meldet `no_action` | Samsung bietet gerade keine passende Aktion an; auf der Watch zusätzlich Accessibility einschalten. |
| Befehl meldet `timer_window_open_timeout` | Die Samsung-Timer-App wurde geöffnet, ihr Fenster aber nicht rechtzeitig erkannt. Watch entsperren und erneut versuchen. |
| `no_state_change_observed` | Kein eindeutiger Zustandswechsel innerhalb von 4–5 s gesehen. Tatsächlichen Zustand auf dem Gerät prüfen; die Meldung beweist keinen Fehlschlag. |
| Handy-Timer zeigt Status „unbekannt“ | Die Aktionsbeschriftungen der Samsung-Benachrichtigung wurden nicht erkannt (z. B. andere Systemsprache als Deutsch/Englisch). Diagnose aufzeichnen und Bericht prüfen (Zeile `Aktionen=`). |
| Watch-Bericht fehlt | „Watch-Bericht erneut anfordern“ tippen, Watch entsperren und verbunden halten. |
| Updateprüfung schlägt fehl | Internetverbindung des Geräts prüfen; GitHub begrenzt anonyme API-Anfragen auf 60 pro Stunde. |
| Watch lädt nicht über WLAN | Die Statuszeile nennt den Weg („über WLAN“ bzw. „über die Handyverbindung“). WLAN auf der Watch einschalten und das Netz dort einmal speichern. |
| Update „Installation fehlgeschlagen“ | APK mit anderer Signatur (z. B. eigener Debug-Build installiert): App deinstallieren und Release-APK neu installieren. |

Lässt sich ein Problem nicht eingrenzen: Diagnose aufzeichnen und den Bericht wie in
[DIAGNOSE.md](DIAGNOSE.md) beschrieben auswerten.
