# ARCHITECTURE.md – FlowPilot

Stand: Phase 5, Paket 3 (alle Module umgesetzt: `model`, `expression`, `engine`, `blocks`, `data`, `ui-editor`, `app`; Laufzeit, Debugger, Foreground Service und 64 Blöcke). Grundlage: [RESEARCH.md](RESEARCH.md), [docs/VIDEO_ANALYSIS.md](docs/VIDEO_ANALYSIS.md).

## 1. Festgelegte Entscheidungen
| Nr. | Entscheidung | Begründung |
|---|---|---|
| E1 | Ausdruckssprache **so nah wie möglich an Automate** (Syntax, Typen, Wahrheitswerte 1/0, `{…}`-Interpolation). | Deine Vorgabe; Automate-Flows lassen sich 1:1 abtippen. |
| E2 | **Variablenmodell wie Automate:** Variablen gehören der Fiber; Fork/Subroutine kopieren sie. Gemeinsame Werte nur über *Atomic*-Blöcke und *Variables give/take*. | Deine Vorgabe; vermeidet Wettlaufsituationen. |
| E3 | **Keine Google Play Services.** Bewegungserkennung selbst gebaut (GPS-Geschwindigkeit + Schrittsensor + Significant Motion), Standort über `LocationManager`. | Deine Vorgabe. |
| E4 | Gesperrte Systemschalter (WLAN, BT, mobile Daten, Flugmodus) über **Shizuku** (Bibliothek von Maven Central, kein Google-Dienst) bzw. optional Root. | Für normale Apps seit API 29/33 gesperrt (RESEARCH §5). |
| E5 | Feste Textwerte (fx aus) sind **Textvorlagen**: `{ausdruck}` darin wird ersetzt. | Im Video V1 sichtbar: `content://settings/{categoryName}` bei fx aus. |
| E6 | Engine läuft als **Foreground Service Typ `specialUse`**, Neustart nach Boot über `BOOT_COMPLETED`. | Einziger Typ ohne Laufzeit-Voraussetzungen, darf aus BOOT_COMPLETED starten (RESEARCH §5). |
| E7 | compileSdk **37.2** (Compose 1.13 verlangt ≥ 37.1), targetSdk **37**, minSdk **26**, AGP 9.5 mit **eingebautem Kotlin** (kein `kotlin-android`-Plugin), KSP statt kapt, **Room 3** (Coroutines, SQLiteDriver). | Aktuelle stabile Versionen (RESEARCH §6, Phase-1-Recherche unten). |
| E8 | **App-Sprache Englisch.** Alle Texte in `strings.xml` (Standard-Ressourcen englisch), damit später weitere Sprachen ergänzt werden können. Blocknamen identisch zu Automate (z. B. „Variable set“, „Call incoming“). | Deine Vorgabe (ersetzt „Deutsch“ aus dem ursprünglichen Prompt); gleiche Namen erleichtern das 1:1-Nachbauen. |
| E9 | **Navigation 3** (`NavDisplay`, Back-Stack als Liste von `@Serializable`-Schlüsseln) statt Navigation-Compose; jede Ziel-Seite bekommt einen eigenen ViewModel-Speicher. | Googles aktuelle Empfehlung für reine Compose-Apps (RESEARCH §11). |
| E10 | **Editor speichert automatisch** 0,6 s nach jeder Änderung (auch beim Verlassen); Undo/Redo bis 100 Schritte pro Sitzung. | Automate hat im Flowchart-Editor keinen Speichern-Knopf (Video-Analyse). |
| E12 | **Neon-Design („Night city“):** dunkles Blau-Schwarz, Neon-Cyan als Hauptfarbe, Magenta als Zweitfarbe, abgeschrägte Ecken (Cut corners), leichter **Bloom** um Blöcke, Kanten, Anschlüsse, aktive Karten und den FAB. Blockkacheln wie in Automate mit Symbol, Kurztext und Nummer. **Die App ist immer dunkel** (Phase 4): Es gibt keinen Hellmodus und keine dynamischen Wallpaper-Farben, die Systemleisten haben immer helle Symbole. **Seit 0.15.1 ruhiger:** neutrales Graphit statt Blau-Schwarz, nur noch ein gedämpfter Petrol-Akzent, Zweitfarben grau, Kategorie- und Anschlussfarben zur Hälfte Richtung Grau gemischt, Bloom auf 20 %, keine Farbverläufe mehr in Trennlinie und FAB, Abschnittstitel grau. | Deine Vorgabe („moderner, bisschen Cyberpunk, leichtes Bloom“, dann „Immer dunkel“, dann „Weniger farbig“). |
| E13 | **Fortsetzen nach Neustart wie Automate:** Fiber-Zustände werden bei jedem Wechsel (gestartet, wartet, angehalten, beendet) nach 0,5 s in `runtime_state` gespeichert, zusammen mit `Settings.Global.BOOT_COUNT`. Beim nächsten Prozessstart wird bei gleichem Boot-Zähler immer fortgesetzt. Nach einem Neustart wird nur mit „Run on system startup“ fortgesetzt. | RESEARCH §12.2. Ein Prozess-Ende durch Android soll keine Flows verlieren. |
| E14 | **Debugger ist eine eigene Gestaltung:** Schritt-Modus pro Flow, Haltepunkte pro Block, Einzelschritt und Fortsetzen. Eine angehaltene Fiber wartet *vor* dem Block. Haltepunkte gelten nur, solange die App läuft (nicht gespeichert). | Automates Debug-Funktionen sind nicht recherchierbar (RESEARCH §12.3). |
| E15 | **Einstellungen in SharedPreferences** statt DataStore. | Engine und Boot-Receiver müssen sie synchron lesen; es sind drei Werte. |
| E16 | **Log in Room** (Tabelle `log`), höchstens 1000 Zeilen pro Flow. Die Engine schreibt in einen Ringpuffer; der `RuntimeCoordinator` überträgt alle 250 ms gesammelt. | Log überlebt Prozess-Ende und Neustart, wie in Automate. |
| E17 | **Atomics in Room** (Tabelle `atomic`, Schema 3) mit dem Änderungsstempel des Flows. Ein anderer Stempel gilt als gelöscht: So verschwinden sie, wenn der Flow geändert wird, wie in Automate. | Automate-Doku (RESEARCH §13). Kein Aufräumlauf nötig. |
| E18 | **Flow-URIs** `flowpilot://flow/<id>` und `flowpilot://flow/<id>/beginning/<n>` für Flow start/stop und „Current values“. | Automate nutzt ebenfalls URIs; eigenes Schema statt Automates. |
| E19 | **Google Drive** später mit AppAuth und einer OAuth-Client-ID, die du in den Einstellungen einträgst. **Xiaomi:** Hinweis-Seite mit Links zu Autostart und Akku (Phase 6). | Deine Vorgabe „entscheide selbst“; ohne Play Services der einzige Weg (RESEARCH §13.3). |
| E20 | **Dialoge wie in Automate:** zuerst eine Benachrichtigung, Antippen öffnet ein durchsichtiges Fenster (`DialogActivity`). Mit „Show window“ und dem Privileg „appear on top“ öffnet es sofort. Wegwischen der Benachrichtigung = Abbrechen. | Automate-Doku jeder Dialog-Seite (RESEARCH §14); Android erlaubt Activity-Starts aus dem Hintergrund nur mit Ausnahmen. |
| E21 | **Android-Blöcke sind Klassen mit Plattform-Hosts** (`UiHosts`: Dialoge, Benachrichtigungen, Toasts, Zwischenablage, System). Die Blöcke liegen im Modul `blocks` und werden mit Test-Doubles auf der JVM getestet; die Android-Umsetzungen der Hosts liegen daneben (`blocks/…/android`), nur der Dialog-Host in `app` (braucht Compose und Theme). | Blöcke bleiben zustandslos und testbar; kein Android im Engine-Modul. |
| E23 | **Google-Konten ohne Play Services und ohne AppAuth:** Anmeldung im Browser mit einem eigenen OAuth-Client vom Typ „Desktop app“, Loopback-Umleitung `http://127.0.0.1:<port>` und PKCE (eigener kleiner Code, keine Bibliothek). Client-ID und -Secret trägst du in Einstellungen → Accounts ein; Veröffentlichungsstatus „In production“, sonst verfällt die Anmeldung nach 7 Tagen. Scope `drive` (voll), Drive REST v3 über `HttpURLConnection`. Das Refresh-Token liegt verschlüsselt (AndroidKeyStore, AES-GCM). Flows nennen nur die Konto-Adresse, wie Automate. Ersetzt den AppAuth-Teil von E19. | Google erlaubt für installierte Apps Loopback + PKCE; AppAuth bräuchte eine registrierte Umleitungs-URI pro Paketname und eine weitere Abhängigkeit (RESEARCH §16.2). |
| E24 | **Sensor-Blöcke ohne Play Services:** Sensoren über `SensorHost` (SensorManager, Trigger-Sensor, GPS-Geschwindigkeit). *Physical activity* und *User asleep?* sind **eigene Heuristiken** (Schrittfrequenz, Beschleunigung, Neigung, Geschwindigkeit bzw. Uhrzeit, Bildschirm, Helligkeit, Bewegung) mit Googles Zahlenwerten. *Motion gesture* nimmt die Geste im Block-Editor auf (`ParamType.GESTURE`, lineare Beschleunigung mit 50 Hz, als Text `g1:…` im Flow) und vergleicht per Dynamic Time Warping. | Googles Activity Recognition und Sleep API brauchen Play Services (E3); Automates Gesten-Verfahren ist unbekannt (RESEARCH §17.3). |
| E22 | **Telefonie und SMS über eigene Hosts (`PhoneHosts`: Telefon, Nachrichten, Sicherheitslimit).** Anrufe und SMS aus Flows zählen gegen ein Limit aus den Einstellungen (Standard wie Automate: 10 in 12 Stunden), gespeichert über Neustarts. Die Privilegien eines Flows werden aus den `permissions` seiner Blöcke abgeleitet. | Automate-Einstellungen → Safety (Video V2); Automate zeigt pro Flow nur die nötigen Privilegien. |
| E25 | **Bluetooth ohne Systemrechte:** öffentliche APIs, wo es sie gibt (Profil-Proxys, `createBond`, Discovery, `BluetoothLeScanner`, GATT, `setCommunicationDevice`). Für connect, disconnect, unpair, aktives Gerät und Tethering Reflection auf die versteckten/System-Methoden; scheitern sie, nimmt der Block NO bzw. meldet einen Fehler. Blöcke mit solchen Aufrufen zeigen den gelben Hinweis „not officially supported“ (`BlockDefinition.notice`). Bluetooth aus ab Android 13: versteckte Systemfrage `REQUEST_DISABLE`, sonst Fehler. Kein Shizuku in diesem Paket. | Android reserviert diese Aufrufe für System-Apps (RESEARCH §18.2); Automate nennt sie ebenfalls nicht offiziell unterstützt (V6). Shizuku liegt nicht im Offline-Cache. |
| E26 | **Privilegierter Dienst über Shizuku** (0.11.0): `PrivilegedService` ist ein Shizuku-UserService (eigener Prozess mit Shell- oder Root-UID) mit einem kleinen Binder-Protokoll (`PrivilegedProtocol`: EXEC, BLUETOOTH, DESTROY). `ShizukuPrivilegedHost` bindet ihn bei Bedarf (15 s), `ShizukuAccess` meldet den Zustand und den nächsten Schritt. Bluetooth-Blöcke nutzen den Dienst zuerst, sonst Reflection (E25). Dazu Shell command / Shell command privileged. | Die Shell-UID hat `BLUETOOTH_PRIVILEGED`, `MODIFY_PHONE_STATE`, `TETHER_PRIVILEGED` (RESEARCH §19). Shizuku ist der verbreitete Weg ohne Root und kommt ohne Play Services aus. |
| E27 | **Flow-Dateien als lesbares JSON** (0.12.0): Teilen/Export = `FlowDocument` (`.flow.json`), Backup = `FlowBackup` (`flowpilot.backup`, jeder Flow mit eigener Schema-Version). Import behält freie Ids, Restore ersetzt gleiche Ids und behält den Rest. Dateizugriff nur über das Storage Access Framework. | Automates `.flo` ist binär und undokumentiert; JSON ist prüfbar, versionierbar und schon das Speicherformat (E2). |
| E28 | **Systemschalter über eine gemeinsame Steuerung** (0.14.0): `SwitchHost` liest Zustände und kennt die erlaubten App-Wege, `SwitchCommands` die Shell-Befehle je Schalter und Android-Version, `SwitchControl` probiert sie über den privilegierten Dienst und prüft jeden durch Zurücklesen. | Android erlaubt Apps das Schalten kaum noch; Befehle unterscheiden sich je Version und Hersteller, ein Zurücklesen erkennt stille Fehlschläge. |
| E29 | **Eigener privilegierter Dienst** (0.50.0): FlowPilot koppelt sich selbst mit dem WLAN-Debugging des Geräts (127.0.0.1) und startet `PrivilegedMain` per `app_process`. Der Binder kommt über einen Provider, den nur Shell und Root aufrufen dürfen; der Dienst antwortet nur FlowPilots UID. Der ADB-Schlüssel liegt verschlüsselt im App-Speicher. Ersetzt E26 als Standard. | Keine Zusatz-App nötig (Wunsch des Nutzers); Shizuku bleibt als Alternative. |
| E30 | **Auswahl im Feld** (0.51.0): `ParamPicker` am `ParamSpec` sagt, was ein Textfeld anbietet (App, Kamera, Ordner, Ordner für eine Datei). Der Wert bleibt normaler Text, Ausdrücke bleiben möglich. Beim Ordnerwechsel bleibt ein eingetippter Dateiname stehen; geschweifte Klammern in Ordnernamen werden maskiert. | Auswählen statt tippen, ohne neuen Parametertyp. |
| E31 | **Bearbeiten stoppt den laufenden Flow** (0.51.0): verglichen werden die Blöcke ohne Position und Kommentar. | Ein laufender Flow behält sonst unbemerkt seine alten Blöcke. |
| E32 | **KI als Block** (0.52.0): `AiHost` gibt den Blöcken das Modell des Assistenten. Der Block prüft die Form der Antwort (Zahl, Ja/Nein, Auswahl, JSON), fragt einmal nach und scheitert dann. Ein Mutex lässt nur eine Antwort zugleich rechnen. | Flows brauchen verlässliche Werte statt freiem Text; ein zweites geladenes Modell passt nicht in den Speicher. |
| E33 | **Modelle** (0.53.0): `ModelHub` sucht, `ModelDownloads` lädt über Androids Download-Dienst, `AssistantSettings` kennt alle Modelldateien. Eine Datei wird erst nach Prüfung von Größe und SHA-256 zum Modell. | Mehrere GB laden dauert länger, als die App offen bleibt; eine halbe Datei würde die Laufzeit abstürzen lassen. |
| E34 | **Agent** (0.53.0): *AI agent?* benutzt dieselbe `Assistant`-Schleife wie der Chat, ergänzt durch `AgentMode` (Werkzeuge, Regeln, Rückfrage). Die App liefert über `AgentHost` Engine, Freigaben und Flow-Speicher. | Eine Logik für Chat und Block; die Rückfrage sitzt vor der Ausführung und nicht im Prompt. |
| E35 | **Modelle nur bei Bedarf** (0.54.0): `LazyModel` lädt bei der ersten Nutzung und gibt nach einer Frist, bei Speichermangel oder beim Verlassen der App frei. Gespräche liegen als Text vor und werden mit dem neu geladenen Modell fortgesetzt. `ChatEngine` trennt die native Bibliothek ab. | Modelle sind der größte Speicherverbraucher; ohne Trennung wäre das Verhalten nicht testbar. |
| E36 | **Stimmen** (0.54.0): `VoiceModels` liefert Töne, `AndroidAudioHost` spielt sie ab oder schreibt WAV. Eine Stimme ist ein Engine-Name mit `voice:`. | Alle Sprachblöcke können sie nutzen, ohne neue Felder. |
| E37 | **Dokumente** (0.54.0): `DocumentText` liest alle Formate ohne Zusatzbibliothek und wählt passende Abschnitte aus. | Keine weitere Abhängigkeit; kleine Modelle haben wenig Platz. |
| E11 | Hilt nur im Modul `app`. `ui-editor` enthält zustandslose Composables plus einen reinen Kotlin-Controller (`FlowEditorController`), der ohne Android getestet wird. | Testbarkeit, klare Trennung. |

