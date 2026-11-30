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
| POST | `/api/pair` | Code | `{code, id, name}` → `{token, id, name, platform}`; falscher Code → 403, nach 5 Fehlversuchen 30 s Sperre (429) |
| GET | `/api/library` | Token | `{items:[{id, title, size, mime, folder, modified}]}` |
| GET/HEAD | `/media/<id>` | Token | Datei mit Range-Unterstützung (206) |
| GET/HEAD | `/cast/<key>` | Schlüssel | einzelne, für eine Übertragung freigegebene Datei (Range) |
| POST | `/api/cast` | Token | `{url, title, position}` – dieses Gerät spielt die Adresse ab (Position in ms) |
| POST | `/api/control` | Token | `{action: play\|pause\|toggle\|seek\|stop\|volume, position?, value?}` |
| GET | `/api/status` | Token | `{state: idle\|playing\|paused, title, position, duration, speed}` |

Token: Header `Authorization: Bearer <token>` oder Parameter `?t=<token>` (für Video-Adressen).

## Koppeln

Jedes Gerät zeigt einen 6-stelligen Code. Wer sich verbinden will, gibt den Code des anderen Geräts ein
(`/api/pair`) und bekommt ein Token, das beide Seiten speichern. Gekoppelte Geräte lassen sich auf dem
Server-Gerät wieder entfernen; ein neuer Code macht alte Codes ungültig (Tokens bleiben gültig).

## „An Gerät senden“

- Internet-Adresse: wird unverändert per `/api/cast` geschickt.
- Lokale Datei: der Sender gibt sie unter `/cast/<zufälliger Schlüssel>` frei und schickt diese Adresse.
- Danach steuert der Sender per `/api/control` und liest `/api/status` (Fernbedienung).
