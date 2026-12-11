# Nachrichtenprotokoll

Phone- und Watch-App tauschen Nachrichten über den `MessageClient` der Wear OS Data Layer aus.
Alle Pfade und gemeinsamen Namen sind in `common/.../SyncProtocol.kt` definiert.

## Kompatibilität

Das Protokoll ist **nicht versioniert**. Phone und Watch müssen deshalb immer mit derselben
App-Version laufen. Jede Änderung an Pfaden, Pflichtfeldern oder Statuswerten ist eine
Protokolländerung und gehört in das [CHANGELOG](../CHANGELOG.md).

| Version | Protokolländerung |
|---|---|
| 0.1.10 | Handy-Zustand enthält `status`, `timerChronometerRunning`, `runningStateSource`; Watch-Zustand zusätzlich `timerStatus` |
| 0.1.10 | Watch-Abschlussbericht als Einzelnachricht (`/diagnostics/watch/final`), Blockübertragung entfernt |
| 0.1.12 | Neuer Pfad `/timer/ended`; Handy-Zustand enthält `otherTimers`; `/timer/state` wird vom `WearableConnectionListenerService` empfangen |
| 0.1.13 | Befehl `dismiss`; `/timer/ended` mit `dismissed`; neue Werte von `remainingSource` auf dem Handy |

## Übersicht

| Pfad | Richtung | Nutzdaten | Empfänger |
|---|---|---|---|
| `/timer/state` | Phone ↔ Watch | JSON: Timerzustand | `WearableConnectionListenerService` (im Manifest angemeldet) |
| `/timer/ended` | Phone ↔ Watch | JSON: ein Timer ist abgelaufen | `WearableConnectionListenerService` (im Manifest angemeldet) |
| `/timer/command` | Phone ↔ Watch | Text: `pause`, `resume`, `cancel` oder `dismiss` | `TimerNotificationListener` |
| `/timer/command/result` | Antwort | JSON: Ausführungsergebnis | `TimerNotificationListener` |
| `/timer/command/state` | Antwort | JSON: beobachtete Zustandsänderung | `TimerNotificationListener` |
| `/diagnostics/control` | Phone → Watch | JSON: Diagnose starten/stoppen | Watch `WearableConnectionListenerService` |
| `/diagnostics/watch/status` | Watch → Phone | JSON: Startbestätigung, Zeitabgleich | Phone `WearableConnectionListenerService` |
| `/diagnostics/watch/final` | Watch → Phone | JSON: Watch-Abschlussbericht | Phone `WearableConnectionListenerService` |
| `/diagnostics/watch/ack` | Phone → Watch | JSON: Empfangsbestätigung | Watch `WearableConnectionListenerService` |

Alle Texte sind UTF-8. Die Apps senden an alle verbundenen Knoten (`NodeClient.connectedNodes`),
Antworten gehen an den absendenden Knoten. Die Capability `galaxy_timer_sync_diagnostics`
dient dazu, nach einer Wiederverbindung offene Diagnosenachrichten erneut zu senden.

## `/timer/state`

Wird gesendet, wenn sich die Anzeige auf der Gegenseite ändern würde (Status, Name, Endzeit um
mehr als 1,5 s, Anzahl weiterer Timer). Quellen sind die Samsung-Benachrichtigung und auf der
Watch zusätzlich die Samsung-Timer-Oberfläche. Der Empfänger speichert die Nachricht unverändert
als `remote_state`.

Laufen auf dem Handy mehrere Timer, beschreibt die Nachricht einen davon, den **Haupttimer**: den
zuletzt gestarteten, solange er existiert (Pausieren wechselt also nicht den angezeigten Timer),
sonst den laufenden mit dem frühesten Ende. Befehle der Watch wirken auf diesen Timer.
`otherTimers` nennt die Anzahl der übrigen.

### Gemeinsame Felder

| Feld | Typ | Bedeutung |
|---|---|---|
| `source` | `"phone"` / `"watch"` | Absendergerät |
| `package` | String | Samsung-Paket |
| `status` | String | `running`, `paused`, `finished`, `unknown` oder `notification_removed` |
| `timerChronometerRunning` | Boolean oder `null` | Läuft der Timer? `null` = unbekannt |
| `remainingAtCaptureMs` | Long | Restzeit zum Erfassungszeitpunkt in ms; `-1` = unbekannt |
| `capturedAtEpochMs` | Long | Erfassungszeitpunkt (Wanduhr des Absenders) |
| `remainingSource` | String | Herkunft der Restzeit (siehe unten) |
| `title`, `text`, `secondaryInfo`, … | String | Texte der Samsung-Benachrichtigung |
| `actions` | String | Beschriftungen der Aktionen, getrennt durch ` \| ` |
| `postedAt` | Long | Sendezeitpunkt |
| `otherTimers` | Int | Nur Handy: Anzahl weiterer Samsung-Timer neben diesem (fehlt = 0) |
| `transportReduced`, `transportOriginalBytes` | | Hinweis, dass nur eine Auswahl der lokal gespeicherten Felder übertragen wurde |

