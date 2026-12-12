# FluxPlayer – Video-Player für Android und Windows mit Frame-Generierung

Ein vollwertiger Video-Player im Stil der großen Desktop-/Mobil-Player – für den privaten Gebrauch.
Besonderheit: **Frame-Generierung** (Zwischenbildberechnung auf der GPU), damit 24/30-fps-Videos
flüssig mit 60/90/120 Hz laufen, plus **frei zoombares Bild**. Die **Windows-Version** (`desktop/`) nutzt
dieselben GPU-Shader; beide Apps verbinden sich über **FluxLink** im lokalen Netz (Streamen, Senden, Fernbedienung).

## Funktionen

**3.6.7 – 120 Hz auf HyperOS/MIUI ohne Root**
- HyperOS (PowerKeeper) hält Video-Apps bei 60 Hz und ignoriert die Fenster-Anfrage. Der Player meldet seine
  Wunschrate jetzt zusätzlich direkt bei PowerKeeper an (dieselbe interne Nachricht wie der Spiele-Dienst,
  `com.xiaomi.joyose.OVERRIDE_GAME_FRESHRATE`), beim Öffnen und alle 15 s. Voraussetzung: Bildwiederholrate
  im System auf 120 Hz. Undokumentiert, kann sich mit HyperOS-Updates ändern; auf anderen Geräten wirkungslos.

**3.6.6 – Hinweis bei vom System begrenzter Bildwiederholrate**
- Hält das System den Player trotz Anfrage bei 60 Hz (HyperOS bei Video-Apps), erklärt ein einmaliger Hinweis den
  Ausweg (Spiele-Turbo). Statistik nennt den Grund, wenn statt Bewegung nur überblendet wird.
- Xiaomi/POCO: 120 Hz für den Player über *Spiele-Turbo → App hinzufügen → Bildwiederholrate* oder per ADB
  `adb shell settings put system min_refresh_rate 120.0` (zurück: `adb shell settings delete system min_refresh_rate`).

**3.6.5 – 120 Hz: weitere Anforderungswege, Diagnose**
- Der Player stimmt das Display nicht mehr auf die Video-fps herunter (ExoPlayer-Bildratenwunsch aus).
- Android 15+: hohe Bildrate zusätzlich über die View angefordert.
- Statistik: „Display: 60 Hz · angefordert 120 · möglich 60/90/120“ – zeigt, ob das System die Anfrage ignoriert.

**3.6.4 – 120 Hz und Frame-Generierung auf schwachen Grafikchips**
- 120 Hz werden zusätzlich über die Bildfläche selbst angefordert (Surface.setFrameRate) und mit
  preferredRefreshRate – HyperOS/MediaTek ließ den Player sonst bei 60 Hz. Begrenzt das System trotzdem,
  zeigt die Statistik „Display: 60 Hz (max. 120 Hz)“.
- *Bildaufbereitung: Automatisch* nutzt wieder überall die volle Aufbereitung (die Streifen kamen vom
  Bildformat, siehe 3.6.3); schwache Chips (z. B. Mali-G52) rechnen dabei mit der Stufe „Leistung“.
- Direktanzeige: Statistik zeigt die Quell-Bildrate.

**3.6.3 – Grüne Streifen auf MediaTek-Displays (z. B. POCO C95 Pro)**
- Ursache gefunden: Die Bildfläche bekam das 24-Bit-Format RGB_888 (ohne Füllbyte). Der Display-Chip zeigte
  es schief an (grüne Streifen am Rand, verschobenes Bild), während Bildschirmaufnahmen normal aussahen.
  Jetzt wird immer ein 32-Bit-Format (RGBX/RGBA_8888) gewählt – auch wenn dafür die Aufnahmefähigkeit für die
  Spiegelung fehlt.

**3.6.2 – Direktanzeige für schwache Grafikchips**
- Neue Einstellung *Wiedergabe → Bildaufbereitung*: Automatisch / Volle Aufbereitung / Direktanzeige.
  Die Direktanzeige bringt das Decoder-Bild ohne Zwischenpuffer auf den Bildschirm (Zoom, Verschieben,
  Bildeinstellungen, Spiegeln und Schnappschuss gehen weiter; keine Zwischenbilder, kein Upscaler, kein Deinterlacer).
- *Automatisch* wählt sie bei Einstiegs-Mali (z. B. Mali-G52 MC2 im POCO C95 Pro, G31/G51/G57/G71/G72, Midgard T…)
  und PowerVR-Einstiegs-GPUs, deren Treiber die volle Aufbereitung nicht fehlerfrei schaffen (überlagerte Bilder).

**3.6.1 – Bildfehler auf Mali-Grafik (z. B. POCO/Redmi mit MediaTek)**
- Grüne Streifen und Farbfehler behoben: Dithering beim Speichern von Zwischendaten ist aus (Mali führt es
  im Gegensatz zu Adreno wirklich aus und verfälschte damit Bewegungsfeld und Deinterlacer-Zustand),
  Bewegungsdaten werden rundungssicher gespeichert, neue Zwischenpuffer starten schwarz statt mit Speicherresten,
  die Kopie aus dem Decoder liest nie über den sichtbaren Bereich hinaus.

**Neu in 3.6 – Gemeinsam schauen, Google Drive, Dialog verstärken, Ton-Versatz je Kopfhörer**

- **Gemeinsam schauen (Windows + Android)**: Ein Video zusammen schauen – auf den eigenen Geräten oder mit Freunden,
  alle an derselben Stelle. Im Player **Schnellmenü → „Gemeinsam schauen“ → „Runde mit diesem Video starten“**, die
  **Einladung** (ein Link) teilen oder kopieren. Die anderen fügen sie in FluxPlayer ein (Netzwerk-Tab bzw.
  „Gemeinsam schauen“ am PC, oder einfach ins Link-Feld; am Handy auch per „Teilen“ an FluxPlayer) – das Video
  startet bei ihnen an derselben Stelle. Gäste sehen **nur dieses eine Video**, nichts sonst vom Gerät.
  - **Ohne fremden Server**: Der Gastgeber verteilt Bild und Ton selbst über FluxLink – im selben WLAN oder über
    **NordVPN-Meshnet/Tailscale** (die 100.x-Adresse steht dann zuerst in der Einladung, weitere als Ersatz).
    Eigene gekoppelte Geräte mit laufender Runde erscheinen direkt zum Mitschauen.
  - **Gleichlauf**: Uhrenabgleich wie bei NTP, kleine Abweichungen gleicht ein unhörbar angepasstes Tempo aus
    (höchstens ±8 %), große ein Sprung, der die Ladezeit mit einrechnet. Pause, Springen und Tempo gelten für alle;
    puffert jemand, wartet die Runde kurz („Warte auf Anna …“, abschaltbar; Abspielen beim Gastgeber = nicht warten).
  - **Chat im Bild** (Blasen unten links), **Reaktionen** (👍 😂 😮 😢 ❤️ 🔥 👏 🎉 fliegen über das Bild) und
    **Steuerrechte**: „Alle dürfen steuern“ oder nur ausgewählte Gäste; ohne Recht springt der Player des Gastes
    zurück („Nur der Gastgeber steuert gerade“). Gäste lassen sich entfernen (sie kommen mit dem Link nicht wieder
    rein). Wechselt der Gastgeber zur nächsten Folge, laden alle mit.
  - Untertitel-Dateien des Gastgebers kommen mit („· vom Gastgeber“); Web-Videos lädt jeder direkt von der Webseite.
    Bis zu 15 Gäste. Am Handy endet die Runde, wenn der Player geschlossen wird; geht ein Gast in den Hintergrund,
    hält nur sein Player an.
- **Google Drive (Windows + Android)**: Eigene Ablage, geteilte Ablagen und Verknüpfungen durchsuchen und direkt
  streamen (mit Spulen, Untertiteln aus demselben Ordner, Vorschaubildern); Ordner als Wiedergabeliste. **Freigabe-
  Links** („Jeder mit dem Link“) spielen auch ohne Anmeldung – einfach ins Link-Feld einfügen. Für die Anmeldung legst
  du einmal eine eigene, kostenlose App-Kennung an (Anleitung unten und in der App); alle Zugriffe laufen direkt
  zwischen Gerät und Google. Drive-Videos funktionieren auch mit Weiterschauen, Ausschnitt speichern, „An Gerät
  senden“, Umwandeln/Mediathek am PC und in „Gemeinsam schauen“.
- **Dialog verstärken (Windows + Android)**: Aus / Leicht / Stark – hebt den Sprachbereich in der Mitte an und
  nimmt die Seiten zurück (bei 5.1 über den Center-Kanal). Im Player unter Equalizer bzw. Ton.
- **Ton-Versatz je Ausgabegerät**: Bluetooth-Kopfhörer hängen oft nach – „Ton früher/später“ wird pro Gerät
  gemerkt und beim Verbinden wieder angewendet. „Ton früher“ hält am PC das Bild entsprechend zurück, am Handy läuft
  die Bild-Uhr nach. Am PC hilft ein **Testsignal** (Blitz + Piepton) beim Einstellen.

**Google-Drive-Anmeldung einrichten (einmalig, ca. 5 Minuten)**

1. console.cloud.google.com öffnen und ein Projekt anlegen (z. B. „FluxPlayer“).
2. „APIs & Dienste → Bibliothek“: **Google Drive API** suchen und aktivieren.
3. „OAuth-Zustimmungsbildschirm“ (Google Auth Platform): Typ „Extern“, App-Name und E-Mail eintragen. Unter
   „Zielgruppe“ das eigene Google-Konto als Testnutzer hinzufügen – oder die App „veröffentlichen“ (im Testmodus läuft
   die Anmeldung nach 7 Tagen ab).
4. „Clients“ / „Anmeldedaten → OAuth-Client-ID erstellen“: Anwendungstyp **„Desktop-App“**. Client-ID und
   Clientschlüssel in FluxPlayer eintragen (Handy: Netzwerk → Google Drive; PC: Google Drive → Einrichten). Dieselbe
   Kennung funktioniert auf PC und Handy.
5. „Anmelden“. Zeigt Google „Diese App wurde nicht überprüft“: „Erweitert → Weiter zu …“ (es ist die eigene App).

**Neu in 3.5 – Fast jedes Format, Videos aus anderen Apps, Qualität per Knopf, nächste Folge, Weiterschauen auf PC und Handy, VPN-Schutz**

- **Fremde Formate am Handy: VLC-Engine als Ausweich-Player**: Kann Android ein Video nicht dekodieren – DivX/Xvid,
  WMV/VC-1, RealMedia, MPEG-2 auf vielen Geräten, FLV mit altem Codec, WMA/DTS-Ton ohne Ersatzspur … –, erkennt
  FluxPlayer das an den Spuren (statt schwarzem Bild oder Stille) und übergibt **automatisch an die eingebaute
  VLC-Engine** (libVLC 3.7). Dort laufen Spulen, Tonspur- und Untertitelwahl, Tempo, „Nächstes Video“, Weiterschauen
  und „Web-Videos nur mit VPN“ weiter; Wiedergabelisten gehen nach dem Video im normalen Player weiter. NAS- und
  Web-Quellen (mit Referer/Cookies) reicht der Player über eine lokale Brücke an VLC durch. Abschaltbar unter
  Einstellungen → Wiedergabe → **„Fremde Formate mit VLC-Engine“**; ohne sie nennt die Meldung das genaue Format.
