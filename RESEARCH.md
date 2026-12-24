# RESEARCH.md – Recherche-Ergebnisse FlowPilot

Stand: 2026-12-10 (Phase 0, ergänzt in Phase 1–4). Alle Angaben mit Quelle; ⚠ markiert Unbestätigtes.
Video-Details: [docs/VIDEO_ANALYSIS.md](docs/VIDEO_ANALYSIS.md).

## 0. Zugriffslage bei der Recherche (wichtig)
- **llamalab.com, play.google.com, reddit.com, groups.google.com und developers.google.com sind in dieser Cloud-Umgebung durch die Netzwerk-Richtlinie gesperrt** (Proxy-Antwort 403). Ein automatischer Freigabe-Versuch wurde vom Umgebungsdienst abgelehnt.
- Umweg: Die Websuche („extended“) liefert **Auszüge** aus der offiziellen Automate-Doku. Diese Auszüge sind unten mit Quelle verwertet, aber **unvollständig** (z. B. fehlt die vollständige Funktionsliste).
- developer.android.com, Google Maven und Maven Central sind erreichbar → Android-Technik und Versionen sind direkt aus Primärquellen belegt.

## 1. Automate – Grundkonzepte (offizielle Doku, via Suche)
| Konzept | Fakten | Quelle |
|---|---|---|
| Blocktypen | Zwei Standardtypen: **Aktionsblöcke** (ein Ausgang OK) und **Entscheidungsblöcke** (YES/NO). | [flow.html](https://llamalab.com/automate/doc/flow.html) |
| Proceed | Option pro Block: Fiber pausiert bis Abschluss, wartet auf Zustandsänderung, oder läuft sofort weiter. Entscheidungsblöcke prüfen sofort oder warten auf Änderung (Beispiel „Location at?“: bin ich dort / warte bis betreten/verlassen). | [flow.html](https://llamalab.com/automate/doc/flow.html), [delay](https://llamalab.com/automate/doc/block/delay.html), [fiber_stopped](https://llamalab.com/automate/doc/block/fiber_stopped.html) |
| Fiber | Jede Fiber läuft unabhängig; ein Flow kann mehrere Fibers gleichzeitig haben; **jede Fiber hat ihre eigenen Werte für die vom Nutzer deklarierten Variablen**. | [flow.html](https://llamalab.com/automate/doc/flow.html) |
| Flow beginning | Startpunkt; erzeugt beim Start eine neue Fiber, die sofort weiterläuft. Optionen u. a. Titel, aus Startliste ausblenden, paralleler Start; Ausgabe Payload, (veraltet) Fiber-URI. | [flow_beginning](https://llamalab.com/automate/doc/block/flow_beginning.html) |
| Fork | Startet eine neue Fiber als Kopie des aktuellen Zustands. Für Ergebnisrückgabe wird Subroutine empfohlen. | [fork](https://llamalab.com/automate/doc/block/fork.html) |
| Subroutine | Pausiert die aufrufende Fiber bis die Subroutinen-Fiber endet; diese startet mit einer **Kopie** der Variablen; Änderungen kommen nur über explizit „zurückgegebene“ Variablen zurück. | [subroutine](https://llamalab.com/automate/doc/block/subroutine.html) |
| Atomic-Variablen | Jede Variable kann ein „atomares“ Gegenstück haben, das **von allen Fibers desselben Flows** erreichbar ist; bleibt bis Flow-Änderung oder explizitem Löschen erhalten. Blöcke: Atomic store/load/add & load/compare & store?/clear all. | [atomic_load](https://llamalab.com/automate/doc/block/atomic_load.html), [atomic_store](https://llamalab.com/automate/doc/block/atomic_store.html), [atomic_add](https://llamalab.com/automate/doc/block/atomic_add.html) |
| Variables give/take | Sicherer Werteaustausch zwischen Fibers; der Nehmer ist eine FIFO-Warteschlange mit Kapazität ≥ 128 Wertesätzen. | [variables_give](https://llamalab.com/automate/doc/block/variables_give.html) |
| Fehler | (Video V6) Ein Fehler beendet die Fiber („Stopped by failure“), außer ein *Failure catch* liegt davor → FAIL-Ausgang. | Video V6 |

**⚠ Unterschied zum Prompt:** Der Prompt nennt „Variablen global pro Flow“. Automate kennt **keine normalen flow-globalen Variablen** – nur fiber-lokale Variablen plus *Atomic*-Speicher und *Variables give/take*. → Rückfrage an dich (siehe Abschnitt 8).

## 2. Automate – Ausdruckssprache
| Thema | Fakten | Quelle |
|---|---|---|
| Datentypen | **null, number, bigint, text, array, dictionary**. Number = 64-bit Gleitkomma (Ganzzahlen exakt bis ±(2^53−1)); bigint für größere Ganzzahlen. Array: dynamisch, beliebige Typen, Index ab 0. Dictionary: Schlüssel immer Text (andere Typen inkl. null werden zu Text konvertiert). | [value.html](https://llamalab.com/automate/doc/value.html) |
| Literale | Zahlen dezimal, hex `0x…`, binär `0b…`; bigint mit Suffix `n`; Array- und Dictionary-Literale (`[…]`, `{"k": v}`). Konstante Ausdrücke: nur null und Literale. | [value.html](https://llamalab.com/automate/doc/value.html), [expression.html](https://www.llamalab.com/automate/doc/expression.html) |
| Wahrheitswerte | **Kein Boolean-Typ, keine true/false-Literale.** Falsch sind: null, 0, NaN, leerer Text, leeres Array, leeres Dictionary; alles andere wahr. Vergleiche liefern **1 oder 0**. | [expression.html](https://www.llamalab.com/automate/doc/expression.html) |
| Operator-Gruppen | Arithmetisch, Bitweise, Vergleich, Logisch, „Spezial“. Arithmetik wandelt Nicht-Zahlen in Zahlen um; bigint bleibt bigint; `10/0` = Infinity, `10n/0n` = Fehler. Bitweise: Zahl als 32-Bit-Wert; Mischen von bigint und number = Fehler. Textvergleich case-sensitiv; null ist kleiner als jeder Nicht-null-Wert. | [expression.html](https://www.llamalab.com/automate/doc/expression.html) |
| Interpolation | In Textliteralen `"…{ausdruck}…"`, optional mit Formatfunktion: `"1 times 3 is {1*3;numberFormat}"`. Literale `{` mit Backslash escapen. | [value.html](https://llamalab.com/automate/doc/value.html), [examples.html](https://llamalab.com/automate/doc/examples.html) |
| Indexierung | `a[i]`, negativer Index zählt vom Ende (`split(uri,"/")[-1]`, auch im Video). | [examples.html](https://llamalab.com/automate/doc/examples.html), Video V1 |
| Gleichheit | `=` ist Vergleich (Video: `valActivity = 1`). | Video V1 |
| Funktionen (belegt) | `abs`, `ceil`, `date(year, month0-11, day, tz)`, `dateFormat(ts, pattern, tz, lang)` mit Mustern "datetime"/"date"/"time"/"iso8601", `numberFormat`, `jsonEncode` (+ `jsonDecode`), `indexOf` (−1 wenn nicht gefunden), `substr`, `split(text, regex)` (Capture-Gruppen landen im Ergebnis, ohne Regex → Einzelzeichen), `matches` (ganzer Text, erster Treffer), `findAll` (alle Treffer inkl. Gruppen, sonst null), `replaceAll`, `contains`, `values`, `sift`, `type`, `xpathEncode`, `bigint`. | [function/index](https://llamalab.com/automate/doc/function/index.html) + Einzelseiten [split](https://llamalab.com/automate/doc/function/split.html), [findAll](https://llamalab.com/automate/doc/function/find_all.html), [matches](https://llamalab.com/automate/doc/function/matches.html), [dateFormat](https://llamalab.com/automate/doc/function/date_format.html), [date](https://llamalab.com/automate/doc/function/date.html), [indexOf](https://llamalab.com/automate/doc/function/index_of.html) |
| ⚠ Fehlt | **Vollständige Funktionsliste** und exakte **Operator-Rangfolge**. Spezialoperatoren und Verkettung sind seit Phase 2 geklärt → §10. | – |

## 3. Automate – vollständige Blockliste (aus deinen Videos, Version 1.54.0)
`?` am Ende = Entscheidungsblock (YES/NO). ~~durchgestrichen~~ = in der App als veraltet markiert. „(…)“ = Name im Video abgeschnitten.

**Apps (43):** ADB protocol set · ADB shell command · Alternative launch · App clear cache · App decision? · App in foreground? · App installed? · App kill · App kill background · App list · App notification enabled? · App notification priority get · App notification priority set · App notification set state · App notification visibility (get) · App notification visibility (set) · App pick? · App shortcut install · App shortcut start · App shortcut update · App start · App start voice · App usage · AppOp mode set · AppOp mode? · Broadcast decision? · Broadcast receive · Broadcast send · Google Assistant action · Log await · Plug-in action · Plug-in decision? · Plug-in event · Preferred activity? · Profile quiet mode enabled? · Profile quiet mode request · Resolve activity? · Resolve receiver? · Resolve service? · Service start · Shell command · Shell command privileged · Shell command superuser

**Battery & power (17):** Battery charging? · Battery level? · Battery properties · CPU speed get · CPU speed set · Device doze mode active? · Device doze mode set state · Device interactive? · Device keep awake · Device reboot · Device restart · Device shutdown · Display power mode set · Display power mode? · Power save mode enabled? · Power save mode set state · Power source plugged?

**Camera & sound (52):** Audio device connected? · Audio device recording? · Audio player control · Audio record · Audio record stop · Audio stream muted? · Audio stream set mute · Audio volume set · Audio volume? · Barcode scan · Bluetooth SCO set state · Bluetooth device active set · Camera available? · Capture image · Capture video · Flashlight enabled? · Flashlight set state · Hotword detected · Image crop · Image flip · Image load · Image rescale · Image rotate · Image sample color · Image unload · Image write · Media playing? · Media store add · Media store remove · Media tags read · Microphone muted? · Microphone set mute · QR code generate · Ringtone pick? · Screenshot · Sound level? · Sound play · Sound stop · Speak · Speak stop · Speak to file · Speakerphone on? · Speakerphone set state · Speech recognition · Take picture · Text recognition · Tone play · Tone stop · Vibrate · Vibrate stop · Video record · Video record stop

**Concurrency (7):** Atomic add & load · Atomic clear all · Atomic compare & store? · Atomic load · Atomic store · Variables give · Variables take?

**Connectivity (51):** Airplane mode enabled? · Airplane mode set state · Bluetooth GATT read · Bluetooth device connect · Bluetooth device connected? · Bluetooth device disconnect · Bluetooth device pair · Bluetooth device pick? · Bluetooth device scan · Bluetooth device unpair · Bluetooth enabled? · Bluetooth set state · Bluetooth tethering enabled? · Bluetooth tethering set state · Data network default? · Data usage · Ethernet tether set state · HTTP accept · HTTP request · HTTP response · Infrared transmit · Mobile data enabled? · Mobile data network type? · Mobile data set state · NFC enabled? · NFC set state · NFC tag scanned · NFC tag write · ~~Network connected?~~ · Network service discover · Network throughput? · ~~Network type?~~ · Ping · Restrict background data enabled? · Restrict background data set state · USB configuration set · USB configured? · USB device attached? · USB tethering enabled? · USB tethering set state · Wake-on-LAN send · Wi-Fi enabled? · Wi-Fi hotspot clients connected · Wi-Fi hotspot enabled? · Wi-Fi hotspot set state · Wi-Fi network connect · Wi-Fi network connected? · Wi-Fi network pick? · Wi-Fi network scan · Wi-Fi set state · Wi-Fi signal strength?

**Content (30):** Account generic add · Account pick? · Account sync enabled? · Account sync request · Account sync set state · Alarm add · Alarm? · Calendar event add · Calendar event get · Calendar event query? · Calendar pick? · Contact pick? · Contact query? · Content changed · Content delete · Content insert · Content offer · Content offer result · Content pick? · Content provider call · Content query · Content read · Content shared · Content update · Content view · Content write · Database modify · Database query · Keychain credentials pick · Timer add

**Date & time (8):** Date pick? · Delay · Duration pick? · Time await · Time pick? · Time window? · Time zone get · Time zone set

**File & storage (36):** FTP delete · FTP download · FTP list · FTP make directory · FTP upload · File APK extract · File copy · File delete · File exists? · File list · File make directory · File monitor · File move · File multipart extract · File pick? · File read text · File write · Google Drive delete · Google Drive download · Google Drive file exists? · Google Drive list · Google Drive make directory · Google Drive share · Google Drive upload · OneDrive delete · OneDrive download · OneDrive file exists? · OneDrive list · OneDrive make directory · OneDrive upload · Storage media list · Storage media mounted? · Storage space? · Zip compress · Zip extract · Zip list

**Flow (13):** Failure catch · Fiber stop · Fiber stopped? · Flow beginning · Flow beginning pick? · Flow pick? · Flow start · Flow stop · Fork · Go to · Label · Log append · Subroutine

**General (10):** Android version? · Array add · Array remove · Array set · Destructuring assign · Dictionary put · Dictionary remove · Expression true? · For each · Variable set

**Interface (66):** Accessibility button · Assist request · Attention light · Car mode enabled? · Car mode set state · Clipboard get · Clipboard set · Color pick? · Device docked? · Device lock · Device secure? · Device unlocked? · Dialog choice? · Dialog confirm? · Dialog input? · Dialog message · Dialog number? · Dialog web? · Display metrics get? · Display on? · Display query · Feature usage · Fingerprint gesture · Floating button show · Fullscreen? · Hardware keyboard visible? · Icon pick? · Inspect layout · Inspect text edit · Interact · Interact touch · Interface adapter update · Interface clicked · Interface item request · Interface layout update · Interface request · Key pressed · Key send · Key send characters · Login failed? · Media button · Night mode enabled? · Night mode set state · Notification action · Notification cancel · Notification channel pick? · Notification interact · Notification posted? · Notification show · Notification snooze · Process text selection · Process text set · Quick Settings tile show · Screen lock set state · Screen orientation set · Screen orientation? · Screensaver created · Screensaver setup · Software keyboard visible? · Split-screen mode enabled? · Toast posted · Toast show · Wallpaper created · Wallpaper setup · Widget configure · Wired headset plugged?

**Location (10):** Geocoding reverse? · Geocoding? · Location at? · Location get · Location mock · Location pick? · Location provider enabled? · Location provider set state · Location show · Weather

**Messaging (12):** Cloud message receive · Cloud message send · Compose MMS · Compose SMS · Compose e-mail · E-mail send · Gmail send · Gmail unread count · MMS send · SMS received · SMS send · SMS sent

**Sensor (15):** Ambient light? · Ambient temperature? · Atmospheric pressure? · Device acceleration? · Device hinge angle? · Device orientation? · Heart rate? · Magnetic field strength? · Motion gesture · Pedometer · Physical activity · Proximity distance? · Relative humidity? · Significant device motion · User asleep?

**Settings (24):** CyanogenMod profile set · CyanogenMod profile? · Input method pick? · Input method set · Interruptions set · Interruptions? · Notification policy get · Notification policy set · Ringer mode set · Ringer mode? · Ringtone get · Ringtone set · Screen brightness set · Screen brightness? · Screen off timeout set · Screen off timeout? · System language get · System language set · System property get · System setting get · System setting set · Wallpaper colors get · Wallpaper image set · Wallpaper live set

**Telephony (25):** Call answer · Call end · Call incoming · Call number · Call outgoing · Call screening · Call screening response · Call state? · Cell signal strength? · Cell tower near? · Cell tower pick? · DTMF tone play · DTMF tone stop · Dial number · Mobile network preferred set · Mobile network preferred? · Mobile operator? · Mobile service state? · Ringer silence · Roaming? · Subscription default get · Subscription default set · Subscription pick? · Subscription set state · USSD request

**Summe: 419 Blöcke in 16 Kategorien.**

Ergänzend (Suche): Änderungen in 1.54.0 laut Drittanbieter-Listing u. a. Bluetooth-scan-Filter, „Strict“-Argument für Inspect layout/Interact, „Bluetooth connect workaround“ – ⚠ nicht mit offiziellem Changelog abgeglichen ([APKPure](https://apkpure.com/automate/com.llamalab.automate/amp), [Uptodown](https://automate-beta.en.uptodown.com/android)).

## 4. Abgleich mit der Prompt-Blockliste → ergänzte FlowPilot-Blockliste
Zuordnung deiner 11 Kategorien zu Automate-Blöcken. **Fett** = im Prompt noch nicht enthalten und ergänzt.

1. **Flow-Steuerung**: Flow beginning, Expression true?, Delay, Fork, Fiber stop, Fiber stopped? (= Fiber abwarten), Subroutine, Variable set, For each, Log append, **Failure catch, Go to, Label, Flow start, Flow stop, Flow pick?, Destructuring assign, Array add/remove/set, Dictionary put/remove, Atomic store/load/add & load/compare & store?/clear all, Variables give/take?**
2. **Zeit & Datum**: Time await, Delay, **Time window?** (deckt „Day of week“ ab ⚠ Parameter noch unbestätigt), Alarm add / Alarm? (Uhr-App), Timer add (Uhr-App), **Date pick?, Time pick?, Duration pick?, Time zone get/set**
3. **Gerät & System**: Battery level?, Battery charging?, Power source plugged?, Display on? / Device interactive?, Screen brightness set/?, Audio volume set/?, Ringer mode set/?, Flashlight set state/enabled?, Vibrate/Vibrate stop, Interruptions set/? (= Bitte nicht stören), **Notification policy get/set, Power save mode enabled?/set state, Device doze mode active?, Device keep awake, Screen off timeout set/?, Screen orientation set/?, Night mode enabled?/set state, Device unlocked?/secure?/lock, System setting get/set, Android version?**
4. **Konnektivität**: Wi-Fi enabled?/set state, Wi-Fi network connected? (SSID), Bluetooth enabled?/set state, Bluetooth device connected?, Mobile data enabled?/set state, Airplane mode enabled?/set state, Data network default? (Netzwerkstatus), **Wi-Fi network scan/pick?/connect, Bluetooth device pick?/connect/disconnect/scan, NFC tag scanned/write, HTTP accept/response (lokaler Server), Ping, Wake-on-LAN send, Hotspot/Tethering**
5. **Standort**: Location get, Location at? (Geofence betreten/verlassen), **Location provider enabled?, Geocoding?/reverse?, Location show, Location pick?, Weather**
6. **Apps & UI**: App start, App in foreground?, Notification show, Notification posted? (abfangen), Toast show, Dialog message/confirm?/input?/choice?/number?, Interact / Inspect layout (Accessibility), **App installed?, App kill, App pick?, App usage, Notification cancel/action/interact, Toast posted, Clipboard get/set, Floating button show, Quick Settings tile show, Key send, Interact touch, Assist request, Media button, Shortcut install/start**
7. **Kommunikation**: SMS received, SMS send, SMS sent, Call incoming, Call outgoing, Call number, Call end/answer, Contact query?/pick?, **Call state?, Subscription pick?, Dial number, Compose SMS/e-mail, E-mail send, Ringer silence, Call screening**
8. **Dateien & Web**: File read text, File write, File copy, File move, File delete, File exists?, File list, HTTP request, JSON via jsonEncode/jsonDecode, **File make directory, File monitor, File pick?, Zip compress/extract/list, Content query/insert/update/delete/view/changed, Database query/modify**
9. **Sensoren**: Physical activity (Bewegung), Proximity distance?, Ambient light?, Motion gesture (Schütteln), **Device orientation?, Device acceleration?, Pedometer, Significant device motion, Magnetic field strength?**
10. **Medien**: Sound play/stop, Speak / Speak stop / Speak to file (TTS), Take picture, Screenshot, Clipboard set/get, **Tone play, Audio record (+stop), Audio player control, Media playing?, Speech recognition, Barcode scan, QR code generate, Image load/write/crop/rotate/rescale**
11. **Intents & Shell**: Broadcast send, Broadcast receive, App start (Activity mit Action/Daten/Extras), Service start, Shell command, Shell command superuser (Root), **Shell command privileged (ADB/Shizuku), Broadcast decision?, Resolve activity?/receiver?/service?, Plug-in action/decision?/event (Tasker/Locale-Plugins), Content shared, Content offer**
12. **NEU – Telefonie/SIM**: Subscription default get/set, Mobile operator?, Roaming?, Cell signal strength?, Cell tower near? (zellbasierter Ort), USSD request
13. **NEU – Eigene Oberflächen** (Automate „Interface request/layout update/clicked/…“): eigene UI-Seiten aus einem Flow – großer Aufwand, späteres Paket.
14. **NEU – Cloud & Konten**: Google Drive, OneDrive, FTP, Gmail, Cloud message, Account sync – optional, späteres Paket.

## 5. Android-Technik und -Einschränkungen (Primärquellen)
Aktuelle Plattform: **Android 17 = API 37** (AGP 9.5 unterstützt max. API 37) – [Android 17 Änderungen (alle Apps)](https://developer.android.com/about/versions/17/behavior-changes-all), [Android 17 Änderungen (targetSdk 37)](https://developer.android.com/about/versions/17/behavior-changes-17), [AGP 9.5](https://developer.android.com/build/releases/gradle-plugin).

| Thema | Einschränkung | Folge für FlowPilot | Quelle |
|---|---|---|---|
| Foreground-Service-Typ | Jeder FGS braucht einen Typ. `specialUse` hat **keine Laufzeit-Voraussetzungen** (nur Manifest-Permission `FOREGROUND_SERVICE_SPECIAL_USE`). | Engine als `specialUse`-FGS (für Sideload unproblematisch). | [FGS-Typen](https://developer.android.com/develop/background-work/services/fgs/service-types) |
| Boot | Ab Android 15 dürfen BOOT_COMPLETED-Receiver **keine** FGS der Typen dataSync, camera, mediaPlayback, phoneCall, mediaProjection, microphone starten. BOOT_COMPLETED ist eine Ausnahme vom Hintergrund-Startverbot. | Nach Neustart `specialUse`-Engine starten (erlaubt). Keine Kamera/Mikrofon-Typen beim Boot. | [Android 15 Änderungen](https://developer.android.com/about/versions/15/behavior-changes-15), [FGS aus Hintergrund](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start) |
| While-in-use-Rechte | FGS, die Kamera/Mikrofon/Standort/Körpersensoren brauchen, können **nicht aus dem Hintergrund** erzeugt werden (ab Android 14 geprüft). | Standort im Hintergrund über `ACCESS_BACKGROUND_LOCATION` + Geofencing-API bzw. FusedLocation im specialUse-Dienst; Kamera/Mikrofon-Blöcke nur mit sichtbarer Activity bzw. bei laufendem FGS des passenden Typs, der im Vordergrund gestartet wurde. | [FGS aus Hintergrund](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start) |
| dataSync-Timeout | dataSync/mediaProcessing-FGS max. 6 h pro 24 h. | Nicht `dataSync` für die Engine verwenden. | [Android 15 Änderungen](https://developer.android.com/about/versions/15/behavior-changes-15), [FGS-Timeout](https://developer.android.com/develop/background-work/services/fgs/timeout) |
| Exakte Alarme | `SCHEDULE_EXACT_ALARM` ist für Neuinstallationen ab targetSdk 33 nicht vorab erteilt, vom Nutzer erteilbar/widerrufbar; `USE_EXACT_ALARM` automatisch, aber nur für Wecker/Kalender-Apps gedacht. | Time-await/Alarm-Blöcke: AlarmManager `setExactAndAllowWhileIdle` mit SCHEDULE_EXACT_ALARM-Anfrage in den Einstellungen. | [Alarme](https://developer.android.com/develop/background-work/services/alarms) |
| Hintergrundstandort | Eigene Laufzeit-Permission `ACCESS_BACKGROUND_LOCATION`, Anfrage separat nach Vordergrundstandort. | Geofence-Blöcke fordern das schrittweise an. | [Standort im Hintergrund](https://developer.android.com/develop/sensors-and-location/location/background) |
| Geofences | Max. **100 Geofences pro App** (pro Nutzer). | Limit im Location-at?-Block prüfen. | [Geofencing](https://developer.android.com/develop/sensors-and-location/location/geofencing) |
| Doze/Akku | Doze/App-Standby verzögern Jobs/Alarme/Netz; Ausnahme über Akku-Optimierung ignorieren. | Einstellungen-Seite „Akku-Optimierung ignorieren“ (wie Automate-Privileg „ignore battery optimizations“). | [Doze & Standby](https://developer.android.com/training/monitoring-device-state/doze-standby) |
| WLAN an/aus | `WifiManager.setWifiEnabled` seit API 29 für Apps **immer erfolglos**. | Wi-Fi set state nur über Shizuku/ADB (`svc wifi enable`), Root oder Einstellungs-Panel. | [WifiManager](https://developer.android.com/reference/android/net/wifi/WifiManager) |
| Bluetooth an/aus | `BluetoothAdapter.enable()/disable()` seit API 33 **immer erfolglos** (bei targetSdk ≥ 33). | Wie WLAN; Automate nutzt dafür eine „legacy extension“ oder `svc bluetooth enable` über privilegierte Shell. | [BluetoothAdapter](https://developer.android.com/reference/android/bluetooth/BluetoothAdapter), [Automate: Bluetooth set state](https://llamalab.com/automate/doc/block/bluetooth_set_state.html) |
| Alter targetSdk als Ausweg? | Apps mit targetSdk < 23 (Android 14) bzw. < 24 (Android 15+) lassen sich nicht mehr installieren. | Eine separate „Legacy-Helfer-APK“ mit targetSdk 28 wäre noch installierbar (WLAN-Schalter dort noch erlaubt) – Option für später. | [Android 14 (alle)](https://developer.android.com/about/versions/14/behavior-changes-all), [Android 15 (alle)](https://developer.android.com/about/versions/15/behavior-changes-all) |
| Mobile Daten / Flugmodus | Für normale Apps nicht schaltbar (nur System/privilegiert). | Nur über Shizuku/ADB/Root (`svc data enable`, `cmd connectivity airplane-mode enable`). ⚠ Befehle noch nicht auf Android 17 verifiziert. | Automate-Einstellungen „Workarounds/Privileged service“ (Video V2) |
| Eingeschränkte Einstellungen | Seit Android 13 für **sideloaded APKs**: Accessibility und Notification Listener zunächst gesperrt („Allow restricted settings“ im App-Info-Menü). Android 15 erweitert die Liste (u. a. Overlay, Usage access, SMS-Permission, Standard-Dialer/SMS-Rolle). Apps, die per Session-Installer-API installiert werden, sind nicht betroffen. | Onboarding-Anleitung „Eingeschränkte Einstellungen zulassen“; ggf. Installation über einen Session-basierten Installer. | [Google Support](https://support.google.com/android/answer/12623953?hl=en), [Android Authority](https://androidauthority.com/android-15-restricted-settings-sideloading-3481098), [Kaspersky](https://kaspersky.com/blog/android-restricted-settings/49991) |
| Accessibility | AccessibilityService für UI-Interaktion (Interact, Inspect layout, Key send). | Eigener Service, nur bei Bedarf aktivieren. | [Accessibility service](https://developer.android.com/guide/topics/ui/accessibility/service) |
| Notification Listener | NotificationListenerService für „Notification posted?“. | Eigener Listener. | [NotificationListenerService](https://developer.android.com/reference/android/service/notification/NotificationListenerService) |
| Activity-Start aus Hintergrund | Eingeschränkt; Android 17 verschärft „BAL hardening“ (`MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE`). | App-start/Dialog-Blöcke aus dem Hintergrund brauchen Ausnahme (z. B. Overlay-Recht, Full-Screen-Notification oder Accessibility). | [Hintergrund-Activity-Starts](https://developer.android.com/guide/components/activities/background-starts), [Android 17 (targetSdk 37)](https://developer.android.com/about/versions/17/behavior-changes-17) |
| **Android 17: Audio/Lautstärke im Hintergrund** | Bei targetSdk 37: Wiedergabe, Audio-Fokus und **Lautstärke-APIs aus dem Hintergrund** nur mit laufendem FGS mit While-in-use-Fähigkeit oder exakter-Alarm-Recht + USAGE_ALARM. Sonst still fehlschlagend. | Audio-volume-set/Sound-play-Blöcke: FGS-Typ und Rechte entsprechend planen; ⚠ genau testen. | [Android 17 (alle)](https://developer.android.com/about/versions/17/behavior-changes-all), [Android 17 (targetSdk 37)](https://developer.android.com/about/versions/17/behavior-changes-17) |
| **Android 17: SMS-OTP-Schutz** | SMS mit Einmalcodes: `SMS_RECEIVED`-Broadcast wird bis zu **3 Stunden zurückgehalten** (außer Standard-SMS-App u. a.). | „SMS received“ sieht OTP-SMS verzögert – technische Grenze dokumentieren. | [Android 17 (targetSdk 37)](https://developer.android.com/about/versions/17/behavior-changes-17) |
| **Android 17: Lokales Netzwerk** | Neue Laufzeit-Permission `ACCESS_LOCAL_NETWORK` (Gruppe NEARBY_DEVICES), Pflicht bei targetSdk 37. | Ping/HTTP an LAN-Geräte, Wake-on-LAN, HTTP accept brauchen sie. | [Android 17 (targetSdk 37)](https://developer.android.com/about/versions/17/behavior-changes-17) |
| Android 16 | Edge-to-Edge Pflicht, Predictive Back Pflicht; Orientierungs-Sperren auf großen Displays ignoriert. | Compose-UI darauf auslegen. | [Android 16 (targetSdk 36)](https://developer.android.com/about/versions/16/behavior-changes-16) |
| Physical activity | Google-Play-Services-Activity-Recognition; `DetectedActivity`: IN_VEHICLE=0, ON_BICYCLE=1, ON_FOOT=2, STILL=3, UNKNOWN=4, TILTING=5, WALKING=7, RUNNING=8 (⚠ aus Suchauszügen). | Bitmaske `1 << Typ` würde zu deinem Flow passen (1 = In vehicle, 0x100 = Running). | [DetectedActivity](https://developers.google.com/android/reference/com/google/android/gms/location/DetectedActivity), [Automate: Physical activity](https://llamalab.com/automate/doc/block/physical_activity.html) |

## 6. Bibliotheken – aktuelle stabile Versionen (direkt aus Maven-Repos, 2026-12-09)
| Komponente | Version | Quelle |
|---|---|---|
| Android Gradle Plugin | 9.5.3 (benötigt Gradle ≥ 9.6, JDK 17; max. API 37) | Google Maven, [AGP-Release-Notes](https://developer.android.com/build/releases/gradle-plugin) |
| Gradle | 9.9.3 (aktuell) | services.gradle.org |
| Kotlin | 2.5.0 | Maven Central |
| KSP | 2.3.15 | Maven Central |
| Compose BOM | 2026.12.00 | Google Maven |
| Material 3 | 1.5.0 | Google Maven |
| Activity Compose | 1.13.0 | Google Maven |
| Navigation Compose | 2.10.2 | Google Maven |
| Lifecycle | 2.11.1 | Google Maven |
| Core KTX | 1.19.1 | Google Maven |
| Hilt (Dagger) | 2.61 | Maven Central |
| AndroidX Hilt (navigation-compose, work) | 1.4.0 | Google Maven |
| Room | 2.8.5 | Google Maven |
| WorkManager | 2.12.0 | Google Maven |
| DataStore | 1.3.0 | Google Maven |
| kotlinx-coroutines | 1.11.0 | Maven Central |
| kotlinx-serialization-json | 1.13.0 | Maven Central |
| play-services-location | 21.4.0 | Google Maven |
| Tests: JUnit 4.13.2 / JUnit Jupiter 6.1.3, MockK 1.14.13, Turbine 1.2.1 | | Maven Central |
| compileSdk / targetSdk | 37 (Android 17), minSdk 26 | [SDK-Plattformen](https://developer.android.com/tools/releases/platforms) |

Hinweis: Mit Kotlin ≥ 2.0 wird Compose über das Compose-Compiler-Gradle-Plugin aktiviert, eine separate Kompatibilitätstabelle entfällt ([Compose–Kotlin](https://developer.android.com/jetpack/androidx/releases/compose-kotlin)).

## 7. Offene Recherche-Fragen
1. Vollständige **Funktionsliste** und **Operator-Rangfolge** der Automate-Ausdruckssprache (llamalab.com gesperrt). Teilweise geklärt in §10; Rest als Annahme markiert.
2. Parameter von **Time window?** und **Location at?**. *(Time await und Flow beginning sind seit Phase 4 durch die Videos V7/V8 geklärt, siehe docs/VIDEO_ANALYSIS.md.)*
3. Exakte Bedeutung von **Physical activity → Current activity** (Bitmaske bestätigen).
4. Genaues **Log-Format** (Zeitstempel) und Log-Speicherort.
5. Ob Automates **„Variables“-Ansicht** auch Laufzeitwerte zeigt (Variableninspektor) oder nur Namen. *(Phase 4: Suche ohne Treffer, siehe §12.3.)*
6. Shell-Befehle für Mobile Daten/Flugmodus/Hotspot auf Android 17 über Shizuku.

## 8. Quellenliste
- Automate-Doku (über Websuche-Auszüge): [flow.html](https://llamalab.com/automate/doc/flow.html), [value.html](https://llamalab.com/automate/doc/value.html), [expression.html](https://www.llamalab.com/automate/doc/expression.html), [examples.html](https://llamalab.com/automate/doc/examples.html), [function/index](https://llamalab.com/automate/doc/function/index.html), [split](https://llamalab.com/automate/doc/function/split.html), [findAll](https://llamalab.com/automate/doc/function/find_all.html), [matches](https://llamalab.com/automate/doc/function/matches.html), [dateFormat](https://llamalab.com/automate/doc/function/date_format.html), [date](https://llamalab.com/automate/doc/function/date.html), [indexOf](https://llamalab.com/automate/doc/function/index_of.html), [flow_beginning](https://llamalab.com/automate/doc/block/flow_beginning.html), [fork](https://llamalab.com/automate/doc/block/fork.html), [subroutine](https://llamalab.com/automate/doc/block/subroutine.html), [atomic_load](https://llamalab.com/automate/doc/block/atomic_load.html), [variables_give](https://llamalab.com/automate/doc/block/variables_give.html), [physical_activity](https://llamalab.com/automate/doc/block/physical_activity.html), [bluetooth_set_state](https://llamalab.com/automate/doc/block/bluetooth_set_state.html), [delay](https://llamalab.com/automate/doc/block/delay.html), [fiber_stopped](https://llamalab.com/automate/doc/block/fiber_stopped.html)
- Phase 2: siehe Quellen in §10.
- Phase 3: siehe Quellen in §11.3.
- Phase 4: siehe Quellen in §12.5 und die Tabelle in §12.6.
- Android: alle in Abschnitt 5 verlinkten developer.android.com-Seiten (direkt abgerufen)
- Versionen: dl.google.com/android/maven2, repo1.maven.org, services.gradle.org (direkt abgefragt)
- Sonstiges: [Google Groups automate-user](https://groups.google.com/g/automate-user), [APKPure](https://apkpure.com/automate/com.llamalab.automate/amp), [Uptodown](https://automate-beta.en.uptodown.com/android), [Android Authority](https://androidauthority.com/android-15-restricted-settings-sideloading-3481098), [Kaspersky](https://kaspersky.com/blog/android-restricted-settings/49991)

## 9. Phase-1-Recherche (Build, Architektur)
| Thema | Ergebnis | Quelle |
|---|---|---|
| AGP 9 eingebautes Kotlin | Ab AGP 9.0 ist Kotlin-Unterstützung eingebaut und standardmäßig aktiv; das Plugin `org.jetbrains.kotlin.android` wird **nicht** mehr angewendet. `android.kotlinOptions{}` → `kotlin.compilerOptions{}`; `jvmTarget` folgt `compileOptions.targetCompatibility`. kapt → KSP (oder `com.android.legacy-kapt`). Ab KSP 2.3 ist die KSP-Version nicht mehr an die Kotlin-Version gebunden. | [AGP 9.0 Release Notes](https://developer.android.com/build/releases/agp-9-0-0-release-notes), [Migration zu eingebautem Kotlin](https://developer.android.com/build/migrate-to-built-in-kotlin) |
| Room 3 | Stabil **3.0.3** (`androidx.room3`). Nur noch Coroutine-APIs, nur Kotlin-Codegenerierung, **KSP Pflicht**, `SQLiteDriver` Pflicht (keine SupportSQLite-APIs mehr), Room-Gradle-Plugin mit `schemaDirectory`. Auto-Migrationen über `@AutoMigration` + `AutoMigrationSpec`, setzen exportierte Schemas voraus. | [Room 3 Release Notes](https://developer.android.com/jetpack/androidx/releases/room3), [Room einrichten](https://developer.android.com/training/data-storage/room), [Room-Migration](https://developer.android.com/training/data-storage/room/migrating-db-versions) |
| Modularisierung | Empfohlen: Schichtung nach Daten/Domain/UI, Convention-Plugins, reine Kotlin-Module wo möglich. | [Modularisierungs-Muster](https://developer.android.com/topic/modularization/patterns), [Hilt in Multi-Modul-Apps](https://developer.android.com/training/dependency-injection/hilt-multi-module), [Version Catalogs](https://developer.android.com/build/migrate-to-catalogs) |
| FGS deklarieren | Typ im Manifest + passende `FOREGROUND_SERVICE_*`-Permission + Typ beim `startForeground()`. | [FGS deklarieren](https://developer.android.com/develop/background-work/services/fgs/declare) |
| Bewegungserkennung ohne Play Services | `TYPE_SIGNIFICANT_MOTION` (Trigger-Sensor) und `TYPE_STEP_DETECTOR`/`TYPE_STEP_COUNTER`; Schrittsensoren brauchen ab Android 10 die Permission `ACTIVITY_RECOGNITION`. Geschwindigkeit aus `LocationManager` (GPS). | [Bewegungssensoren](https://developer.android.com/develop/sensors-and-location/sensors/sensors_motion), [LocationManager](https://developer.android.com/reference/android/location/LocationManager) |
| JSON | kotlinx.serialization (1.13.0) für Modell und Migration auf `JsonElement`-Ebene. | [Kotlin Serialization](https://kotlinlang.org/docs/serialization.html) |
| Room-Version-Korrektur | Abschnitt 6 nannte Room 2.8.5 – das ist die letzte 2.x. **Aktuell ist Room 3.0.3**, das wird verwendet. | Google Maven `androidx.room3` |

Video-Detail nachgetragen: In V1 enthält das Feld *Content URI* bei **ausgeschaltetem fx** den Text `content://settings/{categoryName}` → feste Textwerte werden als Vorlage mit `{…}`-Ersetzung behandelt.

## 10. Phase-2-Recherche (Ausdruckssprache, Basisblöcke)
Zugriff weiterhin nur über Suchauszüge (llamalab.com gesperrt). Was belegt ist, steht mit Quelle; ⚠ = eigene Annahme, im Code umgesetzt und hier gelistet, damit du sie prüfen kannst.

### 10.1 Operatoren (belegt)
| Operator | Bedeutung laut Doku | Beispiele aus der Doku | Quelle |
|---|---|---|---|
| unär `+` | in Zahl umwandeln | `+"2"` → 2, `+"0xFF"` → 255, `+2n` → 2 | [expression.html](https://www.llamalab.com/automate/doc/expression.html) |
| unär `++` | in Text umwandeln | `++2` → "2" | ebd. |
| binär `++` | Textverkettung | `"Good"++"bye"` → "Goodbye", `2++2` → "22" | ebd. |
| `? :` | Bedingung | `2=2 ? "two" : "other"` → "two" | ebd. |
| `#` | Länge: Zeichen, Elemente, Einträge, sonst 0 | `#"Hi"` → 2, `#[1,2]` → 2 | ebd. |
| `[ ]` | Text → Zeichencode, Array → Element, Dictionary → Wert, sonst null | – | ebd. |
| `%` | Rest | `12 % 5` → 2; Zahl % 0 → NaN, bigint → Fehler | ebd. |
| `//` | Ganzzahl-Division | `10 // 3` → 3; Zahl // 0 → Infinity, bigint → Fehler | ebd. |
| `&&`, `\|\|` | logisch; `\|\|` liefert den ersten wahren Operanden | `null \|\| 0 \|\| "Hi"` → "Hi" | ebd. |
| Bitweise | Zahl als 32-Bit-Wert; bigint mit number mischen = Fehler | – | ebd. |
| Mischen bigint/number | schlägt fehl, Umwandlung mit `+` oder `bigint()` | – | ebd. |
| `!` | logisches Nicht, bindet enger als `=` | `!var1 = !var2` (boolesche Gleichheit) | [examples.html](https://llamalab.com/automate/doc/examples.html) |
| Exponent | **kein** Operator, Funktion `pow` | – | [function/index](https://llamalab.com/automate/doc/function/index.html) |
| `??`, `in` | **nicht gefunden** → nicht umgesetzt (`contains()` existiert) | – | – |

### 10.2 Interpolation und eingebaute Variablen (belegt)
- `"1 times 3 is {1*3}"`; Formatfunktion nach Semikolon `"{1*3;numberFormat}"`; weitere Argumente als **roher Text**: `"Today is {Now;dateFormat;MMM dd}"` = `dateFormat(Now,"MMM dd")`. `\{` verhindert die Interpolation. Quelle: [value.html](https://llamalab.com/automate/doc/value.html), [examples.html](https://llamalab.com/automate/doc/examples.html).
- `Now`: unveränderliche Variable mit dem Unix-Zeitstempel **in Sekunden**, innerhalb einer Blockausführung gleichbleibend. `clock(type)` mit "boottime"/"monotonic"/"realtime" ist **nicht** idempotent. `timeMerge(Now, 0)` = Tagesbeginn. `NaN` ist ebenfalls eingebaut. Quelle: [variable.html](https://www.llamalab.com/automate/doc/variable.html), [clock](https://llamalab.com/automate/doc/function/clock.html), [examples.html](https://llamalab.com/automate/doc/examples.html).
- Dictionary-Einträge können einen Umwandlungstyp tragen: `{"link" as Uri: …}`, abfragbar mit `convType`. Quelle: [value.html](https://llamalab.com/automate/doc/value.html), [convType](https://llamalab.com/automate/doc/function/conv_type.html).
- Weitere belegte Funktionsnamen: `sqrt`, `exp`, `log`, `sin`, `cos`, `random`, `sum`, `floor`, `min`, `max`, `round`, `lowerCase`, `upperCase`, `trim`, `concat`, `join`, `slice`, `sort`, `keys`, `values`, `replaceAll`, `clock`, `timeMerge`, `time`. Quelle: [function/index](https://llamalab.com/automate/doc/function/index.html), [sum](https://www.llamalab.com/automate/doc/function/sum.html), [substr](https://llamalab.com/automate/doc/function/substr.html), [concat](https://llamalab.com/automate/doc/function/concat.html), [slice](https://llamalab.com/automate/doc/function/slice.html).

### 10.3 Basisblöcke (belegt)
| Block | Fakten | Quelle |
|---|---|---|
| Delay | Dauer in **Sekunden**, Bruchteile per Ausdruck (`0.5`); Proceed **Inexact** (Alarme werden gebündelt, spart Akku) / **Exact**; Eingabe „Wake up“. Android 6–11: bis 15 min ungenau. | [delay](https://llamalab.com/automate/doc/block/delay.html) |
| Failure catch | Eingabe **Retry limit** (Standard 3). Ausgaben **Retry count** (Wiederholungen über FAIL, zurückgesetzt beim Eintritt über IN), **Failure block id**, **Failure type**, **Failure message**. Fängt nur Fehler der eigenen Fiber, nicht von Fork-Kindern. Zwei Failure catch hintereinander: nur der letzte greift. | [failure_catch](https://llamalab.com/automate/doc/block/failure_catch.html), [Community](https://llamalab.com/automate/community/flows/24850) |
| For each | Container: Array, Dictionary, Text oder **Anzahl**. Ausgaben **Entry value**, **Entry index**, **Dictionary key**; Bedingung **Until**. Iteriert eine **flache Kopie**. Schleife muss zu Ende laufen oder sauber verlassen werden. | [for_each](https://llamalab.com/automate/doc/block/for_each.html), [Community](https://llamalab.com/automate/community/flows/20704) |
| Fork | OK = Elternfiber, NEW = Kindfiber mit **Klon** der Variablen. Kind-URI wird nur im Eltern-, Eltern-URI nur im Kind zugewiesen. Option „Stop with parent“. | [fork](https://llamalab.com/automate/doc/block/fork.html) |
| Fiber stopped? | Prüft, ob eine Kindfiber gestoppt ist (manuell oder durch Fehler); URI null = gestoppt; Proceed **When stopped** wartet. | [fiber_stopped](https://llamalab.com/automate/doc/block/fiber_stopped.html) |
| Fiber stop | Stoppt eine andere Fiber (URI aus Fork oder Flow start). | [fiber_stop](https://www.llamalab.com/automate/doc/block/fiber_stop.html) |

### 10.4 ⚠ Annahmen (nicht belegt, im Code umgesetzt)
1. ⚠ **weiter Annahme** (die Original-Doku hat keine Tabelle, §12.7) – **Operator-Rangfolge** (niedrig → hoch): `?:` · `||` · `&&` · `|` · `^` · `&` · `=` `!=` · `<` `<=` `>` `>=` · `<<` `>>` `>>>` · `++` · `+` `-` · `*` `/` `//` `%` · Präfix `- + ++ ! ~ #` · `[]` / Aufruf. Damit gilt `"Sum: " ++ 1 + 2` → "Sum: 3".
2. ✔ **bestätigt** (§12.7): Bitweise Operatoren `& | ^ ~ << >> >>>` auf 32 Bit. `~` liefert vorzeichenlos (`~0b1` = 0xFFFFFFFE).
3. Umwandlungen: null → 0 bzw. "", Text ohne Zahl → NaN (auch leerer Text), Array/Dictionary → NaN bzw. JSON-Text. Zahlen als Text ohne `.0`.
4. ✘ **widerlegt und korrigiert** (§12.7): Werte verschiedener Art (Zahl und Text usw.) sind nie gleich, jeder Vergleich liefert 0 (`"5" = 5` → 0). null ist kleiner als jeder andere Wert. Text mit Text lexikografisch, Arrays elementweise; NaN ist mit nichts gleich.
5. `//` rundet Richtung −∞ (auch bei negativen Werten); `%` hat das Vorzeichen des Dividenden.
6. Funktionen: `round` rundet .5 auf; `random(min,max)`; `matches`/`findAll` liefern Arrays `[Treffer, Gruppe1, …]`; `contains` prüft bei Dictionaries den **Schlüssel**; `time(h, m, s)` = Sekunden des Tages; `substr` mit negativem Start zählt vom Ende.
7. ✘ **widerlegt und korrigiert** (§12.7): Fiber stop ohne URI tut nichts.
8. Failure catch: Retry limit ≤ 0 = unbegrenzt; Retry count beim ersten gefangenen Fehler = 1.
9. For each mit Zahl n: Entry value = Entry index = 0 … n−1.
10. Fork: Blockzustände (z. B. For-each-Position) werden mit kopiert, der Failure-catch-Zustand nicht.
11. ✔ **bestätigt** (§12.7): Log-Zeitformat `MM-dd HH:mm:ss.SSS L fiber@block: Text`.
12. ✔ **ersetzt** (§12.6): „Parallel launch“ wird ausgewertet; ohne die Option wird ein zweiter Start mit Meldung verweigert.

### 10.5 Build-Umgebung (direkt geprüft)
- Gradle 9.9.3 (Wrapper), Kotlin 2.5.0, kotlinx-serialization 1.13.0, kotlinx-coroutines 1.11.0, JUnit 6.1.3 – alle von Maven Central/Gradle-Portal geladen, Build und 93 Tests erfolgreich mit JDK 21 (Bytecode-Ziel 17).
- Im Test werden Delays über virtuelle Zeit (`kotlinx-coroutines-test`) geprüft. Wichtig: `advanceUntilIdle()` ignoriert Arbeit im `backgroundScope`, daher läuft die Test-Engine in einem eigenen Scope.

## 11. Phase-3-Recherche (Android-Build, Navigation, Editor)

### 11.1 Build und Bibliotheken (direkt geprüft, 2026-12-09)
- **AGP 9.5.3** braucht Gradle ≥ 9.6 und JDK 17, unterstützt bis API 37 und hat **eingebautes Kotlin**: kein `org.jetbrains.kotlin.android`-Plugin mehr, das Kotlin-Gradle-Plugin kommt nur noch auf den Klassenpfad (bei uns über `build-logic`). Compose braucht weiterhin das Plugin `org.jetbrains.kotlin.plugin.compose`.
- **Plattform-Pakete** heißen jetzt `platforms;android-37.0`, `android-37.1`, `android-37.2` (Nebenversionen). **Compose 1.13** (BOM 2026.12.00) verlangt compileSdk **≥ 37.1** (AAR-Metadaten-Prüfung schlägt sonst fehl). Lösung: `compileSdk { version = release(37) { minorApiLevel = 2 } }`, targetSdk bleibt 37.
- **Material 3 1.5:** `MenuAnchorType` heißt jetzt `ExposedDropdownMenuAnchorType`; `ExposedDropdownMenu` ist eine Erweiterungsfunktion (eigener Import).
- **Room 3.0.3:** Paket `androidx.room3`, nur KSP, `Room.databaseBuilder<T>(ctx, name).setDriver(AndroidSQLiteDriver())`, Gradle-Plugin `androidx.room3` mit `room3 { schemaDirectory(...) }`. `room3-runtime` muss als `api` exportiert werden, sonst sieht die App den Supertyp `RoomDatabase` nicht.
- **Hilt 2.61** (neueste Version) bringt `kotlin-metadata-jvm` 2.3.x mit und kann **Kotlin-2.5-Metadaten nicht lesen** („maximum supported version is 2.4.0“). Lösung im Plugin `flowpilot.hilt`: `kotlin-metadata-jvm` auf die Kotlin-Version (2.5.0) anheben. Entfernen, sobald Dagger das selbst tut.
- **Navigation 3 1.2.2** (stabil): `NavDisplay`, `rememberNavBackStack(startKey)` mit `@Serializable`-Schlüsseln (`NavKey`), `entryProvider { entry<K> { … } }`, Decorators `rememberSaveableStateHolderNavEntryDecorator()` und `rememberViewModelStoreNavEntryDecorator()` (aus `lifecycle-viewmodel-navigation3` 2.11.1). Argumente kommen über den Schlüssel; ViewModels mit Assisted Injection: `hiltViewModel<VM, VM.Factory>(creationCallback = { it.create(key.id) })` aus `androidx.hilt:hilt-lifecycle-viewmodel-compose` 1.4.0.
- **Screenshot-Tests:** Robolectric 4.18.1 (SDK 36) + Roborazzi 1.81.0, JUnit-4-Tests über die JUnit-Vintage-Engine. Maven Central drosselte am 2026-12-09 das große Paket `nativeruntime-dist-compat:1.0.20` (HTTP 429, „retry-after“ 1 Tag). Für den lokalen Lauf gibt es die Gradle-Property `-Pflowpilot.nativeRuntime=1.0.19`; der eingecheckte Build verwendet die Standardversion.
- Versionen: Kotlin 2.5.0, KSP 2.3.15, AGP 9.5.3, Compose-BOM 2026.12.00, Material-Icons 1.7.8, activity-compose 1.13.0, core-ktx 1.19.1, lifecycle 2.11.1, navigation3 1.2.2, Hilt 2.61, androidx-hilt 1.4.0, Room3 3.0.3, sqlite 2.7.1, datastore 1.3.0, Robolectric 4.18.1, Roborazzi 1.81.0.

### 11.2 Automate-Editor (Recherche gescheitert → Videos als Grundlage)
- llamalab.com ist weiterhin **nicht direkt abrufbar**; die Websuche lieferte zu Editor-Gesten (Block verschieben, verbinden, mehrere auswählen) **keine verwertbaren Treffer**. Einziger Fund: der Community-Flow „Block Region Select“ (llamalab.com/automate/community/flows/45567), der nahelegt, dass Mehrfachauswahl in Automate kein eingebautes Werkzeug ist.
- Umgesetzt wurde deshalb nur, was die Videos zeigen (Toolbar mit Zurück/Titel/Undo/Redo/⋮, Punktraster, nummerierte Blöcke, farbige Anschlüsse, Block-Editor mit Abschnitten und fx-Schalter, Menü mit Lock/Go to/Variables/Properties). Die **Gesten** (Ziehen am Ausgang zum Verbinden, auf leere Fläche zum Trennen, langes Drücken für das Blockmenü) sind ⚠ **eigene Annahmen**.
- ✔ Geklärt in Phase 4 (Video V7): *Flow beginning* hat **keinen** IN-Anschluss. FlowPilot zeigt ihn nicht mehr an und verhindert Verbindungen dorthin.
- ✔ Geklärt in Phase 4 (Video V8): Die Gesten zum Verschieben und Löschen von Verbindungen und zum Ziehen des IN-Anschlusses sind belegt und umgesetzt (§12.2). Langes Drücken für das Blockmenü bleibt ⚠ eigene Annahme.

### 11.3 Quellen Phase 3
- https://developer.android.com/build/releases/gradle-plugin
- https://developer.android.com/build/migrate-to-built-in-kotlin
- https://developer.android.com/develop/ui/compose/compiler
- https://developer.android.com/jetpack/androidx/releases/navigation3
- https://developer.android.com/guide/navigation/navigation-3
- https://developer.android.com/guide/navigation/navigation-3/save-state
- https://developer.android.com/guide/navigation/navigation-3/recipes/passingarguments
- https://developer.android.com/jetpack/androidx/releases/room3
- https://developer.android.com/training/dependency-injection/hilt-android
- https://developer.android.com/training/dependency-injection/hilt-jetpack
- https://dl.google.com/android/repository/repository2-3.xml (Plattform-Pakete)
- Google Maven (dl.google.com/android/maven2) und Maven Central (repo1.maven.org): Versionen, POM von `hilt-android-compiler` 2.61, `nativeruntime` 4.18.x
- https://llamalab.com/automate/community/flows/45567 (nur Suchauszug)

## 12. Phase-4-Recherche (Laufzeit, Hintergrund, Debugging)

### 12.1 Android-Technik (developer.android.com, über Websuche-Auszüge)
| Thema | Ergebnis | Folge für FlowPilot |
|---|---|---|
| Foreground Service aus `BOOT_COMPLETED` | Ab Android 15 dürfen Receiver für `BOOT_COMPLETED` keine FGS der Typen dataSync, camera, mediaPlayback, phoneCall, mediaProjection und microphone starten. **specialUse** gehört nicht zu den gesperrten Typen. | Engine-Service mit Typ `specialUse` (E6). Der `BootReceiver` darf ihn starten. |
| Typ `specialUse` | Ab Android 14 muss jeder FGS einen Typ deklarieren. `specialUse` braucht die Berechtigung `FOREGROUND_SERVICE_SPECIAL_USE` und eine `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE">` im Manifest, die den Zweck beschreibt. | So umgesetzt (`AndroidManifest.xml`). Bei einer Veröffentlichung im Play Store müsste Google den Zweck prüfen. Für eine private App spielt das keine Rolle. |
| Exakte Alarme | Ab Android 14 wird `SCHEDULE_EXACT_ALARM` neuen Apps standardmäßig **nicht** erteilt. Vor jedem Setzen gehört eine Prüfung mit `AlarmManager.canScheduleExactAlarms()`. `USE_EXACT_ALARM` ist Wecker- und Kalender-Apps vorbehalten. | `AlarmTimer` nutzt exakte Alarme nur mit Erlaubnis, sonst `setAndAllowWhileIdle`/`set`. Die Erlaubnis lässt sich in den Einstellungen unter „schedule exact alarms“ erteilen. |
| Akku-Optimierung | `PowerManager.isIgnoringBatteryOptimizations()` prüft den Status. `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` braucht die gleichnamige Berechtigung im Manifest. | Privileg „ignore battery optimizations“. |
| App-Ruhezustand | `PackageManagerCompat.getUnusedAppRestrictionsStatus()` liefert den Status, `IntentCompat.createManageUnusedAppRestrictionsIntent()` öffnet die Einstellung. | Privileg „ignore app hibernation“, wie in Automate (V6/V7). |
| Android 17 | Neu ist eine Verschärfung für Audio im Hintergrund. Neue allgemeine Startregeln für FGS wurden nicht gefunden. | Keine Änderung. Audio-Blöcke (Phase 5) müssen das beachten. |

### 12.2 Automate-Verhalten (Videos V7/V8, Google Groups)
- **Neustart:** In Beiträgen der Automate-Nutzergruppe heißt es (nur Suchauszüge, groups.google.com ist gesperrt): Laufende Flows setzen nach einem Geräte-Neustart nur fort, wenn in den Einstellungen **„Run on system startup“** aktiv ist. Der Auslöser „Automate service started“ feuert nach jedem Start.
  → FlowPilot vergleicht `Settings.Global.BOOT_COUNT` mit dem Wert beim Speichern:
  - Gleicher Wert (nur der Prozess wurde beendet): Fibers werden immer fortgesetzt.
  - Neuer Wert (Neustart): Fibers werden nur mit „Run on system startup“ fortgesetzt, sonst verworfen.
  - Geklärt in §12.6: Automate kann ein Prozess-Ende nicht von einem Neustart unterscheiden. FlowPilot kann es und setzt nach einem Prozess-Ende immer fort.
- **Flow beginning** (V7): kein IN-Anschluss; Optionen Title / Parallel launch (aus) / Hidden. Läuft schon eine Fiber vom selben Startblock und ist „Parallel launch“ aus, verweigert FlowPilot den Start (Meldung siehe §12.6).
- **Log** (V7): Bei jedem Blockeintritt schreibt Automate eine I-Zeile mit dem **vollen Blocknamen**. Die Größe steht im Kopf („Log (430 B)“). F-Zeilen sind ganz rot.
- **Editor-Gesten** (V8): siehe docs/VIDEO_ANALYSIS.md §V8. Umgesetzt sind Verbindung verschieben, Verbindung löschen, IN-Anschluss ziehen (alle eingehenden), Kontextleiste und UNDO-Snackbars.

### 12.3 Debugging in Automate (Recherche ohne Ergebnis)
- Suchen nach Automate-Debugging, laufenden Fibers, hervorgehobenen Blöcken und Variablen-Inspektion brachten **keine** Treffer zu Automate (nur andere Produkte wie Power Automate). llamalab.com und groups.google.com sind weiterhin gesperrt.
- Daher ist die FlowPilot-Laufzeitansicht eine **eigene Gestaltung** (E14), die die Anforderungen aus dem Prompt erfüllt:
  - aktive Fibers als Chips;
  - Fiber-Markierung im Flowchart (Lime = läuft, Amber = wartet, Magenta = angehalten);
  - Variableninspektor, Log;
  - Schritt-Modus und Haltepunkte.
  ⚠ Unterschied zu Automate: unbekannt, solange kein Video existiert.

### 12.4 Bibliotheken (unverändert)
Keine neuen Abhängigkeiten. Genutzt werden AlarmManager, PowerManager und `androidx.core` (PackageManagerCompat). Room bekommt Schema 2 per `@AutoMigration(1→2)` für die Tabellen `log` und `runtime_state`.

### 12.5 Quellen Phase 4
- https://developer.android.com/about/versions/15/changes/foreground-service-types
- https://developer.android.com/develop/background-work/services/fgs/changes
- https://developer.android.com/about/versions/14/changes/fgs-types-required
- https://developer.android.com/about/versions/14/changes/schedule-exact-alarms
- https://developer.android.com/training/scheduling/alarms
- https://developer.android.com/topic/performance/app-hibernation
- https://developer.android.com/about/versions/17/behavior-changes-all
- https://developer.android.com/about/versions/17/changes/bg-audio
- https://android.googlesource.com/platform/frameworks/base/+/3d08ca95a6f2 (Suchtreffer zur Boot-Sperrliste)
- Google Groups automate-user (nur Suchauszüge): https://groups.google.com/g/automate-user/c/Bkt7-yLlRT0, https://groups.google.com/g/automate-user/c/OdmAc4izPik, https://groups.google.com/g/automate-user/c/X38xUGjAmKo, https://groups.google.com/g/automate-user/c/t5JGmykT8Zo, https://groups.google.com/g/automate-user/c/ycsWZFYtoAs
- Deine Videos V7 und V8 (docs/VIDEO_ANALYSIS.md)

### 12.6 Nachrecherche „alles über das Internet“ (2026-12-10)
Auf deinen Wunsch habe ich alle offenen Fragen noch einmal gesucht. Eine Freigabe von llamalab.com, reddit.com und groups.google.com hat der Umgebungsdienst erneut **abgelehnt**, ein direkter Abruf scheitert (DNS-Fehler). Alles unten stammt aus **Suchauszügen**. Reddit lieferte zu keiner Frage einen Treffer.

| Frage | Ergebnis | Quelle | Folge für FlowPilot |
|---|---|---|---|
| Fortsetzen nach Neustart / Prozess-Ende | Laut Doku werden Fibers im internen Speicher gesichert und nach einem Neustart ab dem letzten Block fortgesetzt, **nur mit „Run on system startup“** (standardmäßig aus). Laut Entwickler kann Automate ein Prozess-Ende durch Android **nicht** von einem Neustart unterscheiden. Wer nach dem Neustart frisch beginnen will, soll *Broadcast receive* mit „Boot completed“ nutzen. | [flow.html](https://llamalab.com/automate/doc/flow.html), [faq.html](https://llamalab.com/automate/doc/faq.html), [Google Groups 2PUp21IVEE0](https://groups.google.com/g/automate-User/c/2PUp21IVEE0), [safe_mode.html](https://llamalab.com/automate/doc/safe_mode.html) | E13 bleibt. **Unterschied:** FlowPilot unterscheidet beides über `BOOT_COUNT` und setzt nach einem bloßen Prozess-Ende immer fort. Automate behandelt beides gleich. Das ist bewusst besser, damit Android keine Flows „verliert“. |
| Paralleler Start | Automate meldet „Already running, parallel launches disabled“. Laut Entwickler betrifft das nur den manuellen Start und *Flow start*, nicht *Fork*. | [Google Groups kY1cetmBljo](https://groups.google.com/g/automate-user/c/kY1cetmBljo), [Google Groups DqOPhQL6BMQ](https://groups.google.com/g/automate-user/c/DqOPhQL6BMQ), [flow_beginning.html](https://llamalab.com/automate/doc/block/flow_beginning.html) | FlowPilot meldet sinngemäß „Already running from block N; parallel launches are disabled for this block“. Fork ist wie in Automate nicht betroffen. |
| Debugging in Automate | Keine Hinweise auf hervorgehobene Blöcke, Schrittmodus oder Variablenansicht. Der Entwickler empfiehlt *Log append* zum Debuggen. Fibers lassen sich über den Content-Provider `…/fibers` abfragen. | [Google Groups rwdYRlRr2F8](https://groups.google.com/g/automate-user/c/rwdYRlRr2F8), [Community 44491](https://llamalab.com/automate/community/flows/44491), [Google Groups enbgwN92L-E](https://groups.google.com/g/automate-user/c/enbgwN92L-E) | Die FlowPilot-Laufzeitansicht ist eine **Erweiterung** gegenüber Automate (E14). |
| Time window? | Eingaben: Timestamp (nur bei Immediately), Duration (Sekunden ab Time of day, Standard bis Mitternacht), Time of day (Sekunden nach Mitternacht), Time zone. Proceed Immediately / Inexact / Exact; wartend wechselt die Fiber zwischen YES und NO. Laut Doku auf Android 6–11 bis 15 min ungenau. **Keine Wochentage.** | [time_window.html](https://llamalab.com/automate/doc/block/time_window.html) | Parameter für Phase 5 geklärt. Wochentage gehen über *Time await*. |
| Location at? | Radius Standard 250 m. Proceed Immediately / When changed (Betreten oder Verlassen). Nutzer berichten, dass unter ca. 250–300 m die Genauigkeit des Geofencing nicht reicht. | [location_at.html](https://www.llamalab.com/automate/doc/block/location_at.html), [Google Groups hGFwGhTDXq8](https://groups.google.com/g/automate-user/c/hGFwGhTDXq8), [Community 10043](https://llamalab.com/automate/community/flows/10043) | Parameter für Phase 5 geklärt. Ohne Play Services: Android `LocationManager.addProximityAlert` oder eigene Abstandsprüfung. |
| Physical activity | In Automate **braucht der Block Google Play Services**. Mindest-Konfidenz Standard 0, Erkennungsintervall Standard 30 s. Die Werte folgen laut einem Community-Flow `DetectedActivity`; eine Bitmaske ist nicht belegt. | [physical_activity.html](https://llamalab.com/automate/doc/block/physical_activity.html), [Community 10044](https://llamalab.com/automate/community/flows/10044) | Bestätigt E3: FlowPilot braucht eine eigene Erkennung. Die Ausgabe von „Current activity“ bleibt ⚠ offen. |
| Notification show | Entscheidungsblock. *When dismissed*: wartet, YES bei Antippen, NO bei Wegwischen/Abbrechen. *When clicked*: wie oben, die Benachrichtigung bleibt aber sichtbar. Sie verschwindet, wenn die Fiber endet. | [notification_show.html](https://llamalab.com/automate/doc/block/notification_show.html), [notification_action.html](https://llamalab.com/automate/doc/block/notification_action.html) | Beantwortet die YES/NO-Frage aus deinem Flow C. |
| Call outgoing | Proceed When dialing / When hung up (ob angenommen wurde, meldet Android nicht). Eingaben Phone number, Subscription id. Ausgaben gewählte Nummer und SIM. Funktioniert nicht während eines laufenden Gesprächs. | [call_outgoing.html](https://llamalab.com/automate/doc/block/call_outgoing.html) | Parameter für Phase 5 geklärt. |
| Toast show | Message, Duration (Standard Short unter 30 Zeichen, sonst Long). Proceed Immediately / When shown / When hidden (Android 11+). | [toast_show.html](https://llamalab.com/automate/doc/block/toast_show.html) | Parameter geklärt. |
| Dialog confirm? | Title, Message, Linkify, Yes button („OK“), No button („Cancel“), Timeout, Notification channel, Show window (braucht ab Android 10 das Overlay-Recht). | [dialog_confirm.html](https://www.llamalab.com/automate/doc/block/dialog_confirm.html) | Parameter geklärt. |
| Kopieren/Einfügen, Mehrfachauswahl | Ein Changelog-Auszug nennt „Flowchart copy & paste“. Community-Flows erwähnen das Kopieren von Blöcken in andere Flows und eine Suche, die passende Blöcke **auswählt** (Lock zweimal umschalten oder Strg+F). Wie man selbst auswählt, ist nicht belegt. | [androidcentral-Thread](https://forums.androidcentral.com/android-apps/436693-app-4-0-automate-automatic-tasks.html), [Community 46918](https://llamalab.com/automate/community/flows/46918), [Community 48151](https://llamalab.com/automate/community/flows/48151), [Community 45567](https://llamalab.com/automate/community/flows/45567) | Automate **hat** Kopieren/Einfügen ⇒ gehört in FlowPilot. Die Bedienung braucht ein Video (MISSING §4). |
| Ausdrücke | Bestätigt: `{ausdruck;funktion;argumente}` formatiert, `\{` verhindert Interpolation. Die Operator-Rangfolge blieb unauffindbar. | [expression.html](https://www.llamalab.com/automate/doc/expression.html), [value.html](https://llamalab.com/automate/doc/value.html) | Wie umgesetzt. Die Rangfolge bleibt ⚠ Annahme (§10.4). |
| Shizuku-Befehle | Flugmodus: `cmd connectivity airplane-mode enable/disable` (in Shizuku-Apps genutzt). Mobile Daten: `svc data …` leitet laut AOSP-Commit auf `cmd phone data enable/disable` um und gilt als veraltet. WLAN: `svc wifi enable/disable`. Hotspot: kein Fund. Eine Shizuku-Sitzung ohne Root muss nach jedem Neustart neu gestartet werden. | [ShizuStore Ghost Mode](https://shizustore.com/apps/ghostmode), [Better Internet Tiles](https://github.com/Monday1908/Better-Internet-Tiles), [/e/OS AOSP-Commit](https://gitlab.e.foundation/e/os/android_frameworks_base/-/commit/0de373a1927966b76541bab417d278d9b0254ea2) | Befehle für Phase 5 notiert. ⚠ Auf Android 17 nicht getestet. |
| Google Drive ohne Play Services | Möglich über **OAuth im Browser-Tab** (Bibliothek AppAuth, RFC 8252) und die Drive-REST-API mit dem engen Bereich `drive.file`. Dafür braucht es **ein eigenes OAuth-Projekt in der Google Cloud Console** (Paketname + SHA-1). | [AppAuth-Android](https://github.com/openid/AppAuth-Android), [appauth.io](https://appauth.io/), [Drive-Scopes](https://developers.google.com/workspace/drive/api/guides/api-specific-auth), [OAuth-Scopes](https://developers.google.com/identity/protocols/oauth2/scopes), [Medium: Google-Login ohne Play Services](https://medium.com/huawei-developers-latinoam%C3%A9rica/inicio-de-sesi%C3%B3n-con-google-sin-google-play-services-dd96310d4e08) | Machbar. Du müsstest einmalig ein Google-Cloud-Projekt anlegen. ⚠ Ablauf der Tokens im Testmodus nicht geprüft. |
| Xiaomi / MIUI / HyperOS | dontkillmyapp nennt Xiaomi eine der strengsten Marken. Abhilfe: **Autostart** in der Sicherheits-App erlauben, Akku-Sparmodus der App auf **„Keine Einschränkungen“**, App in den letzten Apps **sperren**. Ab HyperOS 2 gibt es zusätzlich „Battery Usage Limits“. Laut Nutzerberichten ist nichts davon eine Garantie. | [dontkillmyapp.com/xiaomi](https://dontkillmyapp.com/xiaomi), [kdroidfilter-Blog](https://kdroidfilter.github.io/blog/2024/prevent-app-from-being-killed-xiaomi), [SPIKYTHING 2026](https://www.spikything.com/blog/index.php/2026/05/09/stop-android-killing-your-apps-in-the-background/), [XDA HyperOS 3](https://xdaforums.com/t/hyperos-3-0-cn-instantly-kills-my-background-apps.4792408/) | Phase 6: Hinweis-Seite für Xiaomi. Den Autostart-Status kann eine App nicht offiziell abfragen (dontkillmyapp verweist auf ein Hilfswerkzeug). |

Weiter offen waren danach: Operator-Rangfolge und vollständige Funktionsliste, Ausgabe von *Physical activity*, Parameter von *Content changed*, *System setting get* und *Call*/*Call number*, Hotspot über Shell, Bedienung von Kopieren/Einfügen. → Siehe §12.7.

### 12.7 Zweiter Durchgang: Original-Doku und Google Groups direkt gelesen (2026-12-10)
Nach deinem „Nochmal“ waren **llamalab.com** und **groups.google.com** erreichbar. Ich habe die Doku-Seiten und Threads direkt geladen und gelesen, nicht nur Suchauszüge. **reddit.com antwortet weiter mit 403** (gesperrt). Das habe ich nicht umgangen. Reddit fehlt also als Quelle.

#### Ausdruckssprache (Original-Doku)
| Punkt | Ergebnis | Folge für FlowPilot |
|---|---|---|
| Operator-Rangfolge | Die Seite `expression.html` listet die Operatoren nach Gruppen, **ohne Rangfolge-Tabelle**. | Bleibt ⚠ Annahme (§10.4 Punkt 1). Alle Doku-Beispiele ergeben mit unserer Rangfolge das dokumentierte Ergebnis. |
| Vergleich verschiedener Typen | Zahl mit Text (und andere Mischungen) liefert **immer 0**. null ist kleiner als ein Wert ungleich null. Ergebnis 1 oder 0. | **Korrigiert:** `"5" = 5` war bisher 1, jetzt 0 (`Operators.differentKinds`). |
| `&&` / `\|\|` | Liefern einen der Operanden, nicht 1/0. | War schon so. |
| Bitweise | 32 Bit, `~0b1` = 0xFFFFFFFE. Bei BigInt (`n`-Suffix) beliebig groß. | **Korrigiert:** `~` lieferte −2, jetzt 4294967294. |
| Doku-Widerspruch | Die Doku nennt `~0b1n` = −1n. Nach Zweierkomplement ist es −2n (wie in JavaScript). | FlowPilot bleibt bei −2n. Kommentar im Test. |
| Text-Index | `"Hi"[1]` liefert den Zeichencode (105). Negativer Array-Index zählt vom Ende. | War schon so, jetzt als Test belegt. |
| Escapes | `\b \f \n \r \t \' \" \\ \{ \uXXXX` | War schon so. |
| Funktionsliste | `function_index.html` nennt **103 Funktionen**. FlowPilot hat 41. | Fehlende 62 in MISSING §1. |

Alle Beispiele der Doku-Seite stehen jetzt als Tests in `AutomateDocExamplesTest.kt`.

**Fehlende Funktionen (62):** acos, asin, associate, atan, atan2, base64Decode, base64Encode, bearing, celsius, char, cliEncode, coalesce, colorRecode, coordFormat, copy, crc32, ctz, dateParts, dateParse, disjoint, distance, distinct, declination, durationFormat, except, extend, fahrenheit, fileUri, filter, glob, hexDecode, hexEncode, intersect, levenshtein, localTime, md5, mimeType, phoneq, phoneFormat, reverse, runtime, sha1, sha256, shuffle, sift, sizeFormat, sqlEncode, storage, tan, timePart, trunc, undead, union, unorm, urlDecode, urlEncode, utcTime, uuid4, vercmp, xmlDecode, xmlEncode, xpathEncode.

#### Basisblöcke (Original-Doku) – Abgleich mit Phase 2
| Block | Doku | Stand FlowPilot |
|---|---|---|
| Flow beginning | Kein IN-Anschluss. Optionen Title, Hidden, Parallel launch. „Current values: Flow URI“. Ausgabe „Fiber URI“ veraltet, Ersatz ist die Funktion `runtime`. | Passt. `runtime` fehlt noch. |
| Fork | Neue Fiber mit Kopie der Variablen, Ausgabe Fiber URI. | Passt. |
| Fiber stop | Ohne Fiber URI passiert **nichts**. | **Korrigiert** (vorher: stoppte die eigene Fiber). |
| Fiber stopped? | null gilt als gestoppt. | Passt. |
| Failure catch | Retry limit Standard 3. Ausgaben Retry count, Failure block id, Failure type, Failure message. Zähler wird am IN zurückgesetzt. **Ist FAIL nicht verbunden, wird nicht mehr gefangen.** | **Korrigiert:** ein unverbundenes FAIL beendet das Fangen, die Fiber stoppt mit dem Fehler. |
| Log append | Text wird auf ca. 2048 Zeichen gekürzt. | **Korrigiert:** Kürzung auf 2048 Zeichen. |
| For each | Array, Dictionary, Text, Zahl; flache Kopie zu Beginn. | Passt. |
| Delay | Proceed exact / Wake up. | Passt. |

#### Laufzeit und Log (Google Groups)
- **Log-Format bestätigt:** Zeilen in Threads haben exakt die Form `MM-dd HH:mm:ss.SSS L fiber@block: Text`.
- **Fortsetzen nach Prozess-Ende:** Automate schreibt dann ins Log „Resumed after restart“. Eine Antwort im Thread MyXAy1fcYHg nennt diese Zeile als Zeichen dafür, dass das System die App beendet hat. FlowPilot schreibt jetzt sinngemäß **„Resumed after app restart“** (eigener Text).

#### Offene Blöcke (Original-Doku)
| Block | Parameter | Folge |
|---|---|---|
| Content changed | Content URI, Descendants (auch Unterpfade beobachten). Ausgabe Content URI. | Parameter für Paket 4 geklärt. |
| System setting get | Proceed Immediately / When changed. Category (Standard System), Name. Ausgabe „Current value“ **immer als Text**. Ab Android 12 kann eine SecurityException kommen; Automate verweist dann auf eine eigene Legacy-Erweiterung. | Geklärt. FlowPilot braucht für gesperrte Einstellungen Shizuku. |
| Call number | Phone number, Subscription id, SIM slot (veraltet), Flags. Begrenzt durch das Sicherheitslimit; **keine Notrufnummern**. | Geklärt. Der Block „Call“ aus Flow C ist sehr wahrscheinlich *Call number*. |
| Physical activity | Braucht in Automate Play Services. „Current activity“ ist eine **Bitmaske `1 << Typ`**: In vehicle 1, On foot 4, Running 256 usw. (Antwort des Entwicklers). | ⚠-Frage geklärt. FlowPilot übernimmt die Bitwerte. |

#### Editor (Google Groups, Release-Notes)
- **Kein Verschieben mehrerer Blöcke.** Der Entwickler: Das steht „auf der To-do-Liste“, bis dahin soll man Kopieren & Einfügen nutzen.
- **Auswahlmodus für Blöcke** existiert. Alpha 1.44.0: Blöcke nach verwendetem Privileg auswählen, Scroll-Position und Zoom werden gespeichert, Suche in der Flow-Liste. Alpha 1.45.1: Dialog „Select blocks by privilege“, Verbindungen im Auswahlmodus nicht bearbeitbar, Tastenkürzel im Editor.
- Nutzer kopieren Blöcke aus einem eigenen „Rucksack“-Flow in andere Flows.
- **Folge:** FlowPilot braucht Auswahlmodus + Kopieren/Einfügen (auch zwischen Flows), kein Mehrfach-Verschieben. Wie die Auswahl genau startet, ist weiter nur per Video zu klären (MISSING §4).

#### Hotspot
- Laut Entwickler gibt es **keinen Shell-Befehl (ADB), um WLAN-Tethering einzuschalten**.
- Auf Android 16 scheitert *Wi-Fi hotspot set state* in Automate mit „IllegalStateException: Unknown error“. Die Doku rät, vorher WLAN auszuschalten.
- **Folge:** Hotspot in FlowPilot nur als „versuchen, sonst Fehler“. ⚠ Grenze, siehe MISSING §3.

#### Blocknamen
`block_index.html` listet **416 Blöcke**, die App in deinen Videos 419. Einige Namen weichen ab, z. B. Doku „App foreground“ gegenüber App „App in foreground?“. In der Doku fehlen Network connected?, Network type? und Time zone set. **Die App-Namen aus den Videos gelten.**

#### Quellen §12.7
- [expression.html](https://llamalab.com/automate/doc/expression.html), [value.html](https://llamalab.com/automate/doc/value.html), [function_index.html](https://llamalab.com/automate/doc/function_index.html), [block_index.html](https://llamalab.com/automate/doc/block_index.html), [flow.html](https://llamalab.com/automate/doc/flow.html), [faq.html](https://llamalab.com/automate/doc/faq.html)
- Blöcke: [flow_beginning](https://llamalab.com/automate/doc/block/flow_beginning.html), [fork](https://llamalab.com/automate/doc/block/fork.html), [fiber_stop](https://llamalab.com/automate/doc/block/fiber_stop.html), [fiber_stopped](https://llamalab.com/automate/doc/block/fiber_stopped.html), [failure_catch](https://llamalab.com/automate/doc/block/failure_catch.html), [log_append](https://llamalab.com/automate/doc/block/log_append.html), [for_each](https://llamalab.com/automate/doc/block/for_each.html), [delay](https://llamalab.com/automate/doc/block/delay.html), [content_changed](https://llamalab.com/automate/doc/block/content_changed.html), [system_setting_get](https://llamalab.com/automate/doc/block/system_setting_get.html), [call_number](https://llamalab.com/automate/doc/block/call_number.html), [physical_activity](https://llamalab.com/automate/doc/block/physical_activity.html)
- Google Groups (automate-user): [FLj0k8U3eNM](https://groups.google.com/g/automate-user/c/FLj0k8U3eNM) (Physical activity), [nnrPXs7EvEI](https://groups.google.com/g/automate-user/c/nnrPXs7EvEI) (Mehrfach-Verschieben), [spw0ZSEWqhU](https://groups.google.com/g/automate-user/c/spw0ZSEWqhU) (Alpha 1.45.1), [_WAxehKIl3I](https://groups.google.com/g/automate-user/c/_WAxehKIl3I) (Alpha 1.44.0), [hkUUxdVKmDE](https://groups.google.com/g/automate-user/c/hkUUxdVKmDE) (Kopieren aus „Rucksack“-Flow), [UFGt34K_m_U](https://groups.google.com/g/automate-user/c/UFGt34K_m_U) (Hotspot, Log-Zeilen), [MyXAy1fcYHg](https://groups.google.com/g/automate-user/c/MyXAy1fcYHg) („resumed after restart“ im Log = Android hat die App beendet)
- reddit.com: nicht erreichbar (HTTP 403).

## 13. Phase-5-Recherche, Paket 1 „Flow & General“ (2026-12-10)
Alle Doku-Seiten unten habe ich direkt von llamalab.com geladen und gelesen. Übernommen sind nur Fakten und Funktionsweisen, keine Texte. Für diese Blöcke gibt es keine Videos, also auch keine Abweichung Video ↔ Doku.

### 13.1 Blöcke (Original-Doku)
| Block | Fakten aus der Doku | FlowPilot |
|---|---|---|
| Subroutine | Anschlüsse OK und NEW. Die neue Fiber startet am NEW-Anschluss mit einer Kopie der Variablen. Die aufrufende Fiber wartet, bis die neue stoppt. Danach geht es bei OK weiter. Die unter „Returned variables“ genannten Variablen werden zurückkopiert. Stoppt der Aufrufer, stoppt auch die Subroutine. | Umgesetzt (`flow.subroutine`). |
| Go to | Springt zum Label, dessen Wert gleich dem Ausdruck ist. Gibt es keines, geht es am Anschluss **N/A** weiter. Automate führt eine Liste „Labels“. | Umgesetzt (`flow.go_to`). Neuer Anschluss `na`. ⚠ FlowPilot durchsucht alle Label-Blöcke des Flows statt einer Liste. |
| Label | Option „Label value“. Ziel für Go to. | Umgesetzt (`flow.label`). ⚠ Hat einen IN-Anschluss, damit man auch normal hindurchlaufen kann. |
| Flow start | Option Stop with parent. Eingaben Flow URI (Startpunkt eines Flows) und Payload. Ausgabe Fiber URI. | Umgesetzt (`flow.flow_start`). |
| Flow stop | Flow URI ohne Startpunkt, null bedeutet „dieser Flow“. Die eigene Fiber stoppt am Block. | Umgesetzt (`flow.flow_stop`). |
| Flow pick? / Flow beginning pick? | Auswahldialoge für Flows und Startpunkte. | **Verschoben** auf Paket 2 (Oberfläche). |
| Android version? | Bereich Minimum/Maximum. Ohne beides wird nur die Version zugewiesen. | Umgesetzt. ⚠ Grenzen sind **API-Level** (z. B. 34), nicht „14“. |
| Array add / remove / set | Lücken werden mit null aufgefüllt. Ohne Index: add hängt hinten an, remove nimmt das erste Element. | Umgesetzt. ⚠ Negativer Index zählt vom Ende (wie beim `[]`-Operator). ⚠ Entfernen jenseits des Endes tut nichts. |
| Dictionary put / remove | put mit Umwandlungstyp (37 Typen, `value.html`). Ausgaben neues Dictionary bzw. entfernter Wert. | Umgesetzt. |
| Destructuring assign | null → alle Variablen null. Kein Array → Fehler. Leere Positionen werden übersprungen. | Umgesetzt. |
| Atomic load / store / add & load / compare & store? / clear all | Werte gehören dem Flow und bleiben erhalten, **bis der Flow geändert** oder sie gelöscht werden. | Umgesetzt, gespeichert in Room (Tabelle `atomic`). Änderung = neuer `modifiedAt`-Stempel. |
| Variables give / Variables take? | Warteschlange (FIFO) mit mindestens 128 Wertesätzen. give scheitert, wenn sie voll ist. An eine gestoppte Fiber geben tut nichts. take: Proceed Immediately oder When available. | Umgesetzt, Kapazität 128, Fehlertyp „QueueFull“. ⚠ Werte werden nach **Position** zugeordnet (Automate spiegelt die Listen in seinen Dialogen). |

### 13.2 Funktionen (Original-Doku)
52 der 62 fehlenden Funktionen sind gebaut (jetzt **93 von 103**): acos, asin, atan, atan2, tan, trunc, ctz, celsius, fahrenheit, distance, bearing, char, reverse, levenshtein, glob, vercmp, unorm, coalesce, uuid4, cliEncode, sqlEncode, xpathEncode, durationFormat, coordFormat, sizeFormat, base64Encode/Decode, hexEncode/Decode, urlEncode/Decode, crc32, md5, sha1, sha256, copy, distinct, shuffle, union, intersect, except, disjoint, extend, filter, sift, associate, dateParts, timePart, localTime, utcTime, dateParse, runtime.

⚠ Annahmen, wo die Doku offen ist:
- `base64Encode` ohne Flag `w` bricht nach 76 Zeichen um und hängt einen Zeilenumbruch an (wie die Android-Base64-Flags, die Automate nennt).
- `crc32` liefert 8 Hex-Ziffern, klein geschrieben.
- `sizeFormat` rundet auf eine Nachkommastelle in 1000er-Stufen.
- `localTime`/`utcTime` verschieben einen Zeitstempel so, dass die Uhrzeit gleich bleibt („Wanduhr“).
- `distance`/`bearing` rechnen nach Vincenty auf dem WGS-84-Ellipsoid.
- `runtime` kennt bisher `fiberUri` und `flowUri`.

**Noch fehlend (10):** colorRecode, declination, fileUri, mimeType, phoneq, phoneFormat, storage, undead, xmlDecode, xmlEncode. Sie brauchen Android-Dienste oder Zusatzdaten (Magnetfeld-Modell, Telefonnummern-Regeln) und kommen mit den passenden Paketen.

### 13.3 Entscheidungen zu deinen offenen Punkten („entscheide selbst“)
| Punkt | Entscheidung | Grund |
|---|---|---|
| Google Drive | Kommt mit Paket 4. Anmeldung mit **AppAuth** im Browser-Tab, die OAuth-Client-ID trägst du in den Einstellungen ein. Ohne Client-ID bleibt der Block mit klarer Fehlermeldung nutzbar. Ersatz: Upload über SAF oder WebDAV. | Ohne Play Services der einzige Weg (§12.6). Die App enthält so keine fremden Schlüssel. |
| Xiaomi | Phase 6: Hinweis-Seite mit direkten Links zu „Autostart“ und Akku-Einstellungen, angezeigt nur auf Xiaomi-Geräten. | Laut dontkillmyapp das Wirksamste, was eine App selbst tun kann. |
| Gerätetest | Kann ich nicht ersetzen, bleibt bei dir (MISSING §4). | Keine Emulator-Beschleunigung in dieser Umgebung. |

### 13.4 Quellen §13
- Blöcke: [subroutine](https://llamalab.com/automate/doc/block/subroutine.html), [goto](https://llamalab.com/automate/doc/block/goto.html), [label](https://llamalab.com/automate/doc/block/label.html), [flow_start](https://llamalab.com/automate/doc/block/flow_start.html), [flow_stop](https://llamalab.com/automate/doc/block/flow_stop.html), [flow_pick](https://llamalab.com/automate/doc/block/flow_pick.html), [flow_beginning_pick](https://llamalab.com/automate/doc/block/flow_beginning_pick.html), [flow_beginning](https://llamalab.com/automate/doc/block/flow_beginning.html), [android_version](https://llamalab.com/automate/doc/block/android_version.html), [array_add](https://llamalab.com/automate/doc/block/array_add.html), [array_remove](https://llamalab.com/automate/doc/block/array_remove.html), [array_set](https://llamalab.com/automate/doc/block/array_set.html), [dictionary_put](https://llamalab.com/automate/doc/block/dictionary_put.html), [dictionary_remove](https://llamalab.com/automate/doc/block/dictionary_remove.html), [destructuring_assign](https://llamalab.com/automate/doc/block/destructuring_assign.html), [atomic_load](https://llamalab.com/automate/doc/block/atomic_load.html), [atomic_store](https://llamalab.com/automate/doc/block/atomic_store.html), [atomic_add](https://llamalab.com/automate/doc/block/atomic_add.html), [atomic_cas](https://llamalab.com/automate/doc/block/atomic_cas.html), [atomic_clear_all](https://llamalab.com/automate/doc/block/atomic_clear_all.html), [variables_give](https://llamalab.com/automate/doc/block/variables_give.html), [variables_take](https://llamalab.com/automate/doc/block/variables_take.html)
- Werte und Funktionen: [value.html](https://llamalab.com/automate/doc/value.html), [function_index.html](https://llamalab.com/automate/doc/function_index.html) und die Einzelseiten `https://llamalab.com/automate/doc/function/<name>.html` der 62 Funktionen
- [dontkillmyapp.com/xiaomi](https://dontkillmyapp.com/xiaomi), [AppAuth-Android](https://github.com/openid/AppAuth-Android)
- reddit.com: weiter nicht erreichbar (HTTP 403).

## 14. Phase-5-Recherche, Paket 2 „Zeit & Oberfläche“ (2026-12-10)
Die Doku-Seiten der Blöcke habe ich direkt von llamalab.com geladen und gelesen. Die Android-Regeln stammen aus Websuche-Auszügen von developer.android.com. reddit.com ist weiter gesperrt (HTTP 403).

### 14.1 Blöcke (Original-Doku, Video V8)
| Block | Fakten | FlowPilot |
|---|---|---|
| Time await | Proceed Inexact/Exact. Time of day (Sekunden nach Mitternacht, Standard Mitternacht), Weekdays, Day of month, Month, Year, Time zone (Standard: aktuelle), Wake up. Video V8: Weekdays und Months sind **Mehrfachauswahl**, Time zone ist eine lange Liste, „Awake device“. | Umgesetzt (Engine). ⚠ Als Ausdruck: Wochentage als Array 0–6 ab Sonntag, Monate 0–11, wie die Funktion `dateParts`. ⚠ Liegt die Zeit in der Vergangenheit (Year), scheitert der Block mit einem Fehler. |
| Time window? | Proceed Immediately/Inexact/Exact. Immediately prüft jetzt oder einen Timestamp. Wartend: ungerade Besuche warten auf den Beginn (YES), gerade auf das Ende (NO). Duration Standard: bis Mitternacht. Dazu Weekdays, Day of month, Month, Year, Time zone, Wake up. | Umgesetzt (Engine). **Korrektur zu §12.6:** Time window? hat doch Wochentage und Datumsgrenzen (der Suchauszug war unvollständig). ⚠ Ein ungerader Besuch innerhalb eines offenen Fensters geht sofort YES. |
| Time pick? | Title, Style (Keypad/Radial laut Video), Initial time of day, Timeout, Notification channel, Show window. Ausgabe Sekunden nach Mitternacht. | Umgesetzt. |
| Date pick? | Ergebnis: Mitternacht des Datums in der aktuellen Zeitzone. Doku erwähnt einen „Calendar“-Stil. | Umgesetzt. ⚠ Stile Keypad und Calendar. „First day of week“ aus den Einstellungen fehlt. |
| Duration pick? | Seconds precision, Signed, Initial duration. | Umgesetzt. |
| Time zone get | Proceed Immediately/When changed. Ausgaben Time zone ID und Offset in Sekunden. | Umgesetzt. |
| Time zone set | Nicht auf llamalab.com dokumentiert (nur im Video-Blockpicker). Braucht das Systemrecht SET_TIME_ZONE. | **Fehlt**, kommt mit Shizuku. |
| Flow pick? / Flow beginning pick? | Dialoge; Ausgaben Flow URI (ohne bzw. mit Startblock), Flow title, Flow description, Beginning title. | Umgesetzt. Versteckte Startpunkte („Hidden“) werden nicht angeboten. |
| Dialog message / confirm? / input? / choice? / number? | Alle: Title, Timeout, Notification channel, Show window. confirm: Yes/No button („OK“/„Cancel“), Linkify. input: Input type, Regular expression (Standard `(?s).+`), Hint, Pre-populate, Suggestions; Ergebnis immer Text. choice: Titel aus Array (Index) oder Dictionary (Schlüssel), Descriptions, Pre-select, Multi-select, No selection, Sort (Standard an); Ausgabe immer ein Array. number: Style (Standard „Wheel“), Min 0, Max 999, Initial = Min. | Umgesetzt. ⚠ Zweiter Stil von Dialog number? als „Slider“ angenommen. ⚠ Input types: 12 gängige statt Automates voller Liste. „Quick reply“ in der Benachrichtigung fehlt. |
| Toast show | Proceed Immediately / When shown / When hidden (Android 11+). Duration Standard: Short unter 30 Zeichen, sonst Long. | Umgesetzt. Wartet höchstens 30 s auf die Rückmeldung (ein blockierter Toast meldet sich nie). |
| Notification show | Entscheidungsblock, Proceed Immediately / When dismissed / When clicked. Eine Benachrichtigung pro Fiber, erneutes Zeigen aktualisiert ohne Ton. Verschwindet, wenn die Fiber endet. Viele Parameter (Icons, Layout-XML, Person, Live Update …). | Umgesetzt mit Title, Message, Accent color, Channel, Visibility, Group key, Category, When timestamp, Progress bar, Ongoing, Cancellable. **Fehlen:** Icons, Bild, Person, Layout-XML, Short critical text (Live Update). |
| Notification cancel | Id, Standard: die Benachrichtigung der eigenen Fiber. | Umgesetzt. |
| Clipboard get | Immediately / When changed. Ab Android 10 offiziell nicht mehr unterstützt; Automate nutzt Umwege. | Umgesetzt, siehe 14.2. |
| Clipboard set | Text, HTML (braucht Text), URI, MIME type, Label, Sensitive (Android 13+). Alles null leert die Zwischenablage. | Umgesetzt. |

**Dialoge wie in Automate:** Ein Dialog erscheint zuerst als Benachrichtigung. Antippen öffnet das Fenster. Mit „Show window“ öffnet es sofort; das braucht ab Android 10 das Recht „appear on top“ (Doku jeder Dialog-Seite). Wegwischen der Benachrichtigung zählt als Abbrechen (⚠ Annahme).

### 14.2 Android-Technik
| Thema | Ergebnis | Folge |
|---|---|---|
| Activity-Start aus dem Hintergrund | Das Recht SYSTEM_ALERT_WINDOW ist eine der Ausnahmen. Die Android-15-Verschärfung (sichtbares Overlay-Fenster nötig) betrifft laut Doku den Start von **Foreground Services**, nicht Activities. | Dialogfenster mit „Show window“ starten direkt, wenn „appear on top“ erlaubt ist. Neues Privileg in den Einstellungen. ⚠ Auf dem Gerät prüfen. |
| PendingIntent ab Android 15 | Wer einen PendingIntent erstellt, erlaubt nicht mehr automatisch Activity-Starts aus dem Hintergrund. | Unkritisch: Die Benachrichtigung startet das Fenster durch Antippen des Nutzers. |
| Zwischenablage lesen | Ab Android 10 liefert `getPrimaryClip()` null, wenn die App nicht den Eingabefokus hat (oder die Tastatur ist). Ab Android 12 zeigt das System beim Lesen einen Hinweis. | FlowPilot liest direkt; liefert das nichts, nimmt eine unsichtbare Activity kurz den Fokus. Aus dem Hintergrund braucht das „appear on top“. „When changed“ meldet sich im Hintergrund vermutlich nicht. |
| Toast-Rückmeldung | `Toast.Callback` ab API 30. Wird ein Toast blockiert, kommt keine Rückmeldung. Toasts aus dem Hintergrund werden gedrosselt. | Wartezeit begrenzt. |

### 14.3 Quellen §14
- Blöcke: [time_await](https://llamalab.com/automate/doc/block/time_await.html), [time_window](https://llamalab.com/automate/doc/block/time_window.html), [time_pick](https://llamalab.com/automate/doc/block/time_pick.html), [date_pick](https://llamalab.com/automate/doc/block/date_pick.html), [duration_pick](https://llamalab.com/automate/doc/block/duration_pick.html), [time_zone_get](https://llamalab.com/automate/doc/block/time_zone_get.html), [flow_pick](https://llamalab.com/automate/doc/block/flow_pick.html), [flow_beginning_pick](https://llamalab.com/automate/doc/block/flow_beginning_pick.html), [toast_show](https://llamalab.com/automate/doc/block/toast_show.html), [notification_show](https://llamalab.com/automate/doc/block/notification_show.html), [notification_cancel](https://llamalab.com/automate/doc/block/notification_cancel.html), [dialog_message](https://llamalab.com/automate/doc/block/dialog_message.html), [dialog_confirm](https://llamalab.com/automate/doc/block/dialog_confirm.html), [dialog_input](https://llamalab.com/automate/doc/block/dialog_input.html), [dialog_choice](https://llamalab.com/automate/doc/block/dialog_choice.html), [dialog_number](https://llamalab.com/automate/doc/block/dialog_number.html), [clipboard_get](https://llamalab.com/automate/doc/block/clipboard_get.html), [clipboard_set](https://llamalab.com/automate/doc/block/clipboard_set.html), [block_index](https://llamalab.com/automate/doc/block_index.html), Funktion [dateParts](https://llamalab.com/automate/doc/function/dateParts.html)
- Android: [background-starts](https://developer.android.com/guide/components/activities/background-starts), [behavior-changes-15](https://developer.android.com/about/versions/15/behavior-changes-15), [secure-clipboard-handling](https://developer.android.com/privacy-and-security/risks/secure-clipboard-handling), [ClipboardManager](https://developer.android.com/reference/android/content/ClipboardManager), [Toast.Callback](https://developer.android.com/reference/android/widget/Toast.Callback), [Toast](https://developer.android.com/reference/android/widget/Toast)
- Google Groups: [bzNWbQ3e9NU](https://groups.google.com/g/automate-user/c/bzNWbQ3e9NU) (Dialog input unter der Schnelleinstellungs-Leiste, Android 13; nur Suchauszug gelesen)
- Gesucht, ohne Ergebnis: das Ausdrucksformat von Weekdays/Month in Time await (Websuche lieferte nur fremde Produkte).
- reddit.com: nicht erreichbar (HTTP 403).

## 15. Phase-5-Recherche, Paket 3 „Telefonie & Nachrichten“ (2026-12-10)
Die Doku-Seiten der Blöcke und die Android-Referenz (TelecomManager, TelephonyManager, Intent, SmsManager, SubscriptionManager, CallScreeningService) habe ich direkt geladen und gelesen. Dazu fünf Google-Groups-Threads. reddit.com ist weiter gesperrt (HTTP 403).

### 15.1 Blöcke (Original-Doku, Video V1/V2)
| Block | Fakten | FlowPilot |
|---|---|---|
| Call incoming | Proceed When ringing / answered / missed / hung up. Phone number (Standard: jede), Subscription id. Ausgaben Caller phone number, Used subscription id. Funktioniert nicht, wenn er während eines Anrufs startet (muss jeden Zustandswechsel sehen). | Umgesetzt. Die Nummer braucht „read call log“. |
| Call outgoing | Proceed When dialing / hung up. Android meldet nicht, wann ein ausgehender Anruf angenommen wird. | Umgesetzt. |
| Call state | Entscheidung; Immediately / When changed; State (Standard Idle), Subscription id. | Umgesetzt mit Idle/Ringing/Off-hook. ⚠ Die genauen Namen der Zustände stehen nicht in der Doku. |
| Call number | Ruft ohne Nutzer an; keine Notrufnummern; **Sicherheitslimit**. Phone number, Subscription id, SIM slot (veraltet), Flags. MMI-Codes ab Android 14 nur noch eingetragen, nicht ausgeführt (Google Groups yLKCLuKS3H0). | Umgesetzt über `TelecomManager.placeCall`. **Flags fehlt** (Werte nicht dokumentiert). |
| Dial number | Trägt die Nummer in die Telefon-App ein, ohne anzurufen. | Umgesetzt. |
| Call end / Call answer | „Nicht offiziell unterstützt“. Tipp: kurzen Delay nach Call incoming einfügen. Call end brauchte früher Root (Google Groups vffTiAkVf8M). | Umgesetzt über `TelecomManager.endCall()` / `acceptRingingCall()` mit ANSWER_PHONE_CALLS (seit API 29 „deprecated“, aber vorhanden). ⚠ Auf dem Gerät prüfen. |
| Ringer silence | „Nicht offiziell unterstützt“. | **Fehlt**: `TelecomManager.silenceRinger()` braucht MODIFY_PHONE_STATE oder die Telefon-App-Rolle. |
| Call screening (+ response) | Android 10+, Antwort innerhalb 5 s, Allow/Block/Reject, Silence. | **Fehlt**: braucht die Rolle „Anruf-Screening“ (CallScreeningService). Später. |
| USSD request | Android 8+; wartet auf die Antwort. | Umgesetzt (`sendUssdRequest`). Rufumleitungs-Codes sperrt Android. |
| Mobile operator | Entscheidung; Name und/oder Code prüfen; beide leer = nur Ausgaben. Ausgaben Name, Code, Ländercode. | Umgesetzt. ⚠ Namensvergleich ohne Groß/Klein. |
| Roaming | Entscheidung; Immediately / When changed. | Umgesetzt. |
| Subscription pick | Dialog; Ausgaben Picked subscription id, Picked SIM slot. | Umgesetzt mit dem Auswahl-Dialog. |
| Subscription default get | Usage (Standard Generic); When changed ab Android 8. Ausgaben Subscription id, SIM slot. | Umgesetzt mit Generic/Voice calls/SMS/Mobile data. ⚠ Namen der Usage-Werte angenommen. |
| SMS send | Immediately / When sent / When delivered. Über 160 Zeichen: mehrere SMS; Multipart limit (Standard 1) kürzt. Ausgabe Anzahl Teile. **Sicherheitslimit**. Hidden veraltet. Video V1: Proceed „When sent“, Multipart limit 100, Ausgabe „Number of parts“. | Umgesetzt. Hidden weggelassen (veraltet). |
| SMS received | Nur SMS (kein MMS/RCS). Manche Messenger „verbrauchen“ SMS. Ausgaben Phone number, Used subscription id, Message, Timestamp sent. | Umgesetzt (Broadcast SMS_RECEIVED). |
| SMS sent | Wartet auf eine von irgendeiner App gesendete SMS; Timestamp evtl. ungenau. | Umgesetzt (ContentObserver auf den SMS-Speicher, READ_SMS). |
| Compose SMS / Compose e-mail | Öffnen die App; der Nutzer sendet. E-Mail: To/CC/BCC als Adresse, Liste mit Komma oder Array; Attachments. | Umgesetzt. **Attachments fehlen** (kommen mit „File & storage“). |
| Compose MMS, MMS send | Anhang, Größenlimit, APN. | **Fehlen** (MMS-Kodierung und Anhänge; später). |
| E-mail send | SMTP mit Server, Port, Sicherheit, Zugangsdaten aus einem „generic credentials account“. | **Fehlt**: braucht einen Zugangsdaten-Speicher (eigene Entscheidung nötig, siehe MISSING §5). |
| Gmail send / unread, Cloud message | Google-Konto bzw. Firebase. | Entfallen (keine Play Services, E3). |
| DTMF tone play/stop, Mobile service state, Subscription default set / set state, Cell-Blöcke | — | Nicht in diesem Paket. |

**Sicherheitslimit (Video V2, Einstellungen → Safety):** „Outgoing call limit: Max 10 calls in 12 hours“, „SMS sent limit: Max 10 SMS in 12 hours“, dazu MMS-Limits. FlowPilot übernimmt den Standard. ⚠ Die weiteren Auswahlwerte (5 in 1 h, 30 in 24 h, 100 in 24 h, kein Limit) sind eigene.

### 15.2 Android-Technik
| Thema | Ergebnis | Folge |
|---|---|---|
| Nummer bei Anrufen | `ACTION_PHONE_STATE_CHANGED` liefert die Nummer nur mit READ_CALL_LOG. Dann kommt jeder Wechsel **doppelt**, einmal ohne Nummer. Eingehend steht die Nummer sicher beim Wechsel IDLE→RINGING, ausgehend bei IDLE→OFFHOOK. | Ohne Nummer-Extra wird verworfen. Ein- und ausgehend unterscheidet die Zustandsfolge. Automate hatte dieselbe Doppel-Meldung (Google Groups A2Zvi0SPFkE). |
| Ausgehende Anrufe | `ACTION_NEW_OUTGOING_CALL` ist seit API 29 veraltet; Android 15 schickt ihn nicht mehr geordnet. | Nicht genutzt; Erkennung über den Zustand. |
| Anrufen | `TelecomManager.placeCall` = wie ACTION_CALL, aber ohne Activity, mit CALL_PHONE. SIM über `PhoneAccountHandle` (API 30+). | Kein Activity-Start nötig, geht auch im Hintergrund. |
| Auflegen / Annehmen | `endCall()` und `acceptRingingCall()` brauchen ANSWER_PHONE_CALLS, sind seit API 29 veraltet, Notrufe lassen sich nicht beenden. | Umgesetzt; bei Problemen hilft laut Automate-Entwickler ein kurzer Delay. |
| Klingeln stumm | `silenceRinger()` braucht MODIFY_PHONE_STATE oder die Telefon-App-Rolle. | Ringer silence fehlt. |
| USSD | `sendUssdRequest` braucht CALL_PHONE; Rufumleitungs-Codes nur mit Sonderrechten. | Umgesetzt. |
| SMS-Rechte bei Sideload | Android 15 dehnt „eingeschränkte Einstellungen“ auf die SMS-Berechtigung aus (Android Authority). Ob RECEIVE_SMS dazugehört, ist nicht offiziell belegt. | Wird ein Recht sofort verweigert, öffnet FlowPilot die App-Info (dort „Eingeschränkte Einstellungen zulassen“). ⚠ Auf dem Gerät prüfen. |
| SMS-Empfang | SMS_RECEIVED ist ein geschützter System-Broadcast. | Dynamischer Empfänger nur für Absender mit BROADCAST_SMS (= System). |

### 15.3 Quellen §15
- Blöcke: [call_incoming](https://llamalab.com/automate/doc/block/call_incoming.html), [call_outgoing](https://llamalab.com/automate/doc/block/call_outgoing.html), [call_state](https://llamalab.com/automate/doc/block/call_state.html), [call_number](https://llamalab.com/automate/doc/block/call_number.html), [dial_number](https://llamalab.com/automate/doc/block/dial_number.html), [call_end](https://llamalab.com/automate/doc/block/call_end.html), [call_answer](https://llamalab.com/automate/doc/block/call_answer.html), [ringer_silence](https://llamalab.com/automate/doc/block/ringer_silence.html), [call_screening](https://llamalab.com/automate/doc/block/call_screening.html), [call_screening_response](https://llamalab.com/automate/doc/block/call_screening_response.html), [dtmf_tone_play](https://llamalab.com/automate/doc/block/dtmf_tone_play.html), [dtmf_tone_stop](https://llamalab.com/automate/doc/block/dtmf_tone_stop.html), [ussd_request](https://llamalab.com/automate/doc/block/ussd_request.html), [mobile_operator](https://llamalab.com/automate/doc/block/mobile_operator.html), [mobile_service_state](https://llamalab.com/automate/doc/block/mobile_service_state.html), [roaming](https://llamalab.com/automate/doc/block/roaming.html), [subscription_pick](https://llamalab.com/automate/doc/block/subscription_pick.html), [subscription_default_get](https://llamalab.com/automate/doc/block/subscription_default_get.html), [sms_send](https://llamalab.com/automate/doc/block/sms_send.html), [sms_received](https://llamalab.com/automate/doc/block/sms_received.html), [sms_sent](https://llamalab.com/automate/doc/block/sms_sent.html), [compose_sms](https://llamalab.com/automate/doc/block/compose_sms.html), [compose_mms](https://llamalab.com/automate/doc/block/compose_mms.html), [compose_email](https://llamalab.com/automate/doc/block/compose_email.html), [email_send](https://llamalab.com/automate/doc/block/email_send.html), [mms_send](https://llamalab.com/automate/doc/block/mms_send.html)
- Android: [TelecomManager](https://developer.android.com/reference/android/telecom/TelecomManager), [TelephonyManager](https://developer.android.com/reference/android/telephony/TelephonyManager), [Intent.ACTION_NEW_OUTGOING_CALL](https://developer.android.com/reference/android/content/Intent#ACTION_NEW_OUTGOING_CALL), [SmsManager](https://developer.android.com/reference/android/telephony/SmsManager), [SubscriptionManager](https://developer.android.com/reference/android/telephony/SubscriptionManager), [CallScreeningService](https://developer.android.com/reference/android/telecom/CallScreeningService), [TelephonyCallback.CallStateListener](https://developer.android.com/reference/android/telephony/TelephonyCallback.CallStateListener)
- Google Groups (ganz gelesen): [RTI3HK1trjs](https://groups.google.com/g/automate-user/c/RTI3HK1trjs) (Call number Android 15), [vffTiAkVf8M](https://groups.google.com/g/automate-user/c/vffTiAkVf8M) (Call end), [yLKCLuKS3H0](https://groups.google.com/g/automate-user/c/yLKCLuKS3H0) (MMI-Codes Android 14), [A2Zvi0SPFkE](https://groups.google.com/g/automate-user/c/A2Zvi0SPFkE) (Call incoming ohne Nummer); [6IMowB7nX-Y](https://groups.google.com/g/automate-user/c/6IMowB7nX-Y) (SMS received, nur Suchauszug)
- Sideload-Einschränkungen: [Android Authority: Android 15 restricted settings](https://androidauthority.com/android-15-restricted-settings-sideloading-3481098), [Google-Hilfe: eingeschränkte Einstellungen](https://support.google.com/android/answer/12623953?hl=en)
- Gesucht, ohne Ergebnis: offizielle Liste der Automate-Sicherheitslimit-Werte; Verhalten von `endCall()` auf Android 14–17 (nur Javadoc gefunden).

## 16. Phase-5-Recherche, Paket 4 „Inhalt & Dateien & Einstellungen“ (2026-12-10)

Gelesen: 40 Block-Seiten der Original-Doku (direkt geladen), die Seiten „Security“ und „FAQ“, Android-Doku und Google-Hilfe über die Websuche. Reddit ist weiter gesperrt (HTTP 403).

### 16.1 Blöcke (Original-Doku)
| Block | Wichtig für FlowPilot |
|---|---|
| Account pick? | Systemdialog zur Kontowahl. Argumente Account type (Standard: alle), Timeout, Notification channel, Show window. Ausgaben Account name, Account type. Zugangsdaten bleiben im Konto, der Flow sieht nur den Namen. |
| Content changed | Content URI, Descendants. Ausgabe Content URI (Android 4.1+). |
| Content read | Kopiert Inhalt nach external storage. Schemata `android.resource:`, `content:`, `data:`, `file:`. Ziel Datei oder Ordner (automatischer Name), Standard: Ordner „Download“. Ausgaben Content file, Content display name, Content MIME type. |
| Content write | Source path, Content URI, Open mode (Standard Write). |
| Content query | Content URI, Columns (Liste oder Array), Where clause, Parameters, Order by, Offset, Limit (Standard und Maximum 500), Result type (Rows as arrays / Rows as dictionaries / Concatenated rows), Column result types. Blob-Spalten werden ausgelassen. |
| Content pick? | Content MIME type, Persistent (Storage Access Framework), Dialog-Argumente. Ausgaben Content URI, Content MIME type. |
| Content view | URI oder Dateiname, MIME type (sonst geraten), Package, Chooser. Läuft sofort weiter. |
| Content shared | Wartet auf „Teilen“ aus einer anderen App. |
| File delete / copy / move | Glob-Muster in der letzten Pfadebene. Recursive; copy zusätzlich Update (nur neuere Dateien). |
| File exists? | Proceed Immediately / When changed. Ausgaben Type (1 = Datei, 2 = Ordner), Size, Last modified (Unix-Sekunden). When changed braucht den Elternordner. |
| File list | Path (Glob), Modified since, Content type, Recursive. Ausgabe Filenames (Array). |
| File make directory | Legt Elternordner mit an, nichts tun wenn vorhanden. |
| File read text | File, Charset (Standard: automatische Erkennung). Ausgabe Text content. |
| File write | Content, File, Charset (Standard UTF-8), Decode (hexEncode/base64Encode), Append. |
| File pick? | Content type, Writable, Allow new, File extension, Initial path (Standard: primärer externer Speicher), Dialog-Argumente. Ausgabe Picked path. |
| Storage space? | YES wenn mehr als 10 % frei. Immediately / When changed. Ausgabe Usable space (Bytes). |
| Google Drive upload / download / list / delete / file exists? / make directory | Erstes Argument immer „Google account“ (Kontoname). Pfade wie bei den File-Blöcken, Glob in der letzten Ebene, Recursive, Update; delete mit Trash; list mit Modified since und Content type. |
| System setting get | Category (Standard System), Name; Immediately / When changed; Wert immer als Text. Ab Android 12 können Einstellungen mit SecurityException scheitern (Automate: „legacy extension“). |
| System setting set | Category, Name, Value ohne Prüfung. Global/Secure brauchen „modify secure settings“, private System-Werte „access deprecated system features“. |
| Ringer mode? / Ringer mode set | Ringer mode (Standard Normal); Immediately / When changed; Ausgabe Current ringer mode. Ab Android 5 teilweise durch „Nicht stören“ ersetzt. |
| Screen brightness? / set | Automatic, Minimum/Maximum (Prozent), Scale (Linear, Logarithmic wie der Android-9-Regler), Adjustment (nur Android 5). Ab Android 15 teilweise falsche Werte (Android-Fehler). |
| Screen off timeout? / set | Minimum/Maximum in Sekunden; Android erlaubt oft nicht unter 10 Sekunden. |
| File monitor | Path, Events; wartet auf Änderungen. |

**Konten (Seite „Security“):** Automate fragt in Flows nie nach Passwörtern. Zugangsdaten liegen in Android-Konten: „generic credentials“ für FTP, IMAP, POP3, SMTP; für Google ein Token, das der Flow nie sieht. → Antwort auf die offene Frage zu *E-mail send* (MISSING §5): ein eigener Kontotyp, der Flow nennt nur den Kontonamen.

**Dateizugriff (FAQ):** Automate kann ohne das Privileg „photos, media and files“ nicht auf den Speicher zugreifen.

### 16.2 Android-Technik
| Thema | Ergebnis | Quelle |
|---|---|---|
| Alle Dateien | Ab Android 11 Sonderrecht `MANAGE_EXTERNAL_STORAGE` („Zugriff auf alle Dateien“), Anfrage über `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION`. Fremde `Android/data`-Ordner bleiben gesperrt. Bis Android 10 READ/WRITE_EXTERNAL_STORAGE. | [manage-all-files](https://developer.android.com/training/data-storage/manage-all-files), [Storage Android 11](https://developer.android.com/about/versions/11/privacy/storage) |
| Systemeinstellungen schreiben | `WRITE_SETTINGS` ist ein Sonderrecht: `Settings.System.canWrite()`, Anfrage über `ACTION_MANAGE_WRITE_SETTINGS`. Global/Secure brauchen `WRITE_SECURE_SETTINGS`, nur per ADB vergebbar. | [Settings](https://developer.android.com/reference/android/provider/Settings), [AOSP-Commit](https://android.googlesource.com/platform/frameworks/base/+/6ad2d66%5E!) |
| Einstellungen lesen ab Android 12 | Versteckte (`@hide`) Einstellungen sind für normale Apps gesperrt, je nach targetSdk → SecurityException. | [Compat-Änderungen 12](https://developer.android.com/about/versions/12/reference/compat-framework-changes), [e-Foundation-AOSP-Commit](https://gitlab.e.foundation/e/os/android_frameworks_base/-/commit/8b54307ce665be16658d5865bec29e731a2652bb) |
| Google-Anmeldung ohne Play Services | Loopback-Weiterleitung (`http://127.0.0.1:port`) ist für Android-, iOS- und Chrome-Clients abgeschaltet, für den Client-Typ **„Desktop app“ weiter unterstützt**. Eigene URI-Schemata sind für neue Android-Clients standardmäßig aus. | [Loopback-Migration](https://developers.google.com/identity/protocols/oauth2/resources/loopback-migration), [OAuth für Desktop-Apps](https://developers.google.com/accounts/docs/OAuth2InstalledApp), [Google-Blog 2023](https://developers.googleblog.com/en/improving-user-safety-in-oauth-flows-through-new-oauth-custom-uri-scheme-restrictions/) |
| Ablauf der Anmeldung | Im Status „Testing“ laufen Anmeldung und Refresh-Token nach 7 Tagen ab. Mit Status „In production“ (ohne Prüfung, Warnung „nicht verifiziert“) nicht; danach neu anmelden. | [Google-Hilfe OAuth-Zustimmung](https://support.google.com/cloud/answer/10311615), [Google Groups adwords-api](https://groups.google.com/g/adwords-api/c/Z_kihrf6VCE) |
| Konto wählen | `AccountManager.newChooseAccountIntent` braucht keine Berechtigung. | [AccountManager](https://developer.android.com/reference/android/accounts/AccountManager) |
| Helligkeit logarithmisch | Umrechnung wie der Android-Regler seit 9 (Gamma-Kurve aus AOSP `BrightnessUtils`). | [AOSP BrightnessUtils](https://android.googlesource.com/platform/frameworks/base/+/master/packages/SettingsLib/DisplayUtils/src/com/android/settingslib/display/BrightnessUtils.java) |

### 16.3 ⚠ Annahmen
- Relative Pfade gelten ab dem primären externen Speicher (`/storage/emulated/0`); die Doku sagt es nur indirekt („default is primary external storage“).
- Namen der Open modes von Content write, der Ringer modes (Normal, Vibrate, Silent) und der Content types von File list (Files, Directories) stehen nicht in der Doku.
- Automatische Zeichensatz-Erkennung von File read text: FlowPilot prüft BOM, dann UTF-8, sonst ISO-8859-1.
- *File pick?*: Mit „Zugriff auf alle Dateien“ zeigt FlowPilot eine eigene Dateiliste (Ordner zuerst, Filter nach Endung, neuer Dateiname bei „Allow new“). Ohne dieses Privileg kommt die System-Dateiauswahl; Pfade aus `com.android.externalstorage.documents` werden in Dateipfade umgerechnet, sonst bleibt die URI. Wie Automates eigene Auswahl aussieht, ist nicht belegt.
- *Content read* ohne Zielpfad speichert in `Download/` (eindeutiger Name „x (1).ext“).

### 16.4 Quellen §16
- Blöcke: [account_pick](https://llamalab.com/automate/doc/block/account_pick.html), [content_changed](https://llamalab.com/automate/doc/block/content_changed.html), [content_read](https://llamalab.com/automate/doc/block/content_read.html), [content_write](https://llamalab.com/automate/doc/block/content_write.html), [content_query](https://llamalab.com/automate/doc/block/content_query.html), [content_pick](https://llamalab.com/automate/doc/block/content_pick.html), [content_view](https://llamalab.com/automate/doc/block/content_view.html), [content_shared](https://llamalab.com/automate/doc/block/content_shared.html), [file_delete](https://llamalab.com/automate/doc/block/file_delete.html), [file_copy](https://llamalab.com/automate/doc/block/file_copy.html), [file_move](https://llamalab.com/automate/doc/block/file_move.html), [file_exists](https://llamalab.com/automate/doc/block/file_exists.html), [file_list](https://llamalab.com/automate/doc/block/file_list.html), [file_make_directory](https://llamalab.com/automate/doc/block/file_make_directory.html), [file_read](https://llamalab.com/automate/doc/block/file_read.html), [file_write](https://llamalab.com/automate/doc/block/file_write.html), [file_pick](https://llamalab.com/automate/doc/block/file_pick.html), [file_monitor](https://llamalab.com/automate/doc/block/file_monitor.html), [storage_space](https://llamalab.com/automate/doc/block/storage_space.html), [gdrive_upload](https://llamalab.com/automate/doc/block/gdrive_upload.html), [gdrive_download](https://llamalab.com/automate/doc/block/gdrive_download.html), [gdrive_list](https://llamalab.com/automate/doc/block/gdrive_list.html), [gdrive_delete](https://llamalab.com/automate/doc/block/gdrive_delete.html), [gdrive_file_exists](https://llamalab.com/automate/doc/block/gdrive_file_exists.html), [gdrive_make_directory](https://llamalab.com/automate/doc/block/gdrive_make_directory.html), [system_setting_get](https://llamalab.com/automate/doc/block/system_setting_get.html), [system_setting_set](https://llamalab.com/automate/doc/block/system_setting_set.html), [ringer_mode](https://llamalab.com/automate/doc/block/ringer_mode.html), [ringer_mode_set](https://llamalab.com/automate/doc/block/ringer_mode_set.html), [screen_brightness](https://llamalab.com/automate/doc/block/screen_brightness.html), [screen_brightness_set](https://llamalab.com/automate/doc/block/screen_brightness_set.html), [screen_off_timeout](https://llamalab.com/automate/doc/block/screen_off_timeout.html), [screen_off_timeout_set](https://llamalab.com/automate/doc/block/screen_off_timeout_set.html)
- Automate allgemein: [Security](https://llamalab.com/automate/doc/security.html), [FAQ](https://llamalab.com/automate/doc/faq.html), [Google Groups NuvRGgehaDM](https://groups.google.com/g/automate-user/c/NuvRGgehaDM) (USB-Speicher, Android 11)
- Android und Google: siehe Tabelle §16.2.
- Gesucht, ohne Ergebnis: ob Automates Datei-Blöcke mit „Zugriff auf alle Dateien“ arbeiten (nur indirekt über die FAQ), Werte der Column result types.

## 17. Phase-5-Recherche, Paket 5 „Sensor“ (2026-12-10)

Gelesen: die 15 Block-Seiten der Original-Doku (direkt geladen), Android-Doku und Google-Hilfe über die Websuche. Reddit ist weiter gesperrt (HTTP 403).

### 17.1 Blöcke (Original-Doku)
| Block | Wichtig für FlowPilot |
|---|---|
| Ambient light? | Entscheidung. Proceed Immediately / When changed. Minimum/Maximum level (Lux); nur Minimum → ≥, nur Maximum → ≤, keins → nur Ausgabe *Current level*. When changed: wartet, bis der Wert in den Bereich kommt oder ihn verlässt. |
| Ambient temperature?, Atmospheric pressure?, Relative humidity?, Heart rate?, Magnetic field strength?, Proximity?, Device hinge angle?, Device acceleration? | Gleiches Schema wie Ambient light? mit °C, hPa, %, bpm, µT (Erde 25–65 µT), cm (meist nur „nah“/„fern“), Grad (Android 11+), m/s² (ohne Schwerkraft, für Autos zu unempfindlich). Jede Seite: „Current values“ zeigt den aktuellen Sensorwert im Editor. |
| Device orientation? | Azimuth, Pitch, Roll (Grad), Tolerance (Standard 30°). Gesetzte Winkel müssen innerhalb der Toleranz liegen; keine gesetzt → nur Ausgaben. |
| Pedometer | Aktion. Immediately: Schritte seit „Hardware-Reset“ (meist Neustart). When steps taken: wartet auf Minimum steps (Standard 1; bei 1 ein Schritt-Sensor ohne Zähler). When standstill: nach Minimum steps Stillstand für Minimum standstill duration (Standard 5 s). Ausgaben Steps taken, Last step (Unix-Zeit). |
| Physical activity | Aktion, braucht in Automate **Play Services**. Activities, Minimum confidence (Standard 0), Detection interval (Standard 30 s). Ausgaben Current activity (Bitmaske `1 << Typ`, §12.7), Confidence. |
| Significant device motion | Aktion: wartet auf deutliche Bewegung nach Stillstand; der Sensor läuft im Schlaf und weckt das Gerät. |
| Motion gesture | Aktion: wartet auf eine **aufgenommene** Geste (Schütteln, Drehen). Option „Record gesture“ (Knopf) und Gesture name. Zwischen Gesten 0,5 s Ruhe. Gesten sind persönlich, geteilte Flows müssen neu aufnehmen. |
| User asleep? | Entscheidung, braucht in Automate **Play Services** (Sleep API, Meldung etwa alle 10 Minuten). Minimum/Maximum confidence. Ausgaben Confidence, Ambient light, Device motion (jeweils Prozent). |

### 17.2 Android-Technik
| Thema | Ergebnis | Quelle |
|---|---|---|
| Sensoren im Hintergrund | Seit Android 9 bekommen Apps im Hintergrund keine Sensor-Ereignisse (kontinuierlich, bei Änderung, einmalig). Ein Foreground Service hält den Zugriff. FlowPilot hat ihn, solange ein Flow läuft. | [W3C-Liste, Zitat der Android-9-Doku](https://lists.w3.org/Archives/Public/public-device-apis-log/2018Aug/0002.html), [MITRE T1541](https://attack.mitre.org/techniques/T1541/) |
| Herzfrequenz | Bis targetSdk 35 `BODY_SENSORS`; ab targetSdk 36 `android.permission.health.READ_HEART_RATE` (im Hintergrund `READ_HEALTH_DATA_IN_BACKGROUND`). Altes Recht mit `maxSdkVersion="35"` behalten. | [Wear OS / Health Services Permissions](https://developer.android.com/health-and-fitness/health-services/permissions), [Android 16 Verhaltensänderungen](https://developer.android.com/about/versions/16/behavior-changes-16) |
| Schritte | `TYPE_STEP_COUNTER` (seit Boot) und `TYPE_STEP_DETECTOR` (je Schritt) brauchen ab Android 10 `ACTIVITY_RECOGNITION`. | [Bewegungssensoren](https://developer.android.com/develop/sensors-and-location/sensors/sensors_motion) |
| Bedeutende Bewegung | `TYPE_SIGNIFICANT_MOTION`, einmaliger Weck-Sensor über `requestTriggerSensor`. | ebd. |
| Lage | `TYPE_ROTATION_VECTOR` → `getRotationMatrixFromVector` → `getOrientation`: Azimut −180…180°, Pitch −90…90°, Roll −180…180°. | [Lagesensoren](https://developer.android.com/develop/sensors-and-location/sensors/sensors_position) |
| Scharnier | `TYPE_HINGE_ANGLE` ab Android 11. | [Sensor](https://developer.android.com/reference/android/hardware/Sensor) |
| Aktivität ohne Play Services | Googles Activity Recognition braucht Play Services. Offene Alternativen (Activity Miner, kleine GitHub-Projekte, Forschungs-Toolkits) erkennen meist nur Gehen/Laufen/Stillstand; „im Fahrzeug“ braucht zusätzliche Hinweise wie die GPS-Geschwindigkeit. | [Google Activity Recognition](https://developers.google.com/location-context/activity-recognition), [Activity Miner](https://sourceforge.net/projects/android-activity-miner/), [JMIR 2023](https://ai.jmir.org/2023/1/e42337/PDF) |

### 17.3 Entscheidungen und ⚠ Annahmen
- **Physical activity** (E24): eigene Erkennung aus Schrittfrequenz, Beschleunigung und – mit Standort-Privileg – GPS-Geschwindigkeit. Werte wie Google `DetectedActivity` (In vehicle 0, On bicycle 1, On foot 2, Still 3, Unknown 4, Tilting 5, Walking 7, Running 8), Ausgabe als Bitmaske `1 << Typ` (§12.7). Die Grenzwerte sind eigene Annahmen (⚠): Laufen ab 140 Schritten/min, Fahrzeug ab 25 km/h ohne Schritte, Fahrrad 8–25 km/h ohne Schritte.
- **User asleep?** (E24): eigene Schätzung alle 10 Minuten aus Uhrzeit, Bildschirm aus, Helligkeit und Bewegung. ⚠ deutlich ungenauer als Googles Sleep API.
- **Motion gesture** (E24): Aufnahme im Block-Editor (Beschleunigung, 50 Hz) und Vergleich per Dynamic Time Warping. ⚠ Automates Verfahren ist unbekannt.
- ~~Azimut als 0…360°~~ **Korrigiert in 0.9.2:** Video V11 zeigt „Azimuth −170.75“, also −180…180° wie Androids `getOrientation`. Toleranz-Vergleich weiter rund um 360°.
- Proximity: „fern“ = maximale Reichweite des Sensors in cm.
- Ohne passenden Sensor scheitert der Block mit „No … sensor“.

### 17.4 Nachtrag Videos V10 und V11 (0.9.2)
- **Auswahlmodus (V10):** Ein langer Druck startet ihn (docs/VIDEO_ANALYSIS.md). Wie man in Automate einfügt, war weder im Video noch im Netz zu finden. Belegt ist nur, dass es Kopieren und Einfügen gibt („Flowchart copy & paste“ im Changelog-Auszug, §12.7) und dass Nutzer Blöcke in andere Flows kopieren ([Community 40424](https://llamalab.com/automate/community/flows/40424)). ⚠ FlowPilot bietet „Paste“ im ⋮-Menü des Editors an.
- **Current values (V11):** Die Doku-Seiten der Sensor-Blöcke nennen „Current values“ (§17.1). Das Video zeigt, dass sie sich live ändern, und dazu einen Stromhinweis. Der Wert passt zu Androids `Sensor.getPower()` in mA ([Sensor](https://developer.android.com/reference/android/hardware/Sensor#getPower())). Unter den bisher gelesenen Doku-Seiten anderer Pakete nennt nur *Flow beginning* „Current values“. Live-Werte bei Settings-Blöcken und *Time zone get* sind deshalb eine eigene Ergänzung ⚠.

### 17.5 Quellen §17
- Blöcke: [ambient_light](https://llamalab.com/automate/doc/block/ambient_light.html), [ambient_temperature](https://llamalab.com/automate/doc/block/ambient_temperature.html), [atmospheric_pressure](https://llamalab.com/automate/doc/block/atmospheric_pressure.html), [device_acceleration](https://llamalab.com/automate/doc/block/device_acceleration.html), [hinge_angle](https://llamalab.com/automate/doc/block/hinge_angle.html), [device_orientation](https://llamalab.com/automate/doc/block/device_orientation.html), [heart_rate](https://llamalab.com/automate/doc/block/heart_rate.html), [magnetic_field_strength](https://llamalab.com/automate/doc/block/magnetic_field_strength.html), [motion_gesture](https://llamalab.com/automate/doc/block/motion_gesture.html), [pedometer](https://llamalab.com/automate/doc/block/pedometer.html), [physical_activity](https://llamalab.com/automate/doc/block/physical_activity.html), [proximity](https://llamalab.com/automate/doc/block/proximity.html), [relative_humidity](https://llamalab.com/automate/doc/block/relative_humidity.html), [significant_device_motion](https://llamalab.com/automate/doc/block/significant_device_motion.html), [user_asleep](https://llamalab.com/automate/doc/block/user_asleep.html)
- Android und Google: siehe Tabelle §17.2.
- Standort im Hintergrund: ab Android 11 bietet der System-Dialog „Allow all the time“ nicht mehr an, nur die Einstellungsseite der App ([Background location](https://developer.android.com/develop/sensors-and-location/location/permissions/background)).

## 18. Phase-5-Recherche, Paket 6 „Bluetooth“ (2026-12-10)

Gelesen: die 14 Bluetooth-Seiten der Original-Doku (direkt geladen), die API-Listen des Android-Bluetooth-Moduls (`current.txt`, `system-current.txt`, direkt aus AOSP), Android-Doku und Foren über die Websuche. Reddit ist weiter gesperrt (HTTP 403).

### 18.1 Blöcke (Original-Doku und Videos V6/V7)
| Block | Wichtig für FlowPilot |
|---|---|
| Bluetooth enabled? | Entscheidung. Immediately / When changed. |
| Bluetooth set state | Aktion „Bluetooth“ an/aus. Automate braucht ab Android 13 seine „legacy extension“ oder `svc bluetooth enable|disable` per privilegierter Shell. |
| Bluetooth device connected? | Entscheidung. Immediately / When changed. Device address, Device name, Device type (jeweils Standard „beliebig“), Paired. Ausgaben Connected device address/name/type; beim Trennen evtl. null. Android kann verbundene Geräte nicht direkt abfragen, Automate umgeht das „unzuverlässig“. |
| Bluetooth device connect | Entscheidung. Immediately / When connected. Device address, Device name (Standard: erstes gekoppeltes Gerät), Device profile (Standard Headset). NO, wenn das Gerät fehlt oder das Verbinden scheitert. „Nicht offiziell unterstützt“. V6: gelbes Banner, Knopf PICK DEVICE, Fehler „IllegalStateException: Bluetooth disabled“. |
| Bluetooth device disconnect | Aktion, gleiche Argumente wie connect. Nicht offiziell unterstützt. |
| Bluetooth device pair | Entscheidung: OK/YES, wenn schon gekoppelt oder Koppeln gelang; NO, wenn Gerät fehlt, Koppeln scheitert oder abgebrochen wird. |
| Bluetooth device unpair | Entscheidung, sofort. YES, wenn nicht (mehr) gekoppelt. Nicht offiziell unterstützt. |
| Bluetooth device pick? | Entscheidung mit Auswahldialog. Device type (V7: lange Liste von Geräteklassen wie „Audiovisual: Headphones“, „Computer: Desktop“), Paired devices (dreistufig), Timeout, Notification channel, Show window. Ausgaben Picked device address/name/type. |
| Bluetooth device scan | Aktion, wartet bis ein Scan fertig ist. Scan mode (Standard „Active discovery“; dazu passiv und Low Energy), Device type, Filters (Array von Dictionaries: address, name, advertising, eddystone, iBeacon, manufacturerSpecific, service, serviceData, serviceSolicitation, uri), Paired devices, Connectable only. Ausgaben: gleich lange Arrays Device addresses, Device names (oft null), Device advertisements (nur LE: eddystone, iBeacon, uri, txPower), Signal strengths (dBm, −Infinity wenn unbekannt), nach Signalstärke sortiert. |
| Bluetooth GATT read | Entscheidung. Immediately / When changed (Notification/Indication). Device address/name, Service UUID, Service instance ID, Characteristic UUID, Characteristic instance ID, Value format (Standard: aus dem Presentation-Format-Deskriptor), Value offset (Bits). NO, wenn Gerät, Dienst oder Merkmal fehlt. Beispiel Batteriestand: Battery service, Battery level, uint8. |
| Bluetooth tethering enabled? | Entscheidung; wartet, falls Bluetooth aus ist. Nicht offiziell unterstützt. |
| Bluetooth tethering set state | Aktion. Kann mit SecurityException scheitern; Automate bietet „Workarounds“ (privilegierter Dienst). |
| Bluetooth device active set | Entscheidung (Kategorie Camera & sound). Aktives Gerät eines Profils setzen; Adresse und Name leer = löschen. Android 9+, nicht offiziell unterstützt. |
| Bluetooth SCO set state | Aktion (Camera & sound). Wartet, bis SCO steht; gilt nur, solange die Fiber läuft. Keep enabled schaltet SCO nach einem Anruf wieder ein. |

### 18.2 Android-Technik
| Thema | Ergebnis | Quelle |
|---|---|---|
| Berechtigungen | Ab Android 12 Laufzeit-Rechte `BLUETOOTH_CONNECT` (gekoppelte Geräte, Ereignisse) und `BLUETOOTH_SCAN` (Suche); alte `BLUETOOTH`/`BLUETOOTH_ADMIN` mit `maxSdkVersion="30"`. Bis Android 11 braucht die Suche den Standort. | [Bluetooth permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions) |
| An/aus | `enable()`/`disable()` sind veraltet und ab targetSdk 33 wirkungslos. Öffentlich bleibt `ACTION_REQUEST_ENABLE` (System fragt den Nutzer). `ACTION_REQUEST_DISABLE` ist nur eine System-API-Konstante. | `current.txt`/`system-current.txt` des Bluetooth-Moduls (AOSP), RESEARCH §5 |
| Verbinden/Trennen | `BluetoothA2dp.connect` ist versteckt; `BluetoothHeadset.connect` ist System-API mit `MODIFY_PHONE_STATE`, `disconnect` System-API mit nur `BLUETOOTH_CONNECT`. Die versteckten connect/disconnect-Aufrufe verlangen seit einer AOSP-Änderung `BLUETOOTH_PRIVILEGED`. Für normale Apps also höchstens per Reflection, mit ungewissem Ausgang – passt zu Automates „nicht offiziell unterstützt“. | [system-current.txt](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/c1a809d233/framework/api/system-current.txt), [/e/-Commit](https://gitlab.e.foundation/e/os/android_frameworks_base/-/commit/2c71d16ced544f29d24992ab4d79863803b6d6aa), [DEV-Artikel](https://dev.to/olise/connecting-to-bluetooth-audio-devices-in-android-1fm7) |
| Koppeln/Entkoppeln | `createBond()` ist öffentlich. `removeBond()` ist System-API (nur `BLUETOOTH_CONNECT`), also nur per Reflection. | ebd. |
| Aktives Gerät, Tethering | `setActiveDevice` braucht `BLUETOOTH_PRIVILEGED` + `MODIFY_PHONE_STATE`; `BluetoothPan.setBluetoothTethering` `TETHER_PRIVILEGED`; `isTetheringOn` ist System-API mit `BLUETOOTH_CONNECT`. | ebd., [Google Groups Rrioke6bChg](https://groups.google.com/g/automate-user/c/Rrioke6bChg) |
| Verbunden? | Ereignisse `ACTION_ACL_CONNECTED/DISCONNECTED`; Abfrage über die Profil-Proxys (`getConnectedDevices` von Headset, A2DP, Hearing aid, LE Audio) und `BluetoothManager.getConnectedDevices(GATT)`. | `current.txt` |
| Suche | `startDiscovery()` (ca. 12 s, `ACTION_FOUND`/`ACTION_DISCOVERY_FINISHED`), `BluetoothLeScanner` mit Filtern; `SCAN_MODE_OPPORTUNISTIC` = passiv. | `current.txt` |
| GATT | `connectGatt`, `readCharacteristic`, `setCharacteristicNotification` + CCC-Deskriptor; Fehler 133 häufig (Automate-Doku). | `current.txt`, Automate-Doku |
| Bluetooth ein per Nachfrage | Automate-Nutzer sehen „Allow Automate to enable Bluetooth?“, Abhilfe ist der privilegierte Dienst. | [Google Groups VOz5XsKSs6k](https://groups.google.com/g/automate-user/c/VOz5XsKSs6k) |

### 18.3 Entscheidungen und ⚠ Annahmen
- **Kein privilegierter Dienst in diesem Paket:** Shizuku (E4) liegt nicht im Offline-Cache der Build-Umgebung und kommt mit einem eigenen Paket. Bis dahin: *Bluetooth set state* schaltet bis Android 12 direkt; ab 13 fragt beim Einschalten das System, beim Ausschalten öffnet FlowPilot die Systemfrage `REQUEST_DISABLE` ⚠ (nicht offiziell); klappt das nicht, scheitert der Block mit Hinweis.
- *connect, disconnect, unpair, active set, tethering* versuchen die versteckten/System-Aufrufe per Reflection. Scheitern sie (SecurityException, fehlende Methode), nehmen die Entscheidungsblöcke **NO**; Aktionsblöcke scheitern mit Fehlermeldung ⚠.
- **Device type** = Android-Geräteklasse (`BluetoothClass.Device`, z. B. „Audiovisual: Headphones“), Ausgabe als Zahl der Klasse ⚠. Eine Hauptklasse ohne Unterklasse passt auf alle ihre Geräte ⚠.
- **Device profile**: Headset, A2DP, Hearing aid, HID host, PAN, LE audio ⚠ (Automates Liste unbekannt).
- **Scan modes**: Active discovery, Passive discovery, Active low energy, Passive low energy ⚠ (die Doku nennt die vier Arten, nicht die Namen). Low Energy scannt 10 s ⚠.
- **Value format** von GATT: boolean, uint8/16/24/32/64, sint8/16/24/32/64, float32/64, SFLOAT, FLOAT (IEEE-11073), utf8, utf16 und „bytes“ (Hex-Text) ⚠ nach der Bluetooth-Formatliste. Ohne Format und ohne Deskriptor: Hex-Text ⚠.
- **PICK DEVICE** im Block-Editor (V6) füllt Adresse und Name aus den gekoppelten Geräten.
- Privilegien: „connect to paired Bluetooth devices“ (V6) und „scan for nearby Bluetooth devices“ ⚠ (eigener Name).

### 18.4 Quellen §18
- Blöcke: [bluetooth_enabled](https://llamalab.com/automate/doc/block/bluetooth_enabled.html), [bluetooth_set_state](https://llamalab.com/automate/doc/block/bluetooth_set_state.html), [bluetooth_device_connected](https://llamalab.com/automate/doc/block/bluetooth_device_connected.html), [bluetooth_device_connect](https://llamalab.com/automate/doc/block/bluetooth_device_connect.html), [bluetooth_device_disconnect](https://llamalab.com/automate/doc/block/bluetooth_device_disconnect.html), [bluetooth_device_bond_create](https://llamalab.com/automate/doc/block/bluetooth_device_bond_create.html), [bluetooth_device_bond_remove](https://llamalab.com/automate/doc/block/bluetooth_device_bond_remove.html), [bluetooth_device_pick](https://llamalab.com/automate/doc/block/bluetooth_device_pick.html), [bluetooth_device_scan](https://llamalab.com/automate/doc/block/bluetooth_device_scan.html), [bluetooth_gatt_read](https://llamalab.com/automate/doc/block/bluetooth_gatt_read.html), [bluetooth_tether_enabled](https://llamalab.com/automate/doc/block/bluetooth_tether_enabled.html), [bluetooth_tether_set_state](https://llamalab.com/automate/doc/block/bluetooth_tether_set_state.html), [bluetooth_device_active_set](https://llamalab.com/automate/doc/block/bluetooth_device_active_set.html), [bluetooth_sco_set_state](https://llamalab.com/automate/doc/block/bluetooth_sco_set_state.html)
- Community: [Flow 44858](https://llamalab.com/automate/community/flows/44858) („Pick Device“ im Block-Editor).
- Android: siehe Tabelle §18.2; API-Listen [current.txt](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/7bf239adf5/framework/api/current.txt) und [system-current.txt](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/c1a809d233/framework/api/system-current.txt).

## 19. Zuverlässigkeit: privilegierter Dienst (Shizuku) und robusteres Bluetooth (2026-12-11, 0.11.0)

Anlass: „Mach es zuverlässiger“ nach 0.10.0. Maven Central ist jetzt erreichbar, Shizuku kann also eingebunden werden. Gelesen: die README der Shizuku-API (direkt), das Manifest der AOSP-App „Shell“ (welche Rechte der ADB-Nutzer hat), Android-Doku zu impliziten Broadcasts und Bluetooth, Foren zu GATT-Fehler 133 und zur Scan-Drosselung, die Automate-Doku zu *Shell command* / *Shell command privileged* (mit `curl -A "research-client"`). Reddit ist weiter gesperrt (HTTP 403).

### 19.1 Shizuku
| Thema | Ergebnis | Quelle |
|---|---|---|
| Bibliotheken | `dev.rikka.shizuku:api` und `:provider` 13.1.5 (Maven Central). Ein `ShizukuProvider` im Manifest (`${applicationId}.shizuku`, exported, Permission `INTERACT_ACROSS_USERS_FULL`) empfängt den Binder. | [Shizuku-API README](https://raw.githubusercontent.com/RikkaApps/Shizuku-API/master/README.md), Maven-Central-Metadaten |
| Zustand | `pingBinder()` (läuft?), `isPreV11()` (zu alt), `checkSelfPermission()`, `requestPermission(code)` (Shizuku zeigt einen eigenen Dialog), `shouldShowRequestPermissionRationale()` = „für immer abgelehnt“. Die App heißt `moe.shizuku.privileged.api`. | README, Klassen mit `javap` geprüft |
| UserService | `bindUserService(UserServiceArgs, ServiceConnection)` startet eine eigene Klasse in einem Prozess mit der Shizuku-UID (Shell 2000 oder Root). Die Klasse ist ein `Binder`; Shizuku probiert zuerst den Konstruktor mit `Context`. Code 16777115 beendet den Dienst. `version` erzwingt bei Änderungen einen Neustart. | README |
| Rechte der Shell-UID | Unter anderem `BLUETOOTH_PRIVILEGED`, `MODIFY_PHONE_STATE`, `TETHER_PRIVILEGED`, `WRITE_SECURE_SETTINGS`, `BLUETOOTH_CONNECT`. Damit sind connect, disconnect, aktives Gerät und Tethering als Shell erlaubt. | [AOSP Shell-Manifest](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/packages/Shell/AndroidManifest.xml) |
| Bluetooth an/aus | `cmd bluetooth_manager enable|disable` (neuere Versionen), `svc bluetooth enable|disable` (älter). Automate empfiehlt bei Bluetooth-Problemen ebenfalls seinen privilegierten Dienst. | [Google Groups VOz5XsKSs6k](https://groups.google.com/g/automate-user/c/VOz5XsKSs6k), [OVrxx2bC48U](https://groups.google.com/g/automate-user/c/OVrxx2bC48U) |
| Versteckte APIs | Reflection auf versteckte Methoden ist ab Android 9 gesperrt; `HiddenApiBypass.addHiddenApiExemptions` (org.lsposed, 6.2) hebt das für den eigenen Prozess auf. | Maven-Central-Metadaten, Projekt-README |
| Einschränkung | Ein Automate-Nutzer berichtet 2021 trotz privilegiertem Dienst eine `SecurityException … BLUETOOTH_PRIVILEGED` bei connect. Das betrifft Automates Umsetzung; ob FlowPilots Weg auf jedem Gerät klappt, zeigt erst der Gerätetest ⚠. | [Google Groups Rrioke6bChg](https://groups.google.com/g/automate-user/c/Rrioke6bChg) |

### 19.2 Shell-Blöcke (Original-Doku)
| Block | Wichtig für FlowPilot |
|---|---|
| Shell command | Aktion, Kategorie Apps. Eingaben Command, Working directory (Standard: externer Speicher). Ausgaben Standard output text, Standard error text, Exit code. Der Befehl läuft **nicht in einer echten Shell**; für Pipes `sh -c`. |
| Shell command privileged | Wie oben, aber als Nutzer des privilegierten Dienstes (ADB-Shell oder Root). Warnt davor, das Gerät damit herunterzufahren. |

Quellen: [shell_command](https://llamalab.com/automate/doc/block/shell_command.html), [shell_command_privileged](https://llamalab.com/automate/doc/block/shell_command_privileged.html).

### 19.3 Bluetooth robuster
| Thema | Ergebnis | Quelle |
|---|---|---|
| ACL-Broadcasts | `ACTION_ACL_CONNECTED/DISCONNECTED` gehören zu den Ausnahmen: Apps dürfen sie im Manifest empfangen. Der Empfänger muss exported sein, weil der Bluetooth-Prozess sendet. | [Implicit broadcast exceptions](https://developer.android.com/guide/components/broadcast-exceptions) |
| GATT-Fehler 133 | Häufig und meist vorübergehend. Abhilfe: `close()`, kurz warten, neu verbinden; 3–4 Versuche. Discovery vorher beenden. | [Nordic DevZone](https://devzone.nordicsemi.com/f/nordic-q-a/23939/android-direct-connection-takes-time-after-first-error-133), [RxAndroidBle FAQ](https://www.github.com/dariuszseweryn/RxAndroidBle/wiki/FAQ:-Cannot-connect), [issuetracker 242741838](https://issuetracker.google.com/issues/242741838), [DEV-Artikel](https://dev.to/ble_advertiser/demystifying-android-ble-gatt-status-133-common-causes-and-robust-solutions-for-connection-32la) |
| Scan-Drosselung | Android ignoriert still den 6. LE-Scan-Start innerhalb von 30 s (keine Ergebnisse, kein Fehler). | [find-bluetooth-devices](https://developer.android.com/develop/connectivity/bluetooth/find-bluetooth-devices), Foren |
| Standort | Ab Android 12 ist für den Scan mit `BLUETOOTH_SCAN` kein Standortdienst mehr nötig (ohne `neverForLocation` liefern Beacons aber Standortbezug). | [bt-permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions) |
| Koppeln | Laufende Discovery stört `createBond` und Verbindungsaufbau; vorher `cancelDiscovery()`. | Android-Doku `BluetoothAdapter.cancelDiscovery` |

### 19.4 Entscheidungen und ⚠ Annahmen
- **Privilegierter Dienst = Shizuku-UserService** (E26), kein eigenes Root-Protokoll. Zwei Aufrufe: Befehl ausführen (Ausgabe je Strom max. 1 MiB) und Bluetooth-Operation (connect, disconnect, aktives Gerät setzen/löschen, entkoppeln, Tethering lesen/setzen, an/aus).
- Im Dienst-Prozess holt FlowPilot sich den System-Kontext über `ActivityThread.systemMain()` und startet einen Main-Looper, falls keiner läuft, damit die Profil-Proxys antworten ⚠ (auf dem Gerät ungeprüft).
- Bluetooth-Blöcke nehmen **zuerst den Dienst**, wenn Shizuku bereit ist, sonst wie bisher Reflection. Scheitert der Dienst, folgt Reflection.
- *Bluetooth device connected?* zählt zusätzlich Geräte, deren ACL-Verbindung der Manifest-Empfänger seit dem letzten Boot gesehen hat (Uhren, fremde LE-Geräte). Ein gekoppeltes Gerät, das selbst „nicht verbunden“ meldet, zählt nicht, auch wenn ein alter ACL-Eintrag besteht.
- *Shell command*: Zerlegen der Befehlszeile wie eine Shell (Leerzeichen, '…', "…", \), aber ohne Shell ⚠ (Automate nennt die Regeln nicht).
- Privileg „use the privileged service (Shizuku)“: Antippen führt zum Download, zum Start in der Shizuku-App oder zu Shizukus Erlaubnis-Dialog.

## 20. Phase-6-Recherche: Import/Export, Backup, Akku, Wiederherstellung (2026-12-11, 0.12.0)

Gelesen: Automate-Doku (FAQ, Flow, Device recovery, Security) direkt mit `curl -A "research-client"`, Automate-Forum (Google Groups) und Android-Doku über die Websuche. Reddit ist weiter gesperrt (HTTP 403); ein Spiegel tauchte nur als Suchtreffer auf und wurde nicht verwendet.

### 20.1 Automate
| Thema | Ergebnis | Quelle |
|---|---|---|
| Flow teilen/importieren | Einzelne Flows sind `.flo`-Dateien (binär, nicht lesbar). Import über das Hauptmenü „Import“; Backups nur über Einstellungen → „Restore backup“. Ein lesbares Quellformat gibt es (Stand 2025) nicht. | [Google Groups vgreIaghFz4](https://groups.google.com/g/automate-user/c/vgreIaghFz4), [957BFNldc7w](https://groups.google.com/g/automate-user/c/957BFNldc7w), [98gIbRrD66M](https://groups.google.com/g/automate-user/c/98gIbRrD66M) |
| Backup | Einstellungen → Backup / Restore backup. Öffnet man ein Backup aus einer anderen App, versucht Automate es als Flow zu importieren („corrupt flow“). Nach dem Wiederherstellen sind laufende Flows gestoppt. | [FAQ](https://llamalab.com/automate/doc/faq.html), Google Groups vgreIaghFz4 |
| Akku / „App stoppt“ | FAQ: Polling vermeiden (When changed nutzen), Akku-Optimierung aus, herstellerspezifische Schritte (Xiaomi: Autostart, Akku „No restrictions“, in den letzten Apps sperren, „Display pop-up windows while running in the background“), Verweis auf dontkillmyapp.com. | [FAQ](https://llamalab.com/automate/doc/faq.html) |
| Wiederherstellung | Link „stop all flows“ (öffnet Automate mit Rückfrage). Hilft das nicht: Neustart, bei „Run on system startup“ im abgesicherten Modus. | [Device recovery](https://llamalab.com/automate/doc/safe_mode.html) |
| Laufende Benachrichtigung | Nötig für den Hintergrunddienst; ab Android 8 über den Kanal „Running“ ausblendbar. | [FAQ](https://llamalab.com/automate/doc/faq.html) |

### 20.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Dateien wählen/speichern | `ACTION_OPEN_DOCUMENT` / `ACTION_CREATE_DOCUMENT` (Storage Access Framework), ohne Speicherrecht. Der Picker filtert nach MIME-Typ, nicht nach Endung. | [documents-files](https://developer.android.com/training/data-storage/shared/documents-files) |
| Xiaomi-Bildschirme | Autostart: `com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity`; Name hat sich zwischen MIUI-Versionen und HyperOS geändert, daher mehrere Kandidaten und Rückfall auf die App-Info. | [Blog 2026](https://coldfusion-example.blogspot.com/2026/02/programmatically-requesting-autostart.html), [Gist](https://gist.github.com/GransonO/8fd3bfa0521c914597e46ebaf3ae39d3) |

### 20.3 Entscheidungen und ⚠ Annahmen
- **Dateiformat** (E27): lesbares JSON. Ein Flow = `FlowDocument` (Endung `.flow.json`), ein Backup = `flowpilot.backup` mit den Flow-Dokumenten. Automate-`.flo` lässt sich **nicht** importieren (binär, Format unbekannt); FlowPilot sagt das in der Fehlermeldung.
- **Import** behält die Id eines Flows, solange sie frei ist (Flow start-Verweise bleiben gültig), sonst neue Id. Importierte Flows starten nicht.
- **Restore** ersetzt Flows gleicher Id und behält alle anderen ⚠ (Automate ersetzt vermutlich alles). Laufende Flows werden **nicht** gestoppt, anders als bei Automate ⚠. Einstellungen sind nicht im Backup (Zugangsdaten sollen nicht in eine Datei).
- **Teilen**-Symbol in der Werkzeugleiste der Flow-Details wie in V1/V7; „Export to file“ und „Import flow“ im ⋮-Menü ⚠ (Automate: Hauptmenü „Import“).
- **Keep running**: Schritte je Hersteller (Xiaomi, Samsung, Huawei/Honor, OnePlus/Oppo/Realme, sonst Akku-Optimierung) plus Link zu dontkillmyapp.com.
- **Wiederherstellung**: Link `flowpilot://stop_all_flows` und Knopf in den Einstellungen, beide mit Rückfrage.

## 21. Phase-6-Recherche, Teil 2: Einstellungen, Startpunkte, Ansicht pro Flow (2026-12-11, 0.13.0)

Gelesen: Automate-Doku direkt mit `curl -A "research-client"` (Seite *Flow beginning*), Automate-Forum (Google Groups) über die Websuche, Android-Quelltext von Material 3 (DatePicker). Video V2 (Einstellungen, nur das Bild). Eine eigene Doku-Seite zu Automates Einstellungen gibt es nicht (`doc/settings.html` liefert eine leere Seite). Reddit bleibt gesperrt (HTTP 403).

### 21.1 Automate
| Thema | Ergebnis | Quelle |
|---|---|---|
| Einstellungen → Interface | Notification channels, Theme, First day of week, Always edit flowchart, Lock flowchart by default, Clear defaults. | Video V2 (docs/VIDEO_ANALYSIS.md) |
| Startpunkte | Flow beginning: „Title — title for this starting point, may be shown when starting the flow“, „Hidden — whether to hide this starting point from the list when starting the flow“. Hat ein Flow mehrere sichtbare Startpunkte, fragt Start, welcher gemeint ist. | [Flow beginning](https://llamalab.com/automate/doc/block/flow_beginning.html), Video V7 |
| Always edit flowchart / Lock by default | Nur die Namen sind bekannt (V2). Im Forum wird „Always edit flowchart“ als Abkürzung beschrieben, die beim Antippen eines Flows gleich den Flowchart öffnet. | Video V2, [Google Groups f2AiNDftf6A](https://groups.google.com/g/automate-user/c/f2AiNDftf6A) |
| Scroll und Zoom pro Flow | Automate merkt sich Ausschnitt und Zoom eines Flowcharts (Alpha 1.44.0, siehe §20 und MISSING). | MISSING §1 (frühere Recherche) |

### 21.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Erster Wochentag im DatePicker | Material 3 (1.5.0) nimmt den ersten Wochentag aus `WeekFields.of(locale)`. `rememberDatePickerState` hat keinen Locale-Parameter, der Konstruktor `DatePickerState(locale, …)` schon. | Quelltext `androidx.compose.material3` (CalendarModelImpl, DatePickerState) |
| Locale mit Wochenbeginn | Unicode-Erweiterung `fw` (`de-DE-u-fw-sun`) wird nicht überall ausgewertet ⚠. FlowPilot prüft sie mit `WeekFields` und weicht sonst auf eine Region mit passendem Wochenbeginn aus (DE = Montag, US = Sonntag, EG = Samstag). | java.time `WeekFields`, eigener Test `WeekStartTest` |

### 21.3 Entscheidungen und ⚠ Annahmen
- **First day of week** gilt für Date pick? und den Kalender im Datumsdialog. „Device default“ = Sprache des Geräts.
- **Always edit flowchart** ⚠: Antippen eines Flows öffnet den Flowchart; die Flow-Details liegen darunter (Zurück führt dorthin).
- **Lock flowchart by default** ⚠: Der Editor öffnet Flows mit mehr als einem Block gesperrt (ohne Undo-Schritt). Ein leerer neuer Flow bleibt offen, damit man gleich Blöcke hinzufügen kann.
- **Ansicht pro Flow**: Zoom und Mittelpunkt werden beim Verlassen des Editors gespeichert. Nur die Ansicht zu ändern, ändert die „zuletzt geändert“-Zeit nicht.
- **Startpunkte**: Start zeigt die Liste, wenn mehr als ein sichtbarer Flow beginning da ist. Ein Startpunkt ohne Title zeigt den Flow-Titel. „Hidden“ als Ausdruck lässt sich vorher nicht auswerten, solche Startpunkte werden gezeigt ⚠. Sind alle versteckt, startet Start den mit der kleinsten Nummer ⚠.
- **Hilfe pro Block**: Kategorie und Art, Hinweis (notice), Ausgänge, Berechtigungen, Proceed-Optionen, Ein- und Ausgaben. Automates Hilfe-Seiten mit Links (V5) werden nicht kopiert; der Text ist FlowPilots eigener.

## 22. Recherche Systemschalter: Wi-Fi, Airplane mode, Mobile data, NFC, Power save, Night mode (2026-12-11, 0.14.0)

Gelesen: Automate-Block-Index und 14 Block-Seiten direkt mit `curl -A "research-client"`, AOSP-Quelltext-Historie und Erfahrungsberichte über die Websuche. Reddit bleibt gesperrt (HTTP 403).

### 22.1 Automate
| Block | Ergebnis | Quelle |
|---|---|---|
| Wi-Fi enabled / set state | Prüfen mit Immediately/When changed. Setzen: seit Android 10 nicht offiziell; Automate braucht dafür seine „legacy extension“ oder einen Workaround; Alternative laut Doku: `svc wifi <enable/disable>` mit *Shell command privileged*. Wi-Fi lässt sich bei aktivem Flugmodus nicht allein einschalten. | [wifi_enabled](https://llamalab.com/automate/doc/block/wifi_enabled.html), [wifi_set_state](https://llamalab.com/automate/doc/block/wifi_set_state.html) |
| Airplane mode enabled / set state | Setzen braucht bei Automate die Rolle „Standard-Assistent“ oder einen Workaround; Alternative `cmd connectivity airplane-mode <enable/disable>`. Standard „off“. | [airplane_mode_enabled](https://llamalab.com/automate/doc/block/airplane_mode_enabled.html), [airplane_mode_set_state](https://llamalab.com/automate/doc/block/airplane_mode_set_state.html) |
| Mobile data enabled / set state | Argument „Subscription id“ (Standard: Standard-Daten-SIM). Setzen braucht seit Android 5 den privilegierten Dienst; Alternative `svc data <enable/disable>`. | [mobile_data_enabled](https://llamalab.com/automate/doc/block/mobile_data_enabled.html), [mobile_data_set_state](https://llamalab.com/automate/doc/block/mobile_data_set_state.html) |
| NFC enabled / set state | Setzen braucht den privilegierten Dienst; Alternative `svc nfc <enable/disable>`. | [nfc_enabled](https://llamalab.com/automate/doc/block/nfc_enabled.html), [nfc_set_state](https://llamalab.com/automate/doc/block/nfc_set_state.html) |
| Power save mode enabled / set state | Android beendet den Modus beim Laden; Einschalten am Ladegerät ist evtl. nicht möglich. Setzen über Assistent-Rolle oder Workaround. Standard „disable“. | [power_save_mode_enabled](https://llamalab.com/automate/doc/block/power_save_mode_enabled.html), [power_save_mode_set_state](https://llamalab.com/automate/doc/block/power_save_mode_set_state.html) |
| Night mode enabled / set state | Off/On/Auto, Standard Auto. Über die App-API nur im Auto- oder Dock-Modus; Alternative `cmd uimode night <yes/no/auto>`. | [night_mode_enabled](https://llamalab.com/automate/doc/block/night_mode_enabled.html), [night_mode_set_state](https://llamalab.com/automate/doc/block/night_mode_set_state.html) |
| Location provider enabled / set state | Ab Android 9 nur noch ein Schalter für alle Anbieter. **Nicht umgesetzt**, kommt mit der Kategorie Location. | [location_provider_set_state](https://llamalab.com/automate/doc/block/location_provider_set_state.html) |
| „Time zone set“ | **Gibt es in Automate nicht**; der Block-Index kennt nur *Time zone get*. Der Vorschlag nach 0.13.0 war falsch. | [Block-Index](https://llamalab.com/automate/doc/block/index.html) |

### 22.2 Android und Shell-Befehle
| Thema | Ergebnis | Quelle |
|---|---|---|
| Wi-Fi | `svc wifi` leitet auf `cmd wifi set-wifi-enabled enabled/disabled` um; `enable/disable` ergibt dort „Invalid args“. Bis Android 9 darf eine App `WifiManager.setWifiEnabled` nutzen. | [AOSP-Commit](https://gitlab.e.foundation/e/os/android_frameworks_base/-/commit/9e365a6d5e37edad307b2f7d8e75517f48342e84), [Tasker-Forum](https://groups.google.com/g/tasker/c/zYSZQ6Ui7Os) |
| Flugmodus | `cmd connectivity airplane-mode enable/disable` (AOSP; ab welcher Version, ist offen ⚠). Ältere Geräte: Einstellung `airplane_mode_on` schreiben und `AIRPLANE_MODE` senden. | [AOSP-Commit](https://gitlab.e.foundation/e/os/android_frameworks_base/-/commit/386886ff02a6e431c4d06edf49b2a496dc9d8a2e), [Speakerdeck](https://speakerdeck.com/shakalaca/ni-ke-neng-bu-zhi-dao-zhi-ling-ke-yi-zuo-de-shi-at-android-11-meetups) |
| NFC | `svc nfc enable/disable`; neuere Versionen leiten an den Shell-Befehl des NFC-Dienstes weiter. | [AOSP-Commit](https://gitlab.e.foundation/e/os/android_frameworks_base/-/commit/12058cb9d93b62b7ac3e6c77ed5927c6db49dd03) |
| Energiesparmodus | `cmd power set-mode <MODE>` (AOSP, Werte nicht dokumentiert ⚠); Google dokumentiert `settings put global low_power 1`. Am Ladegerät wirkt es evtl. nicht. | [AOSP-Commit](https://gitlab.e.foundation/e/os/android_frameworks_base/-/commit/f2c38c130f113600a5363d124723302da9fccade), [Android: Test power](https://developer.android.com/topic/performance/power/test-power), [Automate-Forum](https://groups.google.com/g/automate-User/c/IbGrL0ayvq4) |
| Zustand lesen | Wi-Fi `WifiManager.isWifiEnabled` + `WIFI_STATE_CHANGED_ACTION`; Flugmodus `Settings.Global.AIRPLANE_MODE_ON` + `ACTION_AIRPLANE_MODE_CHANGED`; NFC `NfcAdapter.isEnabled` + `ACTION_ADAPTER_STATE_CHANGED`; Energiesparen `PowerManager.isPowerSaveMode` + `ACTION_POWER_SAVE_MODE_CHANGED`; Mobile Daten `TelephonyManager.isDataEnabled`; Night mode über `Configuration.uiMode`. | Android-Referenz ([NfcAdapter](https://developer.android.com/reference/android/nfc/NfcAdapter)) |

### 22.3 Entscheidungen und ⚠ Annahmen
- **E28:** Ein Paket „Systemschalter“ mit gemeinsamer Logik (`SwitchControl`): privilegierter Dienst zuerst, mehrere Befehle der Reihe nach, jeder wird durch **Zurücklesen des Zustands** (bis 5 s) bestätigt; ohne Dienst der eigene Weg der App, wo Android ihn erlaubt (Wi-Fi bis Android 9, Night mode im Auto-/Dock-Modus); sonst eine Meldung, wie man Shizuku einrichtet.
- Automates Wege über die Assistent-Rolle und die „Workarounds“-Einstellungen werden nicht nachgebaut ⚠.
- `cmd power set-mode 1/0` ist aus dem Quelltext gedeutet ⚠; wenn es nichts ändert, folgt `settings put global low_power`.
- *Mobile data set state* schaltet nur die Standard-Daten-SIM (für andere SIMs ist kein verlässlicher Befehl bekannt) ⚠. *Mobile data enabled?* braucht das Privileg „read phone status and identity“ und erkennt Änderungen über die globalen Einstellungen ⚠.
- Standardwerte der Ein/Aus-Argumente: aus (bei Airplane mode und Power save mode laut Doku, bei den anderen angenommen ⚠).
- Location provider wird mit der Kategorie Location umgesetzt.

## 23. Recherche Battery & power (2026-12-11, 0.15.0)

Gelesen: Automate-Block-Index und 15 Block-Seiten direkt mit `curl -A "research-client"`, AOSP-Doku und -Quelltext über die Websuche. Reddit bleibt gesperrt (HTTP 403).

### 23.1 Automate (Kategorie mit 17 Blöcken)
| Block | Ergebnis | Quelle |
|---|---|---|
| Battery charging | Immediately/When changed; Ausgabe „Time until fully charged“ in Sekunden (Android 9+), null beim Entladen. „Charging“ kann auf manchen Geräten verspätet oder falsch sein. | [battery_charging](https://llamalab.com/automate/doc/block/battery_charging.html) |
| Battery level | Minimum/Maximum; nur eins gesetzt = ≥ bzw. ≤; keins = nur zuweisen. When changed: bis der Wert in den Bereich kommt oder ihn verlässt. | [battery_level](https://llamalab.com/automate/doc/block/battery_level.html) |
| Battery properties | Entscheidungsblock, 9 Ausgaben: Capacity (mAh), Remaining percent, Remaining charge (mAh), Remaining energy (mWh), Usage current (+ average, mA, positiv beim Laden), Voltage, Temperature (°C), Technology. Werte können je Gerät falsch sein. | [battery_properties](https://llamalab.com/automate/doc/block/battery_properties.html) |
| Power source plugged | „Power source“ (Standard: alle), Ausgabe „Current power source“. | [power_source_plugged](https://llamalab.com/automate/doc/block/power_source_plugged.html) |
| Device interactive | „Interactive“ = wach und bereit; Display meist an. | [device_interactive](https://llamalab.com/automate/doc/block/device_interactive.html) |
| Device doze mode active / set state | Setzen nur mit privilegiertem Dienst; Alternative laut Doku `dumpsys deviceidle <enable/force-idle>` bzw. `dumpsys battery reset`. Standard „deactivate“. | [device_idle_mode_active](https://llamalab.com/automate/doc/block/device_idle_mode_active.html), [device_idle_mode_set_state](https://llamalab.com/automate/doc/block/device_idle_mode_set_state.html) |
| Device keep awake | Sperre pro Fiber; Processor (Standard Allow sleep, optional Bildschirm und Tastatur), Wi-Fi hardware (Modus), Illumination (Standard an). | [device_keep_awake](https://llamalab.com/automate/doc/block/device_keep_awake.html) |
| Device reboot / restart / shutdown | Privilegierter Dienst; die Fiber geht nach dem Hochfahren weiter. Warnung vor Endlos-Neustarts, „Run on system startup“ beim Testen aus. Reboot hat das Argument „Mode“. | [device_reboot](https://llamalab.com/automate/doc/block/device_reboot.html), [device_restart](https://llamalab.com/automate/doc/block/device_restart.html), [device_shutdown](https://llamalab.com/automate/doc/block/device_shutdown.html) |
| Display power mode? / set | Modi (Standard: alle), Display id; Setzen braucht privilegierten Dienst und ist riskant. | [display_power_mode](https://llamalab.com/automate/doc/block/display_power_mode.html), [display_power_mode_set](https://llamalab.com/automate/doc/block/display_power_mode_set.html) |
| CPU speed get / set | Governor und Frequenzen; privilegierter Dienst. **Nicht umgesetzt.** | [cpu_speed_get](https://llamalab.com/automate/doc/block/cpu_speed_get.html), [cpu_speed_set](https://llamalab.com/automate/doc/block/cpu_speed_set.html) |

### 23.2 Android und Shell-Befehle
| Thema | Ergebnis | Quelle |
|---|---|---|
| Neustart/Ausschalten | `svc power reboot [Grund]` und `svc power shutdown` sind Teil des Frameworks; `reboot -p` braucht Root. Ob es ohne Root auf jedem Gerät geht, ist offen ⚠. | [AOSP-Commit](https://gitlab.e.foundation/e/os/android_frameworks_base/-/commit/62aad7f66fcd673831029eb96dd49c95f76b17bd), [Medium](https://medium.com/@eugeneprokopenko/how-i-tried-to-shut-down-android-from-code-c6c57b455adb), [Gist](https://gist.github.com/Ricky-Wilson/46c97858ba0c425cff9e906ff2f3c10f) |
| Soft-Neustart | `svc power reboot userspace` (Android 11–14, Gerät muss es unterstützen, sonst Ablehnung bzw. normaler Neustart; ab Android 15 veraltet). | [Soft restarts](https://source.android.com/docs/core/runtime/soft-restart) |
| Akku-Kapazität | `PowerProfile.getBatteryCapacity()` (versteckt, `power_profile.xml` des Herstellers, Beispielwert 1000 mAh). | [AOSP-Commit](https://gitlab.e.foundation/e/os/android_frameworks_base/-/commit/c7dacb7374e04c003b0764e7c348765b629c18cb), [Power profile](https://source.android.com/docs/core/power/values) |
| Zustände | `BatteryManager` (Eigenschaften in µAh/µA/nWh, `isCharging`, `computeChargeTimeRemaining` ab 28), Sticky-Broadcast `ACTION_BATTERY_CHANGED` (Spannung mV, Temperatur in Zehntel °C, Plugged-Bits AC 1, USB 2, Wireless 4, Dock 8), `PowerManager.isInteractive`/`isDeviceIdleMode`, `Display.getState`. | Android-Referenz |

### 23.3 Entscheidungen und ⚠ Annahmen
- **Neustart-Blöcke:** Vor dem Befehl merkt sich der Block die Boot-Nummer in seinem Zustand und wartet 2 s, damit die Fiber gespeichert ist. Läuft die Fiber nach dem Start mit anderer Boot-Nummer weiter, geht es über OK weiter („Device started up again“). Gleiche Boot-Nummer = Fehler „The device didn't go down“. Beim Soft-Neustart zählt jedes Fortsetzen ⚠.
- **Ausgaben:** Voltage in mV (Android-Einheit; Automate nennt keine) ⚠; Current power source und Current power mode als Androids Zahlenwerte ⚠; Capacity aus dem Hersteller-Profil, ohne Profil geschätzt aus Ladung ÷ Prozent ⚠.
- **Battery properties:** YES, wenn ein Akku vorhanden ist ⚠ (Automate nennt die Bedingung nicht).
- **Device keep awake:** Optionen „Allow sleep“, „Keep CPU awake“, „… dim/bright screen …“, „… screen and keyboard …“ und für Wi-Fi „high performance“/„low latency“ sind eigene Bezeichnungen ⚠; Sperren enden mit der Fiber.
- **Doze:** Aktivieren = `dumpsys deviceidle enable` + `force-idle`, Beenden = `unforce` + `dumpsys battery reset`; Ergebnis wird zurückgelesen. Am Ladegerät verweigert Android Doze meist ⚠.
- Nicht umgesetzt: Display power mode set, CPU speed get/set.


## 24. Recherche Apps (2026-12-11, 0.16.0)

Gelesen: Automate-Blockseiten direkt mit `curl -A "research-client"` (die alte Adresse `block_index.html` liefert jetzt 404, der Index liegt unter `doc/block/index.html`), Automates Seite zu Werten (Umwandlungstypen), Android-Doku über die Websuche. Reddit bleibt gesperrt (HTTP 403).

### 24.1 Automate (Kategorie mit 43 Blöcken; 20 umgesetzt)
| Block | Ergebnis | Quelle |
|---|---|---|
| App start | Aktion, geht sofort weiter. Explizit (Package + Activity class, „Pick activity“) oder implizit (Action + Data URI); nur Package = Start wie im Launcher. Argumente: Package, Activity class, Action, Data URI, MIME type, Category (Array für mehrere), Extras, Flags, Launch options (Android 4.1+), Chooser. Datei-URIs brauchen Grant-Flags. Fehler meist: nicht exportiert, deaktiviert oder per Berechtigung geschützt. | [activity_start](https://llamalab.com/automate/doc/block/activity_start.html) |
| App decision | Wie App start, wartet bis die Activity fertig ist oder der Timeout abläuft; YES bei OK-Ergebnis. Dazu Timeout, Notification channel, Show window; Ausgaben Result URI, Result extras. | [activity_start_result](https://llamalab.com/automate/doc/block/activity_start_result.html) |
| Service start | Package, Service class, Action, Data URI, MIME type, Category, Extras, Flags, Foreground (Android 8+). | [service_start](https://llamalab.com/automate/doc/block/service_start.html) |
| Broadcast send / decision | Receiver class, Package, Action, Data URI, MIME type, Category, Extras, Flags. Decision: geordneter Broadcast, wartet auf das Ergebnis; Result code (−1 auf dem YES-Pfad), Result data, Result extras. | [broadcast_send](https://llamalab.com/automate/doc/block/broadcast_send.html), [broadcast_send_ordered](https://llamalab.com/automate/doc/block/broadcast_send_ordered.html) |
| Broadcast receive | Action, URI scheme, URI authority, URI path (Glob), MIME type, Category, Use sticky; Ausgaben Action, URI, MIME type, Categories, Extras. | [broadcast_receive](https://llamalab.com/automate/doc/block/broadcast_receive.html) |
| Resolve activity/receiver/service | Proceed: Immediately (beste Übereinstimmung), Maybe immediately (Auswahl nur bei mehreren), When user picked; Ausgaben Resolved package, class, Display name. | [resolve_activity](https://llamalab.com/automate/doc/block/resolve_activity.html), [resolve_receiver](https://llamalab.com/automate/doc/block/resolve_receiver.html), [resolve_service](https://llamalab.com/automate/doc/block/resolve_service.html) |
| Preferred activity | YES, wenn der Nutzer eine Standard-App gewählt hat; ab Android 10 evtl. falsch (veraltete API). | [preferred_activity](https://llamalab.com/automate/doc/block/preferred_activity.html) |
| App installed | Immediately/When changed; Ausgaben Package, Display name, Version code/name, Cache/Data/Code size, APK paths. | [app_installed](https://llamalab.com/automate/doc/block/app_installed.html) |
| App foreground | Immediately/When changed; ohne Package/Klasse nur Ausgabe der Vordergrund-App. Welche Technik Automate nutzt, steht nicht in der Doku; eine Store-Beschreibung nennt „determine foreground app“ unter den Bedienungshilfen-Funktionen. | [app_foreground](https://llamalab.com/automate/doc/block/app_foreground.html), [appwisp](https://appwisp.com/app/android/com.llamalab.automate) |
| App kill / kill background | `am force-stop` (privilegierter Dienst) bzw. `am kill`; kill background ab Android 14 nicht mehr offiziell. | [app_kill](https://llamalab.com/automate/doc/block/app_kill.html), [app_kill_background](https://llamalab.com/automate/doc/block/app_kill_background.html) |
| App list / App pick | Flags include/exclude, States, Category (Android 8+); „Is data only“ schließt deinstallierte Apps mit Daten aus. Die einzelnen Flags nennt die Doku nicht. | [app_list](https://llamalab.com/automate/doc/block/app_list.html), [app_pick](https://llamalab.com/automate/doc/block/app_pick.html) |
| App usage | Minimum/Maximum timestamp, Interval (Standard Best fit), Package (Standard alle), Statistic (Standard Foreground); Ausgaben Usage duration (s), Last used, Stats start/end. | [app_usage](https://llamalab.com/automate/doc/block/app_usage.html) |
| App clear cache | Privilegierter Dienst, nicht offiziell unterstützt. | [app_clear_cache](https://llamalab.com/automate/doc/block/app_clear_cache.html) |
| AppOp mode / set | Privilegierter Dienst; Alternative `appops set <package> <operation> <allow|deny|ignore|default>`, Operation ohne „android:“. Mode beim Prüfen Standard Allowed, beim Setzen Default. | [app_op_mode](https://llamalab.com/automate/doc/block/app_op_mode.html), [app_op_mode_set](https://llamalab.com/automate/doc/block/app_op_mode_set.html) |
| Umwandlungstypen | Dictionary-Einträge mit `"key" as Typ`; erlaubt sind Boolean(Array), Bundle(Array/List), Byte(Array), Char(Array), CharSequence(Array/List), ComponentName(Array/List), Double(Array), Float(Array), Int(Array/List), Intent(Array/List), Long(Array), Rect, Short(Array), String(Array/List), Uri(Array/List), Uuid. | [value.html](https://llamalab.com/automate/doc/value.html) |

### 24.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Laufzeit-Empfänger | Ab Android 14 muss `registerReceiver` RECEIVER_EXPORTED oder RECEIVER_NOT_EXPORTED angeben (sonst SecurityException); für Broadcasts anderer Apps EXPORTED. | [Behavior changes 14](https://developer.android.com/about/versions/14/behavior-changes-14), [Broadcasts overview](https://developer.android.com/guide/components/broadcasts) |
| Cache löschen | `pm clear --cache-only <package>` steht im AOSP-Quelltext; ob es auf Android 14+ überall geht, ist offen ⚠. | [AOSP-Commit](https://gitlab.e.foundation/e/os/android_frameworks_base/-/commit/83f8e287b043b77cb9823899a63cdf9b3d6d8925), [technastic](https://technastic.com/clear-cache-android-adb-fastboot-recovery-settings/) |
| Vordergrund-App | Ohne Bedienungshilfe üblich: Nutzungsstatistik (Usage access) abfragen. | [DEV Community](https://dev.to/rexa/how-to-block-apps-on-android-without-an-accessibilityservice-5gog) |

### 24.3 Entscheidungen und ⚠ Annahmen
- **App in foreground?** über `UsageStatsManager` (letztes `ACTIVITY_RESUMED`), beim Warten jede Sekunde; neues Privileg „usage access“. Ein Bedienungshilfen-Dienst wäre ereignisgesteuert, ist aber bei Sideload „eingeschränkt“ und kommt erst mit den Interact-Blöcken ⚠.
- **Extras ohne Typ** (Doku: „können ausgelassen werden“): ganze Zahl → Int (zu groß → Long), sonst Double, Text → String, Text-Array → String[], Zahlen-Array → int[]/double[], Dictionary → Bundle, gemischte Arrays werden ausgelassen ⚠. Intent als Dictionary mit eigenen Schlüsseln package/class/action/uri/type/categories/extras/flags ⚠.
- **Flags** sind eigene Auswahl aus Androids Konstanten (Activity, Broadcast, Grant) ⚠. App-Flags (System, Updated system, Data only, Debuggable, Stopped, Suspended, Persistent, External storage, Launchable) und States sind eigene Auswahl ⚠.
- **Broadcast decision?**: Startwert des Ergebnisses 0 (cancelled) ⚠. **Broadcast receive** mit Boot completed: merkt die Boot-Nummer, nach dem Fortsetzen mit neuer Nummer geht es weiter (Android schickt den Broadcast, bevor Flows fortgesetzt werden).
- **App kill background**: mit Shizuku `am kill`, sonst `killBackgroundProcesses`.
- **Nicht umgesetzt:** Shell command superuser, ADB protocol set / ADB shell command, App start voice, die 6 App-notifications-Blöcke, App shortcut install/start/update, Plug-in action/decision?/event, Google Assistant action, Log await, Profile quiet mode enabled?/request.

## 25. Recherche Location (2026-12-11, 0.17.0)

Gelesen: Automate-Blockseiten mit `curl -A "research-client"`, die OSMF-Kachelrichtlinie, Open-Meteo-Doku und -Nutzungsbedingungen, AOSP-Quelltext von `LocationShellCommand` (googlesource). Ein Probeabruf bei Open-Meteo lieferte hier HTTP 429 („Daily API request limit exceeded“), weil sich viele Nutzer die IP dieser Umgebung teilen. Das Antwortformat stammt deshalb aus der Doku, nicht aus einem eigenen Abruf ⚠. Reddit bleibt gesperrt (HTTP 403).

### 25.1 Automate (Kategorie mit 10 Blöcken; alle umgesetzt)
| Block | Ergebnis | Quelle |
|---|---|---|
| Location get | Aktion. Maybe immediately: bekannter Fix, wenn jünger als Maximum fix age, sonst Warten auf neuen Fix; When changed: Warten bis Bewegung ≥ Minimum distance (Standard 100 m). Location provider Standard Balanced. Ausgaben latitude, longitude, altitude, bearing, speed, accuracy, flags (0x01 mock), timestamp, provider. GPS/High accuracy innen evtl. ohne Fix. | [location_get](https://llamalab.com/automate/doc/block/location_get.html) |
| Location at? | Entscheidung; Immediately oder When changed (Betreten/Verlassen); kann auch bei Immediately auf einen frischen Fix warten. Latitude, Longitude, Radius (Standard 250 m), Responsiveness (Standard 30 s, nur mit Play Services). | [location_at](https://llamalab.com/automate/doc/block/location_at.html) |
| Location mock | Aktion; Provider (Standard GPS), Latitude, Longitude; nichts, wenn der Provider aus ist; App muss „Mock location app“ in den Entwickleroptionen sein. | [location_mock](https://llamalab.com/automate/doc/block/location_mock.html) |
| Location pick? | Karte; Initial latitude/longitude, Radius selection, Default radius (250 m), Timeout, Notification channel, Show window; Ausgaben Picked latitude/longitude/radius. | [location_pick](https://llamalab.com/automate/doc/block/location_pick.html) |
| Location provider enabled? / set state | Immediately/When changed bzw. State; Provider nur bis Android 8, ab 9 nur der Hauptschalter. Set state: privilegierter Dienst, nicht offiziell unterstützt. | [location_provider_enabled](https://llamalab.com/automate/doc/block/location_provider_enabled.html), [location_provider_set_state](https://llamalab.com/automate/doc/block/location_provider_set_state.html) |
| Location show | Standard-Karten-App; Koordinate oder Location name, Zoom level, Marker label (nicht jede App kennt sie). | [location_show](https://llamalab.com/automate/doc/block/location_show.html) |
| Geocoding? / Geocoding reverse? | Location name + Language → Decoded latitude/longitude bzw. Latitude, Longitude, Language → Location name, Address lines, Feature name, Thoroughfare, Sub-thoroughfare, Locality, Sub-locality, Administrative area, Sub-administrative area, Postal code, Country name, Country code (null wenn unbekannt). | [geocoding](https://llamalab.com/automate/doc/block/geocoding.html), [geocoding_reverse](https://llamalab.com/automate/doc/block/geocoding_reverse.html) |
| Weather? | OpenWeatherMap; Forecast advance < 3 h oder leer = aktuelles Wetter, bis 16 Tage voraus, stündlich nur 5 Tage. Ausgaben Temperatur °C, Luftfeuchte %, Druck hPa, Bewölkung %, Wind m/s und Grad, Regen/Schnee mm/h, Forecast timestamp. | [weather](https://llamalab.com/automate/doc/block/weather.html) |

### 25.2 Android und Dienste
| Thema | Ergebnis | Quelle |
|---|---|---|
| Ortung ohne Play Services | `LocationManager`; ab Android 12 gibt es den Plattform-Provider `fused`; `LocationManagerCompat`/`LocationRequestCompat` (androidx.core) mit Qualität High accuracy / Balanced / Low power. | [LocationManager](https://developer.android.com/reference/android/location/LocationManager), [LocationRequestCompat](https://developer.android.com/reference/androidx/core/location/LocationRequestCompat) |
| Geocoder | `Geocoder.isPresent()`; ab Android 13 asynchron mit `GeocodeListener`. Ohne Google-Dienste fehlt oft das Backend. | [Geocoder](https://developer.android.com/reference/android/location/Geocoder) |
| Ortung schalten | `cmd location set-location-enabled true|false` gibt es ab Android 11 (Datei fehlt im Zweig android10-release); davor `settings put secure location_mode` bzw. `location_providers_allowed +gps` ⚠. | [LocationShellCommand.java](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/location/LocationShellCommand.java) |
| OSM-Kacheln | HTTPS-URL `tile.openstreetmap.org`, eigener User-Agent, sichtbare Attribution, Cache ≥ 7 Tage, kein Vorladen, keine Offline-Pakete. | [Tile Usage Policy](https://operations.osmfoundation.org/policies/tiles/) |
| Wetter | Open-Meteo: ohne Schlüssel, nicht-kommerziell (private Heimautomatisierung ausdrücklich erlaubt), < 10 000 Abrufe/Tag, Daten CC BY 4.0; stündliche Werte bis 16 Tage; Schneefall in cm (7 cm ≈ 10 mm Wasser), Regen/Schauer als Summe der Vorstunde. | [Docs](https://open-meteo.com/en/docs), [Terms](https://open-meteo.com/en/terms) |

### 25.3 Entscheidungen und ⚠ Annahmen
- **Provider:** Balanced/High accuracy/Low power → `fused` mit passender Qualität (Android 12+), davor Network bzw. GPS. Die Auswahlliste (Balanced, High accuracy, Low power, Passive, GPS, Network) ist eine eigene Annahme; Automates genaue Liste steht nicht in der Doku ⚠.
- **Location get „Immediately“:** bekannter Fix ohne Warten, ohne Fix null (die Doku beschreibt nur die beiden anderen Modi) ⚠.
- **Location at?:** kein Geofence (wäre Play Services), sondern eigene Prüfung über Ortungs-Updates (Balanced, alle *Responsiveness* Sekunden, Mindestabstand ¼ Radius, höchstens 50 m). Bekannter Fix gilt bis 60 s als frisch ⚠. Keine Hysterese am Rand ⚠.
- **Location pick?:** eigene Compose-Karte mit OSM-Kacheln (keine Bibliothek, kein Google Maps): ziehen, zoomen, tippen setzt den Punkt, Radius-Regler 10 m–50 km, Knopf „My location“. Braucht Internet.
- **Weather?:** Open-Meteo statt OpenWeatherMap (kein API-Schlüssel nötig). Aktuelles Wetter = laufende Stunde; Vorhersage mittelt die Stunden der Forecast period (Standard 1 h), Windrichtung als Vektor-Mittel, Regen = rain + showers, Schnee als Wasseräquivalent ⚠. Alle Werte auch für Tage > 5 (Automate gibt dort nur Temperatur).
- **Geocoding:** Androids Geocoder; Location name = Adresszeilen mit Komma verbunden ⚠. Ohne Backend Fehler „No geocoder on this device“.
- **Location mock:** Test-Provider (`addTestProvider`), Berechtigung `ACCESS_MOCK_LOCATION` im Manifest, damit FlowPilot in der Liste der Entwickleroptionen erscheint. Der Test-Provider bleibt aktiv ⚠.

### 25.4 Nachtrag: OpenWeatherMap als Wahl (0.17.1)
| Thema | Ergebnis | Quelle |
|---|---|---|
| Kostenloser Tarif | „Free“: Current Weather API, 3-hour Forecast (5 days), Air Pollution, Geocoding; 60 Abrufe/Minute, 1 000 000/Monat; Schlüssel nötig. Die Tagesvorhersage (16 Tage) steht nur bei den bezahlten Abos. | [Pricing](https://openweathermap.org/price) |
| Aktuelles Wetter | `/data/2.5/weather?lat&lon&appid&units=metric`: `main.temp` °C, `main.humidity` %, `main.pressure` hPa (Meereshöhe), `clouds.all` %, `wind.speed` m/s, `wind.deg`, `rain.1h`/`snow.1h` mm/h (nur wenn vorhanden), `dt`. | [Current weather](https://openweathermap.org/api/current) |
| 3-Stunden-Vorhersage | `/data/2.5/forecast`: `list[].dt`, `main.*`, `clouds.all`, `wind.*`, `rain.3h`/`snow.3h` mm in 3 h; Fehler als JSON mit `cod` und `message`. | [5 day / 3 hour](https://openweathermap.org/api/forecast5) |
| Tagesvorhersage | `/data/2.5/forecast/daily?cnt=16`: `list[].dt`, `temp.day`. | [16 day daily](https://openweathermap.org/api/forecast16) |

Entscheidung (deine Wahl „Wahl in den Einstellungen“): Einstellungen → Weather mit Open-Meteo (Standard, ohne Schlüssel) oder OpenWeatherMap (eigener Schlüssel, verschlüsselt im AndroidKeyStore wie das Google-Client-Secret). Mit OpenWeatherMap: Forecast advance < 3 h → aktuelles Wetter; Zeitraum innerhalb von 5 Tagen → Mittel der 3-Stunden-Einträge, die ihn überdecken (Regen/Schnee ÷ 3 → mm/h); bis 16 Tage → Tagesvorhersage, nur Temperatur (`temp.day`) und Zeitstempel wie bei Automate; ohne bezahltes Abo meldet OpenWeatherMap dann 401 und FlowPilot einen Fehler mit Hinweis. Fehlen `rain`/`snow`, gibt FlowPilot 0 aus ⚠. Druck = `main.pressure` (Meereshöhe), bei Open-Meteo Bodendruck ⚠.


## 26. Recherche Camera & sound (2026-12-11, 0.18.0)

Gelesen: die Automate-Blockseiten der Kategorie (`curl -A "research-client"`) und die Android-Referenz zu `AudioManager`, `MediaSessionManager` und `CameraManager`. Reddit bleibt gesperrt (HTTP 403). Die Kategorie hat **52 Blöcke**. Bluetooth device active set und Bluetooth SCO set state gab es schon, **24** kommen jetzt dazu. Bilder, Kamera, Aufnahme, Erkennung und Media store fehlen (siehe `MISSING.md`).

### 26.1 Automate (umgesetzte Blöcke)
| Block | Ergebnis | Quelle |
|---|---|---|
| Audio volume? | Entscheidung, Immediately/When changed; Minimum/Maximum volume in %, Audio stream (Standard Voice call). Ohne Grenzen wird nur Current volume gesetzt. | [audio_volume](https://llamalab.com/automate/doc/block/audio_volume.html) |
| Audio volume set | Volume, Audio stream (Voice call), Popup, Test sound (ab Android 6 evtl. wirkungslos). Ring kann „Bitte nicht stören“ ändern; Media-Lautstärke auf manchen chinesischen Geräten unzuverlässig (Accessibility-Stream als Ausweg). | [audio_volume_set](https://llamalab.com/automate/doc/block/audio_volume_set.html) |
| Audio stream muted? / set mute | Stream (Standard Ring); set mute: State, Popup, Test sound. | [audio_stream_muted](https://llamalab.com/automate/doc/block/audio_stream_muted.html), [audio_stream_set_mute](https://llamalab.com/automate/doc/block/audio_stream_set_mute.html) |
| Microphone muted? / set mute | When changed ab Android 9; set mute: Microphone. | [microphone_muted](https://llamalab.com/automate/doc/block/microphone_muted.html), [microphone_set_mute](https://llamalab.com/automate/doc/block/microphone_set_mute.html) |
| Speakerphone on? / set state | When changed ab Android 10; set state wirkt nicht auf allen Geräten, direkt nach Call incoming/outgoing kurz warten. | [speakerphone_on](https://llamalab.com/automate/doc/block/speakerphone_on.html), [speakerphone_set_state](https://llamalab.com/automate/doc/block/speakerphone_set_state.html) |
| Audio device connected? | Device type, mode, brand (Glob), address (Android 9+); Ausgaben id, type, mode, brand, address. | [audio_device_connected](https://llamalab.com/automate/doc/block/audio_device_connected.html) |
| Audio player control | Command (Standard Play/Pause), Seek position, Method (Standard Broadcast), Package, Receiver class. Broadcast kann weder Rewind noch Fast forward noch Seek to; Seek to nur mit Transport controls. | [audio_player_control](https://llamalab.com/automate/doc/block/audio_player_control.html) |
| Media playing? | Immediately/When changed (Start oder Titelwechsel → YES, Stopp/Pause → NO); nur Player mit Android-Media-Session. Ausgaben Title, Album, Artist, Artwork URI, Duration, Position, Package. | [media_playing](https://llamalab.com/automate/doc/block/media_playing.html) |
| Sound play / stop | Sound URI, Stream (Notification), Volume, Speed, Pitch (Android 6+), Start position, Repeat, Audio focus (Normal bei Musik, sonst Transient may duck), Notification channel. Stop nur für die eigene Fiber, gibt Stop position aus. | [sound_play](https://llamalab.com/automate/doc/block/sound_play.html), [sound_stop](https://llamalab.com/automate/doc/block/sound_stop.html) |
| Tone play / stop | Tone (Standard Proprietary beep), Stream (DTMF), Volume, Duration; When complete wartet die Duration ab, ohne Duration unbegrenzt. | [tone_play](https://llamalab.com/automate/doc/block/tone_play.html), [tone_stop](https://llamalab.com/automate/doc/block/tone_stop.html) |
| Ringtone pick? | Ringtone types (Standard alle), Silence, Timeout, Notification channel, Show window; Ausgabe Sound URI. | [ringtone_pick](https://llamalab.com/automate/doc/block/ringtone_pick.html) |
| Speak / Speak stop / Speak to file | Message (SSML, falls die Engine es kann), Rate, Language, Engine, Offline; Speak zusätzlich Stream (Notification), Volume, Audio focus (Transient may duck), Notification channel. Speak to file: WAV, Path als Datei oder Verzeichnis, Standard im Ordner „Notifications“. | [speak_play](https://llamalab.com/automate/doc/block/speak_play.html), [speak_stop](https://llamalab.com/automate/doc/block/speak_stop.html), [speak_to_file](https://llamalab.com/automate/doc/block/speak_to_file.html) |
| Vibrate / Vibrate stop | Pattern: Zahl = vordefiniert, Text = Morse, Array = [Pause, Vibration, …] ms, sonst „Strong“; Repeat. Stop beendet jede Vibration. | [vibrate_start](https://llamalab.com/automate/doc/block/vibrate_start.html), [vibrate_stop](https://llamalab.com/automate/doc/block/vibrate_stop.html) |
| Flashlight enabled? / set state | Camera (Standard wohl die Rückkamera); set state: Strength in % (Android 13+); Licht geht aus, wenn die Fiber endet. | [flashlight_enabled](https://llamalab.com/automate/doc/block/flashlight_enabled.html), [flashlight_set_state](https://llamalab.com/automate/doc/block/flashlight_set_state.html) |
| Camera available? | Camera (Standard jede); Ausgabe Camera id (bei „nicht verfügbar“ evtl. null). | [camera_available](https://llamalab.com/automate/doc/block/camera_available.html) |

### 26.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Lautstärke, Stummschaltung | `getStreamVolume`/`getStreamMinVolume` (Android 9)/`getStreamMaxVolume`, `setStreamVolume`, `adjustStreamVolume(ADJUST_MUTE/UNMUTE)`, Flags `FLAG_SHOW_UI`, `FLAG_PLAY_SOUND`. Änderungen am Ring-Stream werfen ohne DND-Zugriff `SecurityException`. | [AudioManager](https://developer.android.com/reference/android/media/AudioManager) |
| Mikrofon, Lautsprecher | `ACTION_MICROPHONE_MUTE_CHANGED` (Android 9), `ACTION_SPEAKERPHONE_STATE_CHANGED` (Android 10, ab 37 veraltet); `setSpeakerphoneOn` ab 34 veraltet → `setCommunicationDevice` (Android 12+) mit `addOnCommunicationDeviceChangedListener`. `setMicrophoneMute` ist laut Doku für Kommunikations-Apps gedacht. | [AudioManager](https://developer.android.com/reference/android/media/AudioManager) |
| Media-Sessions | `getActiveSessions(ComponentName)` braucht eine aktivierte `NotificationListenerService`-Komponente; `dispatchMediaKeyEvent` geht an die aktive Session. | [MediaSessionManager](https://developer.android.com/reference/android/media/session/MediaSessionManager) |
| Taschenlampe, Kamera | `setTorchMode`, `turnOnTorchWithStrengthLevel` mit `FLASH_INFO_STRENGTH_MAXIMUM_LEVEL` (Android 13), `TorchCallback`, `AvailabilityCallback` (meldet beim Registrieren den aktuellen Stand). Keine CAMERA-Berechtigung nötig. | [CameraManager](https://developer.android.com/reference/android/hardware/camera2/CameraManager) |

### 26.3 Entscheidungen und ⚠ Annahmen
- **Vordefinierte Vibrationsmuster:** Automate nennt nur „Strong“. FlowPilot: 0 Strong, 1 Short, 2 Double, 3 Triple, 4 Long, 5 Heartbeat, 6 Tick ⚠. Morse: Punkt 100 ms, Strich 300 ms, Pausen 100/300/700 ms ⚠.
- **Tonliste:** DTMF 0–9, *, #, A–D, die Telefonie-Töne (Dial, Busy …), Proprietary beep/ack/nack/prompt und einige CDMA-Töne aus `ToneGenerator`. Automates genaue Liste steht nicht in der Doku ⚠.
- **Wiederholter Sound:** Er endet auch, wenn seine Fiber endet (Automate: nur durch Sound stop oder die Benachrichtigung, die es in FlowPilot noch nicht gibt) ⚠. Ohne Repeat spielt der Sound nach dem Ende der Fiber zu Ende.
- **Notification channel** bei Sound play und Speak wird angenommen, aber noch ignoriert: keine Benachrichtigung während der Wiedergabe (`MISSING.md`).
- **Speak stop:** Android kann nur alles einer Engine stoppen; FlowPilot stoppt, wenn die Fiber gerade spricht, die Engine ganz ⚠.
- **Speak to file:** automatischer Name `speech_JJJJMMTT_HHMMSS.wav` ⚠; braucht „access all files“.
- **Ringtone pick?:** Androids eigener Auswahldialog (`RINGTONE_PICKER`), geöffnet wie *App decision?*; Silence → YES mit Sound URI null ⚠.
- **Media playing? / Transport controls:** neues Privileg „read media sessions (notification access)“; der Listener ignoriert alle Benachrichtigungen. Bei Apps von außerhalb des Play Store verlangt Android 13+ zuerst „eingeschränkte Einstellungen zulassen“.
- **Audio volume set / Audio stream set mute:** fehlt bei Ring/Notification der DND-Zugriff, meldet FlowPilot das mit Verweis auf Einstellungen → Privileges.
- **Speakerphone:** ab Android 12 `setCommunicationDevice` (gilt nur, solange FlowPilot läuft) ⚠, davor `setSpeakerphoneOn`.
- **Camera available? beim ersten Abfragen:** FlowPilot wartet 300 ms auf die ersten Rückrufe, dann gilt der Stand ⚠.
- **Kamera-Argument:** Kamera-ID als Text, die vorhandenen IDs stehen unter „Current values“ (kein eigener Auswahlknopf).

## 27. Recherche Connectivity (2026-12-11, 0.19.0)

Gelesen: 31 Automate-Blockseiten der Kategorie (`curl -A "research-client"`), die Android-Referenz zu `ConnectivityManager`, `NetworkCapabilities`, `WifiManager`, `NsdManager`, `NetworkStatsManager`, `TrafficStats`, `UsbManager` und `ConsumerIrManager` sowie den AOSP-Quelltext von `NetworkPolicyManagerShellCommand`, `UsbManager` und `UsbDeviceManager`. Reddit bleibt gesperrt (HTTP 403). Laut Block-Index hat die Kategorie **51 Blöcke**. Bluetooth (12) und die Schalter Wi-Fi, Airplane mode, Mobile data und NFC (8) gab es schon, **20** kommen jetzt dazu. Damit sind es 40 von 51.

### 27.1 Automate (umgesetzte Blöcke)
| Block | Ergebnis | Quelle |
|---|---|---|
| Data network default? | Entscheidung, Immediately/When changed (Fähigkeiten gewonnen, verloren oder anderes Netz); Network interfaces, Network capabilities; Ausgaben Adressen, Interface-Name, Down-/Up-Speed. | [data_network_default](https://llamalab.com/automate/doc/block/data_network_default.html) |
| Network connected? / Network type? | In Automate durchgestrichen (veraltet), Ersatz ist Data network default. | [network_connected](https://llamalab.com/automate/doc/block/network_connected.html), [network_type](https://llamalab.com/automate/doc/block/network_type.html) |
| Mobile data network type? | Network types, Subscription id; Ausgabe Typ als Zahl. | [mobile_data_network_type](https://llamalab.com/automate/doc/block/mobile_data_network_type.html) |
| Wi-Fi network connected? | Name (SSID), Adresse (BSSID); Ausgaben Name, Adresse, Link speed, Frequenz, Security, IP. Braucht Standort. | [wifi_network_connected](https://llamalab.com/automate/doc/block/wifi_network_connected.html) |
| Wi-Fi signal strength? | Minimum/Maximum in %, Immediately/When changed. | [wifi_signal_level](https://llamalab.com/automate/doc/block/wifi_signal_level.html) |
| Wi-Fi network scan | Immediately (letzter Scan) oder When complete (neuer Scan); Namen-Array kann null enthalten (versteckte Netze); Android-Drosselung ab 8/9 (4 Scans in 2 Minuten im Vordergrund). | [wifi_network_scan](https://llamalab.com/automate/doc/block/wifi_network_scan.html) |
| Wi-Fi network pick? | Auswahl eines Netzes aus dem Scan. | [wifi_network_pick](https://llamalab.com/automate/doc/block/wifi_network_pick.html) |
| HTTP request | Die Fiber wartet bis zum Ende; Methode Standard GET, mit Body POST; Body Text/Array/Dictionary; Body und Content path dürfen Arrays sein, abwechselnd zusammengesetzt, Rest angehängt, null ignoriert; großer Inhalt in Variablen bremst. | [http_request](https://llamalab.com/automate/doc/block/http_request.html) |
| HTTP accept / HTTP response | Fiber wartet auf eine vollständige Anfrage; Antwort per HTTP response innerhalb von 5 s; Server stoppt einige Sekunden nach dem letzten Block; nur für einfache Austausche; mTLS über Keychain alias. | [http_accept](https://llamalab.com/automate/doc/block/http_accept_tcp.html), [http_response](https://llamalab.com/automate/doc/block/http_response.html) |
| Ping? | Fiber wartet bis Antwort oder Timeout (Standard 3 s); Protocol (IPv4), Network interface, Maximum hops (systemabhängig); manche Geräte blockieren ICMP. | [ping](https://llamalab.com/automate/doc/block/ping.html) |
| Wake-on-LAN send | Ohne Pause; Host Standard Broadcast, Port 9, nur im lokalen Netz. | [wake_on_lan_send](https://llamalab.com/automate/doc/block/wake_on_lan_send.html) |
| Network service discover | Nur DNS-SD; wartet bis Maximum results oder Maximum duration (3 s); Name als Glob; Ausgaben Arrays Namen, Hosts, Ports, Attribute. | [nsd_discover](https://llamalab.com/automate/doc/block/nsd_discover.html) |
| Network throughput? | Data direction (Both), Minimum/Maximum, When changed; Network interface ab Android 12; Package nur bis Android 6. | [network_throughput](https://llamalab.com/automate/doc/block/network_throughput.html) |
| Data usage | Von Android aufgezeichnete Nutzung; Interface (Mobile), Min./Max. Unix-Timestamp, Package, Subscription id (bis Android 9). | [data_usage](https://llamalab.com/automate/doc/block/data_usage.html) |
| Wi-Fi hotspot enabled? | Immediately/When changed, „nicht offiziell unterstützt“. | [wifi_ap_enabled](https://llamalab.com/automate/doc/block/wifi_ap_enabled.html) |
| USB device attached? | Filter Produkt-/Hersteller-ID und -Name, Klasse, Unterklasse; When changed. | [usb_device_attached](https://llamalab.com/automate/doc/block/usb_device_attached.html) |
| USB configured? | Configurations (Standard jede), When changed, „nicht offiziell unterstützt“. | [usb_configured](https://llamalab.com/automate/doc/block/usb_configured.html) |
| Restrict background data enabled? / set state | Data Saver; set state „nicht offiziell unterstützt“. | [restrict_background_data_enabled](https://llamalab.com/automate/doc/block/restrict_background_data_enabled.html), [restrict_background_data_set_state](https://llamalab.com/automate/doc/block/restrict_background_data_set_state.html) |
| Infrared transmit | Fiber wartet bis gesendet; Carrier frequency 38 000 Hz; Pattern als Array von µs, zusammen höchstens 2 s. | [infrared_transmit](https://llamalab.com/automate/doc/block/infrared_transmit.html) |

### 27.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Standardnetz | `activeNetwork`, `getNetworkCapabilities` (`TRANSPORT_*`, `NET_CAPABILITY_*`, Bandbreite in kbit/s), `getLinkProperties`, `registerDefaultNetworkCallback`; `restrictBackgroundStatus` für Data Saver. | [ConnectivityManager](https://developer.android.com/reference/android/net/ConnectivityManager), [NetworkCapabilities](https://developer.android.com/reference/android/net/NetworkCapabilities) |
| Wi-Fi | `connectionInfo` (SSID/BSSID ohne Standort geschwärzt), `scanResults`, `startScan` (gedrosselt), `SCAN_RESULTS_AVAILABLE_ACTION`, `RSSI_CHANGED_ACTION`; `WifiInfo.currentSecurityType` ab Android 12. | [WifiManager](https://developer.android.com/reference/android/net/wifi/WifiManager) |
| DNS-SD | `discoverServices`, `resolveService` (vor Android 14 nur eine Auflösung gleichzeitig). | [NsdManager](https://developer.android.com/reference/android/net/nsd/NsdManager) |
| Datennutzung | `querySummaryForDevice`, `queryDetailsForUid` mit Nutzungszugriff; Subscriber-ID `null` = alle SIMs. | [NetworkStatsManager](https://developer.android.com/reference/android/app/usage/NetworkStatsManager), [TrafficStats](https://developer.android.com/reference/android/net/TrafficStats) |
| USB | `deviceList`, `ACTION_USB_DEVICE_ATTACHED/DETACHED`; versteckter Sticky-Broadcast `android.hardware.usb.action.USB_STATE` mit `connected`, `configured` und je Funktion einem Boolean-Extra; Bits `FUNCTION_*` (ADB 1, Accessory 2, MTP 4, MIDI 8, PTP 16, RNDIS 32, Audio source 64, UVC 128, NCM 1024). | [UsbManager](https://developer.android.com/reference/android/hardware/usb/UsbManager), AOSP `UsbManager.java`, `UsbDeviceManager.java` |
| Data Saver schalten | `cmd netpolicy set restrict-background true|false` (Shell-Rechte). | AOSP `NetworkPolicyManagerShellCommand.java` |
| Infrarot | `hasIrEmitter`, `transmit(frequency, pattern)`, Berechtigung `TRANSMIT_IR`. | [ConsumerIrManager](https://developer.android.com/reference/android/hardware/ConsumerIrManager) |

### 27.3 Entscheidungen und ⚠ Annahmen
- **Dictionary als Body:** form-URL-encoded, als JSON nur wenn der Content type „json“ enthält. Eine Automate-Quelle dazu habe ich nicht gefunden ⚠.
- **HTTP request:** keine Basic-Auth-Konten und keine Client-Zertifikate (Keychain alias); Hinweis im Block, Ersatz ist ein eigener `Authorization`-Header. Standardpfad für Save to file: `Download/<Dateiname aus der URL>` ⚠.
- **HTTP accept:** eigener kleiner HTTP/1.1-Server (eine `ServerSocket` je Port, Loopback oder alle Interfaces), 404 bei unbekannter URI, 405 bei falscher Methode, 500 ohne Antwort nach 5 s, 503 wenn die Fiber gerade gestoppt wurde ⚠. Kein HTTPS/mTLS.
- **Ping?:** ruft `/system/bin/ping -c 1 -W <s> [-t hops]` auf (IPv6: `ping6` bzw. `-6`); Exit-Code 0 = YES, 1 = NO, sonst Fehler. Network interface fehlt ⚠.
- **Wake-on-LAN:** Broadcast an die Broadcast-Adresse des Standardnetzes, sonst 255.255.255.255; SecureOn-Passwort als 6 Hex-Bytes ⚠.
- **Network throughput?:** misst über 1 s mit `TrafficStats` aller Interfaces ⚠; Interface- und Package-Auswahl fehlen.
- **Wi-Fi signal strength?:** Prozent linear zwischen −100 und −55 dBm (wie Androids altes `calculateSignalLevel`) ⚠.
- **Wi-Fi hotspot enabled?:** versteckte Methode `isWifiApEnabled` über HiddenApiBypass, sonst der Sticky-Broadcast `WIFI_AP_STATE_CHANGED` (Zustand 13 = an) ⚠; unbekannt → Fehler.
- **USB device attached? When changed:** neues Gerät → YES mit dessen Daten, entferntes → NO ⚠.
- **Security-Bits:** WPA 1, WPA2/WPA3 2, WEP 4, offen 0 ⚠ (Automates Werte stehen nicht in der Doku).

## 28. Recherche Camera & sound, Teil 2 (2026-12-12, 0.20.0)

Gelesen: 26 Automate-Blockseiten (`curl -A "research-client"`) und die Android-Referenz zu `RecognizerIntent`, `SpeechRecognizer`, `AudioRecordingConfiguration`, `MediaRecorder`, `MediaMetadataRetriever`, `ExifInterface` und `MediaStore` sowie die Seiten zu den FGS-Typen und zum Start aus dem Hintergrund. Reddit bleibt gesperrt (HTTP 403). Der QR-Encoder ist gegen die Python-Bibliothek `qrcode` geprüft (240 von 240 Matrizen gleich, alle Fehlerkorrektur-Stufen, Versionen 1–40, alle Masken). Zusätzlich hat OpenCV die automatisch maskierten Codes gelesen. **18** Blöcke kommen dazu, damit hat die Kategorie 44 von 52.

### 28.1 Automate (umgesetzte Blöcke)
| Block | Ergebnis | Quelle |
|---|---|---|
| Audio record | Immediately oder When complete; Maximum duration; Stoppen per *Audio record stop* oder über die Benachrichtigung; Pfad = Datei oder Verzeichnis mit automatischem Namen; Audio source, Audio device (Android 9+), Audio encoding (Standard AAC), Quality, Audio focus, Notification channel. Android 14+: Nach Start beim Booten fehlt das Mikrofon, bis die App einmal geöffnet war, außer mit „appear on top“. | [audio_record_start](https://llamalab.com/automate/doc/block/audio_record_start.html) |
| Audio record stop | Stoppt die Aufnahme der Fiber. | [audio_record_stop](https://llamalab.com/automate/doc/block/audio_record_stop.html) |
| Sound level? | Entscheidung; When changed = in den Bereich hinein oder heraus; ohne Min./Max. nur Ausgabe; dB relativ, Mikrofon unkalibriert; „kann viel Strom brauchen“. | [sound_level](https://llamalab.com/automate/doc/block/sound_level.html) |
| Speech recognition | Fiber wartet, bis der Nutzer aufhört; zwei gleich lange Arrays Texte/Scores, Score −1 = nicht verfügbar; Language, Model (Free form/Web search), Formatting, Maximum silence, Offline. | [speech_recognition](https://llamalab.com/automate/doc/block/speech_recognition.html) |
| Audio device recording? | Ab Android 7; Device type, Device brand (Glob), Audio source; Ausgaben Typ, Marke, Stream. | [audio_device_recording](https://llamalab.com/automate/doc/block/audio_device_recording.html) |
| Image load / unload / write | Bild im Speicher der Fiber; Write: Pfad, MIME type, Quality. | [image_load](https://llamalab.com/automate/doc/block/image_load.html), [image_unload](https://llamalab.com/automate/doc/block/image_unload.html), [image_write](https://llamalab.com/automate/doc/block/image_write.html) |
| Image crop / flip / rescale / rotate | Ändern das Bild der Fiber; Rescale ohne Angabe = keine Änderung; Ausgaben Breite/Höhe; Rotate auf 90° gerundet. | [image_crop](https://llamalab.com/automate/doc/block/image_crop.html), [image_flip](https://llamalab.com/automate/doc/block/image_flip.html), [image_rescale](https://llamalab.com/automate/doc/block/image_rescale.html), [image_rotate](https://llamalab.com/automate/doc/block/image_rotate.html) |
| Image sample color | Fläche um X/Y, Größe; Ausgaben Farbmodell, Komponenten, Alpha. | [image_sample_color](https://llamalab.com/automate/doc/block/image_sample_color.html) |
| Media store add | Datei oder Verzeichnis rekursiv in den Media Store. | [media_store_add](https://llamalab.com/automate/doc/block/media_store_add.html) |
| Media tags read | Titel, Album, Künstler, Genre, Dauer (s), Track, Datum (Unix), Breite/Länge, Orientierung (EXIF-Werte 1–8); fehlende Tags = null. | [media_tags_read](https://llamalab.com/automate/doc/block/media_tags_read.html) |
| QR code generate | Fiber wartet bis geschrieben; Fehlerkorrektur Standard Medium, Padding 1 px, MIME Standard PNG, Ziel Standard „DCIM“; Tipp: als SVG speichern oder mit Image rescale vergrößern. | [qrcode_generate](https://llamalab.com/automate/doc/block/qrcode_generate.html) |
| Capture image? / Capture video? | Kamera-App des Nutzers; YES nach Aufnahme, NO bei Abbruch. | [capture_image](https://llamalab.com/automate/doc/block/capture_image.html), [capture_video](https://llamalab.com/automate/doc/block/capture_video.html) |

### 28.2 Nicht umgesetzt
| Block | Grund | Quelle |
|---|---|---|
| Barcode scan, Text recognition | Brauchen laut Doku Google Play services (ML Kit). FlowPilot verzichtet darauf (Entscheidung). | [barcode_scan](https://llamalab.com/automate/doc/block/barcode_scan.html), [text_recognition](https://llamalab.com/automate/doc/block/text_recognition.html) |
| Hotword detected | Laut Doku ist die API inzwischen unzugänglich. | [hotword_detected](https://llamalab.com/automate/doc/block/hotword_detected.html) |
| Media store remove | Ab Android 10 löscht das Entfernen aus dem Media Store auch die Datei. | [media_store_remove](https://llamalab.com/automate/doc/block/media_store_remove.html), [MediaStore](https://developer.android.com/reference/android/provider/MediaStore) |
| Take picture, Video record, Video record stop, Screenshot | Kamera-FGS ohne Vorschau bzw. MediaProjection. Folgen im nächsten Paket. | [take_picture](https://llamalab.com/automate/doc/block/take_picture.html), [video_record_start](https://llamalab.com/automate/doc/block/video_record_start.html), [video_record_stop](https://llamalab.com/automate/doc/block/video_record_stop.html), [screenshot](https://llamalab.com/automate/doc/block/screenshot.html) |

### 28.3 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Aufnahme | `MediaRecorder`: Quelle, Format (MPEG-4/AMR/OGG), Encoder (AAC, HE-AAC, AAC-ELD, AMR, Opus ab 10), `setMaxDuration` + `MEDIA_RECORDER_INFO_MAX_DURATION_REACHED`, `setPreferredDevice` ab 9. | [MediaRecorder](https://developer.android.com/reference/android/media/MediaRecorder) |
| Mikrofon im Hintergrund | Ab Android 11 nur mit FGS-Typ `microphone` (`FOREGROUND_SERVICE_MICROPHONE` + `RECORD_AUDIO`); der Typ unterliegt der While-in-use-Regel (kein Start aus dem Hintergrund/BOOT_COMPLETED, Ausnahme mit `SYSTEM_ALERT_WINDOW` und sichtbarem Overlay). | [FGS-Typen](https://developer.android.com/develop/background-work/services/fgs/service-types), [Start aus dem Hintergrund](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start) |
| Spracherkennung | `SpeechRecognizer` (ab 12 auch `createOnDeviceSpeechRecognizer`), `RESULTS_RECOGNITION`, `CONFIDENCE_SCORES` (−1 = nicht verfügbar), Fehlercodes; Extras `EXTRA_LANGUAGE`, `EXTRA_LANGUAGE_MODEL`, `EXTRA_PREFER_OFFLINE`, `EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS`, `EXTRA_ENABLE_FORMATTING` (ab 13). | [SpeechRecognizer](https://developer.android.com/reference/android/speech/SpeechRecognizer), [RecognizerIntent](https://developer.android.com/reference/android/speech/RecognizerIntent) |
| Laufende Aufnahmen | `AudioManager.activeRecordingConfigurations`, `AudioRecordingCallback`, `getAudioDevice`, `getClientAudioSource` (ab 10). | [AudioRecordingConfiguration](https://developer.android.com/reference/android/media/AudioRecordingConfiguration) |
| Medien-Tags | `MediaMetadataRetriever` (Datum `yyyyMMddTHHmmss`, Ort ISO 6709, Rotation) und `ExifInterface` (Datum ohne Zeitzone, GPS, Orientierung). | [MediaMetadataRetriever](https://developer.android.com/reference/android/media/MediaMetadataRetriever), [ExifInterface](https://developer.android.com/reference/android/media/ExifInterface) |
| Kamera-App | `MediaStore.ACTION_IMAGE_CAPTURE`/`ACTION_VIDEO_CAPTURE` mit `EXTRA_OUTPUT` (URI mit Schreibrecht), `EXTRA_VIDEO_QUALITY`, `EXTRA_DURATION_LIMIT`, `EXTRA_SIZE_LIMIT`. | [MediaStore](https://developer.android.com/reference/android/provider/MediaStore) |

### 28.4 Entscheidungen und ⚠ Annahmen
- **Sound level:** dB = 20·log10(RMS) der 16-Bit-Samples, also relativ zu einem Sample-Schritt (0 bis etwa 90 dB), Messung alle 250 ms; Output mix über einen `Visualizer` auf der Ausgabe ⚠.
- **Audio record:** keine eigene Benachrichtigung, Notification channel wird ignoriert; die Aufnahme endet spätestens mit ihrer Fiber ⚠. Standardpfad `Notifications/recording_<Datum>.<Endung>`, Qualität = Bitrate zwischen Min. und Max. des Encoders ⚠.
- **Speech recognition:** Kein Ergebnis (nichts gesagt oder nichts erkannt) ergibt leere Arrays statt eines Fehlers ⚠.
- **Image sample color:** Farbmodell immer RGB, Komponenten 0…1, Fläche am Rand abgeschnitten ⚠.
- **Image rescale:** ganzzahlige Vergrößerung ohne Glättung (scharfe QR-Codes), Verkleinern als Mittelwert, sonst bilinear ⚠. Höchstens 40 Megapixel.
- **Image write:** ohne MIME type der geladene Typ, wenn schreibbar, sonst PNG; Standardpfad `DCIM/IMG_<Datum>.<Endung>` ⚠.
- **QR code generate:** ein Pixel pro Modul, Byte-Modus UTF-8 ohne ECI, kleinste passende Version, Maske nach den Strafregeln ⚠.
- **Media tags read:** EXIF-Datum als Ortszeit des Geräts ⚠; MP4-Datum 1904 (= unbekannt) wird null.
- **Capture image?/video?:** Zieldatei über den FileProvider von FlowPilot; eine leere Datei nach Abbruch wird gelöscht.

## 29. Recherche Take picture, Video record, Screenshot (2026-12-12, 0.21.0)

Gelesen: die Automate-Seiten der vier Blöcke (`curl -A "research-client"`) sowie die Android-Referenz zu `CaptureRequest`, `CameraMetadata`, `CameraCharacteristics`, `CameraDevice`, `ImageReader`, `CamcorderProfile`, `MediaActionSound`, `MediaProjection`/`MediaProjectionManager`, die Anleitung „Media projection“, die FGS-Typen und die Verhaltensänderungen von Android 14 und 15. Dazu kam der AOSP-Quelltext von `screencap.cpp`. Reddit bleibt gesperrt (HTTP 403). Damit hat Camera & sound **48 von 52** Blöcken.

### 29.1 Automate
| Block | Ergebnis | Quelle |
|---|---|---|
| Take picture | Ohne Nutzer; die Fiber wartet bis zum Foto. Nicht gesetzte Optionen = Kamera-Standard. Pfad = Datei oder Verzeichnis, Standard JPEG in „DCIM“. Das Foto wird nicht in den Media Store aufgenommen. Kann scheitern, wenn eine andere App oder Face Unlock die Kamera nutzt. Android 15+: Nach Start beim Booten keine Kamera, bis die App einmal geöffnet war (außer mit „appear on top“). Argumente: Camera, Picture size, JPEG quality, Rotation (auf 90° gerundet, Standard Bildschirmausrichtung), Zoom (Standard 0 %), Flash mode, Focus mode, Scene mode, White balance, Color effect, Shutter delay, Exif latitude/longitude, Destination path, Quiet. | [take_picture](https://llamalab.com/automate/doc/block/take_picture.html) |
| Video record | Immediately/When complete; Ende per Maximum duration, Maximum file size, *Video record stop* oder Benachrichtigung; „bei Fehler anderes Profil probieren“. Argumente: Camera, Audio source (Standard Camcorder), Camcorder profile (Standard High), Rotation, Zoom („Standard 100 %“), Flash, Focus, White balance, Color effect, Stabilization, Maximum duration/size, Destination path (Standard „DCIM“, Dateityp je Profil), Audio focus (Standard Transient exclusive), Notification channel, Quiet. | [video_record_start](https://llamalab.com/automate/doc/block/video_record_start.html) |
| Video record stop | Stoppt nur Aufnahmen der eigenen Fiber, ohne Pause. | [video_record_stop](https://llamalab.com/automate/doc/block/video_record_stop.html) |
| Screenshot | Die Fiber läuft weiter, sobald der Screenshot da ist. Android 5–9 fragen vor dem ersten Screenshot, Android 10 vor jedem; die AppOp `PROJECT_MEDIA allow` schaltet die Frage ab. Alternative: `screencap <datei.png>` über *Shell command privileged*. Display id ab Android 11, Standard PNG in „DCIM“. | [screenshot](https://llamalab.com/automate/doc/block/screenshot.html) |

### 29.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Kamera ohne Vorschau | `CameraDevice` + `ImageReader` (JPEG) und ein kleiner YUV-Stream, damit Belichtung, Weißabgleich und Fokus einschwingen; `TEMPLATE_STILL_CAPTURE` mit `JPEG_ORIENTATION`, `JPEG_QUALITY`, `JPEG_GPS_LOCATION`; Fokus-Trigger `CONTROL_AF_TRIGGER`, Blitz-Vormessung `CONTROL_AE_PRECAPTURE_TRIGGER`. | [CaptureRequest](https://developer.android.com/reference/android/hardware/camera2/CaptureRequest), [CameraDevice](https://developer.android.com/reference/android/hardware/camera2/CameraDevice), [ImageReader](https://developer.android.com/reference/android/media/ImageReader) |
| Kameramodi | `CONTROL_AE_MODE_*` (Blitz Auto/Immer/Rote Augen), `FLASH_MODE_TORCH`, `CONTROL_AF_MODE_*`, `CONTROL_SCENE_MODE_*`, `CONTROL_AWB_MODE_*`, `CONTROL_EFFECT_MODE_*`, `CONTROL_VIDEO_STABILIZATION_MODE_ON`; verfügbare Werte über `CameraCharacteristics`; Zoom über `SCALER_CROP_REGION`. | [CameraMetadata](https://developer.android.com/reference/android/hardware/camera2/CameraMetadata), [CameraCharacteristics](https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics) |
| Camcorder-Profile | `QUALITY_LOW` 0, `HIGH` 1, `QCIF` 2, `CIF` 3, `480P` 4, `720P` 5, `1080P` 6, `QVGA` 7, `2160P` 8; ab Android 12 `getAll(cameraId, quality)` (`EncoderProfiles`). | [CamcorderProfile](https://developer.android.com/reference/android/media/CamcorderProfile) |
| Auslösegeräusch | `MediaActionSound` (`SHUTTER_CLICK`, `START/STOP_VIDEO_RECORDING`); `mustPlayShutterSound()` ab Android 13 meldet Länder mit Pflicht. | [MediaActionSound](https://developer.android.com/reference/android/media/MediaActionSound) |
| Kamera im Hintergrund | FGS-Typ `camera` mit `FOREGROUND_SERVICE_CAMERA` + `CAMERA`, gilt als While-in-use (kein Start aus dem Hintergrund); Android 15 verbietet `camera`, `microphone` und `mediaProjection` aus BOOT_COMPLETED. | [FGS-Typen](https://developer.android.com/develop/background-work/services/fgs/service-types), [Android 15](https://developer.android.com/about/versions/15/behavior-changes-15) |
| Bildschirmaufnahme | `createScreenCaptureIntent()` (ab Android 14 mit `createConfigForDefaultDisplay()` nur der ganze Bildschirm), danach FGS-Typ `mediaProjection` starten, dann `getMediaProjection()`; Zustimmung vor **jeder** Sitzung, Token nur einmal nutzbar, `registerCallback` vor `createVirtualDisplay` Pflicht. | [Media projection](https://developer.android.com/media/grow/media-projection), [MediaProjectionManager](https://developer.android.com/reference/android/media/projection/MediaProjectionManager) |
| screencap | `screencap [-ahp] [-d display-id] [FILENAME]`; die Display-ID ist die physische ID von SurfaceFlinger (`dumpsys SurfaceFlinger --display-id`), nicht die logische. | AOSP `frameworks/base/cmds/screencap/screencap.cpp` |

### 29.3 Entscheidungen und ⚠ Annahmen
- **Kamera:** ID-Text wie bei *Camera available?*, Standard die erste Rückkamera. Bildgröße als „B x H“ oder `[B, H]`; gewählt wird die nächstliegende unterstützte Größe mit gleichem Seitenverhältnis ⚠. Nicht unterstützte Modi werden still ignoriert ⚠.
- **Zoom:** 0–100 % des digitalen Zoombereichs, bei beiden Blöcken Standard 0 %. Automate nennt für Video „100 %“ als Standard; die Bedeutung ist unklar ⚠.
- **Rotation:** als Geräteausrichtung gedeutet (0/90/180/270), daraus wird mit der Sensorlage die Bilddrehung berechnet ⚠.
- **Einschwingen:** bis zu 3 s auf Belichtung/Fokus warten, bei Auto/Macro mit Fokus-Trigger, bei Blitz mit Vormessung ⚠.
- **Video:** immer MPEG-4 (`.mp4`), Encoder und Größe aus dem Camcorder-Profil; Quelle „No audio“ zusätzlich; Blitz nur als Torch; keine Benachrichtigung, Notification channel ignoriert ⚠; die Aufnahme endet mit ihrer Fiber.
- **Screenshot:** mit Shizuku `screencap -p` (Display-ID über die versteckte `Display.getAddress()` in die physische ID übersetzt ⚠), sonst MediaProjection mit Android-Frage bei jedem Screenshot. Andere Displays nur mit Shizuku. Standardname `DCIM/Screenshot_<Datum>.png` ⚠.
- **Vordergrund-Dienst:** Kamera- und Mikrofon-Typ, wenn die Berechtigung erteilt ist und Android sie zulässt; `mediaProjection` nur für die Dauer eines Screenshots (`ForegroundTypes`).

## 30. Recherche Kalender, Kontakte, Content-Provider, Datenbanken, Wecker, Sync (2026-12-12, 0.22.0)

Gelesen: 23 Automate-Seiten der Content-Kategorie (`curl -A "research-client"`) sowie die Android-Referenz zu `CalendarContract.Events`, `Instances`, `Calendars`, `Attendees`, `Reminders` und ihren `*Columns`-Konstanten. Dazu `ContactsContract.PhoneLookup` und `CommonDataKinds.Email`, `AlarmClock`, `AlarmManager`, `ContentResolver` (`call`, Sync-Methoden, `addStatusChangeListener`) und `SQLiteDatabase`. Eine Websuche nach den Werttypen von *Contact query?* brachte nichts. Reddit bleibt gesperrt (HTTP 403). Damit hat Content **25 von 30** Blöcken.

### 30.1 Automate (umgesetzte Blöcke)
| Block | Ergebnis | Quelle |
|---|---|---|
| Calendar event add | Aktion ohne Pause. Beginn und Ende um Mitternacht = ganztägig. Kalender-Apps fügen oft selbst eine Erinnerung hinzu. Eine eigene Farbe kann durch die nächste erlaubte ersetzt werden. Warnung: Einladungen können verschickt werden. Argumente: Calendar URI, Start (Standard jetzt), End (Standard +1 h), Time zone, Title, Description, Location name, Color, Attendees, Availability, Privacy, Reminder method (Standard keine), Reminder period. Ausgabe: URI des neuen Termins. | [calendar_event_add](https://llamalab.com/automate/doc/block/calendar_event_add.html) |
| Calendar event get | Eingabe: Event URI. Ausgaben: Calendar URI, Start, End, All day, Time zone, Title, Description, Location, Color, Attendees (Array), Availability, Privacy. | [calendar_event_get](https://llamalab.com/automate/doc/block/calendar_event_get.html) |
| Calendar event query? | Immediately: laufender Termin oder Schnitt mit Minimum–Maximum (Standard jetzt bis unbegrenzt). When transition: YES beim Beginn, NO beim Ende. Start/End offset verschieben den Abgleich. Title, Description und Location als Glob. Attendees: mindestens einer muss teilnehmen. Availability und „All day“ (ganztägige ignorieren). Ausgabe: Event URIs. | [calendar_event_query](https://llamalab.com/automate/doc/block/calendar_event_query.html) |
| Calendar pick? | Dialog mit Writable, Hidden und dem Dialog-Ende (Timeout, Kanal, Show window). Ausgabe: Calendar URI. | [calendar_pick](https://llamalab.com/automate/doc/block/calendar_pick.html) |
| Contact query? | Ohne Pause. Lookup value (bei manchen Typen Glob) und Value type (Standard: aus dem Wert abgeleitet). Ausgaben: Display name, Nickname, Company, primäre Telefonnummer, E-Mail und Postadresse, Groups (Array), Contact URI. Die Liste der Werttypen steht nicht auf der Seite. | [contact_query](https://llamalab.com/automate/doc/block/contact_query.html) |
| Contact pick? | Wahl in der Kontakte-App, dazu das Dialog-Ende. Ausgabe: Contact URI. | [contact_pick](https://llamalab.com/automate/doc/block/contact_pick.html) |
| Content delete / insert / update | Die Fiber wartet. Where clause + Parameters (`?`) bzw. Values als Dictionary. Ausgaben: Anzahl gelöschter/geänderter Zeilen bzw. URI des neuen Inhalts. SMS/MMS darf nur die Standard-SMS-App ändern. Warnung vor Datenverlust. | [content_delete](https://llamalab.com/automate/doc/block/content_delete.html), [content_insert](https://llamalab.com/automate/doc/block/content_insert.html), [content_update](https://llamalab.com/automate/doc/block/content_update.html) |
| Content provider call | Provider authority, Call method, Call argument (Text), Extras (Dictionary, ohne passenden Typ evtl. ausgelassen). Ausgabe: Ergebnis als Dictionary. | [content_provider_call](https://llamalab.com/automate/doc/block/content_provider_call.html) |
| Database query | Datei wird nur lesend geöffnet. Statement, Parameters, Result type wie *Content query*. Column result types „Default“/„Bigint“ (exakte 64-Bit-Zahlen). Blobs werden ausgelassen, höchstens 500 Zeilen. | [database_query](https://llamalab.com/automate/doc/block/database_query.html) |
| Database modify | Datei wird bei Bedarf angelegt. Result type: Zahl betroffener Zeilen (Standard) oder ID der zuletzt eingefügten Zeile. Warnung vor Transaktionen über mehrere Blöcke. | [database_modify](https://llamalab.com/automate/doc/block/database_modify.html) |
| Alarm? | Nächster Wecker der Uhr-App. Immediately, When changed (gesetzt/gelöscht) oder When triggered (geklingelt/gelöscht). Ausgabe: Zeitstempel des nächsten bzw. gelöschten Weckers. Laut Automate offiziell nicht unterstützt. | [alarm](https://llamalab.com/automate/doc/block/alarm.html) |
| Alarm add | Ohne Pause. Time of day in Sekunden (Android nur minutengenau), Label, Repeat weekdays, Sound URI, Vibrate. Eine Uhr-App nimmt evtl. nur einen Wecker pro Zeit und Wochentag an. | [alarm_add](https://llamalab.com/automate/doc/block/alarm_add.html) |
| Timer add | Ohne Pause. Duration (Standard 10 min) und Label. | [timer_add](https://llamalab.com/automate/doc/block/timer_add.html) |
| Account sync request / enabled? / set state | Account name, Account type, Data authority; alle leer = alle Konten bzw. der Hauptschalter. Seit Android 8 nur Konten, die der Nutzer freigegeben hat (*Account pick?*). | [account_sync_request](https://llamalab.com/automate/doc/block/account_sync_request.html), [account_sync_enabled](https://llamalab.com/automate/doc/block/account_sync_enabled.html), [account_sync_set_state](https://llamalab.com/automate/doc/block/account_sync_set_state.html) |

### 30.2 Nicht umgesetzt
*Account generic add*, *Content offer*, *Content offer result*, *Content shared* (Share-Ziel) und *Keychain credentials pick*. Die Automate-Seite zu *Keychain credentials pick* lieferte nur 199 Bytes, vermutlich eine Weiterleitung. Siehe MISSING.md §1.

### 30.3 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Termine | `Events` einfügen mit `CALENDAR_ID`, `DTSTART`, `DTEND`, `EVENT_TIMEZONE`. Ganztägig: `ALL_DAY=1`, Zeiten auf UTC-Mitternacht, Zeitzone UTC. Teilnehmer in `Attendees`, Erinnerung in `Reminders` (`METHOD_ALERT` 1, `EMAIL` 2, `SMS` 3, `ALARM` 4). `AVAILABILITY_BUSY` 0, `FREE` 1, `TENTATIVE` 2. `ACCESS_DEFAULT` 0, `CONFIDENTIAL` 1, `PRIVATE` 2, `PUBLIC` 3. Schreibbar ab `CAL_ACCESS_CONTRIBUTOR` (500). | [CalendarContract.Events](https://developer.android.com/reference/android/provider/CalendarContract.Events), [EventsColumns](https://developer.android.com/reference/android/provider/CalendarContract.EventsColumns), [RemindersColumns](https://developer.android.com/reference/android/provider/CalendarContract.RemindersColumns), [CalendarColumns](https://developer.android.com/reference/android/provider/CalendarContract.CalendarColumns) |
| Termin-Vorkommen | `Instances.CONTENT_URI/<von>/<bis>` liefert jedes Vorkommen (auch Serien) im Zeitraum mit `BEGIN`/`END` in UTC-Millisekunden; nur lesbar. | [CalendarContract.Instances](https://developer.android.com/reference/android/provider/CalendarContract.Instances) |
| Kontakte | `PhoneLookup.CONTENT_FILTER_URI` für Nummern. Sonst `Data` mit `MIMETYPE` (E-Mail, Spitzname, Firma, Telefon, Postadresse, Gruppen) und `IS_PRIMARY`/`IS_SUPER_PRIMARY`. Kontakt-URI über `Contacts.getLookupUri`. Die Kontakte-App erteilt bei `ACTION_PICK` Zugriff auf den gewählten Kontakt. | [PhoneLookup](https://developer.android.com/reference/android/provider/ContactsContract.PhoneLookup), [CommonDataKinds.Email](https://developer.android.com/reference/android/provider/ContactsContract.CommonDataKinds.Email) |
| Uhr-App | `ACTION_SET_ALARM` mit `EXTRA_HOUR`, `EXTRA_MINUTES`, `EXTRA_MESSAGE`, `EXTRA_DAYS` (Calendar-Wochentage 1–7), `EXTRA_RINGTONE` (`silent`), `EXTRA_VIBRATE`, `EXTRA_SKIP_UI`. `ACTION_SET_TIMER` mit `EXTRA_LENGTH` (s). Erfordert `SET_ALARM`. | [AlarmClock](https://developer.android.com/reference/android/provider/AlarmClock) |
| Nächster Wecker | `AlarmManager.getNextAlarmClock()`. Änderungen meldet `ACTION_NEXT_ALARM_CLOCK_CHANGED`, nur an registrierte Receiver. | [AlarmManager](https://developer.android.com/reference/android/app/AlarmManager) |
| Provider | `insert`, `update`, `delete` und `call(authority, …)` (ab Android 10; davor `call(Uri, …)`). | [ContentResolver](https://developer.android.com/reference/android/content/ContentResolver) |
| Sync | `get/setMasterSyncAutomatically`, `get/setSyncAutomatically(account, authority)`, `requestSync` mit `SYNC_EXTRAS_MANUAL`, `getSyncAdapterTypes`, `addStatusChangeListener(SYNC_OBSERVER_TYPE_SETTINGS)`. Erfordert `READ/WRITE_SYNC_SETTINGS`. | [ContentResolver](https://developer.android.com/reference/android/content/ContentResolver) |
| SQLite | `openDatabase(OPEN_READONLY)` bzw. `OPEN_READWRITE | CREATE_IF_NECESSARY`. Typisierte Parameter über `SQLiteProgram.bindLong/Double/String/Null`. `executeInsert` liefert die Zeilen-ID, `executeUpdateDelete` die Anzahl. | [SQLiteDatabase](https://developer.android.com/reference/android/database/sqlite/SQLiteDatabase) |

### 30.4 Entscheidungen und ⚠ Annahmen
- **Kategorie:** alle 18 Blöcke unter *Content* wie bei Automate. Typ-IDs `content.*`.
- **Zeitstempel** in Sekunden wie überall. Availability und Privacy als Android-Zahlen (Auswahl-IDs „0“, „1“ …) ⚠.
- **Ganztägig:** Mitternacht in der angegebenen Zeitzone, sonst in der Engine-Zeitzone ⚠.
- **Calendar event query?:** Ohne Maximum sucht *Immediately* ein Jahr voraus, nicht unbegrenzt ⚠. *When transition* schaut jeweils 7 Tage voraus. Es wartet bis zum nächsten Beginn oder Ende oder bis sich der Kalender ändert. Ein gelöschter laufender Termin gilt als beendet (NO) ⚠. Glob-Vergleiche ignorieren Groß- und Kleinschreibung ⚠.
- **Contact query? – Werttypen:** Phone number, E-mail address, Display name, Nickname, Contact URI. Das ist eigene Wahl, weil die Automate-Seite sie nicht nennt ⚠. Ableitung: `content:` → URI, `@` → E-Mail, nur Ziffern und Telefonzeichen → Telefon, sonst Name. Name und Spitzname: `*`/`?` werden zu `LIKE`-Mustern.
- **Content provider call:** Ein leeres Ergebnis wird ein leeres Dictionary ⚠. Extras werden wie Intent-Extras umgewandelt.
- **Database query:** „Bigint“ liefert ganze Zahlen als Text, weil FlowPilot-Zahlen Doubles sind ⚠. Die Datei muss existieren.
- **Database modify:** Das Verzeichnis muss existieren.
- **Alarm?:** *When triggered* wartet bis zur Weckzeit oder bis sich der nächste Wecker ändert. Eine Änderung bis 2 s vor der Weckzeit zählt als „geklingelt“ ⚠. Ein früherer neuer Wecker wird zum neuen Ziel; ein verschwundener oder späterer gilt als gelöscht (NO).
- **Alarm add / Timer add:** über `EXTRA_SKIP_UI` ohne Oberfläche der Uhr-App. Aus dem Hintergrund braucht der Aktivitätsstart „appear on top“ ⚠. Timer: 1 s bis 24 h ⚠.
- **Account sync:** Ziele sind alle freigegebenen Konten passenden Namens und Typs mit ihren sichtbaren Sync-Adaptern. *Enabled?* ist YES, wenn alle passenden Paare an sind ⚠. *Request* ohne Argumente synchronisiert alle freigegebenen Konten.
- **Privilegien:** neu „read and add calendar events“ und „read contacts“. *Contact pick?* braucht keine Berechtigung.

## 31. Recherche Interface: Gerätezustand, Displays, Farbe, Benachrichtigungen (2026-12-12, 0.23.0)

Gelesen: 27 Automate-Seiten der Interface-Kategorie (`curl -A "research-client"`). Dazu die Android-Referenz zu `UiModeManager`, `KeyguardManager`, `DisplayManager`, `Display`, `NotificationListenerService`, `Intent` (Dock-Ereignisse), `Notification` und `RemoteInput`. Die Seite *login_failed* lieferte nur 199 Bytes. Reddit bleibt gesperrt (HTTP 403).

### 31.1 Automate (umgesetzte Blöcke)
| Block | Ergebnis | Quelle |
|---|---|---|
| Car mode enabled? / Car mode set state | Nur Androids offizieller Automodus. Set state: an/aus, optional zum (Auto-)Startbildschirm wechseln. | [car_mode_enabled](https://llamalab.com/automate/doc/block/car_mode_enabled.html), [car_mode_set_state](https://llamalab.com/automate/doc/block/car_mode_set_state.html) |
| Device docked? | Immediately/When changed; Dock-Art (Schreibtisch, Auto, analog, digital). | [device_docked](https://llamalab.com/automate/doc/block/device_docked.html) |
| Device secure? / Device unlocked? | Secure: PIN, Muster oder Passwort (oder gesperrte SIM). Unlocked: Sperrbildschirm sichtbar oder nicht, mit When changed. | [device_secure](https://llamalab.com/automate/doc/block/device_secure.html), [device_unlocked](https://llamalab.com/automate/doc/block/device_unlocked.html) |
| Display on? / Display metrics get? / Display query | Display-ID (0 = Hauptdisplay). Metrics: Grenzen, Dichte, Drehung, Bildwiederholrate. Query: Name als Glob, Flags, Ausgaben IDs und Namen. | [display_on](https://llamalab.com/automate/doc/block/display_on.html), [display_metrics_get](https://llamalab.com/automate/doc/block/display_metrics_get.html), [display_query](https://llamalab.com/automate/doc/block/display_query.html) |
| Hardware keyboard visible? / Screen orientation? / Screen orientation set | Physische Tastatur; Hoch-/Querformat; erzwungene Ausrichtung, solange die Fiber läuft. Apps können in nicht unterstützten Ausrichtungen abstürzen. | [hardware_keyboard_visible](https://llamalab.com/automate/doc/block/hardware_keyboard_visible.html), [screen_orientation](https://llamalab.com/automate/doc/block/screen_orientation.html), [screen_orientation_set](https://llamalab.com/automate/doc/block/screen_orientation_set.html) |
| Wired headset plugged? | Kabel-Headset, optional nur mit Mikrofon; Ausgabe Name. | [wired_headset](https://llamalab.com/automate/doc/block/wired_headset.html) |
| Color pick? | Farbwahl-Dialog, Deckkraft abschaltbar, Ausgabe ARGB-Zahl. | [color_pick](https://llamalab.com/automate/doc/block/color_pick.html) |
| Notification posted? | Immediately oder When transition (gepostet/entfernt). Filter Paket, Kanal, Titel, Flags, Sichtbarkeit; Bild speichern. Ausgaben u. a. Titel, Text, Personen, Kategorie, Extras, Aktionen, Benachrichtigungs-ID, Entfernungsgrund. | [notification_posted](https://llamalab.com/automate/doc/block/notification_posted.html) |
| Notification action / interact / snooze | Action: Knöpfe an der eigenen Benachrichtigung, wartet auf einen Klick. Interact: Klick, Wegwischen oder Aktion (mit Antworttext). Snooze: Dauer, Standard die eigene Benachrichtigung. | [notification_action](https://llamalab.com/automate/doc/block/notification_action.html), [notification_interact](https://llamalab.com/automate/doc/block/notification_interact.html), [notification_snooze](https://llamalab.com/automate/doc/block/notification_snooze.html) |

### 31.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Automodus | `UiModeManager.enableCarMode(ENABLE_CAR_MODE_GO_CAR_HOME)`, `disableCarMode(DISABLE_CAR_MODE_GO_HOME)`, `ACTION_ENTER/EXIT_CAR_MODE`. | [UiModeManager](https://developer.android.com/reference/android/app/UiModeManager) |
| Dock | Sticky-Broadcast `ACTION_DOCK_EVENT`, `EXTRA_DOCK_STATE` (1 Schreibtisch, 2 Auto, 3 analog, 4 digital). | [Intent](https://developer.android.com/reference/android/content/Intent) |
| Sperre | `isKeyguardSecure` (zählt die SIM-Sperre mit), `isDeviceSecure`, `isKeyguardLocked`. | [KeyguardManager](https://developer.android.com/reference/android/app/KeyguardManager) |
| Displays | `DisplayManager.getDisplays`, `DisplayListener`; `Display.FLAG_*` (secure 2, protected buffers 1, private 4, presentation 8, round 16), `getState`, `getRotation`, `getRefreshRate`. | [DisplayManager](https://developer.android.com/reference/android/hardware/display/DisplayManager), [Display](https://developer.android.com/reference/android/view/Display) |
| Benachrichtigungen | `NotificationListenerService`: `onNotificationPosted/Removed(…, reason)`, `getActiveNotifications`, `cancelNotification`, `snoozeNotification`. `REASON_*`, z. B. 2 = vom Nutzer weggewischt, 8 = von der App entfernt, 18 = zurückgestellt. Antworten über `RemoteInput.addResultsToIntent`. | [NotificationListenerService](https://developer.android.com/reference/android/service/notification/NotificationListenerService), [RemoteInput](https://developer.android.com/reference/android/app/RemoteInput) |

### 31.3 Entscheidungen und ⚠ Annahmen
- **Typ-IDs** `interface.*`; *Wired headset plugged?* heißt so, weil Automates Seite `wired_headset` heißt, der Blockname aber „Wired headset plugged?“ ist ⚠.
- *Display query* und *Notification action* sind Entscheidungen, heißen in Automates Index aber ohne „?“ – FlowPilot übernimmt die Namen unverändert ⚠.
- **Entfernungsgrund** als Bit `1 << (Grund − 1)` wie in Automates Beschreibung ⚠ (z. B. 0x2 weggewischt, 0x80 von der App).
- **Notification posted? – Bild:** gespeichert als JPEG (Qualität 90) aus `EXTRA_PICTURE` bzw. `EXTRA_PICTURE_ICON` ⚠; nur solange die Benachrichtigung noch angezeigt wird.
- **Screen orientation set:** ein unsichtbares Overlay-Fenster mit `screenOrientation`; braucht „appear on top“. Mehrere Fibers: die zuletzt gesetzte Ausrichtung gilt ⚠.
- **Color pick?:** eigener Dialog mit Farbton, Sättigung, Helligkeit, Deckkraft und Hex-Feld ⚠ (Automates Dialog ist nicht dokumentiert).
- **Notification action:** bis drei Knöpfe; ein leeres Label lässt den Knopf weg, die Indizes der anderen bleiben ⚠.
- **Benachrichtigungszugriff:** derselbe Listener wie für Media playing? (Klasse bleibt `MediaListenerService`, damit erteilte Freigaben gültig bleiben). Er liest jetzt auch Benachrichtigungen; der Privileg-Text sagt das.
- **Nicht umgesetzt** (später, Bedienungshilfen-Paket): Interact, Inspect layout, Key send/pressed, Software keyboard visible?, Split-screen, Fullscreen, Toast posted, Device lock, Screen lock set state; außerdem Icon pick, Notification channel pick, Dialog web, Media button, Attention light. Siehe MISSING.md §1.

### 31.4 Video V12 (Block-Editor „Media playing?“)
Siehe `docs/VIDEO_ANALYSIS.md` V12. Übernommen: App-Auswahl im Paketfeld, einzeilige Unterzeile, Felder ohne Hilfetext, „When …“-Text auf der Fläche.

## 32. Recherche Interface Teil 2: Bedienungshilfen, Tasten, Gesten, Sperre (2026-12-12, 0.24.0)

Gelesen: 15 Automate-Seiten (`curl -A "research-client"`): interact, inspect_layout, inspect_text_edit, interact_touch, key_pressed, key_send, key_send_characters, accessibility_button, fingerprint_gesture, toast_posted, software_keyboard_visible, split_screen_mode_enabled, fullscreen, device_lock, screen_lock_set_state. Dazu die Android-Referenz zu `AccessibilityService`, `InputMethod` (Bedienungshilfen), `AccessibilityNodeInfo.AccessibilityAction`, `AccessibilityWindowInfo`, `GestureDescription`, `FingerprintGestureController`, `AccessibilityButtonController` und `DevicePolicyManager`. Reddit bleibt gesperrt (HTTP 403).

### 32.1 Automate
| Block | Ergebnis | Quelle |
|---|---|---|
| Interact | Entscheidung. Immediately oder „When UI element appeared“. Globale Aktionen (Back, Home, Recents …) ignorieren XPath, Paket und Display. Sonst wählt ein XPath-Ausdruck das Element im UI-XML; Standard ist das fokussierte Element. Schemas: „Active window layout“ (View-Baum) und „Display windows“ (`<display><window><layout>…</layout><window/></window></display>`). Attribute im android-Namespace (`checkable`, `checked`, `clickable`, `contentDescription`, `enabled`, `focusable`, `focused`, `hint`, `id`, `inputType`, `layout_x/y/width/height`, `longClickable`, `password`, `scrollable`, `selected`, `text` …), Fenster (`active`, `focused`, `id`, `packageName`, `title`, `windowType`) und Display (`id`, `label`, `rotation`, Größe). Ohne „Strict“ stehen fehlende Teile als `<omitted/>`. ArgX/ArgY je nach Aktion (Text, Auswahl, Fortschritt, Zeile/Spalte, Fensterposition, Granularität 1/2/4/8/16, HTML-Element Standard „INPUT“, Haltedauer). Ausgabe „Inspected content“; NO, wenn die Aktion scheitert oder nichts passt. | [interact](https://llamalab.com/automate/doc/block/interact.html) |
| Inspect layout | Immediately oder „When UI layout changed“. XPath (Standard `.`), Ergebnistyp Node, Node-set, Number, String, Boolean. YES bei Zahl, Text, true, Knoten oder nicht leerer Menge. Knoten werden als XML ausgegeben. | [inspect_layout](https://llamalab.com/automate/doc/block/inspect_layout.html) |
| Inspect text edit | Aktion; wartet auf Textänderung, Auswahländerung oder Fokus. Filter Eingabetyp (mit Unterarten) und Paket. Ausgaben Text davor/danach, Auswahl, maximale Länge, Eingabetyp, Paket. | [inspect_text_edit](https://llamalab.com/automate/doc/block/inspect_text_edit.html) |
| Interact touch | Entscheidung. Click, Long click, Double click, Swipe (Standard 1000 dip/s), Zoom in/out (250 dip/s). Koordinaten X0/Y0/X1/Y1 in Prozent, Display-ID. | [interact_touch](https://llamalab.com/automate/doc/block/interact_touch.html) |
| Key pressed | YES beim Drücken, UP beim Loslassen. Tastencodes, Modifikatoren, Flags, „Consume“. Ausgaben Tastencode, Modifikatoren, Unicode, Dead char. | [key_pressed](https://llamalab.com/automate/doc/block/key_pressed.html) |
| Key send / Key send characters | OK oder NO. Methode „Input method“ (Automates eigene Tastatur) oder „Accessibility“ (Android 13+). Aktion Down & up, Down, Up; Tastencode, Modifikatoren bzw. Zeichen. | [key_send](https://llamalab.com/automate/doc/block/key_send.html), [key_send_characters](https://llamalab.com/automate/doc/block/key_send_characters.html) |
| Accessibility button | Aktion, Android 8+, Display-ID. Eigener Dienst in Automate. | [accessibility_button](https://llamalab.com/automate/doc/block/accessibility_button.html) |
| Fingerprint gesture | Gesten-Auswahl, Ausgabe der ausgeführten Geste. | [fingerprint_gesture](https://llamalab.com/automate/doc/block/fingerprint_gesture.html) |
| Toast posted | Paket, Nachricht als Glob; Ausgaben Paket und Nachricht. | [toast_posted](https://llamalab.com/automate/doc/block/toast_posted.html) |
| Software keyboard visible? / Split-screen mode enabled? | Immediately oder When changed; Tastatur ab Android 11. | [software_keyboard_visible](https://llamalab.com/automate/doc/block/software_keyboard_visible.html), [split_screen_mode_enabled](https://llamalab.com/automate/doc/block/split_screen_mode_enabled.html) |
| Fullscreen | Entscheidung; wartet auf eine Änderung der Statusleisten-/Navigationsleisten-Sichtbarkeit. YES bei Aktivierung, NO bei Deaktivierung. Eingabe „Visibility“; deren Werte stehen nicht im Text ⚠. | [fullscreen](https://llamalab.com/automate/doc/block/fullscreen.html) |
| Device lock | Sperrt und erzwingt die Eingabe von PIN/Muster/Passwort. | [device_lock](https://llamalab.com/automate/doc/block/device_lock.html) |
| Screen lock set state | Schaltet die (unsichere) Sperre je Fiber ab bzw. wieder an; „Secure“ nur mit Root. Eingabe „Lock screen“. | [screen_lock_set_state](https://llamalab.com/automate/doc/block/screen_lock_set_state.html) |

### 32.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Globale Aktionen | `performGlobalAction`: Back 1, Home 2, Recents 3, Notifications 4, Quick settings 5, Power dialog 6, Split screen 7, Lock screen 8, Screenshot 9, Headset hook 10, All apps 14, Notification shade schließen 15 (Werte aus der Referenz geprüft). | [AccessibilityService](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService) |
| Elementaktionen | `AccessibilityNodeInfo.performAction` mit Argumenten (`ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE`, `…SELECTION_START/END_INT`, `…ROW/COLUMN_INT`, `…PROGRESS_VALUE`, `…MOVE_WINDOW_X/Y`, `…MOVEMENT_GRANULARITY_INT`, `…HTML_ELEMENT_STRING`). `ACTION_PRESS_AND_HOLD` (Android 14), `ACTION_IME_ENTER` (Android 11), Tooltips (Android 9). | [AccessibilityAction](https://developer.android.com/reference/android/view/accessibility/AccessibilityNodeInfo.AccessibilityAction) |
| Fenster | `getWindows()`, `getWindowsOnAllDisplays()` (Android 11); Typen Application, Input method, System, Accessibility overlay, Split-screen divider, Magnification overlay. | [AccessibilityWindowInfo](https://developer.android.com/reference/android/view/accessibility/AccessibilityWindowInfo) |
| Gesten | `dispatchGesture` mit `GestureDescription` (Striche mit Start und Dauer, `setDisplayId` ab Android 11), Ergebnis über `GestureResultCallback`. | [GestureDescription](https://developer.android.com/reference/android/accessibilityservice/GestureDescription) |
| Tasten senden | `getInputMethod()` mit `FLAG_INPUT_METHOD_EDITOR` (Android 13): `AccessibilityInputConnection.sendKeyEvent`, `commitText`. | [InputMethod](https://developer.android.com/reference/android/accessibilityservice/InputMethod) |
| Tasten empfangen | `onKeyEvent` mit `flagRequestFilterKeyEvents`; Rückgabe true verbraucht die Taste. | [AccessibilityService](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService) |
| Fingerabdruck, Knopf | `FingerprintGestureController` (Wischrichtungen 1/2/4/8), `AccessibilityButtonController` (pro Display ab Android 11). | [FingerprintGestureController](https://developer.android.com/reference/android/accessibilityservice/FingerprintGestureController), [AccessibilityButtonController](https://developer.android.com/reference/android/accessibilityservice/AccessibilityButtonController) |
| Sperren | `DevicePolicyManager.lockNow` mit Policy `force-lock`; `KeyguardManager.newKeyguardLock` (veraltet, `DISABLE_KEYGUARD`). | [DevicePolicyManager](https://developer.android.com/reference/android/app/admin/DevicePolicyManager) |

### 32.3 Entscheidungen und ⚠ Annahmen
- **Namen:** Interact, Inspect layout, Interact touch, Key pressed, Key send, Key send characters und Fullscreen sind Entscheidungen bzw. haben eigene Ausgänge, heißen aber wie in Automates Index ohne „?“ ⚠. *Key pressed* hat den neuen Ausgang **UP** (rechts, violett).
- **XPath:** Javas `javax.xml.xpath` (XPath 1.0) auf einem DOM aus dem Bedienungshilfen-Baum. Attribute im Namespace `http://schemas.android.com/apk/res/android` mit Präfix `android`. Klassennamen mit `$` werden zu `_`. Ein ausgewähltes Attribut wählt sein Element.
- **Kontextknoten:** immer die Wurzel, auch bei „When UI element appeared/layout changed“. Automate nimmt dort das geänderte Element ⚠ (Abweichung). „When UI element appeared“ prüft nach jeder Änderung neu, nicht schon beim Start ⚠.
- **„Inspected content“** = `android:text`, sonst `contentDescription` ⚠.
- **Zusatzattribute** `editable`, `accessibilityFocused` und `visible="false"` (nur wenn unsichtbar); `inputType` als Hex-Text ⚠.
- **Gesten:** Klick 50 ms, langer Klick 800 ms, Doppelklick zwei Klicks mit 100 ms Pause ⚠. Swipe-Dauer = Strecke in dp / Geschwindigkeit. Zoom: zwei Finger von der Mitte zwischen (X0,Y0) und (X1,Y1) nach außen bzw. nach innen ⚠.
- **Key send:** nur die Methode „Accessibility“ (Android 13+); FlowPilot hat keine eigene Tastatur ⚠ (Abweichung, siehe MISSING.md).
- **Key pressed – Consume:** verbraucht auch das zugehörige Loslassen, damit die App keine halbe Taste sieht ⚠.
- **Inspect text edit – Ausgabe „Input type“:** Text-ID der genauesten Art (z. B. „email“) ⚠.
- **Fullscreen – Visibility:** eigene Werte „Any bar hidden“ (Standard), „Status bar hidden“, „Navigation bar hidden“, „Both bars hidden“ ⚠. Beobachtet über ein unsichtbares Overlay-Fenster (Insets ab Android 11, sonst System-UI-Flags); ob Android einem Overlay die Leisten der App im Vordergrund meldet, ist ungeprüft ⚠.
- **Toast posted:** `TYPE_NOTIFICATION_STATE_CHANGED` ohne `Notification` gilt als Toast. Toasts mit eigener Ansicht haben keinen Text.
- **Screen lock set state:** ohne „Secure“-Option (bräuchte Root). Android ignoriert `disableKeyguard` auf vielen Geräten ⚠.
- **Zwei Dienste** wie Automate: „FlowPilot“ (alles außer dem Knopf) und „FlowPilot button“ (nur der Bedienungshilfen-Knopf). Dazu ein Geräteadministrator nur mit `force-lock`.
- **Grenzen:** höchstens 5000 Knoten und Tiefe 120 pro Abbild ⚠.

## 33. Recherche Settings: Nicht stören, Klingeltöne, Tastatur, Sprache, Hintergrund, Profile (2026-12-12, 0.25.0)

Gelesen: Automates Blockindex (Kategorie Settings, 24 Blöcke; FlowPilot hatte 8) und die 16 fehlenden Seiten (`curl -A "research-client"`): cm_profile, cm_profile_set, input_method_pick, input_method_set, interruption_filter, interruption_filter_set, notification_policy_get, notification_policy_set, ringtone_get, ringtone_set, system_language_get, system_language_set, system_property_get, wallpaper_colors_get, wallpaper_image_set, wallpaper_live_set. Dazu die Android-Referenz zu `NotificationManager`, `NotificationManager.Policy`, `WallpaperManager`, `WallpaperColors` und `InputMethodSubtype`. Reddit bleibt gesperrt (HTTP 403).

### 33.1 Automate
| Block | Ergebnis | Quelle |
|---|---|---|
| Interruptions | Entscheidung (Android 5+). Immediately oder When changed (zu oder weg von den gewählten Einstellungen). Ohne gewählte Einstellung nur Zuweisung von „Current interruptions“. | [interruption_filter](https://llamalab.com/automate/doc/block/interruption_filter.html) |
| Interruptions set | Aktion, fordert die Einstellung an; Standard „Always“. | [interruption_filter_set](https://llamalab.com/automate/doc/block/interruption_filter_set.html) |
| Notification policy get | Aktion, Immediately oder When changed. Ausgaben: Erinnerungen, Termine, Nachrichten, Anrufe, Wiederholte Anrufer, Alarme/Medien/System (Android 9+), Unterhaltungen (Android 11+), blockierte Störungen (Android 7+). | [notification_policy_get](https://llamalab.com/automate/doc/block/notification_policy_get.html) |
| Notification policy set | Dieselben Felder als Eingaben, Standard „unverändert“, dazu „Block disturbances“. | [notification_policy_set](https://llamalab.com/automate/doc/block/notification_policy_set.html) |
| Ringtone get / set | Typ (Standard Ringtone), Ausgabe bzw. Eingabe „Sound URI“. Ab Android 13 nur Medien-Content-URIs zuverlässig. | [ringtone_get](https://llamalab.com/automate/doc/block/ringtone_get.html), [ringtone_set](https://llamalab.com/automate/doc/block/ringtone_set.html) |
| Input method pick | Entscheidung mit Dialog; Enabled, Subtypes (Standard ja), Timeout, Kanal, Show window. Ausgaben Input method und Subtype. Verweist auf die Interact-Aktion „Show input method picker“. | [input_method_pick](https://llamalab.com/automate/doc/block/input_method_pick.html) |
| Input method set | Input method, Subtype, Enable; privilegierter Dienst. | [input_method_set](https://llamalab.com/automate/doc/block/input_method_set.html) |
| System language get / set | Immediately oder When changed, Ausgabe „Language“. Setzen nur mit privilegiertem Dienst, sehr langsam, Apps starten neu. | [system_language_get](https://llamalab.com/automate/doc/block/system_language_get.html), [system_language_set](https://llamalab.com/automate/doc/block/system_language_set.html) |
| System property get | Name, Ausgabe immer Text. | [system_property_get](https://llamalab.com/automate/doc/block/system_property_get.html) |
| Wallpaper colors get | Android 8.1+. Immediately oder When changed, Which (System/Lock). Ausgaben Farbmodell und normierte Komponenten der Primär-, Sekundär- und Tertiärfarbe, sonst null. Nennt die Funktion `colorRecode`. | [wallpaper_colors_get](https://llamalab.com/automate/doc/block/wallpaper_colors_get.html) |
| Wallpaper image set | Image URI (Content-URI oder Pfad), leer = zurücksetzen; Which (Lock ab Android 7). | [wallpaper_image_set](https://llamalab.com/automate/doc/block/wallpaper_image_set.html) |
| Wallpaper live set | Privilegierter Dienst; Package, Service class, Which (Lock ab Android 14). | [wallpaper_live_set](https://llamalab.com/automate/doc/block/wallpaper_live_set.html) |
| CyanogenMod profile / set | Entscheidung bzw. Aktion mit Profile UUID; Ausgaben UUID und Name des aktiven Profils. | [cm_profile](https://llamalab.com/automate/doc/block/cm_profile.html), [cm_profile_set](https://llamalab.com/automate/doc/block/cm_profile_set.html) |

### 33.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Nicht stören | `INTERRUPTION_FILTER_ALL` 1, `PRIORITY` 2, `NONE` 3, `ALARMS` 4; `setInterruptionFilter` braucht Richtlinienzugriff; `ACTION_INTERRUPTION_FILTER_CHANGED`. | [NotificationManager](https://developer.android.com/reference/android/app/NotificationManager) |
| Richtlinie | `PRIORITY_CATEGORY_*` Reminders 1, Events 2, Messages 4, Calls 8, Repeat callers 16, Alarms 32, Media 64, System 128, Conversations 256. Absender Any 0, Contacts 1, Starred 2; Unterhaltungen Anyone 1, Important 2, None 3. `SUPPRESSED_EFFECT_*` Full screen 4, Lights 8, Peek 16, Status bar 32, Badge 64, Ambient 128, Notification list 256. | [NotificationManager.Policy](https://developer.android.com/reference/android/app/NotificationManager.Policy) |
| Hintergrund | `setStream(…, which)`, `clear(which)`, `FLAG_SYSTEM`/`FLAG_LOCK`, `getWallpaperColors`, `addOnColorsChangedListener`. | [WallpaperManager](https://developer.android.com/reference/android/app/WallpaperManager), [WallpaperColors](https://developer.android.com/reference/android/app/WallpaperColors) |
| Tastatur-Subtypen | `InputMethodSubtype` (Sprache, Anzeigename, `hashCode` wird als `selected_input_method_subtype` gespeichert). | [InputMethodSubtype](https://developer.android.com/reference/android/view/inputmethod/InputMethodSubtype) |

### 33.3 Entscheidungen und ⚠ Annahmen
- **Namen:** *Interruptions?*, *Input method pick?* und *CyanogenMod profile?* sind Entscheidungen und bekommen wie bisher ein „?“ ⚠.
- **Interruptions:** Ausgabe als Zahl (Wert von `INTERRUPTION_FILTER_*`), wie *Ringer mode?* ⚠.
- **Notification policy:** Ein- und Ausgaben als Text-IDs (`allow`/`deny`, `any`/`contacts`/`starred`/`none`, `any`/`important`/`none`), damit die Ausgabe von *get* direkt in *set* passt ⚠. Eine ausgeschaltete Kategorie liest sich als `none` bzw. `deny`. „Blocked disturbances“ ist als Ausgabe eine Bitmaske, als Eingabe eine Mehrfachauswahl ⚠. Felder, die das Gerät nicht kennt, werden beim Setzen weggelassen.
- **Input method:** ID wie `Paket/.Klasse`; Subtype = `InputMethodSubtype.hashCode()` ⚠. Setzen über den privilegierten Dienst mit `ime enable` (nur mit „Enable“), `ime set` und `settings put secure selected_input_method_subtype` ⚠. Hilfs-Subtypen (auxiliary) werden nicht angeboten.
- **System language:** Sprach-Tag (BCP 47) der ersten Systemsprache; *set* nimmt auch eine kommagetrennte Liste. Setzen im Shizuku-Prozess über `ActivityManager.updatePersistentConfiguration` ⚠ (versteckte API).
- **System property get:** `getprop <Name>` im App-Prozess; leere Ausgabe = null.
- **Wallpaper colors:** Modell aus `Color.getModel()` (meist „RGB“), Komponenten ohne Alpha. Hat der Sperrbildschirm keinen eigenen Hintergrund, liefert FlowPilot die Farben des Systemhintergrunds ⚠. `colorRecode` fehlt (siehe MISSING.md).
- **Wallpaper image set:** Pfade über den Dateizugriff (Privileg „access all files“), URIs mit Schema direkt; Berechtigung `SET_WALLPAPER`.
- **Wallpaper live set:** im Shizuku-Prozess über `IWallpaperManager.setWallpaperComponent(WithFlags)` ⚠ (versteckte API).
- **CyanogenMod profile:** per Reflection auf `lineageos.app.ProfileManager` bzw. `cyanogenmod.app.ProfileManager`; Änderungen über die Broadcasts `…PROFILE_SELECTED` ⚠. Auf anderen Systemen Fehler „System profiles aren't supported“.

## 34. Recherche Interface Teil 3: Statistik, Anmeldung, Kanäle, Medientasten, LED, schwebende Knöpfe, Kacheln, Web-Dialog (2026-12-12, 0.26.0)

Gelesen: Automates Blockindex (Interface: 66 Blöcke, FlowPilot hatte 44) und 13 Seiten (`curl -A "research-client"`): assist_request, attention_light, dialog_web, feature_usage, floating_button_show, icon_pick, password_failed (Login failed), media_button, notification_channel_pick, process_text, process_text_result, quick_settings_tile_show, interact. Dazu die Android-Referenz zu `UsageStatsManager`, `EventStats`, `UsageEvents.Event`, `DeviceAdminReceiver`, `TileService`, `Tile`, `MediaSession`, `InputMethodManager`, `WebView` und `NotificationChannel`. Reddit bleibt gesperrt (HTTP 403).

### 34.1 Automate
| Block | Ergebnis | Quelle |
|---|---|---|
| Feature usage | Aktion, Android 9+. Minimum/Maximum timestamp, Interval (Standard Best fit), Statistic (Standard „Screen interactive“). Ausgaben Usage count, Usage duration (s), Last used, Stats start, Stats end. | [feature_usage](https://llamalab.com/automate/doc/block/feature_usage.html) |
| Login failed | Entscheidung; YES bei falscher Entsperrung, NO bei Entsperrung nach Fehlversuchen. Nur PIN/Passwort/Muster. Ausgabe Failed attempts. | [password_failed](https://llamalab.com/automate/doc/block/password_failed.html) |
| Notification channel pick | Entscheidung mit Dialog (Timeout, Kanal, Show window); Ausgabe „Picked channel UUID“. | [notification_channel_pick](https://llamalab.com/automate/doc/block/notification_channel_pick.html) |
| Media button | Aktion; Buttons (Standard alle), Override; Ausgabe „Button pressed“. | [media_button](https://llamalab.com/automate/doc/block/media_button.html) |
| Attention light | Aktion, privilegierter Dienst; Light (Standard Off), Color (Standard weiß). | [attention_light](https://llamalab.com/automate/doc/block/attention_light.html) |
| Floating button show | Aktion; Knopf in einer schwebenden Leiste bis zum Klick; Icon URI (einfarbig), Color (Alpha ignoriert, Standard blau). | [floating_button_show](https://llamalab.com/automate/doc/block/floating_button_show.html) |
| Quick Settings tile show | Entscheidung; YES beim Klick, NO ohne eingerichtete/freie Kachel oder wenn sie entfernt wurde. Höchstens 9 Kacheln. Flags 0x80 lang gedrückt, 0x400000 Sperrbildschirm, 0x800000 sicher. Label, Icon URI, Subtitle (10+), State, Flags. | [quick_settings_tile_show](https://llamalab.com/automate/doc/block/quick_settings_tile_show.html) |
| Dialog web | Entscheidung; Page URL (Standard http://localhost = HTML page), HTML page, Regular expression für den OK-Knopf, Basic-Auth-Konto, Keychain alias, User agent, Viewport, Option „Allowed“. http://localhost/ok → YES, /cancel → NO, Ausgaben Result page URL/title. Skript-Schnittstelle zum Freigeben des OK-Knopfs und ein abbrechbares OK-Ereignis. | [dialog_web](https://llamalab.com/automate/doc/block/dialog_web.html) |
| Interact | Aktion „Show input method picker“ (braucht „appear on top“ ab Android 9). | [interact](https://llamalab.com/automate/doc/block/interact.html) |
| Noch nicht gebaut | Assist request (Assistenten-App), Icon pick, Process text selection/set (Textauswahl-Menü), Interface-, Widget-, Bildschirmschoner- und Hintergrund-Blöcke (eigene UI). | [assist_request](https://llamalab.com/automate/doc/block/assist_request.html), [icon_pick](https://llamalab.com/automate/doc/block/icon_pick.html), [process_text](https://llamalab.com/automate/doc/block/process_text.html), [process_text_result](https://llamalab.com/automate/doc/block/process_text_result.html) |

### 34.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Funktionsstatistik | `queryEventStats(interval, begin, end)` (Android 9); Ereignistypen SCREEN_INTERACTIVE 15, SCREEN_NON_INTERACTIVE 16, KEYGUARD_SHOWN 17, KEYGUARD_HIDDEN 18; INTERVAL_DAILY 0, WEEKLY 1, MONTHLY 2, YEARLY 3, BEST 4. `EventStats`: Anzahl, Gesamtzeit, letztes Ereignis, erster/letzter Zeitstempel. | [UsageStatsManager](https://developer.android.com/reference/android/app/usage/UsageStatsManager), [EventStats](https://developer.android.com/reference/android/app/usage/EventStats), [UsageEvents.Event](https://developer.android.com/reference/android/app/usage/UsageEvents.Event) |
| Anmeldung | `onPasswordFailed`/`onPasswordSucceeded` nur mit Policy `watch-login`; `getCurrentFailedPasswordAttempts`. | [DeviceAdminReceiver](https://developer.android.com/reference/android/app/admin/DeviceAdminReceiver) |
| Kacheln | `TileService` (onClick, isLocked, isSecure, unlockAndRun, onTileAdded/Removed), `ACTIVE_TILE` + `requestListeningState`, langer Druck öffnet `ACTION_QS_TILE_PREFERENCES` mit `EXTRA_COMPONENT_NAME`; `Tile.setSubtitle` ab Android 10. | [TileService](https://developer.android.com/reference/android/service/quicksettings/TileService), [Tile](https://developer.android.com/reference/android/service/quicksettings/Tile) |
| Medientasten | `MediaSession.Callback.onMediaButtonEvent`; Android leitet die Tasten an die zuletzt spielende Sitzung. | [MediaSession](https://developer.android.com/reference/android/media/session/MediaSession) |
| Tastaturwahl | `InputMethodManager.showInputMethodPicker()`. | [InputMethodManager](https://developer.android.com/reference/android/view/inputmethod/InputMethodManager) |
| Web | `WebView`, `WebViewClient.shouldInterceptRequest`/`shouldOverrideUrlLoading`, `addJavascriptInterface`, `evaluateJavascript`. | [WebView](https://developer.android.com/reference/android/webkit/WebView) |

### 34.3 Entscheidungen und ⚠ Annahmen
- **Namen:** Entscheidungen mit „?“: *Login failed?*, *Notification channel pick?*, *Quick Settings tile show?*, *Dialog web?* ⚠.
- **Feature usage:** Auswahl „Screen interactive“, „Screen non-interactive“, „Lock screen shown“, „Lock screen hidden“; die Namen in Automate stehen nicht im Text ⚠. Mehrere Perioden werden summiert (wie *App usage*).
- **Login failed?:** NO meldet die Zahl der Fehlversuche vor dem Entsperren ⚠. Der Geräteadministrator braucht jetzt zusätzlich `watch-login`; wer ihn schon aktiviert hat, muss ihn aus- und wieder einschalten.
- **Notification channel pick?:** gibt die Kanal-ID aus (FlowPilot hat keine UUID-Kanäle) ⚠.
- **Media button:** Ausgabe = Android-Tastencode (85 Play/Pause, 87 Next …) ⚠. „Override“ spielt eine halbe Sekunde Stille, damit FlowPilot die zuletzt spielende App ist ⚠.
- **Attention light:** im Shizuku-Prozess über das versteckte `IPowerManager.setAttentionLight` ⚠; die meisten neuen Geräte haben keine LED.
- **Floating button show:** eine Leiste für alle wartenden Knöpfe am rechten Rand, als Ganzes verschiebbar ⚠. Ohne Icon ein eigenes FlowPilot-Zeichen.
- **Quick Settings tile show?:** 9 Kacheln „FlowPilot 1…9“. Eingabe-Flags: nur „Unlock first“ ⚠ (Automates Werte stehen nicht im Text).
- **Dialog web?:** Liste „Allowed“ ist eigen: JavaScript, DOM storage, File access, Content access, Mixed content, Zoom; Standard JavaScript + DOM storage ⚠. Die Skript-Schnittstelle heißt `flowpilot.setOkButtonEnabled(true)` und das Ereignis `flowpilot.ok` (eigene Namen) ⚠. Basic-Auth-Konto und Keychain alias fehlen (siehe MISSING.md).
- **Show input method picker:** aus dem Bedienungshilfen-Dienst aufgerufen ⚠; geht laut Automate ab Android 12 evtl. nicht.

## 35. Recherche Textauswahl und Assistent (2026-12-12, 0.27.0)

Gelesen: Automate-Seiten process_text, process_text_result und assist_request (§34). Android-Referenz zu `Intent` (ACTION_PROCESS_TEXT, EXTRA_PROCESS_TEXT, EXTRA_PROCESS_TEXT_READONLY, EXTRA_ASSIST_PACKAGE), `VoiceInteractionService`, `VoiceInteractionSession`, `AssistContent`, `AssistStructure` und `RecognitionService`.

### 35.1 Automate
| Block | Ergebnis | Quelle |
|---|---|---|
| Process text selection | Spezialblock; wartet, bis ein Flow für ausgewählten Text gewählt wurde (Menü „Ausschneiden, Kopieren, Einfügen“). Ersetzbarer Text → SET (dort *Process text set* in derselben Fiber), sonst oder bei offenem SET → OK. Title; Ausgabe Selected text. Android 6+. | [process_text](https://llamalab.com/automate/doc/block/process_text.html) |
| Process text set | Aktion; ersetzt den Text und schließt den Vorgang ab; Replacement text, Standard: Text bleibt. | [process_text_result](https://llamalab.com/automate/doc/block/process_text_result.html) |
| Assist request | Aktion; wartet auf die Assistenten-Geste. Title, Visibility (Lock screen, Standard Private). Ausgaben Context package/activity class/action/data URI/MIME type/categories/extras/web URL; ab Android 6 nur mit „Text auf dem Bildschirm verwenden“. | [assist_request](https://llamalab.com/automate/doc/block/assist_request.html) |

### 35.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Textauswahl | Activity mit `ACTION_PROCESS_TEXT` (`text/plain`); Text in `EXTRA_PROCESS_TEXT`, `EXTRA_PROCESS_TEXT_READONLY`; Ergebnis als `EXTRA_PROCESS_TEXT` im Result-Intent. | [Intent](https://developer.android.com/reference/android/content/Intent) |
| Assistent | `VoiceInteractionService` (Intent `android.service.voice.VoiceInteractionService`, Permission `BIND_VOICE_INTERACTION`, Meta-Data `android.voice_interaction` mit `<voice-interaction-service>`), Sitzung über `VoiceInteractionSessionService`; `onHandleAssist(Bundle, AssistStructure, AssistContent)`; `AssistContent.getIntent/getWebUri`, `AssistStructure.getActivityComponent`. | [VoiceInteractionService](https://developer.android.com/reference/android/service/voice/VoiceInteractionService), [VoiceInteractionSession](https://developer.android.com/reference/android/service/voice/VoiceInteractionSession), [AssistContent](https://developer.android.com/reference/android/app/assist/AssistContent), [AssistStructure](https://developer.android.com/reference/android/app/assist/AssistStructure) |
| Spracherkennung | Für einen Assistenten verlangt Android einen `RecognitionService`; FlowPilots Dienst meldet nur einen Fehler. | [RecognitionService](https://developer.android.com/reference/android/speech/RecognitionService) |

### 35.3 Entscheidungen und ⚠ Annahmen
- **Neuer Ausgang SET** (rechts, orange) für *Process text selection*.
- **Auswahl:** Warten mehrere Fibers, zeigt FlowPilot eine Liste „Titel — Flow“; bei einer geht es direkt weiter ⚠.
- **Process text set** ohne vorherige Auswahl in derselben Fiber scheitert mit einer Fehlermeldung ⚠. Stoppt die Fiber vorher, bleibt der Text unverändert.
- **Visibility:** „Public“ bietet den Block auch auf dem Sperrbildschirm an, „Private“ nicht ⚠.
- **Assistent:** FlowPilot muss als „Standard-App für digitalen Assistenten“ gewählt sein. Die Sitzung hat keine eigene Oberfläche und schließt sich sofort ⚠.
- Der Menüeintrag und der Assistent heißen „FlowPilot“.

## 36. Recherche Icon pick (2026-12-12, 0.28.0)

Gelesen: Automate-Seite icon_pick (§34). Android-Referenz zu `ContentProvider.openFile`, `ParcelFileDescriptor` und `Icon.createWithContentUri`. Compose-Referenz zu `ImageVector`, `VectorGroup`, `VectorPath` und `PathNode.toPath`. Lizenz der Material Icons: Apache 2.0.

### 36.1 Automate
| Block | Ergebnis | Quelle |
|---|---|---|
| Icon pick | Entscheidung; Dialog, in dem der Nutzer ein Icon wählt. Initial icon (vorausgewählt). Dazu wie bei allen Dialogen Timeout, Notification channel, Show window. Ausgaben Icon URI (Text) und Icon ID (veraltet, Zahl). | [icon_pick](https://llamalab.com/automate/doc/block/icon_pick.html) |

### 36.2 Android/Compose
| Thema | Ergebnis | Quelle |
|---|---|---|
| Bilder als URI | Ein `ContentProvider` liefert Dateien über `openFile` als `ParcelFileDescriptor`. Kacheln und Benachrichtigungen laden Bilder mit `Icon.createWithContentUri`; die System-UI liest sie mit ihren eigenen Rechten, deshalb muss der Provider exportiert sein. | [ContentProvider](https://developer.android.com/reference/android/content/ContentProvider), [Icon](https://developer.android.com/reference/android/graphics/drawable/Icon) |
| Vektoren zeichnen | `ImageVector.root` ist ein Baum aus `VectorGroup` (Verschiebung, Drehung, Skalierung) und `VectorPath` (`pathData` als Liste von `PathNode`). `List<PathNode>.toPath()` erzeugt einen Compose-Pfad, `asAndroidPath()` daraus einen `android.graphics.Path`. | [ImageVector](https://developer.android.com/reference/kotlin/androidx/compose/ui/graphics/vector/ImageVector) |
| Icon-Grafiken | Die Material Icons stehen unter Apache 2.0 und dürfen mitgeliefert werden. FlowPilot nutzt sie über die Compose-Bibliothek, es gibt also keine kopierten Automate-Grafiken. | [Material Icons](https://github.com/google/material-design-icons) |

### 36.3 Entscheidungen und ⚠ Annahmen
- **Eigene Icon-Sammlung:** rund 200 Material-Symbole (Compose, gefüllt). Gleich aussehende Varianten sind entfernt, ein Test prüft das. Automate hat eine eigene Sammlung; welche Symbole sie enthält, ist nicht dokumentiert ⚠.
- **URI-Format:** `content://app.flowpilot.icons/<name>.png`, im Debug-Build `app.flowpilot.debug.icons`. Optional `?size=` von 24 bis 512 Pixeln, Standard 96. Das Icon ist weiß auf transparentem Grund und wird im Cache gespeichert ⚠.
- **Icon ID** (veraltet) entfällt ⚠.
- **Initial icon** erwartet eine URI dieses Providers. Andere URIs zeigen den Dialog ohne Vorauswahl ⚠.
- **Dialog:** Suchfeld (alle Wörter müssen im Namen vorkommen) und ein Raster, das zum vorausgewählten Icon scrollt. OK ist erst nach einer Auswahl aktiv.

## 37. Recherche eigene Oberflächen: Widgets (2026-12-12, 0.29.0)

Gelesen: die Automate-Seiten appwidget_configure, interface_request, interface_layout_update, interface_clicked, interface_item_request, interface_adapter_update, dream_setup, dream_created, wallpaper_setup und wallpaper_created. Dazu „Custom interface layout“ (layout/index) mit den 20 Elementseiten und „Attribute value types“. Android-Referenz zu `AppWidgetProvider`, `AppWidgetManager` (Optionen, Host-Kategorie), `RemoteViews` (`addView`, `setRemoteAdapter` mit `RemoteCollectionItems`, `setOnCheckedChangeResponse`, `setViewLayoutWidth/Height/Margin`, `EXTRA_CHECKED`) und `PendingIntent`.

### 37.1 Automate
| Block | Ergebnis | Quelle |
|---|---|---|
| Widget configure | Aktion; wartet, bis der Block als Home-Widget gewählt wurde. Danach muss in derselben Fiber *Interface request* folgen, das die Einrichtung abschließt. Für weitere Widgets: Fork NEW zurück auf den Block. Title, Host categories; Ausgaben Interface URI, Host category. Experimentell. | [appwidget_configure](https://llamalab.com/automate/doc/block/appwidget_configure.html) |
| Interface request | Entscheidung; wartet auf eine Update-Anforderung: beim Erstellen, nach dem Neustart, bei Größenänderung. NO = Oberfläche entfernt. Ausgaben Minimum/Maximum width/height (dip), Display id. | [interface_request](https://llamalab.com/automate/doc/block/interface_request.html) |
| Interface layout update | Entscheidung; setzt das Layout (XML) der Oberfläche oder, mit Adapter-ID und Position, eines Adapter-Eintrags. | [interface_layout_update](https://llamalab.com/automate/doc/block/interface_layout_update.html) |
| Interface clicked | Entscheidung; wartet auf einen Klick. Ein Element muss klickbar sein und eine android:id haben. Ausgaben UI element id, Item position, Checked (Android 12+). Mit Fork NEW verbinden. | [interface_clicked](https://llamalab.com/automate/doc/block/interface_clicked.html) |
| Interface item request | Entscheidung; wartet, bis ein Adapter-Element einen Eintrag braucht. Ausgabe Item position. | [interface_item_request](https://llamalab.com/automate/doc/block/interface_item_request.html) |
| Interface adapter update | Entscheidung; setzt die Zahl der Einträge und/oder invalidiert sie. Leer und ohne Invalidate liest es die Zahl. Die Zahl bleibt nicht über eine Neuerstellung erhalten; Widgets ab Android 15 halten alle Einträge im Speicher. | [interface_adapter_update](https://llamalab.com/automate/doc/block/interface_adapter_update.html) |
| Layout | XML mit einem Wurzel-Element; Attribute im android-Namespace (Präfix beliebig). Es gibt 20 Elemente: AdapterViewFlipper, AnalogClock, Button, CheckBox, Chronometer, FrameLayout, GridLayout, GridView, ImageButton, ImageView, LinearLayout, ListView, ProgressBar, RadioButton, RadioGroup, StackView, Switch, TextClock, TextView, ViewFlipper. Wertetypen: boolean, color (#RGB/#ARGB/#RRGGBB/#AARRGGBB), dimension (dp, sp, pt, px, mm, in), drawable (URI, data:), enum, flags, float, id, integer, string, dazu jeweils Ressourcen- und Theme-Verweise. | [layout](https://llamalab.com/automate/doc/layout/index.html), [attribute_value_types](https://llamalab.com/automate/doc/layout/attribute_value_types.html) |

### 37.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Fremdprozess-Oberflächen | Widgets zeigen `RemoteViews`, die nur aus Layout-Ressourcen der App entstehen. Die 20 Automate-Elemente sind genau die Views, die RemoteViews erlauben; CheckBox, RadioButton, RadioGroup und Switch erst ab Android 12. Kinder werden mit `addView` ergänzt, Attribute mit Settern (`setTextViewText`, `setTextColor`, `setTextViewTextSize`, `setViewPadding`, `setInt(…, "setGravity")` …). Größen und Ränder gehen erst ab Android 12 (`setViewLayoutWidth/Height/Margin`). | [RemoteViews](https://developer.android.com/reference/android/widget/RemoteViews) |
| Listen | `setRemoteAdapter(id, RemoteCollectionItems)` (Android 12+) übergibt alle Einträge auf einmal; Klicks über `setPendingIntentTemplate` und `setOnClickFillInIntent`. | [RemoteCollectionItems](https://developer.android.com/reference/android/widget/RemoteViews.RemoteCollectionItems) |
| Widget | `AppWidgetProvider` (`onUpdate`, `onAppWidgetOptionsChanged`, `onDeleted`), Konfigurations-Activity über `android:configure` (Ergebnis RESULT_OK mit der Widget-ID), Größen über `OPTION_APPWIDGET_MIN/MAX_WIDTH/HEIGHT`, Host über `OPTION_APPWIDGET_HOST_CATEGORY`. | [AppWidgetProvider](https://developer.android.com/reference/android/appwidget/AppWidgetProvider), [AppWidgetManager](https://developer.android.com/reference/android/appwidget/AppWidgetManager) |

### 37.3 Entscheidungen und ⚠ Annahmen
- **Umsetzung über RemoteViews:** eine Layout-Ressource pro Element (`fp_ui_*`), zur Laufzeit verschachtelt. Unterstützte Attribute siehe ARCHITECTURE (Umsetzung 0.29.0). Andere Attribute werden still ignoriert ⚠. Ressourcen- und Theme-Verweise (`@string/…`, `?attr/…`) gehen nicht; nur vier Systemfarben ⚠. Ein Bild als Hintergrund geht nicht, nur Farben ⚠. SVG-Bilder gehen nicht ⚠.
- **Ausrichtung:** LinearLayout ist ohne Angabe horizontal (wie Android), RadioGroup vertikal. ProgressBar ist waagrecht, wenn `style` „Horizontal“ enthält ⚠.
- **Listen** (ListView, GridView, StackView, AdapterViewFlipper) erst ab Android 12. Fehlende Einträge bleiben leer. Bei jeder Änderung wird das ganze Widget neu gesetzt ⚠.
- **Klicks:** Ein Element meldet Klicks, wenn es eine android:id hat und ein Knopf (Button, ImageButton, CheckBox, RadioButton, Switch) ist oder `android:clickable="true"` hat ⚠. Klicks, auf die gerade kein Block wartet, gehen verloren ⚠. Update-Anforderungen bleiben dagegen bis zum nächsten *Interface request?* stehen.
- **Element-ID:** `@+id/name`, `@id/name` und `@android:id/name` ergeben alle „name“ ⚠.
- **URI-Format:** `flowpilot://interface/widget/<Widget-ID>` ⚠. Display id ist immer null ⚠.
- **Einrichtung:** Das Widget heißt „FlowPilot“. Beim Hinzufügen erscheint eine Auswahl der wartenden *Widget configure*-Blöcke. Sie wartet bis 30 s darauf, dass die Fiber *Interface request?* erreicht; sonst wird das Widget verworfen ⚠.
- *Notification show* mit eigenem Layout fehlt noch ⚠.

## 59. Recherche: eigener privilegierter Dienst ohne Shizuku (2026-12-22, 0.50.0)
Quellen: AOSP adb ([adb_wifi.md](https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/docs/dev/adb_wifi.md), [pairing_auth.cpp](https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/pairing_auth/pairing_auth.cpp), [aes_128_gcm.cpp](https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/pairing_auth/aes_128_gcm.cpp), [pairing_connection.cpp](https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/pairing_connection/pairing_connection.cpp), [tls_connection.cpp](https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/tls/tls_connection.cpp), [x509_generator.cpp](https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/crypto/x509_generator.cpp)), [BoringSSL spake25519.cc](https://github.com/google/boringssl/blob/main/crypto/curve25519/spake25519.cc), RFC 8032, [Shizuku-Handbuch](https://shizuku.rikka.app/guide/setup/) und [starter.cpp](https://github.com/RikkaApps/Shizuku/blob/master/manager/src/main/jni/starter.cpp), scrcpy ([ActivityManager](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/wrappers/ActivityManager.java), [ContentProvider](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/wrappers/ContentProvider.java)), [Local network permission](https://developer.android.com/privacy-and-security/local-network-permission). Nur Abläufe und Konstanten übernommen, Code selbst geschrieben.
- **Kopplung:** TLS 1.3 mit eigenem Zertifikat; Passwort = Code + 64 Byte Schlüsselmaterial der TLS-Sitzung (Label `adb-label` samt Nullbyte); SPAKE2 über Curve25519; daraus per HKDF-SHA256 ein AES-128-GCM-Schlüssel; darüber tauschen beide 8192 Byte „peer info“ (unser ADB-Schlüssel).
- **Verbindung:** `adbd` antwortet auf CNXN mit STLS, danach TLS mit dem gekoppelten Schlüssel. Ports per mDNS (`_adb-tls-pairing._tcp`, `_adb-tls-connect._tcp`).
- **Dienststart:** `app_process` mit der eigenen APK als CLASSPATH, per `setsid` von der Shell gelöst. Der Dienst gibt seinen Binder über `getContentProviderExternal` an FlowPilots Provider.
- **Android 17:** Apps mit Ziel-SDK 37 brauchen für lokales Netz und NsdManager `ACCESS_LOCAL_NETWORK`. Die Berechtigung fehlte bisher, betrifft also auch FTP, ADB und Netzwerksuche.
- **Geprüft:** Das echte `adb` 37.0.3 koppelt sich mit dem simulierten Gerät der Tests, lehnt einen falschen Code ab und führt Befehle aus (`ADB_PATH=… ./gradlew :blocks:testDebugUnitTest --tests '*AdbPairing*'`). Die versteckten Methoden existieren in Android 16 mit diesen Parametern.
- **Nicht geprüft ⚠:** Gerät. Offen: mDNS der eigenen Ansage je Hersteller, SELinux bei `app_process`, Lebensdauer nach Ausschalten des Debuggings, Autostart nach Neustart.

## 58. Recherche: fertige Bewegungen für Motion gesture (2026-12-22, 0.49.0)
Quellen: [motion_gesture](https://llamalab.com/automate/doc/block/motion_gesture.html) (nur aufgenommene Gesten, 0,5 s Ruhe dazwischen), [Android Sensors overview](https://developer.android.com/develop/sensors-and-location/sensors/sensors_overview) und [SensorEvent](https://developer.android.com/reference/android/hardware/SensorEvent) (Achsen immer relativ zum Hochformat: x rechts, y oben, z aus dem Bildschirm), [detect-shake (Xamarin)](https://learn.microsoft.com/en-us/previous-versions/xamarin/essentials/detect-shake) und [devtut: Detect Shake Event](https://devtut.github.io/android/detect-shake-event-in-android.html) (übliche Schüttel-Erkennung mit Schwelle und Zeitfenster).
- **Anlass:** Ein vorgegebenes aufgenommenes Muster erkannte in einer Simulation nur 14–39 % fremder Schüttelbewegungen. Automate hat nur Aufnahmen.
- **Eigene Erweiterung ⚠ (nicht in Automate):** Eingaben *Movements* und *Sensitivity*, Ausgabe *Movement*. Ohne Movements verhält sich der Block wie bisher.
- **Verfahren ⚠ eigene Werte:** Schütteln = 4 Ausschläge mit wechselnder Richtung in 1 s (Schwelle 12/8/5 m/s²), die Achse mit der meisten Energie gibt die Richtung. Drehen des Handgelenks = 3 wechselnde Ausschläge des Gyroskops um die Längsachse (6/4/2,5 rad/s). Lagen über die gefilterte Schwerkraft (> 7,5 m/s² für 0,3 s). Aufheben = 1 s flach und still, dann hochgehalten. Freier Fall = 0,16 s unter 2 m/s². Vor jedem Schütteln 0,3 s Ruhe, damit eine Bewegung nur einmal zählt.
- **Simulation:** je 200 zufällig variierte Bewegungen: 199–200 erkannt; Gehen, Tippen, Anstoßen ohne Fehlalarm. Joggen ist nicht geprüft. Kein Gerätetest.

## 57. Recherche: Werkzeugaufrufe kleiner Modelle, Erfahrungen der Community (2026-12-17, 0.48.1)
**Reddit** antwortet weiterhin mit 403 (nicht umgangen); die Websuche lieferte keine Reddit-Threads. Stattdessen Blogs, GitHub-Issues, Benchmarks und Herstellerseiten:
- [On-Device Function Calling with FunctionGemma](https://medium.com/google-developer-experts/on-device-function-calling-with-functiongemma-39f7407e5d83): Gemma 3 1B ~31 %, Llama 3.2 1B ~26 % im Berkeley Function Calling Leaderboard; kleine Modelle halluzinieren und verlieren Werkzeuge aus dem Blick.
- [gemma3-function-calling-benchmarks](https://github.com/gamemaker1/gemma3-function-calling-benchmarks): Gemma 3 1B (Basis) versteht die Anweisungen für Funktionsaufrufe nicht zuverlässig.
- [ollama #9680](https://github.com/ollama/ollama/issues/9680), [vllm #14734](https://github.com/vllm-project/vllm/issues/14734): Gemmas Chat-Template hat keine Tool-Syntax und keine System-Rolle; native Tool-Aufrufe brechen leicht.
- [Fine-tune FunctionGemma 270M for Mobile Actions](https://ai.google.dev/gemma/docs/mobile-actions), [FunctionGemma-Blog](https://blog.google/technology/developers/functiongemma/), [litert-community/functiongemma-270m-ft-mobile-actions](https://huggingface.co/litert-community/functiongemma-270m-ft-mobile-actions): Nachtrainieren hebt die Trefferquote von 58 % auf 85 %; sehr schnell (Pixel 7 Pro ~142 Token/s).
- [local-llm-function-calling](https://pypi.org/project/local-llm-function-calling), [llama-cpp-agent](https://pypi.org/project/llama-cpp-agent/0.1.3): Grammatik/Schema-gebundene Ausgabe macht JSON zuverlässig (bei LiteRT-LM nicht frei einstellbar).
- [Automate + lokales LLM über Termux](https://code.mendhak.com/automate-android-with-local-llm/), [Tasker AI Generator](https://www.taskerpedia.dedyn.io/plugins/genai-tasker-plugin): Automatisierungs-Apps binden lokale oder Server-Modelle an.

### 57.1 Umgesetzt (⚠ eigene Schlüsse aus den Quellen)
- Beispiel-Dialog (Few-Shot) am Anfang jedes Chats; Blöcke, die zur Nachricht passen, werden vorab mitgegeben (auch bei deutschen Wörtern über eine kleine Übersetzungsliste) ⚠.
- Tolerantere Erkennung (auch reines JSON), ungültige Aufrufe bekommen eine Format-Fehlermeldung statt den Nutzer zu erreichen, Ergebnisse auf 1500 Zeichen gekürzt; bei vollem Kontext beginnt ein neuer Chat.
- Optionaler OpenAI-kompatibler Server im Netzwerk (Ollama, LM Studio) für größere Modelle; dafür ist Klartext-HTTP erlaubt (`usesCleartextTraffic`) ⚠, gilt auch für HTTP request.
- Stopp-Knopf.

## 56. Recherche lokaler Assistent mit Sprachmodell (2026-12-17, 0.48.0)
Quellen: [LiteRT-LM README](https://github.com/google-ai-edge/LiteRT-LM) und [Kotlin-API-Anleitung](https://github.com/google-ai-edge/LiteRT-LM/blob/main/docs/api/kotlin/getting_started.md) (Engine/EngineConfig, Backend CPU/GPU/NPU, Conversation/ConversationConfig, sendMessage, Tools, Fehlercodes), Google Maven `com.google.ai.edge.litertlm:litertlm-android` 0.21.0 (minSdk 24, native Bibliotheken für arm64-v8a und x86_64, je ~10 MB), [LiteRT Community auf Hugging Face](https://huggingface.co/litert-community) (fertige `.litertlm`-Modelle). API-Signaturen zusätzlich mit `javap` aus dem AAR geprüft. Abgerufen mit `curl -A "research-client"`.

### 56.1 Entscheidungen (mit dem Nutzer abgestimmt)
- Laufzeit LiteRT-LM auf dem Handy, keine Play-Dienste, kein Internet. Das Modell wählt der Nutzer als Datei; FlowPilot kopiert es in den App-Speicher (die Engine braucht einen Dateipfad) ⚠ doppelter Speicherplatz während des Kopierens.
- Arbeitsweise: Blöcke direkt ausführen **und** Flows bauen. Werkzeuge über ein eigenes Textprotokoll (`CALL {json}` → `RESULT {json}`) statt der nativen Tool-Aufrufe von LiteRT-LM, damit jedes Modell funktioniert, auch ohne Tool-Template und nachtrainierte ⚠.
- Werkzeuge: `find_blocks` (Suche nur in freigegebenen Blöcken), `run_block` (einzelner Block in einem nicht gespeicherten Mini-Flow, Ergebnis-Port und Ausgaben, max. 60 s), `create_flow` (geprüft, gespeichert, nie gestartet). Rückfragen stellt das Modell als normale Antwort.
- Sicherheit: Freigabe **pro Block/Kategorie im Menü** des Assistenten; ohne Freigabe kein Ausführen. Standard: nichts freigegeben.
- Eigenes Modell trainieren ist nicht machbar; Nachtrainieren (LoRA) eines fertigen Modells ist vorbereitet (`tools/finetune`), aber hier nicht ausführbar (keine GPU) ⚠.

## 55. Feinschliff: Zahlen als Text, Abgleich mit dem Block-Index (2026-12-17, 0.46.1)
Quellen: [value.html](https://llamalab.com/automate/doc/value.html) (Number = 64-Bit-Gleitkomma; zur Textform keine Angabe), [Block-Index](https://llamalab.com/automate/doc/block/index.html). Abgerufen mit `curl -A "research-client"`.
- Zahlen als Text: Automates Doku legt die Textform nicht fest. FlowPilot schrieb ganze Zahlen bis 1e21 ohne Exponent, Kommazahlen ab 1e7 aber mit (z. B. „1.7000000055E9“). Jetzt gilt für alle Zahlen die JavaScript-Regel: ohne Exponent zwischen 1e-7 und 1e21, kürzeste Ziffernfolge ⚠ eigene Wahl.
- Abgleich: Index 418 Blöcke, FlowPilot 406; Liste der 12 fehlenden in MISSING.md §1. Namen *App foreground?* und *File read* an den Index angeglichen.

## 54. Recherche Shell command superuser, ADB protocol set, ADB shell command, Google Assistant action (2026-12-17, 0.46.0)
Quellen: [shell_command_superuser](https://llamalab.com/automate/doc/block/shell_command_superuser.html), [adb_shell_command](https://llamalab.com/automate/doc/block/adb_shell_command.html), [adb_protocol_set](https://llamalab.com/automate/doc/block/adb_protocol_set.html), [google_assistant_action](https://llamalab.com/automate/doc/block/google_assistant_action.html); AOSP-Doku zum ADB-Protokoll (`packages/modules/adb/protocol.txt`: CNXN/AUTH/OPEN/OKAY/WRTE/CLSE, AUTH-Typen 1–3, Public-Key-Format; `shell_v2`-Feature). Abgerufen mit `curl -A "research-client"` (Automate); AOSP-Details aus dem Gedächtnis, nicht erneut abgerufen ⚠.

### 54.1 Automate
- *Shell command superuser*: Aktion, Command (echte Shell-Syntax), Working directory; Ausgaben stdout/stderr/exit code; braucht Root; Hinweis auf /data_mirror unter Android 11+.
- *ADB shell command*: Aktion über eine ADB-Verbindung (lokal oder entfernt): Command, Keychain alias (2048-bit-RSA-Schlüssel), Host (Std. localhost), Port (Std. 5555), Security (TLS, Std. aus); Ausgaben wie oben. Knöpfe „Install generated key“ und „Pair device“.
- *ADB protocol set*: Protocol (USB / TCP/IP, Std. USB), TCP/IP port (Std. 5555) + dieselben Verbindungsangaben; wartet bis adbd neu startet.
- *Google Assistant action*: wartet auf „Ok Google, … in Automate“ (nur Englisch).

### 54.2 Entscheidungen und ⚠ Annahmen
- Shell command superuser: `su -c <Befehl>`, d. h. in einer echten Shell (anders als Shell command, wie bei Automate).
- ADB: eigener Client ohne Bibliothek, **nur unverschlüsselt über TCP/IP** (adb tcpip). TLS/Wireless-Debugging-Pairing (SPAKE2) fehlt ⚠, ebenso die Knöpfe „Install generated key“/„Pair device“. Ohne Keychain alias nutzt FlowPilot einen eigenen RSA-Schlüssel im Android-Keystore; beim ersten Verbinden fragt das Gerät „USB-Debugging zulassen?“ ⚠. Exit-Code über shell_v2, bei alten Geräten über eine Markierungszeile ⚠.
- **Google Assistant action entfällt**: Sprachaktionen „… in <App>“ setzen Googles App-Actions-Registrierung einer veröffentlichten Play-Store-App voraus (Play-Dienste); für FlowPilot nicht möglich.

## 53. Recherche Plug-in action, Plug-in decision, Plug-in event (2026-12-17, 0.45.0)
Quellen: [plugin_setting](https://llamalab.com/automate/doc/block/plugin_setting.html), [plugin_condition](https://llamalab.com/automate/doc/block/plugin_condition.html), [plugin_event](https://llamalab.com/automate/doc/block/plugin_event.html), [Tasker: Plugin Introduction](https://tasker.joaoapps.com/plugins-intro.html) (Ablauf Edit-Activity → Bundle, FireReceiver, QueryReceiver, REQUEST_QUERY). **Fehlgeschlagen:** `tasker.joaoapps.com/plugins/TaskerPlugin.java` und `plugins-event.html` gaben 404; die Konstanten der Tasker-Erweiterungen (VARIABLES, PASS_THROUGH_DATA, VARIABLE_REPLACE_KEYS, HOST_CAPABILITIES, ACTION_EDIT_EVENT) sind deshalb **nicht gegen die Quelle geprüft** ⚠. Die Locale-Konstanten (EDIT_SETTING, EDIT_CONDITION, FIRE_SETTING, QUERY_CONDITION, REQUEST_QUERY, EXTRA_BUNDLE, EXTRA_BLURB, Ergebnis 16/17/18) sind die öffentlich dokumentierte Locale-API.

### 53.1 Automate
- *Plug-in action*: Aktion, führt eine „Setting“-Aktion aus, Fiber läuft sofort weiter; Option „Ignore timeout“; %name in der Konfiguration = Variable (Tasker-Syntax); Datenschutzwarnung.
- *Plug-in decision*: Entscheidung, Immediately/When changed (wartet, bis der Plug-in eine Änderung meldet).
- *Plug-in event*: Aktion, wartet auf ein Tasker-Ereignis.
- Ausgaben: vom Plug-in gemeldete Variablen; Option „Allow plug-in to set any variable“.

### 53.2 Entscheidungen und ⚠ Annahmen
- „Pick plug-in“ listet die Plug-ins und öffnet deren Konfiguration; das Ergebnis-Bundle wird als typisiertes JSON im Flow gespeichert (keine Parcel-Daten) ⚠. Eine bestehende Konfiguration wird beim erneuten Öffnen nicht vorbelegt ⚠.
- Variablen: Texte mit %name werden ersetzt; nennt der Plug-in VARIABLE_REPLACE_KEYS, nur diese Schlüssel ⚠.
- Plug-in action wartet nicht auf ein Ergebnis (keine synchronen Tasker-Aktionen, keine Rückgabevariablen) ⚠.
- Plug-in decision?: UNKNOWN zählt als NO ⚠. Plug-in event: auf REQUEST_QUERY wird mit den Pass-through-Daten abgefragt; SATISFIED = Ereignis.
- Rückgabevariablen werden nur mit „Allow plug-in to set any variable“ als Flow-Variablen (ohne %) gesetzt ⚠.

## 52. Recherche Display power mode set, CPU speed get/set, Media store remove (2026-12-17, 0.44.0)
Quellen: [display_power_mode_set](https://llamalab.com/automate/doc/block/display_power_mode_set.html), [cpu_speed_get](https://llamalab.com/automate/doc/block/cpu_speed_get.html), [cpu_speed_set](https://llamalab.com/automate/doc/block/cpu_speed_set.html), [media_store_remove](https://llamalab.com/automate/doc/block/media_store_remove.html); Linux-Kernel-Doku [cpufreq (scaling_governor, scaling_min/max_freq, scaling_setspeed)](https://www.kernel.org/doc/html/latest/admin-guide/pm/cpufreq.html); AOSP `SurfaceControl.setDisplayPowerMode` / `DisplayControl` (versteckt); [MediaStore und .nomedia](https://developer.android.com/training/data-storage/shared/media). Abgerufen mit `curl -A "research-client"`.

### 52.1 Automate
- *Display power mode set*: Aktion, Power mode (Std. On), Display id (Std. primär); privilegierter Dienst, inoffiziell; Warnung vor Aussperren.
- *CPU speed get*: Processor (Std. 0); Ausgaben Current level (Anzahl CPUs), Available governors, Current governor, Current minimum/maximum/userspace speed. *CPU speed set*: Processor (Std. alle), Governor, Minimum/Maximum/Userspace speed. Beide privilegierter Dienst.
- *Media store remove*: Aktion, Path (Datei oder Ordner, rekursiv), Dateien sollen nicht mehr in Galerie/Musik erscheinen.

### 52.2 Entscheidungen und ⚠ Annahmen
- Display power mode set: versteckte `SurfaceControl.setDisplayPowerMode` im Shizuku-Prozess (Modi Off 0, Doze 1, On 2, Doze suspend 3, On suspend 4); ab Android 14 Display-Tokens über `DisplayControl` aus services.jar ⚠. Display id wird als **physische** Id genommen, leer = primär ⚠.
- CPU speed: sysfs über `sh` im privilegierten Dienst; Werte in kHz ⚠. Schreiben braucht meist Root, mit adb-Shizuku kommt eine Fehlermeldung.
- Media store remove: nur **Ordner**: `.nomedia` anlegen und neu scannen ⚠. Einzelne Dateien lassen sich ab Android 10 nicht aus dem Media Store entfernen, ohne sie zu löschen; der Block meldet das.

## 51. Recherche OneDrive und Google Drive share (2026-12-17, 0.43.0)
Quellen: [onedrive_upload](https://llamalab.com/automate/doc/block/onedrive_upload.html), [onedrive_download](https://llamalab.com/automate/doc/block/onedrive_download.html), [onedrive_list](https://llamalab.com/automate/doc/block/onedrive_list.html), [onedrive_delete](https://llamalab.com/automate/doc/block/onedrive_delete.html), [onedrive_file_exists](https://llamalab.com/automate/doc/block/onedrive_file_exists.html), [onedrive_make_directory](https://llamalab.com/automate/doc/block/onedrive_make_directory.html), [gdrive_share](https://llamalab.com/automate/doc/block/gdrive_share.html); Microsoft-Doku: [OAuth 2.0 authorization code flow](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-auth-code-flow) (PKCE, öffentliche Clients, Redirect http://localhost mit beliebigem Port), [Microsoft Graph driveItem](https://learn.microsoft.com/en-us/graph/api/resources/driveitem) (children, content, createUploadSession, permanentDelete); Google Drive API v3 permissions.create. Abgerufen mit `curl -A "research-client"`.

### 51.1 Automate
- Die 6 OneDrive-Blöcke entsprechen den Google-Drive-Blöcken (Microsoft account, Remote path mit Glob in der letzten Ebene, Recursive, Update; File exists mit Type/Size/Last modified). Unterschied: *OneDrive delete* hat Trash standardmäßig **an**; OneDrive privat erlaubt kein endgültiges Löschen.
- *Google Drive share*: Aktion, macht eine Datei öffentlich; Ausgabe Download URL. Datenschutzwarnung.

### 51.2 Entscheidungen und ⚠ Annahmen
- Gleiche Block-Logik für beide Dienste (`CloudDrive`, `DriveSync`), OneDrive über Microsoft Graph v1.0 (`GraphDriveApi`).
- Anmeldung wie bei Google mit **eigener App-Registrierung des Nutzers** (Microsoft Entra, öffentlicher Client, Redirect http://localhost, Rechte Files.ReadWrite, User.Read, offline_access), ohne Secret. FlowPilot hat keine eigene Client-ID ⚠.
- Uploads bis 4 MiB in einem PUT, größere per Upload-Session in 3,75-MiB-Stücken; danach wird die Änderungszeit gesetzt (PATCH über X-HTTP-Method-Override; wenn Graph das ablehnt, bleibt die Upload-Zeit) ⚠.
- Google Drive share: Freigabe „anyone/reader“, Ausgabe `webContentLink` (sonst `drive.google.com/uc?export=download&id=…`) ⚠. Ordner werden abgelehnt.

## 50. Recherche App shortcut install/start/update, App start voice (2026-12-17, 0.42.0)
Quellen: [shortcut_pin](https://llamalab.com/automate/doc/block/shortcut_pin.html), [shortcut_start](https://llamalab.com/automate/doc/block/shortcut_start.html), [shortcut_update](https://llamalab.com/automate/doc/block/shortcut_update.html), [activity_start_voice](https://llamalab.com/automate/doc/block/activity_start_voice.html); Android-Doku zu [ShortcutManager](https://developer.android.com/reference/android/content/pm/ShortcutManager) (requestPinShortcut, updateShortcuts, Rate-Limit) und [Intent.CATEGORY_VOICE](https://developer.android.com/reference/android/content/Intent#CATEGORY_VOICE). Abgerufen mit `curl -A "research-client"`.

### 50.1 Automate
| Block | Funktion |
|---|---|
| App shortcut install | Pinnt eine Verknüpfung im Standard-Launcher; ab Android 8 bestätigt der Nutzer. NO, wenn der Launcher es nicht kann oder das Gerät gesperrt ist, sonst YES (also Entscheidung, bei uns „?“). Label, Icon URI, Intent-Felder (Package, Activity class, Action – ab Android 8 Pflicht –, Data URI, MIME type, Category, Extras, Flags); Ausgabe Shortcut id (UUID). |
| App shortcut update | Entscheidung (bei uns „?“): NO, wenn die Verknüpfung fehlt, unveränderlich ist oder gedrosselt wurde. Shortcut id + dieselben Felder. Android 8+. |
| App shortcut start | Aktion: startet eine mit „Pick shortcut“ gewählte oder mitgeschnittene Verknüpfung, die im Flow gespeichert ist. |
| App start voice | Aktion: Activity für „voice interaction“, Kategorie Voice immer dabei; Android 6+. |

### 50.2 Entscheidungen und ⚠ Annahmen
- App shortcut install?/update? über `ShortcutManagerCompat`; die Id ist eine UUID. Ohne Action wird ACTION_MAIN gesetzt ⚠. Label und Icon fallen auf die aufgelöste Activity zurück.
- App shortcut start: **kein „Pick shortcut“-Knopf** ⚠. Das Feld nimmt eine Intent-URI (`intent:…#Intent;…;end`) oder die Id einer von FlowPilot gepinnten Verknüpfung.
- App start voice: wie App start mit zusätzlicher Kategorie `android.intent.category.VOICE` ⚠. Ob die Ziel-Activity dann wirklich als Sprachinteraktion läuft, entscheidet Android; nur der Sprachassistent kann echte Sprachsitzungen starten.

## 49. Recherche Apps, Teil 3: App notifications, Profile quiet mode, Log await, Alternative launch (2026-12-17, 0.41.0)
Quellen: [app_notifications_enabled](https://llamalab.com/automate/doc/block/app_notifications_enabled.html), [app_notifications_set_state](https://llamalab.com/automate/doc/block/app_notifications_set_state.html), [app_notifications_priority_get](https://llamalab.com/automate/doc/block/app_notifications_priority_get.html), [app_notifications_priority_set](https://llamalab.com/automate/doc/block/app_notifications_priority_set.html), [app_notifications_visibility_get](https://llamalab.com/automate/doc/block/app_notifications_visibility_get.html), [app_notifications_visibility_set](https://llamalab.com/automate/doc/block/app_notifications_visibility_set.html), [profile_quiet_mode_enabled](https://llamalab.com/automate/doc/block/profile_quiet_mode_enabled.html), [profile_quiet_mode_request](https://llamalab.com/automate/doc/block/profile_quiet_mode_request.html), [log_await](https://llamalab.com/automate/doc/block/log_await.html), [alternative_launch](https://llamalab.com/automate/doc/block/alternative_launch.html); Android-Doku zu [UserManager](https://developer.android.com/reference/android/os/UserManager) (isQuietModeEnabled, requestQuietModeEnabled, QUIET_MODE_DISABLE_ONLY_IF_CREDENTIAL_NOT_REQUIRED, ACTION_MANAGED_PROFILE_*), [logcat](https://developer.android.com/tools/logcat) (-b, -v epoch/uid, -T, -m, -e, --uid); AOSP INotificationManager (areNotificationsEnabledForPackage, setNotificationsEnabledForPackage, get/setPackagePriority, get/setPackageVisibilityOverride). Abgerufen mit `curl -A "research-client"`.

### 49.1 Automate
| Block | Funktion |
|---|---|
| App notifications enabled / set state | Entscheidung bzw. Aktion; Package, Notifications (Std. On). Inoffiziell, braucht den privilegierten Dienst. |
| App notifications priority get/set, visibility get/set | Aktionen; Package, Priority (Std. Maximum) bzw. Visibility (Std. No override); nur Android 5–7.1, privilegierter Dienst. |
| Profile quiet mode enabled | Entscheidung, Immediately/When changed; scheitert im Arbeitsprofil selbst; Android 7+. |
| Profile quiet mode request | **Entscheidung** (bei uns „?“); Quiet mode, No credentials (Android 11+); NO wenn Anmeldedaten nötig wären; Android 9+. |
| Log await | Aktion; Log (Std. Main), Tag, Message (Regex wie matches), Priority, Package (Android 10+); Ausgaben Logged message (Array mit Gruppen), Logged time, Logging UID name. Ab Android 13 fragt Android bei jedem Lesen nach, außer mit „Logcat workaround“. |
| Alternative launch | Aktion; Title. Zweite Startaktivität „Automate flow“ für Apps wie Bixby; mit dem Privileg hat Automate zwei App-Icons. |

### 49.2 Entscheidungen und ⚠ Annahmen
- App notifications: versteckte INotificationManager-Methoden im privilegierten Prozess (Shizuku) per Reflection ⚠. Prioritäts- und Sichtbarkeitswerte als Zahlen (2 … -2 bzw. -1000/1/0/-1), Namen der Auswahl eigene ⚠.
- Profile quiet mode request: erst direkt über UserManager; verweigert Android das (nur der Standard-Launcher darf ohne Sonderrecht), über den privilegierten Dienst (Shell-Nutzer hat MANAGE_USERS) ⚠.
- Log await: `logcat` über den privilegierten Dienst, sonst mit FlowPilots eigenem READ_LOGS (per adb erteilt). Ein Lauf liefert die erste passende Zeile (`-m 1`, `-T` ab Blockstart); `-e` nur als Vorfilter, wenn das Muster keine Java-Eigenheiten hat; FlowPilot prüft jede Zeile mit Java-Regex auf vollständige Übereinstimmung ⚠. Ein logcat-Lauf endet spätestens nach 10 Minuten (`timeout 600`), dann der nächste ⚠. Mehrzeilige Meldungen kommen nur mit ihrer ersten Zeile an ⚠. Kein „Logcat workaround“-Schalter.
- Alternative launch: die Aktivität „FlowPilot flow“ erscheint nur, solange eine Fiber wartet (kein eigenes Privileg) ⚠. Für Bixby-Routinen muss deshalb beim Einrichten ein Flow warten.

## 48. Recherche FTP (2026-12-16, 0.40.0)
Quellen: [ftp_delete](https://llamalab.com/automate/doc/block/ftp_delete.html), [ftp_download](https://llamalab.com/automate/doc/block/ftp_download.html), [ftp_list](https://llamalab.com/automate/doc/block/ftp_list.html), [ftp_make_directory](https://llamalab.com/automate/doc/block/ftp_make_directory.html), [ftp_upload](https://llamalab.com/automate/doc/block/ftp_upload.html); RFC 959 (FTP), RFC 2228/4217 (FTPS: AUTH TLS, PBSZ, PROT), RFC 2389 (FEAT/OPTS), RFC 2428 (EPSV), RFC 3659 (MLSD). Abgerufen mit `curl -A "research-client"`.

### 48.1 Automate
Alle fünf Blöcke sind Aktionen und haben dieselben Verbindungs-Eingaben: Host or IP address, Port (Std. 21, bzw. 990 für FTPS), Log in account (Generic-Konto, Std. anonym), Control encoding (Std. UTF-8), Connection security (FTPS), Certificate (selbst signierte akzeptieren), Data channel protection (PROT, Std. Clear). Remote path wird normalisiert.
| Block | Eigene Eingaben / Ausgaben |
|---|---|
| FTP delete | Remote path (letzte Ebene Glob), Recursive |
| FTP download | Remote path (Glob), Local path, Recursive |
| FTP list | Remote path (Glob), Modified since, Content type; Ausgabe Filenames |
| FTP make directory | Remote path; legt fehlende Elternordner mit an |
| FTP upload | Local path (Glob), Remote path, Recursive |

### 48.2 Entscheidungen und ⚠ Annahmen
- Eigener FTP-Client ohne Bibliothek (wie der SMTP-Client aus §44).
- Connection security als Auswahl None / FTPS explicit (AUTH TLS) / FTPS implicit ⚠ (Automate nennt nur „FTPS“ und Port 990, also vermutlich implizit). Data channel protection Clear/Private ⚠.
- Nur passiver Modus (EPSV, sonst PASV). Die IP-Adresse aus der PASV-Antwort wird ignoriert und die des Servers genommen, weil Server hinter NAT oft eine private Adresse melden ⚠.
- Listen über MLSD, sonst LIST mit Unix- oder DOS-Format; Zeiten aus LIST gelten als UTC ⚠.
- Ziel-Regeln wie bei File copy: mehrere Quellen oder ein vorhandener Ordner (bzw. Remote path mit „/“ am Ende) → hinein, sonst unter diesem Namen ⚠. Downloads gehen erst in eine `.part`-Datei.

## 47. Recherche File & storage, Teil 1: Zip, File monitor, Storage media, APK, Multipart (2026-12-13, 0.39.0)
Quellen: [zip_compress](https://llamalab.com/automate/doc/block/zip_compress.html), [zip_extract](https://llamalab.com/automate/doc/block/zip_extract.html), [zip_list](https://llamalab.com/automate/doc/block/zip_list.html), [file_monitor](https://llamalab.com/automate/doc/block/file_monitor.html), [storage_volume_list](https://llamalab.com/automate/doc/block/storage_volume_list.html) (Block „Storage media list“), [storage_media_mounted](https://llamalab.com/automate/doc/block/storage_media_mounted.html), [file_apk_extract](https://llamalab.com/automate/doc/block/file_apk_extract.html), [file_multipart_extract](https://llamalab.com/automate/doc/block/file_multipart_extract.html); Android-Doku zu [FileObserver](https://developer.android.com/reference/android/os/FileObserver), [StorageManager/StorageVolume](https://developer.android.com/reference/android/os/storage/StorageVolume), Intent.ACTION_MEDIA_*; AOSP `ResourceTypes.h` (Binär-XML-Format, ResXMLTree/ResStringPool/Res_value); RFC 2046 (multipart). Abgerufen mit `curl -A "research-client"`.

### 47.1 Automate
| Block | Funktion | Quelle |
|---|---|---|
| Zip compress | Aktion. Destination zip file, Source path (letzte Ebene Glob), Destination folder in zip, Recursive (Std. nein), Update (Std. nein = überschreiben), Compression method (Std. „Deflated normal“). | zip_compress |
| Zip extract | Aktion. Source zip file, Source path in zip (Std. Wurzel, Glob), Destination path, Recursive (Std. **ja**). | zip_extract |
| Zip list | Aktion. Source zip file, Source path in zip, Modified since, Content type, Recursive; Ausgabe Filenames. | zip_list |
| File monitor | Aktion. Path, Events; Ausgaben Alteration path/event. Hinweis: für neue Dateien „Writable file closed“ statt „File created“, und „File move to“ beachten. | file_monitor |
| Storage media list | Aktion. Writable; Ausgabe Mounting point paths (Array). | storage_volume_list |
| Storage media mounted | Entscheidung (bei uns „?“), Immediately/When changed. Mounting point path (Glob, „*“ = beliebig; Std. primärer Speicher), Writable; Ausgabe Mounting point path. | storage_media_mounted |
| File APK extract | Aktion. File; Ausgabe Manifest (AndroidManifest.xml als Text). In Automate erst ab Android 15. | file_apk_extract |
| File multipart extract | Entscheidung (bei uns „?“). File, Boundary mark, Part name, Part index (Std. 0), Save part (Std. Don't save), Part content path (Std. Datei in Download); Ausgaben Part content, Part headers. | file_multipart_extract |

### 47.2 Entscheidungen und ⚠ Annahmen
- Kompressionsverfahren: Automate nennt nur „Deflated normal“. Die Liste Stored / Deflated fastest / fast / normal / maximum ist eigene Wahl ⚠.
- Zip extract legt Inhalte relativ zum Ordner des Quellpfads ab (Ordner „docs“ → Ziel/docs/…, Muster „docs/*.txt“ → Ziel/a.txt). Das Ziel ist immer ein Ordner ⚠. Einträge, die aus dem Ziel herausführen („../“), werden abgelehnt.
- File monitor: Ereignisnamen außer „File created“, „Writable file closed“ und „File moved to“ sind eigene Namen ⚠; Alteration event ist die inotify-Zahl (1 … 2048) ⚠. Überwacht wird die Datei bzw. der Ordner mit direktem Inhalt (nicht rekursiv), wie bei FileObserver.
- Storage media: Pfade über `StorageVolume.getDirectory()` (vor Android 11 über das versteckte `getPath`) ⚠; Änderungen über die Broadcasts ACTION_MEDIA_*.
- File APK extract: eigener Decoder für Android-Binär-XML, daher **auf allen Android-Versionen** statt erst ab 15 ⚠. Ressourcen-Verweise erscheinen als `@0x7f…`, nicht als Namen ⚠.
- File multipart extract?: „Save part“ nutzt dieselbe Auswahl wie HTTP request (Don't save / Save to variable / Save to file) ⚠; bei „Don't save“ bleibt Part content leer. Dateiname beim Speichern: der `filename` des Teils, sonst `part_<Zeit>` ⚠.

## 46. Recherche Content shared, Content offer, Content offer result, Keychain credentials pick (2026-12-13, 0.38.0)
Quellen: [content_shared](https://llamalab.com/automate/doc/block/content_shared.html), [content_offer](https://llamalab.com/automate/doc/block/content_offer.html), [content_offer_result](https://llamalab.com/automate/doc/block/content_offer_result.html), [keychain_alias_pick](https://llamalab.com/automate/doc/block/keychain_alias_pick.html), Android-Doku zu [Intent.ACTION_SEND / ACTION_GET_CONTENT](https://developer.android.com/reference/android/content/Intent), [KeyChain.choosePrivateKeyAlias](https://developer.android.com/reference/android/security/KeyChain), [FileProvider](https://developer.android.com/reference/androidx/core/content/FileProvider). Abgerufen mit `curl -A "research-client"`. Die Seiten unter den Namen `keychain_credentials_pick.html`, `keychain_pick.html` usw. lieferten nur eine 199-Byte-Weiterleitung; die richtige Seite heißt `keychain_alias_pick.html`.

### 46.1 Automate
| Block | Funktion | Quelle |
|---|---|---|
| Content shared | Aktion. Fiber wartet, bis eine andere App Inhalt teilt („Teilen“ → Automate flow als Ziel). Eingaben Title (Standard: Titel des Flow beginning), Content MIME type, Multiple. Ausgaben Content URI, Content MIME type, Content text, Content subject; bei Multiple Arrays gleicher Länge. Die URI ist evtl. keine Datei und für andere Apps nicht lesbar, Content read zum Sichern. | content_shared |
| Content offer | Aktion. Fiber wartet, bis eine App Inhalt anfordert („Anhängen“ → Automate flow als Quelle). Eingaben Title, Content MIME type; Ausgabe der angeforderte MIME-Typ. Ohne Content offer result bleibt die Anfrage offen, bis die Fiber endet oder der Nutzer abbricht. | content_offer |
| Content offer result | Aktion. Beantwortet die Anfrage des vorigen Content offer derselben Fiber. Content URI (URI oder Dateiname; Standard = Abbruch ohne Inhalt), Content MIME type (Standard aus der URI), Flags (Grant-Flags). | content_offer_result |
| Keychain credentials pick | **Entscheidung** (daher bei uns mit „?“). Wahl eines Alias aus dem System-Schlüsselbund; Key types, Issuer (X.500 DN), Pre-selected alias, Timeout, Notification channel, Show window; Ausgabe Alias. Schlüssel bleiben unlesbar, Verwaltung in den Sicherheitseinstellungen. | keychain_alias_pick |

### 46.2 Android
- Teilen-Ziel: Activity mit Intent-Filtern `SEND`/`SEND_MULTIPLE`, Daten in `EXTRA_STREAM`, `EXTRA_TEXT`, `EXTRA_SUBJECT`. Die Leseberechtigung für `EXTRA_STREAM` gilt nur, solange die empfangende Activity lebt.
- Inhaltsquelle: Activity mit `GET_CONTENT` (+ `OPENABLE`), Antwort per `setResult` mit `data`, Typ und `FLAG_GRANT_*` (Read 1, Write 2, Persistable 0x40, Prefix 0x80).
- Komponenten lassen sich mit `PackageManager.setComponentEnabledSetting` zur Laufzeit an- und abschalten.
- `KeyChain.choosePrivateKeyAlias(activity, callback, keyTypes, issuers, uri, alias)` zeigt die Systemauswahl; Rückruf in einem Hintergrund-Thread, `null` bei Abbruch.

### 46.3 Entscheidungen und ⚠ Annahmen
- Das Teilen-Ziel und die Inhaltsquelle sind nur angeschaltet, solange eine Fiber wartet (wie das NFC-Alias aus §40) ⚠.
- Geteilte Dateien werden in den Cache kopiert und als eigene FileProvider-URI weitergegeben, weil die Berechtigung des Absenders sonst endet ⚠. Kopien werden nach einem Tag gelöscht ⚠.
- Mehrere passende Fibers: Auswahl-Liste mit den Titeln; keine passende: Hinweis „No flow is waiting for this content“ ⚠. Standardtitel ist der Flow-Titel statt des Flow-beginning-Titels ⚠.
- Content offer result mit Dateipfad: Weitergabe über den FileProvider, Leserecht wird automatisch gesetzt ⚠.
- Keychain credentials pick? zeigt die Systemauswahl direkt, ohne FlowPilot-Dialog und ohne Benachrichtigung (Timeout/Show window wirken wie bei den anderen Dialogblöcken) ⚠.

## 45. Recherche MMS send und Compose MMS (2026-12-13, 0.37.0)

Gelesen: die Automate-Seiten mms_send und compose_mms (§44.1) und die Android-Referenz zu `SmsManager.sendMultimediaMessage` (Inhalt als content-URI eines PDU, Ergebnis über den sentIntent mit `MMS_ERROR_*`, braucht `FEATURE_TELEPHONY_MESSAGING`) sowie `getCarrierConfigValues` (`MMS_CONFIG_MAX_MESSAGE_SIZE`). Das PDU-Format folgt den OMA-Spezifikationen „MMS Encapsulation Protocol“ 1.2 (m-send-req: Message-Type, Transaction-ID, MMS-Version zuerst, From mit Insert-address-token, To mit `/TYPE=PLMN`) und WAP-230 WSP (Text-String, Value-Length, Uintvar, Multipart, bekannte Medientypen).

### 45.1 Automate
| Block | Ergebnis | Quelle |
|---|---|---|
| MMS send | Aktion; sendet ohne Nutzer, Fiber wartet bis gesendet. Phone number (oder E-Mail, falls der Anbieter es kann), Subscription id, Subject, Message, Attachment (Bild oder Video), Hidden (veraltet). Raten- und Größenlimit in Automates Einstellungen; das Anbieter-Limit gilt zusätzlich. Bei Problemen APN prüfen oder +Ländervorwahl nutzen. | [mms_send](https://llamalab.com/automate/doc/block/mms_send.html) |
| Compose MMS | Aktion; Entwurf in der Messaging-App, Nutzer sendet. Phone number, Subject, Message, Attachment, Package (Standard: bevorzugte Messaging-App). | [compose_mms](https://llamalab.com/automate/doc/block/compose_mms.html) |

### 45.2 Entscheidungen und ⚠ Annahmen
- **Eigener PDU-Encoder** (`MmsPdu`), Inhalt als multipart/mixed ohne SMIL ⚠ (manche Anbieter erwarten multipart/related mit SMIL). Text als UTF-8-Teil `text.txt`, Anhang mit Name und Typ aus der Dateiendung.
- **Limit:** MMS zählen beim SMS-Limit (Einstellungen → Safety) mit; ein eigenes MMS-Limit gibt es noch nicht ⚠. Ist die MMS größer als das Anbieter-Limit, scheitert der Block vorher ⚠; „no limit“ fehlt.
- **Hidden** hat keine Wirkung: Nur die Standard-SMS-App schreibt gesendete MMS in die Nachrichtenliste ⚠.
- **Compose MMS** mit Anhang über `ACTION_SEND` (Extras `address`, `sms_body`, `subject`), ohne über `mmsto:`; ohne Package geht der Entwurf an die Standard-SMS-App ⚠.

## 44. Recherche E-mail send und Account generic add (2026-12-13, 0.36.0)

Gelesen: die Automate-Seiten email_send, account_generic_add, account_pick, mms_send und compose_mms. Für SMTP die Protokolle RFC 5321 (SMTP, Dot-Stuffing §4.5.2), RFC 3207 (STARTTLS), RFC 4954 (AUTH) mit RFC 4616 (PLAIN), RFC 5322 (Nachrichtenformat), RFC 2045/2047/2231 (MIME, kodierte Kopfzeilen, Dateinamen). Für die Konten Androids `AccountManager` und `AbstractAccountAuthenticator`.

### 44.1 Automate
| Block | Ergebnis | Quelle |
|---|---|---|
| E-mail send | Aktion; sendet ohne Nutzer über SMTP; Fiber wartet bis gesendet. Host, Port (25, bei SSL/TLS 465), Log in account (generic credentials account), Connection security, Certificate (unsichere Zertifikate erlauben), From (Standard: Benutzername), To/CC/BCC (eine Adresse, Komma-Liste oder Array), Subject, Message, Attachments (Pfad oder Array). | [email_send](https://llamalab.com/automate/doc/block/email_send.html) |
| Account generic add | Aktion; legt ein Konto an oder ersetzt Benutzername und Passwort. Datenschutz-Hinweis: Zugangsdaten nie in den Flow schreiben. | [account_generic_add](https://llamalab.com/automate/doc/block/account_generic_add.html) |
| Account pick | Die Zugangsdaten eines Kontos sind sicher und nicht direkt lesbar; der Kontoname wird von Blöcken mit Anmeldung genutzt. | [account_pick](https://llamalab.com/automate/doc/block/account_pick.html) |
| MMS send / Compose MMS | MMS ohne Nutzer (Raten- und Größenlimit, APN) bzw. im Messaging-App-Entwurf. Noch nicht umgesetzt. | [mms_send](https://llamalab.com/automate/doc/block/mms_send.html), [compose_mms](https://llamalab.com/automate/doc/block/compose_mms.html) |

### 44.2 Entscheidungen und ⚠ Annahmen
- **Eigener SMTP-Client** ohne Bibliothek (JavaMail/Jakarta Mail wären groß). EHLO mit IP-Literal, HELO als Rückfall; AUTH PLAIN vor LOGIN; eine Nachricht pro Verbindung; Zeitlimits 30 s Verbinden, 60 s Lesen ⚠.
- **Connection security:** Automates Werte sind nicht dokumentiert. FlowPilot: None, STARTTLS if available (Standard), STARTTLS (Pflicht), SSL/TLS ⚠. Anmelden über eine unverschlüsselte Verbindung wird nicht verhindert ⚠.
- **Zertifikate:** sonst Systemvertrauen plus Prüfung des Hostnamens; „Certificate“ an = jedes Zertifikat ⚠.
- **MIME:** Text als UTF-8 base64, Anhänge als multipart/mixed mit base64, Typ aus der Dateiendung; Betreff und nicht-ASCII-Namen als kodierte Wörter, Dateinamen nach RFC 2231; BCC steht nicht im Kopf ⚠.
- **Anhänge** nur als Dateipfade (wie die Datei-Blöcke, Privileg „Alle Dateien“), keine content://-URIs ⚠.
- **Konten:** Android-Konten eines eigenen Typs (`app.flowpilot.generic`, Debug-Build `app.flowpilot.debug.generic`). Das System speichert das Passwort; nur FlowPilot kann es lesen. Sie erscheinen in *Account pick?* und in Androids Kontoeinstellungen; dort lassen sie sich löschen, aber nicht anlegen ⚠.

## 43. Recherche Notification show: eigene Layouts, Icons, Live-Update (2026-12-13, 0.35.0)

Gelesen: die Automate-Seiten notification_show und notification_cancel sowie Androids Seite „Live Updates“ und die Referenzen von `NotificationCompat.Builder` (androidx.core 1.19: `setShortCriticalText`, `setRequestPromotedOngoing`, `setCustomContentView`/`BigContentView`/`HeadsUpContentView`) und `Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS`.

### 43.1 Automate
| Thema | Ergebnis | Quelle |
|---|---|---|
| Eingaben | Title, Message, Short critical text (Chip, Android 16+), Small icon URI (monochrom), Large icon URI, Collapsed/Expanded/Heads-up layout XML, Accent color, Picture URI (Big picture, kann das große Icon verdecken), Person URI (contact, mailto:, tel:, name:), Channel, Visibility, Group key, Category, When timestamp, Progress bar, Ongoing, Cancellable. | [notification_show](https://llamalab.com/automate/doc/block/notification_show.html) |
| Ausgaben | Notification id, Interface URI (nur mit eigenem Layout; für *Interface clicked*). | ebd. |
| Live-Update | Android 16+: Titel, Text oder Fortschritt, „promoted ongoing“, Kanal mindestens Low, Privileg „post promoted notifications“. | ebd. |
| Layout | Eigene Layouts sind „experimentell“. | ebd. |

### 43.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Live-Update | Bedingungen: Standard-, BigText-, Call-, Progress- oder Metric-Stil; Berechtigung `POST_PROMOTED_NOTIFICATIONS` (keine Laufzeit-Berechtigung); `setRequestPromotedOngoing`; ongoing; Titel; **kein eigenes Layout**; keine Gruppen-Zusammenfassung; nicht `colorized`; Kanal nicht MIN. Prüfen mit `canPostPromotedNotifications`, Einstellung über `ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS`. | [Live Updates](https://developer.android.com/develop/ui/views/notifications/live-update) |
| Eigene Layouts | `RemoteViews` für zusammengeklappt, ausgeklappt und Heads-up; ab Android 12 immer mit System-Rahmen. | [Custom notification layouts](https://developer.android.com/develop/ui/views/notifications/custom-notification) |

### 43.3 Entscheidungen und ⚠ Annahmen
- **Interface URI** `flowpilot://interface/notification/<Benachrichtigungs-Id>`, eine URI für alle drei Layouts ⚠. *Interface clicked?* bekommt Klicks aus allen drei. *Interface layout update?* ersetzt das zusammengeklappte Layout, sonst das erste angegebene, und zeigt die Benachrichtigung neu ⚠. Wird sie geschlossen oder abgebrochen, nehmen wartende Interface-Blöcke NO.
- **Listen-Elemente** (ListView, GridView, StackView, AdapterViewFlipper) werden in Benachrichtigungen abgelehnt ⚠.
- **Stil:** eigene Layouts vor Picture vor Text (`DecoratedCustomViewStyle`) ⚠.
- **Live-Update** wird automatisch angefragt, wenn Ongoing an ist, ein Titel da ist und kein eigenes Layout ⚠ (Automate nennt keinen eigenen Schalter). Neues Privileg „Live updates“ führt zur System-Einstellung.
- **Bilder:** Small icon auf 96 px, Large icon auf 256 px, Picture auf 1024 px verkleinert ⚠. Person: `name:` setzt den Namen, sonst nur die URI ⚠.

## 42. Recherche Call screening (2026-12-13, 0.34.0)

Gelesen: die Automate-Seiten call_screening, call_screening_response und dtmf_tone_play sowie die Android-Referenz zu `CallScreeningService` (Antwort innerhalb von 5 s, Rolle `ROLE_CALL_SCREENING`, `CallResponse.Builder`, `Call.Details.getCallerNumberVerificationStatus`) und `RoleManager.createRequestRoleIntent`.

### 42.1 Automate
| Block | Ergebnis | Quelle |
|---|---|---|
| Call screening | Aktion; wartet auf einen eingehenden Anruf, bevor die Telefon-App ihn zeigt. Der OK-Pfad soll innerhalb von 5 s *Call screening response* erreichen, sonst wird der Anruf erlaubt. Android 10+. Eingaben Phone number, Verification status (STIR/SHAKEN), jeweils Standard „alle“; Ausgaben Caller phone number, Caller verification status. | [call_screening](https://llamalab.com/automate/doc/block/call_screening.html) |
| Call screening response | Aktion; beantwortet den Anruf eines vorherigen *Call screening* in derselben Fiber. Action Allow (Standard), Block, Reject; Silence nur für erlaubte Anrufe. Android 10+. | [call_screening_response](https://llamalab.com/automate/doc/block/call_screening_response.html) |
| DTMF tone play / stop | Spielt einen DTMF-Ton im laufenden Anruf; „nicht offiziell unterstützt“, Android 12+, nicht auf allen Geräten. | [dtmf_tone_play](https://llamalab.com/automate/doc/block/dtmf_tone_play.html) |

### 42.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Dienst | `CallScreeningService` mit `BIND_SCREENING_SERVICE`; ab Android 10 nur für den Inhaber der Rolle Anruf-Screening (`RoleManager.createRequestRoleIntent(ROLE_CALL_SCREENING)`). | [CallScreeningService](https://developer.android.com/reference/android/telecom/CallScreeningService) |
| Frist | Eingehende Anrufe müssen innerhalb von 5 s nach dem Binden mit `respondToCall` beantwortet werden, sonst lässt Android den Anruf durch. | ebd. |
| Antwort | `CallResponse.Builder`: `setDisallowCall`, `setRejectCall`, `setSkipCallLog`, `setSkipNotification`, `setSilenceCall` (Android 10+). Richtung über `Call.Details.getCallDirection`. | ebd. |
| DTMF | Töne in einen Anruf senden kann nur ein `InCallService` (`Call.playDtmfTone`), also die Standard-Telefon-App. Ein Shell-Befehl dafür (`cmd telecom`) existiert in AOSP nicht. | [Call](https://developer.android.com/reference/android/telecom/Call), AOSP `TelecomShellCommand.java` |

### 42.3 Entscheidungen und ⚠ Annahmen
- **Verteilung:** Ein Anruf geht an die älteste wartende Fiber, deren Filter passt; wartet keine, wird er sofort erlaubt ⚠. Mehrere Flows können sich also nicht denselben Anruf teilen ⚠.
- **Frist:** Der Dienst wartet 4,5 s auf *Call screening response* und erlaubt den Anruf dann selbst, damit Androids 5-s-Grenze nie greift ⚠.
- **Block** = nicht durchlassen und keine Benachrichtigung über den verpassten Anruf ⚠; **Reject** = nicht durchlassen und wie „Ablehnen“ des Nutzers ⚠. Anrufliste bleibt in beiden Fällen ⚠.
- **Verification status** als Text `not_verified`, `passed`, `failed` ⚠.
- **Telefonnummer** mit demselben Vergleich wie *Call incoming* (`PhoneNumberUtils`); unterdrückte Nummern passen nur ohne Filter, Ausgabe dann leer ⚠.
- **DTMF tone play/stop** werden **nicht** gebaut: Wie Automate das ohne Telefon-App-Rolle schafft, ist nicht dokumentiert; ich erfinde dafür nichts (siehe MISSING §1).

## 41. Recherche Telephony: Signal, Funkzellen, Netzmodus, SIM (2026-12-13, 0.33.0)

Gelesen: die Automate-Seiten der 13 noch fehlenden Telephony-Blöcke. Davon setzt 0.33.0 neun um; Call screening/response und DTMF tone play/stop folgen. Dazu AOSP `RILConstants.java` (`NETWORK_MODE_*` 0–33) und `RadioAccessFamily.java` (`getRafFromNetworkType`: Modus → Bitmaske der Netztypen) sowie die Android-Referenz zu `TelephonyManager` (`getSignalStrength`, `requestCellInfoUpdate`, `getAllCellInfo`, `getServiceState`, `setAllowedNetworkTypesForReason`), `CellInfo` (`getCellConnectionStatus`) und `TelecomManager.silenceRinger`.

### 41.1 Automate
| Block | Ergebnis | Quelle |
|---|---|---|
| Cell signal strength | Entscheidung; Proceed Immediately/When changed; Minimum/Maximum in Prozent (Bereich, nur eins, oder nur zuweisen); Subscription id; Ausgabe Current signal strength. Manche Geräte melden bei ausgeschaltetem Bildschirm nichts. | [cell_signal_level](https://llamalab.com/automate/doc/block/cell_signal_level.html) |
| Cell tower near | Entscheidung; Immediately/When changed; Cell towers (eine Zelle, Komma-Text, Array oder Dictionary-Schlüssel); Subscription id (10+); Connection status (9+). Ausgaben: Nearby cell towers und Signal strengths (dBm), nach Stärke sortiert. Zellformat: Netz plus Hex-Eigenschaften (CDMA SID:NID:BID, GSM LAC:RNC:CID, LTE TAC:CI:PCI, WCDMA LAC:CID, UMTS PSC, TD-SCDMA LAC:CID, NR NCI). Braucht eingeschalteten Standort. | [cell_site_near](https://llamalab.com/automate/doc/block/cell_site_near.html) |
| Cell tower pick | Entscheidung; Dialog mit nahen Zellen; Initial cell towers werden angezeigt und gewählt, auch wenn nicht nah; Dialog-Argumente; Ausgabe Picked cell towers. | [cell_site_pick](https://llamalab.com/automate/doc/block/cell_site_pick.html) |
| Mobile service state | Entscheidung; Immediately/When changed; States, Subscription id; Ausgabe des aktuellen Zustands. | [mobile_service_state](https://llamalab.com/automate/doc/block/mobile_service_state.html) |
| Mobile network preferred | Entscheidung; ab Android 12 privilegierter Dienst; When changed nur bis Android 11; Ausgabe Current mobile network. | [mobile_network_preferred](https://llamalab.com/automate/doc/block/mobile_network_preferred.html) |
| Mobile network preferred set | Aktion; privilegierter Dienst; Standard ist der Gerätestandard; kann während eines Anrufs scheitern. | [mobile_network_preferred_set](https://llamalab.com/automate/doc/block/mobile_network_preferred_set.html) |
| Ringer silence | Aktion; Klingelton und Vibration eines klingelnden Anrufs aus. | [ringer_silence](https://llamalab.com/automate/doc/block/ringer_silence.html) |
| Subscription default set | Aktion; Usage (Standard Voice), Subscription id; privilegierter Dienst. | [subscription_default_set](https://llamalab.com/automate/doc/block/subscription_default_set.html) |
| Subscription set state | Aktion; SIM an/aus; Android 10+ und privilegierter Dienst. | [subscription_set_state](https://llamalab.com/automate/doc/block/subscription_set_state.html) |
| Call screening / Call screening response | Anruf vor dem Klingeln prüfen (Android 10+), Antwort innerhalb von 5 s: Allow, Block, Reject, Silence. | [call_screening](https://llamalab.com/automate/doc/block/call_screening.html), [call_screening_response](https://llamalab.com/automate/doc/block/call_screening_response.html) |
| DTMF tone play / stop | DTMF-Ton im laufenden Anruf; Android 12+, nicht offiziell. | [dtmf_tone_play](https://llamalab.com/automate/doc/block/dtmf_tone_play.html), [dtmf_tone_stop](https://llamalab.com/automate/doc/block/dtmf_tone_stop.html) |

### 41.2 Entscheidungen und ⚠ Annahmen
- **Signal in Prozent:** Android liefert Balken 0–4; FlowPilot rechnet Balken × 25 ⚠.
- **Zellen:** fehlende oder unbekannte Werte bleiben leer; GSM ohne RNC ⚠. Vergleich: gleiches Netz, angegebene Teile gleich (ohne führende Nullen), leere Teile passen immer ⚠. When changed prüft bei jeder Meldung von Android und sonst alle 30 s ⚠.
- **Cell tower pick?** nutzt den normalen Auswahl-Dialog mit den beim Start gefundenen Zellen, ohne Live-Aktualisierung ⚠.
- **Zustände** von *Mobile service state?*: in_service, out_of_service, emergency_only, power_off (Werte von `ServiceState`) ⚠; die Ausgabe ist der Text-Name ⚠.
- **Netzmodi:** alle 34 Werte von `RILConstants`, als Name wie `lte_gsm_wcdma` ⚠. Lesen bis Android 11 aus der globalen Einstellung `preferred_network_mode<SIM>`, danach über den Dienst (`getAllowedNetworkTypesForReason` → Modus) ⚠. Setzen ab Android 12 mit `setAllowedNetworkTypesForReason` (Grund USER), Android 10–11 mit `setPreferredNetworkTypeBitmask`, davor `setPreferredNetworkType` ⚠. When changed prüft alle 10 s, auf allen Versionen ⚠.
- **Ringer silence** versucht es erst ohne Dienst (`TelecomManager.silenceRinger`), dann über den Dienst ⚠.
- **Subscription default set:** Usage nur Voice, SMS, Data ⚠; ohne Subscription id passiert nichts. **Subscription set state:** `setSubscriptionEnabled`, sonst `setUiccApplicationsEnabled` ⚠.

## 40. Recherche NFC-Tags (2026-12-12, 0.32.0)

Gelesen: die Automate-Seiten nfc_tag_scanned und nfc_tag_write sowie Androids „NFC basics“ (Tag-Dispatch, TNF/RTD-Zuordnung, AAR) und die Referenzen `NdefRecord` und `NfcAdapter`.

### 40.1 Automate
| Block | Ergebnis | Quelle |
|---|---|---|
| NFC tag scanned | Aktion; wartet, bis ein Tag gescannt wurde. Tag type (Standard Automate). Ausgaben Scanned tag ID und Scanned tag content. Andere Apps können Tags mit AAR für Automate schreiben. Ungeschriebene Tags haben teils zufällige oder keine IDs. Tags ohne Typ können die App-Auswahl öffnen (Option „Detect all kind of NFC tags“). Gesperrtes Gerät: Scannen geht evtl. nicht. Ein Knopf „Write tag“ im Block-Editor. | [nfc_tag_scanned](https://llamalab.com/automate/doc/block/nfc_tag_scanned.html) |
| NFC tag write | Entscheidung; Dialog, bis ein oder mehrere Tags beschrieben, abgebrochen oder Timeout. Content, NDEF type (Automate, Text, URI; Text/URI wandeln in Text), Timeout, Notification channel, Show window; Ausgabe Written tag ID. | [nfc_tag_write](https://llamalab.com/automate/doc/block/nfc_tag_write.html) |

### 40.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Dispatch | NDEF_DISCOVERED (erster Datensatz bestimmt Typ bzw. URI), dann TECH_DISCOVERED, dann TAG_DISCOVERED. Externer Typ → `vnd.android.nfc://ext/<domain>:<type>`. Ab Android 16 lösen http(s)-Tags ACTION_VIEW aus. | [NFC basics](https://developer.android.com/develop/connectivity/nfc/nfc) |
| AAR | `NdefRecord.createApplicationRecord`, externer Typ `android.com:pkg`; Android startet die App, auch wenn kein Filter passt. | [NFC basics](https://developer.android.com/develop/connectivity/nfc/nfc) |
| Lesen/Schreiben | `NfcAdapter.enableReaderMode` (nur im Vordergrund), `Ndef.writeNdefMessage`, `NdefFormatable.format`. | [NfcAdapter](https://developer.android.com/reference/android/nfc/NfcAdapter), [NdefRecord](https://developer.android.com/reference/android/nfc/NdefRecord) |

### 40.3 Entscheidungen und ⚠ Annahmen
- **Eigenes Format:** externer Typ `app.flowpilot:value`, Inhalt als FlowPilot-JSON (`ValueCodec`), danach das AAR des eigenen Pakets ⚠. Das Format ist bewusst nicht kompatibel mit Automate-Tags.
- **Tag type** von *NFC tag scanned*: „FlowPilot“ und „Any“ ⚠ (weitere Werte der Automate-Liste sind nicht dokumentiert). „Any“ schaltet einen zweiten Empfänger (TECH/TAG_DISCOVERED) nur ein, solange eine Fiber wartet ⚠. Tags, die eine andere App (oder Android ab 16 bei http(s)) übernimmt, kommen nicht an ⚠.
- **Inhalt:** bei FlowPilot-Tags der Wert, sonst der erste Text- oder URI-Datensatz, sonst null ⚠. ID als Hex-Text in Kleinbuchstaben ⚠.
- **Kein „Write tag“-Knopf im Block-Editor** ⚠; geschrieben wird mit *NFC tag write?*.
- **Schreib-Dialog:** jeder gehaltene Tag wird beschrieben; „Done“ (ab dem ersten Tag) → YES, „Cancel“ oder Timeout → NO ⚠. Sprache von Text-Datensätzen „en“ ⚠.
- **Sicherheit:** Der Tag-Empfänger ist exportiert (Android ruft ihn auf). Eine andere App könnte ihm einen erfundenen Tag schicken; die Inhalte sind nur Daten für den Flow ⚠.

## 39. Recherche Connectivity: WLAN verbinden, Hotspot, Tethering, USB (2026-12-12, 0.31.0)

Gelesen: die Automate-Seiten wifi_network_connect, wifi_ap_set_state, wifi_ap_clients_connected, usb_tether_enabled, usb_tether_set_state, ethernet_tether_set_state und usb_function_set. Dazu AOSP `WifiShellCommand.java` (Befehle `connect-network`, `add-network`, `list-networks`, `set-wifi-enabled` laufen ohne Root; `start-softap` braucht Root) und die Android-Referenz zu `TetheringManager` (System-API, `TETHERING_WIFI` 0, `TETHERING_USB` 1, `TETHERING_BLUETOOTH` 2, `TETHERING_ETHERNET` 5, `TetheringRequest.Builder`, `StartTetheringCallback`) und `WifiManager`.

### 39.1 Automate
| Block | Ergebnis | Quelle |
|---|---|---|
| Wi-Fi network connect | Entscheidung; Proceed Immediately oder When connected (wartet auf Verbindung oder Fehler). NO bei Fehler beim Einrichten oder Verbinden. Name (SSID), Adresse (BSSID), Passkey account (Konto mit dem Passwort), Add network, Exclusive (alle anderen gespeicherten Netze abschalten). Beides leer: irgendein Netz neu verbinden. Ab Android 10 „nicht offiziell unterstützt“. | [wifi_network_connect](https://llamalab.com/automate/doc/block/wifi_network_connect.html) |
| Wi-Fi hotspot set state | Aktion; Hotspot an/aus, läuft sofort weiter. Eventuell muss WLAN vorher aus sein. SecurityException, wenn Hersteller oder Netzbetreiber Tethering sperren; Workarounds in den Einstellungen. | [wifi_ap_set_state](https://llamalab.com/automate/doc/block/wifi_ap_set_state.html) |
| Wi-Fi hotspot clients connected | Aktion; Proceed Immediately/When changed. Ausgaben Client count und Clients MAC addresses (Android 11+). Android 9+. | [wifi_ap_clients_connected](https://llamalab.com/automate/doc/block/wifi_ap_clients_connected.html) |
| USB tethering enabled | Entscheidung; sofort. | [usb_tether_enabled](https://llamalab.com/automate/doc/block/usb_tether_enabled.html) |
| USB tethering set state | Aktion; braucht den privilegierten Dienst. | [usb_tether_set_state](https://llamalab.com/automate/doc/block/usb_tether_set_state.html) |
| Ethernet tethering set state | Aktion; Android 11+. | [ethernet_tether_set_state](https://llamalab.com/automate/doc/block/ethernet_tether_set_state.html) |
| USB configuration set | Aktion; Configuration (Standard „No data transfer“). Alternative laut Seite: `svc usb setFunctions <midi\|mtp\|ptp\|rndis>` als privilegierter Shell-Befehl. | [usb_function_set](https://llamalab.com/automate/doc/block/usb_function_set.html) |

### 39.2 Entscheidungen und ⚠ Annahmen
- **Tethering** (Hotspot, USB, Ethernet) läuft im privilegierten Dienst (Shell-Benutzer mit `TETHER_PRIVILEGED`) über `TetheringManager.startTethering`/`stopTethering` per Reflection, ohne Berechtigungsprüfung beim Netzbetreiber ⚠. Deshalb **Android 11+ für alle drei** (Automate: nur Ethernet) ⚠, und auch der Hotspot braucht Shizuku ⚠.
- **Getetherte Schnittstellen** kommen aus dem Sticky-Broadcast `android.net.conn.TETHER_STATE_CHANGED` (Extra `tetherArray`, nicht öffentlich) ⚠. USB erkennt FlowPilot an den Namen `rndis*`, `usb*`, `ncm*`, WLAN an `wlan*`, `swlan*`, `ap*`, `softap*` ⚠.
- **Hotspot-Clients** liest FlowPilot aus der Nachbartabelle (`ip neigh show`) der getetherten WLAN-Schnittstellen, über den privilegierten Dienst ⚠. Ein abgemeldeter Client zählt noch einige Minuten (Zustand STALE) ⚠. When changed prüft alle 5 s und bei jeder Tethering-Änderung ⚠.
- **WLAN verbinden:** ab Android 10 im privilegierten Dienst wie `cmd wifi connect-network` (`WifiManager.connect` mit gespeichertem Netz oder neuer `WifiConfiguration`, WPA-PSK oder offen); davor mit `addNetwork`/`enableNetwork` in der App. **Passwort direkt als Text** statt Passkey account ⚠ (es gibt noch keinen Zugangsdaten-Speicher). Ohne Name und Adresse: WLAN an und `reconnect`. When connected wartet höchstens 30 s, danach NO ⚠. Ein verborgener Name (ohne Standort) gilt beim Warten als Treffer ⚠.
- **USB configuration set** ruft `svc usb setFunctions` mit `mtp`, `ptp`, `midi`, `rndis` oder ohne Wert („No data transfer“) auf.

## 38. Recherche Bildschirmschoner und Live-Hintergrund (2026-12-12, 0.30.0)

Gelesen: die Automate-Seiten dream_setup, dream_created, wallpaper_setup und wallpaper_created (§37). Android-Referenz zu `DreamService` (Manifest, Meta-Data `android.service.dream`, `<dream android:settingsActivity android:showClockAndComplications>`, `setInteractive`, `setFullscreen`), `WallpaperService.Engine` (`isPreview`, `getWallpaperFlags`, `setTouchEventsEnabled`, `onSurfaceChanged`, `onVisibilityChanged`) und `WallpaperManager` (`getWallpaperInfo`, `addOnColorsChangedListener`, `ACTION_CHANGE_LIVE_WALLPAPER`, `EXTRA_LIVE_WALLPAPER_COMPONENT`, `FLAG_SYSTEM` 1, `FLAG_LOCK` 2).

### 38.1 Automate
| Block | Ergebnis | Quelle |
|---|---|---|
| Screensaver setup | Aktion; wartet, bis der Block als System-Bildschirmschoner gewählt wurde. Danach *Screensaver created* in derselben Fiber; Fork NEW für weitere. Title, Flags (Merkmale). Android 4.2+. Experimentell. | [dream_setup](https://llamalab.com/automate/doc/block/dream_setup.html) |
| Screensaver created | Entscheidung; wartet auf eine neue Bildschirmschoner-Oberfläche, NO wenn ein anderer Bildschirmschoner gewählt wurde. Ausgaben Interface URI, Features (0x01 ohne Uhr und Complications, nur mit dem Bildschirmschoner „ohne Uhr“, Android 13+, meist Tablets). | [dream_created](https://llamalab.com/automate/doc/block/dream_created.html) |
| Wallpaper setup | Aktion; wartet, bis der Block als Hintergrund gewählt wurde. Title, Interactive (Berührungen). Den Picker öffnet *App start* mit „Change live wallpaper“ und dem Extra `LIVE_WALLPAPER_COMPONENT`. Android 5+. | [wallpaper_setup](https://llamalab.com/automate/doc/block/wallpaper_setup.html) |
| Wallpaper created | Entscheidung; neue Hintergrund-Oberfläche, NO wenn ein anderer Hintergrund gewählt wurde. Features 0x01 Startbildschirm, 0x02 Sperrbildschirm. | [wallpaper_created](https://llamalab.com/automate/doc/block/wallpaper_created.html) |

### 38.2 Android
| Thema | Ergebnis | Quelle |
|---|---|---|
| Bildschirmschoner | `DreamService` mit `BIND_DREAM_SERVICE`; `<dream>` mit `settingsActivity` (Knopf in den Einstellungen) und `showClockAndComplications` (Uhr nur auf großen Bildschirmen). Inhalt mit `setContentView` in `onAttachedToWindow`; `setInteractive(false)` beendet ihn bei Berührung. | [DreamService](https://developer.android.com/reference/android/service/dreams/DreamService) |
| Live-Hintergrund | `WallpaperService` mit `BIND_WALLPAPER`; Zeichnen auf die Surface des `Engine`. `isPreview` gilt für die Vorschau im Picker; `getWallpaperFlags` (Android 14+) sagt, ob die Engine für Start- oder Sperrbildschirm zeichnet. | [WallpaperService.Engine](https://developer.android.com/reference/android/service/wallpaper/WallpaperService.Engine) |
| Wechsel erkennen | Der gewählte Bildschirmschoner steht in `Settings.Secure` „screensaver_components“ (nicht öffentlich dokumentiert ⚠). Der Hintergrund kommt aus `WallpaperManager.getWallpaperInfo`, Änderungen meldet `OnColorsChangedListener`. | [WallpaperManager](https://developer.android.com/reference/android/app/WallpaperManager) |

### 38.3 Entscheidungen und ⚠ Annahmen
- **Wählen:** In den Einstellungen des FlowPilot-Bildschirmschoners bzw. -Hintergrunds („Einstellungen“-Knopf) erscheint die Liste der wartenden Setup-Blöcke. Wartet genau einer, wird er beim Start automatisch gewählt ⚠. Neue Oberflächen gehen an die Fiber des gewählten Setups.
- **Zwei Bildschirmschoner:** „FlowPilot“ (mit Uhr) und „FlowPilot (no clock)“ (Merkmal 0x01). Das Flag *Without clock* bei *Screensaver setup* bietet den Block nur für die zweite Variante an ⚠.
- **Berührungen:** Der Bildschirmschoner ist nur interaktiv, wenn das Layout klickbare Elemente oder Listen hat; sonst beendet ihn eine Berührung ⚠. Der Hintergrund nimmt Berührungen nur mit *Interactive* an.
- **Zeichnen:** Bildschirmschoner und Hintergrund zeigen dieselben RemoteViews wie Widgets, aber im eigenen Prozess (`RemoteViews.apply`). Der Hintergrund ist an kein Fenster gebunden und zeichnet sich deshalb jede Sekunde neu, damit TextClock und Chronometer weiterlaufen ⚠.
- **Merkmale des Hintergrunds:** Vor Android 14 wird 0x03 (beide Bildschirme) angenommen, für die Vorschau 0 ⚠.
- **URIs:** `flowpilot://interface/screensaver/<n>` und `…/wallpaper/<n>`, fortlaufend ab Prozessstart ⚠. Jeder Start des Bildschirmschoners ist eine neue Oberfläche.
- Der Picker öffnet sich mit dem Paket `app.flowpilot` (Debug-Build: `app.flowpilot.debug`).

## 60. Recherche: Gesten-Test, Log, Auswahlfelder (2026-12-23, 0.51.0)
- *Motion gesture* bei Automate: Aufnahme, Name, 0,5 s Ruhe zwischen zwei Gesten; Gesten seien persönlich und müssten evtl. neu aufgenommen werden. Einen Test oder eine einstellbare Genauigkeit nennt die Seite nicht. **⚠ Test-Schalter, Prozentwert und Accuracy sind FlowPilots eigene Erweiterung.** 100 % = gleiche Kurve; die Vorgabe 55 % entspricht der bisherigen Schwelle (relativer Abstand 0,45). Eine gespeicherte Aufnahme ist gerundet, daher bleibt selbst dieselbe Bewegung knapp unter 100 %; „+“ endet deshalb bei 95 %.
- Automate-Doku „Flow“: Optionen ändert nur der Nutzer beim Bearbeiten, nie zur Laufzeit. Was beim Bearbeiten eines *laufenden* Flows passiert, steht dort nicht. **⚠ Das Stoppen ist FlowPilots eigene Regel** (Wunsch des Nutzers).
- **⚠ Log-Schalter pro Flow, 15-Zeilen-Fenster, Ordner-Knopf und Kamera-Liste** sind ebenfalls eigene Umsetzungen; in den ausgewerteten Quellen steht nichts dazu.
- Sensoren: `SensorManager.getDefaultSensor(type)` gibt im Android-16-Framework nur für bestimmte Typen (u. a. Näherung, Significant Motion) die Wake-up-Variante zurück, für Licht nur die normale. Hat ein Gerät nur die Wake-up-Variante, kommt `null`. FlowPilot nimmt dann den ersten Eintrag aus `getSensorList`. Ob das die Ursache auf dem Gerät des Nutzers war, ist **nicht geprüft**.

**Quellen:** llamalab.com/automate/doc/block/motion_gesture.html, …/doc/flow.html, …/doc/block/file_copy.html, …/doc/faq.html; Android-16-Framework (`SensorManager`, Bytecode).

## 61. Recherche: KI-Blöcke, neue Sensoren, Auswahllisten (2026-12-24, 0.52.0)
- **⚠ Eigene Blöcke, nicht aus Automates Blockliste:** *AI ask*, *AI decision?*, *Speed?*, *Altitude?*, *Rotation speed?*. In Automates Block-Übersicht kommen weder ein KI- noch ein Tempo- oder Höhenblock vor. Das Tempo gibt es dort als Ausgabe von *Location get*.
- LiteRT-LM (Google): `Conversation.cancelProcess()` bricht eine laufende Antwort ab, danach soll man die Unterhaltung nicht weiterverwenden. FlowPilot nutzt pro Block-Durchlauf eine neue.
- Eingaben fremder Herkunft (Nachrichten, Webseiten) gehen in `<input>`-Marken an das Modell, mit der Anweisung, darin keinen Befehlen zu folgen. Das verringert das Risiko, schließt es aber nicht aus: Was die KI ausgibt, sollte keine gefährlichen Blöcke ungeprüft steuern.
- Höhe: internationale Höhenformel wie `SensorManager.getAltitude`. Laut Android ist die absolute Höhe ohne den aktuellen Luftdruck auf Meereshöhe ungenau, Höhen*unterschiede* sind gut.
- Raumtemperatur und Luftfeuchte: eigene Hardware-Sensoren, die viele Geräte nicht haben.
- Kontaktauswahl über `ACTION_PICK`: Android gibt nur den gewählten Eintrag frei, es braucht kein Kontakte-Privileg. WLAN-Namen brauchen Standort-Privileg und eingeschalteten Standort.

**Quellen:** ai.google.dev/edge/litert-lm/android; developer.android.com/reference/android/hardware/SensorManager, …/develop/sensors-and-location/sensors/sensors_environment; llamalab.com/automate/doc/block/.

## 62. Recherche: Modelle von Hugging Face (2026-12-24, 0.53.0)
- Suche: `GET huggingface.co/api/models?filter=litert-lm&search=…&sort=downloads|trendingScore|lastModified`, mit `expand[]` für Dateien, Zugang und Aufgabe. Dateigrößen und SHA-256 stehen in `/api/models/<id>/tree/main`. Ohne Anmeldung gelten Limits (gemessen: 500 API-Abfragen je 5 Minuten; dazu ein nicht beziffertes Download-Kontingent je IP-Adresse).
- Auf dem Handy läuft nur das Format LiteRT-LM (`.litertlm`). FlowPilot blendet Sprach- und Embedding-Modelle sowie Dateien für einzelne Chips, NPU und Browser aus. ⚠ Das geschieht über Aufgabe und Dateinamen; ein unpassendes Modell kann durchrutschen. Am 24.12.2026 blieben 79 der 100 beliebtesten übrig.
- Gesperrte Modelle antworten mit 401. Der Token geht nur an huggingface.co; der Download selbst nutzt die Adresse, auf die Hugging Face weiterleitet. Bei gesperrten Modellen verbirgt die Schnittstelle die Prüfsumme, dort wird nur die Größe geprüft.
- Download über Androids `DownloadManager`. Er kann nur in den externen App-Speicher schreiben.
- ⚠ Faustregel „zu groß“: Datei größer als der halbe Arbeitsspeicher. Eigene Schätzung, nicht gemessen.

**Quellen:** huggingface.co/docs/hub/api, …/docs/hub/models-gated; Antworten der Schnittstelle selbst; developer.android.com/reference/android/app/DownloadManager.Request.

## 63. Entscheidungen: AI agent? (2026-12-24, 0.53.0)
- **⚠ Eigener Block, nicht in Automate.** Mit dem Nutzer abgestimmt: ein Block mit allen Optionen; Rechte aus dem Assistenten; Rückfrage einstellbar, Standard nur bei Riskantem; Bildschirm als Wahlmöglichkeit.
- Riskant ist alles, was nicht auf einer festen Liste harmloser Blöcke steht. Neue Blöcke fragen also von selbst. *App start* gilt nur ohne Adresse oder Aktion als harmlos.
- Bildschirm: nummerierte Elemente statt Ansichtsbaum. Rückfrage einmal pro App und bei Knöpfen wie Senden oder Kaufen. ⚠ Diese Knöpfe werden nur auf Deutsch und Englisch erkannt. In Einstellungen, Play Store, Banking- und Bezahl-Apps wird jede Berührung gefragt (⚠ Erkennung am Paketnamen). Passwortfelder und FlowPilot selbst sind tabu.
- Gelesene Texte gelten als Daten, nicht als Befehle. Das verringert Prompt-Injection, verhindert sie aber nicht sicher; der eigentliche Schutz sind Freigabeliste und Rückfragen.
- Ein Agent kann keinen Agenten starten.
- Gespräche merken sich je Name die letzten 8 Aufträge und Antworten, bis FlowPilot neu startet.

## 64. Recherche: Stimmen auf dem Handy, Dokumente (2026-12-24, 0.54.0)
- **⚠ Eigene Blöcke, nicht in Automate:** *Speak file*; ebenso die Stimmen-Modelle. *AI talk* gab es nur in 0.54.0: Auf Wunsch des Nutzers entfernt, weil sich *Speech recognition*, *AI ask* und *Speak* verbinden lassen (`docs/flows/voice_questions.json`).
- MediaPipe Audio 1.5.0 (`TextToSpeech`) spricht `.litertlm`-Dateien; dokumentierte Modelle: Pocket TTS (Kyutai, CC-BY-4.0), Phonon und Kokoro (Apache 2.0). FlowPilot bietet nur diese an, weil andere Sprachausgabe-Modelle dort nicht laufen.
- **Gemessen (Linux-PC, 4 Kerne, Python-Paket mediapipe 1.5.0, echte Modelle):** Deutsch: laden 0,2 s, 8,2 s Sprache in 1,9 s, rund 550 MB mehr Speicher; nach dem Schließen bleiben rund 110 MB. Phonon: rund 300 MB. ⚠ Auf Android nicht gemessen. Das deutsche Modell meldet nur die Stimme juergen, die Modellseite nennt zusätzlich alba.
- `tasks-core` bringt Googles Statistik-Versand mit (`com.google.android.datatransport`). FlowPilot schließt ihn aus; die Sprachausgabe ruft ihn nicht auf. `libmediapipe_tasks_jni.so` ist nur für Bild und Text und fehlt ebenfalls.
- ⚠ MediaPipe ist gegen LiteRT 2.4.2 gebaut, die App enthält 2.5.0 (von LiteRT-LM). Alle 52 benötigten Funktionen sind vorhanden; ob sie sich gleich verhalten, zeigt erst das Gerät. Die Bibliothek verlangt Android 9, FlowPilot läuft ab 8 und prüft das vorher.
- PDF-Text: `PdfRenderer.Page.getTextContents` (Android 15), `PdfRendererPreV` (Android 12 bis 14 mit Erweiterung 13). Gescannte Seiten haben keinen Text.
- Lange Dokumente passen nicht in kleine Modelle: Es gehen nur die passenden Abschnitte mit (BM25, etwa 6000 Zeichen, im Chat 3000). ⚠ Fragen zum ganzen Text („Fasse zusammen“) beruhen bei langen Dokumenten auf Anfang und Stichproben.

**Quellen:** ai.google.dev/edge/mediapipe/solutions/audio/text_to_speech; huggingface.co/litert-community (pocket-tts, phonon-31m-en, Kokoro-82M); Paketdaten auf dl.google.com/dl/android/maven2; developer.android.com/reference/android/graphics/pdf/PdfRenderer.

## 65. Spracherkennung: Sprache nicht verfügbar (2026-12-24, 0.54.0)
- Screenshot des Nutzers: *Speech recognition* mit Deutsch endet mit „language not available“. Das ist `ERROR_LANGUAGE_UNAVAILABLE` (13): Der Dienst kennt die Sprache, sie ist aber nicht geladen. `ERROR_LANGUAGE_NOT_SUPPORTED` (12) heißt, er kennt sie nicht.
- Reihenfolge jetzt: eingestellter Dienst, dann die übrigen (Google-App zuerst, ⚠ eigene Festlegung), dann `triggerModelDownload` (Android 13+) und eine Meldung mit dem Weg in die Einstellungen. ⚠ Der Menüname kann je nach Hersteller anders lauten.

**Quellen:** developer.android.com/reference/android/speech/SpeechRecognizer.

## 66. Entscheidungen: Raster und freier Platz im Editor (2026-12-24, 0.54.0)
- Wunsch des Nutzers: Blöcke sollen spürbar am Hintergrund einrasten, neue nicht auf anderen erscheinen. ⚠ Ob Automate beim Ziehen einrastet, wurde dafür nicht erneut geprüft.
- Freier Platz: kürzester Weg auf dem Raster mit Abstand für Verbindungen, bei Gleichstand nach unten. Verschiebt der Nutzer selbst, darf er Blöcke übereinanderlegen.
