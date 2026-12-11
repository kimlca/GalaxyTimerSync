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
- [ ] Diagnose auf dem Handy gestartet (*Einstellungen* → *Diagnose öffnen* → „Diagnose starten“); Status „Aufzeichnung läuft auf Handy und Watch“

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

## G. Startseiten, Menüs und runder Bildschirm

| Schritt | Aktion | Erwartet |
|---|---|---|
| G1 | Watch-Timer läuft, Handy-App öffnen | Startseite wie die Timer-App: Name, große Restzeit, „Läuft · endet um …“, Pause und Abbrechen; „Einstellungen“ ganz unten |
| G2 | Handy-Startseite: Pause, Fortsetzen, Abbrechen | Watch-Timer folgt; Knopf wechselt zwischen Pause und Fortsetzen; nach Abbrechen „Kein Timer auf der Uhr“ |
| G3 | Handy: Benachrichtigungszugriff testweise entziehen, App öffnen | Startseite zeigt „Einrichtung unvollständig“; *Einstellungen* zeigt den fehlenden Zugriff und führt in die Einstellung |
| G4 | Handy: *Einstellungen* → „Diagnose öffnen“ | Statuskarten, Test-Steuerung, Diagnoseaufzeichnung; Zurück führt in die Einstellungen |
| G5 | Handy-Timer läuft: auf der Watch die Benachrichtigung bzw. den Now-Bar-Eintrag antippen | Watch-App öffnet die Timer-Übersicht mit großer Restzeit, Pause und Abbrechen |
| G6 | Watch: Liste mit Finger bzw. Lünette scrollen | Nichts am Rand abgeschnitten; ganz unten „Einstellungen“ |
| G7 | Watch: *Einstellungen* → „Diagnose“, zweimal nach rechts wischen | Diagnose erscheint; Wischen führt zurück in die Einstellungen und zur Timer-Übersicht |
| G8 | Watch: Schalter „Handy-Timer anzeigen“ umschalten | Zustand bleibt nach erneutem Öffnen der App erhalten |

## H. Timerende und Energie

