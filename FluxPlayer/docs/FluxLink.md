# FluxLink – Verbindung zwischen FluxPlayer (Android) und FluxPlayer für Windows

Version 1. Beide Apps sind gleichzeitig Server und Client. Alles läuft nur im lokalen Netz (WLAN/LAN),
ohne Cloud.

## Gerätesuche (UDP, Port 47820)

JSON-Nachrichten als UDP-Broadcast (255.255.255.255 und die Broadcast-Adresse jedes Netzwerks):

```json
{"flux":1,"type":"hello","id":"<Geräte-ID>","name":"Wohnzimmer-PC","platform":"windows","version":"1.7.0","port":47821}
```

- `hello` alle 5 s und beim Start; Geräte ohne `hello` seit 16 s gelten als offline.
- `query` (gleiche Felder) fragt aktiv nach – Empfänger antworten sofort per Unicast mit `hello`.
- Geräte können auch per IP-Adresse von Hand hinzugefügt werden (`GET /api/info`).

## HTTP (Port 47821, sonst der nächste freie bis 47830)

Alle Antworten haben `Access-Control-Allow-Origin: *`. JSON in UTF-8.

| Methode | Pfad | Zugriff | Zweck |
|---|---|---|---|
| GET | `/api/info` | offen | `{flux, id, name, platform, version, features}` |
| POST | `/api/pair` | Code | `{code, id, name, platform, back?: {token, port}}` → `{token, id, name, platform}`; mit `back` ist die Kopplung gegenseitig; falscher Code → 403, nach 5 Fehlversuchen 30 s Sperre (429) |
| POST | `/api/probe` | Token | `{url: "http://<ip>:<port>/api/info"}` → `{ok}` – ruft die Adresse ab (erreicht dieses Gerät die Gegenstelle?) |
| GET | `/api/library` | Token | `{items:[{id, title, size, mime, folder, modified}]}` |
| GET/HEAD | `/media/<id>` | Token | Datei mit Range-Unterstützung (206) |
| GET/HEAD | `/cast/<key>` | Schlüssel | einzelne, für eine Übertragung freigegebene Datei (Range) |
| POST | `/api/cast` | Token | `{url, title, position}` – dieses Gerät spielt die Adresse ab (Position in ms) |
| POST | `/api/control` | Token | `{action: play\|pause\|toggle\|seek\|stop\|volume, position?, value?}` |
| GET | `/api/status` | Token | `{state: idle\|playing\|paused, title, position, duration, speed}` |
| POST | `/api/mirror` | Token | `{url, title}` – dieses Gerät zeigt den Live-Stream unter `url` (Bildschirm-Spiegelung) |
| GET | `/mirror/<key>` | Schlüssel | Live-Stream der Spiegelung (Binärformat, siehe unten) |
| POST | `/mirror/<key>/key` | Schlüssel | Empfänger braucht ein Schlüsselbild (nach verworfenen Bildern); höchstens alle 300 ms wirksam |

Token: Header `Authorization: Bearer <token>` oder Parameter `?t=<token>` (für Video-Adressen).

## Koppeln

Jedes Gerät zeigt einen 6-stelligen Code. Wer sich verbinden will, gibt den Code des anderen Geräts ein
(`/api/pair`) und bekommt ein Token, das beide Seiten speichern. Gekoppelte Geräte lassen sich auf dem
Server-Gerät wieder entfernen; ein neuer Code macht alte Codes ungültig (Tokens bleiben gültig).

## „An Gerät senden“

- Internet-Adresse: wird unverändert per `/api/cast` geschickt.
- Lokale Datei: der Sender gibt sie unter `/cast/<zufälliger Schlüssel>` frei und schickt diese Adresse.
- Danach steuert der Sender per `/api/control` und liest `/api/status` (Fernbedienung).

## Bildschirm live spiegeln

Das sendende Gerät kodiert sein **fertig gerendertes Bild** (inklusive Frame-Generierung, Upscaler, Zoom)
live als Video und gibt es unter `/mirror/<key>` frei; danach bittet es das Zielgerät per `/api/mirror`, den
Stream zu öffnen. Mehrere Empfänger sind möglich.

Stream (HTTP-Antwort ohne Länge, `Content-Type: application/x-fluxmirror`):

```
"FLXM" 0x01                          Kopf: Kennung + Version
Paket: Typ (1 Byte) · Länge (uint32 BE) · Zeitstempel µs (uint64 BE) · Nutzdaten
  'C'  Konfiguration (JSON): {"video":{"codec":"avc"|"vp8","width","height","fps","bitrate"?},
       "audio":{"rate","channels","format":"s16le"} | null, "title"}
  'V'  Videobild: 1 Byte Flags (1 = Schlüsselbild) + Bilddaten (H.264 Annex-B bzw. VP8-Rohbild)
  'A'  Ton: PCM s16le, verschachtelt
  'E'  Ende der Spiegelung
```

Zeitstempel: Mikrosekunden einer beliebigen, aber für Bild **und** Ton gemeinsamen Uhr des Senders – jeweils
der Zeitpunkt, zu dem das Bild beim Sender angezeigt bzw. der Ton hörbar wird (Ausgabe-Verzögerung schon
eingerechnet). Empfänger bilden diese Uhr mit einem Ausgleichspuffer (50–250 ms, wächst bei verspäteten Paketen,
schrumpft bei ruhigem Netz) auf ihre eigene ab und geben Bild und Ton zu diesen Zeiten aus.

Neue Empfänger bekommen zuerst die letzte Konfiguration und ab dem nächsten Schlüsselbild Videodaten.
Schlüsselbilder kommen regulär alle 10 s und zusätzlich auf Anfrage (neuer Empfänger, `/mirror/<key>/key`).
Kommt ein Empfänger nicht hinterher, verwirft der Sender Videobilder bis zum nächsten Schlüsselbild
(geringe Verzögerung statt wachsendem Rückstand) und senkt die Bitrate; bei ruhiger Leitung steigt sie langsam
wieder.
