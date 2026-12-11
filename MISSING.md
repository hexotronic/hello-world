# MISSING.md – Was FlowPilot noch fehlt

Stand: 2026-12-11, nach dem Paket „Location“ (App-Version 0.17.1). Grundlage: [RESEARCH.md](RESEARCH.md), [docs/VIDEO_ANALYSIS.md](docs/VIDEO_ANALYSIS.md) (Videos V1–V11).
Aufwand: **klein** = bis ½ Tag · **mittel** = 1–3 Tage · **groß** = mehr als 3 Tage oder mit unsicherem Ausgang.

---

## 1. Fehlende Funktionen im Vergleich zu Automate

### Blöcke (laut Block-Picker in V3–V5: 419 Blöcke in 16 Kategorien)
FlowPilot hat **180 Blöcke**: die 10 Basisblöcke (Flow beginning, Fork, Fiber stop, Fiber stopped?, Failure catch, Log append, Variable set, Expression true?, For each, Delay), aus Paket 1 Subroutine, Go to, Label, Flow start, Flow stop, Android version?, Array add/remove/set, Destructuring assign, Dictionary put/remove, alle 5 Atomic-Blöcke, Variables give, Variables take? und aus Paket 2 Time await, Time window?, Time pick?, Date pick?, Duration pick?, Time zone get, Dialog message, Dialog confirm?, Dialog input?, Dialog choice?, Dialog number?, Toast show, Notification show, Notification cancel, Clipboard get, Clipboard set, Flow pick?, Flow beginning pick? und aus Paket 3 Call incoming, Call outgoing, Call state, Call number, Dial number, Call end, Call answer, USSD request, Mobile operator, Roaming, Subscription pick, Subscription default get, SMS send, SMS received, SMS sent, Compose SMS, Compose e-mail und aus Paket 4 Account pick?, Content pick?, Content changed, Content read, Content write, Content query, Content view, File delete, File copy, File move, File exists?, File list, File make directory, File read text, File write, File pick?, Storage space?, die 6 Google-Drive-Blöcke (upload, download, list, delete, file exists?, make directory), System setting get/set, Ringer mode?/set, Screen brightness?/set, Screen off timeout?/set und aus Paket 5 alle 15 Sensor-Blöcke und aus Paket 6 alle 14 Bluetooth-Blöcke (Bluetooth enabled?, set state, device connected?/connect/disconnect/pair/unpair/pick?/scan, GATT read, tethering enabled?/set state, device active set, SCO set state) und aus 0.11.0 Shell command und Shell command privileged und aus 0.14.0 die Systemschalter Wi-Fi enabled?/set state, Airplane mode enabled?/set state, Mobile data enabled?/set state, NFC enabled?/set state, Power save mode enabled?/set state, Night mode enabled?/set state und aus 0.15.0 Battery charging?, Battery level?, Battery properties, Power source plugged?, Device interactive?, Device doze mode active?/set state, Device keep awake, Device reboot, Device restart, Device shutdown, Display power mode? und aus 0.16.0 App start, App decision?, Service start, Broadcast send, Broadcast decision?, Broadcast receive, Resolve activity?/receiver?/service?, Preferred activity?, App installed?, App in foreground?, App kill, App kill background, App list, App pick?, App usage, App clear cache, AppOp mode?, AppOp mode set und aus 0.17.0 Location get, Location at?, Location mock, Location pick?, Location provider enabled?, Location provider set state, Location show, Geocoding?, Geocoding reverse?, Weather?.

| Kategorie (Automate-Anzahl) | Fehlt in FlowPilot | Aufwand |
|---|---|---|
| Flow (13) | – (vollständig) | – |
| General (10) | – (vollständig) | – |
| Concurrency (7) | – (vollständig) | – |
| Date & time (8) | Alarm?, Alarm add, Timer add (Wecker-App). Korrektur: Einen Block „Time zone set“ gibt es in Automate nicht (Block-Index, RESEARCH §22); die frühere Angabe hier war falsch | klein |
| Interface (66) | (Night mode enabled?/set state ✔ 0.14.0) u. a. **Assist request**, Notification posted?, Notification action, Dialog web, Interact, Inspect layout, Overlay-Blöcke, Media-Blöcke | groß |
| Telephony (25) | Ringer silence (braucht Telefon-App-Rolle), Call screening + response (Rolle „Anruf-Screening“), DTMF tone play/stop, Mobile service state, Subscription default set / set state, Mobile network preferred (+ set), Cell signal strength, Cell tower near/pick | mittel |
| Messaging (12) | **E-mail send** (SMTP, braucht Zugangsdaten-Speicher), MMS send, Compose MMS; Gmail send/unread und Cloud message entfallen (keine Play Services) | mittel |
| Sensor (15) | – (vollständig; Physical activity und User asleep? als eigene Schätzung, E24) | – |
| Connectivity (51) | u. a. Wi-Fi network connect/connected?/scan/pick, Wi-Fi hotspot, Wi-Fi signal strength, HTTP request, NFC tag scanned/write, Mobile data network type, USB/Ethernet tethering, Data usage. Da: Bluetooth (alle), Wi-Fi enabled?/set state, Airplane mode, Mobile data, NFC enabled?/set state (0.14.0) | groß |
| Content (30) | u. a. Content shared, Calendar-Blöcke, Contact-Blöcke, Media-Store-Blöcke | groß |
| File & storage (36) | u. a. File monitor, Zip/Unzip, die übrigen 2 Google-Drive-Blöcke, OneDrive (6), FTP (5) | groß |
| Settings (24) | u. a. Do not disturb, Auto rotate, Locale, Wallpaper | mittel |
| Apps (43) | Da: 22 von 43 (0.11.0/0.16.0). Fehlt: Shell command superuser (Root), ADB protocol set / ADB shell command (eigene ADB-Verbindung), App start voice, App notifications (6 Blöcke: enabled?/set state/priority/visibility), App shortcut install/start/update, Plug-in action/decision?/event (Tasker/Locale), Google Assistant action, Log await (logcat), Profile quiet mode enabled?/request | mittel |
| Battery & power (17) | Display power mode set (braucht versteckte System-APIs), CPU speed get/set (sysfs, meist nur mit Root). Da: 14 von 17 (0.14.0/0.15.0) | klein |
| Camera & sound (52) | (Bluetooth device active set und Bluetooth SCO set state sind da) u. a. Sound play, Speak, Vibrate, Audio volume set, Flashlight set state, Take picture | groß |
| Location (10) | Da: alle 10 (0.17.0). Fehlt nichts; Unterschiede siehe §2 | – |