## 2. Modulstruktur
```
build-logic/        Gradle-Convention-Plugins (Android-Library, JVM-Library, Compose, Hilt)
model/        JVM   Flow-Modell (Flow, Block, ParamValue, Ports), JSON-Serialisierung, Schema-Migration
expression/   JVM   Lexer, Parser, AST, Interpreter, Value-Typen, eingebaute Funktionen
engine/       JVM   Fiber-Scheduler, Block-Registry, BlockDefinition-API, Flusssteuerungs-Blöcke
blocks/       AAR   Android-Blöcke (ab Paket 2: Zeit-Dialoge, Oberfläche), Host-Schnittstellen (UiHosts) und ihre Android-Umsetzungen
data/         AAR   Room-3-Datenbank, Repositories, DataStore-Einstellungen, Import/Export
ui-editor/    AAR   Compose: Flowchart-Canvas, Block-Picker, Block-Editor
app/          APK   Activity, Navigation, Flow-Liste, Laufzeitansicht, Einstellungen, Foreground Service, Boot-Receiver, Alarme, Hilt-Graph
```
Abhängigkeiten (Pfeil = „hängt ab von“):
```
app ──► ui-editor ──► engine ──► expression
 │          │           │  └──► model
 │          └──────────►│ model
 ├──► blocks ──► engine
 └──► data ──► model
```
Begründung:
- **`model` ist ein zusätzliches Modul** gegenüber deiner Liste: Flow-Modell und JSON werden von `engine`, `data` und `ui-editor` gebraucht. Ohne eigenes Modul müsste `data` von `engine` abhängen.
- `model`, `expression`, `engine` sind **reine Kotlin/JVM-Module** → Unit-Tests laufen ohne Android-Emulator, die Engine bleibt strikt UI-frei.
- `blocks` enthält alles, was Android-APIs braucht; die Engine kennt nur die Schnittstelle.
- `build-logic` hält die Build-Dateien der Module kurz und einheitlich.

**Umsetzungsstand Phase 3:**
- `build-logic`: Plugins `flowpilot.jvm.library`, `flowpilot.kotlin.serialization`, `flowpilot.android.library`, `flowpilot.android.application`, `flowpilot.android.compose`, `flowpilot.hilt`, `flowpilot.room`; SDK-Stufen in `FlowPilotSdk.kt`.
- Fertig und getestet: `model`, `expression`, `engine`, `blocks` (seit Phase 5.2), `data`, `ui-editor`, `app`.
- Kotlin-Paket: `app.flowpilot.<modul>` (`ui-editor` → `app.flowpilot.editor`).
- Bauen: `./gradlew :app:assembleDebug` (Android-SDK mit Plattform `android-37.2`, JDK 17+). Testen: `./gradlew test`.
- Screenshot-Tests (Robolectric + Roborazzi) schreiben PNGs nach `app/build/outputs/roborazzi/`; eine Kopie liegt in [docs/screenshots](docs/screenshots).

## 3. Flow-Format (JSON) und Datenmodell
- Schema: [docs/schema/flow.schema.json](docs/schema/flow.schema.json) (JSON Schema 2020-12). Beispiele (gegen das Schema geprüft): [driving_notifier](docs/examples/driving_notifier.flow.json), [settings_finder](docs/examples/settings_finder.flow.json).
- Kernideen:
  - Blöcke haben eine **Nummer** (`id`), die nie wiederverwendet wird (`nextBlockNumber`).
  - Verbindungen liegen am Quellblock: `"exits": {"yes": 4, "no": 13}` – **pro Anschluss höchstens ein Ziel**, beliebig viele eingehende. So kann das Format keine ungültigen Mehrfachkanten enthalten.
  - Parameter: entweder `{"expr": "…"}` (fx an) oder `{"value": …}` (fx aus, Text als Vorlage, E5).
  - Ausgaben: `"outputs": {"callerNumber": "callernum"}`.
  - `proceed` speichert den Proceed-Modus.
- **Versionierung/Migration:** `schemaVersion` (ganzes Dokument) + `typeVersion` (pro Blocktyp). `FlowMigrator` führt eine Kette `v1→v2→…` auf dem rohen JSON aus, bevor in Kotlin-Klassen gelesen wird; Blocktypen können eigene Migrationen registrieren. Unbekannte Blocktypen bleiben beim Laden erhalten (Platzhalter-Block), damit nichts verloren geht.
- Anschlüsse: `in` (implizit), `ok`, `yes`, `no`, `fail` (Failure catch), `new` (Fork, Subroutine), `do` (For each), `go` (Flow beginning), `na` (Go to ohne passendes Label) – wie im Video bzw. in der Doku.
- Parameter vom Typ VARIABLES sind ein festes JSON-Array von Variablennamen (`""` = Position überspringen), BLOCK ist eine feste Blocknummer.

### Room-3-Tabellen (Modul `data`)
| Tabelle | Spalten (Auszug) | Zweck |
|---|---|---|
| `flows` | id (PK, UUID), title, description, json, schemaVersion, sortOrder, createdAt, modifiedAt | Flow-Definitionen (JSON als Text, Metadaten für Liste/Suche) |
| `runtime_state` | flow_id (PK), fibers (JSON-Liste von `FiberSnapshot`), saved_at | Laufzeitzustand → Fortsetzen nach Prozess-Ende/Neustart (E13). *Umgesetzt in Phase 4.* |
| `log` | id, flow_id, time, level (D/I/W/F), fiber_id, block_id, message, entered; Index (flow_id, time) | Flow-Log im Automate-Format `Zeit Level Fiber@Block: Text` (E16). *Umgesetzt in Phase 4.* |
| `atomic` | flow_id + name (PK), stamp, value (JSON per `ValueCodec`) | Atomic-Variablen pro Flow (E17). *Umgesetzt in Phase 5.1.* |
Schema-Version 3. Einstellungen (Log-Level, Blockeinträge loggen, Autostart) liegen in **SharedPreferences** (E15). Room-Schemas werden exportiert (`data/schemas`), Migrationen über `@AutoMigration` (1→2, 2→3), bei Umbenennungen mit `AutoMigrationSpec`.

## 4. Engine
- **Fiber** = Ausführungszeiger (aktuelle Blocknummer) + eigene Variablen + Elternbeziehung. Fibers laufen als Coroutines.
- **Ein gemeinsamer Ausführungs-Thread pro Engine** (`Dispatchers.Default.limitedParallelism(1)`): Blocklogik läuft nie gleichzeitig → keine Datenrennen bei Variablen/Atomics. Langsame Arbeit (HTTP, Dateien) wechselt innerhalb des Blocks auf `Dispatchers.IO`, Warten (Proceed „when …“) suspendiert nur die eigene Fiber.
- Ablauf pro Schritt: Parameter auswerten → `execute()` → Ausgaben zuweisen → Anschluss wählen → nächster Block. Kein Ziel am Anschluss = Fiber endet.
- **Fehler** stoppen die Fiber („Stopped by failure“), außer ein *Failure catch* liegt auf dem Weg davor → dessen `fail`-Anschluss.
- **Persistenz:** Beim Erreichen eines wartenden Blocks wird der Fiber-Zustand gespeichert. Nach Prozess-Ende/Neustart setzt die Engine wartende Fibers am selben Block fort (wie „Run on system startup: Resume running flows“).
- **Schutz:** Schrittbegrenzung pro Zeit (Endlosschleifen ohne Warten werden gedrosselt und geloggt), Sicherheitslimits für SMS/Anrufe (wie Automate: max. 10 in 12 h, einstellbar).
- **Debugging-Haken:** Engine meldet Ereignisse (FiberStarted, FiberWaiting, FiberResumed, FiberPaused, FiberStopped, FlowStopped, Logged) als `SharedFlow` → Laufzeitansicht, Schritt-für-Schritt-Modus (Phase 4).

### Umsetzung (Phase 4)
| Teil | Datei(en) | Inhalt |
|---|---|---|
| Block-Log | `engine/…/FlowEngine.kt`, `EngineSupport.kt` | Bei jedem Blockeintritt eine I-Zeile mit dem vollen Blocknamen (`LogEntry.entered = true`), abschaltbar mit `EngineSettings.logBlockEntries`. `EngineSettings.logLevel` filtert alles darunter. |
| Debugger | `FlowEngine.kt`, `Fiber.kt` | `setStepMode(flowId, on)`, `setBreakpoints(flowId, ids)`, `step(fiberUri)`, `resumeDebug(flowId)`. Vor jedem Block prüft `debugGate()` Schritt-Modus und Haltepunkte. Dann wartet die Fiber an einem `CompletableDeferred`, meldet `FiberPaused` und schreibt „D … Paused“. Stoppen funktioniert auch im angehaltenen Zustand. |
| Paralleler Start | `CompiledFlow.parallelLaunch`, `FlowEngine.start` | Ist „Parallel launch“ aus und läuft schon eine Fiber mit derselben `originBlockId`, gibt es eine `FlowStartException` „already running from block N“. `originBlockId` wird an Fork-Kinder vererbt und im Snapshot gespeichert. |
| Flow beginning | `blocks/FlowBlocks.kt`, `BlockDefinition.hasInput` | Kein IN-Anschluss; Optionen Title, Parallel launch, Hidden (Abschnitt `OPTIONS`). `CompiledFlow` meldet Verbindungen in einen Block ohne Eingang als Fehler. |
| Koordinator | `app/…/runtime/RuntimeCoordinator.kt` | Wendet Einstellungen auf die Engine an. Schreibt das Log gesammelt in Room und speichert oder löscht Fiber-Zustände. Startet den Service, solange Flows laufen. `restore()` setzt nach Prozessstart oder Neustart fort (E13). |
| Foreground Service | `runtime/EngineService.kt` | Typ `specialUse`, Kanal „engine“, Benachrichtigung „N flows running“ mit „Stop all“. Beendet sich 3 s nach dem letzten Flow, `START_STICKY`. |
| Boot | `runtime/BootReceiver.kt` | `BOOT_COMPLETED` und `MY_PACKAGE_REPLACED` → Koordinator und Service starten. |
| Zeit | `runtime/AlarmTimer.kt` | `EngineTimer` für Android. Unter 5 s reicht eine Coroutine-Pause. Darüber setzt er einen AlarmManager-Alarm: exakt, wenn erlaubt, sonst `setAndAllowWhileIdle` (Wake up) oder `set`. Der Alarm läuft gegen eine Coroutine-Zeitgrenze. `AlarmReceiver` hält 10 s einen Wakelock. |
| Privilegien | `runtime/Privileges.kt`, `ui/common/PrivilegeList.kt` | Benachrichtigungen, exakte Alarme, Akku-Optimierung, App-Ruhezustand: Status, Anfrage-Intent, Neuprüfung bei `onResume`. |

