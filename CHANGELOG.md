# CHANGELOG – FlowPilot

Format: neueste Einträge oben. Phasen gemäß Projektplan (0 Recherche … 6 Feinschliff).

## [0.54.1] – 2026-12-24 – AI talk entfernt
### Entfernt
- *AI talk*: Dasselbe geht mit *Speech recognition* → *AI ask* → *Speak*. Flows, die den Block schon enthalten, müssen umgebaut werden.

### Hinzugefügt
- Beispiel-Flow `docs/flows/voice_questions.json`: per Sprache fragen, Antwort hören, von vorn; endet bei Stille, „stop“ oder „danke“.

### Tests
- `AiTalkBlockTest` heißt jetzt `SpeakFileBlockTest` und prüft den Beispiel-Flow.

## [0.54.0] – 2026-12-24 – Eigene Stimmen, Dokumente vorlesen und befragen, sparsame Modelle
### Hinzugefügt
- Reiter **Voices** unter *AI models*: kleine Sprachausgabe-Modelle, die ohne Internet auf dem Handy laufen (Pocket TTS für 7 Sprachen, auch Deutsch; Phonon; Kokoro). Laden, Probe hören, Stimme wählen, löschen.
- *Speak*, *Speak to file*: Diese Stimmen stehen im Feld **Engine** zur Auswahl.
- *Speak file*: liest Text, Markdown, HTML, PDF, Word (docx), OpenDocument (odt) und EPUB vor, auf Wunsch ab einer Stelle.
- *AI talk*: Gespräch per Sprache, auf Wunsch über ein Dokument. Endet, wenn niemand etwas sagt, oder bei „stop“ oder „danke“.
- *AI ask*, *AI decision?*: Feld **File**.
- Assistent: Mikrofon, Dokument anhängen und befragen, Dokument vorlesen, Antworten vorlesen.
- Editor: Ein neuer, eingefügter oder verdoppelter Block bekommt den nächsten freien Platz und wird sichtbar.

### Geändert
- KI-Modelle werden erst bei der ersten Frage geladen und danach wieder entladen: nach einstellbarer Zeit (Standard 1 Minute, Stimmen höchstens 10 s), beim Verlassen der App und bei Speichermangel. Gespräche gehen danach weiter. *On phone* zeigt, was gerade im Speicher ist.
- Beim Löschen eines Modells verschwinden auch seine vorbereiteten Zwischendaten.
- Editor: Blöcke rasten schon beim Ziehen an den Linien des Hintergrunds ein (24 statt 12 dp) und sind genau 6 Kästchen breit.

### Behoben
- *Speech recognition*: „language not available“. FlowPilot probiert jetzt auch die anderen Erkennungsdienste, fordert das fehlende Sprachpaket an und erklärt, was zu tun ist. Sprachen gehen auch als Name („German“) oder ohne Land („de“). Maximum silence 0 bedeutet Standard statt Fehler.
- Ein gestoppter Flow konnte einen Fehler der KI ins Log schreiben.

### Tests
- `DocumentTextTest`, `AiTalkBlockTest`, `LazyModelTest`, `AssistantModelTest`; `FlowEditsTest` und `ModelsScreenTest` erweitert.

### Doku
- `RESEARCH.md` §64 bis §66, `ARCHITECTURE.md` (E35 bis E37), `MISSING.md`, `docs/AI_PROMPT.md`.

## [0.53.0] – 2026-12-24 – KI-Agent als Block, Modellauswahl mit Hugging Face
### Hinzugefügt
- *AI agent?*: der Assistent als Block. Die KI bekommt einen Auftrag und erledigt ihn in Schritten mit den im Assistenten freigegebenen Blöcken, auf Wunsch auch über den Bildschirm (lesen, tippen, scrollen, Text eingeben). YES = erledigt, NO = nicht geschafft oder Limit erreicht. Ausgaben: Antwort, Schritte, gebauter Flow.
- Optionen: Input, Rückfragen vor Aktionen (nur Riskantes / immer / nie), Fragen an den Nutzer, Flows bauen, Antwortform, Gespräch fortsetzen, Anweisungen, Modell, Schritt- und Zeitlimit, Schritte ins Log.
- Fenster **AI models** (Assistent → ⋮ → Models…) mit drei Reitern: *On phone*, *Hugging Face* (Suche, Sortierung, Größe, Lizenz, Download) und *Server* (Liste der Modelle von Ollama, LM Studio …).
- Downloads laufen im Hintergrund weiter und setzen nach Verbindungsabbruch fort; Größe und Prüfsumme werden kontrolliert. Zugangs-Token für gesperrte Modelle, verschlüsselt gespeichert.
- *AI ask*, *AI decision?*, *AI agent?*: Feld **Model** mit Auswahlliste.

### Geändert
- Mehrere Modelle können gleichzeitig auf dem Handy liegen. Die Serveradresse bleibt gespeichert, wenn man zum Handy-Modell wechselt.

### Behoben
- Der Wechsel zwischen CPU und GPU wirkte erst nach einem Neustart der App.
- Ein gestoppter Assistent ließ den gerade laufenden Block weiterlaufen.
- Ein Modellwechsel konnte das Modell schließen, während ein Flow noch auf eine Antwort wartete.

### Tests
- `AiAgentBlockTest`, `ModelHubTest`, `ModelsScreenTest`.

### Doku
- `RESEARCH.md` §62 und §63, `ARCHITECTURE.md` (E33, E34), `MISSING.md`, `docs/AI_PROMPT.md`.

## [0.52.0] – 2026-12-24 – KI-Blöcke, neue Sensoren, Auswahl fast überall
### Hinzugefügt
- *AI ask*: Ein Sprachmodell beantwortet einen Prompt, auf Wunsch über die Ausgabe eines anderen Blocks (**Input**). Antwort als Text, Zahl, Ja/Nein, eine von mehreren Möglichkeiten oder Dictionary/Array (JSON); sie landet in einer Variable.
- *AI decision?*: beantwortet eine Frage mit YES oder NO. Beide nutzen das Modell aus dem Assistenten (Datei auf dem Handy oder eigener Server).
- *Speed?* (GPS, km/h), *Altitude?* (Barometer, m), *Rotation speed?* (Gyroskop, °/s), alle mit Current values.
- Auswahl in 74 weiteren Feldern: Dateien und Ordner, Kontakte (Telefon, E-Mail), Flows und Flow beginnings, Konten, Kalender, WLAN-Namen, Benachrichtigungskanäle, Sprachen, Zeichensätze, MIME-Typen, Klingeltöne, Sprachausgabe, Tastaturen. Felder mit Vorschlägen haben jetzt auch eine Liste.

### Geändert
- Fehlt der Sensor für Raumtemperatur oder Luftfeuchte, nennt „Current values“ einen Ersatz (*Weather?*, *Battery properties*).
- Das Modell rechnet immer nur eine Antwort; ein gestoppter Flow bricht die Berechnung ab.

### Tests
- `AiBlocksTest` (Skript statt echtem Modell); `Package5BlocksTest` und `FieldPickersTest` erweitert.

### Doku
- `RESEARCH.md` §61, `ARCHITECTURE.md` (E32), `MISSING.md`, `docs/AI_PROMPT.md`.

## [0.51.0] – 2026-12-23 – Gesten-Test, Log-Fenster, Auswahl für Ordner und Kamera
### Hinzugefügt
- *Motion gesture*: Schalter **Test**. Er bleibt an, solange der Block offen ist, und zeigt für jede Bewegung, zu wie viel Prozent sie zur Aufnahme passt. Mit **− / +** stellt man die nötige Genauigkeit ein (neues Argument **Accuracy**, Vorgabe 55 % = bisheriges Verhalten).
- Log auf der Flow-Seite: Fenster mit den letzten 15 Zeilen, ältere durch Scrollen; darüber ein Schalter (Log pro Flow aus) und ein Knopf zum Löschen.
- Zielpfad-Felder (22) haben einen Ordner-Knopf. Ein schon eingetippter Dateiname bleibt stehen.
- Kamera-Felder haben eine Auswahlliste mit Name, Id, Megapixeln, Bildwinkel und Blitz.

### Geändert
- Ein laufender Flow stoppt, wenn man ihn im Editor ändert. Verschieben, Kommentare, Titel und Beschreibung stoppen ihn nicht.
- „Current values“ der Sensor-Blöcke sagt, warum kein Wert da ist.

### Behoben
- Sensoren, die ein Gerät nur als Wake-up-Variante hat, wurden als „nicht vorhanden“ behandelt (z. B. *Ambient light?*).

### Tests
- `GestureTestSwitchTest`, `LogWindowTest`, `StopEditedFlowTest`, `FieldPickersTest`, `FolderPathsTest`; `MotionGestureTest` und `Package5BlocksTest` erweitert.

### Doku
- `RESEARCH.md` §60, `ARCHITECTURE.md` (E30), `MISSING.md`.

## [0.50.0] – 2026-12-22 – Eigener privilegierter Dienst ohne Shizuku
### Hinzugefügt
- FlowPilot startet seinen privilegierten Dienst selbst: über „Debugging über WLAN“ (Android 11+, einmal koppeln), von einem Computer aus oder mit Root. Neue Seite *Privileged service* (Settings → Privileges), Code-Eingabe per Benachrichtigung.
- „Start after a restart“ (aus, bis man es einschaltet): schaltet nach einem Neustart WLAN-Debugging ein und startet den Dienst.
- Privileg „reach devices in the local network“ (Android 17+).

### Geändert
- Shizuku ist nur noch die Alternative. Meldungen und Hinweise der Blöcke nennen jetzt Settings → Privileges.

### Behoben
- Android 17: `ACCESS_LOCAL_NETWORK` fehlte im Manifest.

### Tests
- `AdbPairingTest` (Kopplung, TLS, falscher Code; auf Wunsch gegen das echte adb), `PrivilegedServiceTest` (nur Shell/Root dürfen den Dienst übergeben, nur FlowPilot darf ihn nutzen).

### Doku
- `RESEARCH.md` §59, `ARCHITECTURE.md` (E29), `MISSING.md`.

## [0.49.0] – 2026-12-22 – Motion gesture: fertige Bewegungen
### Hinzugefügt
- *Motion gesture*: Auswahl **Movements** (Schütteln seitlich, hoch/runter, vor/zurück; Handgelenk drehen; aufs Display, auf den Rücken, auf die linke/rechte Kante, aufrecht, kopfüber; Aufheben; freier Fall) ohne Aufnahme, **Sensitivity** und Ausgabe **Movement**. Aufgenommene Gesten funktionieren weiter.
- Beispiel-Flows `docs/flows/shake_flashlight.json` und `docs/flows/all_movements.json` zum Einfügen.

### Tests
- `MotionDetectorTest` (zufällig variierte Bewegungen, Alltag ohne Fehlalarm), `MovementFlowsTest` (beide Flows laufen).

