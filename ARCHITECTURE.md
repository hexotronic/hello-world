# ARCHITECTURE.md – FlowPilot

Stand: Phase 1 (Entwurf, wartet auf Freigabe). Grundlage: [RESEARCH.md](RESEARCH.md), [docs/VIDEO_ANALYSIS.md](docs/VIDEO_ANALYSIS.md).

## 1. Festgelegte Entscheidungen
| Nr. | Entscheidung | Begründung |
|---|---|---|
| E1 | Ausdruckssprache **so nah wie möglich an Automate** (Syntax, Typen, Wahrheitswerte 1/0, `{…}`-Interpolation). | Deine Vorgabe; Automate-Flows lassen sich 1:1 abtippen. |
| E2 | **Variablenmodell wie Automate:** Variablen gehören der Fiber; Fork/Subroutine kopieren sie. Gemeinsame Werte nur über *Atomic*-Blöcke und *Variables give/take*. | Deine Vorgabe; vermeidet Wettlaufsituationen. |
| E3 | **Keine Google Play Services.** Bewegungserkennung selbst gebaut (GPS-Geschwindigkeit + Schrittsensor + Significant Motion), Standort über `LocationManager`. | Deine Vorgabe. |
| E4 | Gesperrte Systemschalter (WLAN, BT, mobile Daten, Flugmodus) über **Shizuku** (Bibliothek von Maven Central, kein Google-Dienst) bzw. optional Root. | Für normale Apps seit API 29/33 gesperrt (RESEARCH §5). |
| E5 | Feste Textwerte (fx aus) sind **Textvorlagen**: `{ausdruck}` darin wird ersetzt. | Im Video V1 sichtbar: `content://settings/{categoryName}` bei fx aus. |
| E6 | Engine läuft als **Foreground Service Typ `specialUse`**, Neustart nach Boot über `BOOT_COMPLETED`. | Einziger Typ ohne Laufzeit-Voraussetzungen, darf aus BOOT_COMPLETED starten (RESEARCH §5). |
| E7 | compileSdk/targetSdk **37**, minSdk **26**, AGP 9.5 mit **eingebautem Kotlin** (kein `kotlin-android`-Plugin), KSP statt kapt, **Room 3** (Coroutines, SQLiteDriver). | Aktuelle stabile Versionen (RESEARCH §6, Phase-1-Recherche unten). |
| E8 | **App-Sprache Englisch.** Alle Texte in `strings.xml` (Standard-Ressourcen englisch), damit später weitere Sprachen ergänzt werden können. Blocknamen identisch zu Automate (z. B. „Variable set“, „Call incoming“). | Deine Vorgabe (ersetzt „Deutsch“ aus dem ursprünglichen Prompt); gleiche Namen erleichtern das 1:1-Nachbauen. |