### Umsetzung (Phase 5, Paket 1)
| Teil | Datei(en) | Inhalt |
|---|---|---|
| Dienste | `engine/…/EngineServices.kt` | `FlowSource` (lädt andere Flows für *Flow start*), `AtomicStore` mit `InMemoryAtomicStore`, `FlowUris` (E18). Die App gibt `FlowSource` aus dem Repository und `PersistentAtomicStore` (Cache + serieller Schreiber auf IO) hinein. |
| Kontext | `BlockContext.kt` | Neu: `variableNames`, `blockRef`, `paramOf`, `readVariable`/`writeVariable`, `runSubroutine`, `jumpTo`, `startFlow`, `stopFlow`, `atomics`, `giveVariables`, `takeVariables`. |
| Fibers | `Fiber.kt`, `FlowEngine.kt` | `linkedChildren` (Flow start mit „Stop with parent“, auch über Flows hinweg), `takeQueues` je Take-Block (128 Sätze) mit `takeSignal`. `step()` folgt nach dem Block einem `jumpTarget` (Go to). Subroutine merkt sich die Kind-URI im Blockzustand, damit ein Fortsetzen auf dasselbe Kind wartet. |
| Parameter | `BlockDefinition.kt`, `CompiledFlow.kt` | `ParamType.VARIABLES` und `BLOCK` (nur feste Werte, geprüft beim Kompilieren; falscher Blocktyp = Warnung), `ParamSection.VARIABLES`, `OutputSection.VARIABLE` (Ausgabe oben unter „Variable“, wie Automates Array-Blöcke), `currentValues()` für den Abschnitt „Current values“. |
| Blöcke | `blocks/FlowControlBlocks.kt`, `CollectionBlocks.kt`, `ConcurrencyBlocks.kt`, `StandardBlocks.kt` | 19 neue Blöcke; `StandardBlocks.all` = Kern + Paket 1, `BlockRegistry.standard()`. |
| Funktionen | `expression/…/MoreBuiltins.kt` | 52 weitere Funktionen, `FunctionRegistry.DEFAULT = Builtins.all + MoreBuiltins.all`. `Environment.runtime(name)` liefert Laufzeitwerte (`fiberUri`, `flowUri`). |
| Editor | `BlockEditorDialog.kt`, `ParamValues.kt`, `FlowEdits.kt` | Variablenlisten-Feld (hinzufügen, entfernen, überspringen), Blockauswahl (nur Blöcke des passenden Typs), Abschnitt „Current values“ (markierbarer Text). Umbenennen von Variablen erfasst auch VARIABLES-Listen. |

### Umsetzung (Phase 5, Paket 2)
| Teil | Datei(en) | Inhalt |
|---|---|---|
| Kontext | `BlockContext.kt`, `Fiber.kt`, `FlowEngine.kt` | Neu: `currentTimeMillis()` (Engine-Uhr, in Tests virtuell), `waitFor { … }` (Fiber gilt als wartend, z. B. auf einen Dialog; Stoppen bricht ab), `onFiberStop(key) { … }` / `removeOnFiberStop` (Aufräumen beim Fiber-Ende, z. B. Benachrichtigung entfernen; nicht gespeichert). |
| Parameter | `BlockDefinition.kt`, Editor | `ParamType.CHOICES` (Mehrfachauswahl, fest als JSON-Array der Choice-IDs; mit fx z. B. `[1, 5]`), `ParamSpec.suggestions` (Vorschläge beim Tippen, z. B. alle Zeitzonen). |
| Zeit-Blöcke | `engine/…/blocks/TimeBlocks.kt` | `TimeRule` (Uhrzeit + Wochentage/Tag/Monate/Jahr + Zeitzone; nächster Beginn, Fenster um einen Zeitpunkt, Sommerzeit-Lücken), Time await, Time window?. |
| Android-Blöcke | `blocks/…/DialogBlocks.kt`, `InterfaceBlocks.kt`, `AndroidBlocks.kt` | `DialogBlock` (Timeout per `withTimeoutOrNull`, Kanal, Show window) und 10 Dialog-/Pick-Blöcke; Toast show, Notification show/cancel, Clipboard get/set, Time zone get. `AndroidBlocks.registry(hosts)` = Standard + Android. |
| Hosts | `blocks/…/UiHosts.kt`, `blocks/…/android/*` | `DialogRequest`/`DialogResult`, `NotificationSpec`. Android: `AndroidToastHost` (Toast.Callback), `AndroidNotificationHost` (Kanal „Flow“, Id aus der Fiber-URI, Klick/Wegwischen über `NotificationEventReceiver`), `AndroidClipboardHost` (+ `ClipboardReadActivity` für den Fokus), `AndroidSystemHost` (Zeitzonen-Broadcast). |
| Dialoge | `app/…/runtime/DialogController.kt`, `ui/dialog/*` | `DialogController` (E20) hält offene Dialoge als `StateFlow`; `DialogActivity` zeigt `DialogContent` (Neon-Karte: Message, Confirm, Input mit Regex und Vorschlägen, Choice, Number als Rad oder Schieber, Time/Date/Duration, Flow-Liste) und schließt sich, sobald der Dialog nicht mehr offen ist. `DialogDismissReceiver` für weggewischte Benachrichtigungen. |
| App | `di/AppModule.kt`, `RuntimeCoordinator.kt`, `Privileges.kt` | Registry aus `AndroidBlocks`, Zeitzonen-Wechsel → `EngineSettings.zone`, neues Privileg OVERLAY („appear on top“). |

### Umsetzung (Phase 5, Paket 3)
| Teil | Datei(en) | Inhalt |
|---|---|---|
| Hosts | `blocks/…/PhoneHosts.kt` | `PhoneHost` (Anrufzustand, Anruf-Ereignisse als Flow, Anrufen, Wählen, Auflegen, Annehmen, USSD, Betreiber, Roaming, SIM-Karten), `MessagingHost` (SMS teilen/senden/empfangen/gesendet, Compose), `SafetyLimits`. |
| Blöcke | `blocks/…/TelephonyBlocks.kt`, `MessagingBlocks.kt` | 12 Telefonie- und 5 Nachrichten-Blöcke. `CallTracker` verfolgt die Zustandsfolge eines Anrufs (IDLE→RINGING = eingehend, IDLE→OFFHOOK = ausgehend). Subscription pick nutzt den Auswahl-Dialog. `AndroidBlocks.registry(ui, phone)`. |
| Android | `blocks/…/android/AndroidPhoneHost.kt`, `AndroidMessagingHost.kt` | `ACTION_PHONE_STATE_CHANGED` (doppelte Meldungen verworfen), `TelecomManager.placeCall/endCall/acceptRingingCall`, `sendUssdRequest`, `TelephonyCallback`; SMS über `SmsManager` mit Sent/Delivered-PendingIntents, `SMS_RECEIVED` (nur vom System), ContentObserver für gesendete SMS. Berechtigungen im Manifest von `blocks`. |
| App | `runtime/SafetyLimiter.kt`, `settings/AppSettings.kt`, `runtime/Privileges.kt`, `ui/settings`, `ui/detail` | Gleitendes Zeitfenster pro Art; Einstellungen → Safety; Privilegien mit Laufzeit-Berechtigungen (Dialog, bei Ablehnung App-Info); Detailseite zeigt die Privilegien des Flows. |

### Umsetzung (Phase 5, Paket 4)
| Teil | Datei(en) | Inhalt |
|---|---|---|
| Hosts | `blocks/…/ContentHosts.kt` | `StorageHost` (Wurzel, Privileg-Prüfung, Dateiänderungen), `ContentHost` (Öffnen, Info, Schreiben, Abfragen, Anzeigen, Änderungen), `SettingsHost` (System/Secure/Global, Klingelmodus), `DriveHost`/`DriveApi`; `ContentHosts.io` ist der Dispatcher für blockierende Ein-/Ausgabe (Tests: Test-Dispatcher). |
| Blöcke | `blocks/…/FileBlocks.kt`, `ContentBlocks.kt`, `SettingsBlocks.kt`, `DriveBlocks.kt` | 10 Datei-, 7 Inhalts-, 8 Einstellungs- und 6 Drive-Blöcke. Glob-Muster in der letzten Pfadebene, relative Pfade ab `/storage/emulated/0`. `DriveSync` bildet Pfade auf Drive-IDs ab (Zwischenspeicher pro Ausführung). `Brightness` rechnet Prozent ↔ Stufe (linear oder AOSP-Gammakurve). `AndroidBlocks.registry(ui, phone, content)`. |
| Google | `blocks/…/GoogleDrive.kt`, `app/…/runtime/GoogleAccounts.kt` | OAuth (E23), `HttpDriveApi` mit Seitenweise-Listen, wiederaufnehmbarem Upload, Download über `.part`-Datei. `GoogleAccounts` ist der `DriveHost` der App. |
| Android | `blocks/…/android/AndroidContentHosts.kt` | `FileObserver`, `ContentResolver` (Bundle-Abfragen, Blob-Spalten ausgelassen), `FileProvider` `${applicationId}.files` für Content view, `Settings.System/Secure/Global` mit ContentObserver, `AudioManager`. |
| Auswahl | `app/…/ui/dialog/SystemPicker.kt`, `FileDialog.kt` | `DialogRequest.SystemPick`: Account pick? (Konto-Auswahl des Systems), Content pick? (GET_CONTENT bzw. OPEN_DOCUMENT bei „Persistent“), File pick? (eigene Liste oder System-Dateiauswahl, siehe RESEARCH §16.3). Antwort `DialogResult.Picked`. |
| App | `runtime/Privileges.kt`, `ui/settings/SettingsScreen.kt`, `di/AppModule.kt` | Privilegien „access all files“, „modify system settings“, „modify secure settings“ (nur per ADB), „access Do Not Disturb“; Einstellungen → Accounts. |

### Umsetzung (Phase 5, Paket 5)
| Teil | Datei(en) | Inhalt |
|---|---|---|
| Hosts | `blocks/…/SensorHosts.kt` | `SensorKind` (13 Sensoren), `SensorReading` (Werte + Wanduhrzeit), `SensorHost` (`has`, `readings` als Flow, `significantMotion`, `speeds`, `screenOn`), `SensorPermissions`. |
| Blöcke | `blocks/…/SensorBlocks.kt`, `ActivityBlocks.kt` | `RangeSensorBlock` für die 9 Bereichs-Blöcke (Immediately: erster Messwert, höchstens 5 s; When changed: bis der Wert in den Bereich kommt oder ihn verlässt). `Orientation` rechnet den Rotationsvektor wie `getRotationMatrixFromVector` + `getOrientation`. Pedometer mit Zähler, Schritt-Sensor und Stillstand-Zeitfenster. `ActivityDetector`/`SleepEstimator` sind reine, getestete Funktionen (E24). `AndroidBlocks.registry(ui, phone, content, sensors)`. |
| Gesten | `engine/…/MotionGesture.kt`, `ui-editor/…/GestureField.kt` | `MotionGesture` (Kodierung), `GestureSegmenter` (Start ab 2,5 m/s², Ende nach 0,5 s Ruhe), `GestureMatcher` (DTW, Schwelle 0,45). Das Feld im Block-Editor nimmt mit demselben Segmentierer auf. |
| Android | `blocks/…/android/AndroidSensorHost.kt` | `SensorManager`-Listener als `callbackFlow` (Zeitstempel → Wanduhr), `requestTriggerSensor` für Significant motion, `LocationManager` (GPS, letzte Position bis 2 min alt) für die Geschwindigkeit, `PowerManager.isInteractive`. Berechtigungen im Manifest von `blocks`. |
| App | `runtime/Privileges.kt`, `di/AppModule.kt` | Privilegien „physical activity“, „heart rate“ (Android 16+: Health-Berechtigung, davor BODY_SENSORS), „location“, „location all the time“. |
| Live-Werte (0.9.2) | `engine/…/BlockDefinition.kt`, `ui-editor/…/BlockEditorDialog.kt` | `liveValues(block)` liefert einen Flow von `CurrentValue(label, value, unit)`. Der Block-Editor sammelt ihn auf `Dispatchers.Default`, solange er offen ist, und zeigt ihn unter „Current values“. `powerUsage()` (aus `SensorHost.power`, mA) erscheint als gelber Hinweis. `ParamSpec.unit` steht vor dem Wert in Zahlenfeldern. Hilfen: `CurrentValue.number` (2 Nachkommastellen), `CurrentValue.onChange`, `SensorHost.live`. |

### Umsetzung (Phase 5, Paket 6)
| Teil | Datei(en) | Inhalt |
|---|---|---|
| Hosts | `blocks/…/BluetoothHosts.kt` | `BtDevice`, `BtConnectionEvent`, `BtProfile` (Headset 1, A2DP 2, HID host 4, PAN 5, Hearing aid 21, LE audio 22), `BtScanMode`, `BtDeviceClass` (58 Geräteklassen; eine Hauptklasse passt auf alle ihre Unterklassen), `BtScanFilter` (Filters-Argument), `BtAdvertising` (LE-Werbedaten: Dienste, Hersteller, iBeacon, Eddystone UID/URL/TLM, URI, txPower), `GattFormat` (Bluetooth-Formatcodes inkl. IEEE-11073 SFLOAT/FLOAT, Bit-Offset, Exponent), `BluetoothHost`, `BluetoothPermissions`, `BtDevices.resolve` (Adresse → Gerät, Name → gekoppeltes Gerät, nichts → erstes gekoppeltes). Alles außer dem Host ist reines Kotlin und getestet. |
| Blöcke | `blocks/…/BluetoothBlocks.kt` | Die 14 Blöcke (E25). „Bluetooth disabled“ als `IllegalStateException` wie in V6. *Device connected?* fragt sofort `connected()` ab und wartet bei When changed auf ACL-Ereignisse. *Device scan* filtert, fasst gleiche Adressen zusammen (stärkstes Signal) und sortiert nach dBm. *SCO set state* meldet das Ausschalten mit `ctx.onFiberStop` an. `AndroidBlocks.registry(ui, phone, content, sensors, bt)`. |
| Android | `blocks/…/android/AndroidBluetoothHost.kt` | `BluetoothAdapter`/`BluetoothManager`, Profil-Proxys pro Aufruf (`getProfileProxy`, 5 s), Broadcasts als `callbackFlow`, Discovery (~12 s) und LE-Scan (10 s, Hardware-Filter wo möglich), GATT mit Kanal für die Rückrufe (Presentation-Format-Deskriptor 0x2904, CCC 0x2902 für Benachrichtigungen), SCO über `setCommunicationDevice` (Android 12+) bzw. `startBluetoothSco`. Reflection-Fehler werden als `BlockFailure` mit dem Typ der Ursache gemeldet. |
| Editor | `engine/…/BlockDefinition.kt`, `ui-editor/…/ArgumentPickerField.kt` | `notice` (gelber Hinweis oben im Block-Editor) und `argumentPicker` (Knopf über den Eingaben, z. B. „PICK DEVICE“: listet die gekoppelten Geräte und füllt Device address und Device name, V6). |
| App | `ui/dialog/BluetoothDialog.kt`, `runtime/Privileges.kt`, `di/AppModule.kt` | `DialogRequest.BluetoothPick` zeigt erst die gekoppelten, dann die gefundenen Geräte live (gefiltert nach Device type und Paired). Privilegien „connect to paired Bluetooth devices“ und „scan for nearby Bluetooth devices“ (vor Android 12: Standort). |