Die Restzeit zum Anzeigezeitpunkt ist
`remainingAtCaptureMs − (jetzt − capturedAtEpochMs)` bei laufendem und `remainingAtCaptureMs`
bei pausiertem Timer. Da die Uhren beider Geräte nur ungefähr übereinstimmen, ist die Anzeige
auf dem anderen Gerät auf wenige Sekunden genau.

### Werte von `remainingSource`

| Wert | Gerät | Quelle |
|---|---|---|
| `notification_chronometer` | Phone | `Notification.when` eines Countdown-Chronometers |
| `started_with_duration` | Phone | Neuer Timer: eingestellte Dauer aus Samsungs Text ab dem ersten Posten |
| `running_since_last_update` | Phone | Läuft weiter: bisherige Endzeit (plus hinzugefügte Zeit) |
| `paused_from_running` | Phone | Pausiert: bisherige Endzeit minus Zeitpunkt der Pause |
| `paused_unchanged` | Phone | Weiter pausiert: gemerkte Restzeit |
| `resumed_after_pause` | Phone | Fortgesetzt: Zeitpunkt des Fortsetzens plus gemerkte Restzeit |
| `samsung_end_time` | Phone | Endzeit aus Samsungs Text (`… / 16:22`), ±30 s |
| `clock_app_accessibility` | Phone | Geöffnete Samsung-Uhr-App, per Bedienungshilfe gelesen |
| `samsung_remoteviews_chronometer` | Watch | Basis des RemoteViews-Chronometers in `nowBarData` |
| `accessibility_running_timer_layout` | Watch | Sichtbare Samsung-Timer-Oberfläche |
| `unavailable` | beide | Keine Restzeit lesbar |

### Zusätzliche Felder

- **Phone:** `runningStateSource` (`notification_action_labels` oder `unavailable`),
  `usesChronometer`, `chronometerCountDown`, `chronometerBase` (= `Notification.when`), IDs und
  Kategorie der Benachrichtigung.
- **Watch (Benachrichtigung):** `timerStatus` (statt `status`), `timerDisplayText`,
  `timerChronometerBaseElapsedRealtime`, `remoteViewActionCandidates`, RemoteViews-Dumps
  (entfallen bei mehr als 60 KiB).
- **Watch (Accessibility):** `accessibilityTimerUi` mit Countdown-Beschreibung, erkannten
  Steuerelementen und Ziffern.

Wird die Samsung-Benachrichtigung entfernt, folgt ein Zustand mit
`status = "notification_removed"`.

## `/timer/ended`

Ein Timer des Absenders ist abgelaufen. Der Absender entscheidet das selbst, im Moment des
echten Endes: Ein Timer, der zuletzt **lief**, verschwindet (Samsung entfernt die
Countdown-Benachrichtigung oder ersetzt sie durch die Klingel-Benachrichtigung, bzw. die
Timer-App der Watch zeigt 00:00), und seine Endzeit liegt zwischen 5 s in der Zukunft und 3 min
in der Vergangenheit (`TimerMirror.endedNaturally`). Verschwindet ein Timer früher, wurde er
abgebrochen; dann wird nichts gesendet.

| Feld | Typ | Bedeutung |
|---|---|---|
| `source` | `"phone"` / `"watch"` | Absendergerät |
| `label` | String | Timername, leer wenn unbekannt |
| `endEpochMs` | Long | Endzeit des Timers (Wanduhr des Absenders) |
| `detectedAtEpochMs` | Long | Zeitpunkt der Erkennung |
| `dismissed` | Boolean | Nur Watch: `true` = der klingelnde Timer wurde beendet; das Handy entfernt seine Ablauf-Meldung |

`dismiss` (Befehl) beendet einen klingelnden Watch-Timer: erst eine passende Aktion der
Samsung-Benachrichtigung (Verwerfen, Schließen, Stopp, Beenden), sonst per Bedienungshilfe eine
Schaltfläche bzw. `ACTION_DISMISS` des Klingel-Bildschirms. Die Timer-App wird dafür nicht
geöffnet. Sind danach alle Samsung-Benachrichtigungen des klingelnden Timers weg, sendet die Watch
`/timer/ended` mit `dismissed: true`.

Die Watch kann dasselbe Ende aus Benachrichtigung und Oberfläche melden. Absender und Empfänger
verwerfen Wiederholungen (gleicher Name, Endzeit ±10 s, `TimerMirror.isSameEnd`).

## `/timer/command`

Nutzdaten sind der reine Befehl als Text, **kein JSON**: `pause`, `resume` oder `cancel`.
Andere Werte werden mit `invalid_command` beantwortet.

## `/timer/command/result`

Antwort direkt nach dem Ausführungsversuch.

| Feld | Bedeutung |
|---|---|
| `command` | Befehl |
| `status` | Ergebnis, siehe Tabelle |
| `action` | Beschriftung bzw. Ressourcen-ID des ausgelösten Elements |
| `method` | `notification_action`, `remote_views_pending_intent` oder `accessibility_node_action_click` |
| `actionFound`, `pendingIntentSent` | Boolesche Kurzfassung |
| `launchMethod` | Nur Watch-Accessibility nach Öffnen der App: `notification_content_intent`, `package_launch_intent` oder `package_launch_intent_fallback` |
| `detail` | Menschlich lesbare Erläuterung |
| `time` | Zeitpunkt |

