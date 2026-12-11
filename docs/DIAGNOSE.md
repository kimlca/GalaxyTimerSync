# Diagnose

Die gemeinsame Diagnose zeichnet auf beiden Geräten auf, was Galaxy Timer Sync erkennt, sendet
und auslöst, und fasst alles in einem kompakten Textbericht auf dem Handy zusammen. Sie ist das
wichtigste Werkzeug, um Probleme auf echter Hardware nachzuvollziehen.

## Ablauf

```mermaid
sequenceDiagram
    participant U as Nutzer (Handy-App)
    participant P as Phone
    participant W as Watch
    U->>P: Diagnose starten
    P->>P: Sitzung "phone-<Zeit>" anlegen, 30 s Vorpuffer übernehmen
    P->>W: /diagnostics/control start
    W->>W: Sitzung anlegen, 30 s Vorpuffer übernehmen
    W-->>P: /diagnostics/watch/status (Zeitabgleich)
    Note over P,W: Timer bedienen, Befehle testen …
    U->>P: Aufzeichnung beenden
    P->>W: /diagnostics/control stop
    W->>W: Bericht bauen und lokal speichern
    W-->>P: /diagnostics/watch/final
    P->>P: Bericht speichern
    P-->>W: /diagnostics/watch/ack
    U->>P: Gesamten Bericht kopieren
```

- **Start:** Bestätigt die Watch den Start nicht, zeigt die Handy-App das an und sendet den Start
  beim nächsten Öffnen bzw. nach einer Wiederverbindung erneut.
- **Stopp:** Bis der Bericht da ist, wird die Schaltfläche zu „Watch-Bericht erneut anfordern“.
- **Robustheit:** Die Watch speichert ihren Bericht vor dem Senden und schickt ihn nach jeder
  Wiederverbindung erneut, bis die Bestätigung eintrifft. Das Handy bestätigt erst nach dem
  Speichern; doppeltes Speichern ist unschädlich.
- **Keine passende Sitzung:** Kennt die Watch die Sitzung nicht (z. B. nach Neuinstallation),
  schickt sie ihren Rollpuffer und setzt `watchSessionMatched = false`. Die Handy-App weist darauf
  hin.

## Speicher und Grenzen

Ereignisse liegen in `timer_diagnostics.db` (SQLite, je App):

| Grenze | Wert |
|---|---|
| Rollpuffer (immer aktiv) | 100 Ereignisse |
| Ereignisse je Sitzung | 150 (ältere werden verworfen und gezählt) |
| Gespeicherte Sitzungen | 2 |
| Vorpuffer beim Start | 30 Sekunden |
| Ereignisse im Watch-Bericht | 40, Texte gekürzt, Bericht ≤ 40 KiB |
| Ereignisse im kompakten Bericht | 40 Ereignisgruppen |

Damit die Puffer für relevante Ereignisse reichen, protokollieren die Apps **Änderungen, keine
Wiederholungen**:

- Samsung-Benachrichtigungen: ein Ereignis, wenn sich Aktionen, Status oder Restzeitquelle
  ändern, nicht bei jeder Aktualisierung.
- Accessibility: ein Ereignis (`ui_state_changed`), wenn sich Fenster, Timerstatus, Laufstatus,
  Timername oder die Steuerelemente ändern, nicht bei jedem Countdown-Tick.
- Transport: Erfolgreiche Übertragungen werden nicht protokolliert, nur Fehler. Die verbundene
  Watch wird nur bei einer Änderung protokolliert.

Eine Diagnosesitzung sammelt nach dem Stopp weiter Transportereignisse, bis der Watch-Bericht
bestätigt ist; so landen auch Übertragungsfehler beim Abschluss in der Sitzung.

## Ereignisformat

| Feld | Inhalt |
|---|---|
| `time` | Wanduhrzeit des Geräts (ms) |
| `elapsedRealtimeMs` | Zeit seit Gerätestart (ms), Grundlage des Zeitabgleichs |
| `device` | `phone` oder `watch` |
| `event` | Lesbare Beschreibung (Deutsch) |
| `type` | Kategorie, z. B. `timer_control`, `timer_sync`, `accessibility_observation`, `diagnostic_session`, `diagnostic_transport`, `timer_ui`, `event` |
| `action` | z. B. Befehl (`pause`) oder Accessibility-Ereignistyp |
| `result` | Ergebnis, z. B. `pending_intent_sent`, `state_changed`, `ui_state_changed`, `failed` |
| `detail` | Zusatzinformationen |