## 2. Modulstruktur
```
build-logic/        Gradle-Convention-Plugins (Android-Library, JVM-Library, Compose, Hilt)
model/        JVM   Flow-Modell (Flow, Block, ParamValue, Ports), JSON-Serialisierung, Schema-Migration
expression/   JVM   Lexer, Parser, AST, Interpreter, Value-Typen, eingebaute Funktionen
engine/       JVM   Fiber-Scheduler, Block-Registry, BlockDefinition-API, Flusssteuerungs-Blöcke
blocks/       AAR   Android-Blöcke (Gerät, Konnektivität, UI, …), Berechtigungs-Beschreibungen, Android-Adapter
data/         AAR   Room-3-Datenbank, Repositories, DataStore-Einstellungen, Import/Export
ui-editor/    AAR   Compose: Flowchart-Canvas, Block-Picker, Block-Editor
app/          APK   Activity, Navigation, Flow-Liste, Laufzeitansicht, Einstellungen, Foreground Service, Boot-Receiver, Hilt-Graph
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

## 3. Flow-Format (JSON) und Datenmodell
- Schema: [docs/schema/flow.schema.json](docs/schema/flow.schema.json) (JSON Schema 2020-12). Beispiele (gegen das Schema geprüft): [driving_notifier](docs/examples/driving_notifier.flow.json), [settings_finder](docs/examples/settings_finder.flow.json).
- Kernideen:
  - Blöcke haben eine **Nummer** (`id`), die nie wiederverwendet wird (`nextBlockNumber`).
  - Verbindungen liegen am Quellblock: `"exits": {"yes": 4, "no": 13}` – **pro Anschluss höchstens ein Ziel**, beliebig viele eingehende. So kann das Format keine ungültigen Mehrfachkanten enthalten.
  - Parameter: entweder `{"expr": "…"}` (fx an) oder `{"value": …}` (fx aus, Text als Vorlage, E5).
  - Ausgaben: `"outputs": {"callerNumber": "callernum"}`.
  - `proceed` speichert den Proceed-Modus.
- **Versionierung/Migration:** `schemaVersion` (ganzes Dokument) + `typeVersion` (pro Blocktyp). `FlowMigrator` führt eine Kette `v1→v2→…` auf dem rohen JSON aus, bevor in Kotlin-Klassen gelesen wird; Blocktypen können eigene Migrationen registrieren. Unbekannte Blocktypen bleiben beim Laden erhalten (Platzhalter-Block), damit nichts verloren geht.
- Anschlüsse: `in` (implizit), `ok`, `yes`, `no`, `fail` (Failure catch), `new` (Fork), `do` (For each), `go` (Flow beginning) – wie im Video.

### Room-3-Tabellen (Modul `data`)
| Tabelle | Spalten (Auszug) | Zweck |
|---|---|---|
| `flows` | id (PK, UUID), title, description, json, schemaVersion, sortOrder, createdAt, modifiedAt | Flow-Definitionen (JSON als Text, Metadaten für Liste/Suche) |
| `fibers` | id (PK), flowId, parentId, blockId, state (RUNNING/WAITING/STOPPED), variables (JSON), waitInfo (JSON), startedAt | Laufzeitzustand → Fortsetzen nach Prozess-Ende/Neustart |
| `atomics` | flowId + name (PK), value (JSON) | Atomic-Variablen pro Flow |
| `log` | id, flowId, fiberId, blockId, time, level (I/W/F/D), message | Flow-Log im Automate-Format `Zeit Level Fiber@Block: Text` |
Einstellungen (Log-Level, Autostart, Sicherheitslimits) liegen in **DataStore**. Room-Schemas werden exportiert (`schemaDirectory`), Migrationen über `@AutoMigration`, bei Umbenennungen mit `AutoMigrationSpec`.

## 4. Engine
- **Fiber** = Ausführungszeiger (aktuelle Blocknummer) + eigene Variablen + Elternbeziehung. Fibers laufen als Coroutines.
- **Ein gemeinsamer Ausführungs-Thread pro Engine** (`Dispatchers.Default.limitedParallelism(1)`): Blocklogik läuft nie gleichzeitig → keine Datenrennen bei Variablen/Atomics. Langsame Arbeit (HTTP, Dateien) wechselt innerhalb des Blocks auf `Dispatchers.IO`, Warten (Proceed „when …“) suspendiert nur die eigene Fiber.
- Ablauf pro Schritt: Parameter auswerten → `execute()` → Ausgaben zuweisen → Anschluss wählen → nächster Block. Kein Ziel am Anschluss = Fiber endet.
- **Fehler** stoppen die Fiber („Stopped by failure“), außer ein *Failure catch* liegt auf dem Weg davor → dessen `fail`-Anschluss.
- **Persistenz:** Beim Erreichen eines wartenden Blocks wird der Fiber-Zustand gespeichert. Nach Prozess-Ende/Neustart setzt die Engine wartende Fibers am selben Block fort (wie „Run on system startup: Resume running flows“).
- **Schutz:** Schrittbegrenzung pro Zeit (Endlosschleifen ohne Warten werden gedrosselt und geloggt), Sicherheitslimits für SMS/Anrufe (wie Automate: max. 10 in 12 h, einstellbar).
- **Debugging-Haken:** Engine meldet Ereignisse (FiberStarted, BlockEntered, VariableChanged, FiberStopped) als `Flow` → Laufzeitansicht, Schritt-für-Schritt-Modus (Phase 4).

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
- Handgeschriebener **Lexer → Pratt-Parser → AST → Tree-Walking-Interpreter**; AST wird pro Parameter beim Laden des Flows einmal geparst und zwischengespeichert. Syntaxfehler werden im Block-Editor sofort angezeigt.
- Werte: `Null`, `Num(Double)`, `BigInt`, `Text`, `Arr`, `Dict` (geordnet, Text-Schlüssel).
- Operatoren/Funktionen nach Automate; was die Recherche noch nicht abdeckt (RESEARCH §7), wird markiert und nachgezogen.

## 6. UI (Module `ui-editor`, `app`)
Material 3, Hell/Dunkel, alle Texte **Englisch** in `strings.xml` (E8). Bildschirme laut Video-Analyse: Flow-Liste → Flow-Detail (Start/Stop, Privilegien, Log) → Flowchart-Editor → Block-Picker → Block-Editor (+ Hilfe pro Block) → Laufzeitansicht → Einstellungen.

## 7. Neuen Block hinzufügen (Kurzanleitung, wird ab Phase 2 konkret)
1. Klasse in `blocks/…/<kategorie>/` anlegen, die `BlockDefinition` implementiert (Typ-ID `kategorie.name`).
2. Parameter/Ausgaben/Anschlüsse/Berechtigungen deklarieren, `summary()` und `execute()` implementieren.
3. Strings (Name, Beschreibung, Hilfe) englisch in `blocks/src/main/res/values/strings.xml`.
4. Im Hilt-Modul per `@IntoSet` in die Registry eintragen.
5. Unit-Test mit Fake-Context; Blockliste in `RESEARCH.md` §4 abhaken.

## 8. Konventionen
- Kotlin offizieller Stil, keine Platzhalter-Dateien, jede Datei kompilierbar.
- Block-Typ-IDs englisch (stabil, Automate-nah), Anzeigenamen englisch wie in Automate.
- Projektdokumente (`*.md`) bleiben deutsch, Code-Kommentare englisch.
- Commits pro Phase/Paket, Dokumente (`ARCHITECTURE.md`, `CHANGELOG.md`, `MISSING.md` ab Phase 4, `RESEARCH.md`) werden mitgepflegt.
