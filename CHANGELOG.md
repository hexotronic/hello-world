# CHANGELOG – FlowPilot

Format: neueste Einträge oben. Phasen gemäß Projektplan (0 Recherche … 6 Feinschliff).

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