- **Fremde Formate am PC**: Statt stumm oder schwarz zu spielen, prüft FluxPlayer jetzt Bild *und* Ton (auch bei
  Links, NAS und Medienservern, ohne FFmpeg über den Dateikopf) und wechselt bei Bedarf in den
  Kompatibilitätsmodus; fehlt FFmpeg, wird es **einmal automatisch geladen** (auch wenn sich der Dateiname der
  FFmpeg-Builds ändert).
- **Videos aus anderen Apps öffnen**: Downloader wie **VidGrab**, Browser und Stream-Apps finden FluxPlayer jetzt
  als Player für alle gängigen Endungen (auch „Film.Name.2024.mkv“ mit mehreren Punkten, Großschreibung, Dateien
  mit allgemeinem Typ „application/octet-stream“) und für **mehrere geteilte Videos** (→ Wiedergabeliste). Was solche
  Apps einem externen Player mitgeben (Konventionen von MX Player/VLC), wird übernommen: **Titel, Referer/User-Agent/
  Cookie** (ohne die viele Links mit 403 abbrechen), **Startposition**, **Untertitel** und ganze **Folgenlisten**.
- **Qualität per Knopf in der Steuerleiste (Windows + Android)**: Gibt es ein Video in mehreren Auflösungen
  (HLS/DASH-Streams oder eine Webseite mit 1080p/720p/480p-Fassungen), zeigt die Leiste **„Auto · 720p“**; antippen →
  Automatisch oder feste Stufe (mit Bitrate). Der Wechsel passiert an derselben Stelle. Bei Webseiten mit mehreren
  Fassungen startet gleich die beste, statt erst eine Auswahl zu zeigen.
- **Nächste Folge mit Countdown (Windows + Android)**: Am Ende einer Folge erscheint „Nächstes Video in 10 s“ mit
  Titel, **„Jetzt ansehen“** und **„Abbrechen“** (dann hält der Player am Ende an). Hat die Datei ein Abspann-Kapitel
  („Abspann“, „Credits“, „Ending“ …), startet der Countdown dort und überspringt den Rest des Abspanns. Dauer
  einstellbar (Sofort, 5–20 s oder eigener Wert) unter Wiedergabe; bei „Dieses Video wiederholen“, Schlaf-Timer
  „Ende des Videos“ und der letzten Folge erscheint er nicht.
- **Weiterschauen zwischen PC und Handy**: Gekoppelte Geräte (FluxLink) gleichen „Weiterschauen“ ab. Am PC bis
  20:15 gesehen → das Handy setzt dort fort, und umgekehrt; „fertig gesehen“ wird ebenfalls übernommen. Dasselbe Video
  wird am Dateinamen erkannt (Groß/Klein, Punkte, Unterstriche und Endung egal), es gewinnt jeweils der neuere Stand.
  Gibt es ein Video nur auf dem anderen Gerät, erscheint es als Karte **„vom Handy“ bzw. „vom PC“** und spielt direkt
  von dort (aus dessen freigegebenen Ordnern/Videos oder über die Web-/Heimnetz-Adresse) – der Fortschritt geht wieder
  zurück. Abgeglichen wird auf der Startseite bzw. in „Videos“, höchstens einmal pro Minute und nur im selben Netz
  (oder über Meshnet). Abschaltbar am PC unter Einstellungen → Wiedergabe, am Handy unter Geräte.
- **Widget „Weiterschauen“ (Android)**: Fürs Startbildschirm – das zuletzt angefangene Video mit Vorschaubild,
  Restzeit und Fortschritt, darunter zwei weitere. Antippen setzt genau an der gespeicherten Stelle fort (auch Videos
  vom PC, NAS oder Medienserver). Aktualisiert sich von selbst nach dem Schauen und nach dem Abgleich mit dem PC.
- **Lautstärke angleichen jetzt auch am Handy**: leise und laute Videos (oder laute Werbung zwischen leisen Folgen)
  auf ähnliche Lautstärke – dieselbe Regelung wie am PC (Ziel −20 dBFS, ±12 dB, schnell leiser, langsam lauter, mit
  Begrenzer gegen Übersteuern). Im Player unter Equalizer oder in den Einstellungen → Wiedergabe; die VLC-Engine
  nutzt dafür ihren eigenen Normalisierungsfilter.
- **Zoomen am PC einfach mit dem Mausrad** (ohne Strg); **Strg+Mausrad** = Lautstärke, Umschalt+Mausrad = Spulen,
  Touchpad-Zoomgeste zoomt immer, **Z** setzt zurück. Wer lieber Lautstärke auf dem Rad hat: Einstellungen →
  Bedienung → Mausrad.
- **VPN-Status überall sichtbar (Windows + Android)**: WireGuard, NordLynx/NordVPN, Tailscale, OpenVPN,
  Windows-VPN … werden erkannt und oben angezeigt. Neu: **„Web-Videos nur mit VPN“** – Webseiten, Stream-Links und
  Downloads starten erst, wenn ein VPN verbunden ist (Dateien, NAS und Heimnetz ausgenommen). Fällt das VPN während
  der Wiedergabe weg, hält FluxPlayer an und spielt danach an derselben Stelle weiter.

**Neu in 3.4 – NAS: UGREEN NASync (und andere) direkt durchsuchen und abspielen**

- **NAS über SMB (Windows + Android)**: FluxPlayer findet NAS-Geräte im Heimnetz von selbst – über **Bonjour/mDNS**,
  einen kurzen Blick auf Port 445 im eigenen Netz und den Namen aus der SMB-Begrüßung. **UGREEN NASync** (DXP-/DH-Serie,
  UGOS/UGOS Pro) wird an der UGOS-Weboberfläche erkannt und mit Modell angezeigt. Antippen → Benutzer und Passwort
  des NAS eingeben (oder **„Als Gast“**) → fertig. SMB 2.0 bis 3.1.1 mit Signieren und **Verschlüsselung**
  (AES-GCM/AES-CCM, z. B. wenn in UGOS „SMB-Verschlüsselung erzwingen“ an ist). Synology, QNAP, Fritz!Box-Speicher
  und Windows-Freigaben funktionieren genauso. Am PC: Seitenleiste → **„NAS“**; am Handy: Tab **„Netzwerk“** → „NAS (UGREEN & Co.)“.
- **WebDAV für unterwegs**: im Einrichten auf **„WebDAV – auch unterwegs“** umschalten (UGOS: Dateidienste → WebDAV,
  Standard HTTPS-Port **5006**, HTTP 5005). Das selbst ausgestellte Zertifikat des NAS wird einmal mit Fingerabdruck
  angezeigt und bestätigt; ändert es sich später, warnt FluxPlayer deutlich, statt still weiter zu verbinden.
  Anmeldung per Digest oder Basic.