### Umsetzung (0.50.0: Eigener privilegierter Dienst)
| Bereich | Datei | Inhalt |
|---|---|---|
| Protokoll (rein) | `blocks/…/AdbPairing.kt`, `AdbClient.kt` | `AdbIdentity`, `AdbPairing`, `Spake2`, `Edwards`, `PairingCipher`; STLS im `AdbClient`. |
| Dienst | `blocks/…/android/PrivilegedMain.kt`, `PrivilegedService.kt` | Einstieg für `app_process`; Protokoll 8, prüft die UID des Aufrufers. |
| Client | `blocks/…/android/OwnPrivilegedService.kt`, `BinderPrivilegedHost.kt`, `WirelessAdb.kt` | `PrivilegedProvider` nimmt den Binder an, `FlowPilotPrivilegedHost` nutzt den eigenen Dienst vor Shizuku; Suche, Kopplung, Start. |
| App | `app/…/runtime/PrivilegedSetup.kt`, `ui/privileged/PrivilegedSetupActivity.kt` | Ablauf, Benachrichtigung, Autostart, Einrichtungsseite. |

### Umsetzung (0.49.0: Bewegungen in Motion gesture)
| Bereich | Datei | Inhalt |
|---|---|---|
| Engine (rein) | `engine/…/MotionDetector.kt` | `Movement`, `MotionSensitivity`, `MotionDetector` (Schütteln je Achse, Drehen, Lagen, Aufheben, freier Fall). |
| Blöcke | `blocks/…/SensorBlocks.kt`, `SensorHosts.kt` | *Motion gesture* mit `movements`/`sensitivity`/`movement`; `SensorKind.GYROSCOPE`. |

### Umsetzung (0.48.0: Lokaler Assistent)
| Bereich | Datei | Inhalt |
|---|---|---|
| Engine (rein) | `engine/…/Assistant.kt` | `LlmChat`, `ChatEntry`, `Assistant` (Systemprompt, Werkzeugschleife, find_blocks/run_block/create_flow, `parseCall`). |
| App | `assistant/AssistantModel.kt`, `ui/assistant/AssistantScreen.kt` | `AssistantSettings` (Modelldatei, Freigaben, GPU), `AssistantModel` (LiteRT-LM Engine/Conversation), Chat-Bildschirm, Freigabe-Dialog; Navigation `AssistantKey`. |
| Werkzeug | `tools/finetune/` | `make_dataset.py`, README (LoRA, Umwandlung). |

### Umsetzung (0.47.0: Flows mit KI-Chat)
| Bereich | Datei | Inhalt |
|---|---|---|
| Engine (rein) | `engine/…/ClaudeFlows.kt` | `prompt(registry)` (Anleitung, Katalog, Funktionen), `extractJson`, `normalize` (Kurzformen → FlowDocument, Auto-Layout), `check` (Fehler über `CompiledFlow`). |
| App | `ui/list/*`, `ui/detail/FlowDetailScreen.kt`, `ui/common/Clipboards.kt` | Menüpunkte „Build with AI chat“, „Paste flow“, „Copy for AI chat“; Import über `FlowTransfer.import`. |

