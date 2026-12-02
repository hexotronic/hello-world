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
  deviceName: '',
  lanEnabled: true,
  sharedFolders: [],
  seekStep: 10,
  // Wiedergabe (2.0)
  seekBig: 60,
  keepSpeed: true,
  defaultSpeed: 1,
  autoNext: true,
  loopMode: 'off', // off | one | all
  volumeMax: 200,
  volumeStep: 10,
  audioDelayMs: 0,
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
  stream: {} // Übertragungs-Einstellungen der Live-Spiegelung (siehe MirrorProtocol.streamSettings)
};

/** Einstellungen als JSON-Datei im Benutzerordner. */
class Settings {
  constructor(file) {
    this.file = file;
    this.data = { ...DEFAULTS };
    try {
      if (fs.existsSync(file)) Object.assign(this.data, JSON.parse(fs.readFileSync(file, 'utf8')));
    } catch (_) { /* beschädigt -> Standard */ }
    this.timer = null;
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