- **Durchsuchen & Abspielen**: Freigaben → Ordner (Papierkorb, @eaDir & Co. ausgeblendet, natürliche Sortierung
  „Folge 2“ vor „Folge 10“), **ganzer Ordner als Wiedergabeliste**, Spulen ohne Wartezeit (große Leseblöcke, das
  nächste Stück wird im Hintergrund geholt). **Untertitel** neben dem Video werden automatisch dazugeladen –
  „Film.de.srt“, „Film.German.forced.ass“, auch aus Unterordnern **Subs/** bzw. **Subs/<Folge>/** (Deutsch zuerst).
  **Weiterschauen** und Gesehen-Haken wie bei lokalen Dateien; am Handy auch Kapitel aus MKV/MP4 vom NAS.
  Bekommt das NAS per DHCP eine neue Adresse, findet FluxPlayer es über seine Server-Kennung wieder.
- **Alles andere geht auch mit NAS-Dateien (Windows)**: **„Zur Mediathek“** nimmt einen NAS-Ordner mit Vorschaubildern
  und Fortschritt in die Mediathek auf; **Umwandeln / verkleinern** und **Video verbessern** lesen direkt vom NAS
  (Ergebnis nach *Videos\FluxPlayer*, das NAS bleibt unangetastet); **Ausschnitt exportieren** und **„An Gerät
  senden“** (der PC reicht die Datei ans Handy weiter). Am Handy: **Ausschnitt speichern** und **„An Gerät senden“**
  vom NAS, Vorschaubilder im Heimnetz (über WebDAV nicht, um mobile Daten zu sparen).
- **Passwörter** bleiben auf dem Gerät: am PC mit dem Windows-Konto verschlüsselt (DPAPI), am Handy im
  Android-Schlüsselspeicher. Ohne Passwort-Änderung beim Bearbeiten bleibt das gespeicherte erhalten.
- Die Heimnetz-Server (DLNA) bleiben wie bisher; NAS und DLNA lassen sich nebeneinander nutzen.

**Neu in 3.3 – Kein verlorener Fortschritt: Umwandeln, Video verbessern und Ausschnitte überstehen Abstürze**

- **Umwandeln (Windows) mit Zwischenstand**: Jedes Video wird in Abschnitten zu 30 s gerechnet; fertige Abschnitte
  bleiben auf der Platte. Stürzt FluxPlayer (oder Windows) ab, fällt der Strom aus oder wird die App beendet, geht
  es beim nächsten Start **ab dem letzten fertigen Abschnitt** weiter – der Hinweis oben bietet **„Fortsetzen“**,
  die Umwandeln-Ansicht zeigt „Unterbrochen bei 47 % · Zwischenstand gespeichert“. Neu: **„Pausieren“** (auch über
  einen Neustart hinweg) und bei Fehlern **„Erneut versuchen“** ab dem gespeicherten Stand. Das Ergebnis ist
  **bildgenau** dasselbe wie ohne Unterbrechung (keine doppelten oder fehlenden Bilder, Ton synchron); die
  Warteschlange selbst überlebt den Absturz ebenfalls. Noch laufende FFmpeg-Reste eines Absturzes werden beendet.
- **Video verbessern (Windows) mit Zwischenstand**: fertig hochgerechnete und kodierte Abschnitte werden gespeichert
  (Arbeitsordner unter *%APPDATA%\FluxPlayer\enhance\jobs*). Nach Absturz/Beenden: „Fortsetzen“ im Hinweis oder im
  Verbessern-Fenster unter **„Unterbrochen – Zwischenstand gespeichert“** (mit Fortschritt, belegtem Platz,
  „Verwerfen“). **„Pausieren“** hält die Grafikkarte frei und macht später weiter. Bricht der Upscaler mitten drin
  ab (z. B. Treiber-Reset der Grafikkarte), versucht FluxPlayer es **von selbst bis zu 3×** ab dem letzten
  Abschnitt. Links (YouTube & Co.) werden nach dem Laden nicht noch einmal geladen; ein abgebrochener yt-dlp-Download
  wird fortgesetzt. Das Ergebnis entsteht erst als „….part“ und wird zum Schluss umbenannt – nie eine halbe Datei
  unter dem richtigen Namen. Wurde die Quelldatei inzwischen verändert, lehnt FluxPlayer das Fortsetzen ab.
- **Ausschnitt speichern absturzsicher (Windows + Android)**: Am PC schreibt FFmpeg zuerst in „Name.part.mp4“ und
  benennt erst am Ende um; am Handy bleibt die Datei bis zum Schluss „ausstehend“. Nach einem Absturz wird die halbe
  Datei beim nächsten Start gelöscht und **„Neu speichern“** angeboten (am Handy auf der Startseite bzw. – wenn das
  gleiche Video läuft – mit demselben Von/Bis im Ausschnitt-Dialog).
- Hinweise oben (z. B. „Fortsetzen“) liegen jetzt über offenen Fenstern und warten aufeinander, statt sich zu
  überschreiben.

**Neu in 3.2 – Heimnetz-Server (DLNA), Ausschnitt speichern am Handy, Videos umwandeln am PC**

- **Heimnetz-Server (Windows + Android)**: FluxPlayer findet Medienserver im Heimnetz automatisch – **Fritz!Box**
  (Heimnetz → Mediaserver einschalten), **NAS** (Synology, QNAP …), **Jellyfin**, **Plex**, **Emby**, **Kodi**,
  **MiniDLNA**, Windows-Medienstreaming (alles, was **DLNA/UPnP** spricht). Ordner durchblättern (mit Brotkrumen,
  Suche im Ordner – Umlaute egal –, Sortierung, Raster/Liste, Vorschaubilder vom Server), abspielen; der ganze
  Ordner wird zur Wiedergabeliste. Der Server bietet oft eine umgewandelte Fassung an – FluxPlayer nimmt immer das
  **Original** in höchster Auflösung. **Untertitel vom Server** werden mitgeladen, „Weiterschauen“ merkt sich die
  Stelle. Formate, die der eingebaute Player nicht kann (AVI, WMV …), laufen automatisch über FFmpeg bzw. den
  FFmpeg-Weg am Handy. Über VPN/Meshnet, wo die automatische Suche nicht hinkommt: **„Adresse eingeben“**
  (z. B. `192.168.178.1` oder `nas:8200` – übliche Ports und Pfade werden durchprobiert).
  Am PC: Startseite → **„Heimnetz-Server“**; am Handy: Tab **„Netzwerk“** → „Medienserver im Heimnetz“.
- **Ausschnitt speichern (Android)**: im Player Schnellmenü → **„Ausschnitt“**. Von/Bis mit „Hier“ (aktuelle Stelle),
  ±1 s, Anfang/Ende; eine gesetzte A-B-Schleife wird übernommen. Gespeichert wird **ohne Umwandeln** –
  Originalqualität, in Sekunden fertig – nach *Filme/FluxPlayer* (MP4 bzw. WebM), mit **„Nur Ton“** nach
  *Musik/FluxPlayer* (M4A, MP3 oder WebM, je nach Tonformat). Fortschritt, Abbrechen, danach „Teilen“. Der Anfang
  rückt auf das Schlüsselbild davor. Kann der Ton nicht übernommen werden (AC-3/DTS), nimmt FluxPlayer eine andere
  Tonspur (z. B. AAC) oder speichert ohne Ton – und sagt das vorher.
- **Umwandeln & verkleinern (Windows)**: Startseite → **„Umwandeln“**, oder in der Mediathek Rechtsklick →
  „Umwandeln / verkleinern“ bzw. „Ganzen Ordner umwandeln“, oder Videos einfach in die Ansicht ziehen. Vorgaben:
  **Kleiner (H.265)** – gleiche Auflösung, meist nur ein Drittel bis halb so groß; **MP4 für alle Geräte**
  (H.264 + AAC); **Handy & Messenger** (720p); **Zielgröße** (z. B. 25 MB für E-Mail/Discord – zwei Durchgänge für
  eine genaue Größe, die Auflösung sinkt bei Bedarf automatisch); **Nur Ton** (M4A). Qualität und höchste Auflösung
  wählbar, Speichern neben dem Original oder in einem Ordner. Nutzt die **Grafikkarte** (NVIDIA NVENC, Intel Quick
  Sync, AMD AMF), sonst die CPU – scheitert die Grafikkarte, geht es automatisch mit der CPU weiter. Die
  Warteschlange läuft weiter, während man etwas anschaut; danach „Fertig · 3 MB → 1 MB (−70 %)“, Abspielen,
  im Explorer zeigen. Zeilensprung-Videos (DVD/TV) werden dabei entflechtet. Braucht FFmpeg (wie der
  Kompatibilitätsmodus, einmalig ≈ 90 MB).

**Neu in 3.1.2 – Handy vom PC aus fernsteuern (PC → Handy) zuverlässiger und verständlicher**

- **Ganzer Bildschirm statt einer App**: Ab Android 14 bot die Aufnahme-Abfrage auch „Eine App“ an – dann sah der PC
  nur diese App bzw. ein schwarzes Bild, und Tippen ging daneben. FluxPlayer fragt jetzt fest nach dem **ganzen
  Bildschirm** und rechnet mit der echten Displaygröße (auch bei ausgeblendeter Navigationsleiste).
- **Steuerstatus sichtbar**: Ist die Bedienungshilfe „FluxPlayer Fernsteuerung“ am Handy aus oder von Android getrennt,
  bleibt die Sitzung trotzdem **mit Eingabekanal** offen; der PC zeigt oben „Steuerung wartet“ und eine Anleitung.
  Sobald die Bedienungshilfe eingeschaltet wird, meldet der PC „✓ Steuerung aktiv“ – **ohne Neustart der Sitzung**
  (vorher blieb sie still „nur Ansehen“). Am Handy unter „Geräte“: Status *aktiv ✓* / *eingeschaltet, aber nicht
  verbunden* / *aus*, mit Knopf zu den Bedienungshilfen und zu den App-Infos („Eingeschränkte Einstellungen zulassen“).
- **Anfrage kommt an oder es gibt sofort eine klare Meldung**: Android verlangt für **jede** Bildschirmaufnahme eine
  Bestätigung am Handy. Ist FluxPlayer dort nicht offen und darf keine Benachrichtigungen zeigen, sagt der PC das jetzt
  sofort (statt 60 s zu warten). Die Anfrage erscheint als eigene, auffällige Benachrichtigung „Fernsteuer-Anfragen“.
- **„Im Hintergrund erreichbar“** (Android, „Geräte“): hält FluxLink mit einer kleinen dauerhaften Benachrichtigung
  am Leben – sonst friert Android die geschlossene App ein und der PC sieht das Handy als offline.
- **Robuster**: der Eingabekanal am PC verbindet sich nach einem Abbruch selbst neu; der Handy-Encoder behält beim
  Rückfall auf einfachere Einstellungen das Wiederholen des letzten Bilds (kein schwarzes Bild bei ruhigem Bildschirm).
- **So geht's**: am Handy einmalig die Bedienungshilfe „FluxPlayer Fernsteuerung“ einschalten (bei selbst installierter
  APK vorher App-Infos → ⋮ → „Eingeschränkte Einstellungen zulassen“). Dann am PC beim Handy „Fernsteuern“ klicken,
  am Handy die Anfrage antippen → „Erlauben“ → im Android-Dialog „Starten“ (falls gefragt: „Ganzer Bildschirm“). Oder umgekehrt am Handy unter
  „Geräte“ den Bildschirm mit „Steuerung erlauben“ an den PC teilen.

**Neu in 3.1.1 – FluxLink über NordVPN Meshnet (auch unterwegs, ohne gemeinsames WLAN)**

- **Einrichten**: NordVPN mit eingeschaltetem **Meshnet** auf PC und Handy (gleiches Konto oder verknüpft). FluxPlayer
  erkennt das und zeigt die eigene **Meshnet-Adresse** (100.x.y.z) an – am PC im Netzwerk-Panel, am Handy unter
  „Geräte“. Diese Adresse (oder den Meshnet-Namen …**.nord**) auf dem anderen Gerät unter **„Per IP hinzufügen“**
  eingeben und einmal koppeln.
- **Danach automatisch**: Meshnet leitet keinen Broadcast weiter, deshalb fragt FluxLink gekoppelte Geräte jetzt
  zusätzlich **direkt** an (Windows und Android). Die Geräte erscheinen so auch nach einem Neustart wieder als
  „online · über Meshnet“. Jedes Gerät merkt sich bis zu vier Adressen (z. B. WLAN zu Hause und Meshnet unterwegs);
  ist dasselbe Gerät im WLAN und über Meshnet erreichbar, wird die schnellere WLAN-Adresse genommen.
- **Spiegeln, Senden, Fernsteuern über Meshnet**: Links, die das andere Gerät abholt, enthalten jetzt die eigene
  Meshnet-Adresse statt der WLAN-Adresse (vorher scheiterten Spiegeln und Senden lokaler Dateien über Meshnet).
- **Klarere Hinweise**: statt der roten VPN-Warnung eine Meshnet-Anleitung; scheitert eine Verbindung über Meshnet,
  nennt die Meldung die passende NordVPN-Einstellung („Fernzugriff“ für das andere Gerät erlauben) und am PC die
  Windows-Firewall. „Per IP hinzufügen“ nimmt auch Namen und eingefügte Links („http://100.64.1.2:47821/“).
- Funktioniert genauso mit **Tailscale** (gleicher Adressbereich 100.64.0.0/10).

**Neu in 3.1 – Mediathek, Lesezeichen, Ausschnitte speichern; Kapitel auf Android**

- **Windows – Mediathek** (links „Mediathek“): eigene Videoordner hinzufügen (auch ganze Serien-Ordner), Raster mit
  Vorschaubildern (auch AVI & Co. über FFmpeg) oder Liste, gruppiert nach Unterordnern („Videos › Serie › Staffel 1“),
  Suche (Umlaute egal: „aegypten“ findet „Ägypten“), Sortierung nach Name/neu/zuletzt gesehen/Größe/Länge, Filter
  „Ungesehen“, „Neu“-Marke, Fortschritt und Gesehen-Haken; Klick spielt den ganzen Ordner als Wiedergabeliste,
  Rechtsklick: von vorn, als gesehen markieren, im Ordner zeigen, Vorschaubild neu
- **Windows – Lesezeichen**: Taste **B** setzt eins (mit Vorschaubild, Name = Kapitel), gelbe Marken auf der
  Zeitleiste, Liste mit Umschalt + B (umbenennen, löschen, hinspringen), Strg + B / Strg + Umschalt + B springt zum
  nächsten/vorherigen; bleiben je Video gespeichert
- **Windows – Ausschnitt speichern** (Schnellmenü): Von/Bis mit „Jetzt“-Knöpfen (Vorgabe: A-B-Bereich bzw.
  aktuelles Kapitel) als **MP4** (bildgenau), **schnell ohne Neukodierung**, **GIF** (eigene Farbpalette) oder
  **nur Ton** (M4A, aktuelle Tonspur) – mit Fortschrittsbalken und Abbrechen (braucht FFmpeg, lädt sich auf Knopfdruck)
- **Windows – Wiedergabeliste**: per Ziehen umsortieren und als **M3U speichern**
- **Android – Kapitel**: eigener Leser für MKV/WebM und MP4/MOV (Nero- und QuickTime-Kapitel, auch Kapitel am
  Dateiende); Marken auf der Zeitleiste, aktuelles Kapitel in der Kopfzeile, Kapitel-Liste mit vor/zurück
- **Android – „Intro überspringen“ / „Abspann überspringen“ / „Nächstes Video“** bei passenden Kapiteln
  (Intro, Vorspann, Rückblick, Opening, Abspann, Credits …), auch bei ausgeblendeter Bedienung; abschaltbar
- **Android – Lesezeichen** je Video (Schnellmenü → Lesezeichen): setzen mit Vorschaubild, umbenennen, löschen,
  hinspringen; gelbe Marken auf der Zeitleiste; bleiben auch gespeichert, wenn „Spuren pro Video merken“ aus ist
- **Android – Rasteransicht** der Videos (Symbol oben, wird gemerkt) und Hinweis **„Fortgesetzt bei … · Von vorne“**
  statt stillem Weiterspielen

**Neu in 3.0 – neues Layout und die meistgewünschten Player-Funktionen**

Grundlage war eine Auswertung, was Nutzer an Video-Playern (VLC, MPV/MPC-HC, PotPlayer, Infuse, Plex, MX/Next
Player u. a.) für unverzichtbar halten bzw. vermissen – Diskussionen auf Reddit, in Foren und Vergleichsartikeln
([r/software: „Best video player for Windows“](https://www.reddit.com/r/software/comments/1i2h08a/best_video_player_for_windows/)
(über einen Reddit-Spiegel gelesen), [VLC-Forum](https://forum.videolan.org/viewtopic.php?p=545087),
[Beebom Windows](https://beebom.com/best-video-player-windows/), [Beebom Android](https://gadgets.beebom.com/guides/best-android-video-players),
[AlternativeTo](https://alternativeto.net/software/vlc-media-player/), [Plex-Forum](https://forums.plex.tv/t/1-25x-1-5x-2x-speed-video-playback/872219),
[Mozilla Connect](https://connect.mozilla.org/t5/ideas/picture-in-picture-play-speed-control/idi-p/51016),
[Laracasts](https://laracasts.com/discuss/channels/site-improvements/hold-to-speed-up-shortcut-for-video-playback-youtube-style),
[MediaDroid #250](https://github.com/Hawkynt/MediaDroid/issues/250), [Next Player](https://github.com/anilbeesetti/nextplayer),
[uosc](https://github.com/tomasklaen/uosc), [awesome-mpv](https://github.com/stax76/awesome-mpv)). Am häufigsten genannt: Weiterschauen mit Vorschaubildern,
Spuren/Untertitel pro Datei merken, Vorschau beim Spulen, Bild-für-Bild, Kapitel und „Intro überspringen“,
Untertitel-Verzögerung per Taste, Nachtmodus/Lautstärke angleichen, Mini-Player, Tastenkürzel-Übersicht und eine
aufgeräumte Oberfläche ohne verschachtelte Menüs.

- **Windows – neues Layout**: Startseite als Bibliothek („Weiterschauen“-Karten mit Vorschaubild, Fortschritt und
  Restzeit, Geräte im Netzwerk, „Zuletzt geöffnet“ mit „Fertig gesehen“-Haken, einzeln entfernbar);
  aufgeräumte Steuerleiste; **Rechtsklick-Schnellmenü als Kachelgruppen** (Wiedergabe, Ton & Untertitel, Bild,
  Fenster) mit Zurück-Navigation; **Einstellungen mit Kategorien und Suche** (Strg + , – Treffer springen direkt
  zur Option und blinken kurz); Tastenkürzel-Übersicht (? / F1)
- **Windows – neue Funktionen**: Vorschaubild über der Zeitleiste beim Zeigen/Ziehen; **Kapitel** (Marken auf der
  Zeitleiste, Liste, Strg + ←/→) mit Knopf **„Intro überspringen“ / „Abspann überspringen“**; Untertitel neben
  dem Video automatisch laden (Zeichensatz-Erkennung, z. B. Windows-1252-Umlaute) und **eingebettete Untertitel**
  per FFmpeg; **zweite Untertitelzeile** (z. B. Original + Deutsch); Verzögerung mit Y/X und „zum
  vorherigen/nächsten Satz ausrichten“; Tonspur wechseln (A); **Tonspur, Untertitel und Verzögerung pro Datei
  merken**; Gehe zu Zeit (Strg + G, auch „45%“, „+30“, „1h20m“); 0–9 springt zu 0–90 %; **Bild für Bild** (, / .);
  Maustaste halten = 2×; Mausrad = Lautstärke/Spulen/Zoom (wählbar); **Nachtmodus** (Dynamik-Kompressor) und
  **Lautstärke angleichen**; Schlaf-Timer mit Anzeige; **Mini-Player** (Strg + M) und **Immer im Vordergrund**
  (Strg + T); Zufallswiedergabe ohne Wiederholungen; Medientasten/Windows-Medienanzeige; Verlauf abschaltbar
- **Android – neues Layout**: Kopfzeile mit Titel und Zusatzzeile („4 von 12 · 1080p“), Senden, Bild-in-Bild und
  Schnellmenü; Mitte nur Wiedergabe-Knöpfe (in der Pause zusätzlich **„‹ Bild zurück“ / „Bild vor ›“**); unten
  Zeitleiste, links die Bild-Schalter (Sperre, Tempo, Frame-Generierung, Upscaler), rechts Untertitel, Tonspur,
  Liste, Ausrichtung; **Schnellmenü als Kachel-Raster** in Gruppen (Wiedergabe, Ton & Untertitel, Bild, Mehr) –
  aktive Optionen farbig mit aktuellem Wert
- **Android – neue Funktionen**: **Vorschaubild beim Spulen** (lokale Videos), **Weiterschauen**-Reihe in der
  Videoliste (Vorschaubild, Fortschritt, „Noch 45 Min.“; lange drücken = entfernen), **„Gesehen“-Markierung**,
  **Tonspur/Untertitel/Untertitel-Verzögerung pro Video merken**, **Bild für Bild**, **Nachtmodus** im Equalizer
  (Dynamik-Kompressor, ab Android 9); beides in den Einstellungen abschaltbar (Wiedergabe → Allgemein)

**Wiedergabe**
- Engine: AndroidX Media3 (ExoPlayer) + FFmpeg-Erweiterung (nextlib)
  - Container: MP4, MKV, WebM, MOV, AVI, TS/M2TS, FLV, MPEG-PS, OGG, WAV … sowie WMV/ASF/RMVB über den FFmpeg-Demuxer
  - Codecs: H.264, H.265/HEVC, VP8/VP9, AV1 (Hardware) und FFmpeg-Software-Decoder als Rückfall;
    Audio inkl. AC-3, E-AC-3, DTS, TrueHD, FLAC, Opus, Vorbis, MP3, AAC
  - Automatischer Rückfall: unbekannter Container → FFmpeg-Demuxer, Decoder-Fehler → FFmpeg-Decoder
- Hardware/Software-Decoder umschaltbar
- Audiospuren, Untertitelspuren, Videoqualität (HLS/DASH) wählbar
- Externe Untertitel laden (SRT, VTT, ASS/SSA, TTML), Untertitel-Verzögerung und -Größe
- Geschwindigkeit **0,05×–8×** (Windows bis 16×; logarithmischer Regler mit Feinschritten, beliebiger eigener
  Wert), langes Drücken = 2× (einstellbar); unter 0,1× wird der Ton automatisch stummgeschaltet (Untergrenze der
  Audio-Engine). Tempo beim nächsten Video behalten oder mit einem festen Start-Tempo öffnen
- A-B-Wiederholung, Wiederholen (Titel/Alle), Zufall, Sleep-Timer (auch „am Videoende“)
- Playlists (ganzer Ordner, M3U/PLS), Fortsetzen an der letzten Position, Verlauf
- Bild-in-Bild (auch automatisch), Hintergrundwiedergabe mit Medien-Benachrichtigung
- Schnappschuss (PNG in „Bilder/FluxPlayer“)
- Equalizer mit Presets + Lautstärke-Boost bis 300 % (Windows 400 %, Obergrenze einstellbar)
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
- Qualitätsstufen *Leistung / Ausgewogen / Qualität / Ultra* und **Eigene Einstellung** (Auflösung des
  Bewegungsfelds, Pyramidenstufen, Suchradius, bidirektional – frei kombinierbar)
- **Ziel-Bildrate** wählbar: System, Display-Maximum, 30/48/60/72/90/120/144 fps oder ein eigener Wert
  (10–240 fps, Windows bis 500) – das Display wird
  auf genau diese Rate oder ein Vielfaches umgeschaltet (spart Akku), sonst wird die Ausgabe getaktet
- **Ultra (Zeitlupe)**: Bewegungsfeld in halber Auflösung über 4 Pyramidenstufen, Kanten-Verfeinerung
  mit Farbvergleich, **bidirektionaler Fluss** (Vorwärts + Rückwärts) mit Verdeckungserkennung per
  Fixpunkt-Iteration – Objektkanten bleiben sauber statt auszufransen
- **Zeitlupen-Boost**: in Zeitlupe automatisch stärker rechnen (≤ 0,6× mind. „Qualität“, ≤ 0,3× „Ultra“);
  tempoabhängiges Timing, damit auch bei 0,05× (Bilder 0,8 s auseinander) flüssig interpoliert wird;
  die Berechnung wird auf mehrere Display-Refreshes verteilt, damit sie nicht ruckelt
- **Artefakt-Schutz** (2.5, Aus / Normal / Stark, Standard Normal): an unsicheren Stellen (schnelle Bewegung,
  Verdeckungen) zeigt das Zwischenbild das nächste Originalbild statt einer Überblendung – keine Doppelkonturen und
  Schlieren, dort minimal weniger flüssig; wirkt auch im Modus *Überblenden* (bewegte Kanten ohne Geisterbild).
  Gemessen (schnelles Objekt, 30 px/Bild): Mischpixel Überblenden 25 % → 0 %, Bewegung 18 % → 3 % (Stark 0,7 %);
  der rechnerische Abstand zur echten Mitte (PSNR) sinkt dabei um 1–2 dB
- **Kantenschutz und Notbremse** (2.6, Teil des Artefakt-Schutzes): an Objektkanten mischt das grobe Bewegungsfeld
  Objekt- und Hintergrundbewegung – daher die verschmierten Ränder („Halos“) um Figuren vor einem Schwenk. Dort probiert
  die Anzeige jetzt die Vektoren der Nachbarschaft aus und nimmt den, bei dem beide Originalbilder übereinstimmen; nur
  wo keiner passt (echte Verdeckung), kommt das nächste Originalbild. Scheitert die Bewegungsschätzung im großen Teil
  des Bilds (sehr schnelle Drehung, Bewegungsunschärfe, Wiederholmuster), wird das ganze Zwischenbild durch das Original
  ersetzt statt „Matsch“ zu zeigen. Gemessen: Tier vor Laub 26,7 → 27,2 dB ohne grobe Fehler, Figur vor Schwenk
  22,1 → 22,2 dB (Halos weg), schnelles Objekt 306 → 9 Mischpixel
- **Zeilensprung entfernen** (2.6, Standard an): Videos alter Camcorder, DV, DVD und 1080i bestehen aus zwei
  Halbbildern verschiedener Zeitpunkte – bei Bewegung entstehen Kammstreifen, die die Frame-Generierung zusätzlich
  verwirren. Eine GPU-Erkennung zählt bewegte Kämme (feststehende feine Muster wie kleine Schrift zählen nicht); wird
  Zeilensprung erkannt, berechnet ein bewegungsadaptiver Deinterlacer die Zeilen des zweiten Halbbilds dort neu, wo
  sie sich bewegen (kantengerichtet, ruhige Stellen behalten die volle Auflösung). Vollbild-Videos bleiben
  pixelgenau unverändert. Gemessen (PAL-Kameraschwenk mit Text und feinen Linien): 20,0 dB → 26,8 dB gegen die
  Vorlage. Windows mit FFmpeg trennt die Halbbilder noch besser über FFmpeg (siehe unten)
- **Weniger Geisterbilder** (2.12, beide Apps): wo die zwei verschobenen Bilder nur leicht uneins sind (Drehung, Zoom,
  Ränder), wird nicht mehr halb-halb gemischt – das ergab die typischen Doppelkonturen –, sondern das nähere
  verschobene Bild genommen; an unsicheren Stellen der Median aus vorwärts, rückwärts und nächstem Original. Logos,
  Senderkennungen, Spielanzeigen und Untertitel über bewegtem Hintergrund werden als stehend erkannt (geprüft auch an
  den Nachbarpixeln, damit feine bewegte Texturen nicht zufällig „stehen“). Fehlt das Bewegungsfeld kurz (z. B. direkt
  nach dem Umschalten des Upscalers), kommt das nächste Originalbild statt einer Überblendung. Gemessen (Testszenen,
  Artefakt-Schutz Normal): Drehung 23,6 % → 9,3 % Geisterpixel (25,7 → 27,9 dB), Verdeckung 24,8 % → 8,4 %
  (27,2 → 31,6 dB), schneller Schwenk unverändert; Mittel über sechs Szenen +1,1 dB. Die Zeilensprung-Erkennung
  braucht jetzt Belege aus mehreren Bildern – ein Schnitt oder feines Rauschen in schneller Bewegung schaltet das
  Trennen der Halbbilder nicht mehr für Sekunden ein (das machte bewegte Stellen in normalen Videos weicher)
- **Keine Flecken bei schnellen Bewegungen** (2.13, beide Apps): läuft eine Person schnell durchs Bild oder schwingt die
  Arme, wird hinter ihr Hintergrund frei, der im vorigen Bild verdeckt war. Für diese Pixel gibt es kein Gegenstück –
  die Suche lieferte dort zufällige Vektoren, und das Zwischenbild klebte Stücke von Körper, Kleidung oder Haaren als
  Fleck („Blob“) in den Hintergrund. Solche Vektoren werden jetzt erkannt (ihr Ziel ist schon von einem Nachbarn mit
  stimmiger Bewegung belegt) und durch die Bewegung des farblich passenden Nachbarn ersetzt (Teil des Artefakt-Schutzes).
  Zusätzlich sucht die Verfeinerung immer auch um „keine Bewegung“ (weniger Einrasten auf Muster wie Gitter oder Laub),
  und „Qualität“ sucht so weit wie „Ausgewogen“ – vorher war die Reichweite bei Full HD für schnelle Schwenks zu kurz.
  Gemessen (laufende Person vor Schwenk, Zwischenbild gegen die echte Mitte): 480×270 22,0 → 23,7 dB, mit
  Bewegungsunschärfe 25,0 → 28,1 dB; Full HD 26,0 → 26,4 dB; schneller Schwenk in Full HD bei „Qualität“ 20,5 → 26,6 dB
  (Geisterpixel 60 % → 6,5 %); die übrigen Testszenen gleich oder besser
- Statistik-Overlay (Quell-fps, Ausgabe-fps, Anteil generierter Bilder)

**Upscaler** (einmal pro Videobild, nicht pro Display-Refresh)
- Ein/Aus-Schalter („Upscale“ in der Player-Leiste: Tippen = an/aus, lang drücken = Einstellungen)
- **Automatisch** (Standard): misst die Rechenzeit jedes Modells auf dem Gerät und nimmt das beste,
  das ins Zeitbudget passt (Kantenadaptiv → KI S → KI M → KI VL; mit Frame-Generierung ≤ 60 % eines
  Display-Refreshs); bei Rucklern schaltet die Automatik selbst herunter. **Realfilm-Modell** (2.3): ist
  *RAVU-Lite AR* (oder RAVU-Lite r3 / FSRCNNX 8) aus dem Katalog geladen, nimmt die Automatik bei Filmen & Spielen
  dieses Modell statt Anime4K (wirkt auf echten Bildern am natürlichsten), bei Anime weiter Anime4K – die
  Inhaltserkennung entscheidet; Laden aus dem Katalog lässt die Automatik an. **KI auch bei Filmen & Spielen**
  (Standard an): schärfer, feine Naturtexturen (Kies, Laub) können leicht gemalt wirken; aus = KI nur bei
  Anime/Zeichentrick (**Inhalt**: „Automatisch erkennen“ prüft alle ~2 s ein 128×72-Vorschaubild – Anteil glatter
  Flächen ≥ 72 % und harte Linien ≥ 2 % = Anime –, oder fest „Film & Spiele“ / „Anime & Zeichentrick“);
  oder **selbst bestimmen**: Modell und Faktor frei wählen
- Modelle: *Bikubisch* (Catmull-Rom), *Kantenadaptiv* (glättet Treppen, FSR-artig) und
  **KI S / M / L / VL** sowie **KI M + Entrauschen** – neuronale Upscaler (Anime4K CNN x2 von bloc97, MIT-Lizenz, siehe
  `app/src/main/assets/upscalers/LICENSE-Anime4K.txt`), ausgeführt über einen eingebauten
  Interpreter für mpv-User-Shader (`render/MpvHook.kt`); Zwischenergebnisse in RGBA16F
- **Upscaler herunterladen** (Upscaler-Dialog → „Weitere Upscaler herunterladen…“ oder Einstellungen):
  Katalog mit 18 getesteten Modellen direkt von den Projektseiten (GitHub) –
  *Realfilm*: RAVU-Lite AR r4, RAVU-Lite r3 (schneller als KI S), RAVU-Zoom AR (beliebiger Faktor in einem Schritt),
  NNEDI3 32/64, FSRCNNX 8/16; *Anime*: Anime4K CNN UL, Entrauschen S/L/VL/UL, GAN 2× S/M;
  *nur für Pause/Schnappschuss*: GAN 3×/4×. Jeder Eintrag mit Rechenaufwand (gemessen, relativ zu KI S),
  Größe und Lizenz. Gemessen (2× gegen Original, harte Kanten): bikubisch 29,1 dB, RAVU-Lite AR 35,7 dB,
  FSRCNNX 16 35,5 dB, Anime4K CNN UL 40,8 dB
- **Von einer Webseite laden**: beliebige Adresse eines mpv-Shaders (.glsl/.hook) – GitHub-Seitenlinks
  (…/blob/…), Gists, GitLab und Codeberg werden automatisch in Datei-Links umgewandelt; oder im Browser einen
  Shader-Link „teilen“ → FluxPlayer. Jede Datei wird vor dem Speichern geprüft (HTML-Seiten, falsche Formate
  und Compute-Shader wie CuNNy/ArtCNN werden mit Begründung abgelehnt)
- **Eigene Upscaler vom Gerät laden**: mpv-User-Shader (.glsl/.hook) für MAIN oder LUMA. Der Interpreter
  unterstützt eingebettete Texturen (//!TEXTURE, z. B. RAVU-Gewichte), Pixelversatz (//!OFFSET, z. B. NNEDI3 –
  ohne Ausgleich 45,5 dB statt 52,9 dB) und Zielgrößen (OUTPUT); Netze mit exp() rechnen automatisch in FP32.
  3×/4×-Modelle bekommen bei großen Videos eine verkleinerte Eingabe, damit der Speicher reicht
- Faktor wählbar: Automatisch (bis Displayauflösung), 1,5×, 2×, 3×, 4× oder **eigener Faktor 1,1×–8×**
  (z. B. 1,7×; max. 2560 px Kantenlänge); Schärfe 0–100 % stufenlos;
  KI-Modelle rechnen je Durchgang 2×, ab 3× zweimal hintereinander
- Schärfung (2.1): kontrastadaptive Unscharfmaske im Raster der Quelle – wirkt bei jeder Skalierung, auch 1:1
  (vorher wirkte sie bei Videos in Bildschirmgröße gar nicht), an harten Kanten schwächer, ohne Säume;
  Kantenadaptiv glättet nur noch beim echten Vergrößern (ab 1,25×), bei 1:1 bleibt das Bild unverändert scharf.
  Frame-Generierung arbeitet direkt auf den hochgerechneten Bildern
  (Bewegungsschätzung auf unveränderter absoluter Auflösung, damit sie nicht teurer wird)
- Gemessen (2× gegen Original, PSNR): harte Kanten Bikubisch 29,2 dB → KI M 37,0 dB;
  feine Naturtexturen Bikubisch 53,3 dB, KI ~50 dB – KI ist ideal für Anime, Zeichentrick,
  Text und klare Konturen, Bikubisch/Kantenadaptiv für feinkörnige Realfilm-Texturen.
  **2.2 – KI-Netze sehen wieder ihre Nachbarpixel:** der Nachbarabstand (`_pt`) wurde nur gesetzt, wenn ein Shader
  auch die Größe (`_size`) nutzte – bei fast allen Faltungsschichten blieb er 0, jedes Netz (Anime4K, FSRCNNX …) sah
  nur den eigenen Pixel und lieferte praktisch das unbearbeitete Bild (Android und Windows; das Messwerkzeug unter
  `tools/shadertest` setzte beide Werte und war deshalb nicht betroffen).
  Spielszene mit Schrift/HUD (PSNR / Schärfe = Kantenenergie gegen Original, 1,0 = Original), Zoom 2×:
  ohne Upscaler 27,3 dB / 0,60 · 2.0 27,3 dB / 0,66 · 2.1 Kantenadaptiv 28,8 dB / 0,79 · **2.2 KI M 30,7 dB / 0,95** ·
  FSRCNNX 8 (Katalog) 30,9 dB / 1,03; 2× hochgerechnet: Kantenadaptiv 25,9 dB → KI M 26,6 dB; Anime 2×: 30,1 dB →
  **36,5 dB**. Echtes Foto (Landschaft, sehr feine Heide/Kies-Texturen) Zoom 2×: ohne 20,2 dB / 0,28 · 2.1 20,6 dB /
  0,40 · KI M 20,8 dB / 0,46 · RAVU-Lite AR 20,8 dB / 0,46 (wirkt am natürlichsten). 1:1 mit Schärfe 30 %: 1,18
  (2.0: 0,86 – damals weicher als ohne Upscaler)

**Zoom & Bild**
- Pinch-Zoom 25 %–1000 % um den Fingerpunkt, Verschieben mit einem oder zwei Fingern
- **Zoom-Ausschnitt hochrechnen** (Standard an): beim Hineinzoomen wird nur der sichtbare Teil
  (+12 % Rand, damit Verschieben keine Neuberechnung braucht) bis 8× auf Bildschirmschärfe hochgerechnet;
  der Ausschnitt wird früh nachgeführt (höchstens 8 % zu groß), damit er nahezu 1:1 auf dem Bildschirm liegt,
  und hat die Quelle schon genug Pixel (z. B. 4K-Video, Zoom 2×), wird das Original direkt 1:1 gezeigt –
  vorher wurde das ganze Bild hochgerechnet und der Ausschnitt nur bilinear vergrößert. Die KI bekommt nur
  den Ausschnitt (bei 4× Zoom ≈ 1/10 der Pixel), Frame-Generierung läuft weiter auf dem Ausschnitt.
  Gemessen (2× Zoom, Video in Bildschirmauflösung, PSNR gegen Original): Bikubisch +2,3 dB,
  Kantenadaptiv +3,1 dB; Foto mit KI VL +0,9 dB. Schnappschüsse im Zoom speichern genau den sichtbaren Bereich.
- **Downscaler** (Ressourcen sparen): Render-Auflösung 100 / 85 / 75 / 66 / 50 % oder eigener Wert (25–100 %) – Frame-Generierung und
  Upscaler rechnen auf weniger Pixeln, Android skaliert per Hardware hoch (Bedienelemente und Untertitel
  bleiben scharf). „Auf Anzeigegröße verkleinern“ (Standard an) verkleinert Videos, die größer sind als
  ihre Anzeige (Hochformat, Bild-in-Bild, 4K), vorab in 1,25er-Stufen – beim Hineinzoomen wird automatisch
  wieder die volle Auflösung genutzt
- Seitenverhältnis: Einpassen, Füllen, Strecken, Original 1:1, 16:9, 4:3, 21:9, 1.85:1, 2.35:1, 1:1 oder
  **eigenes** (Eingabe als „2,39:1“, „16:10“ oder „1,9“)

**Gesten** (Randzonen bleiben für Android-Gesten frei, einstellbar): Wischen horizontal = Spulen, links vertikal = Helligkeit, rechts vertikal = Lautstärke,
Doppeltippen links/rechts = ±10 s (Sprungweite einstellbar), Mitte = Pause, Bedienungssperre

**Eigene Werte & Darstellung** (2.0, beide Apps)
- **Jede Zahl ist frei einstellbar**: Neben den Vorgaben gibt es überall „✎ Eigener Wert…“ – z. B. Upscale-Faktor
  1,7×, Tempo 1,37×, 75 fps, Render-Auflösung 80 %, Zoom 137 %, Seitenverhältnis 2,39:1, Sprungweite 7 s,
  Untertitel-Verzögerung −350 ms. Eingabe mit Komma oder Punkt, Werte außerhalb der Grenzen werden auf die
  Grenze gesetzt, ungültige Eingaben mit Hinweis abgelehnt (gleiche Prüfung in Android und Windows, per Test
  abgeglichen). Eigene Werte erscheinen danach markiert neben den Vorgaben
- **Neue Einstellungen**: Tempo behalten / Start-Tempo, höchste Lautstärke, Ausblendzeit der Steuerleiste,
  Untertitel-Farbe, -Rand, -Hintergrund und -Position (mit Vorschau); Android zusätzlich Tempo beim langen
  Drücken, Sprung beim Doppeltippen, Abdunkelung hinter der Steuerleiste; Windows zusätzlich großer Sprung
  (Umschalt+Pfeil), Lautstärke-Schritt, Ton-Verzögerung, Untertitel-Schriftstärke, automatisch nächstes Video,
  Wiederholen (Titel/Alle), Schnappschuss als PNG/JPG mit Qualität
- **Darstellung**: Grund-Design *Dunkel*, *AMOLED-Schwarz*, *Mitternachtsblau*, *Graphit* oder *Hell*;
  10 Akzentfarben oder **jede eigene Farbe** (Farbwähler bzw. Farbcode – Text auf Knöpfen wird automatisch
  dunkel oder hell, damit er lesbar bleibt); Ecken-Rundung, Text- bzw. Bedienelement-Größe (70–160 %);
  Android zusätzlich Systemfarben (Material You, ab Android 12); Windows zusätzlich Schrift (Segoe UI,
  Bahnschrift, Verdana, Georgia, Monospace), Größe der Player-Leiste, Beschriftungen, Deckkraft und
  Unschärfe der Seitenleiste. Alles wirkt sofort; „Zurücksetzen“ stellt das Original wieder her
- **Neue Einstellungs-Struktur** (Android): Übersicht mit Kategorien (Darstellung, Frame-Generierung,
  Upscaler & Downscaler, Wiedergabe, Gesten & Steuerung, Untertitel, Netzwerk, Über) und Zusammenfassung der
  aktuellen Werte; Windows: Menü in Gruppen mit Symbolen, ⚙ Einstellungen direkt auf dem Startbildschirm

**FluxLink – Handy ↔ PC im lokalen Netz** (Protokoll: `docs/FluxLink.md`)
- Geräte finden sich automatisch (UDP-Broadcast im WLAN) oder per IP-Adresse
- Koppeln mit 6-stelligem Code (Sperre nach 5 Fehlversuchen); nur gekoppelte Geräte sehen etwas
- **Streamen**: PC-Ordner auf dem Handy abspielen (Tab „Geräte“) und Handy-Videos am PC (Netzwerk-Panel) –
  mit Spulen (HTTP-Range), ganzer Ordner als Playlist
- **An Gerät senden** in beide Richtungen: das Video läuft ab der aktuellen Stelle auf dem anderen Gerät weiter,
  lokale Dateien werden dafür kurz freigegeben; das sendende Gerät wird zur **Fernbedienung**
  (Pause, Springen, ±10 s, „Hier weiterschauen“)
- Empfang im Hintergrund (Android): Benachrichtigung „Video von …“ zum Antippen
- **Bildschirm live spiegeln** (beide Richtungen, auch an mehrere Geräte): Das **fertig gerenderte Bild** –
  mit Frame-Generierung, Upscaler und Zoom – wird live als H.264 (Hardware-Encoder; bis 1080p, 60 fps)
  mit Ton übertragen. Android zeichnet dafür jedes angezeigte Bild zusätzlich direkt in die Eingabefläche des
  Video-Encoders (gleicher GPU-Kontext) und greift den Ton nach der Tempo-Anpassung ab; Windows kodiert per
  WebCodecs. Für **flüssige Übertragung**: gleichmäßiger Sendetakt (bei 120/144 Hz jedes 2./3. Bild statt
  wechselnder Abstände), Schlüsselbilder nur alle 10 s bzw. auf Anfrage, Bitrate passt sich bei Stau automatisch
  an, Empfänger gleichen WLAN-Schwankungen mit einem selbstregelnden Puffer (50–250 ms) aus und zeigen jedes
  Bild zu seiner Zeit; Ton läuft über dieselbe Uhr (lippensynchron). Während der Spiegelung ist das
  WLAN-Energiesparen des Handys aus. Kommt ein Empfänger nicht hinterher, springt er zum nächsten Schlüsselbild
  und fordert sofort eines an. Start: Player → „An Gerät senden“ → „Live spiegeln“ – dort direkt wählbar:
  **„Nur Player-Bild“** oder **„Ganzer Bildschirm“** (dann mit „Steuerung erlauben“, standardmäßig an → Knopf
  „Spiegeln + Steuern“)
- **Ganzen Bildschirm teilen & Fernsteuern** (PC ↔ Handy, PC ↔ PC, Handy ↔ Handy): den kompletten Bildschirm –
  auch andere Programme/Apps, Desktop, Spiele – live zeigen (PC mit Ton) und auf Wunsch steuern lassen.
  *Fernsteuern* fragt vorher auf dem anderen Gerät nach; am PC lässt sich ein Gerät „künftig ohne Nachfrage“
  erlauben (Liste im Netzwerk-Panel), dann geht es z. B. vom Sofa aus direkt. Vom Handy aus: Touch als Maus (Modus *Direkt*: Tippen =
  Klick, Ziehen = Ziehen, lange drücken = Rechtsklick; Modus *Touchpad*: Zeiger relativ bewegen, Doppeltippen + Ziehen),
  zwei Finger = Mausrad, zwei Finger tippen = Rechtsklick, Knopf „⌨ Tastatur“ mit Sondertasten-Leiste (Esc, Tab,
  Strg, Alt, Win, Pfeile, F1–F12), externe Tastatur und Maus direkt. Vom PC aus: Maus, Mausrad und Tastatur wie am
  eigenen Rechner, bei Handys zusätzlich Zurück/Home/Apps. Android braucht zum Gesteuert-Werden einmalig die
  Bedienungshilfe „FluxPlayer Fernsteuerung“. „Steuerung erlauben“ ist beim Teilen standardmäßig an.
  Windows: Leiste oben am Bildschirm zeigt das Teilen an („Beenden“) – beim Start und bei jeder neuen Verbindung
  für 5 s (einstellbar, auch „Immer“ oder „Aus“; Maus darauf hält sie), danach zeigt FluxPlayer „● LIVE · gesteuert“; die
  Leiste wird nicht mit übertragen (Windows 10 2004+). **Zoom am steuernden Gerät**: zwei Finger auseinander/zusammen
  = Zoomen (bis 5×), ohne Loslassen verschieben; Zoom-Knopf in der Leiste setzt zurück. Die Leiste am Handy ist
  kompakt, verschwindet beim ersten Tippen aufs Bild bzw. nach 6 s („▴“ sofort), der Griff „▾“ holt sie zurück. Beim reinen Ansehen: zwei Finger
  zoomen, gezoomt mit einem Finger verschieben, Doppeltippen = 2× / zurück
- **Übertragungs-Einstellungen** (beide Apps, gleiche Werte): Profile *Geringe Latenz*, *Ausgewogen*, *Flüssig*,
  *Beste Qualität* und jeder Wert einzeln – Senden: Bildrate (15–120 fps), Auflösung (480p–4K/Original),
  Bitrate (automatisch oder 1–80 Mbit/s), automatische Anpassung, Schlüsselbild-Abstand (1–30 s), Codec,
  Encoder Echtzeit/Qualität, Ton; Empfangen: Puffer automatisch (Start/Min/Max) oder fest (0–1000 ms),
  verspätete Bilder überspringen oder alle zeigen, Ton-Versatz (±500 ms), Ton an/aus, Einpassen/Füllen.
  Windows: Menü → „Übertragung“ bzw. ⚙ in der Live-Ansicht (Senden-Werte wirken sofort); Android: Einstellungen
  → „Live-Spiegelung“ bzw. „Einstellungen“ in der Live-Ansicht
- **Stream-Info**: Knopf „Info“ in der Live-Ansicht (Windows auch Taste I) zeigt live empfangene/angezeigte fps,
  Datenrate, Puffer, Schlüsselbilder, übersprungene/verspätete/verworfene Bilder, Ton; beim Sender „ⓘ Info“
  im Senden-Dialog mit Encoder-fps, Ziel-/tatsächlicher Bitrate, Empfängern und Stau im Netz

**FluxPlayer für Windows** (`desktop/`, Electron + WebGL2)
- **Kompatibilitätsmodus** (2.4): AVI (Xvid/DivX), WMV/ASF, FLV, MPEG-TS/M2TS, MPEG-1/2, VOB, RMVB, 3GP, OGM, MXF
  und Ton wie AC3/E-AC3/DTS/WMA – FFmpeg wandelt beim Abspielen um: H.264 bleibt unverändert (nur neu verpackt),
  andere Video-Codecs werden mit dem Hardware-Encoder der Grafikkarte (NVIDIA/Intel/AMD/Windows Media Foundation,
  sonst x264) in H.264 umgerechnet, Ton in AAC. Das Ergebnis läuft als fragmentiertes MP4 über MediaSource – Dauer,
  Spulen (FFmpeg startet ab der Zielstelle neu), Frame-Generierung, Upscaler und Zoom funktionieren wie gewohnt.
  FFmpeg wird genutzt, wenn es installiert ist, sonst einmalig auf Nachfrage geladen (≈ 90 MB, BtbN-Builds, GPL)
- **NVIDIA RTX Video** (2.7, Upscaler-Einstellungen, nur mit NVIDIA-Karte): das Video wird direkt angezeigt statt über
  die eigene Pipeline, damit der NVIDIA-Treiber es mit seiner KI hochrechnet (RTX Video Super Resolution, ab RTX 20er-
  Serie; im Treiber unter NVIDIA App → System → Video einschalten, Qualität 1–4). Sehr gut bei Realfilm, aber ohne
  Frame-Generierung, FluxPlayer-Upscaler und Bildeinstellungen; Zoom und Seitenverhältnis gehen weiter. Ob der Treiber
  greift, zeigt er selbst als Status an – das lässt sich nur auf einem PC mit RTX-Karte prüfen. 2.9.1: Chromium schaltet die
  Hochskalierung nur für Videos ein, die als Overlay laufen; FluxPlayer entfernt dafür im RTX-Modus den Weichzeichner des
  Menüs (der hätte das Overlay verhindert) und meldet sich nicht mehr für Bild-Rückrufe an. Eine Prüfliste im Upscaler-
  Menü zeigt Treiberversion, ob das Video vergrößert wird (sonst bleibt der Status inaktiv), ob es im Bereich 360p–1440p
  liegt und ob der Codec in Hardware dekodiert wird (AV1 nicht auf RTX 20)
- **RTX Video bleibt an** (2.12): meldet der Grafikprozess die Karte beim Start einmal nicht (passiert kurz nach dem
  Hochfahren oder nach einem Treiber-Reset), gilt die zuletzt erkannte NVIDIA-Karte weiter und FluxPlayer prüft nach,
  statt RTX Video stillschweigend auszuschalten. Ein Klick auf den Chip „RTX Video“ (oder Taste U) öffnet jetzt das
  Upscaler-Menü, statt RTX Video abzuschalten – ausgeschaltet wird bewusst mit dem Schalter dort
- **Abstürze überstehen** (2.13, Windows): stürzt der Grafikprozess ab (Treiber-Reset, Speicher voll), holt FluxPlayer
  den Grafikkontext zurück und spielt an derselben Stelle weiter, statt ein weißes oder schwarzes Bild zu zeigen; ein
  hängendes Video wird neu geladen. Stürzt die Oberfläche ab, lädt das Fenster neu und setzt dasselbe Video an derselben
  Stelle fort (pausiert bleibt pausiert). Nach zwei Grafikabstürzen in kurzer Zeit pausiert RTX Video (Knopf „Wieder
  einschalten“ im Upscaler-Menü). Klappt die Wiederherstellung nicht, bietet die Fehlermeldung „FluxPlayer neu starten“ –
  danach geht es mit derselben Wiedergabeliste an derselben Stelle weiter
- **RTX Video mit Zoom** (2.13): beim Zoomen wurde das Video-Overlay selbst vergrößert – bei 400 % auf die 16-fache
  Fläche des Fensters, was den Grafikprozess mit RTX Video abstürzen ließ. Jetzt bleibt das Overlay höchstens
  fenstergroß und zeigt nur den sichtbaren Ausschnitt (CSS `object-view-box`), der Treiber rechnet weiter hoch
- **RTX Video + Frame-Generierung** (2.12, experimentell, Schalter im Upscaler- bzw. Frame-Gen-Menü): RTX Video wirkt
  nur auf echte Videos, nicht auf das Bild der Frame-Generierung. Darum erzeugt FluxPlayer die Zwischenbilder in
  Originalgröße, kodiert sie live als H.264 mit dem Hardware-Encoder der Grafikkarte (hohe Bitrate, z. B. ≈ 37 Mbit/s
  bei 1080p mit 120 Bildern/s) und spielt das Ergebnis über MediaSource als normales Video ab – das rechnet der
  NVIDIA-Treiber hoch. Kosten: etwa 0,1–0,2 s Verzögerung (der Ton wird um die gemessene Verzögerung nachgezogen) und
  ein kleiner Kodierverlust; Videos über 1440p werden dafür auf 1440p verkleinert. Getestet ist die Kette (Kodieren,
  Verpacken, Abspielen, Tonausgleich) unter Linux mit Software-Encoder; ob der Treiber dieses Video hochrechnet, lässt
  sich nur auf einem PC mit RTX-Karte sehen
- **Video verbessern** (2.7, Menü): KI-Hochrechnung vorab statt in Echtzeit – für Netze, die selbst eine RTX 2070 Super
  nicht live schafft. Real-ESRGAN x4plus (Realfilm & Spiele, stark), Real-ESRGAN AnimeVideo v3 (schnell) oder Real-CUGAN
  (Anime); Zielauflösung 1080p/1440p/4K. FFmpeg dekodiert (alte Kameras mit Deinterlacing, wahlweise alle Halbbilder
  = 50 Bilder/s) und liefert PNG-Blöcke, der Upscaler (ncnn + Vulkan, ≈ 45 MB, beim ersten Start geladen) rechnet Block
  für Block hoch, während FFmpeg den vorigen Block kodiert (Hardware-Encoder), nur wenige Blöcke liegen auf der Platte.
  Ergebnis: „Name (verbessert 1440p).mkv“ neben dem Original mit Originalton, Untertiteln und Kapiteln; Fortschritt,
  gemessene Geschwindigkeit und Restzeit, Abbrechen. Getestet wurde die ganze Kette mit einem Ersatzprogramm mit
  derselben Kommandozeile – die echten Real-ESRGAN/Real-CUGAN-Programme liefen in der Testumgebung nicht
- **Schon ansehen, während gerechnet wird** (2.8): fertige Abschnitte laufen sofort als Vorschau (MediaSource: Video
  Abschnitt für Abschnitt, Ton als durchgehende AAC-Spur), mit Frame-Generierung wie jedes Video. Ist das Netz
  schneller als das Video, läuft es ohne Pausen; sonst rechnet FluxPlayer aus der gemessenen Geschwindigkeit den
  nötigen Vorsprung aus („ohne Pausen ab in ca. 12 min“) und startet auf Wunsch automatisch, sobald er reicht. Früher
  ansehen geht auch – das Bild hält dann an der Grenze des Berechneten an, statt Bilder zu überspringen. Spulen im
  berechneten Teil; ist alles fertig, wechselt der Player an derselben Stelle auf die fertige Datei. Auf Wunsch beginnt
  die Berechnung an der aktuellen Wiedergabeposition („Ab aktueller Stelle“) statt am Anfang
- **Bilder pro Sekunde frei wählbar** (2.11): beim Vorberechnen von 1 Bild/s bis zur Bildrate des Videos (bei
  Halbbild-Videos bis zur doppelten = alle Halbbilder), mit Schieber, Zahlenfeld und Schnellwahl (wie das Video, Hälfte,
  Drittel, alle Halbbilder). Weniger Bilder = entsprechend schneller fertig; die Frame-Generierung ergänzt beim
  Abspielen die Zwischenbilder (unter etwa 10 Bildern/s wird schnelle Bewegung unsauber). Ersetzt den bisherigen
  Schalter 25/50 Bilder/s
- **Ausschnitt, maximale Qualität, echte Dauer** (2.10): nur einen Teil verbessern („Ausschnitt von – bis“ mit
  „jetzt“-Knöpfen und Schnellwahl 10 s/30 s/2 min/10 min, Name mit Zeitbereich). „Maximale Qualität“ rechnet jedes Bild
  8× (gedreht/gespiegelt, gemittelt; Real-CUGAN zusätzlich mit dem „Pro“-Modell) – weniger Artefakte, 8× langsamer, für
  kurze Ausschnitte. Die Dauer vor dem Start rechnet mit der auf dem eigenen PC gemessenen Geschwindigkeit je Modell
  (Vorgabe für x4plus nach einer Messung auf einer RTX 2070 Super: 0,6 Bilder/s bei 720×576); bei sehr langen Läufen
  nennt das Panel, was Zeit spart (Ausschnitt, 25 statt 50 Bilder/s, „Schnell“) – die Zielauflösung ändert kaum etwas
- **Video verbessern aus Links** (2.9): Link einfügen oder ein geöffnetes Internetvideo verwenden. Direkte Adressen
  (.mp4, .mkv, .webm, .m3u8-Streams, FluxLink) lädt FFmpeg unverändert, Webseiten wie YouTube lädt yt-dlp (bis 1080p,
  ≈ 17 MB, beim ersten Mal geladen, Unlicense; ein installiertes yt-dlp wird auch genutzt). Laden geht meist viel
  schneller als das Hochrechnen; danach läuft alles wie bei einer Datei – auch „Schon ansehen“. Ergebnis unter
  Videos\FluxPlayer mit dem Titel des Videos als Dateinamen. Lässt sich ein Link nicht abspielen, bietet der Player
  direkt „Mit Video verbessern laden“ an. Getestet mit lokalem Webserver (Datei, HLS) und einem Ersatz-yt-dlp mit
  derselben Kommandozeile – echte Videoseiten waren in der Testumgebung nicht erreichbar
- **ArtCNN** (2.7, Katalog, MIT): Anime-Netze in der passenden Fragment-Shader-Version (C4F8, C4F16, C4F16
  Entrauschen+Schärfen, C4F32). Gemessen (Anime, 2×): C4F32 45,1 dB, C4F16 43,7 dB gegen 42,5 dB (KI VL) und 43,6 dB
  (Anime4K UL); am echten Kamerafoto so natürlich wie RAVU. Am PC nimmt die Automatik geladene ArtCNN-Netze bei Anime
  über KI VL hinaus, wenn die Grafikkarte sie im Zeitbudget schafft
- **Deinterlacing über FFmpeg** (2.6): Zeilensprung wird beim Öffnen erkannt (Kennzeichnung der Datei, geprüft mit
  FFmpegs Bildanalyse *idet*; ungekennzeichnete Dateien wie alte AVIs nur bei eindeutigem Ergebnis). Solche Videos
  werden immer umgerechnet – auch H.264-MP4, das Chromium sonst direkt mit Kammstreifen abspielen würde: *bwdif*
  macht aus jedem Halbbild ein eigenes Vollbild (25i → 50 echte Bilder/s, 30i → 60), danach arbeitet die
  Frame-Generierung mit doppelt so vielen echten Bildern. Gemessen: 28,3 dB gegen die Vorlage (Kammbild 20,0 dB)
- Videos und hochgerechnete Bilder bis 4K (3840 px; vorher wurde intern auf 1920 bzw. 2560 px begrenzt –
  1440p-/4K-Aufnahmen verloren dadurch Details, besonders im Zoom)
- Frame-Generierung (Überblenden, Bewegung, Bewegung Pro, Qualitätsstufen, Zeitlupen-Boost, Ziel-fps),
  Upscaler (Bikubisch, Kantenadaptiv, Anime4K KI S–VL, Automatik, Zoom-Ausschnitt, Downscaler),
  Upscaler-Katalog und eigene mpv-Shader – **gleiche Shader wie Android** (exportiert von
  `DesktopExportTest`; der JS-Interpreter erzeugt nachweislich zeichengleiche Programme)
- Ton wird um die Bildpuffer-Zeit verzögert (lippensynchron mit Frame-Generierung)
- Mausrad-Zoom an der Mausposition, Ziehen, Seitenverhältnisse, Bildeinstellungen, Schnappschuss
- Lokale Dateien, Ordner-Playlists, Internet-Adressen inkl. HLS (hls.js), Untertitel (.srt/.vtt),
  Fortsetzen, Tastaturkürzel, Ziehen & Ablegen
- Gemessen im Test (Chromium/WebGL2): Zwischenbild bei einer Kamerafahrt 32,1 dB (Bewegung) bzw. 33,9 dB
  (Bewegung Pro) gegen 18,5 dB beim Überblenden

## Installation

**Windows**: `FluxPlayer-<Version>-win-x64.zip` entpacken und `FluxPlayer.exe` starten (keine Installation).
SmartScreen: „Weitere Informationen → Trotzdem ausführen“ (nicht signiert). Beim ersten Start in der
Windows-Firewall **„Private Netzwerke“ erlauben**, sonst findet das Handy den PC nicht. Benötigt Windows 10/11 64 Bit
und eine Grafikkarte mit WebGL2 (praktisch alle seit 2012).

**Android**:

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

Windows-Version (baut auch unter Linux/macOS – ohne Wine):

```bash
cd FluxPlayer/desktop
npm install                      # hls.js, resedit (nur zum Bauen)
npm test                         # Netzwerk, Shader-Gleichheit mit Kotlin, GPU-Renderer (Playwright)
npm run package:win              # -> dist/FluxPlayer-<Version>-win-x64.zip
```

`./gradlew testDebugUnitTest` aktualisiert vorher die exportierten Shader (`desktop/src/generated`).
Der Workflow `.github/workflows/fluxplayer-windows.yml` baut das ZIP (Artefakt „FluxPlayer-windows“).
Ende-zu-Ende-Tests der App: `FLUX_ELECTRON=<electron> xvfb-run node --test test/e2e.test.js test/mirror.e2e.test.js`
(der zweite startet zwei Instanzen und spiegelt live von einer zur anderen).

## Grenzen

- DRM-geschützte Streams (Netflix, Disney+ …) und Seiten wie YouTube, die keine direkten Videolinks
  ausliefern, werden nicht unterstützt.
- Frame-Generierung kostet GPU-Leistung und Akku; bei schwachen Geräten „Leistung“ oder „Überblenden“ wählen.
- Windows: direkt wie Chromium (H.264, VP9, AV1, HEVC mit Hardware); alles andere über den Kompatibilitätsmodus
  mit FFmpeg (wird bei Bedarf geladen, ca. 90 MB). Langsamste Geschwindigkeit 1/16 (0,06×) statt 0,05×. Qualitätswahl nur bei HLS-Streams.
- Android, VLC-Engine: einfache Bedienung (Spulen, Tonspur, Untertitel, Tempo, Weiterschauen) – **ohne**
  Frame-Generierung, Upscaler, Zoom, Gesten, Kapitel und Bild-in-Bild. Sie macht die APK rund 45 MB größer
  (Download ab 3.5 ca. 67 MB statt 46 MB – die übrigen Bibliotheken liegen jetzt komprimiert darin); installiert
  belegt sie auf einem 64-Bit-Handy rund 55 MB. Nur für ARM-Geräte (Handys/Tablets), nicht für x86-Emulatoren.
  libVLC steht unter der LGPL 2.1 (Quelltext: code.videolan.org/videolan/vlc-android).
- Android: Kapitel nur aus MKV/WebM und MP4/MOV (nicht aus Streams); Vorschaubild
  beim Spulen nur für Dateien auf dem Gerät (nicht für Streams).
- FluxLink braucht beide Geräte im selben Netz – oder im selben **NordVPN Meshnet**/Tailscale-Netz (dann einmal per
  Meshnet-Adresse hinzufügen); Gast-WLANs mit „Client-Isolation“ blockieren die Verbindung. Über Meshnet läuft
  alles verschlüsselt durch den Tunnel – Spiegeln braucht unterwegs genug Upload (unter „Übertragung“ ggf. Auflösung/Bitrate senken).