### App-Funktionen
| Funktion (Quelle) | Aufwand |
|---|---|
| **10 Funktionen der Ausdruckssprache** (Automate: 103, FlowPilot: 93): colorRecode, declination, fileUri, mimeType, phoneq, phoneFormat, storage, undead, xmlDecode, xmlEncode. Sie brauchen Android-Dienste oder Zusatzdaten (RESEARCH §13.2). `runtime` kennt erst `fiberUri` und `flowUri` | mittel |
| ~~Teilen/Export/Import von Flows~~ ✔ 0.12.0. Offen: Automate-`.flo` importieren (Format unbekannt, vermutlich nie), Einstellungen im Backup, automatisches tägliches Backup | mittel |
| **„Preset“ bei Device orientation?** (V11): Die Auswahlwerte sind unbekannt (§5) | klein |
| ~~Scroll-Position und Zoom pro Flow speichern~~ ✔ 0.13.0. Offen: Suche in der Flow-Liste (Automate-Alpha 1.44.0) | klein |
| Bearbeiten-FAB mit zwei Mini-FABs (Eigenschaften / Flowchart, V1). FlowPilot öffnet direkt den Flowchart | klein |
| Feld **Notification channel** in den Flow-Eigenschaften (V7) und Benachrichtigungskanäle pro Block | mittel |
| **Install home screen shortcut** bei Flow beginning (V7) | mittel |
| Hilfe-Seite pro Block: ✔ 0.13.0 mit Kategorie, Art, Hinweis, Ausgängen, Berechtigungen, Ein- und Ausgaben. Offen: Links zwischen Hilfe-Seiten und Beispiele wie in V5 | klein |
| Einstellungen aus V2: Theme (bewusst immer dunkel), Clear defaults, MMS-Limits (Anruf- und SMS-Limit sind da), Workarounds, Logfile-Größenwarnung, Stack size (First day of week, Always edit flowchart, Lock by default ✔ 0.13.0, Backup ✔ 0.12.0, Privileged service ✔ 0.11.0) | mittel |
| **Notification show**: Icons, großes Bild, Person, eigenes Layout (XML), Aktions-Knöpfe, Antwort per Eingabe (Quick reply), Live-Update. FlowPilot hat Titel, Text, Farbe, Kanal, Sichtbarkeit, Gruppe, Kategorie, Zeit, Fortschritt, Ongoing, Cancellable | mittel |
| **Call number**: Argument „Flags“ (Werte nicht dokumentiert). **Compose e-mail**: Attachments (jetzt möglich, da es Datei-Blöcke gibt). **SMS send**: „Hidden“ (in Automate veraltet) | klein |
| **Dialog input?**: 12 von Automates Eingabetypen; Automate kennt mehr Feinheiten (z. B. Passwort sichtbar machen) | klein |
| **Benachrichtigungskanäle** pro Block: Das Feld „Notification channel“ wird übernommen, FlowPilot legt aber nur den Kanal „flow“ an. Eine Kanal-Verwaltung fehlt | mittel |
| Navigationsmenü (Community, Hilfe). Community wird bewusst nicht nachgebaut | – |

