# FluxPlayer für Windows

Electron-App mit derselben GPU-Pipeline wie FluxPlayer für Android (Frame-Generierung, Upscaler, Anime4K,
Zoom-Ausschnitt, Downscaler) und FluxLink zum Handy. Details und Bedienung: `../README.md`,
Protokoll: `../docs/FluxLink.md`.

## Aufbau

| Ordner | Inhalt |
|---|---|
| `src/main/` | Hauptprozess: Fenster, Einstellungen (`settings.js`), FluxLink (`lan/`: Server, Gerätesuche, Client, Bibliothek, Kopplung) |
| `src/renderer/` | Oberfläche (`app.js`), Einstellungen mit eigenen Werten und Darstellung (`settings-ui.js`, Paletten/Werte-Parser `player/ui-theme.js` – gleich wie `ThemeSpec.kt`), Live-Spiegelung (`mirror.js`, `player/mirror-protocol.js`), GPU-Pipeline (`player/flux-renderer.js`), mpv-Shader-Interpreter (`player/mpvhook.js`) |
| `src/generated/` | Von der Android-App exportiert (`DesktopExportTest`): Shader, Modi, Katalog, Anime4K-Modelle |
| `src/main/media/` | Kompatibilitätsmodus: FFmpeg finden/laden (`ffmpeg.js`, ZIP-Entpacker `zip.js`), Prüfen per ffprobe, Stream als fragmentiertes MP4; im Fenster `transcode.js` (MediaSource) und `player/transcode-plan.js` (direkt/umverpacken/umwandeln) |
| `build/` | `package-win.js` (portables ZIP), Icons |
| `test/` | `lan` (Netzwerk), `mirror` (Live-Spiegelung), `mpvhook` (Gleichheit mit Kotlin), `renderer` (WebGL2 in Chromium), `ui-theme` (Paletten, eigene Werte), `e2e`, `crash.e2e` (Grafik- und Oberflächenabsturz überstehen), `mirror.e2e`, `remote.e2e` und `ui.e2e` (ganze App, teils zwei Instanzen) |

## Entwickeln

```bash
npm install
npx electron@45.3.4 .            # App aus den Quellen starten
npm test
npm run package:win              # dist/FluxPlayer-<Version>-win-x64.zip
```

Die Kotlin-Tests der Android-App (`LanTest`) prüfen FluxLink auch gegen diese Node-Module
(`test/peer-server.js`, `test/peer-client.js`) – in beide Richtungen.
