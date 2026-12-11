# Hardware-Testplan

Unit-Tests und CI prüfen nur die Logik. Ob Galaxy Timer Sync mit den konkreten Samsung-Apps
funktioniert, zeigt erst dieser Test auf gekoppelten Geräten. Ihn nach jedem Release, das
Erkennung, Steuerung oder Übertragung ändert, vollständig durchführen.

## Vorbereitung

- [ ] Handy und Watch auf dieselbe Version aktualisiert (Watch-App und Handy-App zeigen sie bei
      „Nach Updates suchen“ an)
- [ ] Handy: Benachrichtigungszugriff aktiv
- [ ] Watch: Benachrichtigungszugriff aktiv, Accessibility-Dienst aktiv
- [ ] Geräte verbunden, Watch entsperrt
- [ ] Alle Samsung-Timer beendet
- [ ] Diagnose auf dem Handy gestartet (*Diagnose öffnen* → „Diagnose starten“); Status „Aufzeichnung läuft auf Handy und Watch“

Gerätemodelle, Android-/Wear-OS-Versionen und Versionen der Samsung-Apps notieren.

## A. Anzeige

| # | Schritt | Erwartung |
|---|---|---|
| A1 | Handy: Timer (z. B. 5 min) in Samsung Clock starten | Handy-Karte „LÄUFT“ mit Restzeit; Watch-App zeigt Handy-Timer mit gleicher Restzeit (± 2 s) |
| A2 | Handy: in Samsung Clock pausieren | Handy-Karte „PAUSIERT“, Restzeit bleibt stehen; Watch zeigt „(pausiert)“ mit stehender Restzeit |
| A3 | Handy: fortsetzen | Beide zählen wieder herunter |
| A4 | Watch: Timer in Samsung Timer starten, App geöffnet lassen | Handy-Karte „GALAXY WATCH“ zählt fortlaufend mit |
| A5 | Watch: in Samsung Timer pausieren | Handy zeigt „PAUSIERT“ mit stehender Restzeit |
| A6 | Watch: Samsung Timer schließen, Timer läuft weiter | Handy zeigt weiter einen sinnvollen Zustand (ggf. ohne Restzeit) |

## B. Steuerung Handy → Watch

Watch-Timer läuft. Nach jedem Schritt den **tatsächlichen** Zustand auf der Watch prüfen.

| # | Schritt | Erwartung |
|---|---|---|
| B1 | Handy (Menü *Diagnose*): „Uhr-Timer pausieren“ | Watch-Timer pausiert; Handy meldet `state_changed` |
| B2 | Handy: „Uhr-Timer fortsetzen“ | Watch-Timer läuft; `state_changed` |
| B3 | Samsung Timer auf der Watch schließen, dann B1 wiederholen | App öffnet sich kurz, Timer pausiert |
| B4 | Handy: „Uhr-Timer abbrechen“ | Watch-Timer beendet; Benachrichtigung verschwindet |

## C. Steuerung Watch → Handy

Handy-Timer läuft.

| # | Schritt | Erwartung |
|---|---|---|
| C1 | Watch (Bildschirm *Diagnose*): „Pausieren“ | Handy-Timer pausiert; Watch meldet `state_changed` |
| C2 | Watch (*Diagnose*): „Fortsetzen“ | Handy-Timer läuft; `state_changed` |
| C3 | Watch (*Diagnose*): „Abbrechen“ | Handy-Timer beendet |

## D. Diagnose

| # | Schritt | Erwartung |
|---|---|---|
| D1 | Handy: „Aufzeichnung beenden“ | Nach wenigen Sekunden „Watch-Bericht ist vorhanden“ |
| D2 | „Gesamten Bericht kopieren“ und ansehen | `Watch report: OK`, `Session match: true`, `Clock sync` mit Wert, `Dropped: phone=0, watch=0` |
| D3 | Ereigniszeilen prüfen | Steuerbefehle und `ui_state_changed`-Wechsel sichtbar, keine sekündlichen Wiederholungen |
| D4 | Optional: Watch-Bluetooth vor D1 trennen, danach wieder verbinden | Bericht trifft nach der Wiederverbindung ein bzw. per „Watch-Bericht erneut anfordern“ |

## E. Update