## 2. Halb fertige Teile
| Teil | Stand | Risiko |
|---|---|---|
| **Foreground Service / Neustart** | Code steht, Unit-Tests für Engine und Daten grün. **Nie auf einem Gerät gelaufen** (keine Emulator-Beschleunigung in dieser Umgebung). | hoch – Boot, Alarme, Doze und Prozess-Ende müssen auf deinem Gerät getestet werden |
| Fortsetzen nach Prozess-Ende | Logik nach Boot-Zähler (E13). Automate unterscheidet Prozess-Ende und Neustart nicht, FlowPilot schon (RESEARCH §12.6). Eine Fiber setzt **am Anfang ihres Blocks** fort. Ein *Delay* wartet dann die volle Zeit noch einmal, weil die Restzeit nicht gespeichert wird (Aufwand klein). | klein |
| Service-Start aus dem Hintergrund | Wenn ein Flow im Hintergrund startet, kann Android den Start des Dienstes verweigern. Dann läuft die Engine ohne Benachrichtigung weiter, bis Android den Prozess beendet. | mittel |
| Debugger | Schritt-Modus und Haltepunkte funktionieren (Tests). Haltepunkte werden **nicht gespeichert**. Die Laufzeitansicht zeigt die gespeicherte Flow-Version: Wer während des Laufs editiert, sieht die neue Version, ausgeführt wird die alte. | klein |
| Variableninspektor | Nur lesend, Werte einzeilig gekürzt (3 Zeilen). Kein Bearbeiten von Variablen | klein |
| Log | In Room, 1000 Zeilen pro Flow, gesammelt alle 250 ms. Bei einem Absturz können die letzten 250 ms fehlen. Log-Level gilt sofort, alte Zeilen bleiben | klein |
| Fortsetzen-Meldung | Nach einem Prozess-Ende schreibt FlowPilot „Resumed after app restart“, sinngemäß wie Automate (RESEARCH §12.7) | – |
| Paralleler Start | Weigerung mit Meldung „Already running from block N; parallel launches are disabled for this block“, sinngemäß wie Automate (RESEARCH §12.6). Fork ist nicht betroffen | – |
| Exakte Alarme | *Delay* reicht „Exact“ und „Wake up“ an den `AlarmTimer` weiter. Exakt wird nur gewartet, wenn die Erlaubnis da ist, sonst ungenau, ohne Hinweis im Log | klein |
| Editor-Gesten | Nach V8 und V9 umgesetzt (Block ziehen, Kontextleiste, Löschen durch Ablegen oben, Auto-Scroll, beschriftete Anschlüsse). Verbinden durch Gedrückthalten mit Einrasten und Vibration (0.8.1, deine Vorgabe; ob Automate ebenfalls Gedrückthalten verlangt, zeigen die Videos nicht). Die Vibration hängt vom Gerät ab und ist auf älteren Android-Versionen schwächer oder fehlt. „Langes Drücken → Blockmenü“ ist weiter ⚠ eigene Annahme. 0.9.1 behebt die falsch liegende Berührungsfläche der Anschlüsse; die Touch-Folge ist jetzt in Robolectric getestet (`ConnectGestureTest`), das Gestengefühl auf dem Gerät noch ungeprüft | klein |
| Atomics | Gespeichert in Room, verfallen bei Änderung des Flows (RESEARCH §13). Läuft beim Speichern noch eine **alte Version**, liest und schreibt sie weiter unter dem alten Stempel; deren Werte verfallen erst beim nächsten Zugriff der neuen Version. Der erste Zugriff pro Flow liest blockierend aus der Datenbank (wenige ms) | klein |
| Variables give/take, Flow start „Stop with parent“ | Warteschlangen und Verknüpfungen leben nur im Speicher. Nach einem Prozess-Ende sind wartende Werte weg und Kind-Flows laufen ohne Elternbindung weiter | mittel |
| Interface-Einstellungen und Startpunkte (0.13.0) | „Always edit flowchart“ und „Lock flowchart by default“ sind aus den Namen gedeutet ⚠ (RESEARCH §21.3). „Hidden“ als Ausdruck wird nicht ausgewertet, der Startpunkt erscheint dann in der Liste. Die Locale-Erweiterung `fw` für den Wochenbeginn ist auf Geräten ungeprüft (Rückfall auf eine Region ist eingebaut) | klein |
| Systemschalter (0.14.0) | Schalten nur über den privilegierten Dienst (außer Wi-Fi bis Android 9 und Night mode im Auto-/Dock-Modus). Die Shell-Befehle sind aus dem AOSP-Quelltext und Automates Doku, auf Geräten ungeprüft ⚠; jeder Befehl wird durch Zurücklesen geprüft, sonst der nächste versucht. *Mobile data set state* schaltet nur die Standard-Daten-SIM. *Mobile data enabled?* erkennt Änderungen über die globalen Einstellungen ⚠. Automates Wege über „Standard-Assistent“ und die „Workarounds“-Einstellungen fehlen | mittel |
| Apps (0.16.0) | *App in foreground?* liest Androids Nutzungsstatistik (Privileg „usage access“) und fragt beim Warten jede Sekunde nach; Automate nutzt dafür vermutlich den Bedienungshilfen-Dienst ⚠. *App kill*, *App clear cache*, *AppOp mode?/set* nur über Shizuku; `pm clear --cache-only` gibt es nicht auf allen Android-Versionen ⚠. *App kill background* ohne Shizuku wirkt ab Android 14 nur noch auf FlowPilot selbst. Extras ohne Umwandlungstyp werden geraten (ganze Zahl → Int, sonst Double, Texte → String) ⚠. *Broadcast decision?* startet mit Ergebnis 0, YES nur wenn ein Empfänger OK (-1) setzt ⚠. *Preferred activity?* erkennt „kein Standard“ an Androids Auswahl-Activity ⚠. Launch options bei *App decision?* nur als ActivityOptions-Bundle. Alles nur mit Fakes getestet | mittel |
| Battery & power (0.15.0) | Neustart/Ausschalten/Doze nur über den privilegierten Dienst; Befehle auf Geräten ungeprüft ⚠. Nach einem Neustart läuft der Flow nur mit „Run on system startup“ weiter, und Shizuku muss ohne Root nach jedem Neustart neu gestartet werden. *Device restart* (Soft-Neustart) gibt es nur auf Android 11–14 mit Gerätesupport, sonst normaler Neustart ⚠. *Battery properties*: Kapazität aus dem Hersteller-Profil per Reflection oder geschätzt, Spannung in mV ⚠. Bezeichnungen der Optionen von *Device keep awake* sind eigene ⚠ | mittel |
| Go to / Label | FlowPilot sucht in **allen** Labels des Flows statt in Automates Liste „Labels“. Mehrere Labels mit gleichem Wert: das mit der kleinsten Nummer gewinnt | klein |
| Subroutine | Stoppt die Subroutine mit einem Fehler, geht der Aufrufer trotzdem bei OK weiter (Doku sagt dazu nichts) | klein |
| Aufräumaktionen beim Fiber-Ende | Werden **nicht gespeichert**. Endet der Prozess, während *Notification show* wartet, bleibt die Benachrichtigung nach dem Fortsetzen stehen, bis der Block sie neu zeigt | klein |
| Dialoge aus dem Hintergrund | Benachrichtigung + Activity, mit „Appear on top“ direkt als Fenster. **Nie auf einem Gerät getestet**. Ob Android das Fenster aus dem Hintergrund wirklich öffnen lässt, hängt von Hersteller und Version ab | mittel |
| Clipboard get „When changed“ | Der Listener feuert nur, solange FlowPilot im Vordergrund ist oder Fokus hat (Android 10+). Im Hintergrund kommt die Änderung oft nicht an | mittel |
| Toast show „When hidden“ | Wartet höchstens 30 s. Vor Android 11 gibt es kein Rückmelde-Callback, dann geht der Block sofort weiter (minSdk 26) | klein |
| Dialog number? | Stile Rad und Schieberegler. Ob Automate weitere Stile hat, ist offen (§5) | klein |
| Telefonie-Blöcke | Nur mit Fakes getestet, **nie auf einem Gerät**. Call end / Call answer nutzen veraltete, aber vorhandene Android-Funktionen. Ob Hersteller sie sperren, zeigt erst der Gerätetest. Die Subscription-Id eines Anrufs meldet Android nicht offiziell | mittel |
| SMS sent | Liest neue Einträge aus dem SMS-Speicher. Sendet eine App SMS, ohne sie zu speichern, sieht der Block sie nicht | klein |
| Sicherheitslimit | Teile einer langen SMS zählen einzeln. Die Auswahlwerte außer „10 in 12 Stunden“ sind eigene | klein |
| Datei- und Inhalts-Blöcke | Mit temporärem Verzeichnis und Fakes getestet, **nie auf einem Gerät**. Brauchen „access all files“. Datei-Pfade aus der System-Auswahl werden nur für den internen Speicher und SD-Karten umgerechnet; sonst kommt eine URI | mittel |
| Google Drive | Mit Fake-Drive getestet, gegen echtes Google **nie gelaufen**. Google Docs/Sheets/Slides lassen sich nicht herunterladen (kein Export). Mehrere Dateien mit gleichem Namen in einem Ordner: die erste gewinnt | mittel |
| Einstellungs-Blöcke | Helligkeit in Prozent: linear oder AOSP-Kurve. Manche Hersteller (Android 15+) haben andere Stufen, dann stimmen die Prozent nicht genau | klein |
| Sensor-Blöcke | Mit Fake-Sensoren getestet, **nie auf einem Gerät**. Immediately scheitert, wenn der Sensor 5 s lang nichts meldet. Seit 0.9.2 ist When changed der Standard: Alte Blöcke ohne gespeicherten Proceed-Wert warten jetzt auf Änderungen | klein |
| Auswahlmodus | ⚠ „Paste“ im ⋮-Menü, Duplicate/Delete im ⋮ der Auswahl sind Annahmen (V10 zeigt nur Auswählen und Kopieren). Die Zwischenablage gilt nur, solange die App läuft | klein |
| Physical activity, User asleep? | **Eigene Heuristiken** ⚠ (E24): Grenzwerte geschätzt (Laufen ab 140 Schritten/min, Fahrzeug ab 25 km/h, Fahrrad 8–25 km/h, Schlaf aus Uhrzeit/Dunkelheit/Ruhe). Deutlich ungenauer als Google; „In vehicle“ ohne Standort nur mit 35 % Sicherheit. Messfenster 8 s pro Intervall | mittel |
| Motion gesture | Eigenes Vergleichsverfahren (DTW) ⚠, Schwelle 0,45 geschätzt. Zu streng oder zu locker zeigt erst der Gerätetest | klein |
| **Privilegierter Dienst (Shizuku)** | Code steht, reine Teile getestet. Dienst-Prozess, Bindung und die Bluetooth-Aufrufe darin **nie auf einem Gerät gelaufen**. ⚠ Offen: ob die Profil-Proxys im Shizuku-Prozess mit dem System-Kontext antworten | hoch – Gerätetest nötig |
| ACL-Speicher | Merkt Verbindungen pro Boot (Boot-Zähler). Schaltet sich Bluetooth aus, wird er geleert. Kommt ein Trennen-Ereignis nicht an, kann ein Gerät zu lange als verbunden gelten, solange es nicht gekoppelt ist | klein |
| Location (0.17.0) | *Location at?* ohne Geofence: FlowPilot fragt die Ortung selbst ab (Balanced, alle *Responsiveness* Sekunden), das kostet mehr Akku als Googles Geofencing und hat am Rand keine Hysterese ⚠. Auswahlliste der Location provider ist eine Annahme ⚠. *Location get* Immediately ohne bekannten Fix gibt null ⚠. *Weather?* nutzt standardmäßig Open-Meteo (andere Werte, Vorhersage mittelt Stunden ⚠); OpenWeatherMap wie Automate ist in Einstellungen → Weather wählbar (eigener Schlüssel, kostenlos nur 5 Tage Vorhersage). *Geocoding* braucht ein Geocoder-Backend (fehlt auf vielen Geräten ohne Google-Dienste). Karte von *Location pick?* nur online. *Location provider set state* vor Android 11 mit unsicheren `settings`-Befehlen ⚠. Alles nur mit Fakes getestet | mittel |
| Import/Export, Backup | Mit Fake-DAO getestet; Dateiauswahl, Teilen und Öffnen aus anderen Apps **nie auf einem Gerät**. Manche Dateimanager melden `.json` nicht als `application/json`; dann geht nur „Import flow“ im Menü | klein |
| Keep running | Die Xiaomi-/Huawei-Bildschirme sind intern und ändern sich mit MIUI/HyperOS-Versionen. Fehlt einer, öffnet FlowPilot die App-Info ⚠ | klein |
| Screenshot-Tests | Laufen in Robolectric, nur mit `-Pflowpilot.nativeRuntime=1.0.19` (Maven-Drosselung, RESEARCH §9) | klein |

