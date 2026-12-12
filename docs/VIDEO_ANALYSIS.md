# Video-Analyse (Phase 0, ergänzt in Phase 4)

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
| V7 | Screenrecorder-2026-12-09-23-41-53 | 69 s | *Flow beginning* im Detail (ohne IN-Anschluss), Startverknüpfung, „Bluetooth device pick?“ komplett, Detailseite mit Log und Privilegien |
| V8 | Screenrecorder-2026-12-09-23-44-03 | 126 s | Flow „Daily Automat…“: Account pick?, Fork, Time pick?, Time await, Content read, File delete, Google Drive upload; **Editor-Gesten** (Verbindung verschieben/löschen, IN-Anschluss ziehen, UNDO-Leiste) |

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

## V7 – Flow beginning, Bluetooth device pick?, Log (Phase 4)
- **Flow beginning** hat **keinen IN-Anschluss**, nur GO unten. Abschnitt *Options*: „Title“, „Parallel launch“ (Kontrollkästchen „Allow parallel launches from this block“, standardmäßig aus), „Hidden“ („Don't show in list of starting points“), Knopf `INSTALL HOME SCREEN SHORTCUT`. Dieser Knopf öffnet den Dialog „Flow start shortcut“ (Symbol und Name, Menü Default/Icon/Text icon/App resource/Image content/Image file/Style), danach die Systemfrage „Add shortcuts to Home screen“. *Output variables*: Payload, „Fiber URI (deprecated)“. Neu ist der Abschnitt **„Current values“** mit der Flow-URI (`content://…/flows/<n>/statements/<block>`).
- Kurzer Test-Flow `<Untitled>`: `[1 Flow beginning] GO→ [2 Bluetooth device connect („When BT device connect“)] YES→ [3 Bluetooth device pick? („Pick BT device“)]`; NO-Ausgänge offen.
- **Bluetooth device pick?**: Device type (lange Liste von Geräteklassen, z. B. „Audiovisual: Headphones“, „Computer: Desktop“), Paired devices (dreiwertig), Timeout, Notification channel, Show window (dreiwertig); Ausgaben Picked device address / name / type.
- **Detailseite**: Kopf „Log (430 B)“ (Größe in Byte). F-Zeilen sind ganz rot. Danach folgt eine eigene Zeile „I … Stopped by failure“. Ins Log kommt der volle Blockname („Bluetooth device connect“), während die Kachel den Kurztext zeigt. Unten rechts gibt es einen Bearbeiten-FAB (Stift). Die Toolbar zeigt Log, Teilen und ⋮. Die Privilegienliste hat Kontrollkästchen.
- Das Eigenschaften-Fenster des Flows hat zusätzlich ein Feld **Notification channel**.

**Umsetzung in 0.10.0 (Paket 6):** Beide Blöcke und die übrigen 12 Bluetooth-Blöcke sind da, ebenso der gelbe Hinweis, der Knopf PICK DEVICE, die dreistufige Paired-Checkbox und die Geräteklassen-Liste. Abweichungen: Der Hinweistext ist eigener Wortlaut; die Liste der Device profiles und die Ausgabe von Device type als Klassen-Zahl sind Annahmen (⚠ RESEARCH §18.3); der Kurztext auf der Kachel heißt „When Bluetooth connected …“ bzw. „Pick Bluetooth device“ statt „When BT device connect“ / „Pick BT device“.

## V8 – Flow „Daily Automat…“ und Editor-Gesten (Phase 4)
Testfall-Flow C (eigener Flow; Titel im Bild abgeschnitten):
```
[1 Flow beginning] GO→ [4 Account pick? „com.google“ →account] YES→ [7 Fork]
  [7] OK → [8 Time pick? →time] YES→ [9 Time await time, Exact, Awake device]
             → [10 Fork] OK→ zurück zu 9 (täglich wiederholen)
  NEW-Ausgänge von 7/10 und [11 Call outgoing? („When dialing out-call“)] OK
      → [6 Notification show „Automate backup“] YES/NO → [2 Content read content://…/backup →file]
      → [3 Google Drive upload account, file, Remote path „/“] → [5 File delete file]
(losgelöst: [12 Call])
```
Die Verbindungen wurden im Video teils umgehängt (Gesten-Demo); die Skizze zeigt den Zustand am Anfang.

Block-Einstellungen:
- **Account pick?**: Account type (Liste der Konten-Typen auf dem Gerät), Timeout, Notification channel, Show window; Ausgaben Account name, Account type.
- **Fork**: Options „Stop with parent“ („Stop new fiber when parent stops“); Ausgaben Child fiber URI, Parent fiber URI. Kurzbeschreibung „Clone the running fiber from this point.“
- **Time pick?**: Title, Style (Keypad / Radial), Initial time of day (Dauer-Eingabe h/m/s), Timeout, Notification channel (Dialog „NOTIFICATION CHANNELS“ mit Gruppe und Kanal), Show window; Ausgabe „Picked time of day (seconds since midnight)“.
- **Time await**: Proceed „Exact“; Time of day (fx), Weekdays (Mehrfachauswahl Sunday … Saturday), Day of month (Zahl), Months (Mehrfachauswahl), Year, Time zone (lange Liste mit Zonen-Namen), Wake up „Awake device“.
- **Content read**: Content URI (Liste, hier `content://com.llamalab.automate.provider/backup`), Destination path (Dateiauswahl). Beim Wählen fragt Automate erst nach seinen Privilegien (Medienzugriff), dann kommt die Systemfrage. Ausgaben Content file, Content display name, Content MIME type.
- **File delete**: Path, Recursive („Delete directories recursively“).
- **Google Drive upload**: Google account, Local path, Remote path, Recursive, Update („Only copy newer files“, dreiwertig).

**Editor-Gesten** (bisher unklar, jetzt belegt):
- Einen belegten Ausgang auf einen anderen Block ziehen **verschiebt** die Verbindung. Auf leere Fläche fallen lassen **löscht** sie.
- Einen **IN-Anschluss** ziehen nimmt **alle** eingehenden Verbindungen mit („2 connections“).
- Während des Ziehens zeigt eine Kontextleiste oben „A connection“ und `DELETE`.
- Nach jeder Änderung kommt eine Snackbar mit `UNDO`: „Moved a connection“, „Deleted a connection“, „Deleted 2 connections“, „Edited "Time await" block“.

## V9 – Ziehen im Editor (Phase 5.4)
Bildschirmaufnahme (ca. 42 s) im Automate-Editor, nur Gesten, keine neuen Blöcke. Beobachtet:
- **Block ziehen:** Der Block wird halb durchsichtig, seine Verbindungen folgen ihm sofort. Oben erscheint eine Kontextleiste mit dem Titel „“Notification show” block“ und `DELETE`, darunter eine blaue Linie. Loslassen zeigt die Snackbar „Moved “…” block“ mit `UNDO`.
- **Block über den oberen Rand gezogen:** Die Fläche wächst nach oben, die Ansicht scrollt mit. Danach liegen alle Blöcke weiter unten.
- **Anschlüsse** tragen ihre Namen im Kreis: IN, OK, YES, NO, NEW, GO. Farben: OK blau, YES grün, NO rot, NEW lila.
- **Verbindung ziehen:** Die Leitung wird während des Ziehens rechtwinklig geführt, das lose Ende ist ein IN-Kreis. Titel der Kontextleiste „A connection“, beim IN-Anschluss „2 connections“. Snackbars „Added a connection“, „Moved 2 connections“.
- Zoomen mit zwei Fingern.

**Umsetzung in FlowPilot:** alles oben, dazu Ablegen auf der Kontextleiste = Löschen (Block bzw. Verbindungen) und automatisches Scrollen am Rand. Unterschiede: Die Port-Schrift ist auf gefüllten Kreisen dunkel (Automate: weiß; bei unseren hellen Neonfarben sonst kaum lesbar). Ob Automate beim Ziehen an den Seitenrändern ebenfalls scrollt, ist im Video nicht eindeutig (⚠ eigene Annahme).

**Nachtrag 0.8.1 (deine Vorgabe, nicht aus dem Video):** Anschluss gedrückt halten, dann von Punkt zu Punkt ziehen; das Ende rastet am IN-Anschluss ein, mit leichtem Vibrations-Feedback.

## V10 – Langes Drücken: Auswahlmodus (0.9.2)
Bildschirmaufnahme (ca. 36 s) im Automate-Editor. Am Ende ist zum Vergleich FlowPilots altes Menü (Edit/Duplicate/Delete) zu sehen. Beobachtet:
- **Langer Druck** auf einen Block wählt ihn aus. Die obere Leiste zeigt dann „← 1 block“ mit drei Symbolen: Auswählen (gestricheltes Quadrat), Kopieren und ⋮. Der Block ist blau gefüllt, seine Verbindungen sind dicker.
- **Weiterziehen** nach dem langen Druck verschiebt den Block. Die Auswahl endet, die Leiste zeigt „“Fork” block · DELETE“, danach die Snackbar „Moved “Fork” block · UNDO“.
- **Auswählen** öffnet ein Menü: „All“ (danach „12 blocks“) und „By privilege usage“.
- **By privilege usage** öffnet einen Dialog mit Kontrollkästchen pro Privileg und CANCEL/SELECT. SELECT ist ausgegraut, solange nichts angehakt ist. Die Haken sind mit den Privilegien der gewählten Blöcke vorbelegt.
- **Antippen** eines gewählten Blocks nimmt ihn heraus (12 → 11). ← beendet den Modus.
- **Kopieren** zeigt „Copied a block“ und beendet den Modus.

**Umsetzung in FlowPilot:** alles oben. Unterschiede und Annahmen (⚠): Wo man einfügt, zeigt das Video nicht. FlowPilot bietet „Paste“ im ⋮-Menü des Editors an. Duplicate und Delete im ⋮ der Auswahl sind eigene Ergänzungen. Das blaue Füllen nutzt FlowPilots Neon-Cyan.

## V11 – „Current values“ und Sensor-Blöcke (0.9.2)
Bildschirmaufnahme (ca. 30 s): Block-Picker der Sensoren und die Block-Editoren mehrerer Sensor-Blöcke. Beobachtet:
- Block-Editor: Unter dem Titel steht eine kurze Beschreibung. Darunter erscheint ein **gelber Hinweis**, wie viel Strom der Sensor im Dauerbetrieb braucht (0,001 mA beim Licht, 0,003 mA bei der Lage). Er fehlt, wenn das Gerät den Sensor nicht hat.
- Zahlenfelder zeigen die **Einheit vor dem Wert** (lx, hPa, °C, °).
- Abschnitt **„Current values“**: ein schreibgeschütztes Feld (z. B. „Level“) mit Einheit und zwei Nachkommastellen, das sich **laufend** ändert (599.00 → 634.00). Ohne Sensor ist es leer und zeigt nur Einheit und Namen.
- Neue Sensor-Blöcke stehen auf **Proceed: When changed**. Auf der Fläche heißen sie „When ambient light“, „When atmospheric pressure“, „When ambient temperature“, „When device orientation“.
- Device orientation? hat vor Azimuth ein Auswahlfeld **„Preset“**. Seine Werte sind im Video nicht zu sehen. Current values: Azimuth −170.75, Pitch −57.03, Roll 11.41 – der Azimut hat also ein **Vorzeichen**.
- Der Block-Picker zeigt unter jedem Namen eine Kurzbeschreibung.

**Umsetzung in FlowPilot:** Live-Werte, Einheiten, Stromhinweis, When changed als Standard und „When …“-Texte. Den Azimut korrigiert FlowPilot auf −180…180°; vorher galt die Annahme 0…360° (RESEARCH §17.3). Live-Werte gibt es zusätzlich bei Pedometer, Time zone get, Ringer mode?, Screen brightness?, Screen off timeout? und System setting get. Unterschiede: Das leere Feld zeigt nur den Namen, die Einheit erst mit einem Wert (Material-3-Feld). Die Beschreibungen im Picker sind FlowPilots eigene, längere Texte. **„Preset“ fehlt**, weil seine Werte unbekannt sind (MISSING §5).

## V12 – Block-Editor „Media playing?“ (0.23.0)
Bildschirmaufnahme (ca. 38 s) im Automate-Editor: ein Flow mit Flow beginning und einem *Media playing?*-Block. Beobachtet:
- Auf der Fläche steht der Block bei „Proceed: When changed“ als **„When media playing“**. Nach dem Speichern zeigt er das Paket in Anführungszeichen: **„When media playing "com.spotify.music"“**.
- Block-Editor: Titelleiste „× Media playing? (?) SAVE“. Darunter eine **einzeilige, graue, zentrierte Kurzbeschreibung**. Dann der gelbe Hinweis, die Abschnitte „Options“ (Proceed), „Input arguments“ und „Output variables“.
- Die Felder haben **keinen Hilfetext** darunter. Ausgabe-Variablen zeigen ihre Namen in **Festbreitenschrift**.
- Das Feld „Media player package (Android 5+)“ hat **im Feld einen Pfeil nach unten** und rechts daneben den fx-Schalter. Der Pfeil öffnet einen Dialog „Media player package…“ mit **Suchsymbol**. Er zeigt kurz einen leeren Ladezustand, dann **alle installierten Apps alphabetisch** mit Icon, Name und Paketname, unten CANCEL. Antippen setzt den Paketnamen ins Feld.
- Das Proceed-Menü zeigt zu jeder Option eine Erklärzeile.
- Nach SAVE: Snackbar „Edited "Media playing?" block · UNDO“.

**Umsetzung in FlowPilot:** App-Auswahl im Feld für alle Paket-Argumente (10 Blöcke; der frühere „Pick app“-Knopf entfällt), Kurzbeschreibung = erster Satz der Beschreibung (der ganze Text steht unter „?“), Feld-Hilfetexte nur noch in der Hilfe, „When …“-Text für wartende Entscheidungen. **Beibehalten** (deine Vorgabe): der Abschnitt „Current values“. Unterschiede: FlowPilots Abschnittstitel, Farben und das Σ-Symbol für fx bleiben im eigenen Stil. Die Snackbar gab es schon. Den Zusatz „(Android 5+)“ in Feldnamen übernimmt FlowPilot nicht, weil minSdk 26 ist.

## Abgeleitete UI-Anforderungen (nach Phase)
**Phase 3 (Liste/Editor):** Flow-Liste mit Suche/Sortierung; Flow-Detailseite (Start/Stop, Privilegien-Checkliste, Log, Teilen, Duplizieren, Löschen); Flowchart mit Raster, Blocknummern, farbigen Anschlüssen, rechtwinkligen Kanten, Undo/Redo, Lock, „Go to“ (Block per Nummer anspringen), Variablen umbenennen; Block-Picker mit Kategorien + Suche; Block-Editor mit Abschnitten Options/Input arguments/Output variables/Conditions, fx-Schalter pro Feld, Variablen-Autovervollständigung, Dropdowns mit Erklärtext, Mehrfachauswahl-Dialog, Dauer-Picker, dreistufige Checkboxen, Privilegien-Banner, `?`-Hilfe pro Block.
**Phase 4 (Laufzeit):** Log im Format `Zeit Level Fiber@Block: Text`, Fehler rot, „Stopped by failure“.
**Phase 2 (Engine):** Proceed-Modi pro Block; Fehler stoppt Fiber außer bei Failure catch; Fork mit Option „Stop new fiber when parent stops“; Fiber-URIs als Ausgaben.

## Unklare Stellen – bitte langsamer/gezielt aufnehmen
1. **Log-Zeilen komplett**: In V6 ist der Zeitstempel links abgeschnitten. Bitte die Log-Ansicht einmal horizontal ganz nach links scrollen und Querformat aufnehmen.
2. **Laufender Flow**: Wie sieht die Laufzeitansicht aus (aktive Fibers, hervorgehobener Block)? Bitte Video: Flow starten → im Editor zuschauen → Benachrichtigung „running fibers“ → Stoppen. *(weiter offen)*
3. **Block hinzufügen und verbinden**: Verbindungen verschieben/löschen und IN-Anschluss ziehen sind durch V8 geklärt, Auswahl und Kopieren durch V10. Weiter offen sind **wo man in Automate einfügt** und wie ein neuer Block platziert wird.
4. **Einstellungsfenster weiterer Blöcke** aus deinen echten Flows: „Flow beginning“, „Failure catch“, „Log append“ (teilweise gesehen), „Time await“, „Delay“, „Location at?“, „Notification show“, „Dialog confirm?“.
5. Weitere **eigene Flows**: Bisher ist nur „Driving / Riding Notifier“ eindeutig dein eigener Flow; die anderen sind Automate-Beispiele. Bitte die Flows zeigen, die du täglich nutzt.