- Erreicht das Handy den PC nicht (Koppeln vom Handy scheitert, Live-Bild „nicht erreichbar“), blockiert fast immer
  die **Windows-Firewall** (WLAN als „Öffentliches Netzwerk“ eingestuft) oder ein **VPN**. Der PC zeigt das im
  Netzwerk-Panel an: „Windows-Firewall freigeben“ setzt die Regel (eine Windows-Abfrage). Bei **NordVPN** u. ä.
  „Unsichtbar im LAN“ ausschalten bzw. „LAN-Erkennung“ erlauben oder FluxPlayer im Split-Tunneling ausnehmen;
  alternativ NordVPN Meshnet nutzen (siehe „Neu in 3.1.1“). Vor dem Spiegeln/Senden prüft FluxPlayer
  die Erreichbarkeit in beide Richtungen; Koppeln von einer Seite koppelt beide Seiten.
- Fernsteuerung Windows: Eingaben erreichen keine Fenster, die als Administrator laufen (UAC-Abfragen, manche
  Spiele/Tools), Strg+Alt+Entf geht grundsätzlich nicht; geteilt wird der Hauptbildschirm. Android: ohne die
  Bedienungshilfe nur Ansehen (der PC zeigt dann „Steuerung wartet“); jede Bildschirmaufnahme muss am Handy
  bestätigt werden (Android-Vorgabe, kein „künftig ohne Nachfrage“ möglich); Gesten werden beim Loslassen ausgeführt (Ziehen ohne Live-Vorschau); vom Handy
  geteilt wird ohne Ton. Bei Android 13+ muss für die Bedienungshilfe ggf. in den App-Infos (⋮) „Eingeschränkte
  Einstellungen zulassen“ gewählt werden (bei Installation außerhalb des Play Store).