### Doku
- `RESEARCH.md` §58, `ARCHITECTURE.md`, `MISSING.md`, `docs/AI_PROMPT.md`.

## [0.48.1] – 2026-12-17 – Assistent zuverlässiger
### Geändert
- Beispiel-Dialog und passende Blöcke (auch für deutsche Fragen) gehen mit jeder Nachricht ans Modell; Füllwörter zählen bei der Suche nicht mehr.
- Ungültige Werkzeugaufrufe bekommen eine Fehlermeldung, reines JSON wird als Aufruf erkannt, Ergebnisse gekürzt, bei vollem Kontext neuer Chat.
- Option „Model on a server…“ (Ollama/LM Studio im WLAN), Stopp-Knopf.

### Tests
- `AssistantTest`: Hinweise (deutsch/englisch), fehlerhafte Aufrufe, Beispiele nutzen echte Blöcke.

## [0.48.0] – 2026-12-17 – Lokaler Assistent (Sprachmodell auf dem Handy)
### Hinzugefügt
- **Assistent** (✨ in der Flow-Liste): Chat mit einem lokalen Sprachmodell (LiteRT-LM, `.litertlm`-Datei, CPU oder GPU). Er sucht Blöcke, führt freigegebene Blöcke direkt aus, baut Flows (gespeichert, nicht gestartet) und fragt nach, wenn etwas fehlt.
- Menü „Allowed blocks“: Freigabe pro Kategorie und Block; ohne Freigabe führt der Assistent nichts aus.
- `tools/finetune`: Trainingsdaten-Generator (aus dem Block-Katalog) und Anleitung zum Nachtrainieren (LoRA, Colab).

### Tests
- `AssistantTest` (Werkzeugschleife mit einem geskripteten Modell: Block suchen und ausführen, nicht freigegebene Blöcke abgelehnt, Flow anlegen, CALL-Erkennung).