## 3. Technische Grenzen (Android 17, ohne Root)
| Grenze | Quelle | Alternative |
|---|---|---|
| Neue Apps bekommen **keine exakten Alarme**, bis du sie in den Einstellungen erlaubst (seit Android 14) | [schedule-exact-alarms](https://developer.android.com/about/versions/14/changes/schedule-exact-alarms) | Einstellungen → „schedule exact alarms“ antippen. Ohne Erlaubnis wartet FlowPilot ungenau (`setAndAllowWhileIdle`) |
| Foreground Services dürfen seit Android 12 meist **nicht aus dem Hintergrund** starten | [Android 12 FGS](https://developer.android.com/about/versions/12/foreground-services) | Dienst läuft weiter, solange ein Flow wartet. Ausnahmen nutzen: Boot, exakter Alarm, Klick auf die Benachrichtigung |
| Nach dem Boot sind nur bestimmte FGS-Typen erlaubt (Android 15) | [foreground-service-types](https://developer.android.com/about/versions/15/changes/foreground-service-types) | `specialUse` ist erlaubt. Kamera und Mikrofon nicht beim Boot |
| **Bluetooth ausschalten** geht ab Android 13 nicht mehr; Einschalten nur per Systemfrage an den Nutzer | RESEARCH §18.2 | **Mit Shizuku gelöst** (0.11.0: `cmd bluetooth_manager` / `svc bluetooth`). Ohne Shizuku wie bisher: Systemfrage, sonst Fehler mit Hinweis |
| **Bluetooth verbinden/trennen, entkoppeln, aktives Gerät, Tethering** sind System-APIs | RESEARCH §18.2, §19.1 | **Mit Shizuku**: Aufruf als Shell-Nutzer, der die nötigen Rechte hat ⚠ (Gerätetest offen). Ohne: Reflection wie bisher (jetzt auch ab Android 9 freigeschaltet), sonst NO bzw. Fehler |
| **Bluetooth device connected?** kann Android nicht direkt fragen | Automate-Doku | Profile + verstecktes `isConnected` + seit 0.11.0 ein ACL-Empfänger im Manifest, der auch ohne laufenden Flow mitzählt. Deutlich besser, aber nicht perfekt |
| WLAN, mobile Daten und Flugmodus lassen sich nicht direkt schalten | RESEARCH §5 ([WifiManager](https://developer.android.com/reference/android/net/wifi/WifiManager), [BluetoothAdapter](https://developer.android.com/reference/android/bluetooth/BluetoothAdapter)) | Shizuku (E26): bis zu eigenen Blöcken per *Shell command privileged* (`svc wifi enable`, `cmd connectivity airplane-mode enable`) |
| Sideload-Apps: Accessibility und Notification Listener sind erst gesperrt („Eingeschränkte Einstellungen“) | RESEARCH §5 | Einmalig in App-Info „Eingeschränkte Einstellungen zulassen“ |
| SMS mit Einmalcodes kommen bis zu 3 h verzögert an (Android 17) | [behavior-changes-17](https://developer.android.com/about/versions/17/behavior-changes-17) | Keine. Nur die Standard-SMS-App ist ausgenommen |
| Audio und Lautstärke im Hintergrund nur mit passendem FGS (Android 17) | [bg-audio](https://developer.android.com/about/versions/17/changes/bg-audio) | Bei Audio-Blöcken passenden FGS-Typ starten |
| **Physical activity** und **User asleep?** ohne Play Services: Googles Aktivitätserkennung und Sleep API fallen weg | RESEARCH §5, §17, E3 | Eigene Erkennung (E24, umgesetzt). Weniger genau |
| Sensoren melden seit Android 9 im Hintergrund nichts | RESEARCH §17.2 | Der Vordergrund-Dienst der Engine hält den Zugriff, solange ein Flow läuft |
| Herzfrequenz ab Android 16 über `health.READ_HEART_RATE`; im Hintergrund bräuchte es zusätzlich `READ_HEALTH_DATA_IN_BACKGROUND` | [Health Services Permissions](https://developer.android.com/health-and-fitness/health-services/permissions) | Heart rate? mit offener App oder laufendem Dienst testen; Hintergrund-Recht folgt, falls nötig |
| Standort im Hintergrund braucht „Immer erlauben“, das Android 11+ nur in den App-Einstellungen anbietet | [Background location](https://developer.android.com/develop/sensors-and-location/location/permissions/background) | Privileg „location all the time“ öffnet die App-Info; ohne liefert Physical activity keine Geschwindigkeit im Hintergrund |
| **Google Drive** ohne Play Services geht nur mit Anmeldung im Browser und **einem eigenen Google-Cloud-Projekt** (E23) | [OAuth für installierte Apps](https://developers.google.com/identity/protocols/oauth2/native-app), [Drive-Scopes](https://developers.google.com/workspace/drive/api/guides/api-specific-auth) | Einmalig OAuth-Client „Desktop app“ anlegen, Status „In production“. Im Testmodus verfällt die Anmeldung nach 7 Tagen |
| **Xiaomi/HyperOS** beendet Hintergrund-Apps trotz Dienst | [dontkillmyapp](https://dontkillmyapp.com/xiaomi) | Einstellungen → Keep running (0.12.0): Autostart, Akku „No restrictions“, Pop-up-Fenster direkt öffnen; App in den letzten Apps sperren. Keine Garantie |
| Shizuku muss ohne Root nach jedem Neustart neu gestartet werden | [Better Internet Tiles](https://github.com/Monday1908/Better-Internet-Tiles) | Root, oder Shizuku nach dem Boot per kabellosem Debugging starten |
| **Hotspot** lässt sich nicht per Shell einschalten (laut Automate-Entwickler) und ist in Automate auf Android 16 kaputt | [Google Groups UFGt34K_m_U](https://groups.google.com/g/automate-user/c/UFGt34K_m_U) | Nur „versuchen, sonst Fehler“; Hotspot-Einstellung öffnen lassen |
| *System setting get* kann ab Android 12 für manche Einstellungen eine SecurityException werfen | [system_setting_get](https://llamalab.com/automate/doc/block/system_setting_get.html) | Shizuku |
| Hintergrund-Activity-Starts (Dialoge, App start) sind eingeschränkt | [background-starts](https://developer.android.com/guide/components/activities/background-starts) | Dialoge: Benachrichtigung zum Antippen (Standard) oder Privileg „Appear on top“ (umgesetzt, E20). App start: Overlay-Recht oder Accessibility |
| **Zwischenablage lesen** geht ab Android 10 nur mit Fokus | [Android 10 privacy](https://developer.android.com/about/versions/10/privacy/changes#clipboard-data) | FlowPilot öffnet kurz eine unsichtbare Activity und liest dann (sichtbar als kurzes Flackern). Im Hintergrund kann das scheitern |
| **Zeitzone setzen** ist Apps ohne Systemrechte verboten | [AlarmManager.setTimeZone](https://developer.android.com/reference/android/app/AlarmManager#setTimeZone(java.lang.String)) | Mit *Shell command privileged* `cmd alarm set-timezone …` möglich; eigener Block *Time zone set* folgt |
| **SMS-Rechte bei Sideload**: Android 15+ kann die SMS-Berechtigung für nicht aus einem Store installierte Apps sperren („eingeschränkte Einstellungen“) | [Google-Hilfe](https://support.google.com/android/answer/12623953?hl=en), RESEARCH §15 | App-Info → ⋮ → „Eingeschränkte Einstellungen zulassen“, dann das Privileg erneut antippen |
| **MMI-Codes** (z. B. Rufumleitung `##21#`) werden seit Android 14 nur eingetragen, nicht ausgeführt | [Google Groups yLKCLuKS3H0](https://groups.google.com/g/automate-user/c/yLKCLuKS3H0) | USSD request für normale Codes; Rufumleitung nur mit Sonderrechten |
| Klingelton stummschalten und Anrufe filtern brauchen Rollen (Telefon-App bzw. Anruf-Screening) | [TelecomManager](https://developer.android.com/reference/android/telecom/TelecomManager), [CallScreeningService](https://developer.android.com/reference/android/telecom/CallScreeningService) | Call screening mit Rollen-Anfrage in einem späteren Paket |
| **Alle Dateien** lesen/schreiben braucht ab Android 11 „Zugriff auf alle Dateien“; Play Store erlaubt das nur bestimmten Apps (Sideload unkritisch) | [manage-all-files](https://developer.android.com/training/data-storage/manage-all-files) | Einstellungen → Privileges → „access all files“ |
| **Secure/Global-Einstellungen** schreiben geht nur mit WRITE_SECURE_SETTINGS, das Apps nur per ADB bekommen | [Settings.Secure](https://developer.android.com/reference/android/provider/Settings.Secure) | Einmalig `adb shell pm grant app.flowpilot android.permission.WRITE_SECURE_SETTINGS` (Debug: `app.flowpilot.debug`) |
| Klingelmodus „Lautlos“ setzen braucht den Zugriff auf „Bitte nicht stören“ | [AudioManager.setRingerMode](https://developer.android.com/reference/android/media/AudioManager#setRingerMode(int)) | Einstellungen → Privileges → „access Do Not Disturb“ |
| Benachrichtigungen brauchen ab Android 13 die Erlaubnis POST_NOTIFICATIONS | [notification-permission](https://developer.android.com/develop/ui/views/notifications/notification-permission) | Einstellungen → Privileges. Ohne sie scheitern Notification show und Dialoge (ohne „Appear on top“) mit „NotificationsDisabled“ |

## 4. Was mir von dir fehlt
1. **Video eines laufenden Flows in Automate:** Flow starten, Flowchart öffnen, eine Weile zuschauen (wird der aktive Block markiert?), dann die Benachrichtigung aufklappen und stoppen. Daran kann ich die Laufzeitansicht angleichen.
2. **Video „Block hinzufügen“:** `+` antippen, Block wählen. Wo erscheint er? Auswahl und Kopieren sind durch V10 geklärt. Offen: **Wie fügt man in Automate ein** (anderen Flow öffnen, dann …)? Und das ⋮-Menü im Auswahlmodus einmal aufklappen.
11. **Device orientation? → „Preset“** aufklappen (Screenshot), damit ich die Auswahlwerte übernehmen kann.
3. *(erledigt: Parameter von Call number, Content changed und System setting get stehen in der Online-Doku, RESEARCH §12.7. Nur falls „Call“ in deinem Flow C **nicht** Call number ist, bräuchte ich ein Bild davon.)*
4. **Screenshot der Einstellungen → „Privileges“** in Automate und des Dialogs „Notification channels“ (Einstellungen → Interface).
5. *(erledigt: das Log-Format ist über Forenbeiträge bestätigt.)*
6. **Dein Gerät:** Hersteller, Modell, Android-Version. Im Video sieht man einen MIUI-Ordner. Xiaomi beendet Hintergrund-Apps besonders streng, dann brauche ich Hinweise für die Autostart-Erlaubnis.
7. **Gerätetest von FlowPilot 0.9.1:** Debug-APK installieren. Flow „Count to three“ anlegen, starten, Laufzeitansicht und Schritt-Modus ausprobieren, Gerät neu starten (einmal mit, einmal ohne „Run on system startup“). Neu: einen Flow mit *Dialog confirm?* und *Toast show* bauen und einmal **mit** und einmal **ohne** „Appear on top“ starten, während eine andere App offen ist. Dazu *Notification show* mit „When clicked“ und *Clipboard get*. Neu in 0.7.0: einen Flow mit *Call incoming* (When ringing) → *Log append* `{caller}` starten und dich anrufen lassen; *SMS send* an dich selbst (Privileg „send and view SMS messages“ – geht das Antippen, oder musst du erst „eingeschränkte Einstellungen“ zulassen?). Neu in 0.8.0: im Editor einen Block ziehen (wird er durchsichtig, folgen die Leitungen, scrollt es am Rand?) und auf die obere Leiste ziehen (löscht er?); *File write* + *File read text* in `Download/`; *Ringer mode set*; Google Drive nach der Anleitung in Einstellungen → Accounts verbinden und *Google Drive upload* ausprobieren. Neu in 0.9.0: *Ambient light?* mit When changed (Hand über den Sensor), *Motion gesture* (Geste aufnehmen, dann Flow starten und schütteln), *Physical activity* mit „Walking“ und ein paar Schritten, *Pedometer*. Neu in 0.9.2: langer Druck auf Blöcke (Auswahl, Kopieren, in einen anderen Flow einfügen), *Ambient light?* öffnen und die Hand über den Sensor halten (ändert sich der Wert unter „Current values“?). Neu in 0.11.0: Shizuku installieren und starten (kabelloses Debugging), in FlowPilot → Einstellungen → Privileges „use the privileged service (Shizuku)“ antippen und erlauben; dann *Shell command privileged* mit `id` (Ausgabe sollte `uid=2000(shell)` enthalten), *Bluetooth set state* aus/an und *Bluetooth device connect* mit deinen Kopfhörern. Neu in 0.15.0: *Battery level?* mit Minimum und When changed, *Power source plugged?* (Kabel ein/aus), *Battery properties* (stimmen Kapazität, Strom, Temperatur?), *Device keep awake* mit „Keep CPU and dim screen awake“; mit Shizuku *Device doze mode set state* (nicht am Ladegerät) und – vorsichtig, mit „Run on system startup“ an – *Device reboot*. Neu in 0.14.0 (mit Shizuku): *Wi-Fi set state* aus und an, *Airplane mode set state*, *Mobile data set state*, *NFC set state*, *Power save mode set state* (Gerät nicht am Ladegerät), *Night mode set state* On/Off – und jeweils der passende „enabled?“-Block mit When changed. Neu in 0.13.0: Einstellungen → Interface → First day of week auf Sunday stellen und *Date pick?* öffnen; einen Flow mit zwei Flow beginnings starten (kommt die Auswahl?); im Flowchart zoomen, zurück und wieder hinein (gleicher Ausschnitt?). Neu in 0.12.0: einen Flow teilen (Symbol oben) und die Datei über „Import flow“ wieder einlesen; Einstellungen → Backup speichern und wiederherstellen; Einstellungen → Keep running: öffnen die Xiaomi-Knöpfe die richtigen Seiten? Neu in 0.16.0: *App start* nur mit Package (z. B. com.android.settings) und mit „Pick activity“; *App start* mit Action SEND, MIME type text/plain, Extras `{"android.intent.extra.TEXT" as CharSequence: "Hallo"}` und Chooser; *App decision?* mit Action PICK und Data URI `content://contacts/people` (kommt die Kontakt-URI zurück?); *Broadcast receive* mit `android.intent.action.SCREEN_OFF` (Display aus); *App installed?* mit When changed beim Installieren einer App; Privileg „usage access“ erteilen und *App in foreground?* mit When changed; mit Shizuku *App kill* und *AppOp mode set* (z. B. CAMERA → Ignored, danach wieder Default). Neu in 0.17.0: Privilegien „location“ und „location all the time“ erteilen; *Location get* (Maybe immediately, Maximum fix age 0) innen und außen; *Location at?* mit deiner Wohnung, Radius 250 m und When changed (rausgehen, wiederkommen – wie schnell löst es aus?); *Location pick?* (lädt die Karte, geht Zoomen/Tippen?); *Geocoding reverse?* mit der Koordinate aus *Location get* (gibt es auf deinem Gerät einen Geocoder?); *Weather?* ohne und mit Forecast advance 1 Tag, einmal mit Open-Meteo und einmal mit OpenWeatherMap (Einstellungen → Weather, kostenlosen Schlüssel eintragen); mit Shizuku *Location provider set state* aus/an. Bitte schreib mir, was nicht klappt.
8. **Google-Cloud-Projekt** (nur wenn du Drive nutzen willst): In der Google Cloud Console ein Projekt anlegen, „Google Drive API“ aktivieren, OAuth-Zustimmungsbildschirm (extern, Status „In production“), Anmeldedaten → OAuth-Client-ID → Typ „Desktop app“. Client-ID und Secret in FlowPilot → Einstellungen → Accounts eintragen, „Connect Google account“ antippen (E23).
9. *(entschieden: Xiaomi-Hinweisseite mit Links zu Autostart und Akku in Phase 6.)*
10. **Screenshot oder Video** eines Automate-Dialogs (*Dialog confirm?* oder *Time pick?*) und der Benachrichtigung, die vorher erscheint. Daran kann ich prüfen, ob die Bedienung (erst Benachrichtigung, dann Fenster) stimmt.

## 5. Offene Recherche-Fragen
Seit den Nachrecherchen (RESEARCH §12.6 und §12.7) **geklärt**:
- Debug-Funktionen: Automate hat keine bekannten, FlowPilot geht hier weiter.
- Fortsetzen nach Prozess-Ende: Automate unterscheidet es nicht vom Neustart.
- Meldung beim verweigerten Parallelstart.
- Time window?, Location at?, Notification show, Call outgoing, Toast show, Dialog confirm?.
- Xiaomi-Einstellungen.
- Shizuku-Befehle für WLAN, Flugmodus und mobile Daten.
- Weg zu Google Drive ohne Play Services.
- Vollständige Funktionsliste (103 Funktionen) und alle Operator-Beispiele der Doku; Vergleich verschiedener Typen und `~` korrigiert.
- Physical activity: „Current activity“ ist eine Bitmaske `1 << Typ`.
- Parameter von Content changed, System setting get und Call number.
- Kopieren/Einfügen und Auswahlmodus existieren, Mehrfach-Verschieben nicht. Den Auswahlmodus startet ein langer Druck (Video V10).
- „Current values“ zeigt Live-Werte, Sensoren haben When changed als Standard, Azimut −180…180° (Video V11).
- Hotspot: kein Shell-Befehl.
- Log-Format und die Log-Zeile beim Fortsetzen.
- Alle Blöcke aus Flow, General und Concurrency sowie 52 Funktionen (RESEARCH §13).
- Google Drive und Xiaomi: entschieden (RESEARCH §13.3).

Weiter **offen** (reddit.com ist hier gesperrt, HTTP 403):
1. **Operator-Rangfolge**: Die Original-Doku hat keine Tabelle. Alle Doku-Beispiele passen zu unserer Annahme (RESEARCH §10.4).
2. Shizuku-Befehle auf Android 17 ungetestet.
3. *(geklärt durch V10: langer Druck.)* Offen bleibt nur, **wie man einfügt** (§4 Punkt 2), und die Werte von „Preset“ bei Device orientation? (§4 Punkt 11).
4. *(geklärt: im Testmodus verfallen die Refresh-Tokens nach 7 Tagen, deshalb Status „In production“, E23.)*
5. Die Funktionen `storage` und `undead` sowie weitere `runtime`-Namen sind in der Doku nur kurz beschrieben. Details klären, wenn sie gebaut werden.
6. Ob Automates Subroutine bei einem Fehler der Unter-Fiber trotzdem OK nimmt.
7. **Format von Wochentagen und Monaten** als Ausdruck bei *Time await* / *Time window?*: FlowPilot nimmt ein Array (Wochentage 0–6 ab Sonntag, Monate 0–11, wie `dateParts`). ⚠ Annahme, die Doku zeigt nur die Auswahlliste (RESEARCH §14).
8. Ob *Dialog number?* weitere Stile als Rad und Schieberegler kennt.
9. Ob Automate Dialoge ohne „Appear on top“ immer über eine Benachrichtigung zeigt (RESEARCH §14, Google-Groups-Beitrag nur als Suchauszug gelesen).
10. **E-mail send:** Automate liest die Zugangsdaten aus einem „generic credentials account“. Einstellungen → Accounts gibt es jetzt (verschlüsselt, E23); SMTP-Zugangsdaten können dort dazukommen. Ein eigenes Paket, sobald du es brauchst.
11. Die Namen der Call-state-Zustände und der Usage-Werte von Subscription default get stehen nicht in der Doku (⚠ angenommen: Idle/Ringing/Off-hook, Generic/Voice calls/SMS/Mobile data).
12. Werte der „Column result types“ von *Content query* und ob Automates Datei-Blöcke „Zugriff auf alle Dateien“ voraussetzen (RESEARCH §16.4). *Content shared* und *File monitor* sind deshalb noch nicht gebaut.
13. **Bluetooth (⚠ Annahmen, RESEARCH §18.3):** Automates Liste der Device profiles, die Namen der Scan modes und der GATT-Value-formats, ob Device type als Zahl ausgegeben wird, und wie Automate „Passive discovery“ umsetzt. FlowPilot hat eigene Listen gewählt.

## 6. Testfälle aus deinen Videos
| Flow (Video) | Gebraucht | FlowPilot heute |
|---|---|---|
| „Count to three“ (Beispiel aus den Tests) | Flow beginning, Variable set, For each, Log append, Delay, Expression true?, Fiber stop | ✔ läuft (Engine-Test und Screenshot) |
| A „Settings finder“ (V1, Automate-Beispiel) | Flow beginning, For each, Fork, Failure catch, Variable set, Log append, Toast show, Content changed, System setting get ✔ | ✔ alle Blöcke da (Gerätetest offen) |
| B „Driving / Riding Notifier“ (V1, dein Flow) | Flow beginning, Expression true?, Call incoming, SMS send, Clipboard set ✔ · **Physical activity** ✘ | ✔ alle Blöcke da; Physical activity ist eine eigene Schätzung (E24), Gerätetest offen |
| „App start inspect“ (V2, Automate-Beispiel) | Flow beginning, Variable set, Dialog confirm?, Clipboard set, Toast show ✔ · **Assist request** ✘ | ✘ – 1 Block fehlt (braucht den Assistenten-Dienst) |
| `<Untitled>` Bluetooth (V7) | Flow beginning, Bluetooth device connect, Bluetooth device pick? ✔ | ✔ alle Blöcke da; *connect* braucht auf neuem Android meist Systemrechte (§3), Gerätetest offen |
| C „Daily Automat…“ (V8, dein Flow) | Flow beginning, Fork, Time pick?, Time await, Notification show, Call outgoing, Call number, Account pick?, Content read, Google Drive upload, File delete ✔ | ✔ alle Blöcke da; Drive braucht dein OAuth-Projekt (§4 Punkt 8). `content://com.llamalab.automate.provider/backup` gibt es nur in Automate selbst |

Der Editor kann alle diese Flows schon **zeichnen und verbinden**. Ausführen geht erst, wenn alle Blöcke existieren. Unbekannte Blocktypen bleiben beim Laden erhalten.

## 7. Empfohlene Reihenfolge
1. **Gerätetest** durch dich (§4 Punkt 7) und Fehler beheben. Danach steht die Laufzeitbasis.
2. ~~Paket 1 „Flow & General“~~ ✔ erledigt (0.5.0).
3. ~~Paket 2 „Zeit & Oberfläche“~~ ✔ erledigt (0.6.0): 18 Blöcke, Modul `blocks`, Dialog-Fenster.
4. ~~Paket 3 „Telefonie & Nachrichten“~~ ✔ erledigt (0.7.0): 17 Blöcke, Sicherheitslimit, Privilegien pro Flow. E-mail send wartet auf deine Entscheidung (§5 Punkt 10).
5. ~~Paket 4 „Inhalt & Dateien & Einstellungen“~~ ✔ erledigt (0.8.0): 31 Blöcke, Google Drive (E23), Editor-Ziehen nach V9. A und C haben alle Blöcke.
6. ~~Paket 5 „Sensor“~~ ✔ erledigt (0.9.0): 15 Blöcke, eigene Aktivitäts- und Schlaf-Erkennung, Gesten-Aufnahme. B hat alle Blöcke.
7. ~~Paket 6 „Bluetooth“~~ ✔ erledigt (0.10.0): 14 Blöcke, Geräteauswahl, „Pick device“ im Block-Editor. Alle Flows aus deinen Videos außer „App start inspect“ haben jetzt ihre Blöcke.
8. ~~Zuverlässigkeit + Shizuku~~ ✔ erledigt (0.11.0): privilegierter Dienst, Shell-Blöcke, Bluetooth mit Dienst, Wiederholungen, Scan-Drosselung, ACL-Empfänger.
9. ~~Phase 6, Teil 1~~ ✔ erledigt (0.12.0): Teilen, Export/Import, Backup/Restore, Keep running (Xiaomi u. a.), Stop-all-Link.
10. ~~Phase 6, Teil 2 „Feinschliff“~~ ✔ erledigt (0.13.0): Interface-Einstellungen aus V2, Ansicht pro Flow, Liste der Startpunkte, ausführlichere Block-Hilfe.
11. ~~Systemschalter~~ ✔ erledigt (0.14.0): Wi-Fi, Airplane mode, Mobile data, NFC, Power save mode, Night mode (je enabled? und set state).
12. ~~Battery & power~~ ✔ erledigt (0.15.0): 12 Blöcke, 14 von 17 der Kategorie.
13. ~~Apps~~ ✔ erledigt (0.16.0): 20 Blöcke, Extras mit Umwandlungstypen, „Pick activity“/„Pick app“, Privileg „usage access“.
14. ~~Location~~ ✔ erledigt (0.17.0): alle 10 Blöcke, OSM-Karte für Location pick?, Wetter über Open-Meteo.
15. **Als Nächstes (Vorschlag):** Camera & sound (Sound play, Speak, Vibrate, Audio volume, Flashlight), danach Connectivity (Wi-Fi connected?, Network connected?, Cell tower near?).
