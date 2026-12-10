# MISSING.md – Was FlowPilot noch fehlt

Stand: 2026-12-10, nach Phase 4 (App-Version 0.4.0). Grundlage: [RESEARCH.md](RESEARCH.md), [docs/VIDEO_ANALYSIS.md](docs/VIDEO_ANALYSIS.md) (Videos V1–V8).
Aufwand: **klein** = bis ½ Tag · **mittel** = 1–3 Tage · **groß** = mehr als 3 Tage oder mit unsicherem Ausgang.

---

## 1. Fehlende Funktionen im Vergleich zu Automate

### Blöcke (laut Block-Picker in V3–V5: 419 Blöcke in 16 Kategorien)
FlowPilot hat **10 Blöcke**: Flow beginning, Fork, Fiber stop, Fiber stopped?, Failure catch, Log append, Variable set, Expression true?, For each, Delay.

| Kategorie (Automate-Anzahl) | Fehlt in FlowPilot | Aufwand |
|---|---|---|
| Flow (13) | Subroutine, Go to, Label, Flow start, Flow stop, Flow pick?, Flow beginning pick? | mittel |
| General (10) | Array add/remove/set, Dictionary put/remove, Destructuring assign, Android version? | klein |
| Concurrency (7) | Atomic store/load/add & load/compare & store?/clear all, Variables give/take? (+ Tabelle `atomics`) | mittel |
| Date & time (8) | **Time await**, Time window?, Time pick?, Date pick?, Duration pick?, Time zone get/set | mittel |
| Interface (66) | u. a. **Toast show, Notification show, Dialog confirm?, Clipboard set/get**, Dialog choice?/input?, Notification posted?, Assist request, Interact, Inspect layout | groß |
| Telephony (25) | u. a. **Call incoming, Call outgoing**, Call number, Call end, Dial number | mittel |
| Messaging (12) | u. a. **SMS send**, SMS received, E-mail send, Compose SMS | mittel |
| Sensor (15) | u. a. **Physical activity** (ohne Play Services, E3), Pedometer, Device orientation?, Proximity | groß |
| Connectivity (51) | u. a. **Bluetooth device connect/pick?**, Wi-Fi/BT set state (Shizuku), HTTP request, NFC | groß |
| Content (30) | u. a. **Account pick?, Content changed, Content read**, Content query, Calendar, Contacts | groß |
| File & storage (36) | u. a. **File delete**, File copy/move/read/write, Zip; Google Drive (8), OneDrive (6), FTP (5) | groß |
| Settings (24) | u. a. **System setting get/set**, Ringer mode, Screen brightness | mittel |
| Apps (43) | u. a. App start, App in foreground?, Broadcast receive/send, Shell command (privileged/superuser) | groß |
| Battery & power (17) | u. a. Battery level?, Power source plugged?, Device interactive? | mittel |
| Camera & sound (52) | u. a. Sound play, Speak, Vibrate, Audio volume set, Flashlight set state, Take picture | groß |
| Location (10) | u. a. Location at? (Geofence), Location get, Geocoding | groß |

### App-Funktionen
| Funktion (Quelle) | Aufwand |
|---|---|
| Teilen/Export/Import von Flows (Toolbar-Symbol „Teilen“, V1/V7) – Phase 6 | mittel |
| Mehrfachauswahl, Kopieren/Einfügen von Blöcken (unklar, ob Automate das hat, §4) | mittel |
| Beschriftungen in den Anschluss-Kreisen (IN/OK/YES/NO/NEW … wie im Video) – FlowPilot zeigt nur farbige Punkte | klein |
| Bearbeiten-FAB mit zwei Mini-FABs (Eigenschaften / Flowchart, V1). FlowPilot öffnet direkt den Flowchart | klein |
| Feld **Notification channel** in den Flow-Eigenschaften (V7) und Benachrichtigungskanäle pro Block | mittel |
| **Install home screen shortcut** bei Flow beginning (V7) | mittel |
| Abschnitt **„Current values“** im Block-Editor (Flow-URI, V7) | klein |
| Liste der Startpunkte (Option „Hidden“ wirkt erst damit; Block Flow beginning pick?) | klein |
| Hilfe-Seite pro Block mit Abschnitten und Links (V5). FlowPilot zeigt nur einen Kurztext | mittel |
| Einstellungen aus V2: Theme, First day of week, Always edit flowchart, Lock by default, Safety-Limits für Anrufe/SMS/MMS, Workarounds, Backup, Privileged service (Shizuku), Logfile-Größenwarnung, Stack size | mittel |
| Privilegien **pro Flow** aus den Blöcken ableiten (Automate listet nur, was der Flow braucht). FlowPilot zeigt eine feste Liste | mittel |
| Navigationsmenü (Community, Hilfe). Community wird bewusst nicht nachgebaut | – |

