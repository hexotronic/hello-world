# Flows mit einem KI-Chat bauen (Copy & Paste)

Seit 0.47.0 kannst du Flows in einem KI-Chat (z. B. Claude) beschreiben und das Ergebnis per Zwischenablage in FlowPilot einfügen. FlowPilot schickt nichts selbst ins Internet; du kopierst nur Text hin und her.

## Neuen Flow bauen
1. In FlowPilot: Flow-Liste → ⋮ → **Build with AI chat**. FlowPilot kopiert einen Prompt in die Zwischenablage. Er enthält das Flow-Format, alle Blöcke mit ihren Anschlüssen, Parametern und Ausgaben sowie die Funktionsliste der Ausdruckssprache.
2. Im Chat: einfügen und darunter beschreiben, was der Flow tun soll, z. B. „Wenn der Akku unter 20 % fällt, zeige eine Benachrichtigung und schalte den Energiesparmodus ein.“
3. Die Antwort des Chats kopieren, entweder nur den JSON-Block oder die ganze Antwort.
4. In FlowPilot: ⋮ → **Paste flow**. FlowPilot holt den JSON-Teil heraus, ergänzt fehlende Angaben, ordnet die Blöcke an, speichert den Flow und öffnet ihn. Findet es Probleme (unbekannte Blöcke, falsche Anschlüsse, unbekannte Parameter), steht das erste in der Meldung. Der Flow startet nicht von selbst.

## Bestehenden Flow ändern
Flow öffnen → ⋮ → **Copy for AI chat**, im Chat einfügen (am besten zusammen mit dem Prompt aus Schritt 1) und die Änderung beschreiben. Die Antwort fügst du wieder mit **Paste flow** ein; sie wird als neuer Flow gespeichert, der alte bleibt unverändert.

## Ohne App
Derselbe Prompt liegt als Datei in [AI_PROMPT.md](AI_PROMPT.md). Er wird bei neuen Blöcken neu erzeugt (Test `ClaudeFlowsTest` schreibt `blocks/build/ai-prompt.md`).

## Was „Paste flow“ akzeptiert
- Den JSON-Block in ```json … ``` oder die ganze Chat-Antwort; dann gilt der erste JSON-Block, sonst alles zwischen der ersten `{` und der letzten `}`.
- `{"flow": {…}}` oder direkt das Flow-Objekt mit `"blocks"`.
- Parameter als einfache Werte (`"duration": 5`) statt `{"value": 5}`; Ausdrücke als Text mit `=` vorne (`"=count + 1"`) oder `{"expr": "count + 1"}`.
- Ports in beliebiger Schreibweise (`"GO"` → `go`). Fehlende `id`/`title`/`nextBlockNumber` werden ergänzt. Fehlen alle Positionen, ordnet FlowPilot die Blöcke von oben nach unten an.

⚠ Ein Chat kann Fehler machen, also Parameter erfinden oder Blöcke falsch verbinden. Prüfe den Flow im Editor, bevor du ihn startest, besonders bei Blöcken, die Nachrichten senden, Anrufe tätigen oder Dateien löschen.
