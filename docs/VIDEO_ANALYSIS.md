# Video-Analyse (Phase 0)

Alle Videos wurden **ohne Tonspur** ausgewertet (ffmpeg `-an`, 1 Bild/2 s, an Übergängen 2 Bilder/s).
Installierte Automate-Version laut Einstellungen → „About Automate“: **1.54.0-play**.
Persönliche Inhalte, die zufällig im Bild waren (eingehende Benachrichtigungen, Name in SMS-Texten, Geburtsdatum-Dialog), wurden bewusst **nicht** übernommen.

| # | Datei | Länge | Inhalt (Kurzfassung) |
|---|-------|-------|----------------------|
| V1 | Screenrecorder-2026-12-09-21-15-40 | 94 s | Flow „Settings finder“ und eigener Flow „Driving / Riding Notifier“ inkl. Block-Einstellungen |
| V2 | VID_20261209_212855 | 90 s | Flow-Liste, Navigationsmenü, komplette Einstellungen, Flow „App start inspect“, Editor-Menü, Variablen-Dialog, Block-Picker (Start „Apps“) |
| V3 | VID_20261209_213047 | 91 s | Block-Picker: Apps (Rest), Battery & power, Camera & sound, Concurrency, Connectivity, Content |
| V4 | VID_20261209_213300 | 91 s | Block-Picker: Content (Rest), Date & time, File & storage, Flow, General, Interface, Location, Messaging, Sensor |
| V5 | VID_20261209_213500 | 132 s | Block-Picker: Settings, Telephony; Block „Assist request“ inkl. Hilfe-Seite; „Settings finder“ erneut im Detail; Flow-Menü (Duplicate/Delete); Community |
| V6 | Screenrecorder-2026-12-09-21-48-19 | 13 s | Flow-Detailseite mit **Log**, Blöcke „Bluetooth device connect“ und „Bluetooth device pick?“ |

---

## V1 – Flows „Settings finder“ und „Driving / Riding Notifier“

### Bildschirme und Bedienschritte
1. **Block-Editor „Content changed“** (Titel, `?`-Hilfe, `SAVE`, `X`): Beschreibung „Await content change.“; Abschnitte *Input arguments* (Content URI, Checkbox „Also notify for descendants“) und *Output variables* (Feld mit Hinweistext „URI of content changed (Android 4.1+)“, Wert `uri`).
2. **Flowchart-Editor** (Toolbar: Zurück, Flow-Titel, Undo, Redo, ⋮): dunkles Punktraster, Blöcke als graue Kacheln mit Icon, Kurzbeschriftung und **Blocknummer oben links**. Runde, farbige Anschlüsse:
   - `IN` (blau, oben), `OK` (blau, unten), `GO` (blau, bei Flow beginning),
   - `YES` (grün, unten) / `NO` (rot, rechts), `FAIL` (rot, rechts, Catch failure),
   - `NEW` (lila, rechts, Fork), `DO` (orange, rechts, For each).
   - Verbindungen sind **rechtwinklig geführte Linien** in der Farbe des Quell-Anschlusses (blau, rot, lila, orange). Rückwärtskanten (Schleifen) laufen seitlich am Block vorbei.
   - Blau-runder FAB „+“ unten rechts = Block hinzufügen.