| # | Schritt | Erwartung |
|---|---|---|
| E1 | „Nach Updates suchen“ bei aktueller Version | „Du hast bereits die aktuelle Version“ ohne Download |
| E2 | Watch mit WLAN in Reichweite: Update auf eine neuere Version | Status nennt „über WLAN“; Fortschrittsbalken und Prozent laufen bis 100 %; Bildschirm bleibt an; danach Installationsdialog |
| E3 | Watch-WLAN aus: Update | Nach höchstens 10 s „über die Handyverbindung (kein WLAN verfügbar)“; Download läuft trotzdem mit Fortschritt |
| E4 | Handy: Update auf eine neuere Version | Fortschrittsbalken und Prozent, danach Installationsdialog |

## F. Spiegel-Benachrichtigung

Benachrichtigungen sind in beiden Apps erlaubt, die Schalter stehen auf „an“.

| # | Schritt | Erwartung |
|---|---|---|
| F1 | Handy: Timer in Samsung Clock starten | Watch zeigt eine Benachrichtigung „Handy-Timer“ mit live zählender Restzeit; das Zifferblatt bzw. die Now Bar der Watch zeigt die laufende Aktivität (falls One UI Watch das unterstützt) |
| F2 | Watch: in der Benachrichtigung „Pause“ | Handy-Timer pausiert; Watch-Benachrichtigung zeigt „Pausiert“ mit stehender Restzeit und „Fortsetzen“ |
| F3 | Watch: „Fortsetzen“, dann „Abbrechen“ | Handy-Timer läuft weiter bzw. endet; Benachrichtigung verschwindet |
| F4 | Watch: Timer in Samsung Timer starten | Handy zeigt „Uhr-Timer“ mit live zählender Restzeit in Benachrichtigung, Statusleiste und Now Bar (ggf. Entwickleroption „Live-Benachrichtigungen für alle Apps“) |
| F5 | Handy: in der Benachrichtigung Pause, Fortsetzen, Abbrechen | Watch-Timer folgt; Benachrichtigung wechselt bzw. verschwindet |
| F6 | Timer bis zum Ende laufen lassen | Spiegel-Benachrichtigung verschwindet spätestens wenige Sekunden nach dem Ablauf |
| F7 | Schalter in einer App auf „aus“ | Spiegel-Benachrichtigung dieser App verschwindet sofort und erscheint nicht mehr |

Für den Bericht: Ob der Uhr-Timer in der Now Bar des Handys erschien, mit oder ohne
Entwickleroption, und ob die Watch ihn am unteren Rand zeigte.

## G. Menüs und runder Bildschirm

| Schritt | Aktion | Erwartet |
|---|---|---|
| G1 | Handy-App öffnen | Hauptmenü: Timer-Kurzstatus, *Berechtigungen* mit grünem Status für beide Einträge, Schalter, Updates, „Diagnose öffnen“; keine Rohdaten |
| G2 | Handy: Benachrichtigungszugriff testweise entziehen, App wieder öffnen | „Samsung-Timer lesen“ zeigt den fehlenden Zugriff und führt per Tipp in die Einstellung |
| G3 | Handy: „Diagnose öffnen“ | Statuskarten mit allen Details, Test-Steuerung, Diagnoseaufzeichnung; Zurück führt ins Hauptmenü |
| G4 | Watch-App öffnen | Überschrift „Timer Sync“ vollständig lesbar, nichts am oberen oder unteren Rand abgeschnitten |
| G5 | Watch: Liste mit Finger bzw. Lünette scrollen | Einträge werden am Rand kleiner statt abgeschnitten; Scroll-Anzeige am rechten Rand |
| G6 | Watch: „Diagnose“ öffnen, nach rechts wischen | Diagnosebildschirm erscheint; Wischen führt zurück ins Hauptmenü |
| G7 | Watch: Schalter „Handy-Timer anzeigen“ umschalten | Zustand bleibt nach erneutem Öffnen der App erhalten |

## Ergebnis festhalten

Für jeden fehlgeschlagenen Schritt: Schritt-ID, erwartetes und tatsächliches Verhalten sowie den
kopierten Diagnosebericht. Hinweise zum Lesen des Berichts: [DIAGNOSE.md](DIAGNOSE.md).
