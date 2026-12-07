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
| GET | `/api/party` | Token | laufende Runde „Gemeinsam schauen“: `{active, key?, title?, members?}` (ab 3.6, Feature `party`) |
| * | `/party/<key>/…` | Schlüssel/Mitglied | „Gemeinsam schauen“ – siehe unten (kein Token nötig: Gäste müssen nicht gekoppelt sein) |
| GET | `/api/continue` | Token | „Weiterschauen“: `{items:[{key, title, position, duration, updated, done?, media?, url?}]}` – siehe unten (ab 3.5, Feature `continue`) |
| POST | `/api/mirror` | Token | `{url, title, kind?: "mirror"\|"screen", input?, platform?}` – dieses Gerät zeigt den Live-Stream unter `url`; mit `input` (Eingabekanal) darf es das Gerät steuern |
| POST | `/api/remote` | Token | Fernsteuerung anfragen: das Gerät fragt seinen Nutzer (bis 60 s) und teilt dann seinen ganzen Bildschirm → `{url, input \| null, platform, title, control, note}`; abgelehnt 403, keine Antwort 408, schon geteilt 409 |
| POST | `/remote/<key>/input` | Schlüssel | Eingabekanal (lang laufend, `Transfer-Encoding: chunked`, NDJSON) – siehe „Fernsteuerung“ |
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

## „Weiterschauen“ abgleichen (ab 3.5)

`GET /api/continue` liefert höchstens 20 Videos, neueste Verlaufseinträge zuerst: angefangene (`position` ≥ 5000 ms)
und mit bekanntem Zeitpunkt fertig gesehene (`done: true`, `position` 0). Zeiten in ms, `updated` = wann die Position
gespeichert bzw. das Video fertig wurde (0 = unbekannt, von einer älteren Version gespeichert).

- `key`: Vergleichsschlüssel, weil dasselbe Video auf beiden Geräten andere Adressen hat (`C:\…`, `content://…`).
  Dateiname ohne Medien-Endung, sonst der Titel (ohne Endung); dann NFC, klein, `[\s._-]+` → ein Leerzeichen.
  FluxLink-Adressen (`/media/<id>`, `/cast/<key>`) haben keinen Dateinamen → Titel. Ein Video, das von einem
  anderen Gerät übernommen wurde, behält dessen Schlüssel.
- `media`: Kennung in `/api/library` dieses Geräts, wenn die Datei freigegeben ist – die Gegenstelle spielt dann
  `/media/<media>` ab. `url`: Internet- oder Heimnetz-Adresse (nicht `localhost`, keine `/media`, `/cast`, `/mirror`).
- Abgleich bei der Gegenstelle: gleicher Schlüssel und `updated` mehr als 2 s neuer → Position (Unterschied > 3 s)
  bzw. „fertig“ übernehmen, mit dem Zeitpunkt von dort (kein Hin und Her). Hat das eigene Video eine Position, aber
  keinen Zeitpunkt, bleibt es unverändert. Videos ohne Gegenstück mit `media`/`url` erscheinen als „vom Handy/PC“.
- Gemeinsame Testfälle: `desktop/test/fixtures/continue-sync.json` (Node und Kotlin).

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

## Ganzen Bildschirm teilen und fernsteuern

Neben der Spiegelung des Player-Bilds kann ein Gerät seinen **ganzen Bildschirm** teilen (Windows: Hauptbildschirm
per Bildschirmaufnahme, Android: MediaProjection). Der Stream hat dasselbe Format wie die Spiegelung (`/mirror/<key>`).

- **Teilen (selbst angestoßen):** Das teilende Gerät startet die Aufnahme und schickt `/api/mirror` mit `kind: "screen"`
  und – nur wenn „Steuerung erlauben“ gewählt ist – `input: "http://<ip>:<port>/remote/<key>/input"`.
- **Fernsteuern (angefragt):** Das steuernde Gerät ruft `/api/remote` auf. Das geteilte Gerät fragt seinen Nutzer
  (Dialog bzw. Benachrichtigung) und antwortet erst danach. Windows kann einzelne gekoppelte Geräte „ohne Nachfrage“
  zulassen; Android fragt immer (die Freigabe der Bildschirmaufnahme verlangt das System jedes Mal). Android braucht zusätzlich die Freigabe der
  Bildschirmaufnahme und für Eingaben die Bedienungshilfe „FluxPlayer Fernsteuerung“ (sonst `control: false`).
- Während geteilt wird, zeigt das geteilte Gerät das ständig an (Windows: Leiste oben am Bildschirm mit „Beenden“,
  Android: Benachrichtigung mit „Beenden“). Ohne Zuschauer endet die Sitzung nach 4 s (bzw. 30 s ohne ersten Zuschauer).

