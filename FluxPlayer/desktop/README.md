# FluxPlayer für Windows

Electron-App mit derselben GPU-Pipeline wie FluxPlayer für Android (Frame-Generierung, Upscaler, Anime4K,
Zoom-Ausschnitt, Downscaler) und FluxLink zum Handy. Details und Bedienung: `../README.md`,
Protokoll: `../docs/FluxLink.md`.

## Aufbau

| Ordner | Inhalt |
|---|---|
| `src/main/` | Hauptprozess: Fenster, Einstellungen (`settings.js`), FluxLink (`lan/`: Server, Gerätesuche, Client, Bibliothek, Kopplung) |
| `src/renderer/` | Oberfläche (`app.js`), Live-Spiegelung (`mirror.js`, `player/mirror-protocol.js`), GPU-Pipeline (`player/flux-renderer.js`), mpv-Shader-Interpreter (`player/mpvhook.js`) |
| `src/generated/` | Von der Android-App exportiert (`DesktopExportTest`): Shader, Modi, Katalog, Anime4K-Modelle |
| `build/` | `package-win.js` (portables ZIP), Icons |
| `test/` | `lan` (Netzwerk), `mirror` (Live-Spiegelung), `mpvhook` (Gleichheit mit Kotlin), `renderer` (WebGL2 in Chromium), `e2e` und `mirror.e2e` (ganze App, zwei Instanzen) |

## Entwickeln

```bash
npm install
npx electron@45.3.4 .            # App aus den Quellen starten
npm test
npm run package:win              # dist/FluxPlayer-<Version>-win-x64.zip
```

Die Kotlin-Tests der Android-App (`LanTest`) prüfen FluxLink auch gegen diese Node-Module
(`test/peer-server.js`, `test/peer-client.js`) – in beide Richtungen.