Die Statuswerte der Fernsteuerung sind in [PROTOKOLL.md](PROTOKOLL.md#timercommandresult)
erklärt.

## Zeitabgleich

Beim Start misst das Handy die Umlaufzeit bis zur Bestätigung der Watch:

- Ankerzeit Handy = Sendezeit + halbe Umlaufzeit
- Versatz = Ankerzeit Handy − Wanduhrzeit der Watch bei der Bestätigung
- Unsicherheit = halbe Umlaufzeit

Im Bericht werden Watch-Ereignisse über `elapsedRealtimeMs` relativ zu diesem Anker auf die
Handy-Uhr umgerechnet. Ohne Zeitabgleich (Start nicht bestätigt) wird die Wanduhrzeit des
jeweiligen Geräts verwendet. Ein Neustart eines Geräts während der Sitzung macht den Abgleich
ungültig.

## Den kompakten Bericht lesen

„Gesamten Bericht kopieren“ legt einen Text wie diesen in die Zwischenablage:

```
GALAXY TIMER SYNC | DIAGNOSE KOMPAKT v2
Session: phone-1765400000000 | Events: H52/W40
Phone: SM-S928B | Android 15/35 | App 0.1.10 (11)
Phone notification access: OK (connected)
Phone background: battery=unrestricted, pauseIfUnused=off (system)
Watch report: OK | Session match: true
Watch: samsung SM-L705F | Android 14 (API 34) | App 0.1.10 (11)
Watch permissions: notification=OK, accessibility=OK (listener connected)
Watch background: battery=default (no setting on watch), pauseIfUnused=off (system)
Clock sync: 412ms +/- 38ms
Dropped: phone=0, watch=0

TIMERS
Phone: pausiert 04:12 | 4 Min. 12 Sek.
Watch: läuft 09:58 | Pasta
Watch UI: 9 Minuten 58 Sekunden | controls=2 | nodes=31

EVENTS (max 40; UI countdown ticks omitted)
14:03:27 H/timer_control pause pressed | Steuerung gedrückt (Handy-App): pause
14:03:28 W/timer_control pause accessibility_click_performed | … | ACTION_CLICK auf pause_btn …
14:03:29 W/accessibility_observation TYPE_WINDOW_CONTENT_CHANGED ui_state_changed | Samsung-Timer-Oberfläche: Status=paused
14:03:29 H/timer_control pause state_changed | Watch-Timer-Zustandsprüfung: pause – state_changed
…
```

| Zeile | Worauf achten |
|---|---|
| `Watch report` / `Session match` | `MISSING` oder `false`: Bericht fehlt bzw. Watch kannte die Sitzung nicht |
| `… permissions` / `notification access` | `MISSING` erklärt fast immer fehlende Zustände. `not connected`: Zugriff erteilt, aber Android hat den Listener nicht gebunden; die App fordert ihn neu an |
| `… background` | `battery=optimized` oder `pauseIfUnused=on`: Android bzw. One UI können die App nach Tagen ohne Nutzung schlafen legen (siehe EINRICHTUNG.md, „Hintergrund absichern“). `off (system)`: Android nimmt die App wegen des Benachrichtigungszugriffs selbst aus |
| `Clock sync` | `unavailable`: Start nicht bestätigt, Reihenfolge zwischen Geräten unsicher |
| `Dropped` | > 0: Sitzungspuffer übergelaufen, ältere Ereignisse fehlen. Der Zusatz „older events not sent“ ist kein Verlust: Die Watch sendet nur ihre neuesten 40 Ereignisse. |
| `TIMERS` | Letzter bekannter Zustand beider Timer mit aktueller Restzeit |
| Ereigniszeilen | `Zeit Gerät/Typ Aktion Ergebnis \| Text \| Detail [xN]`; `H` = Handy, `W` = Watch, `xN` = N gleiche Ereignisse hintereinander |

Der Bericht enthält Geräte- und Versionsangaben sowie Timertexte (z. B. Timernamen). Vor dem
Teilen prüfen und bei Bedarf kürzen.