## [0.47.0] – 2026-12-17 – Flows mit einem KI-Chat bauen (Copy & Paste)
### Hinzugefügt
- Flow-Liste ⋮ → **Build with AI chat**: kopiert einen Prompt (Flow-Format, Katalog aller 406 Blöcke, Funktionen) in die Zwischenablage.
- Flow-Liste ⋮ → **Paste flow**: liest die Chat-Antwort aus der Zwischenablage (auch mit ```json-Rahmen), ergänzt und ordnet den Flow an, speichert und öffnet ihn; Probleme gegen die Block-Registry werden gemeldet.
- Flow ⋮ → **Copy for AI chat**: kopiert den Flow, um ihn im Chat ändern zu lassen.
- `docs/AI_FLOWS.md` (Anleitung), `docs/AI_PROMPT.md` (der Prompt als Datei).

### Tests
- `ClaudeFlowsTest` (Prompt vollständig, Chat-Antwort → gültiger Flow mit Layout, Kurzformen, Fehlermeldungen, eingefügter Flow läuft).

## [0.46.1] – 2026-12-17 – Feinschliff
### Geändert
- Zahlen als Text ohne Exponent zwischen 1e-7 und 1e21 (z. B. 1700000005.5 statt 1.7000000055E9).
- Blocknamen wie in Automates Index: *App foreground?*, *File read*.
- Abgleich mit dem Block-Index: 418 Blöcke, 406 in FlowPilot, 12 offen (10 bewusst entfallen).

## [0.46.0] – 2026-12-17 – Apps: Root und ADB
### Hinzugefügt
- **3 Blöcke** (jetzt 406): *Shell command superuser* (su), *ADB shell command* und *ADB protocol set* (eigener ADB-Client über TCP/IP mit RSA-Anmeldung).

### Tests
- `AdbBlocksTest` (su-Befehl, ADB gegen einen Test-adbd: Anmeldung mit Signatur und Schlüssel-Angebot, shell_v2 mit Exit-Code, alte Shell, tcpip-Dienst, TLS abgelehnt, Schlüsselformat), Registry-Tests.

### Doku
- `RESEARCH.md` §54, `ARCHITECTURE.md`, `MISSING.md`.

## [0.45.0] – 2026-12-17 – Apps: Locale/Tasker-Plug-ins
### Hinzugefügt
- **3 Blöcke** (jetzt 403): *Plug-in action*, *Plug-in decision?*, *Plug-in event* mit „Pick plug-in“ (öffnet die Konfiguration des Plug-ins).
- Block-Editor: Auswahlknöpfe können eine Activity für ein Ergebnis starten (`PickOption.launch`, `ArgumentPicker.result`).

### Tests
- `PluginBlocksTest` (Variablen ersetzen, Bedingung jetzt und bei Änderung, Ereignis mit Pass-through, Picker-Ergebnis), Registry-Tests.

### Doku
- `RESEARCH.md` §53, `ARCHITECTURE.md`, `MISSING.md`.

## [0.44.0] – 2026-12-17 – Battery & power, Media store remove
### Hinzugefügt
- **4 Blöcke** (jetzt 400; Battery & power vollständig): *Display power mode set*, *CPU speed get*, *CPU speed set* (privilegierter Dienst), *Media store remove*.
- Privilegierter Dienst Version 7 (Display-Energiemodus).

### Tests
- `PowerExtraBlocksTest` (Display-Modus, cpufreq lesen/schreiben mit Fehlermeldung, .nomedia und Rescan, CPU-Listen), Registry-Tests.

### Doku
- `RESEARCH.md` §52, `ARCHITECTURE.md`, `MISSING.md`.

## [0.43.0] – 2026-12-17 – File & storage: OneDrive, Google Drive share
### Hinzugefügt
- **7 Blöcke** (jetzt 396; File & storage vollständig): *OneDrive upload/download/list/delete/file exists?/make directory* und *Google Drive share*.
- Einstellungen → Accounts: Microsoft-Konten (eigene Application-ID, ohne Secret).
- Google-Drive- und OneDrive-Blöcke teilen sich die Logik; die Kontoverwaltung ist für beide Anbieter gemeinsam.

### Tests
- `OneDriveBlocksTest` (OneDrive-Ablauf mit Microsoft-Konto, Trash als Standard, fehlendes Konto, Google Drive share, Graph-Fehlertexte), Registry-Tests.

### Doku
- `RESEARCH.md` §51, `ARCHITECTURE.md`, `MISSING.md`.

## [0.42.0] – 2026-12-17 – Apps: App shortcut, App start voice
### Hinzugefügt
- **4 Blöcke** (jetzt 389): *App shortcut install?*, *App shortcut update?*, *App shortcut start*, *App start voice*.

### Tests
- `ShortcutBlocksTest` (Kategorie Voice, Installieren/Ändern/Starten, NO ohne Launcher-Unterstützung), Registry-Tests.

### Doku
- `RESEARCH.md` §50, `ARCHITECTURE.md`, `MISSING.md`.

## [0.41.0] – 2026-12-17 – Apps: App notifications, Profile quiet mode, Log await, Alternative launch
### Hinzugefügt
- **10 Blöcke** (jetzt 385): *App notifications enabled?*, *App notifications set state*, *App notifications priority get/set*, *App notifications visibility get/set* (über den privilegierten Dienst), *Profile quiet mode enabled?*, *Profile quiet mode request?*, *Log await* (logcat), *Alternative launch*.
- Privilegierter Dienst Version 6 (App-Benachrichtigungen, Arbeitsprofil pausieren).

### Tests
- `AppExtraBlocksTest` (Benachrichtigungs-Aufrufe, fehlender Dienst, Arbeitsprofil mit When changed und Anfrage, logcat-Befehl und -Ausgabe mit Gruppen, Alternative launch), Registry-Tests.

### Doku
- `RESEARCH.md` §49, `ARCHITECTURE.md` (Umsetzung 0.41.0), `MISSING.md`.

## [0.40.0] – 2026-12-16 – File & storage: FTP
### Hinzugefügt
- **5 Blöcke** (jetzt 375): *FTP delete*, *FTP download*, *FTP list*, *FTP make directory*, *FTP upload*; eigener FTP/FTPS-Client (explizit und implizit, geschützter Datenkanal, EPSV/PASV, MLSD/LIST).

### Tests
- `FtpBlocksTest` (Upload/Liste/Download/Löschen gegen einen FTP-Testserver auf localhost, LIST-Rückfall, anonym, Elternordner, Parser für LIST/MLSD und Pfade), Registry-Tests.

### Doku
- `RESEARCH.md` §48, `ARCHITECTURE.md` (Umsetzung 0.40.0), `MISSING.md`.

## [0.39.0] – 2026-12-13 – File & storage: Zip, File monitor, Speichermedien, APK, Multipart
### Hinzugefügt
- **8 Blöcke** (jetzt 370): *Zip compress*, *Zip extract*, *Zip list*, *File monitor*, *Storage media list*, *Storage media mounted?*, *File APK extract* (eigener Binär-XML-Decoder) und *File multipart extract?*.

### Tests
- `StorageBlocksTest` (Zip hin und zurück mit Update und Glob, Schutz vor „../“-Einträgen, File monitor, Speichermedien mit When changed, Binär-XML-Decoder gegen ein selbst erzeugtes Manifest, APK, Multipart), Registry-Tests.

### Doku
- `RESEARCH.md` §47, `ARCHITECTURE.md` (Umsetzung 0.39.0), `MISSING.md`.

## [0.38.0] – 2026-12-13 – Content: Teilen, Anbieten, Schlüsselbund
### Hinzugefügt
- **4 Blöcke** (jetzt 362; Content vollständig): *Content shared* (FlowPilot als Teilen-Ziel), *Content offer* und *Content offer result* (FlowPilot als Inhaltsquelle für „Anhängen“), *Keychain credentials pick?* (Systemauswahl für Zertifikate).

### Tests
- `ShareBlocksTest` (MIME-Abgleich, Teilen einzeln/mehrfach, Anfrage und Antwort, Abbruch beim Fiber-Stopp, Schlüsselbund-Auswahl), Registry-Tests.

### Doku
- `RESEARCH.md` §46, `ARCHITECTURE.md` (Umsetzung 0.38.0), `MISSING.md`.

## [0.37.0] – 2026-12-13 – Messaging: MMS send, Compose MMS
### Hinzugefügt
- **2 Blöcke** (jetzt 358; Messaging vollständig bis auf die Google-Dienste): *MMS send* mit eigenem MMS-PDU-Encoder über `SmsManager.sendMultimediaMessage` und *Compose MMS*.

### Tests
- `MmsBlocksTest` (Uintvar und Adressen, PDU Byte für Byte, Versand mit Limit, Entwurf mit Anhang), Registry-Tests.

### Doku
- `RESEARCH.md` §45, `ARCHITECTURE.md` (Umsetzung 0.37.0), `MISSING.md`.

## [0.36.0] – 2026-12-13 – Messaging: E-mail send, Account generic add
### Hinzugefügt
- **2 Blöcke** (jetzt 356): *E-mail send* (eigener SMTP-Client mit STARTTLS, SSL/TLS, Anmeldung, Anhängen) und *Account generic add* (Zugangsdaten als Android-Konto, für Flows nicht lesbar).

### Tests
- `MailBlocksTest` (Versand an einen SMTP-Testserver auf localhost: Anmeldung, alle Empfänger, MIME-Kopf, Anhang, Dot-Stuffing; STARTTLS-Pflicht; abgelehnter Empfänger; fehlendes Konto; Faltung und Dateinamen), Registry-Tests.

### Doku
- `RESEARCH.md` §44, `ARCHITECTURE.md` (Umsetzung 0.36.0), `MISSING.md`.

## [0.35.0] – 2026-12-13 – Notification show: eigene Layouts, Icons, Live-Update
### Hinzugefügt
- *Notification show* hat jetzt alle Eingaben von Automate: Short critical text, Small/Large icon URI, Collapsed/Expanded/Heads-up layout XML, Picture URI, Person URI, und die Ausgabe Interface URI.
- Eigene Layouts nutzen dieselbe Layout-Sprache wie Widgets; Klicks gehen an *Interface clicked?*, *Interface layout update?* ändert die Benachrichtigung.
- Live-Updates ab Android 16 für laufende Benachrichtigungen mit Titel; neues Privileg „Live updates“.

### Tests
- `NotificationLayoutsTest` (Layouts mit Klick, Update und Abbruch; ohne Layout; Listen abgelehnt; welches Layout ersetzt wird).

### Doku
- `RESEARCH.md` §43, `ARCHITECTURE.md` (Umsetzung 0.35.0), `MISSING.md`.

## [0.34.0] – 2026-12-13 – Telephony: Call screening
### Hinzugefügt
- **2 Blöcke** (jetzt 354; Telephony 23 von 25): *Call screening* und *Call screening response*.
- Eigener Anruf-Screening-Dienst: eingehende Anrufe warten bis zu 4,5 s auf die Antwort des Flows (Allow, Block, Reject, Silence); ohne wartende Fiber werden sie sofort erlaubt.
- Neues Privileg „Call screening“ in der Privilegien-Liste, das die Android-Rolle anfragt.

### Tests
- `ScreeningBlocksTest` (Anruf filtern, halten und beantworten; Allow mit Silence; Antwort ohne Anruf), Registry-Tests.

### Doku
- `RESEARCH.md` §42, `ARCHITECTURE.md` (Umsetzung 0.34.0), `MISSING.md`.

## [0.33.0] – 2026-12-13 – Telephony: Signal, Funkzellen, Netzmodus, SIM
### Hinzugefügt
- **9 Blöcke** (jetzt 352; Telephony 21 von 25): *Cell signal strength?*, *Cell tower near?*, *Cell tower pick?*, *Mobile service state?*, *Mobile network preferred?*, *Mobile network preferred set*, *Ringer silence*, *Subscription default set*, *Subscription set state*.
- Funkzellen als Text (`lte:ca:ca:427` usw.) mit Vergleich, bei dem leere Teile auf alles passen.
- Privilegierter Dienst (Protokoll 5): bevorzugter Netzmodus lesen/setzen, Klingeln stummschalten, Standard-SIM setzen, SIM an/aus. Der Dienst kann jetzt auch Werte zurückgeben (`systemResult`).

### Tests
- `CellBlocksTest` (9 Fälle), Registry-Tests.

### Doku
- `RESEARCH.md` §41, `ARCHITECTURE.md` (Umsetzung 0.33.0), `MISSING.md`.

## [0.32.0] – 2026-12-12 – NFC-Tags
### Hinzugefügt
- **2 Blöcke** (jetzt 343; Connectivity 49 von 51, die übrigen 2 sind in Automate veraltet): *NFC tag scanned* und *NFC tag write?*.
- Eigene NFC-Tags: der Wert als FlowPilot-Datensatz (`app.flowpilot:value`) plus Android Application Record, oder Text bzw. URI. Der Schreib-Dialog beschreibt jeden Tag, den man ans Gerät hält.
- Gescannte FlowPilot-Tags kommen immer an. Andere Tags kommen nur an, solange eine Fiber auf „Any“ wartet; nur in dieser Zeit ist der Empfänger in Android eingeschaltet.

### Tests
- `NfcBlocksTest` (6 Fälle: NDEF-Kodierung, Text-/URI-Datensätze, Inhalt lesen, Warten auf FlowPilot- bzw. beliebige Tags, Schreib-Dialog, Registry), `NfcMessageTest` (Robolectric: gleiche Bytes wie Androids `NdefRecord`), Screenshot `dialog_nfc_write`.

### Doku
- `RESEARCH.md` §40, `ARCHITECTURE.md` (Umsetzung 0.32.0), `MISSING.md`.

## [0.31.0] – 2026-12-12 – Connectivity: WLAN verbinden, Hotspot, Tethering, USB
### Hinzugefügt
- **7 Blöcke** (jetzt 341; Connectivity 47 von 51): *Wi-Fi network connect?*, *Wi-Fi hotspot set state*, *Wi-Fi hotspot clients connected*, *USB tethering enabled?*, *USB tethering set state*, *Ethernet tethering set state*, *USB configuration set*.
- Privilegierter Dienst (Protokoll 4): Tethering starten/stoppen über `TetheringManager` und WLAN verbinden über `WifiManager.connect` (wie `cmd wifi connect-network`). Vor Android 10 verbindet die App selbst.

### Tests
- `TetherBlocksTest` (10 Fälle: Nachbartabelle, Schnittstellennamen, Übergabe an den Dienst, Verbinden mit Warten und Zeitlimit, Tethering, Hotspot-Clients mit Änderungen, USB-Konfiguration); Registry-Tests.

### Doku
- `RESEARCH.md` §39, `ARCHITECTURE.md` (Umsetzung 0.31.0), `MISSING.md`.

## [0.30.0] – 2026-12-12 – Bildschirmschoner und Live-Hintergrund
### Hinzugefügt
- **4 Blöcke** (jetzt 334; **Interface vollständig, 66 von 66**): *Screensaver setup*, *Screensaver created?*, *Wallpaper setup*, *Wallpaper created?*.
- Neu in Android wählbar: die Bildschirmschoner „FlowPilot“ und „FlowPilot (no clock)“ sowie der Live-Hintergrund „FlowPilot“. Ihren Inhalt liefert ein Flow mit denselben Layouts wie beim Widget; den Flow wählt man in deren Einstellungen.

### Tests
- 2 neue Fälle in `CustomInterfaceBlocksTest` (Wählen, neue Oberflächen, NO beim Wechsel), Registry-Test.

### Doku
- `RESEARCH.md` §38, `ARCHITECTURE.md` (Umsetzung 0.30.0), `MISSING.md`.

## [0.29.0] – 2026-12-12 – Eigene Oberflächen: Widgets
### Hinzugefügt
- **6 Blöcke** (jetzt 330; Interface 62 von 66): *Widget configure*, *Interface request?*, *Interface layout update?*, *Interface clicked?*, *Interface item request?*, *Interface adapter update?*.
- Home-Widget „FlowPilot“: Ein Flow liefert das Layout als XML mit den 20 Elementen, die Automate auch kennt. Es reagiert auf Klicks, Schalter und Listen.

### Tests
- `CustomLayoutTest` (6), `CustomInterfaceBlocksTest` (6), `RemoteViewsBuilderTest` (4, mit echtem `RemoteViews.apply` unter Robolectric).

### Doku
- `RESEARCH.md` §37, `ARCHITECTURE.md` (Umsetzung 0.29.0), `MISSING.md`.

## [0.28.0] – 2026-12-12 – Icon pick
### Hinzugefügt
- **Block *Icon pick?*** (jetzt 324; Interface 56 von 66).
- Eigene Icon-Sammlung mit rund 200 Symbolen, durchsuchbar im Dialog.
- Die Icons haben URIs (`content://app.flowpilot.icons/<name>.png`), die *Quick Settings tile show?* und *Floating button show* direkt verwenden; der Provider ist nur lesbar und exportiert, damit auch andere Apps (z. B. über *App start* mit Extras) sie öffnen können.

### Tests
- `IconProviderTest` (5, u. a. „keine zwei Icons sehen gleich aus“), Block-Test in `ExtraUiBlocksTest`, Screenshot `dialog_icon_pick`.

### Doku
- `RESEARCH.md` §36, `ARCHITECTURE.md` (Umsetzung 0.28.0), `MISSING.md`.

## [0.27.0] – 2026-12-12 – Textauswahl und Assistent
### Hinzugefügt
- **3 Blöcke** (jetzt 323; Interface 55 von 66): *Process text selection*, *Process text set*, *Assist request*.
- Neuer Ausgang **SET** (rechts, orange).
- Menüeintrag „FlowPilot“ bei markiertem Text in anderen Apps; FlowPilot kann als Assistenten-App gewählt werden.
- Damit hat der Flow „App start inspect“ aus Video V2 alle Blöcke.

### Tests
- `EntryBlocksTest` (6), Registry-Test. Insgesamt 631 Tests.

### Doku
- `RESEARCH.md` §35, `ARCHITECTURE.md` (Umsetzung 0.27.0), `MISSING.md`, Flow-Schema (`"set"`).

## [0.26.0] – 2026-12-12 – Interface: Statistik, Anmeldung, Kanäle, Medientasten, LED, schwebende Knöpfe, Kacheln, Web-Dialog
### Hinzugefügt
- **8 Blöcke** (jetzt 320; Interface 52 von 66): *Feature usage*, *Login failed?*, *Notification channel pick?*, *Media button*, *Attention light*, *Floating button show*, *Quick Settings tile show?*, *Dialog web?*.
- *Interact*: Aktion **Show input method picker**.
- 9 Schnelleinstellungs-Kacheln „FlowPilot 1…9“, schwebende Knopfleiste, Web-Dialog.
- Geräteadministrator überwacht jetzt auch Anmeldeversuche (einmal aus- und einschalten).

### Tests
- `ExtraUiBlocksTest` (11), Interface-Liste im Registry-Test. Insgesamt 625 Tests.

### Doku
- `RESEARCH.md` §34, `ARCHITECTURE.md` (Umsetzung 0.26.0), `MISSING.md`.

## [0.25.0] – 2026-12-12 – Settings: Nicht stören, Klingeltöne, Tastatur, Sprache, Hintergrund, Profile
### Hinzugefügt
- **16 Blöcke** (jetzt 312; Settings komplett mit 24): *Interruptions?*, *Interruptions set*, *Notification policy get*, *Notification policy set*, *Ringtone get*, *Ringtone set*, *Input method pick?*, *Input method set*, *System language get*, *System language set*, *System property get*, *Wallpaper colors get*, *Wallpaper image set*, *Wallpaper live set*, *CyanogenMod profile?*, *CyanogenMod profile set*.
- Privilegierter Dienst: neue Transaktion für Systemsprache und Live-Hintergrund.
- „Current values“ bei *Interruptions?*, *Notification policy get* (Anrufe) und *System language get*.
- Berechtigung `SET_WALLPAPER`.

### Tests
- `SystemSettingsBlocksTest` (18), Settings-Liste im Registry-Test. Insgesamt 614 Tests.

### Doku
- `RESEARCH.md` §33, `ARCHITECTURE.md` (Umsetzung 0.25.0), `MISSING.md`.

## [0.24.0] – 2026-12-12 – Interface: Bedienungshilfen, Tasten, Gesten, Sperre
### Hinzugefügt
- **15 Blöcke** (jetzt 296): *Interact*, *Inspect layout*, *Inspect text edit*, *Interact touch*, *Key pressed*, *Key send*, *Key send characters*, *Accessibility button*, *Fingerprint gesture*, *Toast posted*, *Software keyboard visible?*, *Split-screen mode enabled?*, *Fullscreen*, *Device lock*, *Screen lock set state*.
- Eigener Bedienungshilfen-Dienst „FlowPilot“. Er baut aus dem Bildschirm ein UI-XML-Dokument (aktives Fenster oder alle Fenster eines Displays), das man mit XPath abfragt. Dazu Element- und globale Aktionen, Gesten, Tastenereignisse, Textfelder, Toasts und Fingerabdruck-Gesten.
- Zweiter Dienst „FlowPilot button“ nur für den Bedienungshilfen-Knopf; Geräteadministrator nur mit der Sperr-Policy.
- Neuer Ausgang **UP** (für *Key pressed*), rechts am Block.
- Neue Privilegien **read and control the screen (accessibility service)**, **accessibility button** und **lock the device (device administrator)**.
- „Current values“ bei *Software keyboard visible?*, *Split-screen mode enabled?* und *Fullscreen*.

### Geändert
- **Block-Editor:** Auswahlfelder mit mehr als 8 Einträgen (z. B. die 47 Aktionen von *Interact*, *Screen orientation set*) öffnen jetzt als Dropdown statt als lange Radio-Liste.

### Tests
- `UiLayoutTest` (9), `AccessibilityBlocksTest` (22), Screenshot `block_editor_interact`. Insgesamt 595 Tests.

### Doku
- `RESEARCH.md` §32, `ARCHITECTURE.md` (Umsetzung 0.24.0), `MISSING.md`, Flow-Schema (`"up"`).

## [0.23.0] – 2026-12-12 – Interface: Gerätezustand, Displays, Benachrichtigungen; Block-Editor nach V12
### Hinzugefügt
- **17 Blöcke** (jetzt 281): *Car mode enabled?*, *Car mode set state*, *Device docked?*, *Device secure?*, *Device unlocked?*, *Display on?*, *Display metrics get?*, *Display query*, *Hardware keyboard visible?*, *Screen orientation?*, *Screen orientation set*, *Wired headset plugged?*, *Color pick?*, *Notification posted?*, *Notification action*, *Notification interact*, *Notification snooze*.
- Benachrichtigungen anderer Apps über FlowPilots Benachrichtigungs-Listener (derselbe wie für Media playing?). Der Privileg-Text sagt das jetzt.
- Farbwahl-Dialog mit Farbton, Sättigung, Helligkeit, Deckkraft und Hex-Feld.
- „Current values“ der Zustandsblöcke (Automodus, Sperre, Display, Tastatur, Headset).

### Geändert (Video V12)
- **Block-Editor:** Paket-Felder haben eine App-Auswahl im Feld (Pfeil) mit Suche, Icons und Paketnamen; der „Pick app“-Knopf entfällt. Unter dem Titel steht nur noch der erste Satz der Beschreibung, der ganze Text und die Feld-Hilfen stehen unter „?“. „Current values“ bleibt.
- **Flowchart:** Wartende Entscheidungen heißen „When …“, z. B. „When media playing "org.example.player"“.

### Tests
- `DeviceUiBlocksTest` (15), `BlockLabelTest` (2), Screenshots `block_editor_media_playing`, `block_editor_notification_posted`, `dialog_color_pick`. Insgesamt 564 Tests.

### Doku
- `RESEARCH.md` §31, `docs/VIDEO_ANALYSIS.md` V12, `ARCHITECTURE.md` (Umsetzung 0.23.0), `MISSING.md`.

## [0.22.0] – 2026-12-12 – Kalender, Kontakte, Content-Provider, Datenbanken, Wecker, Sync
### Hinzugefügt
- **18 Blöcke** (jetzt 264): *Calendar event add*, *Calendar event get*, *Calendar event query?*, *Calendar pick?*, *Contact query?*, *Contact pick?*, *Content insert*, *Content update*, *Content delete*, *Content provider call*, *Database query*, *Database modify*, *Alarm?*, *Alarm add*, *Timer add*, *Account sync request*, *Account sync enabled?*, *Account sync set state*. Content hat damit 25 von 30 Blöcken.
- *Calendar event query?* wartet mit „When transition“ auf Beginn oder Ende passender Termine, mit Offsets und Glob-Filtern. Neue Termine bemerkt der Block über die Änderungsmeldung des Kalenders.
- *Alarm?* meldet den nächsten Wecker. Mit „When changed“ wartet er auf Änderungen, mit „When triggered“ auf Klingeln oder Löschen.
- SQLite-Dateien mit typisierten Parametern; „Bigint“ liefert exakte 64-Bit-Zahlen als Text.
- Neue Privilegien **read and add calendar events** und **read contacts**. Neue Manifest-Berechtigungen `SET_ALARM`, `READ_SYNC_SETTINGS` und `WRITE_SYNC_SETTINGS`.

### Tests
- `PersonalBlocksTest` (21), Screenshot `block_editor_calendar_event_add`. Insgesamt 544 Tests.

### Doku
- `RESEARCH.md` §30, `ARCHITECTURE.md` (Umsetzung 0.22.0), `MISSING.md`. Dort wurde auch korrigiert, dass die Wecker-Blöcke in Automates Index unter Content stehen.

## [0.21.0] – 2026-12-12 – Take picture, Video record, Screenshot
### Hinzugefügt
- **4 Blöcke** (jetzt 246): *Take picture*, *Video record*, *Video record stop*, *Screenshot*. Camera & sound hat damit 48 von 52 Blöcken.
- Fotos und Videos ohne Vorschau über camera2 (Blitz, Fokus, Szene, Weißabgleich, Effekt, Zoom, Exif-Ort, Auslösegeräusch).
- Screenshot mit Shizuku ohne Rückfrage (`screencap`), sonst über Androids Bildschirmaufnahme.
- Neues Privileg **take pictures and record video**; der Vordergrund-Dienst bekommt den Kameratyp und während eines Screenshots den Typ `mediaProjection`.
- „Current values“ von *Take picture*: unterstützte Bildgrößen.

### Tests
- `CameraBlocksTest` (11), Screenshot `block_editor_take_picture`. Insgesamt 522 Tests.

### Doku
- `RESEARCH.md` §29, `ARCHITECTURE.md` (Umsetzung 0.21.0), `MISSING.md`.

## [0.20.0] – 2026-12-12 – Camera & sound, Teil 2
### Hinzugefügt
- **18 Blöcke** (jetzt 242): *Audio record*, *Audio record stop*, *Sound level?*, *Speech recognition*, *Audio device recording?*, *Image load*, *Image unload*, *Image write*, *Image crop*, *Image flip*, *Image rescale*, *Image rotate*, *Image sample color*, *Media store add*, *Media tags read*, *QR code generate*, *Capture image?*, *Capture video?*. Die Kategorie hat damit 44 von 52 Blöcken.
- Eigener QR-Encoder (alle Versionen und Fehlerkorrektur-Stufen), PNG/JPEG/WebP/SVG.
- Neues Privileg **record audio**; der Vordergrund-Dienst bekommt zusätzlich den Typ `microphone`, wenn die Berechtigung da ist und Android es erlaubt.
- Datei-Pfade in Intent-Extras vom Typ Uri werden über den FileProvider freigegeben (für `EXTRA_OUTPUT`).
- „Current values“: Sound level, laufende Aufnahmen.

### Tests
- `MediaBlocksTest` (24) mit QR-Referenzmatrizen, Screenshot `block_editor_qr_code_generate`. Insgesamt 510 Tests.

### Doku
- `RESEARCH.md` §28, `ARCHITECTURE.md` (Umsetzung 0.20.0), `MISSING.md`.

## [0.19.0] – 2026-12-11 – Connectivity
### Hinzugefügt
- **20 Blöcke** (jetzt 224): *Data network default?*, *Mobile data network type?*, *Wi-Fi network connected?*, *Wi-Fi signal strength?*, *Wi-Fi network scan*, *Wi-Fi network pick?*, *HTTP request*, *HTTP accept*, *HTTP response*, *Ping?*, *Wake-on-LAN send*, *Network service discover*, *Network throughput?*, *Data usage*, *Wi-Fi hotspot enabled?*, *USB device attached?*, *USB configured?*, *Restrict background data enabled?*, *Restrict background data set state*, *Infrared transmit*. Die Kategorie hat damit 40 von 51 Blöcken.
- Eigener kleiner HTTP-Server für *HTTP accept*/*HTTP response* (Loopback oder alle Interfaces).
- „Current values“: Standardnetz, Mobilfunktyp, verbundenes WLAN, Signalstärke, Hotspot, USB-Geräte und -Funktionen, Data Saver.
- Berechtigung `TRANSMIT_IR`; Infrarot, USB-Host und WLAN als optionale Hardware.

### Behoben
- `HttpServerHub`: Eine Anfrage, die genau beim Stoppen der Fiber ankommt, bekommt sofort 503, statt bis zum Timeout zu hängen.

### Tests
- `NetBlocksTest` (28) mit echten Loopback-Tests für Server und Client, Screenshot `block_editor_http_request`.

### Doku
- `RESEARCH.md` §27, `ARCHITECTURE.md` (Umsetzung 0.19.0), `MISSING.md`.

## [0.18.0] – 2026-12-11 – Camera & sound
### Hinzugefügt
- **24 Blöcke** (jetzt 204): *Audio volume?*, *Audio volume set*, *Audio stream muted?*, *Audio stream set mute*, *Microphone muted?*, *Microphone set mute*, *Speakerphone on?*, *Speakerphone set state*, *Audio device connected?*, *Audio player control*, *Media playing?*, *Sound play*, *Sound stop*, *Tone play*, *Tone stop*, *Ringtone pick?*, *Speak*, *Speak stop*, *Speak to file*, *Vibrate*, *Vibrate stop*, *Flashlight enabled?*, *Flashlight set state*, *Camera available?*. Die Kategorie hat damit 26 von 52 Blöcken.
- Vibrationsmuster als Zahl (vordefiniert), Text (Morse) oder Array; Taschenlampe mit Helligkeit (Android 13+) und automatischem Ausschalten am Fiber-Ende.
- Neues Privileg **read media sessions (notification access)** für *Media playing?* und Transport controls.
- „Current values“: Lautstärke, Stumm, Mikrofon, Lautsprecher, verbundene Audiogeräte, laufender Titel, Taschenlampe, Kameras, TTS-Engines.

### Tests
- `SoundBlocksTest` (22), Screenshot `block_editor_sound_play`. Insgesamt 456 Tests.

### Doku
- `RESEARCH.md` §26, `ARCHITECTURE.md` (Umsetzung 0.18.0), `MISSING.md`.

## [0.17.1] – 2026-12-11 – Wetterquelle wählbar
### Hinzugefügt
- **Einstellungen → Weather:** Quelle für *Weather?* wählen: Open-Meteo (Standard, ohne Konto) oder OpenWeatherMap (wie Automate) mit eigenem kostenlosen API-Schlüssel. Der Schlüssel wird verschlüsselt gespeichert; Link zur Anmeldung bei openweathermap.org.
- OpenWeatherMap: aktuelles Wetter, 3-Stunden-Vorhersage bis 5 Tage, Tagesvorhersage bis 16 Tage (nur mit bezahltem Abo, dann nur Temperatur wie bei Automate).

### Tests
- 3 neue Tests in `LocationBlocksTest` (jetzt 23). Insgesamt 433 Tests.

### Doku
- `RESEARCH.md` §25.4, `ARCHITECTURE.md`, `MISSING.md`.

## [0.17.0] – 2026-12-11 – Location
### Hinzugefügt
- **10 Blöcke** (jetzt 180), die ganze Kategorie Location: *Location get*, *Location at?*, *Location mock*, *Location pick?*, *Location provider enabled?*, *Location provider set state*, *Location show*, *Geocoding?*, *Geocoding reverse?*, *Weather?*.
- Ortung ohne Google Play services (Plattform-Provider `fused` ab Android 12); *Location at?* prüft selbst statt per Geofence.
- **Kartendialog** für *Location pick?* mit OpenStreetMap-Kacheln (Cache 7 Tage, Attribution), Radius-Regler und „My location“.
- *Weather?* über Open-Meteo (ohne API-Schlüssel).
- „Current values“: bekannter Standort, Entfernung zum Ziel, Ortung an/aus.

### Tests
- `LocationBlocksTest` (20), Screenshots `dialog_location_pick`, `block_editor_location_at`. Insgesamt 430 Tests.

### Doku
- `RESEARCH.md` §25, `ARCHITECTURE.md` (Umsetzung 0.17.0), `MISSING.md`.

## [0.16.0] – 2026-12-11 – Apps
### Hinzugefügt
- **20 Blöcke** (jetzt 170): *App start*, *App decision?*, *Service start*, *Broadcast send*, *Broadcast decision?*, *Broadcast receive*, *Resolve activity?*, *Resolve receiver?*, *Resolve service?*, *Preferred activity?*, *App installed?*, *App in foreground?*, *App kill*, *App kill background*, *App list*, *App pick?*, *App usage*, *App clear cache*, *AppOp mode?*, *AppOp mode set*. Die Kategorie Apps hat damit 22 von 43 Blöcken.
- Extras als Dictionary mit Automates Umwandlungstypen (`{"count" as Int: 3}`, Uri, ComponentName, Rect, Bundle, Intent, Arrays/Listen …); empfangene Extras behalten ihren Typ.
- Knöpfe „Pick activity“ (App start, App decision?, App in foreground?) und „Pick app“ im Block-Editor.
- *Broadcast receive* mit „Boot completed“ geht nach dem nächsten Gerätestart weiter.
- Neues Privileg **usage access** (App in foreground?, App usage, Größen bei App installed?); „appear on top“ wird jetzt bei Flows mit *App start* angezeigt.

### Tests
- `AppBlocksTest` (20), Screenshot `block_editor_app_start`. Insgesamt 408 Tests.

### Doku
- `RESEARCH.md` §24, `ARCHITECTURE.md` (Umsetzung 0.16.0), `MISSING.md`.

## [0.15.1] – 2026-12-11 – Ruhigere Farben
### Geändert
- **Weniger farbige Oberfläche:** neutrale Graphit-Flächen statt Blau-Schwarz, nur noch ein gedämpfter Petrol-Akzent, Zweit- und Drittfarbe grau.
- Kategorie-, Anschluss- und Statusfarben sind entsättigt, aber weiter unterscheidbar.
- Bloom stark reduziert (0.2 statt 1.0); keine Cyan→Magenta-Verläufe mehr in Trennlinie und FAB; Abschnittstitel grau.
- Funktionen unverändert.

### Tests
- Alle 388 Tests grün, alle Screenshots neu erzeugt.

## [0.15.0] – 2026-12-11 – Battery & power
### Hinzugefügt
- **12 Blöcke** (jetzt 150): *Battery charging?*, *Battery level?*, *Battery properties*, *Power source plugged?*, *Device interactive?*, *Device doze mode active?*, *Device doze mode set state*, *Device keep awake*, *Device reboot*, *Device restart*, *Device shutdown*, *Display power mode?*. Die Kategorie hat damit 14 von 17 Blöcken.
- Die Prüf-Blöcke kennen When changed und zeigen ihre Werte live unter „Current values“.
- *Device reboot/restart/shutdown* gehen nach dem Hochfahren weiter (mit „Run on system startup“) und starten nicht erneut.

### Tests
- `PowerBlocksTest` (14), Screenshot `block_editor_battery_level`.

### Doku
- `RESEARCH.md` §23, `ARCHITECTURE.md` (Umsetzung 0.15.0), `MISSING.md`.

## [0.14.0] – 2026-12-11 – Systemschalter
### Hinzugefügt
- **12 Blöcke** (jetzt 138): *Wi-Fi enabled?* / *Wi-Fi set state*, *Airplane mode enabled?* / *Airplane mode set state*, *Mobile data enabled?* / *Mobile data set state*, *NFC enabled?* / *NFC set state* (Connectivity), *Power save mode enabled?* / *Power save mode set state* (Battery & power), *Night mode enabled?* / *Night mode set state* (Interface).
- Die „enabled?“-Blöcke kennen Immediately und When changed und zeigen den Zustand live unter „Current values“.
- Die „set state“-Blöcke schalten über den privilegierten Dienst (Shizuku) und prüfen das Ergebnis; ohne Shizuku sagt die Meldung, was zu tun ist.

### Korrigiert
- MISSING.md nannte einen Block „Time zone set“; den gibt es in Automate nicht.

### Tests
- `SwitchBlocksTest` (13), Screenshot `block_editor_wifi_set_state`.

### Doku
- `RESEARCH.md` §22, `ARCHITECTURE.md` (E28, Umsetzung 0.14.0), `MISSING.md`.

## [Phase 6] – 2026-12-11 – Feinschliff (Version 0.13.0)
### Hinzugefügt
- **Einstellungen → Interface** (wie V2): *First day of week* (Device default, Monday, Sunday, Saturday; gilt für Datumsdialoge), *Always edit flowchart* (Antippen eines Flows öffnet den Flowchart), *Lock flowchart by default*, *Notification channels* (öffnet die Benachrichtigungs-Einstellungen der App).
- **Liste der Startpunkte**: Hat ein Flow mehrere Flow beginnings, fragt Start, wo der Flow beginnen soll. „Title“ und „Hidden“ wirken jetzt.
- **Ansicht pro Flow**: Zoom und Ausschnitt des Flowcharts bleiben gespeichert.
- **Hilfe pro Block** ausführlicher: Kategorie, Art, Hinweis, Ausgänge und Berechtigungen.

### Tests
- `StartingPointsTest` (2), `WeekStartTest`, neue Fälle in `FlowEditorControllerTest` und `FlowRepositoryTest`, Screenshots `starting_points` und `block_help`.

### Doku
- `RESEARCH.md` §21, `ARCHITECTURE.md` (Umsetzung 0.13.0), `MISSING.md`.

## [Phase 6] – 2026-12-11 – Import/Export, Backup, Keep running (Version 0.12.0)
### Hinzugefügt
- **Flow teilen**: Symbol in der Werkzeugleiste der Flow-Details (wie Automate, V1/V7). Teilt den Flow als lesbare Datei `<Titel>.flow.json`.
- **Export to file** (⋮ in den Flow-Details) und **Import flow** (⋮ in der Flow-Liste). Flow-Dateien lassen sich auch aus Dateimanagern und anderen Apps öffnen oder an FlowPilot teilen.
- **Backup** aller Flows und **Restore backup** in den Einstellungen. Ein kaputter Flow im Backup hält die anderen nicht auf; die Meldung nennt ihn.
- **Keep running** in den Einstellungen: Schritte für den eigenen Hersteller (Xiaomi/Redmi/POCO: Autostart, Akku „No restrictions“, Pop-up-Fenster; Samsung, Huawei/Honor, OnePlus/Oppo/Realme) mit direkten Knöpfen und Link zur passenden Seite von dontkillmyapp.com.
- **Recovery**: „Stop all flows“ in den Einstellungen und der Link `flowpilot://stop_all_flows`, beide mit Rückfrage (wie Automates Wiederherstellungs-Link).

### Grenzen
- Automate-`.flo`-Dateien lassen sich nicht importieren (binäres, undokumentiertes Format); FlowPilot meldet das klar.
- Einstellungen und Konten sind nicht im Backup.

### Tests
- `FlowTransferTest` (8): Teilen und Import, Id-Kollision, Backup/Restore, kaputter Flow im Backup, fremde Dateien, Dateinamen. `KeepRunningTest` (2).

### Doku
- `RESEARCH.md` §20, `ARCHITECTURE.md` (E27, Umsetzung Phase 6), `MISSING.md`.

## [0.11.0] – 2026-12-11 – Zuverlässiger: privilegierter Dienst (Shizuku), robusteres Bluetooth
### Hinzugefügt
- **Privilegierter Dienst über Shizuku** (E26): FlowPilot startet einen eigenen kleinen Dienst mit Shell- oder Root-Rechten. Einrichten unter Einstellungen → Privileges → „use the privileged service (Shizuku)“ (Antippen führt zu Download, Start oder Erlaubnis).
- **2 Blöcke** (jetzt 126), Kategorie Apps: *Shell command* und *Shell command privileged*, mit Standard output text, Standard error text und Exit code wie in Automate.

### Verbessert
- *Bluetooth set state* schaltet mit Shizuku auch auf Android 13+ direkt an und aus.
- *Bluetooth device connect / disconnect / unpair*, *Bluetooth device active set*, *Bluetooth tethering enabled? / set state* nutzen zuerst den privilegierten Dienst, sonst wie bisher Reflection (jetzt auch auf Android 9+ freigeschaltet).
- *Bluetooth device connected?* erkennt zusätzlich Geräte ohne bekanntes Profil (z. B. Uhren) über einen Empfänger, der auch ohne laufenden Flow mitzählt; alte Einträge werden verworfen. Profile werden parallel abgefragt.
- *Bluetooth GATT read* versucht es bei vorübergehenden Fehlern (z. B. Status 133) bis zu 3-mal.
- *Bluetooth device scan* (LE) hält Androids Grenze von 5 Scans in 30 s ein, statt still nichts zu finden, und versucht es nach einem Registrierungsfehler noch einmal.
- Koppeln, Verbinden und GATT beenden vorher eine laufende Gerätesuche.
- Der gelbe Hinweis nennt jetzt Shizuku als zuverlässigeren Weg.

### Tests
- `ShellAndPrivilegedTest` (11): Shell-Blöcke mit Fakes, Befehlszeile zerlegen, Scan-Drosselung, Wiederholen, Zusammenführen der verbundenen Geräte.

### Doku
- `RESEARCH.md` §19, `ARCHITECTURE.md` (E26, Umsetzung 0.11.0), `MISSING.md`.

## [Phase 5.6] – 2026-12-11 – Paket 6 „Bluetooth“ (Version 0.10.0)
### Hinzugefügt
- **14 Blöcke** (jetzt 124):
  - Connectivity: Bluetooth enabled?, Bluetooth set state, Bluetooth device connected?, Bluetooth device connect, Bluetooth device disconnect, Bluetooth device pair, Bluetooth device unpair, Bluetooth device pick?, Bluetooth device scan, Bluetooth GATT read, Bluetooth tethering enabled?, Bluetooth tethering set state.
  - Camera & sound: Bluetooth device active set, Bluetooth SCO set state.
  - Damit hat der Bluetooth-Flow aus Video V7 alle Blöcke.
- **Geräteauswahl** für *Bluetooth device pick?*: erst die gekoppelten Geräte, dann laufend die in der Nähe gefundenen, mit Gerätetyp und Signalstärke. Gefiltert nach Device type (58 Geräteklassen wie „Audiovisual: Headphones“, V7) und Paired devices (dreistufig).
- **Knopf „PICK DEVICE“** im Block-Editor (V6): wählt ein gekoppeltes Gerät und füllt Device address und Device name.
- **Gelber Hinweis „not officially supported“** oben im Block-Editor bei Blöcken, die Android nur System-Apps erlaubt (connect, disconnect, unpair, tethering, active set), wie in V6.
- *Bluetooth device scan* liest bei Low Energy die Werbedaten: iBeacon, Eddystone (UID, URL, TLM), URI, txPower. Filter als Array von Dictionaries.
- *Bluetooth GATT read* kennt 18 Wertformate (u. a. uint8–64, sint8–64, float32/64, IEEE-11073 SFLOAT/FLOAT, UTF-8, Bytes als Hex) und nimmt ohne Angabe das Format, das das Gerät beschreibt. When changed wartet auf Benachrichtigungen.
- **Current values** live bei *Bluetooth enabled?* (On/Off) und *Bluetooth device connected?* (verbundene Geräte).
- **Privilegien** „connect to paired Bluetooth devices“ und „scan for nearby Bluetooth devices“.

### Grenzen (siehe MISSING.md §3)
- Bluetooth **ausschalten** geht ab Android 13 nur, wenn das System die versteckte Nachfrage zeigt; sonst Fehler mit Hinweis. Einschalten fragt den Nutzer.
- *connect* scheitert auf neuem Android meist (System-API), dann NO. Shizuku kommt in einem eigenen Paket.

### Tests
- `Package6BlocksTest` (18): alle Blöcke mit Fake-Bluetooth, Werbedaten-Parser, GATT-Formate, Geräteklassen und Filter, „Pick device“.
- Screenshots `block_editor_bluetooth_connect` und `dialog_bluetooth_pick`.

### Doku
- `RESEARCH.md` §18, `ARCHITECTURE.md` (E25, Umsetzung Paket 6), `MISSING.md`.

## [0.9.2] – 2026-12-10 – Auswahlmodus (Video V10) und „Current values“ (Video V11)
### Hinzugefügt
- **Auswahlmodus wie Automate:** Ein langer Druck auf einen Block wählt ihn aus. Das bisherige Menü Edit/Duplicate/Delete entfällt.
  - Oben steht dann „← 1 block“ mit Auswählen, Kopieren und ⋮. Ausgewählte Blöcke sind blau gefüllt, ihre Verbindungen dick gezeichnet.
  - Antippen nimmt einen Block dazu oder heraus. ← oder die Zurück-Taste beendet den Modus.
  - Auswählen → **All** wählt alle Blöcke. **By privilege usage** öffnet eine Liste der Privilegien des Flows mit Kontrollkästchen (CANCEL/SELECT). Vorbelegt sind die Privilegien der schon gewählten Blöcke.
  - **Kopieren** legt die Blöcke samt ihrer Verbindungen untereinander in die Zwischenablage der App („Copied 2 blocks“) und beendet den Modus.
  - **Einfügen** steht im normalen ⋮-Menü, auch in einem anderen Flow. Die Blöcke erscheinen in der Bildmitte mit neuen Nummern und sind danach ausgewählt; UNDO ist möglich. ⚠ Wo Automate „Einfügen“ anbietet, zeigt das Video nicht.
  - Im ⋮ der Auswahl: **Duplicate** und **Delete** (⚠ eigene Ergänzung, mit UNDO).
  - Während der Auswahl lassen sich Anschlüsse nicht ziehen (wie Automate 1.45.1).
- **Block-Gesten neu:** Antippen öffnet den Block, langer Druck wählt ihn aus, langer Druck und dann Bewegen zieht ihn (die Auswahl endet dabei). Ein schnelles Wischen über einen Block verschiebt jetzt die Ansicht statt den Block, wie bei den Anschlüssen.
- **„Current values“ live im Block-Editor:** Die Sensor-Blöcke zeigen den Messwert mit zwei Nachkommastellen und Einheit, laufend aktualisiert. Ohne Sensor bleibt das Feld leer.
  - Device orientation? zeigt Azimuth/Pitch/Roll, Pedometer die Schritte.
  - Ebenso: Time zone get, Ringer mode?, Screen brightness?, Screen off timeout?, System setting get (für den eingetragenen Namen).
- **Hinweis zum Stromverbrauch** (gelb) bei Sensor-Blöcken, mit dem Wert, den das Gerät für den Sensor meldet („Uses about 0.001 mA …“).
- **Einheiten vor dem Wert** in Zahlenfeldern (lx, °C, hPa, %, m/s², µT, cm, °, bpm).

### Geändert
- Sensor-Prüfungen (die 9 Bereichs-Blöcke und Device orientation?) haben jetzt **When changed als Standard**, wie in Automate. Auf der Fläche steht dann z. B. „When ambient light“. Bestehende Blöcke ohne gespeicherten Proceed-Wert warten deshalb jetzt auf Änderungen.
- **Azimut mit Vorzeichen** (−180…180°, 0 = Norden) statt 0…360°, wie Automate ihn anzeigt (V11).

### Tests
- `SelectionModeTest` (4, ganzer Bildschirm): Auswahl, Alle, Kopieren + Einfügen, Löschen + UNDO.
- `ConnectGestureTest` +5: Antippen, langer Druck, langer Druck + Ziehen, Wischen über einen Block, gesperrte Anschlüsse bei Auswahl.
- `FlowEditsTest` +4 (Kopieren/Einfügen/Mehrfach-Löschen) und `Package5BlocksTest` +2 (Standard, Live-Werte, Stromverbrauch).
- Screenshots `flow_editor_selection`, `block_editor_ambient_light`.

## [0.9.1] – 2026-12-10 – Fehler: Anschlüsse ließen sich nicht verbinden
### Behoben
- Die Berührungsfläche jedes Anschlusses (IN, OK, YES, NO …) lag in der **linken oberen Ecke des Blocks** statt auf dem Punkt. Der Gesten-Modifier stand vor `offset`. Gedrückthalten auf dem Punkt bewegte deshalb nur die Ansicht, Verbindungen entstanden nicht. Der Fehler bestand seit 0.8.0.
- Neuer Test `ConnectGestureTest` (Robolectric, echte Touch-Folge): Halten + Ziehen auf IN verbindet, Ablegen auf dem Block verbindet, schnelles Wischen schiebt nur die Ansicht, IN-Anschluss halten nimmt die Verbindungen auf. Ohne den Fix schlägt er fehl.

## [Phase 5.5] – 2026-12-10 – Paket 5 „Sensor“ (Version 0.9.0)
### Hinzugefügt
- **15 Blöcke** (jetzt 110): Ambient light?, Ambient temperature?, Atmospheric pressure?, Relative humidity?, Device acceleration?, Magnetic field strength?, Proximity?, Device hinge angle?, Heart rate?, Device orientation?, Pedometer, Significant device motion, Motion gesture, Physical activity, User asleep?.
- **Physical activity ohne Play Services** (E24): eigene Erkennung aus Schritten, Bewegung, Neigung und – mit dem Privileg „location“ – der GPS-Geschwindigkeit. Ausgabe wie Automate als Bitmaske `1 << Typ`. Damit hat dein Flow B alle Blöcke.
- **User asleep?** als eigene Schätzung alle 10 Minuten (Uhrzeit, Bildschirm, Helligkeit, Bewegung).
- **Motion gesture** mit Knopf „Record gesture“ im Block-Editor: Geste ausführen, still halten, fertig. Vergleich per Dynamic Time Warping.
- **Privilegien** physical activity, heart rate, location, location all the time.
- Tests: `Package5BlocksTest` (15) mit Fake-Sensoren, `MotionGestureTest` (3); Screenshot `block_editor_motion_gesture`.

### Doku
- `RESEARCH.md` §17, `ARCHITECTURE.md` (E24, Umsetzung Paket 5), `MISSING.md`.

## [0.8.1] – 2026-12-10 – Verbinden durch Gedrückthalten
### Geändert (auf deinen Wunsch)
- Verbindungen entstehen jetzt durch **Gedrückthalten** eines Anschlusses und Ziehen von Punkt zu Punkt. Ein kurzes Wischen über einen Anschluss verschiebt nur die Ansicht.
- Das lose Ende **rastet** auf dem nächsten IN-Anschluss ein (bis 28 dp Abstand). Loslassen irgendwo auf dem Block geht weiterhin.
- **Leichtes Vibrations-Feedback**: beim Aufnehmen, bei jedem Einrasten (kurzer Tick) und beim Verbinden (Bestätigung).
- Gleiches für den IN-Anschluss (alle eingehenden Verbindungen umhängen).
- Test: `FlowLayoutTest` (Einrasten).

## [Phase 5.4] – 2026-12-10 – Paket 4 „Inhalt, Dateien & Einstellungen“ (Version 0.8.0)
### Hinzugefügt
- **31 Blöcke** (jetzt 95):
  - Content: Account pick?, Content pick?, Content changed, Content read, Content write, Content query, Content view.
  - File & storage: File delete, File copy, File move, File exists?, File list, File make directory, File read text, File write, File pick?, Storage space?, Google Drive upload, Google Drive download, Google Drive list, Google Drive delete, Google Drive file exists?, Google Drive make directory.
  - Settings: System setting get, System setting set, Ringer mode?, Ringer mode set, Screen brightness?, Screen brightness set, Screen off timeout?, Screen off timeout set.
- **Google Drive ohne Play Services** (E23): Einstellungen → Accounts mit eigener OAuth-Client-ID, Anmeldung im Browser, Token verschlüsselt gespeichert.
- **Privilegien** access all files, modify system settings, modify secure settings (per ADB), access Do Not Disturb.
- **Auswahl-Dialoge**: System-Kontoauswahl, System-Inhaltsauswahl, eigene Dateiliste für File pick?.
- **Editor wie Video V9**: Block beim Ziehen halb durchsichtig mit mitlaufenden Verbindungen, Kontextleiste „“X” block“ mit DELETE (Ablegen dort löscht), Snackbars „Moved “X” block“ und „Added a connection“, beschriftete Anschlüsse (IN/OK/YES/NO/NEW/GO/DO), rechtwinklige Leitung beim Verbindungs-Ziehen, Auto-Scroll am Rand, Fläche wächst nach links/oben.
- Tests: `Package4BlocksTest` (22) mit temporärem Verzeichnis, Fake-Content, Fake-Einstellungen und Fake-Drive; `FlowEditsTest` (Wachsen nach oben); Screenshots `dialog_file_pick`, `settings_accounts`.

### Doku
- `RESEARCH.md` §16, `ARCHITECTURE.md` (E23, Umsetzung Paket 4), `docs/VIDEO_ANALYSIS.md` (V9), `MISSING.md`.

## [Phase 5.3] – 2026-12-10 – Paket 3 „Telefonie & Nachrichten“ (Version 0.7.0)
### Hinzugefügt
- **17 Blöcke** (jetzt 64):
  - Telephony: Call incoming, Call outgoing, Call state, Call number, Dial number, Call end, Call answer, USSD request, Mobile operator, Roaming, Subscription pick, Subscription default get.
  - Messaging: SMS send, SMS received, SMS sent, Compose SMS, Compose e-mail.
- **Sicherheitslimit** wie in Automate (Einstellungen → Safety): „Outgoing call limit“ und „SMS sent limit“, Standard 10 in 12 Stunden. Über dem Limit scheitern Call number und SMS send mit einem Fehler. Die Zählung überlebt Neustarts.
- **Privilegien** make phone calls, read phone status and identity, read call log, answer phone calls, send and view SMS messages. Antippen fragt die Berechtigung an; wird sie verweigert, öffnet sich die App-Info.
- **Privilegien pro Flow:** Die Detailseite zeigt neben den allgemeinen Privilegien nur die, die die Blöcke des Flows brauchen.
- Tests: `Package3BlocksTest` (16) mit Fake-Telefon, Fake-SMS und Fake-Limit; Screenshot `block_editor_sms_send`.

### Doku
- `RESEARCH.md` §15, `ARCHITECTURE.md` (E22, Umsetzung Paket 3, neuer Block), `MISSING.md`.

## [Phase 5.2] – 2026-12-10 – Paket 2 „Zeit & Oberfläche“ (Version 0.6.0)
### Hinzugefügt
- **18 Blöcke** (jetzt 47):
  - Date & time: Time await, Time window?, Time pick?, Date pick?, Duration pick?, Time zone get.
  - Interface: Dialog message, Dialog confirm?, Dialog input?, Dialog choice?, Dialog number?, Toast show, Notification show, Notification cancel, Clipboard get, Clipboard set.
  - Flow: Flow pick?, Flow beginning pick?.
- Neues Modul **`blocks`** für Blöcke mit Android-Bezug. Sie sprechen nur über Schnittstellen (`UiHosts`) mit Android, damit sie ohne Gerät testbar sind (E21).
- **Dialoge** (E20): Zuerst erscheint eine Benachrichtigung „Tap to respond“, ein Tipp öffnet den Dialog. Mit „Show window“ und dem neuen Privileg **„Appear on top“** öffnet sich das Fenster direkt. Wer die Benachrichtigung wegwischt, bricht ab (NO).
- Dialog-Fenster im Neon-Stil: Text mit Links, Eingabe mit Tastaturtyp und Regex, Auswahl (einfach/mehrfach), Zahlenrad und Schieberegler, Uhr- und Tastatur-Zeitwahl, Kalender, Dauer, Flow- und Startpunktliste.
- Engine: `waitFor` (Warten ohne Zeitgeber), Aufräumaktionen beim Fiber-Ende (`onFiberStop`, z. B. Benachrichtigung entfernen), eigene Uhr für Tests.
- Parametertyp **Mehrfachauswahl** (Wochentage, Monate, Linkify) und Vorschläge für Textfelder (Zeitzonen).
- Zeitzonenwechsel des Geräts gehen sofort in die Engine.
- Tests: `TimeBlocksTest` (8), `Package2BlocksTest` (15) mit Fake-Hosts; Screenshots `block_editor_time_await`, `dialog_confirm`, `dialog_input`, `dialog_choice`, `dialog_number`, `dialog_time_pick`.

### Geändert
- Die App nutzt `AndroidBlocks.registry(...)` statt `BlockRegistry.standard()`.
- Einstellungen → Privileges: neuer Eintrag „Appear on top“.
- **Mehr Kontrast:** Alle Bildschirme (Liste, Details, Flowchart, Laufzeit, Einstellungen, Block-Editor, Block-Auswahl) und die Dialoge haben einen etwas helleren, dunkel-schiefergrauen Hintergrund mit feinem Raster („Leinwand“). Blöcke und Eingabefelder sind dunkler, Kästchen und Auswahlpunkte haben einen hellen Rand. Die Abdunklung hinter Dialogen ist stärker.

### Doku
- `RESEARCH.md` §14, `ARCHITECTURE.md` (E20, E21, Umsetzung Paket 2), `MISSING.md`.

## [Phase 5.1] – 2026-12-10 – Paket 1 „Flow & General“ und Concurrency (Version 0.5.0)
### Hinzugefügt
- **19 Blöcke** (jetzt 29):
  - Flow: Subroutine, Go to, Label, Flow start, Flow stop.
  - General: Android version?, Array add, Array remove, Array set, Destructuring assign, Dictionary put, Dictionary remove.
  - Concurrency: Atomic load, Atomic store, Atomic add & load, Atomic compare & store?, Atomic clear all, Variables give, Variables take?.
- **52 Funktionen** der Ausdruckssprache (jetzt 93 von 103), u. a. Trigonometrie, distance/bearing, Hashes, Base64/Hex/URL, Mengen, filter/sift/associate, dateParts/dateParse, durationFormat/sizeFormat/coordFormat, runtime.
- Anschluss **N/A** (Go to ohne passendes Label), grau im Editor.
- Block-Editor: Variablenlisten (Returned variables, Given/Taken variables), Blockauswahl (Taker block), Abschnitt „Variable“ oben und **„Current values“** (Flow URI bei Flow beginning).
- Room-Schema 3: Tabelle `atomic` (AutoMigration 2→3). Atomics werden beim Löschen des Flows mit entfernt und verfallen, wenn der Flow geändert wird.
- Flow-URIs `flowpilot://flow/<id>[/beginning/<n>]`.
- Tests: `Package1BlocksTest`, `MoreBuiltinsTest`; Screenshots `block_editor_variables_give`, `block_editor_flow_beginning`.

### Geändert
- Die App nutzt `BlockRegistry.standard()`; die Engine kennt die Android-Version (`EngineSettings.androidSdk`).
- Ein ungültiger Startpunkt hinterlässt beim Start keinen leeren Lauf mehr.

### Doku
- `RESEARCH.md` §13 (Blöcke, Funktionen, Annahmen, Entscheidungen zu Drive und Xiaomi), `ARCHITECTURE.md` (E17–E19, Umsetzung Paket 1, neuer Block), `MISSING.md`.

## [Phase 4.2] – 2026-12-10 – Abgleich mit der Original-Doku
### Geändert (Verhalten wie Automate)
- Ausdrücke: Ein Vergleich von Werten verschiedener Art (z. B. Zahl und Text) liefert immer 0; `"5" = 5` ist jetzt falsch.
- Ausdrücke: `~` arbeitet vorzeichenlos auf 32 Bit (`~0` = 4294967295).
- *Fiber stop* ohne Fiber URI tut nichts mehr (stoppte vorher die eigene Fiber).
- *Log append* kürzt den Text auf 2048 Zeichen.
- *Failure catch*: Ist FAIL nicht verbunden, wird nicht mehr gefangen; die Fiber stoppt mit dem Fehler.
- Log-Zeile beim Fortsetzen nach Prozess-Ende: „Resumed after app restart“.

### Hinzugefügt
- `AutomateDocExamplesTest`: alle Beispiele der Automate-Ausdrucks-Doku als Tests.
- Tests für Fiber stop ohne URI, Log-Kürzung und unverbundenes FAIL.

### Doku
- `RESEARCH.md` §12.7: Ergebnisse aus der Original-Doku und Google Groups (Funktionsliste, Physical-activity-Bitmaske, Content changed, System setting get, Call number, Auswahlmodus/Kopieren, Hotspot, Blocknamen). §10.4 mit Status je Annahme.
- `MISSING.md`: 62 fehlende Funktionen, Auswahlmodus, Hotspot-Grenze; erledigte Fragen und Bitten entfernt.

## [Phase 4.1] – 2026-12-10 – Nachrecherche
### Geändert
- `RESEARCH.md` §12.6: Ergebnisse zu Neustart-Verhalten, Parallelstart, Debugging, Time window?, Location at?, Physical activity, Notification show, Call outgoing, Toast show, Dialog confirm?, Kopieren/Einfügen, Shizuku-Befehlen, Google Drive ohne Play Services und Xiaomi.
- `MISSING.md` §2–§5 entsprechend aktualisiert.
- Meldung beim verweigerten Parallelstart sinngemäß wie in Automate: „Already running from block N; parallel launches are disabled for this block“.

## [Phase 4] – 2026-12-10 – Laufzeitansicht, Debugging, Logs
### Hinzugefügt
- **Laufzeitansicht** (Käfer-Symbol oder RUNTIME auf der Detailseite):
  - Flowchart nur lesend mit Fiber-Markierungen (Lime läuft, Amber wartet, Magenta angehalten) und Zähler.
  - Haltepunkte per Antippen (roter Punkt), Fiber-Chips, Ansicht folgt der gewählten Fiber.
  - Debug-Leiste mit Step mode, STEP, CONTINUE, STOP FIBER.
  - Reiter Variables (Name, Typ, Wert) und Log.
- **Engine-Debugger:** Schritt-Modus und Haltepunkte pro Flow, `step`/`resumeDebug`, Ereignis `FiberPaused`, Log „Paused“.
- **Block-Log wie Automate:** I-Zeile mit vollem Blocknamen bei jedem Blockeintritt (abschaltbar), Log-Level-Filter.
- **Einstellungen** (Zahnrad in der Liste): Privilegien mit Erklärung, Run on system startup, Log level, Log block entries.
- **Persistenz** (Room-Schema 2, AutoMigration): Tabellen `log` (1000 Zeilen/Flow) und `runtime_state` (Fiber-Zustände).
- **Hintergrund:**
  - Foreground Service `specialUse` mit „N flows running“ und „Stop all“.
  - `BootReceiver` (Boot und App-Update).
  - Fortsetzen nach Prozess-Ende/Neustart über den Boot-Zähler (E13).
  - `AlarmTimer` mit AlarmManager (exakt, wenn erlaubt; Wake up mit Wakelock).
- **Privilegien:** show notifications, schedule exact alarms, ignore battery optimizations, ignore app hibernation. Kontrollkästchen öffnen die Systemeinstellung.
- **Editor-Gesten aus Video V8:**
  - Verbindung auf einen anderen Block ziehen = verschieben; auf leere Fläche = löschen.
  - IN-Anschluss ziehen nimmt alle eingehenden Verbindungen mit.
  - Kontextleiste „A connection · DELETE“.
  - UNDO-Snackbars („Moved a connection“, „Deleted 2 connections“, „Edited “X” block“ …).
- `MISSING.md` (neu), `RESEARCH.md` §12, `docs/VIDEO_ANALYSIS.md` V7/V8.
- Tests: 7 neue Engine-Tests (Block-Log, Log-Level, Schritt-Modus, Haltepunkte, Parallelstart, Flow beginning ohne Eingang, Snapshot), 2 Editor-Tests, 2 Log-Repository-Tests, 3 neue Screenshots (Laufzeit ×2, Einstellungen). Insgesamt 161 Tests.

### Geändert
- **Immer dunkel** (E12): Hellmodus und dynamische Farben entfernt, Systemleisten immer mit hellen Symbolen.
- **Flow beginning wie in Automate (V7):** kein IN-Anschluss. Optionen Title, Parallel launch (Standard aus; ein zweiter Start vom selben Block wird abgelehnt), Hidden. Ausgabe „Fiber URI (deprecated)“.
- **Detailseite wie in V7:** Bearbeiten-FAB (Stift), Privilegienliste mit Kontrollkästchen, Kopf „Log (N B)“, Fehlerzeilen ganz rot, Log aus der Datenbank.
- Block-Editor: Abschnitt *Options* zeigt Proceed und Options-Parameter.
- Screenshots in `docs/screenshots` neu erzeugt (nur noch dunkel).
- App-Version 0.4.0.

## [Phase 3.1] – 2026-12-09 – Neon-Design
### Geändert
- **Neues Erscheinungsbild „Night city“** (Entscheidung E12): Neon-Cyan/Magenta auf Blau-Schwarz, abgeschrägte Ecken und leichter Bloom.
  - **Flowchart:** Kacheln mit Symbol wie in Automate, leuchtende Kanten und Anschlüsse, Hauptraster.
  - **Liste:** Karten; laufende Flows leuchten und haben ein pulsierendes Statuslicht.
  - **Detailseite:** Neon-Knöpfe START/STOP, Log als Terminal mit farbigen Log-Stufen.
  - **Block-Editor und Picker:** Abschnittstitel `// …`, Kategorie-Symbole.
  - **Launcher-Icon** in Neon.
  - **Hellmodus** mit gedämpften Farben.
- Dynamische Wallpaper-Farben standardmäßig aus.
- Blockhöhe 72 → 84 dp, Anschluss-Radius 7 → 6 dp.
- 4 zusätzliche Screenshot-Tests (dunkle Varianten, Fehlermarkierung).

## [Phase 3] – 2026-12-09 – Flow-Liste und einfacher Editor
### Hinzugefügt
- **Android-Build:** Convention-Plugins für Android-Library/-App, Compose, Hilt (KSP) und Room 3; compileSdk 37.2, targetSdk 37, minSdk 26. Debug-APK baut (`./gradlew :app:assembleDebug`).
- **Modul `data`:** Room-3-Datenbank (Tabelle `flows`, Schema exportiert) und `FlowRepository` (beobachten, laden, speichern, anlegen, duplizieren, löschen; unlesbare Flows werden gemeldet statt verworfen). 4 Tests.
- **Modul `ui-editor`:**
  - Flowchart mit Raster, Pan/Zoom, Verschieben, Verbinden/Trennen per Ziehen, rechtwinkligen Kanten, Fehlermarkierung.
  - Block-Picker mit Suche und Kategorien.
  - Block-Editor mit fx-Schalter, typgerechten Feldern, Syntaxprüfung, Variablenvorschlägen und Block-Hilfe.
  - Undo/Redo, Sperren, Go to, Variablen umbenennen, Eigenschaften.
  - 36 Tests.
- **Modul `app`:**
  - Navigation 3, Hilt, Material-3-Theme (hell/dunkel, dynamische Farben), eigenes Launcher-Icon.
  - Flow-Liste (Suche, Sortierung, laufende Fibers).
  - Flow-Detail (Start/Stop über die Engine, Log live, Eigenschaften, Duplizieren, Löschen).
  - Editor mit Autosave.
  - 4 Logik-Tests + 8 Screenshot-Tests (Robolectric/Roborazzi, Bilder in `docs/screenshots`).
- `expression`: `VariableRenamer` (Variable in Ausdrücken und Textvorlagen umbenennen, Funktionsnamen bleiben unberührt). 3 Tests.
- `RESEARCH.md` §11: Phase-3-Recherche, Workarounds und Quellen.

### Geändert
- `engine`: `BlockDefinition.deprecated`, `ParamSpec.section` (Input/Conditions) und `multiline`, `Choice.help`. For each „Until“ steht unter *Conditions*.
- `ARCHITECTURE.md`: Entscheidungen E9–E11, Umsetzungstabelle UI, Modulstand.

## [Phase 2] – 2026-12-09 – Engine, Ausdruckssprache, Basisblöcke
### Hinzugefügt
- **Gradle-Projekt:** Wrapper 9.9.3, Version Catalog (`gradle/libs.versions.toml`), `build-logic` mit Convention-Plugins, `.gitignore`.
- **Modul `model`:** Flow-Datenmodell (`Flow`, `Block`, `ParamValue`, `Port`), JSON lesen/schreiben (`FlowJson`), schrittweise Schema-Migration (`FlowMigrator`), Strukturprüfung (`FlowValidator`). 12 Tests, unter anderem Hin- und Rückweg der beiden Beispiel-Flows.
- **Modul `expression`:** Automate-nahe Ausdruckssprache.
  - Lexer, Pratt-Parser und Interpreter.
  - Typen null/number/bigint/text/array/dictionary.
  - Alle belegten Operatoren (`++`, `#`, `?:`, `//`, `%`, `+`-Umwandlung), Interpolation `{x;funktion;arg}`, Textvorlagen für feste Werte.
  - `Now`/`NaN` und 41 Funktionen.
  - 54 Tests, viele davon mit den Beispielen aus der Automate-Doku.
- **Modul `engine`:**
  - Fiber-Engine auf einem einzigen Ausführungs-Thread mit Block-Registry und vorab geprüften Flows (`CompiledFlow`).
  - Failure-catch-Logik mit Retry limit, Fork mit Variablenkopie, Stop with parent.
  - Drosselung von Endlosschleifen, Ereignisstrom für den Debugger, Log im Format `Zeit Level Fiber@Block: Text`.
  - Snapshot und Fortsetzen wartender Fibers.
  - 27 Tests mit virtueller Zeit.
- **10 Basisblöcke:** Flow beginning, Variable set, Expression true?, Delay, Fork, Fiber stop, Fiber stopped?, Failure catch, For each, Log append.
- `RESEARCH.md` §10: Phase-2-Recherche mit Quellen und Liste der Annahmen (⚠).

### Geändert
- Dauern im Flow-Format sind jetzt **Sekunden** wie in Automate (vorher Millisekunden). Schema-Beschreibung und Beispiel `driving_notifier` (`detectionInterval` 120) angepasst.
- `ARCHITECTURE.md`: Abschnitte Engine, Ausdruckssprache und „Neuen Block hinzufügen“ konkretisiert.

## [Phase 1] – 2026-12-09 – Architektur (Entwurf)
### Geändert
- Entscheidung E8: App-Oberfläche **Englisch** statt Deutsch; Blocknamen wie in Automate.

### Hinzugefügt
- `ARCHITECTURE.md`: Entscheidungen E1–E7 (Automate-nahe Ausdruckssprache, Variablen pro Fiber + Atomic, keine Play Services, Shizuku/Root für gesperrte Schalter, Textvorlagen, specialUse-FGS, SDK 37/AGP 9/Room 3), Modulstruktur mit zusätzlichem Modul `model` und `build-logic`, Datenmodell (Room-Tabellen), Engine-Konzept, Block-API, Anleitung „neuen Block hinzufügen“.
- `docs/schema/flow.schema.json`: JSON Schema v1 des Flow-Formats.
- `docs/examples/`: Testfälle „Driving / Riding Notifier“ und „Settings finder“ im neuen Format (gegen das Schema validiert).
- `RESEARCH.md` §9: Phase-1-Recherche (AGP 9 eingebautes Kotlin, Room 3, Bewegungssensoren ohne Play Services).

## [Phase 0] – 2026-12-09 – Recherche
### Hinzugefügt
- `RESEARCH.md`: Automate-Grundkonzepte (Blocktypen, Proceed, Fibers, Atomic-Variablen, Subroutine/Fork), Ausdruckssprache (Typen, Literale, Wahrheitswerte, Operatorgruppen, Interpolation, belegte Funktionen), vollständige Blockliste der installierten Automate-Version 1.54.0 (419 Blöcke, 16 Kategorien), ergänzte FlowPilot-Blockliste, Android-Einschränkungen bis Android 17 (API 37), aktuelle Bibliotheksversionen, offene Fragen, Quellen.
- `docs/VIDEO_ANALYSIS.md`: Analyse der sechs Bildschirmaufnahmen (ohne Ton), zwei Testfall-Flows („Settings finder“, „Driving / Riding Notifier“), abgeleitete UI-Anforderungen, Liste unklarer Stellen.

### Bekannte Lücken
- llamalab.com ist in der Cloud-Umgebung gesperrt; Automate-Doku nur über Suchauszüge ausgewertet (vollständige Funktionsliste und Operator-Rangfolge fehlen).
