# VidGrab – Videos extern abspielen (Firefox & Chromium, Android & Desktop)

Firefox-Add-on, das Video-Dateien und Streams auf Webseiten findet und sie mit einem Fingertipp in
**VLC**, MX Player, mpv, Just Player, Kodi oder einer beliebigen anderen App öffnet.
Läuft in **Firefox** (Android & Desktop) und in **Chromium-Browsern** (Chrome, Edge, Brave, Vivaldi … sowie
Android-Browser mit Erweiterungen). Auf dem Desktop gibt es „Link kopieren“ und „M3U für VLC“.

## Funktionen

- **Erkennt** MP4, WebM, MKV, MOV, … sowie **HLS** (`.m3u8`) und **DASH** (`.mpd`) – über die
  Netzwerkantworten (Content-Type) *und* über das Seiten-DOM (`<video>`, `<source>`, Links, `og:video`).
- **Filtert Ballast**: HLS/DASH-Segmente (`.ts`, `.m4s`, …), Blob-URLs, Vorschau-Clips unter 1 MB.
- **Analysiert Streams**: Qualitäten (1080p, 720p, …) als Direktstart-Knöpfe, Dauer, Live, DRM-Warnung.
- **Startet den Player** per Android-Intent (`intent://…;package=org.videolan.vlc;type=video/*`),
  inkl. Seitentitel als Videotitel.
- **„Andere App“** öffnet die Android-App-Auswahl, **„Kopieren“** und **„Teilen“** für alles andere.
- **„M3U“** speichert eine Playlist mit Referer und User-Agent der Seite – damit spielt VLC auch Streams ab,
  die ohne diese Header mit *403 Forbidden* antworten.
- Zähler am Add-on-Symbol, helles und dunkles Design, keine Datensammlung, keine externen Server.

## Bedienung

1. Seite mit Video öffnen und das Video **kurz abspielen** (viele Seiten laden den Stream erst dann).
2. Firefox-Menü (⋮) → **Erweiterungen** → **VidGrab**.
3. Beim gewünschten Eintrag auf **„In VLC öffnen“** tippen. Firefox fragt evtl. „In App öffnen?“ → bestätigen.

**Noch schneller:** Auf jedem Video im Browser sitzt oben rechts ein kleines, halbtransparentes Symbol (▶↗).
**Tippen** öffnet das Video direkt in VLC bzw. der eingestellten App, **lange drücken** zeigt alle gefundenen
Videos. Läuft das Video, blendet sich das Symbol nach ein paar Sekunden fast ganz aus und erscheint bei
Berührung wieder.
Läuft das Video im Browser über einen Stream (blob:), nimmt der Knopf automatisch den besten erkannten
Stream der Seite. Abschaltbar in den Einstellungen („Knopf direkt am Video anzeigen“).

**Firefox soll nicht jedes Mal nachfragen?** Das ist eine Firefox-Einstellung, kein Add-on-Verhalten:
Firefox → Einstellungen → **„Links in Apps öffnen“** → **„Immer“**. (Nebenwirkung: auch normale Links,
z. B. zu YouTube oder Maps, öffnen dann direkt die passende App. In privaten Tabs fragt Firefox immer.)

**Eigene bzw. andere App als Standard:** VidGrab → Einstellungen → „Standard-App“. Neben VLC, MX Player,
mpv, Just Player, Next Player, Nova, KMPlayer, nPlayer, Kodi und Web Video Caster gibt es zwei Wege für
jede andere App:

- **„Android-Auswahl“** – beim ersten Abspielen zeigt Android alle passenden Apps (auch eigene). App
  wählen, **„Immer“** antippen – ab dann öffnet sie direkt. Kein Paketname nötig.
- **„Eigene App“** – Paketname (z. B. `de.example.player`) und einen Namen für den Knopf eintragen.
  Den Paketnamen zeigt der Play-Store-Link (`id=…`) oder eine App wie „App Manager“.

**Qualität:** Bei Streams mit mehreren Qualitäten (HLS) startet VidGrab standardmäßig direkt die
**höchste Stufe** – das Popup zeigt z. B. „startet mit 2160p“. (Bekäme VLC die Übersicht, finge es oft
niedrig an.) Hat ein Stream die Tonspur getrennt, bekommt VLC das Original (sonst fehlte der Ton) und
wählt selbst. Bei DASH-Streams und einzelnen MP4-Dateien gibt es nichts zu wählen.

