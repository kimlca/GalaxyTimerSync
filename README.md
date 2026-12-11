<p align="center"><img src="docs/icon.svg" width="112" height="112" alt="Galaxy Timer Sync" /></p>

# Galaxy Timer Sync

Galaxy Timer Sync ist eine experimentelle Android-/Wear-OS-Brücke zwischen den **originalen
Samsung-Timer-Apps** auf dem Smartphone (Samsung Clock) und der Galaxy Watch (Samsung Timer).
Die Samsung-Apps bleiben unverändert installiert und werden nicht ersetzt: Galaxy Timer Sync
liest ihren Zustand aus, zeigt ihn auf dem jeweils anderen Gerät an und kann den Timer dort
pausieren, fortsetzen oder abbrechen.

| | |
|---|---|
| **Version** | 1.0.1 (VersionCode 17, Vorabversion), siehe [CHANGELOG](CHANGELOG.md) |
| **Status** | Entwicklungs-/Testversion. Grüne CI ersetzt keinen Test auf einer gekoppelten Samsung-Uhr. |
| **Plattformen** | Smartphone ab Android 8.0 (API 26), Galaxy Watch mit Wear OS 3+ (API 30) |

## Funktionen

| Funktion | Stand |
|---|---|
| Timer-Zustand des Handys auf der Watch anzeigen (Restzeit, läuft/pausiert) | umgesetzt |
| Timer-Zustand der Watch auf dem Handy anzeigen, live über die Samsung-Timer-Oberfläche | umgesetzt |
| Watch-Timer vom Handy pausieren / fortsetzen / abbrechen | umgesetzt, auf dem Gerät getestet (0.1.10) |
| Handy-Timer von der Watch pausieren / fortsetzen / abbrechen | umgesetzt, auf dem Gerät getestet (0.1.10) |
| Timer des anderen Geräts als eigene, live zählende Benachrichtigung mit Pause/Fortsetzen/Abbrechen (Handy: Android-16-Live-Update für die Now Bar; Watch: Ongoing Activity) | umgesetzt, Gerätetest ausstehend |
| Meldung, wenn der Timer des anderen Geräts abläuft (ausgelöst vom echten Ende dort) | umgesetzt, Gerätetest ausstehend |
| Mehrere gleichzeitige Timer auf dem Handy: einer wird gespiegelt, „+N weitere“, Ende jedes Timers gemeldet | umgesetzt, Gerätetest ausstehend |
| Startseite wie die Timer-App (große Restzeit, Pause/Fortsetzen/Abbrechen), Einstellungen und Diagnose darunter; Watch-App für runde Displays | umgesetzt, Gerätetest ausstehend |
| Sparsamer Betrieb: kein Polling, Senden nur bei Änderung, gedrosselte Accessibility-Auswertung | umgesetzt |
| Gemeinsame Diagnoseaufzeichnung beider Geräte mit kompaktem Bericht | umgesetzt |
| Updates aus GitHub Releases auf Knopfdruck | umgesetzt |
| Watch-App vom Handy aus installieren und einrichten (Debugging über WLAN, Uhr wird automatisch gefunden, nur Code eingeben) | umgesetzt, Gerätetest ausstehend |
| Timer auf dem anderen Gerät **erstellen oder starten** | nicht umgesetzt |

Ein gesendeter Befehl ist keine bestätigte Timeränderung. Beide Apps beobachten deshalb nach
jedem Befehl, ob sich der Samsung-Zustand tatsächlich geändert hat, und melden das Ergebnis
getrennt zurück.

## So funktioniert es (Kurzfassung)

```mermaid
flowchart LR
    subgraph Handy
        SC[Samsung Clock] -- Benachrichtigung --> PL[Notification Listener]
        PL --> PA[Galaxy Timer Sync]
    end
    subgraph Watch
        ST[Samsung Timer] -- Benachrichtigung --> WL[Notification Listener]
        ST -- Oberfläche --> AS[Accessibility-Dienst]
        WL --> WA[Galaxy Timer Sync]
        AS --> WA
    end
    PA <-- "Wear OS Data Layer<br/>Zustand · Befehle · Diagnose" --> WA
```

- **Lesen:** Beide Apps lesen die Timer-Benachrichtigungen der Samsung-Apps. Auf der Watch
  liest zusätzlich ein Accessibility-Dienst die sichtbare Samsung-Timer-Oberfläche, weil die
  Benachrichtigung dort keine verlässliche Restzeit enthält.
