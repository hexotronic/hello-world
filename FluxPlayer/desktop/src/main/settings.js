'use strict';
const fs = require('fs');
const path = require('path');

const DEFAULTS = {
  frameGenMode: 'MOTION',
  artifactMask: 1, // Zwischenbilder: an unsicheren Stellen 0 = überblenden, 1 = nächstes Originalbild, 2 = stark
  deinterlace: true, // Zeilensprung (alte Camcorder, DV, 1080i) automatisch erkennen und Halbbilder trennen
  frameGenQuality: 'BALANCED',
  slowMoBoost: true,
  fpsCap: 0,
  showStats: false,
  audioSync: true,
  upscalerEnabled: true,
  rtxVideo: false, // NVIDIA RTX Video: Video direkt anzeigen, der Treiber rechnet mit KI hoch (ohne Frame-Gen/Upscaler)
  rtxFrameGen: false, // RTX Video + Frame-Generierung (Zwischenbilder live kodiert, experimentell)
  rtxGpu: '', // zuletzt erkannte NVIDIA-Karte – falls die Erkennung beim Start einmal leer ausgeht, bleibt RTX Video an
  upscalerAuto: true,
  upscaleAiFilm: true, // Automatik: KI auch bei Filmen & Spielen (sonst nur Anime)
  upscaleContent: 'auto', // Automatik: 'auto' = Inhalt erkennen, 'film' = Film & Spiele, 'anime' = Anime & Zeichentrick
  upscaler: 'EDGE',
  upscaleFactor: 0,
  sharpness: 0.3,
  customUpscaler: null,
  zoomUpscale: true,
  renderScale: 100,
  downscaleToDisplay: true,
  aspect: 'FIT',
  volume: 1,
  muted: false,
  resume: true,
  positions: {},
  recent: [],
  libraryFolders: [], // Mediathek: Ordner, die durchsucht werden
  dlnaManual: [], // Medienserver, die von Hand (Adresse) hinzugefügt wurden {id, name, location}
  dlnaView: {}, // Medienserver-Ansicht: {mode: 'grid'|'list', sort: 'server'|'name'}
  nas: [], // eingerichtete NAS {id, proto, host, port|url, user, name, ugreen, model, serverGuid, trust} – Passwörter getrennt (nas-secrets.json)
  nasView: {}, // NAS-Ansicht: {mode: 'grid'|'list', sort: 'name'|'date'|'size'}
  gdrive: {}, // Google Drive: {clientId, accounts:[{id, email, name}], links:[{src, name, kind}]} – Schlüssel getrennt (gdrive-secrets.json)
  gdriveView: {}, // Drive-Ansicht: {mode, sort}
  partyAllControl: true, // Gemeinsam schauen: alle Gäste dürfen steuern
  partyAutoWait: true, // Gemeinsam schauen: bei Puffern auf alle warten
  partyName: '', // Name in der Runde (leer = Gerätename)
  partyOverlay: true, // Gemeinsam schauen: Chat im Bild
  convOpts: {}, // Umwandeln: Vorgabe, Qualität, Auflösung, Zielgröße, Grafikkarte, Zielordner
  libView: {}, // Mediathek: Sortierung, Ansicht, Ordnerfilter
  deviceName: '',
  lanEnabled: true,
  sharedFolders: [],
  seekStep: 10,
  // Wiedergabe (2.0)
  seekBig: 60,
  keepSpeed: true,
  defaultSpeed: 1,
  autoNext: true,
  nextCountdown: 10, // s Countdown „Nächstes Video“ am Ende (0 = sofort)
  loopMode: 'off', // off | one | all
  volumeMax: 200,
  volumeStep: 10,
  audioDelayMs: 0,
  audioDelays: {}, // Ton-Versatz je Ausgabegerät (Name -> ms), z. B. Bluetooth-Kopfhörer
  dialog: 'off', // Dialog verstärken: off | light | strong
  aspectCustom: 2.39,
  customQuality: { fineLod: 2, coarseLod: 5, bidirectional: false },
  screenshotFormat: 'png',
  screenshotQuality: 92,
  // Untertitel
  subSize: 100,
  subColor: '#ffffff',
  subWeight: 600,
  subOutline: true,
  subBgOpacity: 35,
  subPosition: 9,
  subDelayMs: 0,
  // Darstellung
  themeBase: 'dark',
  accent: '#ff7a3d',
  radius: 12,
  uiScale: 100,
  font: 'segoe',
  controlSize: 'normal',
  showLabels: true,
  controlsHideMs: 2600,
  panelOpacity: 97,
  blur: true,
  startGlow: true,
  remoteTrusted: [], // Geräte {id, name}, die diesen PC ohne Nachfrage fernsteuern dürfen
  shareControl: true, // „Steuerung erlauben“ beim Teilen des eigenen Bildschirms (Standard an)
  shareBannerSec: 5, // Leiste „wird geteilt/gesteuert“: so lange sichtbar (beim Start und bei neuer Verbindung); 0 = immer
  stream: {}, // Übertragungs-Einstellungen der Live-Spiegelung (siehe MirrorProtocol.streamSettings)
  // 3.0: Bibliothek, Bedienung, Ton, Untertitel (aus Nutzerwünschen)
  winBounds: null, // Fenstergröße/-position beim letzten Schließen
  wheelAction: 'zoom', // Mausrad über dem Video: zoom | volume | seek (Strg+Rad: Lautstärke bzw. Zoom, Umschalt+Rad: Spulen)
  migrations: [], // einmalige Umstellungen bestehender Einstellungen
  holdSpeed: 2, // Maustaste auf dem Video gedrückt halten = so schnell (0 = aus)
  rightClickMenu: true, // Rechtsklick auf das Video öffnet das Schnellmenü
  rememberPerFile: true, // Untertitel, Tonspur, Untertitel-Versatz und Seitenverhältnis je Video merken
  fileState: {}, // src -> {subDelayMs, sub, audio, aspect, aspectCustom}
  history: true, // „Weiterschauen“ und „Zuletzt geöffnet“ führen
  watched: {}, // src -> Zeitpunkt (fertig gesehen)
  posAt: {}, // src -> Zeitpunkt der gespeicherten Position (Abgleich „Weiterschauen“ mit gekoppelten Geräten)
  syncContinue: true, // „Weiterschauen“ mit gekoppelten Geräten abgleichen (FluxLink)
  contDismissed: {}, // Schlüssel -> Zeitpunkt: vom anderen Gerät angebotene Videos, die hier entfernt wurden
  subAuto: true, // Untertitel neben dem Video automatisch laden
  subLangs: 'de,en', // bevorzugte Sprachen (Untertitel und Tonspur)
  sub2Size: 85, // zweiter Untertitel (oben), Größe in %
  eqOn: false,
  eqPreset: 'flat',
  eqGains: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
  nightMode: false, // leise Stellen lauter, laute leiser (Dynamikkompression)
  normalize: false, // Lautstärke zwischen Videos angleichen
  vpnBadge: 'always', // VPN-Anzeige oben: always | on (nur wenn verbunden) | off
  ffmpegAuto: true, // Kompatibilitätsmodus: FFmpeg einmalig automatisch laden, sobald ein Video es braucht (Windows)
  vpnOnlyWeb: false, // Videos von Webseiten/Links nur starten, wenn ein VPN verbunden ist
  snapshotMode: 'folder', // folder = direkt in Bilder\FluxPlayer, ask = Speichern-Dialog
  seekPreview: true, // Vorschaubild an der Zeitleiste
  showRemaining: false, // Zeitanzeige: Restzeit statt Gesamtdauer
  skipIntro: true, // Knopf „Intro überspringen“ bei passenden Kapiteln
  shuffle: false
};