- Weiterschauen abgleichen: nur mit gekoppelten Geräten, die gerade erreichbar sind (FluxPlayer läuft dort; am Handy
  ggf. „Im Hintergrund erreichbar“). Dasselbe Video wird am Dateinamen erkannt – umbenannte Dateien zählen als
  verschiedene Videos. Ein Video nur vom anderen Gerät lässt sich nur abspielen, wenn es dort freigegeben ist
  (PC: freigegebene Ordner, Handy: „Videos dieses Handys freigeben“) oder eine Web-/Heimnetz-Adresse hat; NAS-Videos
  des anderen Geräts werden nur abgeglichen, wenn hier dieselbe Datei im Verlauf ist. Positionen, die am PC vor 3.5
  gespeichert wurden, haben keinen Zeitpunkt und werden erst nach erneutem Abspielen abgeglichen.
- Widget „Weiterschauen“: Vorschaubilder nur für Videos auf dem Handy (ab Android 10); Videos vom PC/Netz zeigen
  nur Titel und Fortschritt.
- Gemeinsam schauen: Der Gastgeber muss für die anderen erreichbar sein – gleiches WLAN (ohne Client-Isolation) oder
  dasselbe NordVPN-Meshnet/Tailnet; am PC ggf. die Windows-Firewall freigeben (Netzwerk-Panel). Über das Internet
  ohne Meshnet/Tailscale geht es nicht (kein fremder Server). Der Gastgeber lädt das Video für alle hoch – unterwegs
  über Meshnet braucht er genug Upload pro Gast. Der Gleichlauf liegt im Heimnetz typischerweise unter 0,1–0,3 s;
  beim PC-Kompatibilitätsmodus (FFmpeg) und bei langsamen Netzen springen Gäste häufiger nach. Nicht teilbar: Videos,
  die selbst von einem anderen Gerät kommen (FluxLink-Freigaben, „An Gerät senden“), DLNA-Server, Live-Streams mit
  Kopfzeilen (Referer/Cookies) und DRM. Untertitel aus dem Video selbst sieht jeder ohnehin; zusätzlich geladene
  Untertitel-Dateien nur als SRT/VTT/ASS. Getestet mit zwei Instanzen auf einem Rechner und Handy-Code gegen PC-Code
  im Testsystem – noch nicht zwischen echten getrennten Geräten.