| Schritt | Aktion | Erwartet |
|---|---|---|
| H1 | Handy-Timer starten, dann **in der Samsung-Uhr-App des Handys** abbrechen | Spiegelung auf der Watch verschwindet innerhalb weniger Sekunden, ohne die Uhr-App erneut zu öffnen |
| H2 | Handy-Timer starten, über die Samsung-Benachrichtigung des Handys abbrechen | wie H1 |
| H3 | Handy-Timer bis zum Ende laufen lassen | Spiegelung verschwindet spätestens beim Klingeln |
| H4 | Watch: Samsung-Timer-App 5 min offen lassen, Timer läuft | Handy zeigt durchgehend die richtige Restzeit; im Diagnosebericht keine sekündlichen Ereignisse |
| H5 | App auf Handy und Watch in den App-Infos „Stopp erzwingen“, dann einen Timer auf dem anderen Gerät starten | Spiegel-Benachrichtigung erscheint, ohne eine App zu öffnen |
| H6 | Handy: *Einstellungen* → „Samsung-Timerkarte (experimentell)“ an, Watch-Timer starten | Ausgeklappte Benachrichtigung bzw. Now Bar zeigt große, laufende Restzeit wie Samsungs Timer, oder unverändert. Statusleisten-Chip: weiße Sanduhr auf einfarbig grauem Grund. Now Bar (Sperrbildschirm): weiße Sanduhr statt buntem App-Symbol, Pause-Knopf rechts. Verschwindet der Eintrag aus der Now Bar: notieren und wieder ausschalten |
| H7 | Handy-Timer (1 min) ablaufen lassen | Watch vibriert mit „Handy-Timer abgelaufen“, gleichzeitig mit dem Klingeln des Handys; zählt ab dem Ende hoch |
| H8 | Watch-Timer (1 min) ablaufen lassen | Handy meldet „Uhr-Timer abgelaufen“ mit Ton, gleichzeitig mit der Watch |
| H9 | Handy-Timer 10 s vor dem Ende abbrechen | Keine Ablauf-Meldung auf der Watch |
| H10 | Handy: zwei Timer starten (2 min und 1 min) | Watch zeigt den zuletzt gestarteten mit „+1 weiterer Timer“; Pause wirkt auf ihn; beim Ablauf jedes Timers eine Meldung auf der Watch |
| H11 | Schalter „Bei Timerende benachrichtigen“ / „Timerende melden“ aus | Keine Ablauf-Meldung auf diesem Gerät |
| H12 | Handy-Timer starten, nach 30 s auf der Watch pausieren, fortsetzen, nach weiteren 30 s erneut pausieren | Watch zeigt bei jeder Pause dieselbe Restzeit wie das Handy (±1 s), nicht die eingestellte Dauer |
| H13 | Watch-Timer läuft: Handy-Sperrbildschirm und Startbildschirm ansehen | Now Bar bzw. Statusleisten-Chip zeigen die tickende Restzeit, nicht nur den Namen |
| H14 | Handy: Bedienungshilfe „Samsung-Uhr lesen“ an. Handy-Timer starten, Samsung-Uhr-App öffnen, 1 min warten, darin pausieren, fortsetzen, App schließen | Watch-Spiegelung bleibt die ganze Zeit, folgt Pause und Fortsetzen; nach dem Schließen gleiche Restzeit wie das Handy |
| H15 | Wie H14, aber in der offenen Uhr-App abbrechen | Watch-Spiegelung verschwindet, keine Ablauf-Meldung |
| H16 | Wie H14, Timer bei offener Uhr-App ablaufen lassen | Watch meldet „Handy-Timer abgelaufen“ |
| H17 | Uhr-App offen, auf der Watch Pause drücken | Handy-Timer pausiert (Tippen in der App) |
| H18 | Handy: *Hintergrund* zeigt Akku „nicht eingeschränkt“; Watch: Akku nur als Hinweis „Standard …“, nichts orange. Beide: „Pausieren, wenn ungenutzt: aus“ bzw. „Geschützt“/„aus (vom System)“ (bzw. Zeile fehlt) | Handy-Startseite ohne Hinweis; Watch-Startseite ohne „Einrichtung prüfen“ |
| H19 | Beide Apps 3 Tage nicht öffnen, dann einen Timer auf dem Handy und einen auf der Watch starten | Spiegelung erscheint jeweils, ohne eine App zu öffnen; Diagnosebericht zeigt `connected` |
| H20 | Watch-Timer (1 min) ablaufen lassen, auf dem Handy in „Uhr-Timer abgelaufen“ **Beenden** | Uhr hört auf zu klingeln, Meldung auf dem Handy verschwindet. Sonst: Meldung zeigt „Beenden hat nicht geklappt“, Diagnosebericht kopieren (enthält die gefundenen Schaltflächen) |
| H21 | Watch-Timer ablaufen lassen, auf der Uhr stoppen | Meldung auf dem Handy verschwindet |
| H22 | Einen Tag normal nutzen | Akkuverbrauch der Watch-App in den Akku-Einstellungen der Watch unauffällig |

## I. Uhr per WLAN einrichten

| # | Schritt | Erwartung |
|---|---|---|
| I1 | Uhr: Debugging über WLAN an, „Neues Gerät koppeln“ offen. Handy: *Einstellungen → Uhr per WLAN einrichten* | Innerhalb weniger Sekunden „Kopplungsmodus gefunden: <IP>:<Port>“, ohne Eingabe von IP oder Port |
| I2 | Code von der Uhr eingeben, „Koppeln“ tippen | Nach sechs Ziffern passiert noch nichts; erst „Koppeln“ koppelt. „Gekoppelt“, die Uhr listet „GalaxyTimerSync@…“ unter den gekoppelten Geräten, die Anzeige oben wird grün „Verbunden · <Modell> · <IP>:<Port>“ |
| I3 | Falschen Code eingeben | „Code falsch oder abgelaufen“, keine Kopplung |
| I4 | Alles einrichten | Download mit Fortschritt, „✓ Watch-App … installiert“ (bzw. „schon aktuell“), drei ✓ für die Berechtigungen; Watch-App zeigt danach alle Berechtigungen grün |
| I5 | Später erneut: nur Debugging über WLAN an, Alles einrichten | Verbindet ohne Code |
| I6 | Kopplung auf der Uhr entfernen, Alles einrichten | „Die Uhr kennt dieses Handy noch nicht …“ |
| I7 | Handy hat selbst Debugging über WLAN an | Das Handy erscheint nicht als Ziel |
| I8 | Gekoppelte Uhr, „Debugging über WLAN“ aus- und wieder einschalten | Anzeige wechselt auf grau „Keine Verbindung“, danach über „Prüfe Verbindung …“ wieder auf grün „Verbunden“ |

## Ergebnis festhalten

Für jeden fehlgeschlagenen Schritt: Schritt-ID, erwartetes und tatsächliches Verhalten sowie den
kopierten Diagnosebericht. Hinweise zum Lesen des Berichts: [DIAGNOSE.md](DIAGNOSE.md).
