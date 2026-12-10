# Galaxy Timer Sync

Experimentelle Android-/Wear-OS-Brücke zwischen den **originalen Samsung-Timer-Apps** auf Smartphone und Galaxy Watch. Galaxy Timer Sync ersetzt weder Samsung Clock noch Samsung Watch Timer.

**Aktueller Quellstand:** Version 0.1.10 · VersionCode 11  
**Status:** Entwicklungs-/Testversion. Die erfolgreiche CI-Kompilierung und Unit-Tests sind kein Ersatz für den Gerätetest auf einer gekoppelten Samsung-Uhr.

## Was die App derzeit macht

- Liest Timer-Benachrichtigungen der Samsung-Pakete auf Phone und Watch und erkennt laufende/pausierte Timer; ein pausierter Countdown bleibt in beiden Apps stehen.
- Überträgt Timer-Zustände und Steuerbefehle über die Wear OS Data Layer.
- Versucht Pause/Fortsetzen/Abbrechen über aktuell verfügbare Samsung-Benachrichtigungsaktionen bzw. erkannte Watch-RemoteViews-Aktionen auszulösen.
- Beobachtet die originale Samsung-Timer-Oberfläche per Accessibility und liest den Countdown live aus; bei fehlenden Notification-Aktionen kann der Dienst die Timer-Ansicht bei Bedarf über den Benachrichtigungs-Intent öffnen und gezielt Pause/Fortsetzen/Abbrechen anklicken.
- Erstellt eine gemeinsame Diagnoseaufzeichnung auf dem Smartphone, einschließlich Watch-Ereignissen; der Watch-Bericht kommt als eine kleine, bestätigte Nachricht an.
- Prüft Updates auf Knopfdruck über GitHub Releases.

## Noch nicht als zuverlässig bestätigt

- Bidirektionale Pause-/Fortsetzen-/Abbrechen-Steuerung muss auf der Zielhardware getestet werden.
- Ein gesendeter Befehl ist nicht automatisch eine bestätigte Timeränderung.
- Die Accessibility-Komponente klickt ausschließlich eindeutig erkannte Timer-Steuerelemente der Samsung-Timer-App und nur als Fallback für einen expliziten Steuerbefehl.
- Timer-Erstellung und Timer-Start auf dem jeweils anderen Gerät sind nicht implementiert.

## Module

- `phone/`: Smartphone-App, Samsung-Clock-NotificationListener, gemeinsame Diagnose, Updater.
- `wear/`: Wear-OS-App, Samsung-Watch-Timer-NotificationListener, Accessibility-Beobachter, Watch-Diagnose, Updater.

## Dokumentation

Die ausführliche technische Dokumentation, einschließlich Architektur, Datenfluss, Berechtigungen, Diagnoseprotokoll, Build-/Release-Prozess, bekannten Grenzen und Hardware-Testplan, liegt hier:

- [Technische Dokumentation (Deutsch)](docs/TECHNISCHE_DOKUMENTATION.md)

## Schnellstart

1. Phone-APK auf dem Smartphone und Watch-APK auf der Galaxy Watch installieren.
2. Auf beiden Geräten den Benachrichtigungszugriff für Galaxy Timer Sync aktivieren.
3. Auf der Watch optional den Accessibility-Beobachter für die Timer-Oberfläche aktivieren.
4. Beide Geräte gekoppelt und verbunden halten.
5. Einen Timer in der jeweiligen originalen Samsung-App starten und zunächst nur Erkennung/Zustandsanzeige prüfen.
6. Fernsteuerung erst danach schrittweise testen.

## Tests

```bash
gradle :phone:testDebugUnitTest :wear:testDebugUnitTest
```

Beide Module haben JVM-Unit-Tests für die Android-unabhängige Timerlogik (`TimerStateLogic`, `TimerAccessibilityParser`). GitHub Actions führt dieselbe Verifikation über `.github/workflows/verify.yml` aus. Der Workflow kompiliert beide Module und führt die Unit-Tests aus, erstellt aber keine APKs.

## Release

Ein Release wird über eine Änderung von `.release-request.json` auf `main` ausgelöst. Der Build-Workflow prüft die Version, erstellt signierte Phone-/Watch-APKs und veröffentlicht sie als GitHub-Release. Details stehen in der technischen Dokumentation.

## Datenschutz

Die App benötigt Notification Listener-Zugriff und auf der Watch optional Accessibility-Zugriff. Erfasste Timer-/Diagnosedaten werden zwischen den gekoppelten Geräten über die Wear OS Data Layer übertragen; das Projekt lädt diese Inhalte nicht auf einen eigenen Server hoch. Diagnoseberichte können Geräte- und Timer-Metadaten enthalten und sollten vor dem Teilen geprüft werden.

Das Projekt ist unabhängig und nicht mit Samsung oder Google verbunden.