- Google Drive: Anmeldung nur mit eigener App-Kennung (siehe oben); im Testmodus der Kennung alle 7 Tage neu
  anmelden. Videos im Papierkorb erscheinen nicht; Dateien, deren Besitzer das Herunterladen gesperrt hat, spielen in
  der Regel nicht. Viel abgerufene öffentliche Dateien sperrt Google zeitweise („Download-Kontingent erschöpft“) –
  dann später erneut versuchen.
- Heimnetz-Server: nur Medienserver mit DLNA/UPnP (ContentDirectory); Server mit Kennwort-Schutz, Live-TV-Kanäle
  und Wiedergabe *auf* einem Fernseher („Abspielen auf …“, DLNA-Renderer) werden nicht unterstützt. Die automatische
  Suche braucht Multicast im selben Netz (Gast-WLAN/VPN blockieren es) – dann „Adresse eingeben“.
- NAS: SMB nur mit Benutzer/Passwort (NTLMv2) oder als Gast – keine Kerberos-/Domänenanmeldung, kein SMB1 (bei
  sehr alten Geräten in den Einstellungen SMB2/3 einschalten). Nur Lesen: auf dem NAS wird nichts geändert oder
  gelöscht. Die automatische Suche braucht dasselbe Netz (Gast-WLAN/VPN blockieren sie) – dann „NAS hinzufügen“ und
  Adresse eingeben. WebDAV von unterwegs braucht eine Portweiterleitung, den UGREEN-Fernzugriff mit eigener Adresse
  oder ein VPN; ohne HTTPS geht das Passwort unverschlüsselt durchs Internet. Am Handy keine Vorschaubilder über WebDAV.
- Ausschnitt speichern am Handy: ohne Umwandeln nur aus MP4/MOV, MKV/WebM, TS, MP3, AAC u. ä. mit H.264, H.265,
  MPEG-4, VP8/VP9 (AV1 ab Android 14); AVI/WMV/FLV, MPEG-2-Video und Streams (HLS/DASH/Live) gehen nicht – dafür
  am PC „Clip exportieren“. Untertitel und Kapitel werden nicht übernommen.
- Umwandeln am PC: übernimmt Bild, alle Tonspuren und Kapitel, aber keine Untertitelspuren; HDR-Videos bleiben bei
  H.265 in 10 Bit, werden aber nicht nach SDR umgerechnet.
- Heruntergeladene Upscaler: Compute-Shader (CuNNy, ArtCNN) und mpv-Shader mit //!PARAM, //!STORAGE oder
  1D/3D-Texturen laufen nicht. Die Katalog-Dateien kommen von den jeweiligen Projekten (eigene Lizenzen:
  MIT, LGPL-3.0, GPL-3.0) und werden nicht mit der App ausgeliefert.