**4K ruckelt?** VidGrab → Einstellungen → **„Maximale Qualität beim Abspielen“** → z. B. „Höchstens 1080p“,
oder „Automatisch“, damit VLC sich der Verbindung anpasst.
Zusätzlich hilft in VLC: Einstellungen → Video → **Hardwarebeschleunigung** auf „Automatisch“ bzw.
„Vollständig“ und unter Erweitert den **Netzwerk-Cache** erhöhen (z. B. 3000 ms).

**Video läuft in VLC nur ein paar Sekunden?** Meist wurde ein Werbe-/Vorschau-Clip oder nur ein Teilstück
erwischt. Über **„⋯“** bzw. das VidGrab-Menü einen anderen Eintrag wählen (HLS-Stream oder die größte
Datei). Bricht ein Stream nach kurzer Zeit mit Fehler ab, verlangt der Server meist den Referer der
Seite → **„M3U“** speichern und die Datei mit VLC öffnen.

Standard-Player und Startmethode lassen sich in den Einstellungen ändern
(Add-ons verwalten → VidGrab → Einstellungen). Falls der Knopf auf deinem Gerät nichts tut, stelle die
Startmethode auf „Direkt aus dem Popup“ oder „Über eine Startseite im neuen Tab“.

## Installation auf Android

Zwei Dinge muss man wissen:

1. **Normales Firefox installiert nur von Mozilla signierte Add-ons.** Unsignierte Dateien gehen nur in
   Firefox **Nightly** (oder Beta) mit geänderter Einstellung.
2. **Datei lässt sich nicht auswählen (ausgegraut)?** Der Datei-Dialog von Firefox erkennt `.xpi` auf
   manchen Geräten nicht. Dann die **`.zip`-Variante** nehmen (gleicher Inhalt) bzw. die Datei in `.zip`
   umbenennen.

Das Menü „Erweiterung aus Datei installieren“ ist versteckt:
**Einstellungen → Über Firefox → mehrmals (5–10×) auf das Firefox-Logo tippen**, bis
„Debug-Menü aktiviert“ erscheint. Danach steht es in den Einstellungen.

### Variante A – schnell, ohne Konto: Firefox Nightly

1. „Firefox Nightly for Developers“ aus dem Play Store installieren.
2. In Nightly `about:config` öffnen, nach `xpinstall.signatures.required` suchen und auf **false** setzen.
3. Debug-Menü freischalten (siehe oben) → **„Erweiterung aus Datei installieren“** →
   `vidgrab-<version>.zip` auswählen.

### Variante B – dauerhaft im normalen Firefox: von Mozilla signieren lassen

Geht komplett im Handy-Browser, kostenlos:

1. Auf <https://addons.mozilla.org/developers/> mit einem Mozilla-Konto anmelden.
2. **„Submit a New Add-on“** → **„On your own“** wählen (= nicht öffentlich, nur signieren).
3. `vidgrab-<version>.xpi` (oder `.zip`) hochladen, „Firefox for Android“ als Plattform anhaken, absenden.
4. Nach der automatischen Prüfung (meist wenige Minuten) unter *Manage Status & Versions* die
   **signierte Datei herunterladen**.
5. Falls nötig in `.zip` umbenennen (z. B. mit der App „Dateien“), dann im normalen Firefox:
   Debug-Menü freischalten → **„Erweiterung aus Datei installieren“** → Datei auswählen.

