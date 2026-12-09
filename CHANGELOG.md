# CHANGELOG – FlowPilot

Format: neueste Einträge oben. Phasen gemäß Projektplan (0 Recherche … 6 Feinschliff).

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