3. **Block-Editor „System setting get“**: Abschnitt *Options* mit Dropdown **Proceed** = „Immediately“ / „When changed“ (jeweils mit Erklärtext). Eingabefelder haben rechts einen **fx-Schalter**: aktiv (Ausdruck, Feld beginnt mit `=`) oder durchgestrichen (fester Wert). Beim Tippen erscheint eine **Autovervollständigung für Variablen** („categoryNum – A user declared variable.“).
4. **Toast show**: Proceed = „Immediately“ / „When shown (Android 11+)“ / „When hidden (Android 11+)“; Message (Ausdruck), Duration als Radiobuttons Short/Long.
5. **Fork**: Option „Stop new fiber when parent stops“ (Checkbox); Ausgaben „Child fiber URI“, „Parent fiber URI“.
6. **For each**: Container = Ausdruck `{"global": 0x2, "system": 0x0, "secure": 0x1}`; Ausgaben Entry value / Entry index / Dictionary key; Abschnitt *Conditions* mit Feld „Until“.
7. **Flow-Detailseite** („Flow“): Titel, Beschreibung, `STOP`/`START`, Liste **Privileges** mit Checkboxen (z. B. show notifications, ignore app hibernation, ignore battery optimizations, send and view SMS messages, recognize physical activity, read call log, read phone status and identity), „Community / RATE & REVIEW“. Toolbar: Log-Symbol, Teilen, ⋮. FAB Stift → klappt zwei Mini-FABs auf (Etikett = Eigenschaften bearbeiten, Diagramm = Flowchart bearbeiten).
8. **Call incoming**: gelbes Banner „This feature requires the following privilege: • read phone status and identity – Tap link to grant …“; Proceed = When ringing / When answered / **When missed** / When hung up; Phone number, Subscription id (Dropdown „#1 …“), Ausgaben „Caller phone number“ → `callernum`, „Used subscription id“.
9. **Physical activity**: Activities als Mehrfachauswahl-Dialog (In vehicle, On bicycle, On foot, Running, Still, Tilting, Unknown, Walking – jeweils mit Erklärung), Minimum confidence `% 50`, Detection interval `0h 2m 0s` (Dauer-Picker), Ausgaben „Current activity“ → `valActivity`, „Confidence (%)“.
10. **Expression true?**: einziges Feld *Formula* `valActivity = 1`.
11. **SMS send**: Proceed = „When sent“; Phone number `=callernum`, Subscription id `=4`, Message (mehrzeiliger fester Text), Multipart limit 100, „Hidden (deprecated)“; Ausgabe „Number of parts“.

### Testfall-Flow A: „Settings finder“ (Beispiel-Flow aus Automate)
```
[1 Flow beginning] GO→ [13 For each in {"global":0x2,"system":0x0,"secure":0x1}]
   DO→ [11 Fork]  (Entry value→categoryNum, Dictionary key→categoryName)
        NEW→ [15 Content changed content://settings/{categoryName}, notify descendants, →uri]
              OK→ [20 Failure catch]
                    OK→ [17 System setting get Category=categoryNum, Name=split(uri,"/")[-1] →value]
                          OK→ [18 Variable set message="Category: {categoryName}\nName: {split(uri,"/")[-1]}\nValue: {value}"]
                    FAIL→ [21 Variable set message="…\nInaccessible!"]
              → [14 Toast show message] → [19 Log append message] → zurück zu 15 (Schleife)
        OK→ zurück zu 13 (nächster Eintrag)
```
Erkenntnisse: String-Interpolation `{…}` in Textliteralen, Hex-Literale, Dictionary-Literale, negativer Index `[-1]`, Funktion `split`, Schleife über Fork-OK zurück zum For-each-IN, Fehlerbehandlung über *Failure catch* mit FAIL-Ausgang.

### Testfall-Flow B: „Driving / Riding Notifier“ (eigener Flow)
```
[1 Flow beginning] → [8 Call incoming, Proceed=When missed, →callernum]
  → [6 Physical activity (alle Aktivitäten, ≥50 %, Intervall 2 min) →valActivity]
  → [10 Expression true? valActivity = 1]
        YES→ [4 SMS send an callernum "Riding. Call back later. … (automated message)", SIM-ID 4] → zurück zu 8
        NO → [13 Expression true? valActivity = 0x100]
               YES→ [12 SMS send an callernum "Running . Call back later. …"] → zurück zu 8
               NO → zurück zu 8
(losgelöst, nicht verbunden: [11 Clipboard set "{valActivity}"] – offenbar Debug-Rest)
```
Erkenntnis: `valActivity` ist offenbar eine **Bitmaske** (1 = Bit 0, 0x100 = Bit 8). Das passt zu den Google-`DetectedActivity`-Konstanten IN_VEHICLE = 0 und RUNNING = 8 → Automate liefert vermutlich `1 << Typ`. **Noch zu bestätigen** (siehe RESEARCH.md, offene Fragen).

## V2 – Hauptbildschirm, Einstellungen, „App start inspect“, Block-Picker
- **Flow-Liste** („Automate“): Hamburger-Menü, Suche, Sortieren, ⋮; Einträge mit Titel + zweizeiliger Beschreibung; FAB „+“. Vorhandene Flows: `<Untitled>`, App start inspect, Daily Automate backup, Flashlight, More flows…, Settings finder, Simple condition (die meisten sind Automate-Beispielflows).
- **Navigationsmenü**: Flows, Community, Reddit ↗, Forum ↗, Settings, Help & feedback.
- **Einstellungen** (vollständig gescrollt): *Premium*; *Interface* (Notification channels, Theme, First day of week, Always edit flowchart, Lock flowchart by default, Clear defaults); *Access control* (Privileges, External storage); *Privileged & Superuser* (Privileged service start method, Restart ADB in TCP/IP mode, Forget privileged service ADB keys, Superuser shell command `su`, Authorize Superuser access); *Safety* (Outgoing call limit „Max 10 calls in 12 hours“, MMS sent limit, SMS sent limit „Max 10 SMS in 12 hours“, MMS size limit 300 KB); Run on system startup; *Account & authorization* (Google Drive / Gmail deautorisieren, Account data deletion); *Backup* (Create/Restore backup); *Workarounds* (Airplane mode, Bluetooth, Bluetooth connect, Bluetooth tethering, Clipboard, Ethernet tethering, Logcat, Power save mode, Timing accuracy, Wi-Fi, Wi-Fi hotspot – jeweils „None“); *Miscellaneous* (Google Play Services location API, Logfile size warning 10 MB, Stack size, Override voice search, Detect all types of NFC tag, Debug logging); *About*.
- **Flow „App start inspect“**: Flow beginning → Assist request („When assist requested“) → Variable set message = "• Package: …" → Dialog confirm „App start“ (YES → Clipboard set → Toast „Copied to clipboard“ → zurück; NO → zurück). Benötigtes Privileg: „act as voice assistant with access to screen content“.
- **Editor-Menü ⋮**: `Lock` (Checkbox), `Go to`, `Variables`. „Variables“ öffnet eine Liste aller Variablen des Flows (Radiobuttons; action, categories, class, data, extras, message, package, type) mit `CANCEL` / `RENAME` → **Variable flow-weit umbenennen**.
- **Block-Picker**: Vollbild mit Suchfeld „Search blocks…“, aufklappbare Kategorien, je Block Icon + Name + Kurzbeschreibung. Vollständige Liste: siehe RESEARCH.md §3.

## V3–V5 – Block-Picker vollständig durchgescrollt
Ergebnis ist die Blockliste in RESEARCH.md §3 (16 Kategorien, 419 Blöcke). Auffällig:
- Veraltete Blöcke werden **durchgestrichen** angezeigt (z. B. „Network connected?“, „Network type?“).
- Namen mit `?` sind Entscheidungsblöcke (YES/NO), andere Aktionsblöcke (OK).

## V5 – „Assist request“ und Hilfe
- Block-Editor: Title „App started“ (fester Wert), Visibility (Dropdown), 8 Ausgabevariablen (Context package, activity class, action, data URI, MIME type, Array of context categories, Dictionary with context extras, Context web URL).
- `?` öffnet eine **Hilfe-Seite pro Block** (In-App-Doku mit Abschnitten Beschreibung, Input arguments, Output variables, Hinweise zu Android-Versionen; Hyperlinks zu Begriffen wie fiber, action block, array, dictionary).
- Flow-Detail ⋮: **Duplicate**, **Delete**.

## V6 – Log und Bluetooth-Blöcke
- **Flow-Detailseite mit Log**: Abschnitt „Log (430 B)“ in Monospace, horizontal scrollbar. Zeilenformat (abgeschnitten): `<Zeit> <Level> <Fiber>@<Block>: <Text>`, z. B. `I 2@1: Flow beginning`, `I 2@2: Bluetooth device connect`, `F 2@2: java.lang.IllegalStateException: Bluetooth disabled` (rot), `I 2@2: Stopped by failure`. Level I = Info, F = Fehler (Failure).
- Erkenntnis: Ein Fehler in einem Block **beendet die Fiber** („Stopped by failure“), wenn kein *Failure catch* vorgeschaltet ist.
- Privilegien hier: connect to paired Bluetooth devices, show notifications, ignore app hibernation, ignore battery optimizations (alle gesetzt).
- **Bluetooth device connect**: gelbes Banner „This feature isn't officially supported, may not work on all devices.“; Proceed „When connected“; Button `PICK DEVICE`; Device address, Device name, Device profile (Dropdown). Im Diagramm YES/NO-Anschlüsse.
- **Bluetooth device pick?**: Device type, Paired devices (**Checkbox mit drei Zuständen**: an / aus / unbestimmt = Standard), Timeout, Notification channel, Show window (dreistufig); Ausgaben Picked device address / name / type.

## Abgeleitete UI-Anforderungen (nach Phase)
**Phase 3 (Liste/Editor):** Flow-Liste mit Suche/Sortierung; Flow-Detailseite (Start/Stop, Privilegien-Checkliste, Log, Teilen, Duplizieren, Löschen); Flowchart mit Raster, Blocknummern, farbigen Anschlüssen, rechtwinkligen Kanten, Undo/Redo, Lock, „Go to“ (Block per Nummer anspringen), Variablen umbenennen; Block-Picker mit Kategorien + Suche; Block-Editor mit Abschnitten Options/Input arguments/Output variables/Conditions, fx-Schalter pro Feld, Variablen-Autovervollständigung, Dropdowns mit Erklärtext, Mehrfachauswahl-Dialog, Dauer-Picker, dreistufige Checkboxen, Privilegien-Banner, `?`-Hilfe pro Block.
**Phase 4 (Laufzeit):** Log im Format `Zeit Level Fiber@Block: Text`, Fehler rot, „Stopped by failure“.
**Phase 2 (Engine):** Proceed-Modi pro Block; Fehler stoppt Fiber außer bei Failure catch; Fork mit Option „Stop new fiber when parent stops“; Fiber-URIs als Ausgaben.

## Unklare Stellen – bitte langsamer/gezielt aufnehmen
1. **Log-Zeilen komplett**: In V6 ist der Zeitstempel links abgeschnitten. Bitte die Log-Ansicht einmal horizontal ganz nach links scrollen und Querformat aufnehmen.
2. **Laufender Flow**: Wie sieht die Laufzeitansicht aus (aktive Fibers, hervorgehobener Block)? Bitte Video: Flow starten → im Editor zuschauen → Benachrichtigung „running fibers“ → Stoppen.
3. **Block hinzufügen und verbinden**: Wie wird ein Block platziert und wie wird eine Verbindung gezogen/gelöscht (Drag vom Anschluss? Langdruck?). Bitte langsam aufnehmen, inkl. Mehrfachauswahl, Kopieren/Einfügen, Löschen.
4. **Einstellungsfenster weiterer Blöcke** aus deinen echten Flows: „Flow beginning“, „Failure catch“, „Log append“ (teilweise gesehen), „Time await“, „Delay“, „Location at?“, „Notification show“, „Dialog confirm?“.
5. Weitere **eigene Flows**: Bisher ist nur „Driving / Riding Notifier“ eindeutig dein eigener Flow; die anderen sind Automate-Beispiele. Bitte die Flows zeigen, die du täglich nutzt.