### Eingabekanal

Eine POST-Anfrage mit `Transfer-Encoding: chunked`, die offen bleibt. Jede Zeile ist ein JSON-Ereignis oder ein Array
davon. Unbekannte oder ungültige Ereignisse werden ignoriert. Koordinaten beziehen sich auf den geteilten Bildschirm
(0..1).

```
{"t":"move","x":0.5,"y":0.5}              Mauszeiger (absolut)
{"t":"rel","dx":0.01,"dy":-0.02}           relativ (Touchpad), Anteil der Bildschirmgröße
{"t":"down","b":0,"x":…,"y":…}            Maustaste drücken (0 links, 1 Mitte, 2 rechts), Position optional
{"t":"up","b":0}                           Maustaste loslassen
{"t":"wheel","dx":0,"dy":1.5}              Mausrad in Rastungen (positiv = nach unten/rechts)
{"t":"key","key":"Control","down":true}    Taste (Namen wie KeyboardEvent.key; einzelne Zeichen klein)
{"t":"text","s":"Grüße"}                   Text (Unicode, unabhängig vom Tastaturlayout)
{"t":"nav","a":"back"}                     Android: back, home, recents, notifications
```

Windows speist Maus und Tastatur über `SendInput` ein (nicht in Fenster, die als Administrator laufen; kein
Strg+Alt+Entf). Android setzt Mausklicks in Tippen/langes Drücken um, Ziehen in Wischen, Mausrad in Wischgesten,
Rechtsklick/Esc in „Zurück“ und Text über die Bedienungshilfe ins fokussierte Eingabefeld.

## „Gemeinsam schauen“ (ab 3.6)

Der Gastgeber (PC oder Handy) leitet eine Runde in seinem FluxLink-Server. Die Einladung ist ein Link
`http://<Adresse>:<Port>/party/<key>#alt=<weitere Adressen>` – `key` sind 32 Hex-Zeichen, Meshnet/Tailscale-Adressen
(100.64.0.0/10) stehen zuerst, bis zu 5 weitere nach `alt=` (Komma-getrennt). Gäste probieren alle Adressen
gleichzeitig. Regeln und Abgleich in `desktop/src/renderer/player/party-protocol.js` und
`app/…/party/PartyProtocol.kt` (Abgleichstest `PartyTest`).

| Methode | Pfad | Zweck |
|---|---|---|
| GET | `/party/<key>` | `{flux, party, title, host, members}` – im Browser (Accept: text/html) eine Hinweisseite |
| GET | `/party/<key>/time` | `{t}` Uhr des Gastgebers (ms) – Uhrenabgleich: 5 Proben, die mit der kürzesten Laufzeit zählt |
| POST | `/party/<key>/join` | `{name, platform, device}` (+ optional `Authorization: Bearer <Kopplungs-Token>` = eigenes Gerät) → `{member, id, hello}`; voll oder entfernt 403 |
| GET | `/party/<key>/events?m=<member>` | Ereignisstrom (Server-Sent Events, alle 15 s ein Lebenszeichen) |
| POST | `/party/<key>/act?m=<member>` | `{type: play\|pause\|seek\|rate\|chat\|react\|status\|leave, pos?, rate?, text?, emoji?, buffering?}`; ohne Steuerrecht 403 |
| GET | `/party/<key>/media/<Name>?m=&v=` | nur das geteilte Video (Range); Web-Videos stattdessen über `media.url` direkt |
| GET | `/party/<key>/sub/<i>/<Name>?m=` | Untertitel-Datei des Gastgebers |

Stand der Wiedergabe: `state = {v, playing, pos, rate, at}` – `pos` in s zum Zeitpunkt `at` (ms, Uhr des Gastgebers);
Soll-Stelle = `pos + (jetzt − at)/1000 · rate`. Gäste springen bei mehr als 1,5 s Abweichung (in der Pause 0,25 s)
und passen sonst das Tempo an (höchstens ±8 %). Ereignisse: `hello`, `state` (`action`: play, pause, seek, rate,
wait, resume; `by`), `members`, `rights`, `chat`, `react`, `media` (neues Video), `kicked`, `end`. Puffert ein Gast
länger als 2 s, hält die Runde an (`wait`) und läuft weiter, wenn alle bereit sind; drückt der Gastgeber währenddessen auf Abspielen, wird auf diese Gäste 20 s lang nicht gewartet.
Grenzen: 16 Teilnehmer (Gastgeber + 15 Gäste), Chat 8 Nachrichten / 10 s, Reaktionen 12 / 5 s; Gäste ohne Lebenszeichen fallen nach 45 s heraus.

