# Den FlowPilot-Assistenten nachtrainieren (optional)

Der Assistent läuft mit jedem LiteRT-LM-Modell (`.litertlm`). Ein kleines Modell lernt das Werkzeug-Protokoll (`CALL {…}` / `RESULT {…}`) und die Blocknamen zuverlässiger, wenn man es darauf nachtrainiert (LoRA). Das braucht eine Grafikkarte, z. B. ein kostenloses Google-Colab-Notebook (T4).

⚠ Diese Schritte konnte ich in meiner Umgebung (ohne GPU) **nicht ausführen**. Insbesondere die Umwandlung in `.litertlm` hängt von Googles Konverter-Version ab; prüfe dessen aktuelle Anleitung.

## 1. Trainingsdaten erzeugen
```
python3 tools/finetune/make_dataset.py docs/AI_PROMPT.md > flowpilot_train.jsonl
```
Das ergibt etwa 1100 Dialoge (Block suchen → ausführen → antworten, Rückfragen, Flow anlegen). **Eigene Beispiele** im selben Format (eine JSON-Zeile mit `messages`) verbessern das Ergebnis am meisten, z. B. echte Sätze von dir („Mach das WLAN aus“) mit dem richtigen Ablauf.

## 2. Nachtrainieren (Colab, LoRA)
Ein gängiger Weg ist [Unsloth](https://github.com/unslothai/unsloth) mit einem kleinen Gemma- oder Qwen-Modell:
1. Neues Colab-Notebook mit GPU, `pip install unsloth`.
2. Basismodell laden (z. B. `unsloth/gemma-3-1b-it`), LoRA anhängen (`get_peft_model`, r=16).
3. `flowpilot_train.jsonl` hochladen, mit dem Chat-Template des Modells formatieren, mit `SFTTrainer` 1–3 Epochen trainieren.
4. LoRA ins Modell einmischen und als Hugging-Face-Modell speichern (`save_pretrained_merged`).

## 3. In LiteRT-LM umwandeln
Mit Googles LiteRT-Torch-Konverter (früher „AI Edge Torch“, Generative API) das gespeicherte Modell in eine `.litertlm`-Datei umwandeln (int8/int4-Quantisierung für das Handy). Anleitung: https://ai.google.dev/edge/litert/ und das LiteRT-LM-Repository (https://github.com/google-ai-edge/LiteRT-LM).

## 4. In FlowPilot laden
Datei aufs Handy kopieren, Assistent → ⋮ → **Pick model file**.