## 2. Halb fertige Teile
| Teil | Stand | Risiko |
|---|---|---|
| **Foreground Service / Neustart** | Code steht, Unit-Tests für Engine und Daten grün. **Nie auf einem Gerät gelaufen** (keine Emulator-Beschleunigung in dieser Umgebung). | hoch – Boot, Alarme, Doze und Prozess-Ende müssen auf deinem Gerät getestet werden |
| Fortsetzen nach Prozess-Ende | Logik nach Boot-Zähler (E13). Eine Fiber setzt **am Anfang ihres Blocks** fort. Ein *Delay* wartet dann die volle Zeit noch einmal, weil die Restzeit nicht gespeichert wird (Aufwand klein). | mittel – Verhalten von Automate bei Prozess-Ende ist ⚠ angenommen |
| Service-Start aus dem Hintergrund | Wenn ein Flow im Hintergrund startet, kann Android den Start des Dienstes verweigern. Dann läuft die Engine ohne Benachrichtigung weiter, bis Android den Prozess beendet. | mittel |
| Debugger | Schritt-Modus und Haltepunkte funktionieren (Tests). Haltepunkte werden **nicht gespeichert**. Die Laufzeitansicht zeigt die gespeicherte Flow-Version: Wer während des Laufs editiert, sieht die neue Version, ausgeführt wird die alte. | klein |
| Variableninspektor | Nur lesend, Werte einzeilig gekürzt (3 Zeilen). Kein Bearbeiten von Variablen | klein |
| Log | In Room, 1000 Zeilen pro Flow, gesammelt alle 250 ms. Bei einem Absturz können die letzten 250 ms fehlen. Log-Level gilt sofort, alte Zeilen bleiben | klein |
| Paralleler Start | Weigerung mit Meldung „already running from block N“. ⚠ Wie Automate das anzeigt, ist nicht gesehen | klein |
| Exakte Alarme | *Delay* reicht „Exact“ und „Wake up“ an den `AlarmTimer` weiter. Exakt wird nur gewartet, wenn die Erlaubnis da ist, sonst ungenau, ohne Hinweis im Log | klein |
| Editor-Gesten | Nach V8 umgesetzt. „Langes Drücken → Blockmenü“ ist weiter ⚠ eigene Annahme. Kein Auto-Scroll am Rand beim Ziehen | klein |
| Screenshot-Tests | Laufen in Robolectric, nur mit `-Pflowpilot.nativeRuntime=1.0.19` (Maven-Drosselung, RESEARCH §9) | klein |