Alternativ vom Rechner aus: `npx web-ext sign --source-dir extension --channel unlisted --api-key … --api-secret …`
(API-Schlüssel unter <https://addons.mozilla.org/developers/addon/api/key/>).

### Variante C – Entwicklertest per USB

USB-Debugging am Handy aktivieren, in Firefox „Remote-Debugging über USB“ einschalten, dann:

```bash
npm run start:android -- --android-device <GERÄTE-ID>   # Geräte-ID: adb devices
```

Das Add-on ist dann bis zum Beenden von Firefox geladen.

## YouTube

YouTube liefert keine abspielbare Videodatei (nur verschlüsselte Häppchen über `blob:`). VidGrab gibt
deshalb den **YouTube-Link** (`https://www.youtube.com/watch?v=…`) an einen Player, der YouTube selbst
laden kann – erkannt werden Videos, Shorts, Live, `youtu.be` und auf anderen Seiten eingebettete Videos.

- **Android:** VidGrab → Einstellungen → „YouTube-Videos öffnen mit“: NewPipe, Tubular, LibreTube
  (über F-Droid/GitHub) oder die Standard-App (VLC versucht YouTube-Links selbst).
- **PC:** mit dem Windows-Helfer (unten) in VLC oder – zuverlässiger – mpv mit yt-dlp.

## Am PC direkt in VLC abspielen (Windows-Helfer)

Browser-Add-ons dürfen am PC keine Programme starten. Dafür gibt es den kleinen **Windows-Helfer**
(Ordner `windows-helper/`, gepackt als `dist/vidgrab-windows-helfer.zip`):

1. VLC installieren (oder mpv; für YouTube mit yt-dlp).
2. ZIP entpacken, **„Installieren.bat“** doppelklicken (keine Administratorrechte nötig).
3. Browser neu starten. Jetzt zeigt VidGrab „**In VLC öffnen**“ – im Menü und als Symbol auf den Videos.

Der Helfer ist ein PowerShell-Skript (Native Messaging) für Firefox, Chrome, Edge, Brave, Vivaldi und
Chromium. Er läuft nur, wenn VidGrab ihn aufruft, und startet ausschließlich den eingestellten Player
(VLC, mpv oder eigenes Programm) mit Adresse, Titel, Referer und User-Agent. Entfernen: „Deinstallieren.bat“.
Die Chromium-Variante hat dafür eine feste Erweiterungs-ID (`key` im Manifest).

### FluxPlayer

**PC:** VidGrab → Einstellungen → „PC (Windows-Helfer)“ → **FluxPlayer** (Windows-Helfer ab 1.2).
FluxPlayer nimmt beim Start nur Dateien an – der Helfer schreibt die Video-Adresse deshalb in eine kleine
Playlist (`%TEMP%\VidGrab\*.m3u`) und startet `FluxPlayer.exe` damit; läuft FluxPlayer schon, öffnet
sich das Video im vorhandenen Fenster. `FluxPlayer.exe` findet der Helfer selbst (laufendes Programm,
zuletzt benutzter Pfad, Desktop/Downloads/Dokumente); sonst den Pfad in den Einstellungen eintragen.
Upscaler, Frame-Generierung und RTX stellst du in FluxPlayer selbst ein. YouTube-Seiten lädt FluxPlayer
über „Video verbessern“ (yt-dlp).

**Android:** „Standard-App“ → **FluxPlayer** (`com.hexotronic.fluxplayer`) – die App nimmt
`http(s)`-Video-Links (MP4, HLS, DASH …) direkt an.

### Bildverbesserung mit NVIDIA RTX (PC)

VidGrab → Einstellungen → „Bildverbesserung am PC (NVIDIA RTX)“ – der Windows-Helfer (ab 1.1) gibt die
passenden Optionen an den Player weiter:

| Einstellung | VLC (ab 3.0.21) | mpv (ab 0.38) |
| --- | --- | --- |
| RTX Video Super Resolution | `--vout=direct3d11 --d3d11-upscale-mode=super` | `--vf=d3d11vpp=format=nv12:scale=2:scaling-mode=nvidia` |
| RTX Video HDR (SDR → HDR) | `--d3d11-hdr-mode=generate` | `…:nvidia-true-hdr` im selben Filter |
| Bewegungsglättung | – | `--video-sync=display-resample --interpolation --tscale=oversample` |

Voraussetzung: RTX-Grafikkarte, aktueller Treiber, in der NVIDIA App unter *System → Video* die
RTX-Video-Verbesserung einschalten; für HDR muss Windows-HDR an sein. Bei älterem VLC startet der Helfer
ohne diese Optionen und meldet das.

**Frame Generation:** Echte KI-Zwischenbilder bietet NVIDIA für Videoplayer nicht an („Smooth Motion“
wirkt nur in Spielen). Die Bewegungsglättung von mpv blendet Bilder passend zur Bildwiederholrate über –
flüssiger, aber keine neuen Bilder. Für echte Zwischenbilder beim Abspielen gibt es Zusatzprogramme wie
**Lossless Scaling** (Frame Generation für jedes Fenster) oder **SVP 4** (für mpv).

## Installation in Chromium (Chrome, Edge, Brave, Vivaldi …)

`npm run build` erzeugt zusätzlich `dist/vidgrab-chromium-<version>.zip` (Manifest V3) und den entpackten
Ordner `dist/chromium/`.

**Desktop:** ZIP entpacken → `chrome://extensions` (Edge: `edge://extensions`) → **Entwicklermodus** an →
**„Entpackte Erweiterung laden“** → den entpackten Ordner wählen.

**Android:** Chrome selbst kann keine Erweiterungen. Chromium-Browser mit Erweiterungen (z. B. Quetta,
Microsoft Edge, Yandex, Vivaldi) installieren sie meist nur aus dem **Chrome Web Store**; ob ein Browser
eine ZIP aus einer Datei lädt, ist je nach Browser verschieden. Zuverlässig wird es erst mit einer
Veröffentlichung im Chrome Web Store (einmalige Entwicklergebühr).

Unterschiede zur Firefox-Variante:

- Chromium startet Apps nur aus einem echten Fingertipp heraus. Deshalb gibt es dort die Startmethode
  „Über die aktuelle Seite“ nicht – „Direkt aus dem Popup“ wird automatisch verwendet. Der Knopf am Video
  funktioniert überall, auch in eingebetteten Playern.
- Das Hintergrundskript läuft als Service Worker. Die Fundliste wird in `storage.session` gesichert und
  übersteht so, dass Chromium den Worker nach kurzer Zeit beendet.

## Grenzen

- **DRM** (Netflix, Prime Video, Disney+, viele Mediatheken mit Widevine): nicht extern abspielbar.
  VidGrab zeigt in dem Fall eine Warnung.
- **YouTube** liefert keine Datei – VidGrab übergibt den YouTube-Link (siehe oben). Ob er abspielt,
  hängt vom Player ab (NewPipe/mpv+yt-dlp zuverlässig, VLC je nach Version).
- Manche Server verlangen **Cookies**; die kann ein externer Player nicht mitschicken.
  Gegen Referer-Sperren hilft der **M3U**-Knopf.
- Signierte Links laufen oft nach einiger Zeit ab – dann die Seite neu laden.

Bitte nur Inhalte abspielen, für die du die Rechte hast.

## Entwicklung

```bash
npm install       # web-ext
npm test          # Unit-Tests (Node, ohne Browser)
npm run lint      # Mozilla-Prüfung des Add-ons
npm run build     # Firefox: dist/vidgrab-<version>.xpi + .zip; Chromium: dist/vidgrab-chromium-<version>.zip
npm run build:chromium   # nur die Chromium-Variante
                  # außerdem: dist/vidgrab-windows-helfer.zip (Windows-Helfer)
npm run icons     # PNG-Symbole aus icons/icon.svg rendern (benötigt Playwright)
```

Aufbau:

| Datei | Aufgabe |
| --- | --- |
| `extension/manifest.json` | Firefox: Manifest V2, Android-kompatibel (`gecko_android`) |
| `extension/manifest.chromium.json` | Chromium: Manifest V3 (Service Worker `src/sw.js`) |
| `extension/src/common/compat.js` | Brücke `browser.*`/`chrome.*`, Nachrichten mit Antwort in beiden Browsern |
| `extension/src/background.js` | beobachtet Netzwerkantworten, hält die Liste pro Tab, analysiert m3u8/mpd |
| `extension/src/content.js` | sucht Videos im DOM, startet den Intent im Tab |
| `extension/src/common/media.js` | reine Hilfsfunktionen (Erkennung, Parser, Intent, M3U) – auch für Tests |
| `extension/src/popup/` | Popup mit Fundliste |
| `extension/src/options/` | Einstellungen |
| `extension/src/launch/` | Startseite als Ausweichweg für den Intent |