- **Übertragen:** Zustände, Befehle und Diagnosedaten laufen als kleine Nachrichten über die
  Wear OS Data Layer (Google Play Services) direkt zwischen den gekoppelten Geräten.
- **Steuern:** Bevorzugt werden die Aktionen, die Samsung selbst in der Benachrichtigung
  anbietet. Fehlen sie auf der Watch, tippt der Accessibility-Dienst gezielt auf die passende
  Samsung-Schaltfläche (keine Koordinaten-Taps, keine anderen Apps).

Details: [Architektur](docs/ARCHITEKTUR.md) · [Nachrichtenprotokoll](docs/PROTOKOLL.md)

## Installation und Einrichtung

1. Aus dem [neuesten Release](https://github.com/kimlca/GalaxyTimerSync/releases/latest)
   `phone-<version>.apk` auf dem Handy installieren. **Beide Geräte müssen immer dieselbe
   Version haben.**
2. Handy: App öffnen und den Benachrichtigungszugriff erlauben.
3. Watch: Auf der Uhr „Debugging über WLAN“ einschalten und „Neues Gerät koppeln“ öffnen, im
   Handy *Einstellungen → Uhr per WLAN einrichten* den Code eingeben und **Alles einrichten**
   tippen. Das installiert die Watch-App und setzt Benachrichtigungszugriff,
   Accessibility-Dienst und Akku-Ausnahme. Alternativ per Computer und ADB.
4. Einen Timer in der Samsung-App starten und zuerst nur die Anzeige prüfen, danach die
   Steuerung.

Die vollständige Anleitung mit ADB-Befehlen und Fehlerbehebung steht in
[docs/EINRICHTUNG.md](docs/EINRICHTUNG.md). Spätere Updates installiert jede App selbst über
„Nach Updates suchen“.

## Dokumentation

| Dokument | Inhalt |
|---|---|
| [Einrichtung & Fehlerbehebung](docs/EINRICHTUNG.md) | Installation, Berechtigungen, ADB, typische Probleme |
| [Architektur](docs/ARCHITEKTUR.md) | Module, Komponenten, Datenfluss, Designentscheidungen |
| [Nachrichtenprotokoll](docs/PROTOKOLL.md) | Data-Layer-Pfade, Nutzdaten, Statuswerte, Kompatibilität |
| [Diagnose](docs/DIAGNOSE.md) | Diagnoseaufzeichnung, Speichergrenzen, Bericht lesen |
| [Entwicklung & Release](docs/ENTWICKLUNG.md) | Build, Tests, CI, Signierung, Versionierung, Release |
| [Hardware-Testplan](docs/HARDWARETEST.md) | Prüfschritte auf echten Geräten |
| [Changelog](CHANGELOG.md) | Änderungen je Version |

## Entwicklung in Kürze

```bash
./gradlew testDebugUnitTest      # Unit-Tests aller Module
./gradlew assembleDebug          # Debug-APKs (Standard-Debug-Schlüssel)
./gradlew assembleRelease        # Release-APKs (signiert nur mit signing/release.jks)
```

Benötigt JDK 17 und das Android SDK (Plattform 35). Mehr dazu in
[docs/ENTWICKLUNG.md](docs/ENTWICKLUNG.md).

## Bekannte Grenzen

- Galaxy Timer Sync wertet private, undokumentierte Strukturen der Samsung-Apps aus
  (Benachrichtigungs-Extras, RemoteViews, Ressourcen-IDs der Oberfläche). Ein Firmware-Update
  von Samsung kann einzelne Funktionen jederzeit brechen.
- Die Steuerung der Watch über Accessibility kann die Samsung-Timer-App kurz in den
  Vordergrund holen.
- Ohne verbundenes Gerät gehen Zustände und Befehle verloren; es gibt keine Warteschlange.

## Datenschutz

- Die Apps benötigen Benachrichtigungszugriff und auf der Watch optional Accessibility-Zugriff.
  Ausgewertet werden ausschließlich die Samsung-Timer-Pakete.
- Timer- und Diagnosedaten werden nur zwischen den gekoppelten Geräten übertragen; es gibt
  keinen eigenen Server. Die Updateprüfung fragt lediglich die GitHub Releases API ab.
- Diagnoseberichte enthalten Geräte-, Versions- und Timerangaben. Vor dem Teilen prüfen.

## Rechtliches

Galaxy Timer Sync ist ein unabhängiges Projekt und steht in keiner Verbindung zu Samsung oder
Google. Samsung, Galaxy und Wear OS sind Marken ihrer jeweiligen Inhaber.

Für das Projekt ist noch keine Lizenz festgelegt.
