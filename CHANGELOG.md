# CHANGELOG – FlowPilot

Format: neueste Einträge oben. Phasen gemäß Projektplan (0 Recherche … 6 Feinschliff).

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