## 3. Technische Grenzen (Android 17, ohne Root)
| Grenze | Quelle | Alternative |
|---|---|---|
| Neue Apps bekommen **keine exakten Alarme**, bis du sie in den Einstellungen erlaubst (seit Android 14) | [schedule-exact-alarms](https://developer.android.com/about/versions/14/changes/schedule-exact-alarms) | Einstellungen → „schedule exact alarms“ antippen. Ohne Erlaubnis wartet FlowPilot ungenau (`setAndAllowWhileIdle`) |
| Foreground Services dürfen seit Android 12 meist **nicht aus dem Hintergrund** starten | [Android 12 FGS](https://developer.android.com/about/versions/12/foreground-services) | Dienst läuft weiter, solange ein Flow wartet. Ausnahmen nutzen: Boot, exakter Alarm, Klick auf die Benachrichtigung |
| Nach dem Boot sind nur bestimmte FGS-Typen erlaubt (Android 15) | [foreground-service-types](https://developer.android.com/about/versions/15/changes/foreground-service-types) | `specialUse` ist erlaubt. Kamera und Mikrofon nicht beim Boot |
| WLAN, Bluetooth, mobile Daten und Flugmodus lassen sich nicht direkt schalten | RESEARCH §5 ([WifiManager](https://developer.android.com/reference/android/net/wifi/WifiManager), [BluetoothAdapter](https://developer.android.com/reference/android/bluetooth/BluetoothAdapter)) | Shizuku (E4) oder Root |
| Sideload-Apps: Accessibility und Notification Listener sind erst gesperrt („Eingeschränkte Einstellungen“) | RESEARCH §5 | Einmalig in App-Info „Eingeschränkte Einstellungen zulassen“ |
| SMS mit Einmalcodes kommen bis zu 3 h verzögert an (Android 17) | [behavior-changes-17](https://developer.android.com/about/versions/17/behavior-changes-17) | Keine. Nur die Standard-SMS-App ist ausgenommen |
| Audio und Lautstärke im Hintergrund nur mit passendem FGS (Android 17) | [bg-audio](https://developer.android.com/about/versions/17/changes/bg-audio) | Bei Audio-Blöcken passenden FGS-Typ starten |
| **Physical activity** ohne Play Services: Googles Aktivitätserkennung fällt weg | RESEARCH §5, E3 | Eigene Erkennung (GPS-Geschwindigkeit, Schrittzähler, Significant Motion). Weniger genau |
| **Google Drive upload** ohne Play Services: ⚠ ungeklärt, ob ein Drive-Zugriffstoken ohne Google-Bibliothek zu bekommen ist | – (offen, §5) | Upload über das Android-Dateisystem (SAF) in den Drive-Ordner der Drive-App, oder WebDAV/FTP |
| Hintergrund-Activity-Starts (Dialoge, App start) sind eingeschränkt | [background-starts](https://developer.android.com/guide/components/activities/background-starts) | Full-Screen-Benachrichtigung, Overlay-Recht oder Accessibility |

## 4. Was mir von dir fehlt
1. **Video eines laufenden Flows in Automate:** Flow starten, Flowchart öffnen, eine Weile zuschauen (wird der aktive Block markiert?), dann die Benachrichtigung aufklappen und stoppen. Daran kann ich die Laufzeitansicht angleichen.
2. **Video „Block hinzufügen“:** `+` antippen, Block wählen. Wo erscheint er? Danach: langes Drücken auf einen Block, mehrere Blöcke auswählen (falls möglich), Kopieren/Einfügen, Block löschen.
3. **Video der Einstellungsfenster** dieser Blöcke aus deinen Flows: *Call outgoing*, *Notification show* (was bedeuten YES/NO?), *Call* (Block 12 in „Daily Automat…“), *Toast show*, *Dialog confirm?*, *Content changed*, *Time window?*, *Location at?*.
4. **Screenshot der Einstellungen → „Privileges“** in Automate und des Dialogs „Notification channels“ (Einstellungen → Interface).
5. **Log in Automate im Querformat**, ganz nach links gescrollt, damit ich das Zeitformat vollständig sehe.
6. **Dein Gerät:** Hersteller, Modell, Android-Version. Im Video sieht man einen MIUI-Ordner. Xiaomi beendet Hintergrund-Apps besonders streng, dann brauche ich Hinweise für die Autostart-Erlaubnis.
7. **Gerätetest von FlowPilot 0.4.0:** Debug-APK installieren. Flow „Count to three“ anlegen, starten, Laufzeitansicht und Schritt-Modus ausprobieren, Gerät neu starten (einmal mit, einmal ohne „Run on system startup“). Bitte schreib mir, was nicht klappt.
8. **Google Drive:** Ist der Upload wichtig? Dann muss ich prüfen, ob es ohne Play Services geht (siehe §3/§5).

## 5. Offene Recherche-Fragen
1. Hat Automate **Debug-Funktionen** (Schrittmodus, Haltepunkte, Variablenansicht zur Laufzeit)? Die Suche fand nichts, llamalab.com und groups.google.com sind gesperrt (RESEARCH §12.3).
2. Setzt Automate nach einem **bloßen Prozess-Ende** (ohne Neustart) immer fort? (RESEARCH §12.2)
3. Wie meldet Automate einen **verweigerten Parallelstart**?
4. Vollständige **Funktionsliste und Operator-Rangfolge** der Ausdruckssprache (RESEARCH §7/§10.4).
5. Parameter von **Time window?** und **Location at?**.
6. Bedeutung von **Physical activity → Current activity** (Bitmaske? RESEARCH §7).
7. **Shell-Befehle über Shizuku** für mobile Daten, Flugmodus und Hotspot auf Android 17.
8. **Google Drive ohne Play Services:** Token-Beschaffung über AccountManager oder OAuth im Browser? Geht ein Upload per SAF in die Drive-App?
9. **Xiaomi/MIUI-Hintergrundregeln** (Autostart, Akku-Sparmodus pro App) – noch nicht recherchiert.

## 6. Testfälle aus deinen Videos
| Flow (Video) | Gebraucht | FlowPilot heute |
|---|---|---|
| „Count to three“ (Beispiel aus den Tests) | Flow beginning, Variable set, For each, Log append, Delay, Expression true?, Fiber stop | ✔ läuft (Engine-Test und Screenshot) |
| A „Settings finder“ (V1, Automate-Beispiel) | Flow beginning, For each, Fork, Failure catch, Variable set, Log append ✔ · **Content changed, System setting get, Toast show** ✘ | ✘ – Grundgerüst baubar, 3 Blöcke fehlen |
| B „Driving / Riding Notifier“ (V1, dein Flow) | Flow beginning, Expression true? ✔ · **Call incoming, Physical activity, SMS send** (Clipboard set nur Rest) ✘ | ✘ – 3 Blöcke fehlen |
| „App start inspect“ (V2, Automate-Beispiel) | Flow beginning, Variable set ✔ · **Assist request, Dialog confirm?, Clipboard set, Toast show** ✘ | ✘ – 4 Blöcke fehlen |
| `<Untitled>` Bluetooth (V7) | Flow beginning ✔ · **Bluetooth device connect, Bluetooth device pick?** ✘ | ✘ – 2 Blöcke fehlen |
| C „Daily Automat…“ (V8, dein Flow) | Flow beginning, Fork ✔ · **Account pick?, Time pick?, Time await, Call outgoing, Notification show, Content read, Google Drive upload, File delete, Call** ✘ | ✘ – 9 Blöcke fehlen, Drive ungeklärt |

Der Editor kann alle diese Flows schon **zeichnen und verbinden**. Ausführen geht erst, wenn alle Blöcke existieren. Unbekannte Blocktypen bleiben beim Laden erhalten.

## 7. Empfohlene Reihenfolge
1. **Gerätetest Phase 4** durch dich (§4 Punkt 7) und Fehler beheben. Danach steht die Laufzeitbasis.
2. **Phase 5, Paket 1 „Flow & General“:** Subroutine, Go to, Label, Flow start/stop, Array/Dictionary, Atomics (klein/mittel, ohne Android-Rechte).
3. **Paket 2 „Zeit & Oberfläche“:** Time await, Time window?, Time pick?, Toast show, Notification show, Dialog confirm?, Clipboard. Damit gehen Teile von C und „App start inspect“.
4. **Paket 3 „Telefonie & Nachrichten“:** Call incoming/outgoing, Call, SMS send, mit Sicherheitslimit wie in Automate.
5. **Paket 4 „Inhalt & Dateien & Einstellungen“:** Content changed, Content read, File delete, System setting get/set, Account pick?. Damit läuft A.
6. **Paket 5 „Sensor“:** Physical activity mit eigener Erkennung. Damit läuft B.
7. **Paket 6 „Bluetooth“:** Bluetooth device connect / pick?. Damit läuft der V7-Flow.
8. Google Drive nach deiner Antwort (§4 Punkt 8). Danach Phase 6: Import/Export, Feinschliff, Akku.