/** Einstellungen als JSON-Datei im Benutzerordner. */
class Settings {
  constructor(file) {
    this.file = file;
    this.data = { ...DEFAULTS };
    try {
      if (fs.existsSync(file)) Object.assign(this.data, JSON.parse(fs.readFileSync(file, 'utf8')));
    } catch (_) { /* beschädigt -> Standard */ }
    Settings.migrate(this.data);
    this.timer = null;
  }

  /** Einmalige Umstellungen alter Einstellungsdateien */
  static migrate(d) {
    const done = Array.isArray(d.migrations) ? [...d.migrations] : []; // Kopie: nie die Standardwerte verändern
    // 3.5: Mausrad zoomt direkt (ohne Strg); Lautstärke dann mit Strg+Rad
    if (!done.includes('wheel-zoom')) { if (d.wheelAction === 'volume') d.wheelAction = 'zoom'; done.push('wheel-zoom'); }
    d.migrations = done;
    return d;
  }

  get(key) { return key ? this.data[key] : { ...this.data }; }

  set(patch) {
    for (const [k, v] of Object.entries(patch || {})) if (k in DEFAULTS) this.data[k] = v;
    clearTimeout(this.timer);
    this.timer = setTimeout(() => this.flush(), 300);
    return this.get();
  }

  flush() {
    try {
      fs.mkdirSync(path.dirname(this.file), { recursive: true });
      fs.writeFileSync(this.file + '.tmp', JSON.stringify(this.data, null, 1));
      fs.renameSync(this.file + '.tmp', this.file);
    } catch (_) { /* nicht kritisch */ }
  }
}

module.exports = { Settings, DEFAULTS };
