# FluxPlayer – Video-Player für Android mit Frame-Generierung

Ein vollwertiger Video-Player im Stil der großen Desktop-/Mobil-Player – für den privaten Gebrauch.
Besonderheit: **Frame-Generierung** (Zwischenbildberechnung auf der GPU), damit 24/30-fps-Videos
flüssig mit 60/90/120 Hz laufen, plus **frei zoombares Bild**.

## Funktionen

**Wiedergabe**
- Engine: AndroidX Media3 (ExoPlayer) + FFmpeg-Erweiterung (nextlib)
  - Container: MP4, MKV, WebM, MOV, AVI, TS/M2TS, FLV, MPEG-PS, OGG, WAV … sowie WMV/ASF/RMVB über den FFmpeg-Demuxer
  - Codecs: H.264, H.265/HEVC, VP8/VP9, AV1 (Hardware) und FFmpeg-Software-Decoder als Rückfall;
    Audio inkl. AC-3, E-AC-3, DTS, TrueHD, FLAC, Opus, Vorbis, MP3, AAC
  - Automatischer Rückfall: unbekannter Container → FFmpeg-Demuxer, Decoder-Fehler → FFmpeg-Decoder
- Hardware/Software-Decoder umschaltbar
- Audiospuren, Untertitelspuren, Videoqualität (HLS/DASH) wählbar
- Externe Untertitel laden (SRT, VTT, ASS/SSA, TTML), Untertitel-Verzögerung und -Größe
- Geschwindigkeit **0,05×–4×** (logarithmischer Regler mit Feinschritten), langes Drücken = 2×;
  unter 0,1× wird der Ton automatisch stummgeschaltet (Untergrenze der Audio-Engine)
- A-B-Wiederholung, Wiederholen (Titel/Alle), Zufall, Sleep-Timer (auch „am Videoende“)
- Playlists (ganzer Ordner, M3U/PLS), Fortsetzen an der letzten Position, Verlauf
- Bild-in-Bild (auch automatisch), Hintergrundwiedergabe mit Medien-Benachrichtigung
- Schnappschuss (PNG in „Bilder/FluxPlayer“)
- Equalizer mit Presets + Lautstärke-Boost bis 200 %
- Bildeinstellungen: Helligkeit, Kontrast, Sättigung, Gamma

**Internet**
- Direkte Links (MP4, MKV, WebM …), HLS (.m3u8), DASH (.mpd), Smooth Streaming, RTSP, RTMP, UDP
- IPTV-/M3U-Playlists inkl. `#EXTVLCOPT` (User-Agent, Referer), PLS
- Webseiten-Erkennung: sucht `<video>`/`<source>`, `og:video` und eingebettete .m3u8/.mp4-Links
- Eigene Header (Referer, User-Agent), Links per „Teilen“ aus dem Browser öffnen

**Frame-Generierung** (eigener OpenGL-ES-3-Renderer)
- Jedes Videobild wird mit seinem Präsentationszeitstempel in einen Ringpuffer kopiert;
  bei jedem Display-Refresh wird das Bild für den exakten Zeitpunkt berechnet
- Modi: *Aus*, *Überblenden*, *Bewegungsinterpolation*, **Bewegung Pro** (zusätzlich Kanten-Verfeinerung mit
  Farbvergleich und präzises Warping per Fixpunkt-Iteration – gemessen +0,6 bis +3 dB an Objektkanten)
- **Szenenwechsel-Erkennung** in allen Modi: bei harten Schnitten wird nicht gemorpht (keine Geisterbilder)
- Bewegungsschätzung auf der GPU: grobe Vollsuche → zwei Verfeinerungsstufen mit Kandidatensuche
  (räumliche Nachbarn + zeitliche Vorhersage, Subpixel-Genauigkeit) → Median-Filter;
  das Zwischenbild entsteht durch Warping beider Nachbarbilder entlang des Bewegungsfelds,
  bei unsicheren Stellen (Verdeckungen) wird weich auf Überblendung zurückgefallen
- Qualitätsstufen *Leistung / Ausgewogen / Qualität / Ultra*
- **Ziel-Bildrate** wählbar: System, Display-Maximum, 30/48/60/90/120/144 fps – das Display wird
  auf genau diese Rate oder ein Vielfaches umgeschaltet (spart Akku), sonst wird die Ausgabe getaktet
- **Ultra (Zeitlupe)**: Bewegungsfeld in halber Auflösung über 4 Pyramidenstufen, Kanten-Verfeinerung
  mit Farbvergleich, **bidirektionaler Fluss** (Vorwärts + Rückwärts) mit Verdeckungserkennung per
  Fixpunkt-Iteration – Objektkanten bleiben sauber statt auszufransen
- **Zeitlupen-Boost**: in Zeitlupe automatisch stärker rechnen (≤ 0,6× mind. „Qualität“, ≤ 0,3× „Ultra“);
  tempoabhängiges Timing, damit auch bei 0,05× (Bilder 0,8 s auseinander) flüssig interpoliert wird;
  die Berechnung wird auf mehrere Display-Refreshes verteilt, damit sie nicht ruckelt
- Statistik-Overlay (Quell-fps, Ausgabe-fps, Anteil generierter Bilder)