### Umsetzung (0.46.0: Root und ADB)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/AdbClient.kt` | `AdbKey`, `AdbHost`, `AdbClient` (CNXN/AUTH/OPEN/WRTE/OKAY/CLSE, shell_v2, Public-Key-Format). |
| Blöcke | `blocks/…/AdbBlocks.kt` | *Shell command superuser*, *ADB shell command*, *ADB protocol set*; `adbBlocks()` in der Registry (`adb`). |
| Android | `android/AndroidAdbHost.kt` | Eigener RSA-Schlüssel im Keystore (NONEwithRSA, PKCS#1) oder Keychain-Schlüssel. |

### Umsetzung (0.45.0: Plug-ins)
| Bereich | Datei | Inhalt |
|---|---|---|
| Engine/Editor | `engine/…/BlockDefinition.kt`, `ui-editor/…/ArgumentPickerField.kt` | `PickOption.launch` + `ArgumentPicker.result`: Activity für ein Ergebnis starten. |
| Blöcke | `blocks/…/PluginBlocks.kt` | `PluginHost`, `PluginVariables`, Picker, die 3 Blöcke; `pluginBlocks()` in der Registry (`plugins`). |
| Android | `android/AndroidPlugins.kt` | Locale-Protokoll (Edit, FIRE_SETTING, QUERY_CONDITION geordnet mit 10 s, REQUEST_QUERY), Tasker-Erweiterungen, `PluginBundles` (Bundle ↔ typisiertes JSON). |

### Umsetzung (0.44.0: Display power mode set, CPU speed, Media store remove)
| Bereich | Datei | Inhalt |
|---|---|---|
| Blöcke | `blocks/…/PowerExtraBlocks.kt` | `DisplayPowerMode`, `CpuFreq` (sysfs-Skript, Parser), die 4 Blöcke; `powerExtraBlocks()` in der Registry. |
| Android | `android/PrivilegedService.kt` | `PrivilegedDisplay` (SurfaceControl/DisplayControl per Reflection), `PrivilegedSysOp.DISPLAY_POWER`. |

### Umsetzung (0.43.0: OneDrive, Google Drive share)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein/HTTP | `blocks/…/OneDrive.kt` | `OAuthProvider` (Google, Microsoft), `MicrosoftProvider` (PKCE ohne Secret), `GraphDriveApi` (Microsoft Graph). |
| Blöcke | `blocks/…/DriveBlocks.kt` | `CloudDrive` (Google/OneDrive), gemeinsame Blockklassen, `DriveShareBlock`; `ContentHosts.oneDrive`, `DriveApi.share`. |
| App | `runtime/GoogleAccounts.kt`, `ui/settings/SettingsScreen.kt` | `CloudAccounts` (gemeinsam), `GoogleAccounts`, `MicrosoftAccounts`; zweite Konten-Sektion in den Einstellungen. |

### Umsetzung (0.42.0: App shortcut, App start voice)
| Bereich | Datei | Inhalt |
|---|---|---|
| Blöcke | `blocks/…/IntentBlocks.kt` | *App start voice*, *App shortcut install?/update?/start* (in `AndroidBlocks.apps`). `AppHost.pinShortcut/updateShortcut/startShortcut`. |
| Android | `android/AndroidAppHost.kt` | `ShortcutManagerCompat` (Pin-Anfrage, Update nur bei gepinnten, Intent-URI starten). |

### Umsetzung (0.41.0: App notifications, Profile quiet mode, Log await, Alternative launch)
| Bereich | Datei | Inhalt |
|---|---|---|
| Hosts | `blocks/…/ProfileHosts.kt` | `ProfileHost` (Arbeitsprofil, Paket-UID), `WorkProfile`, `LaunchHub`, `Logcat` (Befehl, Zeilen-Parser), `LogLine`. |
| Blöcke | `blocks/…/AppExtraBlocks.kt` | Die 10 Blöcke; `appExtraBlocks()` in der Registry (`profiles`, `launch`). `PrivilegedSysOp` 11–17. |
| Android | `android/AndroidProfiles.kt`, `android/PrivilegedService.kt` | `AndroidProfileHost` (UserManager, Broadcasts ACTION_MANAGED_PROFILE_*), `AlternativeLaunchActivity` (nur aktiv, solange eine Fiber wartet), `PrivilegedApps` (INotificationManager, requestQuietModeEnabled). |

### Umsetzung (0.40.0: FTP)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/FtpClient.kt` | `FtpSecurity`, `FtpServer`, `FtpEntry`, `FtpPaths` (Normalisieren), `FtpClient` (Login, AUTH TLS/implizit, PBSZ/PROT, FEAT, EPSV/PASV, MLSD/LIST-Parser, RETR/STOR/DELE/RMD/MKD; `close` bricht ab). |
| Blöcke | `blocks/…/FtpBlocks.kt` | `FtpBlock` (Verbindungs-Eingaben, Sitzung auf `ContentHosts.io`, Schließen beim Fiber-Stopp, Glob in der letzten Ebene) und die 5 Blöcke; `ftpBlocks()` in der Registry. |

### Umsetzung (0.39.0: Zip, File monitor, Storage media, File APK extract, File multipart extract?)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/FileTools.kt` | `ZipMethod`, `ZipTools` (Auswahl wie File list, Entpacken mit Pfadschutz, Packen über eine Temp-Datei, Update), `BinaryXml` (AXML → XML-Text), `Multipart`/`MultipartPart`. |
| Hosts | `blocks/…/ContentHosts.kt` | `StorageHost.awaitAlteration`, `volumes`, `awaitVolumeChange` (mit Standard-Umsetzungen), `StorageVolume`, `FileAlteration`, `FileEvents`. |
| Blöcke | `blocks/…/StorageBlocks.kt` | Die 8 Blöcke; `storageBlocks()` in der Registry. |
| Android | `android/AndroidContentHosts.kt` | FileObserver mit Ereignis-Bit, `StorageManager.storageVolumes`, Broadcasts ACTION_MEDIA_*. |

### Umsetzung (0.38.0: Content shared, Content offer/result, Keychain credentials pick?)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/ShareHosts.kt` | `MimeTypes.matches`, `SharedItem`, `ShareTarget`, `ContentRequest`, `OfferedContent`, `ShareHub` (wartende Fibers, Zuordnung nach MIME-Typ, gehaltene Anfragen pro Fiber, Zähler `sharing`/`offering`). |
| Blöcke | `blocks/…/ShareBlocks.kt` | Die 4 Blöcke; `shareBlocks()` in der Registry (`share`-Parameter). *Content offer* gibt die Anfrage beim Fiber-Stopp frei. `DialogRequest.KeychainPick`. |
| Android | `android/AndroidShare.kt` | `ShareTargetActivity` (SEND/SEND_MULTIPLE, Kopie in den Cache), `ContentOfferActivity` (GET_CONTENT, wartet auf die Antwort), beide nur angeschaltet, solange eine Fiber wartet. |
| App | `ui/dialog/KeychainPicker.kt` | `KeyChain.choosePrivateKeyAlias` aus der Dialog-Activity. |

### Umsetzung (0.37.0: MMS send, Compose MMS)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/MmsPdu.kt` | `MmsPart`, `MmsPdu` (m-send-req nach OMA MMS 1.2 / WSP: Kopfzeilen, kodierte Strings, Uintvar, multipart/mixed). |
| Blöcke | `blocks/…/MmsBlocks.kt` | *MMS send* (PDU auf `ContentHosts.io`, SMS-Limit), *Compose MMS*; `mmsBlocks()` in der Registry. `MessagingHost.sendMms`/`composeMms`. |
| Android | `android/AndroidMessagingHost.kt` | PDU als Cache-Datei über den FileProvider an `com.android.phone`, Ergebnis über einen nicht exportierten Empfänger, Anbieter-Größenlimit; Entwurf per `ACTION_SEND`/`mmsto:`. |

### Umsetzung (0.36.0: E-mail send, Account generic add)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/MailHosts.kt` | `Credentials`, `CredentialHost`, `MailSecurity`, `MailMessage`, `MailAttachment`, `MimeWriter` (RFC 5322/MIME zeilenweise, base64, RFC 2047/2231), `SmtpServer`, `SmtpClient` (EHLO, STARTTLS, AUTH PLAIN/LOGIN, Dot-Stuffing; `close` bricht ab). |
| Blöcke | `blocks/…/MailBlocks.kt` | *Account generic add*, *E-mail send* (Versand auf `ContentHosts.io`, Socket wird beim Fiber-Stopp geschlossen); `mailBlocks()` in der Registry; `ContentHosts.credentials`. |
| Android | `android/AndroidCredentials.kt`, Manifest, `res/xml/flowpilot_authenticator.xml` | `AndroidCredentialHost` (AccountManager, Kontotyp aus `R.string.flowpilot_generic_account_type`), `GenericAccountAuthenticator` und `GenericAccountService`. |

### Umsetzung (0.35.0: Notification show mit eigenen Layouts)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/UiHosts.kt`, `InterfaceHosts.kt` | `NotificationSpec` mit Icons, Picture, Person, Short critical text, `NotificationLayouts`, Interface URI; `InterfaceKind.NOTIFICATION`, `InterfaceHub.attach`/`dismissIfShown`. |
| Blöcke | `blocks/…/InterfaceBlocks.kt` | *Notification show* parst die drei Layouts (`CustomLayout`), lehnt Listen-Elemente ab und meldet die Interface URI beim Hub an; *Notification cancel* und das Fiber-Ende beenden sie. |
| Android | `android/AndroidNotificationHost.kt`, `android/AndroidInterfaces.kt` | `RemoteViewsBuilder` für die Layouts, `DecoratedCustomViewStyle`, `BigPictureStyle`, `Person`, `setShortCriticalText`, `setRequestPromotedOngoing`; der Renderer zeigt Layout-Updates über `AndroidNotificationHost.current`. |
| App | `runtime/Privileges.kt`, Manifest | Privileg `LIVE_UPDATES` (`canPostPromotedNotifications`), Berechtigung `POST_PROMOTED_NOTIFICATIONS`. |

### Umsetzung (0.34.0: Call screening)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/ScreeningHosts.kt` | `CallerVerification`, `ScreeningAction`, `ScreeningResponse`, `ScreenedCall` (wartet auf die Antwort), `ScreeningHub` (wartende Fibers, Anruf je Fiber-URI halten, beantworten), `ScreeningPermissions.ROLE`. |
| Blöcke | `blocks/…/ScreeningBlocks.kt` | *Call screening* (`ctx.waitFor` auf den Hub, hält den Anruf unter der Fiber-URI), *Call screening response*; `registry(…, screening = ScreeningHub.shared)`. |
| Android | `blocks/…/android/FlowPilotScreeningService.kt`, Manifest | `CallScreeningService` (nur eingehend): bietet den Anruf dem Hub an, wartet höchstens `RESPONSE_MILLIS` und baut die `CallResponse`; `roleHeld`. |
| App | `runtime/Privileges.kt` | Privileg `CALL_SCREENING`: Rollen-Dialog über `RoleManager`, sonst Standard-Apps-Einstellungen. |

### Umsetzung (0.33.0: Telephony – Signal, Funkzellen, Netzmodus, SIM)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/CellHosts.kt` | `CellConnection`, `CellTower`, `CellFormat` (Text, Parsen, Vergleich, Argumente), `MobileServiceState`, `PreferredNetwork` (RILConstants), `CellSignal`, Schnittstelle `CellHost`; `PhoneHosts.cells`. |
| Android | `android/AndroidCellHost.kt`, `android/PrivilegedTelephony.kt` | Signal und Zellen (TelephonyCallback bzw. PhoneStateListener, `requestCellInfoUpdate`), Dienstzustand, Netzmodus bis Android 11, `silenceRinger`; im privilegierten Dienst Netzmodus, Klingeln, Standard-SIM, SIM an/aus. |
| Privilegiert | `PrivilegedHosts.kt`, `ShizukuPrivilegedHost.kt`, `PrivilegedService.kt` | `PrivilegedSysOp` 6–10, `systemResult` (Antwort-Text nach dem Status), Protokoll 5. |
| Blöcke | `blocks/…/CellBlocks.kt`, `DialogBlocks.kt` | 9 Blöcke, `cellBlocks()` in der Registry; `DialogBlock.prepareRequest` für Dialoge, die vorher suchen müssen. |

### Umsetzung (0.32.0: NFC-Tags)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/NfcHosts.kt` | `NdefRecordData`, `NdefCodec` (NDEF-Bytes, Text-/URI-RTD mit Präfixtabelle, externe Typen, AAR), `NdefContentType`, `NfcTagFilter`, `NfcContent` (Wert ↔ Datensätze), `NfcTag`, `NfcHub` (wartende Fibers, `anyWaiting`; `NfcHub.shared`). |
| Blöcke | `blocks/…/NfcBlocks.kt`, `UiHosts.kt` | *NFC tag scanned*, *NFC tag write?* (`DialogRequest.NfcWrite`); `registry(…, nfc = NfcHub.shared)`. |
| Android | `blocks/…/android/AndroidNfc.kt`, Manifest, `res/xml/flowpilot_nfc_tech.xml` | `NfcTagActivity` (NDEF_DISCOVERED für `app.flowpilot:value`), Alias `NfcAnyTagActivity` (TECH/TAG_DISCOVERED, nur bei wartenden „Any“-Fibers eingeschaltet), `AndroidNfc.install`. |
| App | `ui/dialog/NfcDialog.kt`, `di/AppModule.kt` | Schreib-Dialog im Reader-Modus (nur im Zustand RESUMED), Fehlertexte; AAR mit dem eigenen Paketnamen. |

### Umsetzung (0.31.0: Connectivity – WLAN verbinden, Hotspot, Tethering, USB)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/TetherHosts.kt` | `TetherTypes`, `TetherInterfaces` (Namen), `HotspotClients.parse` (Nachbartabelle), `UsbFunction`, `WifiConnectRequest` (Übergabe an den Dienst). |
| Hosts | `NetHosts.kt`, `android/AndroidNetHost.kt` | `tetheredInterfaces()`, `tetherChanges()`, `connectWifiLegacy()` (vor Android 10). |
| Privilegiert | `PrivilegedHosts.kt`, `android/PrivilegedService.kt` | `PrivilegedSysOp.TETHERING` und `WIFI_CONNECT`, Protokoll 4; Rückrufe als `java.lang.reflect.Proxy`, 15 s Wartezeit. |
| Blöcke | `blocks/…/TetherBlocks.kt` | 7 Blöcke, `tetherBlocks()` in `AndroidBlocks.connectivity` (27). |

### Umsetzung (0.30.0: Bildschirmschoner und Live-Hintergrund)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/InterfaceHosts.kt` | `InterfaceFeatures`; `InterfaceHub` jetzt auch mit `chooseSetup`, `chosenFlags`, `created`, `awaitCreated` (neue Oberflächen gehen an die Fiber des gewählten Setups) und `deselect`. |
| Blöcke | `blocks/…/CustomInterfaceBlocks.kt` | `ScreensaverSetupBlock`, `WallpaperSetupBlock`, `InterfaceCreatedBlock` mit `ScreensaverCreatedBlock` und `WallpaperCreatedBlock`. |
| Android | `blocks/…/android/AndroidLocalInterfaces.kt`, `res/xml/flowpilot_dream*.xml`, `flowpilot_wallpaper.xml` | `InterfaceSurfaces` (Oberflächen im eigenen Prozess, `RemoteViews.apply`), `ChoiceWatcher` (gewählter Bildschirmschoner/Hintergrund), `FlowPilotDream` und `FlowPilotDreamNoClock`, `FlowPilotWallpaperService` (zeichnet auf die Surface, Berührungen an die Views), `ScreensaverSetupActivity` und `WallpaperSetupActivity`. Der Renderer zeigt SCREENSAVER/WALLPAPER über `InterfaceSurfaces`. |
| Build | `app/build.gradle.kts` | `resValue` `flowpilot_dream_settings` mit dem Debug-Paket (der Bildschirmschoner nennt seine Einstellungen mit Paketnamen). |

### Umsetzung (0.29.0: Eigene Oberflächen – Widgets)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/CustomLayout.kt` | `LayoutElement` (20 Elemente; Container, Adapter, klickbar, ankreuzbar, Mindest-API), `LayoutNode`, `CustomLayout.parse` (DOM, android-Namespace, ohne DOCTYPE), `LayoutValues` (Farben, Maße, Gravity, IDs). |
| Rein (testbar) | `blocks/…/InterfaceHosts.kt` | `InterfaceKind`, `InterfaceUris`, `InterfaceBounds`, `InterfaceClick`, `InterfaceContent`/`AdapterContent`, `InterfaceRenderer`, `InterfaceHub` (wartende Einrichtung, Update-Anforderungen, Klicks, Eintrags-Anforderungen, Inhalt; bei Fehlern beim Darstellen bleibt der alte Inhalt; `InterfaceHub.shared`). |
| Blöcke | `blocks/…/CustomInterfaceBlocks.kt` | 6 Blöcke, Typ-IDs `interface.*`. `AndroidBlocks.customInterfaces`, `registry(…, entries, interfaces = InterfaceHub.shared)`. |
| Android | `blocks/…/android/AndroidInterfaces.kt`, `res/layout/fp_ui_*.xml`, `res/xml/flowpilot_widget.xml` | `RemoteViewsBuilder`: eine Ressource pro Element, `addView` für Kinder. Attribute: id, visibility, padding*, background (Farbe), contentDescription, enabled, layout_width/height und layout_margin* (ab 12); Text: text, textColor, textSize, textStyle (Spans), gravity, maxLines, hint; src und tint bei Bildern; progress, max, indeterminate; format und countDown beim Chronometer; format12Hour, format24Hour und timeZone bei TextClock; orientation und gravity bei Layouts; flipInterval, numColumns, checked. Dazu `AndroidInterfaceRenderer`, `FlowPilotWidget`, `InterfaceClickReceiver` und `WidgetConfigureActivity`. |
| App/Editor | `di/AppModule.kt`, `BlockIcons.kt` | Renderer beim Erstellen der Registry anmelden; 6 Icons. |

### Umsetzung (0.28.0: Icon pick)
| Bereich | Datei | Inhalt |
|---|---|---|
| Blöcke | `blocks/…/UiHosts.kt`, `ExtraUiBlocks.kt` | `DialogRequest.IconPick(title, initial)`, Antwort `DialogResult.Text(uri)`; `IconPickBlock` (`interface.icon_pick`) in `AndroidBlocks.extraUi`. |
| App | `app/…/icons/IconCatalog.kt`, `icons/IconProvider.kt`, Manifest | Die Sammlung als `name → ImageVector`. Ein exportierter, nur lesbarer Provider `${applicationId}.icons` zeichnet den Vektorbaum (Gruppen-Transformationen, `PathNode.toPath`) weiß in eine PNG und speichert sie im Cache. |
| Dialog | `ui/dialog/IconDialog.kt`, `DialogContent.kt` | Suchfeld und `LazyVerticalGrid`; das vorausgewählte Icon ist markiert und sichtbar. |

### Umsetzung (0.27.0: Textauswahl und Assistent)
| Bereich | Datei | Inhalt |
|---|---|---|
| Modell/Editor | `model/…/Port.kt`, `FlowLayout.kt`, `EditorColors.kt`, `BlockEditorDialog.kt`, Flow-Schema | `Port.SET` (rechts, orange, „Set“). |
| Rein (testbar) | `blocks/…/EntryHosts.kt` | `EntryKind`, `EntryOffer`, `ProcessTextRequest` (Antwort als `CompletableDeferred`), `AssistContext`, `EntryHub` (wartende Fibers, Zustellung, Antworten je Fiber; `EntryHub.shared`). |
| Blöcke | `blocks/…/EntryBlocks.kt` | *Process text selection* (SPECIAL, OK/SET), *Process text set*, *Assist request*. `AndroidBlocks.entries`, `registry(…, server, entries = EntryHub.shared)`. |
| Android | `blocks/…/android/AndroidEntryPoints.kt`, `res/xml/flowpilot_assist.xml` | `ProcessTextActivity` (Textmenü, Auswahl, Ergebnis), `FlowPilotAssistService` + `…SessionService` + `FlowPilotAssistSession` (`onHandleAssist`), `FlowPilotRecognitionService` (Pflicht-Attrappe), `EntryChooser`. |

### Umsetzung (0.26.0: Interface – Statistik, Anmeldung, Kanäle, Medientasten, LED, schwebende Knöpfe, Kacheln, Web-Dialog)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/ExtraUiHosts.kt` | `FeatureStatistic`, `FeatureStat`, `FeatureSummary`, `LoginEvent`, `ChannelInfo`, `MediaKey`, `TileSpec`, `TileFlags`, `ExtraUiHost`, Bündel `ExtraUiHosts`. `UiHosts.kt`: `DialogRequest.Web`, `DialogResult.Web`, `WebAllow`, `WebPages`. `AccessibilityHosts.kt`: `GlobalAction.SHOW_INPUT_METHOD_PICKER`. |
| Blöcke | `blocks/…/ExtraUiBlocks.kt` | 8 Blöcke, Typ-IDs `interface.*`. `AndroidBlocks.extraUi`, `registry(…, sys, extras, server)`. |
| Privilegierter Dienst | `PrivilegedHosts.kt`, `android/PrivilegedService.kt` | `PrivilegedSysOp.ATTENTION_LIGHT`, Protokoll-Version 3. |
| Android | `blocks/…/android/AndroidExtraUiHost.kt`, `AndroidAccessibilityHosts.kt`, `res/drawable/flowpilot_tile.xml` | `queryEventStats`; `FlowPilotAdminReceiver` meldet Anmeldungen (`watch-login`); `MediaButtonHub` (eine `MediaSession` für alle Fibers, Stille für „Override“); `FloatingToolbar` (Overlay-Leiste); `TileHub` + `FlowPilotTile1…9` + `TileLongClickActivity`; IME-Auswahl im Bedienungshilfen-Host. |
| App | `ui/dialog/WebDialog.kt`, `DialogContent.kt`, `di/AppModule.kt`, `BlockIcons.kt` | WebView-Dialog mit Abfangen von http://localhost, JS-Schnittstelle `flowpilot`; Provider `extraUiHosts`; 8 Icons. |

### Umsetzung (0.25.0: Settings – Nicht stören, Klingeltöne, Tastatur, Sprache, Hintergrund, Profile)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/SystemSettingsHosts.kt` | `InterruptionFilter`, `NotificationPolicy`, `PolicyField` (Lesen/Schreiben als Text-ID), `SuppressedEffects`, `RingtoneType`, `InputMethodEntry`, `WallpaperColorInfo`, `SystemProfile`, `SystemSettingsHost`, Bündel `SystemSettingsHosts` (mit `ShellHosts`). |
| Blöcke | `blocks/…/SystemSettingsBlocks.kt` | 16 Blöcke, Typ-IDs `settings.*`. „When changed“ über Änderungs-Flows; *Input method pick?* als `DialogBlock`; *Input method set*, *System language set*, *Wallpaper live set* über den privilegierten Dienst. `AndroidBlocks.systemSettings`, `registry(…, a11y, sys, server)`. |
| Privilegierter Dienst | `PrivilegedHosts.kt`, `android/PrivilegedService.kt`, `android/ShizukuPrivilegedHost.kt` | `PrivilegedSysOp` (`SET_LOCALES`, `SET_LIVE_WALLPAPER`), Transaktion `SYSTEM` (Protokoll-Version 2), `PrivilegedSystem` im Shizuku-Prozess. |
| Android | `blocks/…/android/AndroidSystemSettingsHost.kt` | `NotificationManager` (+ Broadcasts), `RingtoneManager`, `InputMethodManager`, `Resources.getSystem()` + `ACTION_LOCALE_CHANGED`, `getprop`, `WallpaperManager` (+ Farb-Listener), Reflection für Lineage/CM-Profile. Manifest: `SET_WALLPAPER`. |
| App/Editor | `di/AppModule.kt`, `BlockIcons.kt` | Provider `systemSettingsHosts`; 16 Icons. |

### Umsetzung (0.24.0: Interface – Bedienungshilfen, Tasten, Gesten, Sperre)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/UiLayout.kt` | `UiNode`, `UiWindow`, `UiDisplay`, `UiSchema`, `UiSnapshot`, `XPathResultType`, `UiDocument` (DOM + Element→Knoten), `UiXml` (Dokument bauen, XPath 1.0 mit android-Namespace, Ergebnis als Wert, Serialisierung, „Inspected content“). |
| Rein (testbar) | `blocks/…/AccessibilityHosts.kt` | `GlobalAction`, `NodeAction`, `TouchKind`, `TouchGesture` (Striche aus Prozent, dp/s und Dichte), `KeyPress`, `KeyFilter` (Modifikatoren, Flags), `KeySendAction`, `TextEdit`, `TextFieldKind` (InputType-Klassen mit Unterarten), `PostedToast`, `FingerprintGesture`, `AccessibilityHost`, `LockHost`, `BarState`, `SystemBarHost`, Bündel `AccessibilityHosts`. |
| Blöcke | `blocks/…/AccessibilityBlocks.kt` | 15 Blöcke, Typ-IDs `interface.*`. `WindowStateBlock` (Immediately/When changed + Live-Wert). *Key pressed* SPECIAL mit YES/UP, *Key send(-characters)* SPECIAL mit OK/NO. *Screen lock set state* hängt an der Fiber (`onFiberStop`). `AndroidBlocks.accessibility`, `registry(…, deviceUi, a11y, server)`. |
| Modell/Editor | `model/…/Port.kt`, `ui-editor/…/FlowLayout.kt`, `EditorColors.kt`, `BlockEditorDialog.kt`, `BlockIcons.kt` | `Port.UP` (rechts, violett, „Up“); 15 Icons. |
| Android | `blocks/…/android/FlowPilotAccessibilityService.kt`, `AndroidAccessibilityHosts.kt`, `res/xml/flowpilot_accessibility.xml`, `flowpilot_button.xml`, `flowpilot_admin.xml` | Dienst mit `instance` und `SharedFlow`s (Layout, Fenster, Text, Toasts, Fingerabdruck), Tasten-Warteliste mit synchronem Verbrauchen in `onKeyEvent`. Host: Knotenbaum → `UiNode` (Grenzen 5000/120), `performAction` mit Argumenten, `dispatchGesture`, `InputMethod` (Android 13+). Knopf-Dienst (`AccessibilityButtonController`, pro Display). `FlowPilotAdminReceiver` + `lockNow`, `KeyguardLock` je Fiber, Overlay mit Insets für die Leisten. |
| App | `runtime/Privileges.kt`, `di/AppModule.kt` | Privilegien `ACCESSIBILITY`, `ACCESSIBILITY_BUTTON`, `DEVICE_ADMIN`; Provider `accessibilityHosts`. |

### Umsetzung (0.23.0: Interface – Gerätezustand, Displays, Benachrichtigungen; Block-Editor nach V12)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/DeviceUiHosts.kt` | `DockKind`, `DisplayInfo`, `DisplayFlags`, `HeadsetInfo`, `UiStateKind`, `ScreenOrientation`, `DeviceUiHost`; `PostedNotification`, `NotificationEvent`, `NotificationFlags` (mit Entfernungs-Bit), `NotificationInteraction`, `NotificationListenerHost`, Bündel `DeviceUiHosts`. `UiHosts.kt`: `NotificationHost.awaitAction`, `DialogRequest.ColorPick`. |
| Blöcke | `blocks/…/DeviceUiBlocks.kt` | 17 Blöcke, Typ-IDs `interface.*`. `DeviceStateBlock` (Immediately/When changed + Live-Wert). *Screen orientation set* hängt an der Fiber (`onFiberStop`). `AndroidBlocks.deviceUi`, `registry(…, personal, deviceUi, server)`. |
| Android | `blocks/…/android/AndroidDeviceUiHosts.kt`, `MediaListenerService.kt`, `AndroidNotificationHost.kt` | `UiModeManager`, Dock-Sticky-Broadcast, `KeyguardManager`, `DisplayManager` + `DisplayListener`, `ComponentCallbacks`, `AudioDeviceCallback`, unsichtbares Overlay mit `screenOrientation`. Der Listener-Dienst meldet sich als `instance` und gibt Ereignisse über einen `SharedFlow` weiter; Klick/Aktion/Antwort über `PendingIntent` (+ `RemoteInput`), `cancelNotification`, `snoozeNotification`. Eigene Benachrichtigungen bekommen Aktionsknöpfe (`awaitAction`). |
| Engine | `engine/…/BlockDefinition.kt` | `ParamSpec.picker` (`ParamPicker.PACKAGE`) für Auswahllisten im Feld. |
| Editor | `ui-editor/…/ParamPickerDialog.kt`, `BlockEditorDialog.kt`, `FlowchartCanvas.kt` | App-Auswahl (PackageManager, Suche, Icons). Kurzbeschreibung `shortDescription`, Felder ohne Hilfetext, `blockLabel` („When …“). |
| App | `ui/dialog/ColorDialog.kt`, `di/AppModule.kt` | Farbdialog (HSV + Deckkraft + Hex); Provider `deviceUiHosts`. |

### Umsetzung (0.22.0: Kalender, Kontakte, Content-Provider, Datenbanken, Wecker, Sync)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/PersonalHosts.kt` | `PersonalPermissions`, `CalendarInfo`, `NewCalendarEvent`, `CalendarEvent`, `EventInstance`, `CalendarHost`, `CalendarConstants` (Availability/Privacy/Reminder, Ganztags-Umrechnung), `ContactValueType` (mit Ableitung), `ContactDetails`, `ContactHost`, `ProviderHost`, `DatabaseHost`, `AlarmSpec`, `ClockHost`, `SyncTarget`, `SyncHost`, Bündel `PersonalHosts`. |
| Blöcke | `blocks/…/PersonalBlocks.kt` | 18 Blöcke, Typ-IDs `content.*`. `EventFilter` (Bedingungen, Offsets, laufende Termine, nächster Übergang). `sleepOrChange` wartet auf eine Zeit oder eine Änderungsmeldung (für *Calendar event query?* und *Alarm?*). *Calendar pick?* nutzt `DialogRequest.Choice`, *Contact pick?* `DialogRequest.ActivityStart` mit `ACTION_PICK`. `AndroidBlocks.personal`, `registry(…, camera, personal, server)`. |
| Android | `blocks/…/android/AndroidPersonalHosts.kt` | `CalendarContract` (Events, Instances, Attendees, Reminders; Ganztags-Vorkommen in lokale Mitternacht), `ContactsContract` (PhoneLookup, Data, Groups, Lookup-URI), `ContentResolver` insert/update/delete/call, SQLite mit typisierten Parametern (`CursorFactory` + `SQLiteProgram.bind*`), `AlarmClock`-Intents + `ACTION_NEXT_ALARM_CLOCK_CHANGED`, Sync über `ContentResolver` und `AccountManager`. |
| App | `runtime/Privileges.kt`, `di/AppModule.kt` | Privilegien `CALENDAR` und `CONTACTS`; Provider `personalHosts`. |

### Umsetzung (0.21.0: Take picture, Video record, Screenshot)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/CameraHosts.kt` | `FlashMode`, `FocusMode`, `SceneMode`, `WhiteBalance`, `ColorEffect`, `CamcorderQuality`, `PictureSize` (Parser, nächste Größe), `CameraRotation`, `PictureSpec`, `VideoSpec`, `CameraHost`, `CameraPermissions`. |
| Blöcke | `blocks/…/CameraBlocks.kt` | 4 Blöcke, Typ-IDs `media.*`. Video unter der Fiber-URI mit `ctx.onFiberStop`. *Screenshot* nimmt bei bereitem privilegiertem Dienst `screencap`, sonst `CameraHost.captureScreen`. `AndroidBlocks.camera`, `registry(…, media, camera, server)`. |
| Android | `blocks/…/android/AndroidCameraHost.kt`, `ScreenCaptureActivity.kt`, `ForegroundTypes.kt` | camera2 auf eigenem `HandlerThread` (JPEG-`ImageReader` + kleiner YUV-Stream zum Einschwingen), `MediaRecorder` mit Surface-Quelle und Camcorder-Profil, `MediaActionSound`; unsichtbare Activity für die Bildschirmaufnahme-Frage; `ForegroundTypes` zählt zusätzliche FGS-Typen, die der Engine-Dienst übernimmt. |
| App | `runtime/EngineService.kt`, `runtime/Privileges.kt` | `goForeground` probiert Basis + angefragte + optionale Typen (Mikrofon, Kamera), dann ohne optionale, dann nur Basis; Privileg `CAMERA`. |

### Umsetzung (0.20.0: Camera & sound, Teil 2)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/MediaHosts.kt`, `Raster.kt`, `QrCode.kt` | `AudioSource`, `AudioEncoding`, `RecordSpec`, `SpeechRecognitionSpec`, `RecordingInfo`, `MediaTags`, `MediaHost`, `SoundLevel`, `MediaTagParsers`, `ImageStore` (Bild je Fiber-URI); `Raster` (ARGB-Pixel, Crop, Flip, Rotate, Rescale, Sample) und `ImageTypes`; `QrCode` (Modi Ziffern/alphanumerisch/Byte, Reed-Solomon über GF(256), Masken mit Strafpunkten, SVG und Raster). |
| Blöcke | `blocks/…/MediaBlocks.kt` | 18 Blöcke, Typ-IDs `sound.*` und `media.*`. Aufnahme und Bild hängen an der Fiber und werden mit `ctx.onFiberStop` freigegeben. *Capture image?/video?* sind `DialogBlock`s mit `DialogRequest.ActivityStart`. `AndroidBlocks.media`, `registry(…, media, server)`. |
| Android | `blocks/…/android/AndroidMediaHost.kt` | `MediaRecorder` auf dem Main-Thread, `AudioRecord` (44,1 kHz, Blöcke zu 250 ms), `Visualizer` für Output mix, `SpeechRecognizer`, `AudioRecordingCallback`, `BitmapFactory`/`Bitmap.compress`, `MediaScannerConnection`, `MediaMetadataRetriever` + `ExifInterface`. `AndroidIntents` macht aus Pfaden in Uri-Extras FileProvider-URIs. |
| App | `runtime/Privileges.kt`, `runtime/EngineService.kt`, `di/AppModule.kt` | Privileg `RECORD_AUDIO`; `EngineService` versucht `specialUse|microphone` und fällt bei `SecurityException` auf `specialUse` zurück. |

### Umsetzung (0.19.0: Connectivity)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/NetHosts.kt` | `NetTransport`, `NetCapability`, `DefaultNetwork`, `MobileNetworkTypes`, `WifiSecurity`, `WifiConnection`/`WifiNetwork`/`WifiSignal`, `UsbDeviceInfo`/`UsbFunctions`/`UsbStatus`, `NsdService`, `DataInterface`, `ByteCounts`, `NetHost`, `WakeOnLan`, `HttpSpec`/`HttpResult`/`BodyPart`. |
| HTTP | `blocks/…/Http.kt` | `HttpBodies` (Dictionary → Formular oder JSON, Teile abwechselnd), `JvmHttp` (`HttpURLConnection`, optional ohne Zertifikatsprüfung, Streaming, Speichern in Datei), `HttpServerHub` (ein `ServerSocket` je Port, Warteliste der *HTTP accept*-Blöcke, offene Verbindung unter der Fiber-URI bis *HTTP response*, Leerlauf-Abschaltung). Der Hub ist ein App-Singleton. |
| Blöcke | `blocks/…/NetBlocks.kt` | 20 Blöcke, Typ-IDs `connectivity.*`. *Wi-Fi network pick?* ist ein `DialogBlock` (`DialogRequest.Choice`); *Restrict background data set state* nutzt den privilegierten Dienst. `AndroidBlocks.connectivity`, `registry(…, net, server)`. |
| Android | `blocks/…/android/AndroidNetHost.kt` | `ConnectivityManager` (Standardnetz-Callback, `restrictBackgroundStatus`), `TelephonyManager.dataNetworkType` mit `TelephonyCallback`, `WifiManager` (Verbindung, Scans, Broadcasts), Hotspot per HiddenApiBypass oder Sticky-Broadcast, `UsbManager` + `USB_STATE`, `TrafficStats`, `NetworkStatsManager`, `NsdManager`, `ping` als Prozess, UDP-Broadcast, `ConsumerIrManager`. |

### Umsetzung (0.18.0: Camera & sound)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/SoundHosts.kt` | `AudioStream`, `AudioFocus`, `AudioDeviceType`, `AudioDevice`, `MediaInfo`, `PlayerCommand`/`PlayerMethod`, `SoundSpec`, `SpeechSpec`, `CameraEntry`, `TtsEngine`, `AudioHost`, `SoundPermissions`, `Tones`, `VibrationPatterns` (vordefiniert, Morse, Array), `VolumeRange`, `globMatches`. |
| Blöcke | `blocks/…/SoundBlocks.kt` | 24 Blöcke, Typ-IDs `sound.*`. Wiedergaben (Sound, Ton, Sprache) laufen unter der Fiber-URI als Schlüssel, damit Stop-Blöcke nur die eigene Fiber treffen. Wiederholter Sound, Ton und Taschenlampe melden ihr Abschalten mit `ctx.onFiberStop` an. *Ringtone pick?* ist ein `DialogBlock` mit `DialogRequest.ActivityStart` (Action `RINGTONE_PICKER`). `AndroidBlocks.sound`, `registry(…, audio)`. |
| Android | `blocks/…/android/AndroidAudioHost.kt`, `android/MediaListenerService.kt` | `AudioManager` (Lautstärke in % zwischen Min. und Max., versteckte Broadcasts `VOLUME_CHANGED_ACTION`/`STREAM_MUTE_CHANGED_ACTION`), `MediaPlayer` mit `AudioAttributes`/`AudioFocusRequest`/`PlaybackParams`, `ToneGenerator`, `TextToSpeech` (eine Instanz je Engine, `UtteranceProgressListener`, `synthesizeToFile`), `VibratorManager`, `CameraManager` (Torch- und Availability-Callbacks), `MediaSessionManager` über den leeren Notification-Listener. |
| App | `runtime/Privileges.kt`, `di/AppModule.kt` | Privileg `NOTIFICATION_ACCESS` (Status über `NotificationManagerCompat.getEnabledListenerPackages`, Einstellungsseite des Listeners ab Android 11). |

### Umsetzung (0.17.0: Location)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/LocationHosts.kt` | `LocationProvider`, `LocationFix`, `GeoAddress`, `WeatherReport`, `LocationHost`, `LocationPermissions`, `Geo` (Haversine-Abstand, Bereichsprüfung), `OpenMeteo` (Zeitfenster, URL, JSON → Bericht), `LocationCommands` (Shell-Befehle je Android-Version). |
| Blöcke | `blocks/…/LocationBlocks.kt` | 10 Blöcke. *Location get* merkt bei When changed den Bezugspunkt im Blockzustand (übersteht einen Neustart der App). *Location pick?* ist ein `DialogBlock` (`DialogRequest.LocationPick` → `DialogResult.Location`). `AndroidBlocks.location`, `registry(…, location)`. |
| Android | `blocks/…/android/AndroidLocationHost.kt` | `LocationManagerCompat` (Updates, Hauptschalter), Provider-Auflösung (fused/network/gps), Test-Provider für Mock, `Geocoder` (ab Android 13 asynchron), HTTPS-Abruf mit eigenem User-Agent. |
| Wetter (0.17.1) | `blocks/…/LocationHosts.kt` (`WeatherSource`, `WeatherConfig`, `OpenWeatherMap`), `runtime/WeatherSettings.kt`, `ui/settings/SettingsScreen.kt` | `LocationHost.weatherConfig()` liefert die Wahl aus Einstellungen → Weather; `WeatherSettings` speichert Quelle und API-Schlüssel (AES-GCM, AndroidKeyStore-Alias `flowpilot_weather`). |
| App | `ui/dialog/LocationDialog.kt`, `ui/dialog/MapTiles.kt` | Karte in Compose (Web-Mercator, Kacheln eine Zoomstufe tiefer und skaliert, Pinch/Pan/Tippen, Radiuskreis); `OsmTiles` lädt nur sichtbare Kacheln, höchstens 2 parallel, Disk-Cache 7 Tage im App-Cache, 120 im Speicher. |

### Umsetzung (0.16.0: Apps)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/AppHosts.kt` | `IntentSpec`, `ExtraType` (Automates 37 Umwandlungstypen), `ExtrasCodec` (Dictionary → typisierte Extras, Raten ohne Typ, Intent als Dictionary), `IntentFlags`, `AppEntry`/`AppFilter`/`AppFlag`/`AppState`/`AppCategory`, `UsageSummary`, `AppHost`, `AppPermissions`. |
| Blöcke | `blocks/…/IntentBlocks.kt`, `blocks/…/AppBlocks.kt` | 20 Blöcke; `ActivityPicker`/`AppPicker` als `ArgumentPicker`; `ResolveBlock` mit drei Proceed-Modi und Auswahl-Dialog; `AppOps` (Parser für `appops get`). `AndroidBlocks.apps`, `registry(…, apps)`. |
| Android | `blocks/…/android/AndroidIntents.kt`, `AndroidAppHost.kt` | Intent bauen (Dateipfade über den FileProvider), Bundle ↔ Dictionary mit Typen, PackageManager, Broadcasts (`RECEIVER_EXPORTED`, Glob-Pfade), `UsageStatsManager` (Vordergrund-App aus `ACTIVITY_RESUMED`, Abfrage nur seit dem letzten Lesen), `StorageStatsManager`. |
| App | `ui/dialog/SystemPicker.kt`, `runtime/Privileges.kt` | *App decision?* läuft wie die System-Auswahlen über `DialogActivity` (`DialogRequest.ActivityStart` → `DialogResult.ActivityResult`, Launch options als `ActivityOptionsCompat`-Bundle). Privileg `USAGE`. |

### Umsetzung (0.15.0: Battery & power)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/PowerHosts.kt` | `BatteryState`, `BatteryProperties`, `PowerSource`, `DisplayPower`, `CpuAwake`, `WifiAwake`, `PowerHost`, `BatteryRange`, `PowerCommands`. |
| Blöcke | `blocks/…/PowerBlocks.kt` | 12 Blöcke; `DevicePowerOffBlock` (reboot/restart/shutdown) merkt die Boot-Nummer im Blockzustand und geht nach dem Fortsetzen weiter. `AndroidBlocks.power`, `registry(…, power)`. |
| Android | `blocks/…/android/AndroidPowerHost.kt` | Sticky-Broadcast, `BatteryManager`, `PowerProfile` per Reflection, Broadcasts, `DisplayListener`, Wake- und Wi-Fi-Locks pro Schlüssel. |

### Umsetzung (0.14.0: Systemschalter)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/SwitchHosts.kt` | `SystemSwitch`, `NightMode`, `SwitchHost`, `SwitchCommands` (Befehle, `accepted`), `SwitchControl` (E28). |
| Blöcke | `blocks/…/SwitchBlocks.kt` | `SwitchInfo` (Namen, Texte, Kategorie je Schalter), `SwitchEnabledBlock`, `SwitchSetStateBlock`, `NightModeEnabledBlock`, `NightModeSetStateBlock`. `AndroidBlocks.switches`, `registry(…, switches)`. |
| Android | `blocks/…/android/AndroidSwitchHost.kt` | Zustände, Broadcasts, ContentObserver für Mobile Daten, `ComponentCallbacks` für Night mode, `setWifiEnabled` bis Android 9, `UiModeManager` im Auto-/Dock-Modus. |
| App | `di/AppModule.kt`, `ui-editor/…/BlockIcons.kt` | `SwitchHost` als Singleton, Symbole. |

### Umsetzung (Phase 6, 0.13.0: Feinschliff)
| Bereich | Datei | Inhalt |
|---|---|---|
| Einstellungen | `settings/AppSettings.kt`, `settings/WeekStart.kt`, `ui/settings/SettingsScreen.kt` | Abschnitt Interface: First day of week, Always edit flowchart, Lock flowchart by default, Notification channels (System-Einstellungen der App). `WeekStart.locale` baut die Locale für den DatePicker. |
| Ansicht pro Flow | `ui-editor/…/FlowEditorController.kt`, `FlowEditorScreen.kt`, `FlowchartCanvas.kt`, `data/…/FlowRepository.kt` | `setView` und `lockOnOpen` ohne Undo-Schritt; der Bildschirm speichert Zoom und Mittelpunkt beim Verlassen; `save(flow, touch = false)` behält die Änderungszeit. `EditorState.withoutView()` trennt Ansicht und Inhalt. |
| Startpunkte | `engine/…/StartingPoints.kt`, `ui/detail/FlowDetailScreen.kt` | Liste der sichtbaren Flow beginnings; Dialog „Starting points“; `FlowEngine.start(flow, blockId)`. |
| Navigation | `ui/nav/Navigation.kt`, `MainActivity.kt` | Always edit flowchart legt Details und Editor auf den Stapel. |
| Hilfe | `ui-editor/…/BlockEditorDialog.kt` | `BlockHelpDialog` mit Kategorie, Art, Hinweis, Ausgängen und Berechtigungen. |

### Umsetzung (Phase 6, 0.12.0: Import/Export, Backup, Keep running)
| Bereich | Datei | Inhalt |
|---|---|---|
| Format | `model/…/FlowBackup.kt`, `FlowJson.kt` | `FlowBackup`, `FlowFile` (Single/Backup), `decodeFile` (erkennt das Format, migriert jeden Flow einzeln, sammelt Fehler), klare Meldung bei Nicht-JSON (z. B. Automate-`.flo`). |
| Daten | `data/…/FlowTransfer.kt` | `exportText`, `import`, `backupText`, `restore`, `fileName`, `backupFileName`. `FlowRepository.all/rawJson/exists/freshId`, `FlowDao.all`. |
| App | `ui/common/FileTransfers.kt`, `ui/detail`, `ui/list`, `ui/settings`, `MainActivity.kt` | Teilen (Cache-Datei über den FileProvider `${applicationId}.files`), Export/Backup (`CreateDocument`), Import/Restore (`OpenDocument`), Öffnen/Teilen aus anderen Apps (`VIEW`/`SEND` mit `application/json`), Link `flowpilot://stop_all_flows`. |
| Akku | `runtime/KeepRunning.kt` | Hersteller erkennen, Schritte mit mehreren Kandidaten-Bildschirmen, dontkillmyapp-Link. |

### Umsetzung (0.11.0, Zuverlässigkeit und Shizuku)
| Bereich | Datei | Inhalt |
|---|---|---|
| Rein (testbar) | `blocks/…/PrivilegedHosts.kt` | `PrivilegedHost`, `ShellHost`, `ShellHosts`, `PrivilegedState`, `PrivilegedBtOp` (feste Codes), `PrivilegedPermissions`, `CommandLine.split`, `ScanThrottle` (5 Starts / 30 s), `retrying`, `GattTransientFailure`, `BtConnectedDevices.merge`. |
| Blöcke | `blocks/…/ShellBlocks.kt` | *Shell command* und *Shell command privileged* (Apps). Standardverzeichnis = Speicher-Wurzel. `AndroidBlocks.registry(…, shells)`. |
| Dienst | `blocks/…/android/PrivilegedService.kt` | Binder im Shizuku-Prozess: EXEC per `ProcessBuilder` (stderr in eigenem Thread), BLUETOOTH über `PrivilegedBluetooth` (Profil-Proxy mit System-Kontext, `setConnectionPolicy` als Ersatz für connect, `setActiveDevice`/`removeActiveDevice` ab Android 13). |
| Client | `blocks/…/android/ShizukuPrivilegedHost.kt` | `ShizukuAccess` (Zustand, nächster Schritt), `ShizukuPrivilegedHost` (Bindung mit Mutex, Transaktionen auf `Dispatchers.IO`), `AndroidShellHost`. |
| Bluetooth | `blocks/…/android/AndroidBluetoothHost.kt`, `BluetoothAclReceiver.kt` | Dienst zuerst (an/aus per `cmd bluetooth_manager` bzw. `svc bluetooth`), HiddenApiBypass für Reflection, GATT 3 Versuche bei Status-Fehlern, LE-Scan mit Drosselung und einem zweiten Versuch, Discovery vor Koppeln/Verbinden/GATT beenden, connect wartet mit einem offenen Proxy, Profile parallel abfragen, ACL-Speicher pro Boot. |
| App | `runtime/Privileges.kt`, `ui/common/PrivilegeList.kt`, `di/AppModule.kt` | Privileg `PRIVILEGED`; `requestIntent` darf null liefern (Shizuku-Dialog). |

### Umsetzung (Phase 2)
| Klasse | Aufgabe |
|---|---|
| `FlowEngine` | `start(flow, beginning?, payload)`, `stop`, `stopAll`, `stopFiber(uri)`, `fibers`, `snapshot`/`resume`, `events: SharedFlow<EngineEvent>`, `running: StateFlow<Map<flowId, Fiberzahl>>`, `log: EngineLog`. Alles läuft auf `dispatcher.limitedParallelism(1)`. |
| `CompiledFlow` | Prüft einen Flow gegen die Registry (unbekannte Blocktypen, falsche Anschlüsse/Proceed-Modi, Syntaxfehler) und parst jeden Parameter einmal. Konstante Ausdrücke werden vorab berechnet. Ein Flow mit Fehlern startet nicht (`FlowStartException` mit Liste). |
| `Fiber` / `FiberSnapshot` | Variablen, Blockzustände (z. B. For-each-Position), aktiver Failure catch. Der Snapshot ist verlustfrei als JSON speicherbar (`ValueCodec`: bigint, NaN, Umwandlungstypen). |
| `EngineClock`, `EngineTimer` | Uhr und Warten sind austauschbar: Tests nutzen virtuelle Zeit, Android ersetzt das Warten später durch AlarmManager (Exact/Inexact, Wake up). |
| `EngineSettings` | Logging an/aus, Schrittgrenze pro Sekunde (Standard 1000, danach Drosselung + Warnung im Log), Log-Puffergröße, Zeitzone und Sprache für Ausdrücke. |
| `LogEntry` | Format `MM-dd HH:mm:ss.SSS L Fiber@Block: Text` mit L = D/I/W/F. |

Fehlerbehandlung: Jede Ausnahme in `execute()` wird zu einem Blockfehler mit Typ (z. B. `ExpressionError`, `IllegalArgument`) und Text. Ist ein Failure catch aktiv und das Retry limit nicht erreicht, setzt die Fiber am FAIL-Anschluss fort; sonst endet sie mit `Stopped by failure`.

Dauern sind wie in Automate **Sekunden** (auch feste Werte im JSON).

### Block-API (Kern)
```kotlin
interface BlockDefinition {
    val typeId: String                 // "flow.fork"
    val typeVersion: Int
    val category: BlockCategory
    val ports: List<PortId>            // z. B. [OK] oder [YES, NO]
    val proceedModes: List<ProceedMode>// leer = nur sofort
    val params: List<ParamSpec>        // Typ, Standardwert, Eingabeart (Text, Zahl, Auswahl, Dauer, Tri-State …)
    val outputs: List<OutputSpec>
    val permissions: List<PermissionSpec> // werden erst bei Bedarf angefragt
    fun summary(block: BlockConfig): String // Kurztext im Diagramm, z. B. "Send SMS to callernum"
    suspend fun execute(ctx: BlockContext): PortId
}
```
`BlockContext` bietet ausgewertete Parameter, `setOutput()`, Proceed-Modus, Logger, Zugriff auf Fiber-Operationen (fork, stop, subroutine) und – nur im Modul `blocks` – einen Android-`Context`-Adapter.

## 5. Ausdruckssprache (Modul `expression`)
- Handgeschriebener **Lexer → Pratt-Parser → AST → Tree-Walking-Interpreter** (`Expression.parse`, `Expression.parseTemplate` für feste Textwerte). Der AST wird pro Parameter beim Laden des Flows einmal geparst (`CompiledFlow`). Syntaxfehler tragen die Position im Quelltext, damit der Editor sie markieren kann.
- Werte (`Value`): `Null`, `Num(Double)`, `Big(BigInteger)`, `Text`, `Arr` (veränderbar), `Dict` (Reihenfolge bleibt erhalten, Text-Schlüssel, optionale Umwandlungstypen). Wahrheitswerte und Vergleiche liefern 1/0.
- Operatoren (Rangfolge niedrig → hoch, Annahme siehe RESEARCH §10.4): `?:` · `||` · `&&` · `|` · `^` · `&` · `=` `!=` · `<` `<=` `>` `>=` · `<<` `>>` `>>>` · `++` · `+` `-` · `*` `/` `//` `%` · Präfix `-` `+` `++` `!` `~` `#` · `[ ]` und Funktionsaufruf.
- Text: `"…{ausdruck}…"`, `"{wert;funktion;arg}"`. Escapes `\n \t \r \" \\ \{ \} \uXXXX`. In festen Textwerten (fx aus) gelten nur `\{` und `\}` als Escape.
- Eingebaute Variablen `Now` (Sekunden, pro Block fest) und `NaN`. Unbekannte Variablen ergeben `null`.
- 93 eingebaute Funktionen (`Builtins` + `MoreBuiltins`, Automate hat 103): Mathe, Text/Regex, Container, Typen/JSON, Datum/Zeit. Jede hat eine englische Beschreibung für die spätere Hilfe im Editor. Unbekannte Funktionen und falsche Argumentzahlen sind Syntaxfehler.
- `JsonValues` (für `jsonEncode`/`jsonDecode` und feste Werte) und `ValueCodec` (verlustfreie Speicherung).

## 6. UI (Module `ui-editor`, `app`)
Material 3 mit eigenem Neon-Theme (E12), immer dunkel, alle Texte **Englisch** in `strings.xml` (E8).

**Stil-Bausteine** (`ui-editor/…/editor/style/Neon.kt`, von der App mitbenutzt):
- `Neon` (Farbpalette), `NeonStyle`/`LocalNeon` (Glühstärke; das App-Theme setzt immer `NeonStyle.Night`. Die Hell-Variante bleibt nur für Bibliotheks-Vorschauen).
- `Modifier.neonGlow(color, shape, intensity)`: weicher Bloom aus 12 dünnen, durchscheinenden Konturen mit quadratischem Abfall. Läuft auf allen Android-Versionen gleich, weil `BlurMaskFilter` vor API 28 nicht hardwarebeschleunigt ist.
- `drawNeonPath` (Kanten als „Leuchtröhre“: Bloom, farbiger Kern und im Dunkeln eine helle Innenlinie), `drawNeonDot` (Anschlüsse, Statuslicht), `neonTextShadow` (leuchtende Schrift).
- `NeonSectionTitle` (`// TITEL` in Monospace, grau), `NeonDivider` (schlichte graue Linie unter der Toolbar), `NeonFab` (einfarbig im Akzent), `NeonButton`.
- Ruhige Palette (0.15.1): `NeonStyle.Night` glüht nur noch mit 0.2, daher fallen die helle Innenlinie der Kanten und der helle Punkt in Anschlüssen weg. `EditorColors.category` mischt die Grundfarbe jeder Kategorie zu 50 % mit `Neon.Mute` (Grau), so bleiben die Kategorien unterscheidbar.
- Blocksymbole: `BlockIcons` (Material Symbols, Apache-2.0), je Blocktyp oder ersatzweise je Kategorie. Farben je Port und Kategorie in `EditorColors`, getrennt für Dunkel und Hell. Bildschirme laut Video-Analyse: Flow-Liste → Flow-Detail (Start/Stop, Privilegien, Log) → Flowchart-Editor → Block-Picker → Block-Editor (+ Hilfe pro Block) → Laufzeitansicht → Einstellungen.

### Umsetzung (Phase 3)
| Teil | Datei(en) | Inhalt |
|---|---|---|
| Navigation | `app/…/ui/nav/Navigation.kt` | Schlüssel `FlowListKey`, `FlowDetailKey(id)`, `FlowEditorKey(id)`; ViewModels mit Assisted Injection (`hiltViewModel<VM, VM.Factory>`). Neuer Flow → Detail und Editor werden gestapelt (Zurück führt zur Detailseite). |
| Flow-Liste | `ui/list/*` | Suche (Titel + Beschreibung), Sortierung Titel/geändert/erstellt (bleibt bei Drehung erhalten), laufende Fibers je Flow, FAB legt „Untitled“ mit einem Flow-beginning-Block an. |
| Flow-Detail | `ui/detail/*` | Beschreibung, Start/Stop, Anzahl laufender Fibers, Privilegien (Phase 3: immer „No privileges required“), Log in Monospace (letzte 500 Zeilen, live). Menü: Edit properties, Duplicate, Clear log, Delete (mit Rückfrage; stoppt den Flow vorher). |
| Editor-Logik | `ui-editor/…/FlowEdits.kt`, `EditHistory.kt`, `FlowEditorController.kt` | Reine Funktionen: Block hinzufügen (nächste freie Nummer, Nummern werden nie wiederverwendet), verschieben (Raster 12 dp), verbinden/trennen, löschen (inkl. eingehender Verbindungen), duplizieren (ohne Verbindungen), Variablen sammeln und umbenennen (auch in Ausdrücken und Textvorlagen), sperren. Probleme kommen aus `CompiledFlow`. |
| Flowchart | `FlowchartCanvas.kt`, `FlowLayout.kt` | Punktraster, Pan/Zoom (0,3–2,5×), Blöcke 136×84 dp mit Nummer, Kategoriesymbol und Kurztext, Rahmen und Bloom in Kategoriefarbe (rot bei Problemen, Cyan beim Hervorheben). OK/YES/GO unten, NO/FAIL/DO/NEW rechts, IN oben. Kanten rechtwinklig; Rückwärtskanten laufen in einer Spur rechts neben den Blöcken. **Ziehen am Block** verschiebt, **Ziehen am Ausgang** auf einen Block verbindet, auf leere Fläche trennt; Tippen öffnet den Block-Editor, langes Drücken das Menü Edit/Duplicate/Delete. |
| Block-Picker | `BlockPicker.kt` | Vollbild, Suche, aufklappbare Kategorien mit Anzahl, veraltete Blöcke durchgestrichen. |
| Block-Editor | `BlockEditorDialog.kt`, `ParamValues.kt` | Abschnitte Options (Proceed mit Erklärung), Input arguments, Output variables, Conditions, Comment; fx-Schalter je Argument wandelt Werte sinngemäß um. Felder je Typ: Text (Vorlagen-Prüfung), Zahl, Dauer (h/m/s), Kontrollkästchen (dreiwertig, wenn kein Standard), Auswahl. Syntaxfehler und Variablenvorschläge direkt am Feld; „?“ zeigt die Block-Hilfe. |
| Editor-Menü | `EditorDialogs.kt`, `FlowEditorScreen.kt` | Lock (sperrt alle Änderungen), Go to (Blocknummer → zentrieren + hervorheben), Variables (Liste + Umbenennen), Properties. |
| Speichern | `app/…/ui/editor/FlowEditorViewModel.kt` | Autosave (E10); beim Verlassen vor Ablauf der Wartezeit speichert ein App-weiter Scope. |
| DI | `app/…/di/AppModule.kt` | Datenbank, `FlowRepository`, `LogRepository`, `RuntimeStateDao`, `AppSettings`, `BlockRegistry.core()`, `FlowEngine` (mit `AlarmTimer`) als Singleton im App-Prozess. |

### Umsetzung (Phase 4)
| Teil | Datei(en) | Inhalt |
|---|---|---|
| Navigation | `ui/nav/Navigation.kt` | Neu: `FlowRuntimeKey(id)`, `SettingsKey`. Zahnrad in der Flow-Liste → Einstellungen; Käfer-Symbol und Knopf RUNTIME auf der Detailseite → Laufzeitansicht. |
| Laufzeitansicht | `ui/runtime/*` | Flowchart nur lesend. Fiber-Markierungen am Rahmen (Lime läuft, Amber wartet, Magenta angehalten) mit Zähler. Roter Punkt = Haltepunkt (Antippen schaltet um). Fiber-Chips zur Auswahl; die Ansicht folgt der gewählten Fiber. Debug-Leiste: Step mode, STEP, CONTINUE, STOP FIBER. Reiter Variables (Name, Typ, Wert) und Log (letzte 200 Zeilen). Aktualisierung höchstens alle 150 ms. |
| Detailseite | `ui/detail/*` | Wie in V7: Bearbeiten-FAB (Stift), Privilegienliste mit Kontrollkästchen, „Log (N B)“, F-Zeilen ganz rot. Das Log kommt aus Room (500 Zeilen). |
| Einstellungen | `ui/settings/SettingsScreen.kt` | Alle Privilegien mit Erklärung, „Run on system startup“, Log level (Debug/Info/Warning/Failure), „Log block entries“, Version. |
| Editor-Gesten | `ui-editor/…/FlowchartCanvas.kt`, `FlowEditorScreen.kt`, `FlowEdits.kt` | Nach V8: Verbindung verschieben oder auf leere Fläche löschen. IN-Anschluss ziehen nimmt alle eingehenden Verbindungen mit. Kontextleiste „A connection / N connections · DELETE“. UNDO-Snackbar nach jeder Änderung. `editable = false`, `markers` und `breakpoints` für die Laufzeitansicht. |
| Gemeinsam | `ui/common/Terminal.kt` | Terminal-Zeilen, Log-Farben, `formatBytes`. |
| Auswahlmodus (0.9.2, V10) | `ui-editor/…/BlockSelection.kt`, `FlowEditorScreen.kt`, `FlowchartCanvas.kt`, `FlowEdits.kt` | Ein Gesten-Erkenner pro Block: Tippen, langer Druck (Auswahl), langer Druck + Bewegen (Ziehen); schnelles Wischen bleibt beim Schwenken der Ansicht. Die Auswahl lebt im Editor-Bildschirm, Blöcke, die es nicht mehr gibt, fallen heraus. `BlockClipboard` (Prozess-weit) für Kopieren/Einfügen auch zwischen Flows. `FlowEdits.copyBlocks/pasteBlocks/deleteBlocks`. „By privilege usage“ ordnet Blöcke über `PermissionSpec.rationale` zu. |

## 7. Neuen Block hinzufügen
1. Ein `object` anlegen, das `BlockDefinition` implementiert: Typ-ID `kategorie.name`, `displayName` wie in Automate, `description`, `category`, `kind` (ACTION/DECISION, bei SPECIAL eigene `ports`).
   - Reine Ablaufblöcke kommen nach `engine/src/main/kotlin/app/flowpilot/engine/blocks/`.
   - Android-Blöcke kommen ab Phase 5 nach `blocks/…/<kategorie>/`.
2. `params` (`ParamSpec` mit `ParamType` und Standardwert), `outputs` (`OutputSpec`), `proceedModes` (erster Eintrag ist der Standard) und `permissions` deklarieren.
3. `execute(ctx)` umsetzen:
   - Eingaben mit `ctx.param(id)` lesen, Ausgaben mit `ctx.setOutput(id, wert)` schreiben.
   - Zum Warten `ctx.sleep(...)` oder eigene suspend-Funktionen nutzen.
   - Bei Fehlern `BlockFailure(text, typ)` werfen.
   - Den Anschluss zurückgeben.
   - Zustand über mehrere Eintritte (wie For each) gehört in `ctx.state`, nie in Felder des Objekts.
4. `summary(block)` für den Kurztext im Diagramm.
5. Hat der Block keinen Eingang (wie *Flow beginning*), `hasInput = false` setzen. Optionen, die in Automate unter „Options“ stehen, bekommen `section = ParamSection.OPTIONS`.
6. In die Registry eintragen: Blöcke ohne Android in eine Paketliste von `StandardBlocks` (z. B. `package2`). Android-Blöcke sind **Klassen** im Modul `blocks`, die ihre Plattform-Dienste über `UiHosts`, `PhoneHosts`, `ContentHosts`, `SensorHost` oder `BluetoothHost` bekommen (fehlt einer, die Schnittstelle erweitern und in `blocks/…/android` umsetzen); sie kommen in `AndroidBlocks.packageN(...)`.
   - Braucht der Block eine Laufzeit-Berechtigung, sie in `permissions` angeben und in `Privilege` (app) einem Privileg zuordnen; die Detailseite zeigt sie dann beim Flow.
   - Warten auf etwas anderes als Zeit (Dialog, Ereignis) immer in `ctx.waitFor { … }`, damit die Laufzeitansicht „wartet“ zeigt und Stoppen abbricht.
   - Was beim Fiber-Ende weg muss (Benachrichtigung), mit `ctx.onFiberStop(key) { … }` anmelden. Ein Symbol in `ui-editor/…/BlockIcons.kt` ergänzen.
   - Variablenlisten als `ParamType.VARIABLES`, Verweise auf andere Blöcke als `ParamType.BLOCK` mit `blockType`, aufgenommene Gesten als `ParamType.GESTURE`.
   - Ausgaben, die Automate oben unter „Variable“ zeigt, bekommen `section = OutputSection.VARIABLE`.
   - Feste Werte für „Current values“ liefert `currentValues(flow, block)`, laufend aktualisierte `liveValues(block)`; den Stromverbrauch eines Sensors `powerUsage()`. Zahlen mit Einheit bekommen `ParamSpec.unit`.
   - Nutzt der Block Aufrufe, die Android nicht offiziell erlaubt, `notice` setzen (gelber Hinweis). Ein Knopf, der Argumente aus einer Liste füllt, ist ein `argumentPicker`.
7. Unit-Test mit `runTest` und `testEngine()` (siehe `engine/src/test/.../EngineTestSupport.kt`), für Android-Blöcke mit `engineWith(Fakes())` (`blocks/src/test/.../FakeHosts.kt`). Neue Dialoge bekommen einen Screenshot-Test.

## 8. Konventionen
- Kotlin offizieller Stil, keine Platzhalter-Dateien, jede Datei kompilierbar.
- Block-Typ-IDs englisch (stabil, Automate-nah), Anzeigenamen englisch wie in Automate.
- Projektdokumente (`*.md`) bleiben deutsch, Code-Kommentare englisch.
- Neue Bildschirme bekommen einen Screenshot-Test in `app/src/test/…/ScreenshotTest.kt`. Bilder werden nach `docs/screenshots` kopiert.
- Commits pro Phase/Paket, Dokumente (`ARCHITECTURE.md`, `CHANGELOG.md`, `MISSING.md` ab Phase 4, `RESEARCH.md`) werden mitgepflegt.