| `status` | Bedeutung |
|---|---|
| `pending_intent_sent` | Samsung-Aktion ausgelöst; Wirkung wird anschließend geprüft |
| `accessibility_click_performed` | Watch: Klick vom System angenommen; Wirkung wird geprüft |
| `accessibility_click_rejected` | Watch: Klick vom System abgelehnt |
| `no_action` | Keine passende aktuelle Aktion (und auf der Watch kein Accessibility-Ergebnis) |
| `stale_action` | Nur veraltete Aktionen (älter als 10 Minuten) vorhanden |
| `send_failed` / `error` | Auslösen der Aktion warf eine Exception |
| `invalid_command` | Unbekannter Befehl |
| `accessibility_service_unavailable` | Watch: Accessibility-Dienst nicht verbunden |
| `accessibility_window_unavailable` | Watch: Samsung-Timer-Fenster nicht verfügbar |
| `accessibility_control_not_found` / `_not_clickable` | Watch: Steuerelement fehlt bzw. ist nicht klickbar |
| `accessibility_main_thread_timeout` / `_unavailable`, `accessibility_result_missing` | Watch: interner Ausführungsfehler |
| `timer_launch_failed` | Watch: Samsung-Timer-App ließ sich nicht öffnen |
| `timer_window_open_timeout` | Watch: App geöffnet, Fenster aber nicht rechtzeitig verfügbar |

## `/timer/command/state`

Nach `pending_intent_sent` oder `accessibility_click_performed` beobachtet das ausführende Gerät
den Samsung-Zustand (Watch 4 s, Phone 5 s). Die Watch wertet dafür sowohl die
Samsung-Benachrichtigung als auch die vom Accessibility-Dienst gelesene Timer-Oberfläche aus,
weil Samsung die Benachrichtigung nach „Fortsetzen“ oft nicht aktualisiert.

| `status` | Bedeutung |
|---|---|
| `state_changed` | Erwarteter Wechsel beobachtet (Pause: läuft → pausiert; Fortsetzen: umgekehrt; Abbrechen: Benachrichtigung entfernt) |
| `no_state_change_observed` | Kein eindeutiger Wechsel beobachtet. Das beweist nicht, dass der Befehl wirkungslos war. |
| `verification_unavailable` | Phone: Ausgangszustand war unbekannt |
| `superseded` | Ein neuer Befehl hat die Prüfung abgelöst |

Felder: `command`, `status`, `verificationSource`, `detail`, `time`. `verificationSource` ist
auf dem Phone `notification_action_labels`, auf der Watch `samsung_notification` oder
`accessibility_timer_ui` (bei fehlender Bestätigung `unavailable`).

## Sendestatus in der Oberfläche

Die sendende App zeigt bis zur Antwort einen lokalen Status: `sending`, `sent_to_watch` /
`sent_to_phone`, `no_watch_connected` / `no_phone_connected`, `send_failed`,
`connection_lookup_failed`.

## Diagnosenachrichten

### `/diagnostics/control` (Phone → Watch)

```json
{ "operation": "start", "sessionId": "phone-1765400000000",
  "phoneSentEpochMs": 1765400000000, "phoneElapsedRealtimeMs": 123456789 }
```

`operation` ist `start` oder `stop`. Ein wiederholtes `start` derselben Sitzung wird nur erneut
bestätigt. Ein wiederholtes `stop` sendet den gespeicherten Bericht erneut, solange er nicht
bestätigt ist.

### `/diagnostics/watch/status` (Watch → Phone)

```json
{ "sessionId": "phone-…", "status": "recording",
  "watchEpochMs": 1765400000123, "watchElapsedRealtimeMs": 98765432 }
```

Das Handy berechnet daraus den Zeitabgleich, siehe [DIAGNOSE.md](DIAGNOSE.md#zeitabgleich).

### `/diagnostics/watch/final` (Watch → Phone)

Einzelne Nachricht, höchstens 40 KiB:

| Feld | Inhalt |
|---|---|
| `sessionId` | Sitzung |
| `device`, `android`, `appVersion`, `appVersionCode` | Watch-Angaben |
| `notificationListenerAccess`, `accessibilityObserverEnabled` | Berechtigungen |
| `accessibilityObserverSnapshot` | Gekürzter letzter Accessibility-Snapshot |
| `events` | Letzte bis zu 40 Ereignisse (Texte gekürzt) |
| `eventsDropped`, `eventsTruncatedForTransfer` | Verworfene bzw. für den Transport weggelassene Ereignisse |
| `watchSessionMatched` | `false`, wenn die Watch keine passende Sitzung hatte und den Rollpuffer schickt |
| `createdAtEpochMs` | Erstellzeit |

### `/diagnostics/watch/ack` (Phone → Watch)

```json
{ "sessionId": "phone-…", "status": "received" }
```

Wird erst gesendet, nachdem das Handy den Bericht dauerhaft gespeichert hat.