**Upscaler** (einmal pro Videobild, nicht pro Display-Refresh)
- Ein/Aus-Schalter („Upscale“ in der Player-Leiste: Tippen = an/aus, lang drücken = Einstellungen)
- **Automatisch** (Standard): misst die Rechenzeit jedes Modells auf dem Gerät und nimmt das stärkste,
  das ins Zeitbudget passt (Kantenadaptiv → KI S → KI M → KI VL; mit Frame-Generierung ≤ 60 % eines
  Display-Refreshs); bei Rucklern schaltet die Automatik selbst herunter;
  oder **selbst bestimmen**: Modell und Faktor frei wählen
- Modelle: *Bikubisch* (Catmull-Rom), *Kantenadaptiv* (glättet Treppen, FSR-artig) und
  **KI S / M / L / VL** sowie **KI M + Entrauschen** – neuronale Upscaler (Anime4K CNN x2 von bloc97, MIT-Lizenz, siehe
  `app/src/main/assets/upscalers/LICENSE-Anime4K.txt`), ausgeführt über einen eingebauten
  Interpreter für mpv-User-Shader (`render/MpvHook.kt`); Zwischenergebnisse in RGBA16F
- **Eigene Upscaler laden**: mpv-User-Shader (.glsl) für MAIN oder LUMA, z. B. FSRCNNX; die Datei wird
  vor dem Übernehmen geprüft (nicht unterstützt: //!TEXTURE, //!COMPUTE)
- Faktor wählbar: Automatisch (bis Displayauflösung), 1,5×, 2×, 3×, 4× (max. 2560 px);
  KI-Modelle rechnen je Durchgang 2×, ab 3× zweimal hintereinander
- Kontrastadaptive Schärfung; Frame-Generierung arbeitet direkt auf den hochgerechneten Bildern
  (Bewegungsschätzung auf unveränderter absoluter Auflösung, damit sie nicht teurer wird)
- Gemessen (2× gegen Original, PSNR): harte Kanten Bikubisch 29,2 dB → KI M 37,0 dB;
  feine Naturtexturen Bikubisch+Schärfe 54,1 dB, KI ~50 dB – KI ist ideal für Anime, Zeichentrick,
  Text und klare Konturen, Bikubisch/Kantenadaptiv für feinkörnige Realfilm-Texturen

**Zoom & Bild**
- Pinch-Zoom 25 %–1000 % um den Fingerpunkt, Verschieben mit einem oder zwei Fingern
- **Zoom-Ausschnitt hochrechnen** (Standard an): beim Hineinzoomen wird nur der sichtbare Teil
  (+12 % Rand, damit Verschieben keine Neuberechnung braucht) bis 8× auf Bildschirmschärfe hochgerechnet –
  vorher wurde das ganze Bild hochgerechnet und der Ausschnitt nur bilinear vergrößert. Die KI bekommt nur
  den Ausschnitt (bei 4× Zoom ≈ 1/10 der Pixel), Frame-Generierung läuft weiter auf dem Ausschnitt.
  Gemessen (2× Zoom, Video in Bildschirmauflösung, PSNR gegen Original): Bikubisch +2,3 dB,
  Kantenadaptiv +3,1 dB; Foto mit KI VL +0,9 dB. Schnappschüsse im Zoom speichern genau den sichtbaren Bereich.
- **Downscaler** (Ressourcen sparen): Render-Auflösung 100 / 85 / 75 / 66 / 50 % – Frame-Generierung und
  Upscaler rechnen auf weniger Pixeln, Android skaliert per Hardware hoch (Bedienelemente und Untertitel
  bleiben scharf). „Auf Anzeigegröße verkleinern“ (Standard an) verkleinert Videos, die größer sind als
  ihre Anzeige (Hochformat, Bild-in-Bild, 4K), vorab in 1,25er-Stufen – beim Hineinzoomen wird automatisch
  wieder die volle Auflösung genutzt
- Seitenverhältnis: Einpassen, Füllen, Strecken, Original 1:1, 16:9, 4:3, 21:9, 1.85:1, 2.35:1, 1:1

**Gesten** (Randzonen bleiben für Android-Gesten frei, einstellbar): Wischen horizontal = Spulen, links vertikal = Helligkeit, rechts vertikal = Lautstärke,
Doppeltippen links/rechts = ±10 s, Mitte = Pause, Bedienungssperre

## Installation

APK auf das Handy kopieren und öffnen („Installation aus unbekannten Quellen“ erlauben).
Voraussetzung: Android 8.0+ mit OpenGL ES 3.0 (praktisch jedes Gerät seit 2016).

Hinweis: Lokal gebaute und per GitHub Actions gebaute APKs sind mit unterschiedlichen
Debug-Schlüsseln signiert – beim Wechsel zwischen beiden vorher die alte Version deinstallieren.
Für einen festen Schlüssel die Umgebungsvariablen `FLUX_KEYSTORE`, `FLUX_KEYSTORE_PASSWORD`,
`FLUX_KEY_ALIAS` und `FLUX_KEY_PASSWORD` setzen.

## Bauen

```bash
cd FluxPlayer
./gradlew assembleRelease        # -> app/build/outputs/apk/release/app-release.apk
./gradlew testDebugUnitTest      # Unit- und UI-Tests
```

Benötigt JDK 17+ und Android SDK mit Plattform 37.2. Bei jedem Push baut außerdem der
Workflow `.github/workflows/fluxplayer-apk.yml` die APK (Artefakt „FluxPlayer-apk“).

## Grenzen

- DRM-geschützte Streams (Netflix, Disney+ …) und Seiten wie YouTube, die keine direkten Videolinks
  ausliefern, werden nicht unterstützt.
- Frame-Generierung kostet GPU-Leistung und Akku; bei schwachen Geräten „Leistung“ oder „Überblenden“ wählen.
