# Changelog

All notable changes to Galaxy Timer Sync. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), the version numbers
[Semantic Versioning](https://semver.org/). Entries up to 1.0.1 are in German.

The release workflow uses the section of each version as the release note. Sections must
therefore carry exactly the heading `## [x.y.z]`.

## [Unreleased]

## [1.2.0] – 2026-12-14

> Pre-release. A permanent error log on phone and watch, copied at any time without starting
> a recording, at no extra battery cost.

### Added

- Permanent error log on phone and watch. Every diagnostic event is kept for 7 days (at most
  1000 entries on the phone, 500 on the watch), also without starting a diagnostic recording.
  *Diagnostics → Copy log (phone + watch)* copies both logs as one timeline, problems first;
  the watch sends its log only at that moment. Each entry is info, warning or error, and the
  diagnostics screen counts errors and warnings of the last 7 days.
- Crashes are recorded in the permanent log (exception and first stack frames).

### Changed

- The log costs no extra battery: it writes only where the app is awake anyway, the same event
  repeated within a minute counts up one entry, and old entries are removed every 50 entries.

## [1.1.10] – 2026-12-12

> Pre-release. The status bar chip's padding sits at the end and follows the font in use; the
> card no longer shows "2…" when opened.

### Changed

- Phone: the width padding of the status bar chip now sits entirely at the end of the
  remaining time. The digits are no longer spread apart (1.1.8) and there is no gap before the
  colon (1.1.9). An invisible word joiner at the end keeps the padding from being trimmed. The
  chip still keeps its width within about 1 px.
- Phone: the chip padding follows the font the status bar uses. With a font style of your own
  (Samsung settings → Font style) it is measured in that font, otherwise in Samsung's system
  font; a font whose digits all have one width, such as Roboto, gets no padding. A change of
  the font style applies without restarting the app. The diagnostics button "Chip width" can
  also force the Samsung font or the app font, and "Compare notifications" shows which font
  was chosen.

### Fixed

- Phone: opening the card from the status bar chip briefly showed "2…" instead of the remaining
  time. The card's clock no longer cuts its text short with an ellipsis.

## [1.1.9] – 2026-12-12

> Pre-release. The status bar chip's width is fine-tuned to about 1 px; test version before
> 2.0.0.

### Changed

- Phone: the status bar chip's width is fine-tuned. The narrowest space is wider than the
  difference between two digits, so the chip still varied by up to half a space. A mix of
  spaces of different widths before the colon now keeps it within about 1 px. The measuring
  font is looked up as the family "sec" first (OneUISans on One UI 8).

## [1.1.8] – 2026-12-12

> Pre-release. The status bar chip text is measured in Samsung's system font, so the padding
> per digit actually applies.

### Fixed

- Phone: the chip text is now measured in Samsung's system font (SamsungOne), which the status
  bar uses. 1.1.6 and 1.1.7 measured in the app's default font Roboto, whose digits all have
  the same width, so nothing was ever padded and the chip kept changing width. (The reason
  given in 1.1.7, trimmed padding, was wrong.)
- Phone diagnostics: "Compare notifications" names the measuring font and lists Samsung's
  font files.

## [1.1.7] – 2026-12-12

> Pre-release. The status bar chip pads every digit to one width; the diagnostics can switch
> the width compensation.

### Fixed

- Phone: the status bar chip of the Samsung card really keeps one width now. 1.1.6 padded only
  the ends of the remaining time, and One UI apparently trims that padding away. Now every
  narrower digit gets hair spaces on both sides, like digits of equal width.

### Added

- Phone diagnostics: button "Chip width" switches between padding per digit (default), Unicode
  monospace digits and no compensation. "Compare notifications" also copies the measured digit
  widths (`chipFont`).

## [1.1.6] – 2026-12-12

> Pre-release. The status bar chip keeps one width, and commands from the phone reach the
> watch while its screen is off.

### Fixed

- Phone: the status bar chip of the Samsung card keeps one width. The system font's digits
  differ in width, so the chip grew and shrank every second and the icons to its right
  appeared and disappeared. The remaining time is now padded with hair spaces to the width of
  its widest digits.
- Watch: a command from the phone (cancel, pause, resume) now takes effect while the watch
  screen is off. Before, it only happened once the screen was turned on. The watch turns its
  screen on briefly for such a command (new permissions `WAKE_LOCK` and `TURN_SCREEN_ON`; the
  ADB setup also allows the `TURN_SCREEN_ON` app operation). The diagnostic report records it
  as `screen_woken`.

## [1.1.5] – 2026-12-12

> Pre-release. With the Samsung card the status bar chip shows the remaining time to the
> second; the card is on for everyone on Samsung phones.

### Fixed

- Samsung card (default): the status bar chip showed only an hourglass. With Samsung's card One
  UI always draws the chip itself and shows nothing but its fixed text, so the app now writes the
  remaining time to the second there and posts it again every second while the screen is on.
  The chip is blue like Android's own. The lock screen Now Bar keeps Samsung's ticking card.
- The Samsung card in the Now Bar did not become the default for users who had tried the
  experimental switch and left it off: the old setting was kept. The setting now has a new key,
  so the card is on for everyone on Samsung phones until switched off again.

## [1.1.4] – 2026-12-12

> Pre-release. New app icon; on Samsung phones the watch timer shows Samsung's card in the Now
> Bar and Android's ticking chip in the status bar by default.

### Changed

- Samsung phones: the Samsung timer card is now on by default and renamed "Samsung timer card in
  the Now Bar". It only shapes the Now Bar (large ticking remaining time with a pause button);
  the status bar chip stays Android's Live Update chip with the exact ticking remaining time.
  The earlier variants stay available in the diagnostics as A, B and C for comparison. With the
  card on, the notification title is the timer name again.

- New app icon: the hourglass inside two orange sync arrows on navy, so it no longer looks like
  Samsung's own timer icon. The themed (monochrome) icon follows the same shape.

## [1.1.3] – 2026-12-12

> Pre-release. Test variants for the Samsung timer card, to find out how the status bar chip
> ticks; the chip shows the remaining minutes meanwhile.

### Added

- Diagnostics (Samsung phones): button "Samsung card: A/B/C" switches between three test
  variants of the Samsung timer card, to find which one makes the status bar chip tick:
  A = default (Live Update, MetricStyle, remaining minutes as chip text), B = like Samsung
  Clock (no Live Update request, no MetricStyle, no chip text), C = Live Update without
  MetricStyle and chip text.
- "Compare notifications (Now Bar)" also lists the layout and, where Android allows it, the
  recorded calls of RemoteViews such as Samsung's chronometer.

### Fixed

- Samsung timer card (experimental): since 1.1.2 the status bar chip showed only the hourglass.
  It now shows the remaining minutes ("28 min"), updated once a minute.

## [1.1.2] – 2026-12-12

> Pre-release. Fixes the display of the watch timer in the phone's status bar chip and Now Bar.

### Fixed

- The watch timer in the phone's Now Bar on the lock screen showed Samsung's set duration
  (e.g. "33 min") as its title, which looked like a remaining time that never updated. A set
  duration no longer counts as a timer name, and while the timer runs the title shows the
  remaining minutes ("28 min left"), updated once a minute.
- Samsung timer card (experimental): the status bar chip showed the end time (e.g. "18:01")
  instead of the ticking remaining time. The card no longer sets a chip text while the timer
  runs. Its Now Bar title is the timer name again, since the Now Bar shows the ticking clock.

## [1.1.1] – 2026-12-12

> Pre-release. Cancelling a phone timer from the watch now also ends the mirror on the watch
> right away.

### Fixed

- Cancelling a phone timer from the watch stopped it on the phone, but the watch kept showing
  it for up to half a minute. When Samsung Clock came to the front at the same moment, the phone
  app took the removed notification for a timer hidden by the open Clock app and kept mirroring
  it. A notification that goes away within 10 s after a cancel sent by the app now always counts
  as cancelled.
- The empty timer tab of Samsung Clock with its presets was read as "several timers", so a
  hidden timer was only dropped after leaving the Clock app. It is now recognised as "no timer".
- A cancel from the watch was confirmed too early when Samsung only updated its group summary.

## [1.1.0] – 2026-12-12

> Pre-release. The apps speak English unless the system language is German, the documentation
> is in English, and the project is licensed under the GNU GPL v3.0.

### Added

- English user interface. Both apps show English menus, buttons and notifications unless the
  system language is German; then they stay German. On Android 13 and newer the language can
  also be set per app (Settings → Apps → Galaxy Timer Sync → Language). Diagnostic log entries
  and the diagnostic report stay German.
- License: GNU General Public License v3.0 (`LICENSE`).

### Changed

- README and documentation are in English. The files in `docs/` were renamed:
  `ARCHITECTURE.md`, `DIAGNOSTICS.md`, `SETUP.md`, `DEVELOPMENT.md`, `HARDWARE_TEST.md`,
  `PROTOCOL.md`.
- Release notes created by the release workflow are in English.

## [1.0.1] – 2026-12-11

> Vorabversion. Behebt die Steuerung des Uhr-Timers vom Handy aus, wenn die Anzeige auf dem
> Handy veraltet war. Der Updater bietet auch Vorabversionen an.

### Behoben

- Pause/Abbrechen vom Handy für den Uhr-Timer ging ins Leere, wenn auf der Uhr keine
  Samsung-Timer-Benachrichtigung mit Aktionen da war: Die Watch-App öffnete die Samsung-Timer-App
  mit `FLAG_ACTIVITY_CLEAR_TOP`, das den Bildschirm des laufenden Timers schloss. Die App stand
  dann auf den Vorlagen, ohne Pause- oder Abbrechen-Knopf. Jetzt öffnet sie die App wie ein Tipp
  auf das App-Symbol, der laufende Timer bleibt sichtbar. Die Diagnose nennt zusätzlich, wie
  viele Samsung-Timer-Benachrichtigungen und Aktionen die Uhr gerade sieht.
- Das Handy zeigte einen Uhr-Timer weiter als laufend an, obwohl er auf der Uhr längst beendet
  war; Pause und Abbrechen liefen dann ins Leere. Zeigt die Samsung-Timer-App auf der Uhr ihre
  Vorlagen und gibt es keine Samsung-Timer-Benachrichtigung, meldet die Watch-App dem Handy jetzt
  „kein Timer“, und die Anzeige verschwindet. Ein Befehl in diesem Zustand meldet „Auf der Watch
  läuft kein Timer mehr“ statt einer Zeitüberschreitung.

## [1.0.0] – 2026-12-11

> Erste Vollversion. Sync von Samsung-Timern zwischen Handy und Galaxy Watch in beide Richtungen,
> Einrichtung der Uhr per WLAN ohne Computer, Now Bar und Statusleisten-Chip auf dem Handy. Ab
> jetzt gelten Protokoll und Verhalten als stabil; Änderungen daran werden im Changelog als
> solche markiert.

### Hinzugefügt

- Diagnose (Handy): „Benachrichtigungen vergleichen (Now Bar)“ kopiert Samsungs eigene
  Timer-Benachrichtigungen und die der App nebeneinander, mit Symbolen, Farbe, Aktionen und allen
  Extras. Grundlage, um Now Bar und Statusleisten-Chip an die Samsung-Uhr-App anzugleichen.

### Geändert

- *Uhr per WLAN einrichten:* Antwortet die Uhr nicht (Zeitüberschreitung, oft direkt nach dem
  Einschalten von „Debugging über WLAN“), steht statt „SocketTimeoutException“ ein Hinweis, den
  Bildschirm der Uhr anzulassen und es erneut zu versuchen.
- *Uhr per WLAN einrichten:* Gekoppelt wird nur noch mit der Schaltfläche „Koppeln“, nicht mehr
  automatisch nach der sechsten Ziffer.
- *Uhr per WLAN einrichten:* Neue Verbindungsanzeige oben: grün „Verbunden“ mit Modell und
  Adresse, sobald eine kurze Testverbindung zur Uhr klappt; sonst „Nicht gekoppelt“, „Uhr
  antwortet nicht“ oder „Keine Verbindung“. Antippen prüft erneut.
- *Samsung-Timerkarte (experimentell):* Der Statusleisten-Chip bekommt einen einfarbigen grauen
  Grund mit weißer Sanduhr statt durchsichtig. Die Now Bar zeigt die weiße Sanduhr statt des
  bunten App-Symbols und die Aktionen als Symbol-Knöpfe (Pause/Fortsetzen), damit der Inhalt
  nicht mehr links in einer halb leeren Leiste klebt. Die Aktionen der Benachrichtigung haben
  eigene Symbole (Pause, Fortsetzen, Abbrechen).

### Behoben

- *Uhr per WLAN einrichten:* Der Hinweis im Codefeld war abgeschnitten und weit gesperrt. Er heißt
  jetzt kurz „6 Ziffern“ mit eigener Beschriftung darüber; die weite Sperrung gilt nur noch für
  die eingegebenen Ziffern.

## [0.1.14] – 2026-12-11

> Handy und Watch beide auf 0.1.14 aktualisieren. Die Watch geht jetzt auch ohne Computer:
> Handy-App → *Einstellungen → Uhr per WLAN einrichten*.

### Hinzugefügt

- **Uhr per WLAN einrichten, ohne Computer:** *Einstellungen → Uhr-App*. Die Handy-App findet
  die Uhr über „Debugging über WLAN“ selbst im WLAN (mDNS, wie `adb pair`); nur der
  sechsstellige Kopplungscode wird eingegeben. „Alles einrichten“ installiert die neueste
  Watch-App und setzt Benachrichtigungszugriff, Bedienungshilfe und Akku-Ausnahme auf der Uhr.
  Die Kopplung bleibt für spätere Updates gespeichert. Eigene Implementierung von Kopplung
  (SPAKE2, TLS 1.3) und ADB-Protokoll, keine zusätzliche Bibliothek.

### Behoben

- „Nicht pausieren, wenn ungenutzt“ meldete fälschlich „An“, obwohl Android die App gar nicht
  pausiert: Ab Android 13 sind Apps mit Benachrichtigungszugriff oder Bedienungshilfe davon
  ausgenommen, und der Schalter in der App-Info ist ausgegraut. Die App erkennt das jetzt und
  zeigt „Geschützt“; die Startseite verlangt dafür keine Einrichtung mehr.
- Watch: Der Fortschrittsbalken beim Update blieb leer, obwohl die Prozentangabe weiterlief.
- Watch: Akku „eingeschränkt · tippen“ führte nirgendwohin, und „Pausieren, wenn ungenutzt“
  öffnete eine App-Info ohne diese Einstellung. Wear OS hat beide Einstellungen nicht. Die Watch
  zeigt den Akku jetzt nur als Hinweis (dort nicht nötig) und verlangt ihn nicht mehr für
  „Hintergrund absichern“.
- Nach Abbrechen meldete die Steuerung manchmal „Keine Reaktion erkannt – bitte erneut versuchen“,
  obwohl der Timer weg war: Bestätigt wurde nur, wenn danach gar keine Timer-Benachrichtigung
  mehr übrig war. Blieb Samsungs Klingel-Meldung oder ein zweiter Timer, lief die Prüfung ab.
  Jetzt bestätigt jede nach Abbrechen entfernte Timer-Benachrichtigung den Befehl.

### Geändert

- Watch: Die Startseite zeigt „Einrichtung prüfen“ nur noch bei fehlender Berechtigung. Hinweise
  zum Hintergrund stehen nur in den Einstellungen.

## [0.1.13] – 2026-12-11

> Handy und Watch beide auf 0.1.13 aktualisieren (neuer Befehl „Beenden“). Optional auf dem
> Handy die Bedienungshilfe „Samsung-Uhr lesen“ einschalten und in beiden Apps unter
> *Hintergrund* den Akku auf „Nicht eingeschränkt“ stellen.

### Hinzugefügt

- **Klingelnden Uhr-Timer vom Handy beenden:** „Uhr-Timer abgelaufen“ hat die Taste „Beenden“.
  Die Uhr stoppt das Klingeln über Samsungs Benachrichtigung oder die Bedienungshilfe. Wird der
  Timer auf der Uhr gestoppt, verschwindet die Meldung auch vom Handy.

- **Hintergrund absichern:** Beide Apps prüfen, ob der Akku „Nicht eingeschränkt“ ist und
  Android die App bei Nichtnutzung pausieren darf, und führen direkt in die Einstellung. Die
  Startseite weist darauf hin. So reagiert die App auch nach Tagen ohne Öffnen.
- **Selbstheilung des Benachrichtigungszugriffs:** Trennt Android ihn, fordert die App ihn sofort
  neu an, und erneut bei jeder Nachricht des anderen Geräts oder beim Öffnen der App. Diagnose,
  Startseite und Einstellungen zeigen „erteilt, aber nicht verbunden“.

- **Restzeit groß in Now Bar und Statusleiste (Android 17):** Die Spiegel-Benachrichtigung des
  Handys nutzt Androids Timer-Vorlage `MetricStyle`. Das System zeigt die Restzeit tickend in
  Benachrichtigung, Statusleisten-Chip, Sperrbildschirm und Now Bar.
- **Samsung-Uhr-App geöffnet:** Optionale Bedienungshilfe „Samsung-Uhr lesen“ auf dem Handy.
  Solange die Uhr-App offen ist (Samsung blendet dann seine Timer-Benachrichtigung aus), liest
  sie die Restzeit aus der App; die Watch verliert den Timer nicht mehr, und Pause, Fortsetzen
  und Abbrechen der Watch werden in der offenen App getippt.

### Behoben

- Nach Pause auf der Watch zeigte sie für einen Handy-Timer immer wieder die eingestellte Dauer
  (z. B. 21:10) statt der Restzeit. Ursache: Samsungs Text „21 min, 10 s / 16:22“ ist Dauer und
  Endzeit, nicht die Restzeit. Das Handy berechnet die Restzeit jetzt aus Start, Pause und
  Fortsetzen und prüft sie gegen die angezeigte Endzeit.

## [0.1.12] – 2026-12-11

> Handy und Watch beide auf 0.1.12 aktualisieren: Die Meldung bei Timerende und die Anzeige
> mehrerer Timer brauchen die neue Version auf beiden Seiten (Protokolländerung).

### Hinzugefügt

- **Startseite wie die Samsung-Timer-App** auf Handy und Watch: der Timer des anderen Geräts mit
  Name, großer Restzeit, Endzeit, Pause/Fortsetzen und Abbrechen. Ein Tipp auf die
  Benachrichtigung bzw. den Now-Bar-Eintrag öffnet genau diese Ansicht. Berechtigungen,
  Schalter, Updates und Diagnose liegen unter „Einstellungen“ ganz unten; fehlt eine
  Berechtigung, erscheint auf der Startseite der Hinweis „Einrichtung unvollständig“.
- Kurze Rückmeldung unter den Steuerknöpfen, wenn ein Befehl unterwegs ist oder nicht ankommt.
- Die Spiegel-Benachrichtigung nennt die Endzeit („endet um 14:32“).
- **Meldung bei Timerende:** Läuft ein Timer auf dem anderen Gerät ab, erscheint „Uhr-Timer
  abgelaufen“ bzw. „Handy-Timer abgelaufen“ mit Ton (Handy) bzw. Vibration (Watch). Ausgelöst wird
  sie vom echten Ende auf dem anderen Gerät, nicht von einer eigenen Rechnung. Abschaltbar unter
  Einstellungen.
- **Mehrere Handy-Timer:** Die Watch zeigt den zuletzt gestarteten (sonst den als Nächstes
  endenden) und „+N weitere Timer“. Das Ende jedes Timers wird gemeldet.
- **Samsung-Timerkarte (experimentell):** Schalter in den Handy-Einstellungen (nur auf
  Samsung-Handys, Standard aus). Fragt One UI nach der Karte der Samsung-Uhr-App mit großer,
  laufender Restzeit. Samsung zeigt sie eventuell nur für freigegebene Apps.

### Geändert

- Spiegel-Benachrichtigung und Handy-Startseite ordnen die Knöpfe wie Samsung an: Abbrechen
  links, Pause/Fortsetzen rechts. Titel ist der Timername (sonst „Uhr-Timer“).
- **Neues Symbol:** Sanduhr mit orangem Sand im bisherigen blauen Stil statt Stoppuhr; auch in
  Statusleiste, Now Bar und als Designsymbol.
- **Energie:** Handy und Watch senden den Timerzustand nur noch, wenn sich die Anzeige auf der
  Gegenseite ändern würde, statt bei jeder Samsung-Aktualisierung. Der Accessibility-Dienst der
  Watch wertet die sekündlichen Inhaltsänderungen der Timer-App höchstens alle 0,9 s aus, sendet
  nicht mehr jede Sekunde ans Handy und schreibt seinen Schnappschuss nur bei Zustandsänderungen
  oder alle 30 s asynchron. Die Watch-App prüft Berechtigungen nur beim Öffnen und bereitet
  Diagnosedaten nur im Diagnose-Bildschirm auf.

### Behoben

- Wurde ein Handy-Timer in der Samsung-Uhr-App beendet, lief die Spiegelung auf der Watch weiter,
  bis die Uhr-App erneut geöffnet wurde. Ursache: Eine übrig gebliebene Samsung-Benachrichtigung
  ohne Timerdaten galt als „noch aktiver Timer“. Jetzt zählen nur Benachrichtigungen mit
  Timerzustand; ist keine mehr da, meldet das Handy sofort „kein Timer“, auch beim Neustart des
  Listeners.
- Die Spiegel-Benachrichtigung erschien teils erst, nachdem die App geöffnet wurde. Der
  Timerzustand des anderen Geräts kam nur bei laufendem App-Prozess an. Jetzt ist der Pfad im
  Manifest angemeldet; Google Play Services startet die App dafür bei Bedarf.

## [0.1.11] – 2026-12-11

> Handy und Watch beide auf 0.1.11 aktualisieren: Die Spiegel-Benachrichtigung braucht die
> neue Version auf beiden Seiten. Nach dem Update fragen beide Apps einmal nach der
> Berechtigung für Benachrichtigungen.

### Hinzugefügt

- Fortschrittsanzeige beim Update-Download auf Handy und Watch (Balken, Prozent und MB).
  Der Bildschirm bleibt währenddessen an.
- Watch lädt Updates über WLAN, wenn ein gespeichertes Netz verfügbar ist, statt über den
  langsamen Bluetooth-Proxy des Handys; ohne WLAN wie bisher über die Handyverbindung.

- **Spiegel-Benachrichtigung:** Ein Timer auf einem Gerät erscheint auf dem anderen als eigene,
  live zählende Benachrichtigung mit Pause/Fortsetzen bzw. Abbrechen. Auf dem Handy beantragt
  sie die Darstellung als Android-16-Live-Update (Samsung Now Bar), auf der Watch erscheint sie
  als Ongoing Activity. Beide Apps fragen nach der Benachrichtigungs-Berechtigung und haben einen
  Schalter zum Abschalten.
- Neues App-Symbol für Handy und Watch: flache Stoppuhr in Blau mit oranger Restzeit, als
  Adaptive Icon mit Variante für Designsymbole.

- **Neue Menüstruktur:** Das Hauptmenü beider Apps zeigt nur noch Kurzstatus, Berechtigungen mit
  Prüfung (grün/fehlt, Tipp führt zur passenden Einstellung), die Einstellungen und Updates. Alle
  Rohdaten, die Test-Steuerung und die Diagnoseaufzeichnung liegen im eigenen Menü „Diagnose“.
- **Watch-App für runde Displays:** neu aufgebaut mit Compose for Wear OS (Material 3). Die Liste
  verkleinert Einträge am Rand, statt Text oben und unten abzuschneiden; Scroll-Anzeige,
  Lünette und Wischen zum Zurück werden unterstützt. Fehlt der Benachrichtigungszugriff, zeigt
  die Uhr den nötigen ADB-Befehl an.

### Geändert

- Die Watch-APK wird mit R8 verkleinert (ohne Umbenennung der Klassen): rund 2,8 MB statt 22 MB
  mit Compose, damit Updates über die Handyverbindung schnell bleiben.
- Handy-App: Die Darstellung der Systemleisten wird erst nach dem Aufbau des Fensters gesetzt;
  vorher konnte `getInsetsController()` je nach Gerät eine Ausnahme werfen.
- App-Schaltflächen und Benachrichtigungsaktionen senden Befehle über einen gemeinsamen Weg
  (`TimerCommandSender`); die Diagnose nennt jetzt die Quelle („Steuerung gedrückt (Handy-App)“,
  „(Benachrichtigung)“).
- Ein zweiter Tipp auf „Nach Updates suchen“ startet keine parallele Prüfung mehr.
- Ein unvollständiger Download wird erkannt und nicht installiert.
- Kompakter Diagnosebericht kürzt Ereignistexte erst nach 110 statt 75 Zeichen, damit der
  Status in der Zeile „Timer-Benachrichtigung erfasst“ lesbar bleibt.
- `Dropped` im Bericht zählt nur noch tatsächlich verlorene Ereignisse. Dass die Watch nur
  ihre neuesten 40 Ereignisse überträgt, steht getrennt dahinter („older events not sent“).
- Die erste Stopp-Anforderung an die Watch erscheint im Bericht nicht mehr als „erneut
  angefordert“.

### Behoben

- Watch: Befehle vom Handy wurden oft als `no_state_change_observed` gemeldet, obwohl der
  Timer reagiert hatte. Die Prüfung wertete nur die Samsung-Benachrichtigung aus, die nach
  „Fortsetzen“ häufig nicht aktualisiert wird; jetzt zählt auch die vom Accessibility-Dienst
  beobachtete Timer-Oberfläche. Ein schnell folgender Befehl beendet die laufende Prüfung
  sichtbar als `superseded`.
- Handy: Die Gruppenzusammenfassung von Samsung Clock (ohne Aktionen) wurde wie ein Timer
  behandelt. Dadurch erhielt die Watch kurzzeitig `Status=unknown`, und je nach Reihenfolge
  konnte die Zusammenfassung den richtigen Zustand überschreiben.

## [0.1.10] – 2026-12-10

> Phone und Watch müssen beide auf 0.1.10 aktualisiert werden: Die Diagnoseübertragung
> ist nicht mit 0.1.9 kompatibel.

### Hinzugefügt

- Handy erkennt pausierte Samsung-Timer an den angebotenen Benachrichtigungsaktionen
  (Pause bzw. Fortsetzen) und überträgt `status` und `timerChronometerRunning` an die Watch.
- Pausierte Timer werden auf Handy und Watch mit stehender Restzeit angezeigt.
- Erkannte Timerzustände der Watch werden in der Watch-App angezeigt (auch „pausiert“) und
  beim Handy als `timerStatus` mitgeliefert.
- Unit-Tests für Timerlogik, Versionsvergleich, Accessibility-Auswertung und den
  kompakten Diagnosebericht (37 Tests).

### Geändert

- Diagnoseübertragung der Watch als einzelne, bestätigte Nachricht statt Blockübertragung
  (nicht kompatibel mit 0.1.9).
- Kompakter Diagnosebericht „DIAGNOSE KOMPAKT v2“ mit zusammengefassten Wiederholungen.
- Diagnose protokolliert nur noch Zustandsänderungen: Accessibility-Beobachtungen,
  Benachrichtigungs-Updates, RemoteViews-Aktionen und empfangene Handy-Zustände erzeugen
  kein Ereignis pro Sekunde mehr. Bisher verdrängten diese Ereignisse die Steuerereignisse
  aus dem begrenzten Sitzungspuffer.
- Updater lädt die APK nur noch, wenn das neueste Release-Tag tatsächlich neuer ist.
- Einheitlicher App-Name „Galaxy Timer Sync“.
- Release-APKs sind jetzt echte Release-Builds (bisher signierte Debug-Builds).
- Gemeinsames Modul `:common` statt doppelter Klassen in Phone und Watch.
- Build-Tools fest auf 35.0.0 (wie in CI installiert).

### Behoben

- Handy: Die Restzeit aus einem Countdown-Chronometer der Benachrichtigung wurde mit der
  falschen Uhr berechnet (`elapsedRealtime` statt Wanduhrzeit).
- Handy: Samsung-Angaben wie `1 Std. 5 Min.` wurden nicht als Stunden erkannt.
- Die Beschreibung des Accessibility-Dienstes behauptete, er führe keine Klicks aus.

## [0.1.9] – 2026-12-10

### Hinzugefügt

- Fernsteuerung des Watch-Timers auch bei geschlossener Samsung-Timer-App: Der
  Accessibility-Dienst öffnet die Timer-Ansicht über den Benachrichtigungs-Intent bzw. die
  Startaktivität und klickt danach die passende Schaltfläche.

## [0.1.8] – 2026-12-10

### Hinzugefügt

- Accessibility-Fallback: Fehlen passende Benachrichtigungsaktionen, klickt der Dienst
  Pause/Fortsetzen/Abbrechen gezielt in der geöffneten Samsung-Timer-App.

## [0.1.7] – 2026-12-10

### Hinzugefügt

- CI-Workflow für Kompilierung und Unit-Tests.
- Technische Dokumentation.

## [0.1.6] – 2026-12-09

### Geändert

- Genauere Rückmeldungen der Fernsteuerung (Aktion gefunden vs. PendingIntent gesendet,
  Zustandsprüfung, veraltete Aktionen).

## [0.1.5] und älter

Frühe Prototypen; siehe Git-Historie.

[Unreleased]: https://github.com/kimlca/GalaxyTimerSync/compare/v1.2.0...HEAD
[1.2.0]: https://github.com/kimlca/GalaxyTimerSync/compare/v1.1.10...v1.2.0
[1.1.10]: https://github.com/kimlca/GalaxyTimerSync/compare/v1.1.9...v1.1.10
[1.1.9]: https://github.com/kimlca/GalaxyTimerSync/compare/v1.1.8...v1.1.9
[1.1.8]: https://github.com/kimlca/GalaxyTimerSync/compare/v1.1.7...v1.1.8
[1.1.7]: https://github.com/kimlca/GalaxyTimerSync/compare/v1.1.6...v1.1.7
[1.1.6]: https://github.com/kimlca/GalaxyTimerSync/compare/v1.1.5...v1.1.6
[1.1.5]: https://github.com/kimlca/GalaxyTimerSync/compare/v1.1.4...v1.1.5
[1.1.4]: https://github.com/kimlca/GalaxyTimerSync/compare/v1.1.3...v1.1.4
[1.1.3]: https://github.com/kimlca/GalaxyTimerSync/compare/v1.1.2...v1.1.3
[1.1.2]: https://github.com/kimlca/GalaxyTimerSync/compare/v1.1.1...v1.1.2
[1.1.1]: https://github.com/kimlca/GalaxyTimerSync/compare/v1.1.0...v1.1.1
[1.1.0]: https://github.com/kimlca/GalaxyTimerSync/compare/v1.0.1...v1.1.0
[1.0.1]: https://github.com/kimlca/GalaxyTimerSync/compare/v1.0.0...v1.0.1
[1.0.0]: https://github.com/kimlca/GalaxyTimerSync/compare/v0.1.14...v1.0.0
[0.1.14]: https://github.com/kimlca/GalaxyTimerSync/compare/v0.1.13...v0.1.14
[0.1.13]: https://github.com/kimlca/GalaxyTimerSync/compare/v0.1.12...v0.1.13
[0.1.12]: https://github.com/kimlca/GalaxyTimerSync/compare/v0.1.11...v0.1.12
[0.1.11]: https://github.com/kimlca/GalaxyTimerSync/compare/v0.1.10...v0.1.11
[0.1.10]: https://github.com/kimlca/GalaxyTimerSync/compare/v0.1.9...v0.1.10
[0.1.9]: https://github.com/kimlca/GalaxyTimerSync/compare/v0.1.8...v0.1.9
[0.1.8]: https://github.com/kimlca/GalaxyTimerSync/compare/v0.1.7...v0.1.8
[0.1.7]: https://github.com/kimlca/GalaxyTimerSync/compare/v0.1.6...v0.1.7
[0.1.6]: https://github.com/kimlca/GalaxyTimerSync/compare/v0.1.5...v0.1.6
