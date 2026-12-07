'use strict';
/* global FluxRenderer, FLUX_SHADERS, FLUX_DATA, FLUX_UPSCALERS, MpvHook, Hls, flux, PlayerFeatures, ic, setIcon, hydrateIcons */
// FluxPlayer für Windows – Oberfläche

const $ = (s) => document.querySelector(s);
const D = FLUX_DATA;
const V = $('#video');
const C = $('#canvas');
const stage = $('#stage');
const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const fmtTime = (s) => {
  if (!isFinite(s) || s < 0) s = 0;
  s = Math.floor(s);
  const h = Math.floor(s / 3600); const m = Math.floor((s % 3600) / 60); const x = s % 60;
  return (h ? h + ':' + String(m).padStart(2, '0') : m) + ':' + String(x).padStart(2, '0');
};
const fmtSize = (b) => (b >= 1 << 30 ? (b / (1 << 30)).toFixed(1) + ' GB' : b >= 1 << 20 ? Math.round(b / (1 << 20)) + ' MB' : Math.round(b / 1024) + ' KB').replace('.', ',');
const speedLabel = (s) => (Math.round(s * 100) / 100).toString().replace('.', ',') + '×';
const SPEEDS = [0.0625, 0.1, 0.25, 0.5, 0.75, 1, 1.25, 1.5, 2, 3, 4];

let S = {};
let R = null;
let hls = null;
let stream = null; // Kompatibilitätsmodus (FFmpeg -> MediaSource)
let mediaStatus = null;
let loadSeq = 0;
let playlist = [];
let index = -1;
let current = null;
let dirty = true;
let lastRender = 0;
let panel = null;
let panelState = {};
let devices = [];
let customList = [];
let remote = null;
let remoteTimer = null;
let cues = [];
let hideTimer = null;
let downloads = {};
let catalogMsg = null;
// „Video verbessern“ (KI-Hochrechnung vorab): letzter Stand des Auftrags, Vorschau und Auswahl
let enhanceJob = null;
const enhanceUi = { status: null, preview: null, previewFor: '', opts: null, dl: null, msg: null, hideDone: false };
const zoom = { s: 1, x: 0, y: 0 };
let isWin = false;
let gpu = null; // {nvidia, rtx, name} – für „NVIDIA RTX Video“
let rtxOn = false;
let rtxFg = null; // „RTX Video + Frame-Generierung“ (experimentell), siehe rtx-fg.js
let rtxFgFailed = '';
let rtxSuspended = false; // nach wiederholten Grafikabstürzen für diese Sitzung pausiert
let glLost = false; // WebGL-Kontext verloren (Grafikprozess abgestürzt) – Video läuft solange direkt
let glLostTimer = null;
let gpuCrashAt = 0;
let mediaRetries = 0;
let nativeTry = null; // direkt abgespielt (Chromium): nach dem Start prüfen, ob Bild und Ton wirklich dekodiert werden
let ffmpegDl = null; // laufender FFmpeg-Download
let ffmpegAutoTried = false;
let sessionTick = 0;
let gpuChangedTimer = null;
let gpuDiag = null; // Treiber, Overlays, Hardware-Dekodierung (Diagnose für RTX Video)
let currentInfo = null; // ffprobe-Ergebnis des aktuellen Videos (Codec für die Diagnose)
let rvfcActive = false;
let fwStatus = null; // Windows-Firewall: {state: ok|blocked|unknown, reason}

async function refreshFirewall() {
  if (!isWin) return null;
  try { fwStatus = await flux.firewall.status(); } catch (_) { fwStatus = { state: 'unknown' }; }
  renderStart();
  if (panel === 'network') renderPanel();
  return fwStatus;
}

// ------------------------------------------------------------------ Start
// Dateien, die während des Starts geschickt werden (Doppelklick auf eine Datei, während FluxPlayer noch lädt), nicht
// verlieren: bis zum Ende von init() sammeln und dann öffnen – auch wenn ein Startschritt scheitert
let earlyFiles = [];
flux.on('open-files', (files) => { if (earlyFiles) earlyFiles.push(...files); else openPaths(files); });
(async function init() {
  // erst weiter, wenn alle Skripte geladen sind (player-ui.js, library.js, settings-ui.js …)
  if (document.readyState === 'loading') await new Promise((r) => document.addEventListener('DOMContentLoaded', r, { once: true }));
  hydrateIcons();
  S = await flux.settings.get();
  C.addEventListener('webglcontextlost', (e) => { e.preventDefault(); onGlLost(); });
  C.addEventListener('webglcontextrestored', () => onGlRestored());
  try {
    R = newRenderer();
  } catch (e) {
    R = null;
    C.hidden = true;
    showError('Grafikbeschleunigung nicht verfügbar – Video läuft ohne Frame-Generierung und Upscaler. (' + e.message + ')', '<button class="btn" data-act="relaunch">FluxPlayer neu starten</button>');
  }
  V.volume = 1;
  applySettings();
  resizeCanvas();
  new ResizeObserver(() => { resizeCanvas(); dirty = true; }).observe(stage);
  ensureRvfc();
  requestAnimationFrame(frame);
  bindEvents();
  initPlayerUi();
  initMediathek();
  if (typeof initDlna === 'function') initDlna();
  if (typeof initNas === 'function') initNas();
  if (typeof initGdrive === 'function') initGdrive();
  if (typeof initConvert === 'function') initConvert();
  initTools();
  initVpn();
  showLibrary(true);
  customList = await flux.upscalers.list();
  if (S.upscaler === 'CUSTOM') await loadCustom(); else await updateRealModel();
  devices = await flux.lan.devices();
  renderStart();
  const info = await flux.app.info();
  isWin = info.platform === 'win32';
  // nach zwei Grafikabstürzen kurz hintereinander (z. B. Treiber-Reset durch RTX Video): RTX Video bis zum Neustart pausieren
  rtxSuspended = !!S.rtxVideo && (info.gpuCrashes || 0) >= 2;
  await detectGpu();
  if (info.restore && info.restore.items && info.restore.items.length) restoreAfterCrash(info.restore);
  else if (info.pending && info.pending.length) openPaths(info.pending);
  if (S.lanEnabled) refreshFirewall();
  showControls();
})().catch((e) => console.error('Start:', e)).finally(() => {
  const waiting = earlyFiles; earlyFiles = null;
  if (waiting.length) openPaths(waiting);
});

// ------------------------------------------------------------------ Abstürze (Grafiktreiber/Oberfläche) überstehen
function newRenderer() {
  return new FluxRenderer(C, { shaders: FLUX_SHADERS, upscalers: FLUX_UPSCALERS, onError: (m) => { if (!glLost && !(R && R.gl && R.gl.isContextLost())) feedback(m, 4000); } });
}
/** Grafikprozess weg: eigene Pipeline aus, Video direkt zeigen, auf den neuen Kontext warten */
function onGlLost() {
  if (glLost) return;
  glLost = true;
  gpuCrashAt = Date.now();
  R = null;
  applyRtx(); // RTX + Frame-Gen braucht das Canvas – solange nur RTX Video
  C.hidden = true;
  feedback('Grafiktreiber wurde neu gestartet – das Video läuft weiter, die Frame-Generierung kommt gleich zurück', 3500);
  watchVideoAfterCrash();
  clearTimeout(glLostTimer);
  // kommt kein Kontext zurück: Fenster neu laden (Wiedergabe wird an derselben Stelle fortgesetzt)
  glLostTimer = setTimeout(() => { if (glLost) recoverWindow('gl'); }, 6000);
}
function onGlRestored() {
  if (!glLost) return;
  let r;
  try { r = newRenderer(); } catch (_) { return; } // bleibt beim direkten Video; der Zeitgeber lädt das Fenster neu
  R = r;
  glLost = false;
  clearTimeout(glLostTimer);
  C.hidden = false;
  applySettings();
  (S.upscaler === 'CUSTOM' ? loadCustom() : updateRealModel()).catch(() => {});
  ensureRvfc();
  dirty = true;
  feedback('Frame-Generierung wieder aktiv', 1500);
}
async function recoverWindow(reason) {
  reportSession(true);
  let ok = false;
  try { ok = await flux.app.recover(reason); } catch (_) { ok = false; }
  if (!ok) showError('Die Grafikbeschleunigung ist ausgefallen – das Video läuft ohne Frame-Generierung weiter. Ein Neustart holt sie zurück (das Video geht an derselben Stelle weiter).', '<button class="btn" data-act="relaunch">FluxPlayer neu starten</button>');
}
/** Nach einem Grafikabsturz hängt die Hardware-Dekodierung manchmal: dann das Video an derselben Stelle neu laden. */
function watchVideoAfterCrash() {
  if (!current) return;
  const t0 = V.currentTime; const wasPlaying = !V.paused; const item = current;
  setTimeout(() => {
    if (current !== item) return;
    if (V.error || (wasPlaying && !V.paused && Math.abs(V.currentTime - t0) < 0.2)) reloadMedia();
  }, 2500);
}
function reloadMedia() {
  if (!current || mediaRetries >= 2) return false;
  mediaRetries++;
  setTimeout(() => { mediaRetries = Math.max(0, mediaRetries - 1); }, 60000);
  const t = V.currentTime || 0;
  load(index, t, { exact: true, paused: V.paused && !V.error });
  feedback('Video nach einem Grafikfehler an derselben Stelle neu geladen', 2200);
  return true;
}
/** Aktueller Wiedergabestand (Liste, Position, Pause) – null bei „Video verbessern“-Vorschau */
function sessionData() {
  if (!current || current.kind === 'enhance' || current.party) return null; // Gemeinsam schauen: Runde wird neu verbunden (party.js)
  const plain = playlist.every((x) => x.kind !== 'enhance');
  const items = (plain ? playlist : [current]).map(({ src, title, kind }) => ({ src, title, kind }));
  return { items, index: plain ? index : 0, time: V.currentTime || 0, paused: V.paused };
}
/** Wiedergabestand an den Hauptprozess (für das Neuladen nach einem Absturz) */
function reportSession(force) {
  const t = performance.now();
  if (!force && t - sessionTick < 2000) return;
  sessionTick = t;
  flux.app.session(sessionData());
}
function restoreAfterCrash(r) {
  playList(r.items, Math.min(Math.max(0, r.index | 0), r.items.length - 1), r.time || 0, { exact: true, paused: !!r.paused });
  if (!R) showError('Die Grafikbeschleunigung ist nach mehreren Grafikabstürzen ausgefallen – das Video läuft ohne Frame-Generierung weiter. Ein Neustart holt sie zurück (das Video geht an derselben Stelle weiter).', '<button class="btn" data-act="relaunch">FluxPlayer neu starten</button>');
  feedback(r.reason === 'renderer' ? 'FluxPlayer war abgestürzt – an derselben Stelle fortgesetzt' : r.reason === 'relaunch' ? 'Neu gestartet – an derselben Stelle fortgesetzt' : 'Nach einem Grafikabsturz an derselben Stelle fortgesetzt', 3000);
}

function applySettings() {
  if (R) {
    R.customQuality = S.customQuality;
    R.mode = S.frameGenMode;
    R.quality = S.frameGenQuality;
    R.slowMoBoost = S.slowMoBoost;
    R.upscaler = S.upscalerEnabled && !rtxFgWanted() ? S.upscaler : 'OFF'; // mit RTX Video rechnet der Treiber hoch
    R.upscalerAuto = S.upscalerAuto;
    R.artifactMask = [0, 1, 2].includes(S.artifactMask) ? S.artifactMask : 1;
    R.deinterlace = S.deinterlace !== false;
    R.contentType = ['film', 'anime'].includes(S.upscaleContent) ? S.upscaleContent : 'auto';
    R.aiForFilm = S.upscaleAiFilm !== false;
    R.upscaleFactor = S.upscaleFactor;
    R.sharpness = S.sharpness;
    R.zoomUpscale = S.zoomUpscale;
    R.downscaleToDisplay = S.downscaleToDisplay;
  }
  $('#stats').hidden = !S.showStats;
  V.loop = S.loopMode === 'one';
  if (typeof applyTheme === 'function') applyTheme();
  updateVolume();
  applyAudioFx();
  applyRtx();
  updateChips();
  if (typeof updateVpnBadge === 'function') updateVpnBadge();
  resizeCanvas();
  dirty = true;
}

/**
 * Grafikkarte erkennen. Geht die Erkennung beim Start einmal leer aus (GPU-Prozess noch nicht bereit, Treiber-Reset),
 * gilt die zuletzt erkannte NVIDIA-Karte weiter und es wird nachgeprüft – RTX Video schaltet sich dadurch nicht aus.
 */
let gpuRetry = 0;
async function detectGpu() {
  let g = null;
  try { g = await flux.app.gpu(); } catch (_) { g = null; }
  if (g && g.nvidia) {
    gpuRetry = 0;
    if (g.name !== S.rtxGpu) setS({ rtxGpu: g.name || 'NVIDIA' });
  } else if (S.rtxGpu) {
    g = { nvidia: true, rtx: /\bRTX\b/i.test(S.rtxGpu) ? true : null, name: S.rtxGpu, remembered: true };
    if (gpuRetry < 5) setTimeout(detectGpu, 2000 * ++gpuRetry);
  }
  gpu = g;
  applySettings();
  if (panel === 'upscaler') renderPanel();
}

/** NVIDIA RTX Video: an, wenn gewählt und eine NVIDIA-Karte da ist. */
function rtxActive() { return !!(S.rtxVideo && gpu && gpu.nvidia && !rtxSuspended); }
/** Frame-Generierung zusätzlich zu RTX Video (live kodiert, experimentell) gewünscht und möglich? */
function rtxFgWanted() {
  return !!(rtxActive() && S.rtxFrameGen && S.frameGenMode !== 'OFF' && !rtxFgFailed && typeof RtxFrameGen !== 'undefined' && RtxFrameGen.supported());
}
function applyRtx() {
  const on = rtxActive();
  const fg = on && rtxFgWanted() && !!R;
  if (on === rtxOn && fg === !!rtxFg) return;
  const wasOn = rtxOn;
  rtxOn = on;
  stage.classList.toggle('rtx', on);
  document.body.classList.toggle('rtx', on);
  stage.classList.toggle('rtxfg', fg);
  if (fg && !rtxFg) {
    rtxFg = new RtxFrameGen(C, $('#rtxvideo'), {
      avcLevel: MirrorProtocol.avcLevel,
      onError: (m) => { if (glLost || (R && R.gl && R.gl.isContextLost())) return; rtxFgFailed = m; feedback('RTX + Frame-Generierung geht hier nicht: ' + m + ' – nur RTX Video', 5000); applyRtx(); if (panel) renderPanel(); }
    });
    $('#rtxvideo').hidden = false;
    clearPlacement(V);
    if (R) { R.markDiscontinuity(); R.resetContent(); }
  } else if (!fg && rtxFg) {
    rtxFg.destroy();
    rtxFg = null;
    $('#rtxvideo').hidden = true;
    if (R) { R.markDiscontinuity(); R.resetContent(); }
  }
  if (on && !gpuDiag) flux.app.gpuDiag().then((d) => { gpuDiag = d; if (panel === 'upscaler') renderPanel(); }).catch(() => {});
  if (!on && wasOn) { clearPlacement(V); if (R) { R.markDiscontinuity(); R.resetContent(); } }
  resizeCanvas();
  ensureRvfc();
}
/** Braucht es die eigene Pipeline? (RTX Video: nur mit Frame-Generierung oder solange gespiegelt wird – dort wird das Canvas gesendet) */
function pipelineNeeded() { return !rtxOn || !!rtxFg || (typeof mirror !== 'undefined' && !!mirror); }
/** Kodiergröße für RTX + Frame-Gen (Originalgröße des Videos) */
function rtxFgSize() { return V.videoWidth ? RtxFrameGen.encodeSize(V.videoWidth, V.videoHeight) : [C.width, C.height]; }

function setS(patch) {
  Object.assign(S, patch);
  flux.settings.set(patch);
  applySettings();
}

function resizeCanvas() {
  const scale = (S.renderScale || 100) / 100;
  let w = Math.max(16, Math.round(stage.clientWidth * devicePixelRatio * scale));
  let h = Math.max(16, Math.round(stage.clientHeight * devicePixelRatio * scale));
  if (rtxFg) [w, h] = rtxFgSize(); // Zwischenbilder in Originalgröße – hochrechnen macht der Treiber
  if (C.width !== w || C.height !== h) { C.width = w; C.height = h; }
  updateRect();
}

// ------------------------------------------------------------------ Medien
async function openPaths(paths) {
  const items = [];
  for (const p of paths) {
    if (/\.(m3u8?|pls)$/i.test(p) && !/^(https?|nas|gdrive):/i.test(p)) {
      for (const e of await flux.files.readPlaylist(p)) items.push(/^[a-z]+:\/\//i.test(e) ? { src: e, title: titleFromUrl(e), kind: 'url' } : { src: e, title: baseName(e), kind: 'file' });
    } else items.push({ src: p, title: baseName(p), kind: 'file' });
  }
  if (items.length === 1 && items[0].kind === 'file') {
    const sib = await flux.files.siblings(items[0].src);
    const list = sib.map((s) => ({ src: s, title: baseName(s), kind: 'file' }));
    const i = sib.indexOf(items[0].src);
    if (i >= 0) return playList(list, i);
  }
  playList(items, 0);
}

/** Abgelegte Dateien/Ordner: Ordner in der Mediathek-Ansicht hinzufügen, sonst ihre Videos abspielen */
async function openDropped(paths) {
  const r = await flux.files.expand(paths);
  if (r.dirs.length && !current && typeof startView !== 'undefined' && startView === 'library') {
    for (const d of r.dirs) await addLibraryFolder(d);
    return;
  }
  if (!r.files.length) { feedback(r.dirs.length ? 'Keine Videos in diesem Ordner' : 'Nichts zum Abspielen gefunden', 2200); return; }
  if (r.dirs.length) playList(r.files.map((f) => ({ src: f, title: baseName(f), kind: 'file' })), 0);
  else openPaths(r.files);
}

function baseName(p) { return /^nas:\/\//i.test(p) ? PlayerFeatures.nasTitle(p) : /^gdrive:\/\//i.test(p) ? PlayerFeatures.gdTitle(p) : String(p).split(/[\\/]/).pop().replace(/\.[^.]+$/, ''); }
function titleFromUrl(u) {
  try { const x = new URL(u); return decodeURIComponent(x.pathname.split('/').filter(Boolean).pop() || x.host).replace(/\.[^.]+$/, ''); } catch (_) { return u; }
}

function playList(items, i, start, opts) {
  if (!items.length) return;
  playlist = items;
  played = new Set(); // Zufallswiedergabe neu beginnen (player-ui.js)
  shuffleHistory = [];
  load(i, start, opts);
}

async function load(i, startPos, opts = {}) {
  if (i < 0 || i >= playlist.length) return;
  savePosition();
  index = i;
  current = playlist[i];
  hideError();
  showLibrary(false);
  resetMediaState();
  $('#loading').hidden = false;
  $('#title').textContent = current.title;
  flux.window.title(current.title);
  zoom.s = 1; zoom.x = 0; zoom.y = 0;
  if (hls) { hls.destroy(); hls = null; updateQualityChip(); }
  stopStream();
  if (R) { R.markDiscontinuity(); R.resetContent(); }
  const seq = ++loadSeq;
  currentInfo = null;
  // „Web-Videos nur mit VPN“ (vpn.js)
  if (!(await vpnAllowsLoad(current, startPos))) return;
  if (seq !== loadSeq) return;
  let url = current.src;
  let compat = null;
  nativeTry = null;
  try {
    if (compatSource(current, opts.forceCompat)) {
      // Medienserver im Heimnetz und Links: wie eine Datei behandeln (FFmpeg liest die Adresse direkt), Endung aus dem Dateityp
      const isUrl = current.kind === 'url' && !current.dlna;
      compat = await compatPlan(current.src, current.dlna ? PlayerFeatures.dlnaNameFor(current.mime, current.src) : isUrl ? urlPath(current.src) : undefined,
        { force: !!opts.forceCompat, sniff: !isUrl, url: isUrl });
      currentInfo = compat.info;
      if (seq !== loadSeq) return;
      if (compat.plan.mode === 'failed' || compat.plan.mode === 'needs-ffmpeg' && mediaStatus.available) {
        return showError((isUrl ? 'Die Adresse' : 'Die Datei') + ' kann weder direkt noch über den Kompatibilitätsmodus geöffnet werden' + (compat.probeError ? ': ' + compat.probeError : '.'));
      }
      if (compat.plan.mode === 'needs-ffmpeg') return showNeedsFfmpeg(compat.plan.reason);
      if (compat.plan.mode === 'native') url = current.kind === 'file' ? await flux.files.url(current.src) : current.src;
      else compat.plan.audioIndex = audioIndexFor(current.src, opts); // gewählte Tonspur (FFmpeg wandelt nur eine um)
    }
  } catch (e) { return showError('Datei kann nicht geöffnet werden: ' + e.message); }
  if (seq !== loadSeq) return;
  const resume = startPos !== undefined ? startPos : (S.resume ? (S.positions || {})[current.src] || 0 : 0);
  if (current.kind === 'enhance') {
    // Vorschau von „Video verbessern“: fertige Abschnitte, während der Rest noch rechnet
    try {
      stream = new EnhanceStream(V, current.job, flux.enhance, (m) => showError(m), (m) => feedback(m, 2200));
      stream.base = null;
      await stream.start(startPos || 0);
      if (seq !== loadSeq) return;
      feedback('Vorschau – der Rest wird noch berechnet', 2400);
    } catch (e) { return showError('Vorschau fehlgeschlagen: ' + e.message); }
  } else if (compat && compat.plan.mode !== 'native') {
    // Kompatibilitätsmodus: FFmpeg wandelt beim Abspielen um (Spulen startet ab der Zielstelle neu)
    try {
      const base = await flux.media.open(current.src, compat.plan);
      if (seq !== loadSeq) { flux.media.close(base); return; }
      stream = new TranscodeStream(V, base, compat.info, compat.plan, (m) => showError(m));
      stream.base = base;
      await stream.start(0);
      const fps = compat.info && compat.info.video && compat.info.video.fps;
      feedback(compat.plan.deinterlace ? 'Zeilensprung erkannt: Halbbilder werden getrennt' + (fps ? ` (${Math.round(fps * 2)} Bilder/s)` : '')
        : 'Kompatibilitätsmodus: ' + (compat.plan.mode === 'remux' ? 'Video unverändert, Ton/Container umgewandelt'
          : compat.plan.mode === 'audio' ? 'Ton umgewandelt' : 'wird beim Abspielen umgewandelt'), 2600);
    } catch (e) { return showError('Kompatibilitätsmodus fehlgeschlagen: ' + e.message); }
  } else if (/\.m3u8(\?|$)/i.test(url) && window.Hls && Hls.isSupported()) {
    hls = new Hls({ enableWorker: true });
    hls.on(Hls.Events.ERROR, (_e, d) => { if (d.fatal) showError('Stream-Fehler: ' + (d.details || d.type)); });
    // Qualitäts-Schnellwahl in der Steuerleiste (nur bei mehreren Auflösungen)
    for (const ev of [Hls.Events.MANIFEST_PARSED, Hls.Events.LEVEL_SWITCHED, Hls.Events.LEVELS_UPDATED]) hls.on(ev, () => { updateQualityChip(); if (panel === 'quality') renderPanel(); });
    hls.loadSource(url);
    hls.attachMedia(V);
  } else {
    V.src = url;
    // direkt abgespielt: Kann Chromium Bild und Ton wirklich dekodieren? (sonst Kompatibilitätsmodus, siehe checkNativeDecode)
    if (current.kind === 'file' || current.kind === 'url') nativeTry = { seq, info: compat && compat.info, forced: !!opts.forceCompat };
  }
  V.playbackRate = S.keepSpeed === false ? (S.defaultSpeed || 1) : (S.lastSpeed || 1);
  V.addEventListener('loadedmetadata', () => {
    if (current.kind !== 'enhance' && isFinite(V.duration) && (opts.exact ? resume > 0.05 && resume < V.duration : resume > 1 && resume < V.duration - 5)) {
      V.currentTime = resume;
      if (!opts.exact) toast('Fortgesetzt bei ' + fmtTime(resume), { label: 'Von vorn', act: 'restart', ms: 6000 });
    }
    updateRect();
    onMediaReady(seq, opts);
  }, { once: true });
  ensureAudio();
  if (opts.paused) V.pause(); else V.play().catch(() => {});
  addRecent(current);
  if (panel) renderPanel();
}

/**
 * Direkt abspielen, umverpacken oder umwandeln? Mit FFmpeg entscheidet ffprobe, ohne FFmpeg die Codec-Kennungen aus
 * dem Dateikopf (o.sniff). o.force: nie direkt (Chromium hat es versucht und kann es nicht), o.url: Link statt Datei.
 */
async function compatPlan(file, nameHint, o = {}) {
  if (!mediaStatus || !mediaStatus.available) mediaStatus = await flux.media.status();
  let info = null;
  let probeError = '';
  if (mediaStatus.available) {
    try { info = await flux.media.probe(file, { deinterlace: S.deinterlace !== false }); } catch (e) { info = null; probeError = shortError(e); }
  }
  let sniff = null;
  if (!mediaStatus.available && o.sniff) { try { sniff = await flux.media.sniff(file); } catch (_) { sniff = null; } }
  const canPlay = (m) => !!(window.MediaSource && MediaSource.isTypeSupported(m));
  let plan = TranscodePlan.plan(info, nameHint || file, canPlay, { deinterlace: S.deinterlace !== false, force: !!o.force, sniff });
  // FFmpeg kann den Link nicht lesen (z. B. Anmeldung/Kopfzeilen nötig): erst direkt versuchen
  if (!info && mediaStatus.available && o.url) plan = o.force ? { mode: 'failed' } : { mode: 'native' };
  else if (!info && o.force) plan = { mode: mediaStatus.available ? 'failed' : 'needs-ffmpeg' };
  return { info, plan, probeError };
}
/** Letzte aussagekräftige Zeile einer FFmpeg-/IPC-Fehlermeldung */
function shortError(e) {
  const lines = String((e && e.message) || e || '').replace(/^Error invoking remote method '[^']+': (Error: )?/, '').split('\n').map((x) => x.trim()).filter(Boolean);
  const last = lines.filter((x) => !/^Command failed/.test(x)).pop() || lines.pop() || '';
  return last.replace(/^\[[^\]]+\]\s*/, '').replace(/^(https?|file):\/\/\S+:\s*/, '').slice(0, 160);
}
/** Pfad einer Adresse (ohne ?…/#…) – für die Dateiendung */
function urlPath(src) {
  try { return decodeURIComponent(new URL(src).pathname); } catch (_) { return String(src || '').replace(/[?#].*$/, ''); }
}
/** Diese Quelle zuerst mit FFmpeg prüfen? Dateien, NAS, Medienserver immer; Links nur, wenn Chromium sie sicher nicht kann */
const FFMPEG_SCHEMES = /^(rtsps?|rtmp[est]?|mms[ht]?|srt|udp|rtp|ftp):/i;
function compatSource(item, force) {
  if (!item) return false;
  if (item.kind === 'file' || item.dlna) return true;
  if (item.kind !== 'url') return false;
  if (force || FFMPEG_SCHEMES.test(item.src)) return true;
  const e = TranscodePlan.extOf(urlPath(item.src));
  return /^https?:/i.test(item.src) && TranscodePlan.FFMPEG_EXT.includes(e);
}

/**
 * Direkt abgespielt, aber Chromium kann eine Spur nicht dekodieren: Dann bleibt das Bild schwarz oder der Ton stumm –
 * ohne Fehlermeldung. Nach gut einer Sekunde prüfen und in den Kompatibilitätsmodus wechseln (bzw. FFmpeg anbieten).
 */
async function checkNativeDecode() {
  const nt = nativeTry;
  if (!nt || nt.seq !== loadSeq || V.currentTime < 1.2 || stream) return;
  nativeTry = null;
  const item = current;
  const ext = TranscodePlan.extOf(item.kind === 'url' ? urlPath(item.src) : item.src);
  const noPicture = () => V.videoWidth === 0;
  const noSound = () => typeof V.webkitAudioDecodedByteCount === 'number' && V.webkitAudioDecodedByteCount === 0;
  let info = nt.info;
  if (!info && (noPicture() || noSound())) {
    // Link oder Datei ohne Prüfung: jetzt nachsehen, welche Spuren es gibt (FFmpeg) bzw. welche Codecs (Dateikopf)
    if (mediaStatus && mediaStatus.available) {
      try { info = await flux.media.probe(item.src, { deinterlace: false }); } catch (_) { info = null; }
    } else {
      let bad = [];
      try { bad = TranscodePlan.blocking(await flux.media.sniff(item.src), (m) => !!(window.MediaSource && MediaSource.isTypeSupported(m))); } catch (_) { bad = []; }
      if (nt.seq !== loadSeq) return;
      if (bad.length) {
        V.pause();
        showNeedsFfmpeg(TranscodePlan.describe(bad));
        return;
      }
    }
    if (nt.seq !== loadSeq) return;
  }
  // ohne Angaben: Video-Endungen (nicht WebM/OGG – die gibt es oft auch nur mit Ton)
  const wantsPicture = info ? !!info.video : ['mp4', 'm4v', 'mov', 'mkv', 'ogv', '3gp', '3g2'].includes(ext);
  const picture = wantsPicture && noPicture();
  const sound = !!(info && info.audio) && noSound();
  if (picture || sound) nativeFailed(picture ? (sound ? 'both' : 'picture') : 'sound', nt);
}
const NATIVE_FAIL_TEXT = {
  picture: ['Das Bild kann der eingebaute Player nicht dekodieren', 'Das Bild dieses Videos hat ein Format, das der eingebaute Player nicht dekodiert (es bliebe schwarz).'],
  sound: ['Den Ton kann der eingebaute Player nicht dekodieren', 'Der Ton dieses Videos hat ein Format, das der eingebaute Player nicht dekodiert (es bliebe stumm).'],
  both: ['Bild und Ton kann der eingebaute Player nicht dekodieren', 'Bild und Ton dieses Videos haben Formate, die der eingebaute Player nicht dekodiert.']
};
/** Chromium kann die Quelle nicht (vollständig) abspielen: mit FFmpeg umwandeln, sonst FFmpeg anbieten */
function nativeFailed(what, nt) {
  nativeTry = null;
  const pos = V.currentTime > 1.5 ? V.currentTime : 0;
  const t = NATIVE_FAIL_TEXT[what];
  if (mediaStatus && mediaStatus.available && !(nt && nt.forced)) {
    feedback((t ? t[0] : 'Format wird nicht direkt unterstützt') + ' – Kompatibilitätsmodus', 2600);
    load(index, pos, { exact: true, forceCompat: true });
    return;
  }
  V.pause();
  if (t) { showNeedsFfmpeg('', t[1]); return; }
  // Fehler beim Öffnen: welcher Codec? (Dateikopf)
  const item = current;
  showNeedsFfmpeg('');
  flux.media.sniff(item.src).then((found) => {
    const bad = TranscodePlan.blocking(found, (m) => !!(window.MediaSource && MediaSource.isTypeSupported(m)));
    if (bad.length && current === item && !$('#error').hidden && !ffmpegDl) showNeedsFfmpeg(TranscodePlan.describe(bad));
  }).catch(() => {});
}

function stopStream() {
  if (!stream) return;
  const s = stream;
  stream = null;
  s.destroy();
  flux.media.close(s.base);
}

/**
 * Ohne FFmpeg nicht abspielbar: klar sagen, was fehlt. reason: z. B. „Video im Format HEVC (H.265)“.
 * Unter Windows wird FFmpeg dann einmalig automatisch geladen (Einstellung „FFmpeg bei Bedarf automatisch laden“).
 */
function showNeedsFfmpeg(reason, sentence) {
  const ext = TranscodePlan.extOf(current.kind === 'url' ? urlPath(current.src) : current.src).toUpperCase();
  const what = sentence || (reason ? `Diese Datei enthält ${reason} – das kann der eingebaute Player nicht abspielen.`
    : ext ? `„${ext}“ kann der eingebaute Player nicht abspielen.` : 'Dieses Format kann der eingebaute Player nicht abspielen.');
  const txt = what + ' Mit dem Kompatibilitätsmodus (FFmpeg) läuft praktisch jedes Format: AVI, WMV, FLV, MPEG, TS, VOB, RMVB, HEVC, ProRes, DivX/Xvid, Ton wie AC3, DTS, TrueHD …';
  const can = mediaStatus && mediaStatus.canDownload;
  if (can && (ffmpegDl || S.ffmpegAuto !== false && !ffmpegAutoTried)) {
    ffmpegAutoTried = true;
    showError(txt);
    downloadFfmpeg(txt);
    return;
  }
  showError(txt + (can ? ' Einmalig ca. 90 MB von GitHub laden (FFmpeg-Builds von BtbN, GPL).' : ''),
    can ? '<button class="btn primary" data-act="ffmpeg-download">FFmpeg laden</button>' : '');
}

/** FFmpeg laden (einmalig) und danach das Video, das darauf gewartet hat, abspielen. */
async function downloadFfmpeg(why) {
  const item = current;
  const head = why ? why + '\n\n' : '';
  const off = flux.on('media:download-progress', (p) => { if (current === item && !$('#error').hidden) $('#error .err-text').textContent = head + `Kompatibilitätsmodus wird eingerichtet (FFmpeg, einmalig ca. 90 MB) … ${Math.round(p * 100)} %`; });
  $('#error .err-extra').innerHTML = '';
  $('#error .err-text').textContent = head + 'Kompatibilitätsmodus wird eingerichtet (FFmpeg, einmalig ca. 90 MB) …';
  if (!ffmpegDl) ffmpegDl = flux.media.download().finally(() => { ffmpegDl = null; });
  try {
    mediaStatus = await ffmpegDl;
    if (typeof off === 'function') off();
    feedback('Kompatibilitätsmodus bereit', 1800);
    if (current && current === item) { hideError(); load(index); }
  } catch (e) {
    if (typeof off === 'function') off();
    if (current === item) {
      showError('FFmpeg konnte nicht geladen werden: ' + shortError(e) + ' – bitte Internetverbindung prüfen und erneut versuchen.',
        '<button class="btn primary" data-act="ffmpeg-download">Erneut versuchen</button>');
    }
  }
}

function addRecent(item) {
  if (item.kind === 'enhance' || S.history === false) return; // Vorschau während der Berechnung
  // FluxLink-Adressen sind kurzlebig – außer „Weiterschauen“ von einem gekoppelten Gerät (Adresse wird beim Öffnen erneuert)
  if (item.kind === 'url' && !item.dlna && !item.remote && /\/(cast|media)\//.test(item.src)) return;
  const recent = (S.recent || []).filter((r) => r.src !== item.src);
  recent.unshift({ src: item.src, title: item.title, kind: item.kind, ...(item.syncKey ? { syncKey: item.syncKey } : {}), ...(item.remote ? { remote: item.remote } : {}), ...(item.dlna ? { dlna: true, mime: item.mime || '', sub: item.sub || '', server: item.server || '' } : {}) });
  setS({ recent: recent.slice(0, 15) });
}

function savePosition() {
  if (!current || current.kind === 'enhance' || current.party || !isFinite(V.duration)) return;
  noteProgress(); // Vorschaubild, Dauer, „fertig gesehen“ (player-ui.js)
  if (V.duration < 60) return;
  const pos = (V.currentTime > V.duration - 10) ? 0 : V.currentTime;
  const positions = { ...(S.positions || {}) };
  if (pos > 5) positions[current.src] = Math.round(pos); else delete positions[current.src];
  const keys = Object.keys(positions);
  if (keys.length > 200) delete positions[keys[0]];
  S.positions = positions;
  // Zeitpunkt für den Abgleich mit gekoppelten Geräten (neuere Position gewinnt)
  const posAt = { ...(S.posAt || {}) };
  delete posAt[current.src];
  posAt[current.src] = Date.now();
  S.posAt = PlayerFeatures.pruneMap(posAt, 200);
  flux.settings.set({ positions, posAt: S.posAt });
}


// ------------------------------------------------------------------ Bild & Takt
function onVideoFrame(_now, meta) {
  // RTX Video: keine Bild-Rückrufe, solange die eigene Pipeline ruht (das Video soll unberührt als Overlay laufen)
  if (!pipelineNeeded()) { rvfcActive = false; return; }
  if (R && V.videoWidth) {
    R.setVideoSize(V.videoWidth, V.videoHeight);
    R.ingest(V, meta.mediaTime);
  }
  dirty = true;
  V.requestVideoFrameCallback(onVideoFrame);
}
function ensureRvfc() {
  if (rvfcActive || !('requestVideoFrameCallback' in V) || !pipelineNeeded()) return;
  rvfcActive = true;
  V.requestVideoFrameCallback(onVideoFrame);
}

function frame(now) {
  requestAnimationFrame(frame);
  const playing = !V.paused && !V.ended && V.readyState >= 2;
  if (!R || !pipelineNeeded()) { updateAudio(playing); return updateUi(); }
  if (rtxFg) {
    rtxFg.setPlaying(!V.paused && !V.ended); // kurzes Nachladen (readyState) ist keine Pause
    if (V.videoWidth) {
      const [ew, eh] = rtxFgSize();
      if (C.width !== ew || C.height !== eh) resizeCanvas();
      rtxFg.ensure(ew, eh, Math.round(Math.min(240, Math.max(24, 1000 / (R.vsyncMs || 16.7)))));
    }
  }
  if (!rvfcActive) ensureRvfc();
  if (!playing && !dirty) {
    // Spiegelung: auch bei Pause zwei Bilder pro Sekunde (spät verbundene Empfänger, Standbild bleibt aktuell)
    if (typeof mirror !== 'undefined' && mirror && now - mirror.last > 500) dirty = true; else { updateUi(); return; } // Zeit/Untertitel auch in der Pause (max. 5×/s)
  }
  if (S.fpsCap > 0 && playing && now - lastRender < 1000 / S.fpsCap - 2) return;
  lastRender = now;
  dirty = false;
  R.render(V.currentTime, playing, V.playbackRate, now);
  if (rtxFg) rtxFg.capture(now, playing);
  if (typeof mirrorCapture === 'function') mirrorCapture(now);
  updateAudio(playing);
  updateUi();
}

window.markDirty = () => { dirty = true; };

let uiTick = 0;
function updateUi() {
  reportSession(false);
  const t = performance.now();
  if (t - uiTick < 200) return;
  uiTick = t;
  updateSeekUi();
  setIcon($('#play'), V.paused ? 'play' : 'pause');
  showCue();
  tickFeatures();
  if (S.showStats && rtxOn && !rtxFg) {
    const q = V.getVideoPlaybackQuality ? V.getVideoPlaybackQuality() : null;
    $('#stats').textContent = [`NVIDIA RTX Video: Video direkt angezeigt (${V.videoWidth}×${V.videoHeight} → ${Math.round(V.getBoundingClientRect().width * devicePixelRatio)}×${Math.round(V.getBoundingClientRect().height * devicePixelRatio)})`,
      'Hochrechnen übernimmt der NVIDIA-Treiber (Status in der NVIDIA App bzw. Systemsteuerung)',
      q ? `Bilder: ${q.totalVideoFrames} · ausgelassen ${q.droppedVideoFrames}` : ''].filter(Boolean).join('\n');
  } else if (S.showStats && R) {
    const s = R.stats;
    $('#stats').textContent = [
      `Quelle ${s.source || '–'} · ${(s.srcFps || 0).toFixed(1)} fps  →  Ausgabe ${(s.outFps || 0).toFixed(0)} fps (${s.vsyncHz || '–'} Hz)`,
      `Frame-Gen: ${s.active || '–'} · ${s.generatedPct || 0} % generiert · ${s.quality || ''}${s.boosted ? ' (Zeitlupen-Boost)' : ''}`,
      `Bild ${s.frame || '–'} · Fluss ${s.flow || '–'} · Verzögerung ${s.lagMs || 0} ms`,
      `Upscaler: ${s.upscaler || '–'}`,
      stream && stream.plan.deinterlace ? 'Zeilensprung: FFmpeg trennt die Halbbilder' : R.deinterlace && R.deinterlaceState().on ? 'Zeilensprung: Halbbilder getrennt' : '',
      rtxFg ? rtxFgStats() : R.upscaleInfo
    ].filter(Boolean).join('\n');
  }
}

function rtxFgStats() {
  const x = rtxFg.stats();
  if (x.state !== 'ready') return 'RTX + Frame-Gen: ' + (x.state === 'starting' ? 'startet …' : x.state);
  return `RTX + Frame-Gen: ${x.size[0]}×${x.size[1]} live kodiert (${x.codec}, ${x.hardware ? 'Hardware' : 'Software'}) · ${x.fps} fps · ${x.mbps.toFixed(1)} Mbit/s · ` +
    `Verzögerung ${x.delayMs} ms (Ton angeglichen)` + (x.skipped ? ` · ${x.skipped} ausgelassen` : '') + '\nHochrechnen übernimmt der NVIDIA-Treiber (RTX Video)';
}

// ------------------------------------------------------------------ Ton: Angleichung an die Bildverzögerung, Equalizer, Nachtmodus, Pegel
// Video -> Verzögerung -> 10-Band-EQ -> Kompressor (Nachtmodus) -> Pegelangleich -> Lautstärke -> Ausgabe
let actx = null;
let delayNode = null;
let gainNode = null;
let eqNodes = [];
let compNode = null;
let agcNode = null;
let analyser = null;
let agcBuf = null;
let agcValue = 1;
let agcTick = 0;
let dialogFx = null;
// aktuelles Ausgabegerät (für den Ton-Versatz je Gerät, z. B. Bluetooth-Kopfhörer)
let audioOut = { key: '', label: '' };
async function refreshAudioOut() {
  try {
    const list = await navigator.mediaDevices.enumerateDevices();
    const outs = list.filter((d) => d.kind === 'audiooutput');
    const d = outs.find((x) => x.deviceId === 'default') || outs[0];
    const label = d ? d.label || '' : '';
    const key = AudioFx.deviceKey(label);
    if (key !== audioOut.key) {
      audioOut = { key, label: key };
      if (typeof onAudioOutChanged === 'function') onAudioOutChanged(audioOut);
    }
  } catch (_) { /* keine Geräteliste: allgemeiner Versatz */ }
}
if (navigator.mediaDevices) {
  navigator.mediaDevices.addEventListener('devicechange', () => refreshAudioOut());
  refreshAudioOut();
}
/** Ton-Versatz (ms) für das aktuelle Ausgabegerät */
function currentAudioDelay() { return AudioFx.delayFor(S.audioDelays, audioOut.key, S.audioDelayMs); }
/** Kopfhörer an/ab: gemerkten Versatz anwenden und kurz anzeigen */
function onAudioOutChanged(out) {
  if (!S || !out.key) return;
  const ms = currentAudioDelay();
  if (ms && current) feedback(`${out.key}: Ton-Versatz ${ms > 0 ? '+' : ''}${ms} ms`, 2200);
  if (panel) renderPanel();
}

// Testsignal für den Ton-Versatz: jede Sekunde ein Piepton und ein Lichtblitz – so verschoben, wie das Video es wäre.
// Den Regler so stellen, dass beides gleichzeitig ankommt.
let avTest = null;
function avTestOn() { return !!avTest; }
function toggleAvTest() {
  if (avTest) { avTest.stop(); avTest = null; return; }
  ensureAudio();
  if (!actx) { feedback('Ton nicht verfügbar', 1500); return; }
  if (!V.paused) V.pause();
  const t0 = actx.currentTime + 0.3;
  let nextBeep = 0;
  let raf = 0;
  const loop = () => {
    raf = requestAnimationFrame(loop);
    const off = AudioFx.split(currentAudioDelay());
    // Pieptöne vorausplanen (Ton-Teil des Versatzes wirkt wie die Verzögerung im Video-Ton)
    while (t0 + nextBeep + off.audio < actx.currentTime + 0.5) {
      const at = t0 + nextBeep + off.audio;
      if (at >= actx.currentTime) {
        const o = actx.createOscillator(); const g = actx.createGain();
        o.frequency.value = 1000; g.gain.value = 0;
        g.gain.setValueAtTime(0.5, at); g.gain.setValueAtTime(0, at + 0.06);
        o.connect(g).connect(actx.destination); o.start(at); o.stop(at + 0.08);
      }
      nextBeep += 1;
    }
    // Blitz: Kontextzeit -> Bildschirmzeit, Bild-Teil des Versatzes wirkt wie die Bildverzögerung
    const ts = actx.getOutputTimestamp ? actx.getOutputTimestamp() : null;
    const ctxNow = ts && ts.contextTime ? ts.contextTime + (performance.now() - ts.performanceTime) / 1000 : actx.currentTime;
    const ph = (ctxNow - t0 - off.video) % 1;
    const dot = document.getElementById('av-dot'); // steht im Einstellungs-Abschnitt „Synchronität“
    if (dot) dot.classList.toggle('on', ph >= 0 && ph < 0.06);
  };
  loop();
  avTest = { stop: () => cancelAnimationFrame(raf) };
}
function ensureAudio() {
  if (actx) { if (actx.state === 'suspended') actx.resume(); return; }
  try {
    actx = new AudioContext();
    const src = actx.createMediaElementSource(V);
    delayNode = actx.createDelay(3);
    eqNodes = PlayerFeatures.EQ_BANDS.map((f, i, all) => {
      const b = actx.createBiquadFilter();
      b.type = i === 0 ? 'lowshelf' : i === all.length - 1 ? 'highshelf' : 'peaking';
      b.frequency.value = f;
      b.Q.value = 1.1;
      b.gain.value = 0;
      return b;
    });
    compNode = actx.createDynamicsCompressor();
    agcNode = actx.createGain();
    gainNode = actx.createGain();
    analyser = actx.createAnalyser();
    analyser.fftSize = 2048;
    agcBuf = new Float32Array(analyser.fftSize);
    dialogFx = AudioFx.createDialogStage(actx);
    src.connect(delayNode).connect(dialogFx.input);
    let n = dialogFx.output;
    for (const b of eqNodes) n = n.connect(b);
    n.connect(compNode).connect(agcNode).connect(gainNode).connect(actx.destination);
    delayNode.connect(analyser); // Pegel vor EQ und Kompressor messen
    applyAudioFx();
    updateVolume();
  } catch (_) { actx = null; }
}
/** Equalizer und Nachtmodus übernehmen (wirkt sofort) */
function applyAudioFx() {
  if (!actx) return;
  const g = PlayerFeatures.eqGains(S.eqOn ? S.eqGains : null);
  eqNodes.forEach((b, i) => b.gain.setTargetAtTime(g[i], actx.currentTime, 0.03));
  if (dialogFx && dialogFx.level !== (S.dialog || 'off')) dialogFx.set(S.dialog || 'off');
  // Nachtmodus: laute Stellen stark zusammendrücken, der Kompressor hebt den Rest automatisch an; aus = durchlässig
  const night = !!S.nightMode;
  compNode.threshold.value = night ? -34 : 0;
  compNode.knee.value = night ? 16 : 0;
  compNode.ratio.value = night ? 6 : 1;
  compNode.attack.value = 0.004;
  compNode.release.value = 0.3;
  if (!S.normalize) { agcValue = 1; agcNode.gain.setTargetAtTime(1, actx.currentTime, 0.05); }
}
function updateAudio(playing) {
  const rate = V.playbackRate || 1;
  // eigener Ton-Versatz (je Ausgabegerät): positiv verzögert den Ton, negativ das Bild (Bluetooth) – in Medienzeit
  const off = AudioFx.split(currentAudioDelay());
  if (R) R.videoDelay = pipelineNeeded() ? off.video * rate : 0;
  if (!actx || !delayNode) return;
  let target = 0;
  if (S.audioSync && R && R.mode !== 'OFF' && (!rtxOn || rtxFg) && playing && rate >= 0.25) target = Math.min(2.5, R.lag() / rate + (rtxFg ? rtxFg.delay() : 0));
  target = Math.max(0, Math.min(2.95, target + off.audio));
  if (Math.abs(delayNode.delayTime.value - target) > 0.004) delayNode.delayTime.setTargetAtTime(target, actx.currentTime, 0.05);
  const g = (S.muted ? 0 : (S.volume ?? 1)) * (rate < 0.1 ? 0 : 1) * sleepFade();
  if (Math.abs(gainNode.gain.value - g) > 0.001) gainNode.gain.setTargetAtTime(g, actx.currentTime, 0.02);
  // Lautstärke angleichen: Pegel messen und langsam nachregeln
  const now = performance.now();
  if (S.normalize && playing && now - agcTick > 200) {
    const dt = agcTick ? Math.min(1, (now - agcTick) / 1000) : 0.2;
    agcTick = now;
    analyser.getFloatTimeDomainData(agcBuf);
    let sum = 0;
    for (let i = 0; i < agcBuf.length; i++) sum += agcBuf[i] * agcBuf[i];
    const db = 10 * Math.log10(sum / agcBuf.length + 1e-12);
    agcValue = PlayerFeatures.agcGain(agcValue, db, dt);
    agcNode.gain.setTargetAtTime(agcValue, actx.currentTime, 0.1);
  }
}
function updateVolume() {
  const vol = S.volume ?? 1;
  $('#volume').max = String(S.volumeMax || 200);
  $('#volume').value = Math.round(vol * 100);
  setIcon($('#mute'), S.muted || vol === 0 ? 'volOff' : vol < 0.5 ? 'volLow' : 'vol');
  $('#mute').title = `Ton (M) – ${S.muted ? 'stumm' : Math.round(vol * 100) + ' %'} · Mausrad = Lautstärke`;
  if (!actx) V.volume = Math.min(1, S.muted ? 0 : vol);
}

// ------------------------------------------------------------------ Zoom & Seitenverhältnis
function baseRect() {
  const W = stage.clientWidth || 1; const H = stage.clientHeight || 1;
  const vw = V.videoWidth || 16; const vh = V.videoHeight || 9;
  const aspect = S.aspect === 'CUSTOM' ? S.aspectCustom : (D.aspects.find((a) => a.id === S.aspect) || {}).ratio;
  let a = aspect || vw / vh;
  let w; let h;
  switch (S.aspect) {
    case 'STRETCH': w = W; h = H; break;
    case 'FILL': if (W / H > a) { w = W; h = W / a; } else { h = H; w = H * a; } break;
    case 'ORIGINAL': w = vw / devicePixelRatio; h = vh / devicePixelRatio; break;
    default: if (W / H > a) { h = H; w = H * a; } else { w = W; h = W / a; }
  }
  return [(W - w) / 2 / W, (H - h) / 2 / H, (W + w) / 2 / W, (H + h) / 2 / H];
}
function updateRect() {
  const b = baseRect();
  const s = zoom.s;
  const r = [0.5 + (b[0] - 0.5) * s + zoom.x, 0.5 + (b[1] - 0.5) * s + zoom.y, 0.5 + (b[2] - 0.5) * s + zoom.x, 0.5 + (b[3] - 0.5) * s + zoom.y];
  if (rtxOn) placeOverlay(rtxFg ? $('#rtxvideo') : V, r);
  if (!R) return;
  R.displayRect = rtxFg ? [0, 0, 1, 1] : r;
  $('#chip-zoom').textContent = Math.round(s * 100) + ' %';
  dirty = true;
}
/**
 * RTX Video: das Video-Element selbst platzieren (Seitenverhältnis, Zoom, Verschieben) – keine CSS-Filter, damit es als
 * Overlay läuft. Gezoomt wird über einen Ausschnitt (object-view-box), das Element ist nie größer als das Fenster:
 * bei 400 % war es sonst 16-mal so groß wie der Bildschirm, und das riesige Overlay brachte den Grafiktreiber zum Absturz.
 */
function placeOverlay(el, r) {
  const x0 = Math.max(0, r[0]); const y0 = Math.max(0, r[1]); const x1 = Math.min(1, r[2]); const y1 = Math.min(1, r[3]);
  const w = r[2] - r[0]; const h = r[3] - r[1];
  if (x1 - x0 < 1e-4 || y1 - y0 < 1e-4 || w <= 0 || h <= 0) { el.style.width = el.style.height = '0'; return; }
  el.style.left = (x0 * 100) + '%'; el.style.top = (y0 * 100) + '%';
  el.style.width = ((x1 - x0) * 100) + '%'; el.style.height = ((y1 - y0) * 100) + '%';
  const inset = [(y0 - r[1]) / h, (r[2] - x1) / w, (r[3] - y1) / h, (x0 - r[0]) / w];
  if (inset.some((v) => v > 1e-5)) el.style.setProperty('object-view-box', 'inset(' + inset.map((v) => (Math.max(0, v) * 100).toFixed(4) + '%').join(' ') + ')');
  else el.style.removeProperty('object-view-box');
}
function clearPlacement(el) {
  for (const k of ['left', 'top', 'width', 'height']) el.style[k] = '';
  el.style.removeProperty('object-view-box');
}
function zoomAt(f, px, py) {
  const s2 = Math.min(10, Math.max(0.25, zoom.s * f));
  f = s2 / zoom.s;
  zoom.x = px + (0.5 + zoom.x - px) * f - 0.5;
  zoom.y = py + (0.5 + zoom.y - py) * f - 0.5;
  zoom.s = s2;
  if (zoom.s <= 1.0001) { zoom.x = 0; zoom.y = 0; }
  clampPan();
  updateRect();
  feedback('Zoom ' + Math.round(zoom.s * 100) + ' %', 700);
}
function clampPan() {
  const b = baseRect();
  const halfW = (b[2] - b[0]) * zoom.s / 2; const halfH = (b[3] - b[1]) * zoom.s / 2;
  const mx = Math.max(0, halfW - 0.5); const my = Math.max(0, halfH - 0.5);
  zoom.x = Math.min(mx, Math.max(-mx, zoom.x));
  zoom.y = Math.min(my, Math.max(-my, zoom.y));
}
function resetZoom() { zoom.s = 1; zoom.x = 0; zoom.y = 0; updateRect(); }

// ------------------------------------------------------------------ Bedienung
let seeking = false;
function bindEvents() {
  document.addEventListener('click', onAction);
  document.addEventListener('contextmenu', (e) => {
    if (e.target.closest('#chip-up')) { e.preventDefault(); openPanel('upscaler'); return; }
    // Rechtsklick aufs Video: Schnellmenü
    if (current && S.rightClickMenu !== false && isVideoSurface(e.target)) { e.preventDefault(); if (panel === 'menu') closePanel(); else openPanel('menu'); }
  });
  $('#url-form').addEventListener('submit', (e) => {
    e.preventDefault();
    const u = $('#url-input').value.trim();
    // Einladung zu „Gemeinsam schauen“
    if (u && typeof partyJoin === 'function' && PartyProtocol.parseInvite(u)) { $('#url-input').value = ''; partyJoin(u); return; }
    // Google-Drive-Freigabelink: über Drive öffnen (Spulen, Name, Untertitel) statt als Webseite
    if (u && typeof gdOpenLink === 'function' && /^(https?:\/\/)?(drive|docs)\.google\.com\/|^https?:\/\/drive\.usercontent\.google\.com\//i.test(u)) { gdOpenLink(u); return; }
    if (u) playList([{ src: u, title: titleFromUrl(u), kind: 'url' }], 0);
  });
  $('#volume').addEventListener('input', (e) => setS({ volume: e.target.value / 100, muted: false }));
  V.addEventListener('seeking', () => { if (R) R.markDiscontinuity(); dirty = true; });
  V.addEventListener('waiting', () => { $('#loading').hidden = false; });
  V.addEventListener('playing', () => { $('#loading').hidden = true; flux.window.keepAwake(true); showControls(); });
  V.addEventListener('canplay', () => { $('#loading').hidden = true; });
  V.addEventListener('pause', () => { flux.window.keepAwake(false); showControls(); savePosition(); dirty = true; });
  // Wiedergabestand sofort melden (für das Fortsetzen nach einem Absturz)
  for (const ev of ['loadeddata', 'play', 'pause', 'seeked']) V.addEventListener(ev, () => reportSession(true));
  V.addEventListener('ended', () => { savePosition(); onEnded(); });
  V.addEventListener('ratechange', () => { updateChips(); dirty = true; });
  V.addEventListener('timeupdate', () => { if (nativeTry) checkNativeDecode(); });
  V.addEventListener('error', () => {
    const code = V.error ? V.error.code : 0;
    // Dekodierfehler mitten im Video oder kurz nach einem Grafikabsturz: an derselben Stelle neu laden
    if ((Date.now() - gpuCrashAt < 20000 || (code === 3 && V.currentTime > 0.5)) && reloadMedia()) return;
    if (stream) return; // Kompatibilitätsmodus meldet eigene Fehler
    // direkt nicht abspielbar (Container/Codec): Kompatibilitätsmodus bzw. FFmpeg anbieten
    if (nativeTry && nativeTry.seq === loadSeq && (code === 4 || code === 3 && V.currentTime < 1)) { nativeFailed('', nativeTry); return; }
    showError(code === 4 ? (mediaStatus && mediaStatus.available ? 'Dieses Video kann auch der Kompatibilitätsmodus nicht abspielen.'
      : 'Dieses Format kann der eingebaute Player nicht abspielen (z. B. AC3/DTS-Ton oder HEVC ohne Hardware-Unterstützung). Mit dem Kompatibilitätsmodus (FFmpeg) geht es.')
      : code === 2 ? 'Netzwerkfehler beim Laden.' : 'Video kann nicht abgespielt werden.',
    current && current.kind === 'url' && /^https?:/i.test(current.src) && isWin ? '<button class="btn" data-act="enhance-from-error">Mit „Video verbessern“ laden</button>' : '');
  });
  stage.addEventListener('mousemove', showControls);
  stage.addEventListener('dblclick', (e) => { if (isVideoSurface(e.target)) { if (miniOn) toggleMini(false); else flux.window.fullscreen(); } });
  stage.addEventListener('wheel', onWheel, { passive: false });
  let drag = null;
  stage.addEventListener('mousedown', (e) => { if (e.button === 0 && isVideoSurface(e.target)) { drag = { x: e.clientX, y: e.clientY, moved: false }; startHold(); } });
  window.addEventListener('mousemove', (e) => {
    if (!drag) return;
    const dx = e.clientX - drag.x; const dy = e.clientY - drag.y;
    if (Math.abs(dx) + Math.abs(dy) > 3) { drag.moved = true; cancelHold(); }
    if (zoom.s > 1 && drag.moved) {
      zoom.x += dx / stage.clientWidth; zoom.y += dy / stage.clientHeight;
      drag.x = e.clientX; drag.y = e.clientY;
      clampPan(); updateRect();
    }
  });
  window.addEventListener('mouseup', (e) => {
    const held = endHold(); // gedrückt gehalten = schneller, kein Pausieren
    if (drag && !drag.moved && !held && isVideoSurface(e.target) && !panel) togglePlay();
    drag = null;
  });
  stage.addEventListener('dragover', (e) => e.preventDefault());
  stage.addEventListener('drop', (e) => {
    e.preventDefault();
    const files = [...e.dataTransfer.files];
    const subs = files.find((f) => /\.(srt|vtt|ass|ssa)$/i.test(f.name));
    if (subs) { addDroppedSubtitle(subs); return; }
    const paths = files.map((f) => flux.files.pathOf(f)).filter(Boolean);
    if (paths.length) openDropped(paths);
  });
  document.addEventListener('keydown', onKey);
  document.addEventListener('change', onChange);
  document.addEventListener('input', onInput);
  flux.on('gpu:crashed', (d) => {
    gpuCrashAt = Date.now();
    if (!glLost) watchVideoAfterCrash();
    if (rtxOn && d && d.recent >= 2 && !rtxSuspended) {
      rtxSuspended = true;
      applySettings();
      feedback('Der Grafiktreiber ist kurz hintereinander abgestürzt – RTX Video ist bis zum Neustart pausiert (im Upscaler-Menü wieder einschaltbar)', 6000);
      if (panel) renderPanel();
    }
  });
  flux.on('gpu:changed', () => { clearTimeout(gpuChangedTimer); gpuChangedTimer = setTimeout(() => { gpuRetry = 0; detectGpu(); }, 500); });
  flux.on('enhance:progress', onEnhanceProgress);
  flux.enhance.status().then((st) => {
    enhanceUi.status = st;
    if (st.job) onEnhanceProgress(st.job);
    // nach Absturz/Beenden: unterbrochene Verbesserung anbieten
    const i = (st.interrupted || [])[0];
    if (i && !(st.job && !st.job.finished)) {
      const why = i.reason === 'error' ? 'ist mit einem Fehler stehen geblieben' : i.reason === 'paused' ? 'ist angehalten' : 'wurde unterbrochen';
      toast(`„Video verbessern“ (${i.name}) ${why} – ${Math.round(i.fraction * 100)} % sind gespeichert.`, { label: 'Fortsetzen', ms: 15000, queue: true, fn: () => resumeEnhance(i.id) });
    }
  }).catch(() => {});
  flux.on('window:fullscreen', () => resizeCanvas());
  flux.on('lan:devices', (list) => { devices = list; renderStart(); if (panel === 'network' || panel === 'cast') renderPanel(); });
  flux.on('lan:paired', (c) => { feedback(`${c.name} ist jetzt gekoppelt`, 2500); if (panel === 'network') renderPanel(); });
  flux.on('lan:error', (m) => feedback(m, 5000));
  flux.on('lan:cast', (p) => {
    playList([{ src: p.url, title: p.title || 'Video von ' + p.from, kind: 'url' }], 0, (p.position || 0) / 1000);
    feedback('Video von ' + p.from, 2500);
  });
  flux.on('lan:control', (p) => {
    if (p.action === 'play') V.play(); else if (p.action === 'pause') V.pause();
    else if (p.action === 'toggle') togglePlay();
    else if (p.action === 'seek') V.currentTime = (p.position || 0) / 1000;
    else if (p.action === 'volume' && isFinite(p.value)) setS({ volume: Math.max(0, Math.min((S.volumeMax || 200) / 100, p.value)) });
    else if (p.action === 'stop') { V.pause(); closeMedia(); }
    feedback('Fernbedienung', 800);
  });
  flux.on('lan:status-request', (id) => {
    flux.lan.replyStatus(id, {
      state: !current ? 'idle' : V.paused ? 'paused' : 'playing', title: current ? current.title : '',
      position: Math.round(V.currentTime * 1000), duration: isFinite(V.duration) ? Math.round(V.duration * 1000) : 0, speed: V.playbackRate
    });
  });
}

function closeMedia() {
  savePosition();
  stopStream();
  V.removeAttribute('src');
  if (hls) { hls.destroy(); hls = null; updateQualityChip(); }
  V.load();
  current = null;
  playlist = [];
  index = -1;
  resetMediaState();
  if (miniOn) toggleMini(false);
  showLibrary(true);
  $('#title').textContent = '';
  flux.window.title('');
}

function togglePlay() {
  if (!current) return;
  ensureAudio();
  if (V.paused || V.ended) V.play().catch(() => {}); else V.pause();
}

function setSpeed(s) {
  const v = Math.min(16, Math.max(0.0625, s));
  V.playbackRate = v;
  S.lastSpeed = v;
  if (v < 0.1) feedback('Zeitlupe ' + speedLabel(v) + ' (ohne Ton)', 1500); else feedback('Geschwindigkeit ' + speedLabel(v), 1000);
  updateChips();
}

function onKey(e) {
  if (e.target.matches('input[type=text], input[type=number], input:not([type]), textarea')) { if (e.key === 'Escape') e.target.blur(); return; }
  if ((e.key === 'Enter' || e.key === ' ') && e.target.closest('button, [data-act], label, input, select')) return; // Knopf mit der Tastatur auslösen
  const step = e.shiftKey ? (S.seekBig || 60) : (S.seekStep || 10);
  if (mirrorView && (e.key === 'i' || e.key === 'I')) { toggleMirrorInfo(); return; }
  if (e.ctrlKey || e.metaKey) { if (onCtrlKey(e)) { e.preventDefault(); showControls(); } return; }
  if (e.altKey) return;
  switch (e.key) {
    case ' ': case 'k': case 'K': e.preventDefault(); togglePlay(); break;
    case 'ArrowLeft': seekBy(-step); break;
    case 'ArrowRight': seekBy(step); break;
    case 'ArrowUp': e.preventDefault(); setS({ volume: Math.min((S.volumeMax || 200) / 100, (S.volume ?? 1) + (S.volumeStep || 10) / 100), muted: false }); feedback('Lautstärke ' + Math.round(S.volume * 100) + ' %', 600); break;
    case 'ArrowDown': e.preventDefault(); setS({ volume: Math.max(0, (S.volume ?? 1) - (S.volumeStep || 10) / 100) }); feedback('Lautstärke ' + Math.round(S.volume * 100) + ' %', 600); break;
    case 'f': case 'F': flux.window.fullscreen(); break;
    case 'Enter': if (current) flux.window.fullscreen(); break;
    case 'm': case 'M': setS({ muted: !S.muted }); feedback(S.muted ? 'Ton aus' : 'Ton an', 700); break;
    case 'Escape': if (panel) closePanel(); else if (miniOn) toggleMini(false); else flux.window.fullscreen(false); break;
    case '+': case ']': setSpeed(SPEEDS.find((s) => s > V.playbackRate + 1e-3) || 4); break;
    case '-': case '[': setSpeed([...SPEEDS].reverse().find((s) => s < V.playbackRate - 1e-3) || 0.0625); break;
    case 'Backspace': setSpeed(1); break;
    case 'z': case 'Z': resetZoom(); break;
    case 's': case 'S': snapshot(); break;
    case 'n': case 'N': case 'PageDown': next(); break;
    case 'p': case 'P': case 'PageUp': prev(); break;
    case 'i': case 'I': setS({ showStats: !S.showStats }); break;
    case 'c': case 'C': if (typeof partyActive === 'function' && partyActive()) openPanel('party', { focus: 'party-chat' }); break;
    case 'u': case 'U': toggleUpscaler(); break;
    case 'g': case 'G': {
      const ids = D.modes.map((m) => m.id);
      const m = ids[(ids.indexOf(S.frameGenMode) + 1) % ids.length];
      setS({ frameGenMode: m });
      feedback('Frame-Generierung: ' + D.modes.find((x) => x.id === m).label, 1200);
      break;
    }
    case ',': frameStep(-1); break;
    case '.': frameStep(1); break;
    case 'Home': if (current) { V.currentTime = 0; feedback('Anfang', 600); } break;
    case 'End': if (current && isFinite(V.duration)) { V.currentTime = Math.max(0, V.duration - 1); } break;
    case 'l': case 'L': toggleAB(); break;
    case 'b': addBookmark(); break;
    case 'B': if (panel === 'bookmarks') closePanel(); else openPanel('bookmarks'); break;
    case 'a': case 'A': cycleAudio(); break;
    case 'v': case 'V': cycleSubs(); break;
    case 'y': case 'Y': nudgeSubDelay(-100); break;
    case 'x': case 'X': nudgeSubDelay(100); break;
    case '?': case 'F1': e.preventDefault(); if (panel === 'keys') closePanel(); else openPanel('keys'); break;
    default:
      if (/^[0-9]$/.test(e.key) && current && isFinite(V.duration)) { V.currentTime = V.duration * (+e.key) / 10; feedback((+e.key) * 10 + ' %', 600); break; }
      return;
  }
  showControls();
}

function toggleUpscaler() {
  // RTX Video nicht mit einem Klick auf den Chip (oder U) abschalten – das passierte oft aus Versehen.
  // Stattdessen das Upscaler-Menü öffnen, dort lässt es sich bewusst ausschalten.
  if (rtxOn) { openPanel('upscaler'); feedback('NVIDIA RTX Video ist an – ausschalten hier im Menü', 2000); return; }
  setS({ upscalerEnabled: !S.upscalerEnabled });
  feedback(S.upscalerEnabled ? 'Upscaler an' + (S.upscalerAuto ? ' (automatisch)' : '') : 'Upscaler aus', 1200);
}

function showControls() {
  stage.classList.add('controls-on');
  stage.classList.remove('hide-cursor');
  clearTimeout(hideTimer);
  hideTimer = setTimeout(() => {
    if (!V.paused && !panel && current) { stage.classList.remove('controls-on'); stage.classList.add('hide-cursor'); }
  }, S.controlsHideMs || 2600);
}

function feedback(text, ms = 1200) {
  const f = $('#feedback');
  f.textContent = text;
  f.hidden = false;
  clearTimeout(feedback.t);
  feedback.t = setTimeout(() => { f.hidden = true; }, ms);
}
function showError(msg, extraHtml = '') { $('#loading').hidden = true; $('#error').hidden = false; $('#error .err-text').textContent = msg; $('#error .err-extra').innerHTML = extraHtml; }
function hideError() { $('#error').hidden = true; }

function updateChips() {
  const mode = D.modes.find((m) => m.id === S.frameGenMode);
  $('#chip-fg').textContent = mode ? mode.label.replace('Bewegungsinterpolation', 'Bewegung') : 'Aus';
  $('#chip-fg').classList.toggle('on', S.frameGenMode !== 'OFF');
  $('#chip-up').classList.toggle('on', !!S.upscalerEnabled || rtxOn);
  $('#chip-up').textContent = rtxOn ? 'RTX Video' : 'Upscale';
  $('#chip-up').title = rtxOn ? 'NVIDIA RTX Video – Tippen = Einstellungen' : 'Tippen = an/aus, Rechtsklick = Einstellungen';
  if (rtxOn && !rtxFg) { $('#chip-fg').textContent = 'Aus (RTX)'; $('#chip-fg').classList.remove('on'); }
  $('#chip-speed').textContent = speedLabel(V.playbackRate || 1);
}

/** Aktuelles Bild als Daten-URL (mit Frame-Generierung/Upscaler, bei RTX Video direkt aus dem Video) */
function snapshotData(jpg) {
  const cv = document.createElement('canvas');
  if (rtxOn && V.videoWidth) {
    cv.width = V.videoWidth; cv.height = V.videoHeight;
    cv.getContext('2d').drawImage(V, 0, 0);
  } else {
    if (!R) return null;
    const img = R.snapshot();
    if (!img) return null;
    let w = img.width; let h = img.height;
    if (img.aspect) { const hh = Math.round(w / img.aspect); if (hh <= h) h = hh; else w = Math.round(h * img.aspect); }
    const src = document.createElement('canvas'); src.width = img.width; src.height = img.height;
    src.getContext('2d').putImageData(new ImageData(img.data, img.width, img.height), 0, 0);
    cv.width = w; cv.height = h;
    cv.getContext('2d').drawImage(src, 0, 0, w, h);
  }
  return jpg ? cv.toDataURL('image/jpeg', (S.screenshotQuality || 92) / 100) : cv.toDataURL('image/png');
}
/** Schnappschuss: direkt in Bilder\FluxPlayer (Standard), mit Speichern-Dialog oder in die Zwischenablage */
async function snapshot(mode) {
  if (!current) return;
  if (mode === 'copy') {
    const data = snapshotData(false);
    if (!data) return;
    await flux.snapshot.copy(data);
    feedback('Bild in die Zwischenablage kopiert', 1400);
    return;
  }
  const jpg = S.screenshotFormat === 'jpg';
  const data = snapshotData(jpg);
  if (!data) return;
  const name = (current ? current.title : 'FluxPlayer') + ' ' + fmtTime(V.currentTime).replace(/:/g, '-') + (jpg ? '.jpg' : '.png');
  if (mode === 'ask' || S.snapshotMode === 'ask') {
    const file = await flux.dialogs.saveSnapshot(data, name);
    if (file) feedback('Schnappschuss gespeichert', 1500);
    return;
  }
  const file = await flux.snapshot.save(data, name);
  toast('Schnappschuss gespeichert: Bilder\\FluxPlayer', { label: 'Im Ordner zeigen', act: 'show-file', data: file, ms: 4500 });
}

// ------------------------------------------------------------------ Aktionen (data-act)
async function onAction(e) {
  const el = e.target.closest('[data-act]');
  if (!el) return;
  const a = el.dataset.act;
  const d = el.dataset;
  // Leisten-Knöpfe nicht fokussiert lassen, sonst lösen Leertaste/Enter den Knopf statt der Tastenkürzel aus
  if (el.matches('button') && el.closest('.bar, #start, #toast')) el.blur();
  try {
    switch (a) {
      case 'open-files': { const f = await flux.dialogs.openFiles(); if (f.length) openPaths(f); break; }
      case 'toggle': togglePlay(); break;
      case 'back': V.currentTime = Math.max(0, V.currentTime - (S.seekStep || 10)); break;
      case 'fwd': V.currentTime = Math.min(V.duration || 0, V.currentTime + (S.seekStep || 10)); break;
      case 'prev': prev(); break;
      case 'next': next(); break;
      case 'mute': setS({ muted: !S.muted }); break;
      case 'fullscreen': flux.window.fullscreen(); break;
      case 'toggle-stats': setS({ showStats: !S.showStats }); break;
      case 'toggle-upscaler': toggleUpscaler(); break;
      case 'relaunch': flux.app.relaunch(sessionData()); break;
      case 'dismiss-error': hideError(); if (!current) showLibrary(true); break;
      case 'ffmpeg-download': await downloadFfmpeg(); break;
      case 'ffmpeg-setup': {
        // aus den Einstellungen: laden, ohne das laufende Video anzufassen
        feedback('FFmpeg wird geladen …', 4000);
        if (!ffmpegDl) ffmpegDl = flux.media.download().finally(() => { ffmpegDl = null; });
        try { mediaStatus = await ffmpegDl; feedback('Kompatibilitätsmodus bereit', 1800); } catch (e) { feedback('FFmpeg konnte nicht geladen werden: ' + shortError(e), 5000); }
        if (panel) renderPanel();
        break;
      }
      case 'panel': { const inPanel = !!el.closest('#panel'); openPanel(d.panel, { ...d, push: inPanel, wide: inPanel ? undefined : false }); break; }
      case 'close-panel': closePanel(); break;
      case 'enhance-opt': {
        const o = { ...enhanceOpts(), [d.key]: parseValue(d.value) };
        // Ausschnitt neu gewählt: ab der aktuellen Stelle 2 Minuten vorschlagen
        if (d.key === 'range' && d.value === 'cut' && !(o.to > o.from)) { o.from = Math.floor(localFile() === (current && current.src) ? V.currentTime : 0); o.to = o.from + 120; }
        enhanceUi.opts = o; enhanceUi.msg = null; await refreshEnhancePreview(true); break;
      }
      case 'enhance-now': { const o = { ...enhanceOpts() }; o[d.which] = Math.floor(V.currentTime); if (o.to <= o.from) o.to = o.from + 60; enhanceUi.opts = o; await refreshEnhancePreview(true); break; }
      case 'enhance-quick': { const o = { ...enhanceOpts(), range: 'cut' }; o.from = Math.floor(o.from || V.currentTime || 0); o.to = o.from + +d.sec; enhanceUi.opts = o; await refreshEnhancePreview(true); break; }
      case 'enhance-start': await startEnhance(); break;
      case 'enhance-cancel': await flux.enhance.cancel(); break;
      case 'enhance-pause': await flux.enhance.pause(); break;
      case 'enhance-resume': await resumeEnhance(d.id); break;
      case 'enhance-discard': {
        // zweimal klicken: erst nachfragen (der Knopf wird zu „Wirklich löschen?“)
        if (enhanceUi.confirmDiscard !== d.id) { enhanceUi.confirmDiscard = d.id; renderPanel(); break; }
        enhanceUi.confirmDiscard = null;
        enhanceUi.status = await flux.enhance.discard(d.id);
        if (enhanceJob && enhanceJob.id === d.id && enhanceJob.finished) { enhanceJob = null; updateEnhanceChip(); }
        renderPanel();
        break;
      }
      case 'enhance-watch': watchEnhance(); break;
      case 'enhance-link': { const u = (($('#enh-url') || {}).value || '').trim(); if (isLink(u)) { enhanceUi.link = u; enhanceUi.msg = null; enhanceUi.preview = null; await refreshEnhancePreview(true); } else { enhanceUi.msg = '✗ Bitte eine Adresse mit http:// oder https:// einfügen.'; renderPanel(); } break; }
      case 'enhance-link-clear': enhanceUi.link = null; enhanceUi.preview = null; enhanceUi.msg = null; await refreshEnhancePreview(true); break;
      case 'rtx-resume': rtxSuspended = false; applySettings(); renderPanel(); feedback('RTX Video wieder an', 1400); break;
      case 'enhance-from-error': hideError(); enhanceUi.link = current && current.src; enhanceUi.preview = null; openPanel('enhance'); break;
      case 'enhance-auto': enhanceUi.autoWatch = d.value === 'true'; if (enhanceUi.autoWatch && enhanceJob && !enhanceJob.finished) onEnhanceProgress(enhanceJob); renderPanel(); break;
      case 'enhance-play': if (enhanceJob && enhanceJob.output) { enhanceUi.hideDone = true; updateEnhanceChip(); closePanel(); openPaths([enhanceJob.output]); } break;
      case 'enhance-reveal': if (enhanceJob && enhanceJob.output) flux.enhance.reveal(enhanceJob.output); break;
      case 'enhance-new': enhanceJob = null; enhanceUi.hideDone = true; updateEnhanceChip(); renderPanel(); break;
      case 'recent': { const r = S.recent[+d.i]; if (r.kind === 'file') openPaths([r.src]); else if (r.remote) openRecentRemote(r); else playList([r], 0); break; }
      case 'set': setS({ [d.key]: parseValue(d.value) }); renderPanel(); break;
      case 'av-test': toggleAvTest(); renderPanel(); break;
      case 'av-delay-reset': setS({ audioDelays: AudioFx.withDelay(S.audioDelays, audioOut.key, null) }); renderPanel(); break;
      case 'speed': setSpeed(+d.value); renderPanel(); break;
      case 'quality': setQuality(+d.value); break;
      case 'aspect': setS({ aspect: d.value }); resetZoom(); renderPanel(); break;
      case 'zoom-reset': resetZoom(); renderPanel(); break;
      case 'adj-reset': if (R) { R.adjustments = [0, 1, 1, 1]; dirty = true; } renderPanel(); break;
      case 'speed-step': { const r = V.playbackRate || 1; const st = r < 1 || (r === 1 && +d.dir < 0) ? 0.05 : 0.25; setSpeed(Math.round((r + st * +d.dir) * 100) / 100); renderPanel(); break; }
      case 'snapshot': snapshot(d.mode); break;
      case 'upscaler-model': setS({ upscaler: d.value, upscalerEnabled: true }); renderPanel(); break;
      case 'custom-use': setS({ upscaler: 'CUSTOM', customUpscaler: d.name, upscalerAuto: false, upscalerEnabled: true }); await loadCustom(); renderPanel(); break;
      case 'custom-delete': await flux.upscalers.remove(d.name); customList = await flux.upscalers.list(); if (S.customUpscaler === d.name) { setS({ upscaler: 'EDGE', customUpscaler: null }); await loadCustom(); } else await updateRealModel(); renderPanel(); break;
      case 'custom-import': { const n = await flux.upscalers.import(); if (n) { customList = await flux.upscalers.list(); setS({ upscaler: 'CUSTOM', customUpscaler: n, upscalerAuto: false, upscalerEnabled: true }); await loadCustom(); } renderPanel(); break; }
      case 'catalog-download': await downloadUpscaler(d.id); break;
      case 'catalog-url': await downloadUpscaler(null, ($('#cat-url') || {}).value); break;
      case 'site': flux.openExternal(d.url); break;
      case 'lan-code': await flux.lan.regenerateCode(); renderPanel(); break;
      case 'lan-pair-start': panelState.pairing = d.id; renderPanel(); break;
      case 'lan-pair': {
        const code = ($('#pair-code') || {}).value || '';
        panelState.msg = null;
        const pr = await flux.lan.pair(d.id, code.replace(/\D/g, ''));
        panelState.pairing = null;
        panelState.msg = pr && pr.reachable === false
          ? '✗ Gekoppelt – aber das Gerät erreicht diesen PC nicht (Windows-Firewall). Unten „Windows-Firewall freigeben“ klicken.'
          : pr && pr.reachable ? '✓ Gekoppelt – Verbindung in beide Richtungen in Ordnung' : '✓ Gekoppelt';
        if (pr && pr.reachable === false) refreshFirewall();
        devices = await flux.lan.devices();
        renderPanel();
        break;
      }
      case 'lan-forget': await flux.lan.forget(d.id); devices = await flux.lan.devices(); renderPanel(); break;
      case 'lan-check': {
        const r = await flux.lan.check(d.id);
        devices = await flux.lan.devices();
        panelState.msg = !r ? 'Das Gerät hat eine ältere FluxPlayer-Version – bitte aktualisieren.'
          : r.ok ? '✓ ' + devName(d.id) + ' erreicht diesen PC' : '✗ ' + devName(d.id) + ' erreicht diesen PC nicht (' + (r.error || 'blockiert') + ')';
        renderPanel();
        break;
      }
      case 'fw-allow': {
        panelState.msg = 'Windows fragt gleich nach Administratorrechten …';
        renderPanel();
        const r = await flux.firewall.allow();
        panelState.msg = r.ok ? '✓ Windows-Firewall: FluxPlayer ist jetzt in allen Netzwerken freigegeben' : '✗ ' + (r.reason || 'Nicht freigegeben');
        await refreshFirewall();
        devices = await flux.lan.devices();
        renderPanel();
        break;
      }
      case 'lan-browse': panelState.browse = d.id; panelState.items = null; openPanel('network', { keep: true }); loadLibrary(d.id); break;
      case 'lan-back': panelState.browse = null; renderPanel(); break;
      case 'lan-play': playRemote(d.dev, d.item); break;
      case 'lan-play-there': {
        const url = await flux.lan.mediaUrl(d.dev, d.item);
        const it = (panelState.items || []).find((x) => x.id === d.item);
        await flux.lan.cast(d.dev, { url, title: it ? it.title : '', position: 0 });
        panelState.msg = '✓ Läuft jetzt auf ' + devName(d.dev);
        renderPanel();
        break;
      }
      case 'lan-add': {
        const v = ($('#lan-ip') || {}).value || '';
        const dev = await flux.lan.addManual(v);
        devices = await flux.lan.devices();
        if (dev && !dev.paired) panelState.pairing = dev.id;
        renderPanel();
        break;
      }
      case 'lan-client-remove': await flux.lan.removeClient(d.id); renderPanel(); break;
      case 'folder-add': { const f = await flux.dialogs.openFolder(); if (f && !(S.sharedFolders || []).includes(f)) setS({ sharedFolders: [...(S.sharedFolders || []), f] }); renderPanel(); break; }
      case 'folder-remove': setS({ sharedFolders: (S.sharedFolders || []).filter((x) => x !== d.path) }); renderPanel(); break;
      case 'cast': await castTo(d.id); break;
      case 'remote': await remoteControl(d.cmd, d.pos !== undefined ? +d.pos : undefined); break;
      case 'remote-end': await endRemote(d.back === '1'); break;
      case 'close-media': closeMedia(); closePanel(); break;
      case 'mirror-start': panelState.msg = null; if (mirrorTarget() === 'screen') await screenShareTo(d.id); else await startMirror(d.id); renderPanel(); break;
      case 'mirror-target': setS({ mirrorTarget: d.v }); renderPanel(); break;
      case 'mirror-invite': await inviteMirror(d.id); renderPanel(); break;
      case 'mirror-stop': await stopMirror(); panelState.msg = 'Spiegelung beendet'; renderPanel(); break;
      case 'mirror-close': closeMirrorView(); break;
      case 'mirror-info': toggleMirrorInfo(); break;
      case 'mirror-send-info': panelState.sendInfo = !panelState.sendInfo; renderPanel(); break;
      case 'stream-preset': case 'stream-set': streamAction(d.act, d); break;
      case 'value-set': case 'custom-open': case 'custom-apply': case 'custom-cancel': customAction(d.act, d); break;
      case 'theme-base': case 'theme-accent': case 'theme-accent-hex': case 'theme-reset': themeAction(d.act, d); break;
      case 'quality-param': setS({ frameGenQuality: 'CUSTOM', customQuality: { ...(S.customQuality || {}), [d.key]: parseValue(d.value) } }); renderPanel(); break;
      case 'screen-share': await screenShareTo(d.id); break;
      case 'screen-stop': await flux.screen.stop(); screenShare = null; updateMirrorBadge(); panelState.msg = 'Teilen beendet'; renderPanel(); break;
      case 'screen-banner': flux.screen.showBanner(); break;
      case 'remote-connect': await remoteConnect(d.id); break;
      case 'remote-nav': if (mirrorView && mirrorView.nav) mirrorView.nav(d.a); break;
      case 'remote-untrust': await flux.remote.untrust(d.id); renderPanel(); break;
      default: await onActionExtra(a, d, el);
    }
  } catch (err) {
    panelState.msg = '✗ ' + (err && err.message ? err.message.replace(/^Error invoking remote method '[^']+': (Error: )?/, '') : err);
    if (panel) renderPanel(); else feedback(panelState.msg, 4000);
  }
}

function parseValue(v) {
  if (v === 'true') return true;
  if (v === 'false') return false;
  if (v !== '' && !isNaN(+v)) return +v;
  return v;
}

function onChange(e) {
  const el = e.target;
  if (el.dataset.setBool) setS({ [el.dataset.setBool]: el.checked });
  if (el.dataset.setBool === 'lanEnabled') setTimeout(renderPanel, 400);
  if (['eqOn', 'history', 'keepSpeed'].includes(el.dataset.setBool)) { renderPanel(); if (el.dataset.setBool === 'history') renderStart(); }
  if (el.dataset.setBool === 'rtxVideo') { renderPanel(); feedback(el.checked ? 'NVIDIA RTX Video an – der Treiber rechnet hoch' : 'RTX Video aus', 1600); }
  if (el.dataset.setBool === 'rtxFrameGen') { if (el.checked) rtxFgFailed = ''; applyRtx(); updateChips(); renderPanel(); feedback(el.checked ? 'RTX Video + Frame-Generierung (experimentell)' : 'Nur RTX Video', 1600); }
  if (el.dataset.streamBool) streamAction('stream-bool', { key: el.dataset.streamBool, value: el.checked });
  if (el.dataset.streamNum) streamAction('stream-commit', {});
  if (el.id === 'dev-name') setS({ deviceName: el.value.trim().slice(0, 40) });
  if (el.id === 'enh-fps-range' || el.id === 'enh-fps') {
    const v = Number(String(el.value).replace(',', '.'));
    if (Number.isFinite(v) && v > 0) { enhanceUi.opts = { ...enhanceOpts(), fps: v }; refreshEnhancePreview(true); }
    else { enhanceUi.msg = '✗ Bilder pro Sekunde bitte als Zahl, z. B. 12'; renderPanel(); }
  }
  if (el.id === 'enh-from' || el.id === 'enh-to') {
    const v = parseClock(el.value);
    if (Number.isFinite(v)) { enhanceUi.opts = { ...enhanceOpts(), [el.id === 'enh-from' ? 'from' : 'to']: v }; refreshEnhancePreview(true); }
    else { enhanceUi.msg = '✗ Zeit bitte als Minuten:Sekunden, z. B. 12:30'; renderPanel(); }
  }
}

function onInput(e) {
  const el = e.target;
  // Schieber Bilder/s: Zahl sofort mitführen, übernommen wird beim Loslassen (change)
  if (el.id === 'enh-fps-range' && $('#enh-fps')) $('#enh-fps').value = el.value;
  if (el.dataset.streamNum) streamInput(el);
  if (el.dataset.valueKey) valueInput(el);
  if (el.dataset.setNum) {
    setS({ [el.dataset.setNum]: +el.value });
    const lbl = document.getElementById(el.dataset.setNum + '-lbl');
    if (lbl) lbl.textContent = Math.round(+el.value * 100) + ' %';
  }
  if (el.dataset.adj !== undefined && R) {
    const adj = R.adjustments.slice();
    adj[+el.dataset.adj] = +el.value;
    R.adjustments = adj;
    const al = document.getElementById('adj-lbl-' + el.dataset.adj);
    if (al) al.textContent = (+el.value).toFixed(2).replace('.', ',');
    dirty = true;
  }
  if (el.id === 'zoom-range') { zoom.s = +el.value / 100; if (zoom.s <= 1) { zoom.x = 0; zoom.y = 0; } clampPan(); updateRect(); }
  if (el.id === 'remote-seek' && remote) remote.drag = +el.value;
  if (el.id === 'speed-range') {
    const v = 0.0625 * Math.pow(16 / 0.0625, +el.value / 1000);
    setSpeed(v < 1 ? Math.round(v * 100) / 100 : Math.round(v * 20) / 20);
    const b = document.getElementById('speed-big');
    if (b) b.textContent = speedLabel(V.playbackRate || 1);
  }
}

/** Automatik: erstes geladenes Realfilm-Modell (RAVU-Lite AR …) für Filme & Spiele an den Renderer geben. */
async function updateRealModel() {
  if (!R) return;
  await updateAnimePlus();
  const entry = (D.autoReal || []).map((id) => D.catalog.find((c) => c.id === id)).find((e) => e && customList.includes(e.fileName));
  if (!entry) { R.realModel = null; return; }
  if (R.realModel && R.realModel.file === entry.fileName) return;
  try { R.realModel = { name: entry.name, file: entry.fileName, text: await flux.upscalers.read(entry.fileName) }; } catch (_) { R.realModel = null; }
  dirty = true;
}

/** Geladene schwere Anime-Netze (ArtCNN …) für die Automatik am PC. */
async function updateAnimePlus() {
  const list = (D.autoAnimePlus || []).map((id) => D.catalog.find((c) => c.id === id)).filter((e) => e && customList.includes(e.fileName));
  const key = list.map((e) => e.fileName).join(',');
  if (R.animePlusKey === key) return;
  const out = [];
  for (const e of list) { try { out.push({ id: e.id, name: e.name, text: await flux.upscalers.read(e.fileName) }); } catch (_) { /* fehlt */ } }
  R.animePlus = out; R.animePlusKey = key; R.extFailed = {};
  dirty = true;
}

async function loadCustom() {
  if (!R) return;
  updateRealModel();
  if (S.upscaler === 'CUSTOM' && S.customUpscaler) {
    try { R.customShader = { name: S.customUpscaler, text: await flux.upscalers.read(S.customUpscaler) }; } catch (_) { R.customShader = null; }
  } else R.customShader = null;
  dirty = true;
}

async function downloadUpscaler(id, url) {
  const entry = id ? D.catalog.find((c) => c.id === id) : null;
  const key = id || '__url';
  if (downloads[key]) return;
  downloads[key] = true;
  catalogMsg = null;
  renderPanel();
  try {
    const name = await flux.upscalers.download(entry ? entry.url : url, entry ? entry.fileName : undefined);
    customList = await flux.upscalers.list();
    if (entry && S.upscalerAuto && (D.autoReal || []).includes(entry.id)) {
      // Realfilm-Modell: Automatik bleibt an und nutzt es bei Filmen & Spielen
      await updateRealModel();
      catalogMsg = '✓ ' + entry.name + ' geladen – die Automatik nutzt es bei Filmen & Spielen';
    } else {
      setS({ upscaler: 'CUSTOM', customUpscaler: name, upscalerAuto: false, upscalerEnabled: true });
      await loadCustom();
      catalogMsg = '✓ ' + (entry ? entry.name : name) + ' geladen und aktiv';
    }
  } catch (e) {
    catalogMsg = '✗ ' + String(e.message || e).replace(/^Error invoking remote method '[^']+': (Error: )?/, '');
  } finally {
    delete downloads[key];
    renderPanel();
  }
}

// ------------------------------------------------------------------ Netzwerk
function devName(id) { const d = devices.find((x) => x.id === id); return d ? d.name : 'Gerät'; }

async function loadLibrary(id) {
  try {
    panelState.items = await flux.lan.library(id);
  } catch (e) {
    panelState.items = [];
    panelState.msg = '✗ ' + String(e.message || e).replace(/^Error invoking remote method '[^']+': (Error: )?/, '');
  }
  if (panel === 'network') renderPanel();
}

async function playRemote(devId, itemId) {
  const items = panelState.items || [];
  const it = items.find((x) => x.id === itemId);
  const folder = items.filter((x) => x.folder === (it ? it.folder : ''));
  const list = [];
  for (const x of folder) list.push({ src: await flux.lan.mediaUrl(devId, x.id), title: x.title, kind: 'url' });
  closePanel();
  playList(list, Math.max(0, folder.indexOf(it)));
}

async function castTo(id) {
  if (!current) throw new Error('Es läuft gerade kein Video.');
  const payload = current.kind === 'file' ? { path: current.src, title: current.title, position: V.currentTime * 1000 }
    : { url: current.src, title: current.title, position: V.currentTime * 1000 };
  await flux.lan.cast(id, payload);
  V.pause();
  remote = { id, name: devName(id), state: 'loading', title: current.title, position: V.currentTime * 1000, duration: (V.duration || 0) * 1000 };
  panelState.msg = '✓ Gesendet an ' + remote.name;
  clearInterval(remoteTimer);
  remoteTimer = setInterval(pollRemote, 1000);
  renderPanel();
}

async function pollRemote() {
  if (!remote) return;
  try {
    const st = await flux.lan.status(remote.id);
    Object.assign(remote, { state: st.state, title: st.title || remote.title, position: st.position, duration: st.duration, fails: 0 });
  } catch (_) {
    remote.fails = (remote.fails || 0) + 1;
    if (remote.fails >= 4) panelState.msg = '✗ Verbindung zu ' + remote.name + ' unterbrochen';
  }
  if (panel === 'cast' && remote.drag === undefined) renderPanel();
}

async function remoteControl(cmd, pos) {
  if (!remote) return;
  if (cmd === 'seek-drag') { pos = remote.drag !== undefined ? remote.drag : remote.position; remote.drag = undefined; cmd = 'seek'; }
  await flux.lan.control(remote.id, { action: cmd, position: Math.max(0, Math.round(pos || 0)) });
  if (cmd === 'seek') remote.position = pos;
}

async function endRemote(takeBack) {
  if (!remote) return;
  const r = remote;
  remote = null;
  clearInterval(remoteTimer);
  let pos = r.position;
  try { const st = await flux.lan.status(r.id); pos = st.position || pos; } catch (_) { /* egal */ }
  try { await flux.lan.control(r.id, { action: 'stop' }); } catch (_) { /* egal */ }
  if (takeBack && current) { V.currentTime = pos / 1000; V.play(); closePanel(); feedback('Weiter auf diesem PC', 1500); } else renderPanel();
}

// ------------------------------------------------------------------ Panels
const TITLES = {
  enhance: 'Video verbessern (KI, vorberechnet)', menu: 'Schnellmenü', framegen: 'Frame-Generierung', upscaler: 'Upscaler', catalog: 'Upscaler herunterladen',
  picture: 'Bild & Zoom', speed: 'Geschwindigkeit', quality: 'Qualität', network: 'Netzwerk (FluxLink)', cast: 'Senden, Spiegeln & Fernsteuern', stream: 'Übertragung (Live-Spiegelung)',
  appearance: 'Darstellung', playback: 'Wiedergabe', subs: 'Untertitel', audio: 'Ton & Equalizer', playlist: 'Wiedergabeliste', chapters: 'Kapitel & A-B-Wiederholung',
  sleep: 'Schlaf-Timer', vpn: 'VPN-Status', party: 'Gemeinsam schauen', bookmarks: 'Lesezeichen', clip: 'Ausschnitt speichern', info: 'Medien-Info', keys: 'Tastenkürzel', goto: 'Gehe zu', controls: 'Bedienung & Tasten', about: 'Über FluxPlayer'
};
// Einstellungen als großer Dialog mit Kategorien (wide) – Schnellmenüs als Leiste rechts; Unterseiten mit „Zurück“
let panelWide = false;
let panelStack = [];

function openPanel(name, d = {}) {
  if (!d.keep) panelState = { browse: name === 'network' ? panelState.browse : null };
  if (d.pair) panelState.pairing = d.pair;
  if (d.push && panel && panel !== name) panelStack.push(panel); else if (!d.back) panelStack = [];
  if (d.wide !== undefined) panelWide = !!d.wide;
  panel = name;
  const p = $('#panel');
  p.hidden = false;
  p.classList.toggle('wide', panelWide);
  $('#scrim').hidden = !panelWide;
  $('#panel-nav').hidden = !panelWide;
  $('#panel-back').hidden = !panelStack.length;
  if (panelWide) renderNav();
  if (name === 'network' || name === 'cast') flux.lan.devices().then((l) => { devices = l; renderPanel(); });
  if (name === 'enhance') { enhanceUi.msg = null; refreshEnhancePreview(true); }
  if (name === 'party' && typeof partyOpened === 'function') partyOpened();
  if (name === 'upscaler' && rtxOn) flux.app.gpuDiag().then((x) => { gpuDiag = x; if (panel === 'upscaler') renderPanel(); }).catch(() => {});
  renderPanel().then(() => { if (d.focus) { const el = document.getElementById(d.focus); if (el) { el.focus(); el.select && el.select(); } } });
  updateEnhanceChip();
  showControls();
}
function closePanel() {
  if (avTest) { avTest.stop(); avTest = null; }
  const fe = document.activeElement;
  if (fe && fe.closest && fe.closest('#panel')) fe.blur(); // Tasten gehen sofort wieder an den Player
  panel = null; panelWide = false; panelStack = [];
  $('#panel').hidden = true; $('#scrim').hidden = true;
  panelState = {};
  updateEnhanceChip();
  showControls();
}
function panelBack() { const prevPanel = panelStack.pop(); if (prevPanel) openPanel(prevPanel, { back: true }); else closePanel(); }

const sw = (key, title, desc) => `<label class="switch"><div class="grow"><div>${title}</div>${desc ? `<div class="desc">${desc}</div>` : ''}</div><input type="checkbox" data-set-bool="${key}" ${S[key] ? 'checked' : ''}></label>`;
const chip = (on, act, attrs, label) => `<button class="chip ${on ? 'on' : ''}" data-act="${act}" ${attrs}>${label}</button>`;
const msgHtml = (m) => (m ? `<div class="msg ${m.startsWith('✗') ? 'err' : ''}">${esc(m)}</div>` : '');

async function renderPanel() {
  if (!panel) return;
  $('#panel-title').textContent = TITLES[panel] || '';
  const body = $('#panel-body');
  const scroll = body.scrollTop;
  let h = '';
  switch (panel) {
    case 'menu': h = menuHtml(); break;
    case 'framegen': h = framegenHtml(); break;
    case 'upscaler': h = upscalerHtml(); break;
    case 'enhance': h = enhanceHtml(); break;
    case 'catalog': h = catalogHtml(); break;
    case 'picture': h = pictureHtml(); break;
    case 'speed': h = speedHtml(); break;
    case 'quality': h = qualityHtml(); break;
    case 'network': h = await networkHtml(); break;
    case 'cast': h = castHtml(); break;
    case 'stream': h = streamHtml(); break;
    case 'appearance': h = appearanceHtml(); break;
    case 'playback': h = playbackHtml(); break;
    case 'subs': h = subsHtml(); break;
    case 'audio': h = audioHtml(); break;
    case 'playlist': h = playlistHtml(); break;
    case 'chapters': h = chaptersHtml(); break;
    case 'sleep': h = sleepHtml(); break;
    case 'vpn': h = vpnHtml(); break;
    case 'bookmarks': h = bookmarksHtml(); break;
    case 'clip': h = clipHtml(); break;
    case 'info': h = infoHtml(); break;
    case 'keys': h = keysHtml(); break;
    case 'goto': h = gotoHtml(); break;
    case 'controls': h = controlsHtml(); break;
    case 'about': h = await aboutHtml(); break;
    case 'party': h = partyHtml(); break;
    default:
  }
  if (!panel) return;
  body.innerHTML = h;
  body.scrollTop = scroll;
  if (panelWide) markNav();
}

function framegenHtml() {
  let h = '';
  if (rtxOn && rtxFg) h = `<div class="msg">NVIDIA RTX Video + Frame-Generierung (experimentell): FluxPlayer erzeugt die Zwischenbilder, kodiert sie live und der NVIDIA-Treiber rechnet sie hoch.</div><button class="btn small" data-act="set" data-key="rtxFrameGen" data-value="false">Nur RTX Video (ohne Frame-Generierung)</button>`;
  else if (rtxOn) {
    h = `<div class="msg">NVIDIA RTX Video ist an – das Video wird direkt angezeigt, Frame-Generierung ruht.</div>` +
      (rtxFgFailed ? `<div class="msg err">RTX + Frame-Generierung ging nicht: ${esc(rtxFgFailed)}</div>` : '') +
      (typeof RtxFrameGen !== 'undefined' && RtxFrameGen.supported() && !rtxFgFailed && S.frameGenMode !== 'OFF' ? `<button class="btn small" data-act="set" data-key="rtxFrameGen" data-value="true">Frame-Generierung dazu (experimentell)</button> ` : '') +
      `<button class="btn small" data-act="set" data-key="rtxVideo" data-value="false">RTX Video ausschalten</button>`;
  }
  h += `<div class="desc">Erzeugt Zwischenbilder bis zur Bildwiederholrate deines Monitors – flüssige Bewegung und Zeitlupe. Gleiche GPU-Shader wie FluxPlayer für Android.</div>`;
  h += `<div class="sec">Modus</div>`;
  for (const m of D.modes) h += `<label class="opt"><input type="radio" name="fgm" data-act="set" data-key="frameGenMode" data-value="${m.id}" ${S.frameGenMode === m.id ? 'checked' : ''}><div><div class="t">${esc(m.label)}</div><div class="desc">${esc(m.description)}</div></div></label>`;
  h += `<div class="sec">Qualität der Bewegungsschätzung</div>`;
  for (const q of D.qualities.filter((x) => x.id !== 'CUSTOM')) h += `<label class="opt"><input type="radio" name="fgq" data-act="set" data-key="frameGenQuality" data-value="${q.id}" ${S.frameGenQuality === q.id ? 'checked' : ''}><div><div class="t">${esc(q.label)}</div><div class="desc">${esc(q.description)}</div></div></label>`;
  h += `<label class="opt"><input type="radio" name="fgq" data-act="set" data-key="frameGenQuality" data-value="CUSTOM" ${S.frameGenQuality === 'CUSTOM' ? 'checked' : ''}><div><div class="t">Eigene Einstellung</div><div class="desc">Feinheit, Suchreichweite und Rückwärtsfluss selbst festlegen</div></div></label>`;
  if (S.frameGenQuality === 'CUSTOM') h += customQualityHtml();
  h += sw('slowMoBoost', 'Zeitlupen-Boost', 'In Zeitlupe automatisch stärkere Bewegungsschätzung (bis „Ultra“)');
  const am = [0, 1, 2].includes(S.artifactMask) ? S.artifactMask : 1;
  h += `<div class="sec">Artefakt-Schutz</div><div class="chips">` + [[0, 'Aus'], [1, 'Normal'], [2, 'Stark']].map(([v, l]) => chip(am === v, 'set', `data-key="artifactMask" data-value="${v}"`, l)).join('') +
    `</div><div class="desc">An unsicheren Stellen (schnelle Bewegung, Verdeckungen) das nächste Originalbild statt einer Überblendung zeigen – keine Doppelkonturen/Schlieren, dort minimal weniger flüssig.</div>`;
  h += sw('deinterlace', 'Zeilensprung entfernen', 'Alte Camcorder, DV, DVD, 1080i: Halbbilder erkennen und trennen statt Kammstreifen. Mit FFmpeg (Kompatibilitätsmodus) entstehen daraus 50 echte Bilder/s.');
  h += sw('audioSync', 'Ton angleichen', 'Verzögert den Ton um die Bildpuffer-Zeit, damit Lippen synchron bleiben');
  h += `<div class="sec">Ziel-Bildrate</div>` + valueChips('fpsCap', [[0, 'Monitor'], [30, '30 fps'], [48, '48'], [60, '60'], [72, '72'], [90, '90'], [120, '120'], [144, '144'], [165, '165'], [240, '240']]);
  h += `<div class="desc">„Monitor“ = so viele Bilder, wie der Bildschirm zeigt. Eigene Werte z. B. 75 für 75-Hz-Monitore oder 96 für 24-fps-Filme.</div>`;
  h += downscalerHtml();
  h += sw('showStats', 'Statistik einblenden', 'Quell-/Ausgabe-fps und Anteil generierter Bilder (Taste I)');
  return h;
}

function customQualityHtml() {
  const c = { fineLod: 2, coarseLod: 5, bidirectional: false, ...(S.customQuality || {}) };
  const row = (key, opts) => `<div class="chips">` + opts.map(([v, l]) => chip(c[key] === v, 'quality-param', `data-key="${key}" data-value="${v}"`, l)).join('') + `</div>`;
  return `<div class="card">` +
    `<div class="desc">Feinheit des Bewegungsfelds (feiner = genauere Kanten, mehr GPU-Last)</div>` + row('fineLod', [[0, 'Voll'], [1, '1/2'], [2, '1/4'], [3, '1/8'], [4, '1/16']]) +
    `<div class="desc">Suchreichweite (weiter = schnelle Bewegungen werden erkannt)</div>` + row('coarseLod', [[3, 'Kurz'], [4, 'Mittel'], [5, 'Weit'], [6, 'Sehr weit'], [7, 'Maximal']]) +
    `<div class="desc">Rückwärtsfluss mit Verdeckungserkennung (sauberer an Objekträndern, doppelte Rechenzeit)</div>` + row('bidirectional', [[false, 'Aus'], [true, 'An']]) +
    `</div>`;
}

function downscalerHtml() {
  return `<div class="sec">Downscaler – Ressourcen sparen</div><div class="desc">Render-Auflösung</div>` +
    valueChips('renderScale', [[100, '100 %'], [85, '85 %'], [75, '75 %'], [66, '66 %'], [50, '50 %']]) +
    `<div class="desc">Unter 100 % rechnen Frame-Generierung und Upscaler auf weniger Pixeln; Windows skaliert das Bild am Ende hoch.</div>` +
    sw('downscaleToDisplay', 'Auf Anzeigegröße verkleinern', 'Videos, die größer sind als ihr Fenster (4K, kleines Fenster), vorab verkleinern');
}

function rtxHtml() {
  if (!gpu || !gpu.nvidia) return '';
  const paused = S.rtxVideo && rtxSuspended ? `<div class="msg err">RTX Video ist pausiert: der Grafiktreiber ist kurz hintereinander abgestürzt. <button class="btn small" data-act="rtx-resume">Wieder einschalten</button></div>` : '';
  let h = `<div class="sec">NVIDIA RTX Video</div>` + paused + sw('rtxVideo', 'RTX Video Super Resolution (Treiber-KI)', S.rtxVideo
    ? 'An – das Video wird direkt angezeigt, der NVIDIA-Treiber rechnet es mit seiner KI hoch. Frame-Generierung, FluxPlayer-Upscaler und Bildeinstellungen ruhen.'
    : 'Aus – FluxPlayer rechnet selbst (mit Frame-Generierung). An: der NVIDIA-Treiber übernimmt das Hochrechnen – sehr gut bei Realfilm, aber ohne Frame-Generierung.');
  if (gpu.rtx === false) h += `<div class="msg err">${esc(gpu.name || 'Diese NVIDIA-Karte')} hat keine Tensor-Kerne – RTX Video braucht eine GeForce RTX (20er-Serie oder neuer).</div>`;
  if (S.rtxVideo) {
    h += sw('rtxFrameGen', 'Frame-Generierung dazu (experimentell)', S.rtxFrameGen
      ? 'An – FluxPlayer erzeugt die Zwischenbilder in Originalgröße, kodiert sie live (H.264, Grafikkarte) und gibt sie als Video an den Treiber, RTX Video rechnet hoch. Etwa 0,1–0,2 s Verzögerung (der Ton wird angeglichen), etwas Kodierverlust.'
      : 'Aus – RTX Video zeigt das Video mit seiner Original-Bildrate. An: Zwischenbilder von FluxPlayer, Hochrechnen vom Treiber.');
    if (S.rtxFrameGen && S.frameGenMode === 'OFF') h += `<div class="msg">Frame-Generierung ist auf „Aus“ – im Menü „Frame-Generierung“ einen Modus wählen.</div>`;
    if (S.rtxFrameGen && rtxFgFailed) h += `<div class="msg err">Geht hier nicht: ${esc(rtxFgFailed)} – es läuft nur RTX Video.</div>`;
    h += rtxDiagHtml();
    h += `<div class="desc">Im Treiber: NVIDIA App → System → Video → „RTX Video Enhancement“ → Super Resolution (Qualität 4 ausprobieren) – oder NVIDIA Systemsteuerung → Video → „Videobildeinstellungen anpassen“. ` +
      `Den Status dort prüfen, während das Video läuft (nicht pausiert) und vergrößert angezeigt wird, am besten im Vollbild (F) und mit geschlossenem Menü. ` +
      `Gegentest: ein YouTube-Video in Edge oder Chrome im Vollbild – bleibt der Status auch dort inaktiv, liegt es am Treiber bzw. an Windows (Treiber aktualisieren, nach dem Umschalten von Super Resolution den Player neu starten). Bei Laptops muss FluxPlayer auf der NVIDIA-Grafik laufen.</div>`;
  }
  return h;
}

/** Prüfliste, warum der NVIDIA-Treiber (nicht) hochrechnet – nach den Bedingungen in Chromium und im Treiber. */
function rtxDiagHtml() {
  const rows = [];
  const row = (state, text) => rows.push(`<div><span class="${state === true ? 'ok' : state === false ? 'no' : 'q'}">${state === true ? '✓' : state === false ? '✗' : '?'}</span> ${text}</div>`);
  const d = gpuDiag;
  if (gpu && gpu.remembered) row(null, `NVIDIA-Karte gerade nicht gemeldet – zuletzt erkannt: ${esc(gpu.name)} (wird nachgeprüft)`);
  if (d && d.nvidiaDriver) row(d.nvidiaDriver >= 545.84, `NVIDIA-Treiber ${d.nvidiaDriver.toFixed(2).replace('.', ',')}` + (d.nvidiaDriver >= 545.84 ? '' : ' – für RTX-20-Karten mindestens 545.84 nötig'));
  else row(null, 'NVIDIA-Treiberversion unbekannt');
  if (d && d.overlays) row(d.overlays.directComposition !== false, d.overlays.supportsOverlays ? 'Hardware-Overlays verfügbar' : 'Overlays über Windows (DirectComposition)' + (d.overlays.directComposition === false ? ' – nicht verfügbar' : ''));
  if (current && V.videoWidth) {
    const r = V.getBoundingClientRect();
    const dw = Math.round(r.width * devicePixelRatio); const dh = Math.round(r.height * devicePixelRatio);
    const up = dh > V.videoHeight * 1.05;
    row(up, `Video ${V.videoWidth}×${V.videoHeight} → angezeigt ${dw}×${dh}` + (up ? ' (wird vergrößert)' : ' – wird nicht vergrößert, dann bleibt RTX Video inaktiv (Fenster größer/Vollbild oder kleineres Video)'));
    if (V.videoHeight > 1440 || V.videoHeight < 360) row(false, 'RTX Video arbeitet mit Videos zwischen 360p und 1440p');
    const codec = stream && !(stream instanceof EnhanceStream) ? 'h264' : currentInfo && currentInfo.video ? currentInfo.video.codec : null;
    if (codec && d && d.decodeProfiles && d.decodeProfiles.length) {
      const key = { h264: 'h264', hevc: 'hevc', vp9: 'vp9', vp8: 'vp8', av1: 'av1' }[codec];
      const hw = key ? d.decodeProfiles.some((p) => p.startsWith(key)) : false;
      row(hw, `Codec ${codec.toUpperCase()}: ` + (hw ? 'Hardware-Dekodierung' : 'nur Software-Dekodierung – dann gibt es kein Overlay und keine NVIDIA-Hochskalierung' + (codec === 'av1' ? ' (AV1 kann erst die RTX-30-Serie)' : '')));
    } else if (codec) row(codec === 'av1' ? false : null, `Codec ${codec.toUpperCase()}` + (codec === 'av1' ? ' – eine RTX 20 dekodiert AV1 nur in Software, dann greift RTX Video nicht' : ' (Hardware-Dekodierung nicht feststellbar)'));
    else row(null, 'Codec unbekannt' + (mediaStatus && mediaStatus.available ? '' : ' (mit FFmpeg prüft FluxPlayer den Codec)'));
  } else row(null, 'Ein Video abspielen, dann zeigt die Prüfung mehr');
  if (S.mirrorTarget && typeof mirror !== 'undefined' && mirror) row(false, 'Während der Spiegelung rechnet FluxPlayer selbst – dort greift RTX Video nicht');
  return `<div class="diag">${rows.join('')}</div>`;
}

function upscalerHtml() {
  let h = rtxHtml();
  if (rtxOn) h += `<div class="desc" style="margin-top:10px">Die folgenden FluxPlayer-Einstellungen gelten wieder, sobald RTX Video aus ist.</div>`;
  h += sw('upscalerEnabled', 'Upscaler', S.upscalerEnabled ? 'An – Videos werden hochgerechnet und geschärft' : 'Aus – Bild wird nur von der GPU gefiltert');
  h += `<div class="sec">Steuerung</div><div class="chips">${chip(S.upscalerAuto, 'set', 'data-key="upscalerAuto" data-value="true"', 'Automatisch')}${chip(!S.upscalerAuto, 'set', 'data-key="upscalerAuto" data-value="false"', 'Selbst bestimmen')}</div>`;
  if (S.upscalerAuto) {
    const ct = ['film', 'anime'].includes(S.upscaleContent) ? S.upscaleContent : 'auto';
    h += `<div class="desc">Misst die Rechenzeit auf deiner Grafikkarte und nimmt das Beste, das ins Zeitbudget passt (Kantenadaptiv → KI S → KI M → KI VL).</div>`;
    h += sw('upscaleAiFilm', 'KI auch bei Filmen & Spielen', S.upscaleAiFilm !== false
      ? 'An – deutlich schärfer (gemessen bis +2 dB); feine Naturtexturen wie Kies oder Laub können leicht gemalt wirken'
      : 'Aus – KI nur bei Anime/Zeichentrick, sonst Kantenadaptiv (natürlicher, etwas weicher)');
    const realEntry = (D.autoReal || []).map((id) => D.catalog.find((c) => c.id === id)).find((e) => e && customList.includes(e.fileName));
    const ravu = D.catalog.find((c) => c.id === (D.autoReal || [])[0]);
    h += realEntry
      ? `<div class="desc" style="color:var(--accent-text)">Filme & Spiele: ${esc(realEntry.name)} (natürlicher als Anime4K) · Anime: Anime4K</div>`
      : `<div class="desc">Tipp: ${esc(ravu ? ravu.name : 'RAVU-Lite AR')} laden – dann nimmt die Automatik bei Filmen & Spielen dieses Realfilm-Modell (wirkt natürlicher als Anime4K).</div>` +
        (ravu ? `<button class="btn small" data-act="catalog-download" data-id="${esc(ravu.id)}" ${downloads[ravu.id] ? 'disabled' : ''}>${downloads[ravu.id] ? 'Wird geladen…' : esc(ravu.name) + ' laden'}</button>` : '');
    const plus = (D.autoAnimePlus || []).map((id) => D.catalog.find((c) => c.id === id)).filter(Boolean);
    const plusInst = plus.filter((e) => customList.includes(e.fileName));
    if (plusInst.length) h += `<div class="desc" style="color:var(--accent-text)">Starke Grafikkarte: Die Automatik geht bei Anime über KI VL hinaus bis ${esc(plusInst[plusInst.length - 1].name)}, wenn es ins Zeitbudget passt.</div>`;
    else if (plus.length) {
      h += `<div class="desc">Für starke PCs: ${esc(plus.map((e) => e.name).join(' und '))} laden – dann nimmt die Automatik bei Anime ein noch genaueres Netz als Anime4K, sobald die Grafikkarte es schafft (gemessen bis 45 dB statt 42,5 dB).</div><div style="display:flex;gap:8px;flex-wrap:wrap">` +
        plus.map((e) => `<button class="btn small" data-act="catalog-download" data-id="${esc(e.id)}" ${downloads[e.id] ? 'disabled' : ''}>${downloads[e.id] ? 'Wird geladen…' : esc(e.name) + ' laden'}</button>`).join('') + `</div>`;
    }
    if (S.upscaleAiFilm === false) {
      h += `<div class="sec">Inhalt</div><div class="chips">` +
        chip(ct === 'auto', 'set', 'data-key="upscaleContent" data-value="auto"', 'Automatisch erkennen') +
        chip(ct === 'film', 'set', 'data-key="upscaleContent" data-value="film"', 'Film & Spiele') +
        chip(ct === 'anime', 'set', 'data-key="upscaleContent" data-value="anime"', 'Anime & Zeichentrick') + `</div>`;
      if (ct === 'auto' && R && current) h += `<div class="desc">${esc(R.contentLabel)}</div>`;
    }
  } else {
    h += `<div class="sec">Modell</div>`;
    for (const u of D.upscalers.filter((x) => x.id !== 'OFF' && x.id !== 'CUSTOM' && x.id !== 'REAL')) h += `<label class="opt"><input type="radio" name="upm" data-act="upscaler-model" data-value="${u.id}" ${S.upscaler === u.id ? 'checked' : ''}><div><div class="t">${esc(u.label)}</div><div class="desc">${esc(u.description)}</div></div></label>`;
    h += `<div class="sec">Heruntergeladen & eigene</div>`;
    if (!customList.length) h += `<div class="desc">Noch keine – im Katalog gibt es RAVU, NNEDI3, FSRCNNX und weitere Anime4K-Netze.</div>`;
    for (const n of customList) {
      const e = D.catalog.find((c) => c.fileName === n);
      h += `<div class="opt"><input type="radio" name="upm" data-act="custom-use" data-name="${esc(n)}" ${S.upscaler === 'CUSTOM' && S.customUpscaler === n ? 'checked' : ''}><div style="flex:1"><div class="t">${esc(e ? e.name : n)}</div><div class="desc">${e ? `${esc(e.speed)} · Aufwand ${esc(e.costLabel)}` : 'Eigene Datei'}</div></div><button class="icon" data-act="custom-delete" data-name="${esc(n)}" title="Entfernen">🗑</button></div>`;
    }
    h += `<div class="sec">Hochrechnen auf</div>` + valueChips('upscaleFactor', D.factors.map((f) => [f.factor, f.factor ? esc(f.label) : 'Auto (Anzeige)']));
    h += `<div class="desc">Eigene Faktoren von 1,1× bis 8×, z. B. 1,7× für 720p → 1224p. KI-Modelle rechnen je Durchgang 2×.</div>`;
  }
  h += `<div style="display:flex;gap:8px;margin-top:10px"><button class="btn primary small" data-act="panel" data-panel="catalog">Weitere Upscaler herunterladen…</button><button class="btn small" data-act="custom-import">Datei laden…</button></div>`;
  h += `<div class="sec">Beste Qualität: vorberechnen</div><div class="desc">Große KI-Netze (Real-ESRGAN, Real-CUGAN) sind für Echtzeit zu schwer. „Video verbessern“ rechnet die Datei einmal im Hintergrund hoch und speichert sie neu.</div>` +
    `<button class="btn small" data-act="panel" data-panel="enhance">Video verbessern…</button>`;
  h += valueSlider('sharpness', 0, 100, 1);
  h += sw('zoomUpscale', 'Zoom-Ausschnitt hochrechnen', 'Beim Hineinzoomen nur den sichtbaren Teil bis 8× hochrechnen – schärfer und sparsamer');
  if (R && R.upscaleInfo && S.upscalerEnabled) h += `<div class="info">Aktuell: ${esc(R.upscaleInfo)}</div>`;
  h += downscalerHtml();
  h += `<div class="desc" style="margin-top:12px">Upscale-Chip: Klick = an/aus, Rechtsklick = diese Einstellungen. KI-Modelle: Anime4K von bloc97 (MIT-Lizenz).</div>`;
  return h;
}

// ------------------------------------------------------------------ Video verbessern (KI, vorberechnet)
const ipcMsg = (e) => String((e && e.message) || e).replace(/^Error invoking remote method '[^']+': (Error: )?/, '');
const fmtSpan = (sec) => {
  const s = Math.max(0, Math.round(sec || 0));
  if (s < 60) return s + ' s';
  if (s < 3600) return Math.round(s / 60) + ' min';
  const h = Math.floor(s / 3600);
  const m = Math.round((s % 3600) / 60);
  return h + ' h' + (m ? ' ' + m + ' min' : '');
};
/** Quelle für „Video verbessern“: eingefügter Link, sonst die geöffnete Datei bzw. das geöffnete Internetvideo. */
const localFile = () => enhanceUi.link || (current && (current.kind === 'file' || (current.kind === 'url' && /^https?:/i.test(current.src))) ? current.src : null);
const isLink = (s) => /^https?:\/\//i.test(String(s || ''));

function enhanceOpts() {
  if (!enhanceUi.opts) {
    const screenH = Math.round(screen.height * (window.devicePixelRatio || 1));
    enhanceUi.opts = { preset: R && R.contentAnime ? 'anime' : 'real', targetHeight: screenH >= 2000 ? 2160 : screenH >= 1400 ? 1440 : 1080, fps: 0, range: 'all', from: 0, to: 0, maxQuality: false };
  }
  return enhanceUi.opts;
}

/** Optionen für den Hauptprozess (Startstelle = aktuelle Wiedergabeposition, wenn gewählt) */
function enhanceRequest() {
  const o = enhanceOpts();
  const req = { preset: o.preset, targetHeight: o.targetHeight, fps: o.fps || 0, maxQuality: !!o.maxQuality, startAt: 0, endAt: 0 };
  if (o.range === 'here' && !enhanceUi.link) req.startAt = Math.floor(V.currentTime);
  if (o.range === 'cut' && o.to > o.from) { req.startAt = o.from; req.endAt = o.to; }
  return req;
}

/** „1:02:03“, „12:30“, „75“ oder „12,5“ -> Sekunden (NaN bei Unsinn) */
function parseClock(text) {
  const t = String(text || '').trim().replace(',', '.');
  if (!t) return NaN;
  const parts = t.split(':').map(Number);
  if (parts.some((x) => !Number.isFinite(x) || x < 0) || parts.length > 3) return NaN;
  return parts.reduce((acc, x) => acc * 60 + x, 0);
}

async function refreshEnhancePreview(force) {
  const file = localFile();
  const key = file + '|' + JSON.stringify(enhanceOpts()); // ohne die laufende Position (sonst jede Sekunde neu prüfen)
  if (!file) { enhanceUi.preview = null; renderPanel(); return; }
  if (!force && enhanceUi.previewFor === key) return;
  enhanceUi.previewFor = key;
  try {
    enhanceUi.status = await flux.enhance.status();
    enhanceUi.preview = await flux.enhance.plan(file, enhanceRequest());
  } catch (e) { enhanceUi.preview = null; enhanceUi.msg = '✗ ' + ipcMsg(e); }
  if (panel === 'enhance') renderPanel();
}

function onEnhanceProgress(v) {
  const was = enhanceJob;
  enhanceJob = v;
  const preview = stream instanceof EnhanceStream && stream.job.id === v.id ? stream : null;
  if (preview) {
    preview.update(v);
    if (v.finished && !v.error && !v.cancelled) {
      // fertig: nahtlos auf die fertige Datei wechseln (sie beginnt bei der Startstelle)
      const pos = Math.max(0, V.currentTime - (v.plan.startAt || 0));
      const wasPaused = V.paused;
      playList([{ src: v.output, title: baseName(v.output), kind: 'file' }], 0, pos);
      if (wasPaused) setTimeout(() => V.pause(), 300);
    } else if (v.finished) {
      stopStream();
      showError(v.cancelled ? 'Verbessern abgebrochen – Vorschau beendet.' : v.paused ? 'Verbessern angehalten – Vorschau beendet. „Fortsetzen“ rechnet ab dem letzten fertigen Abschnitt weiter.' : 'Vorschau beendet: ' + v.error);
    }
  } else if (enhanceUi.autoWatch && !enhanceUi.watching && !v.finished && v.segments > 0 && v.headStart === 0) {
    enhanceUi.watching = true;
    watchEnhance();
  }
  if (v.finished && (!was || !was.finished || was.id !== v.id)) {
    enhanceUi.hideDone = false;
    if (v.paused) feedback('Verbessern angehalten – der Zwischenstand ist gespeichert', 2600);
    else if (!v.error && !v.cancelled) feedback('Video verbessert: ' + v.output.split(/[\\/]/).pop(), 4000);
    else if (v.error) feedback('Video verbessern fehlgeschlagen' + (v.resumable ? ' – Zwischenstand ist gespeichert' : ''), 3000);
    // Liste der unterbrochenen Aufträge aktualisieren
    flux.enhance.status().then((st) => { enhanceUi.status = st; if (panel === 'enhance') renderPanel(); }).catch(() => {});
  }
  updateEnhanceChip();
  if (panel === 'enhance' || panel === 'menu') renderPanel();
}

function updateEnhanceChip() {
  const c = $('#enhance-chip');
  if (!c) return;
  const j = enhanceJob;
  const show = j && (!j.finished || (!j.cancelled && !enhanceUi.hideDone && panel !== 'enhance'));
  c.hidden = !show;
  if (!show) return;
  c.textContent = !j.finished ? `✦ Verbessern ${Math.round(j.fraction * 100)} %` + (j.fps > 0 ? ` · noch ${fmtSpan(j.eta)}` : '')
    : j.paused ? `✦ Verbessern angehalten (${Math.round(j.fraction * 100)} %)` : j.error ? '✦ Verbessern fehlgeschlagen' : '✦ Video verbessert – ansehen';
  c.classList.toggle('err', !!j.error);
}

/** Vorschau öffnen: fertige Abschnitte abspielen, während der Rest noch rechnet. */
function watchEnhance() {
  const j = enhanceJob;
  if (!j || j.finished || !j.segments) return;
  enhanceUi.watching = true;
  closePanel();
  const name = baseName(j.output);
  playList([{ src: j.output, title: name + ' – Vorschau', kind: 'enhance', job: j }], 0, j.plan.startAt || 0);
}

async function startEnhance() {
  const file = localFile();
  if (!file) return;
  enhanceUi.msg = null;
  const st = enhanceUi.status = await flux.enhance.status();
  if (!st.ffmpeg) { enhanceUi.msg = '✗ Dafür wird FFmpeg gebraucht (einmalig ≈ 90 MB).'; renderPanel(); return; }
  const preset = st.presets.find((p) => p.id === enhanceOpts().preset) || st.presets[0];
  const need = [[preset.tool, preset.toolName]];
  if (enhanceUi.preview && enhanceUi.preview.web) need.push(['ytdlp', 'yt-dlp']);
  for (const [tool, name] of need) {
    if (st.tools[tool]) continue;
    if (!st.canDownload) { enhanceUi.msg = '✗ ' + name + ' fehlt (Download nur unter Windows).'; renderPanel(); return; }
    enhanceUi.dl = { name, p: 0 };
    renderPanel();
    const off = flux.on('enhance:download-progress', (x) => { enhanceUi.dl = { name, p: x.p }; if (panel === 'enhance') renderPanel(); });
    try { await flux.enhance.download(tool); } catch (e) { enhanceUi.msg = '✗ Download fehlgeschlagen: ' + ipcMsg(e); }
    off();
    enhanceUi.dl = null;
    if (enhanceUi.msg) { renderPanel(); return; }
  }
  try {
    enhanceJob = await flux.enhance.start(file, enhanceRequest());
    enhanceUi.hideDone = false;
    enhanceUi.watching = false;
  } catch (e) { enhanceUi.msg = '✗ ' + ipcMsg(e); }
  updateEnhanceChip();
  renderPanel();
}

/** angehaltene/unterbrochene Verbesserung fortsetzen (ab dem letzten fertigen Abschnitt) */
async function resumeEnhance(id) {
  enhanceUi.msg = null;
  try {
    enhanceJob = await flux.enhance.resume(id);
    enhanceUi.hideDone = false;
    enhanceUi.watching = false;
    feedback('Verbessern geht weiter' + (enhanceJob.resumedFrom > 0 ? ` – ab ${Math.round(enhanceJob.resumedFrom * 100)} %` : ''), 2200);
  } catch (e) { enhanceUi.msg = '✗ ' + ipcMsg(e); openPanel('enhance'); }
  updateEnhanceChip();
  if (panel === 'enhance' || panel === 'menu') renderPanel();
}

const discardBtn = (id) => (enhanceUi.confirmDiscard === id
  ? `<button class="btn small danger" data-act="enhance-discard" data-id="${esc(id)}" title="Die schon gerechneten Abschnitte gehen verloren">Wirklich löschen?</button>`
  : `<button class="btn small" data-act="enhance-discard" data-id="${esc(id)}" title="Zwischenstand löschen">Verwerfen</button>`);

/** Liste der unterbrochenen/angehaltenen Verbesserungen (Zwischenstand auf der Platte) */
function enhanceInterruptedHtml() {
  const list = ((enhanceUi.status && enhanceUi.status.interrupted) || []);
  if (!list.length) return '';
  const busy = enhanceJob && !enhanceJob.finished;
  let h = `<div class="sec">Unterbrochen – Zwischenstand gespeichert</div>`;
  for (const i of list) {
    const why = i.reason === 'crash' ? 'abgebrochen durch Absturz' : i.reason === 'quit' ? 'beim Beenden angehalten' : i.reason === 'error' ? 'Fehler: ' + (i.error || '') : 'angehalten';
    const range = i.startAt || i.endAt ? ` · ${fmtTime(i.startAt)}–${i.endAt ? fmtTime(i.endAt) : 'Ende'}` : '';
    h += `<div class="enh-saved"><div class="grow"><div class="t">${i.url ? '🌐 ' : ''}${esc(i.name)}</div>` +
      `<div class="meta">${Math.round(i.fraction * 100)} % fertig${i.out ? ' · ' + esc(i.out) : ''}${range}${i.bytes ? ' · belegt ' + fmtSize(i.bytes) : ''} · ${esc(why)}</div>` +
      `<progress max="1" value="${i.fraction}"></progress></div>` +
      `<button class="btn small primary" data-act="enhance-resume" data-id="${esc(i.id)}" ${busy ? 'disabled title="Es läuft gerade eine andere Verbesserung"' : ''}>Fortsetzen</button>` +
      discardBtn(i.id) + `</div>`;
  }
  return h;
}

function enhanceHtml() {
  let h = `<div class="desc">Rechnet das Video einmal mit einem großen KI-Netz hoch und speichert es als neue Datei – viel besser als jeder Echtzeit-Upscaler, braucht aber Zeit auf der Grafikkarte (Vulkan, z. B. RTX 2070 Super). Danach läuft es mit Frame-Generierung wie jedes andere Video.</div>`;
  const j = enhanceJob;
  if (j && !j.finished && !j.plan) {
    const f = j.download ? j.download.fraction : 0;
    h += `<div class="sec">${esc(j.stage)}</div><progress max="1" value="${f}"></progress>` +
      `<div class="info">${Math.round(f * 100)} %${j.download && j.download.part ? ' (' + esc(j.download.part) + ')' : ''}${j.title ? ' · ' + esc(j.title) : ''}</div>` +
      `<div class="desc">${esc(j.url || '')}<br>Danach wird es verbessert – „Schon ansehen“ geht, sobald der erste Abschnitt fertig ist.</div>` +
      `<div style="display:flex;gap:8px;flex-wrap:wrap"><button class="btn small" data-act="enhance-pause">Pausieren</button><button class="btn small" data-act="enhance-cancel">Abbrechen</button></div>`;
    return h;
  }
  if (j && !j.finished) {
    h += `<div class="sec">${esc(j.stage)}</div><progress max="1" value="${j.fraction}"></progress>` +
      `<div class="info">${Math.round(j.fraction * 100)} % · Bild ${j.done} von ${j.total}` + (j.fps > 0 ? ` · ${j.fps.toFixed(1).replace('.', ',')} Bilder/s · noch ${fmtSpan(j.eta)}` : ' · Geschwindigkeit wird gemessen …') + `</div>` +
      `<div class="desc">${esc(j.plan.src)} → ${esc(j.plan.out)} (${j.plan.scale}× KI${j.plan.tta ? ', maximale Qualität' : ''})` + (j.plan.deinterlace ? ' · Halbbilder getrennt' : '') + ` · ${String(Math.round(j.plan.fps * 100) / 100).replace('.', ',')} Bilder/s` +
      (j.plan.startAt || j.plan.endAt ? ` · Ausschnitt ${fmtTime(j.plan.startAt)}–${fmtTime(j.plan.endAt || j.plan.duration)}` : '') + `<br>Ziel: ${esc(j.output)}</div>` +
      (j.resumedFrom > 0 ? `<div class="desc">Fortgesetzt bei ${Math.round(j.resumedFrom * 100)} % – die fertigen Abschnitte von vorher werden weiterverwendet.</div>` : '') +
      `<div style="display:flex;gap:8px;flex-wrap:wrap"><button class="btn small" data-act="enhance-pause" title="Anhalten – fertige Abschnitte bleiben gespeichert, auch über einen Neustart hinweg">Pausieren</button>` +
      `<button class="btn small" data-act="enhance-cancel" title="Beenden und alles Gerechnete löschen">Abbrechen</button></div>` +
      `<div class="desc">Der Fortschritt wird laufend gespeichert: nach einem Absturz, Stromausfall oder Beenden geht es beim nächsten Start ab dem letzten fertigen Abschnitt weiter.</div>`;
    h += `<div class="sec">Schon ansehen</div>`;
    if (!j.segments) h += `<div class="desc">Sobald der erste Abschnitt fertig ist, lässt sich das Video schon ansehen, während der Rest noch rechnet.</div>`;
    else {
      const hs = j.headStart;
      h += `<div class="desc">Fertig bis ${fmtTime(j.ready)}. ` + (hs === 0 ? 'Die Berechnung ist schnell genug – läuft ohne Pausen.'
        : hs == null ? 'Geschwindigkeit wird gemessen …'
          : `Ohne Pausen bis zum Ende ab in ca. ${fmtSpan(hs)} (Rechnen ist langsamer als das Video). Früher geht auch – dann hält das Bild an, bis der nächste Abschnitt fertig ist.`) + `</div>` +
        `<div style="display:flex;gap:8px;flex-wrap:wrap;align-items:center"><button class="btn primary small" data-act="enhance-watch">Jetzt ansehen</button>` +
        (hs ? chip(!!enhanceUi.autoWatch, 'enhance-auto', `data-value="${!enhanceUi.autoWatch}"`, 'Automatisch starten, sobald es reicht') : '') + `</div>`;
    }
    return h;
  }
  if (j && j.finished && (j.paused || j.resumable) && ((enhanceUi.status && enhanceUi.status.interrupted) || []).some((x) => x.id === j.id)) {
    h += j.paused ? `<div class="msg">${j.reason === 'quit' ? 'Unterbrochen' : 'Angehalten'} bei ${Math.round(j.fraction * 100)} % – fertige Abschnitte sind gespeichert.</div>`
      : msgHtml('✗ ' + j.error + ' – der Zwischenstand ist gespeichert.');
    h += `<div style="display:flex;gap:8px;flex-wrap:wrap;margin:8px 0"><button class="btn primary small" data-act="enhance-resume" data-id="${esc(j.id)}">${j.paused ? 'Fortsetzen' : 'Erneut versuchen'}</button>` +
      discardBtn(j.id) +
      `<button class="btn small" data-act="enhance-new">Später / anderes Video</button></div>`;
    return h + (enhanceUi.msg ? msgHtml(enhanceUi.msg) : '');
  }
  if (j && j.finished) {
    if (j.error) h += msgHtml('✗ ' + j.error);
    else if (j.cancelled) h += msgHtml('Abgebrochen');
    else {
      h += `<div class="msg">Fertig: ${esc(j.output)}</div><div style="display:flex;gap:8px;margin:8px 0"><button class="btn primary small" data-act="enhance-play">Abspielen</button><button class="btn small" data-act="enhance-reveal">Im Ordner zeigen</button></div>`;
    }
    h += `<button class="btn small" data-act="enhance-new">Neues Video verbessern</button>`;
    return h;
  }
  h += enhanceInterruptedHtml();
  const file = localFile();
  const linkRow = `<div class="url-row" style="margin-top:6px"><input id="enh-url" class="field" type="text" placeholder="Link einfügen: YouTube & Co. oder Video-Adresse (.mp4, .m3u8)" spellcheck="false" value="${esc(enhanceUi.link || '')}"><button class="btn" data-act="enhance-link">Übernehmen</button></div>`;
  h += `<div class="sec">Quelle</div>`;
  if (!file) {
    return h + `<div class="desc">Öffne eine Videodatei oder ein Internetvideo – oder füge einen Link ein.</div>` + linkRow + (enhanceUi.msg ? msgHtml(enhanceUi.msg) : '') +
      `<div class="desc">Links werden zuerst geladen (Webseiten wie YouTube mit yt-dlp, direkte Adressen mit FFmpeg) und dann verbessert. Bitte nur Videos verwenden, die du herunterladen darfst.</div>`;
  }
  const o = enhanceOpts();
  const st = enhanceUi.status;
  const pv = enhanceUi.preview;
  if (enhanceUi.previewFor !== file + '|' + JSON.stringify(o)) setTimeout(() => refreshEnhancePreview(false), 0);
  const srcName = isLink(file) ? (pv && pv.title && !pv.web ? pv.title : file.replace(/^https?:\/\/(www\.)?/i, '').slice(0, 70)) : (current && current.src === file ? current.title : baseName(file));
  h += `<div class="info">${isLink(file) ? '🌐 ' : ''}${esc(srcName)}`;
  if (pv && pv.info && pv.info.video) {
    const v = pv.info.video;
    h += ` · ${v.width}×${v.height} · ${(v.fps || 0).toFixed(2).replace('.', ',')} fps` + (v.interlaced ? ' · Halbbilder' : '') + ` · ${fmtTime(pv.info.duration)}`;
  }
  h += `</div>`;
  if (enhanceUi.link) h += `<button class="btn small" data-act="enhance-link-clear">✕ Link verwerfen</button>`;
  else h += linkRow;
  if (pv && pv.web) h += `<div class="desc">Webseite – das Video wird mit yt-dlp geladen (bis 1080p)${st && st.tools && !st.tools.ytdlp ? '; yt-dlp kommt beim Start dazu (≈ 17 MB, Unlicense)' : ''}. Auflösung und Dauer zeigen sich nach dem Laden. Bitte nur Videos verwenden, die du herunterladen darfst.</div>`;
  else if (pv && pv.error) h += msgHtml('✗ ' + pv.error);
  else if (isLink(file)) h += `<div class="desc">Wird zuerst geladen (FFmpeg, unverändert), dann verbessert – gespeichert unter Videos\\FluxPlayer.</div>`;
  h += `<div class="sec">Modell</div>`;
  for (const p of (st && st.presets) || []) {
    const inst = st.tools[p.tool];
    h += `<label class="opt"><input type="radio" name="enh" data-act="enhance-opt" data-key="preset" data-value="${p.id}" ${o.preset === p.id ? 'checked' : ''}><div><div class="t">${esc(p.label)}</div><div class="desc">${esc(p.description)}${inst ? '' : ` Wird beim Start geladen (≈ 45 MB, ${esc(p.license)}).`}</div></div></label>`;
  }
  h += `<div class="sec">Zielauflösung</div><div class="chips">` + [[1080, '1080p'], [1440, '1440p'], [2160, '4K']].map(([v, l]) => chip(o.targetHeight === v, 'enhance-opt', `data-key="targetHeight" data-value="${v}"`, l)).join('') + `</div>`;
  const here = !enhanceUi.link && current && current.src === file;
  const range = o.range === 'here' && !here ? 'all' : o.range || 'all';
  h += `<div class="sec">Abschnitt</div><div class="chips">${chip(range === 'all', 'enhance-opt', 'data-key="range" data-value="all"', 'Ganzes Video')}` +
    (here && V.currentTime > 5 ? chip(range === 'here', 'enhance-opt', 'data-key="range" data-value="here"', 'Ab aktueller Stelle (' + fmtTime(V.currentTime) + ')') : '') +
    chip(range === 'cut', 'enhance-opt', 'data-key="range" data-value="cut"', 'Ausschnitt (von – bis)') + `</div>`;
  if (range === 'cut') {
    h += `<div class="cut-row"><label>Von <input id="enh-from" class="field" type="text" value="${fmtTime(o.from || 0)}" spellcheck="false"></label>` +
      (here ? `<button class="btn small" data-act="enhance-now" data-which="from" title="Aktuelle Wiedergabeposition">◷ jetzt</button>` : '') +
      `<label>bis <input id="enh-to" class="field" type="text" value="${fmtTime(o.to || 0)}" spellcheck="false"></label>` +
      (here ? `<button class="btn small" data-act="enhance-now" data-which="to" title="Aktuelle Wiedergabeposition">◷ jetzt</button>` : '') + `</div>` +
      `<div class="chips">` + [[10, '10 s'], [30, '30 s'], [120, '2 min'], [600, '10 min']].map(([sec, l]) => chip(o.to - o.from === sec, 'enhance-quick', `data-sec="${sec}"`, (o.from ? 'ab ' + fmtTime(o.from) + ': ' : '') + l)).join('') + `</div>`;
  }
  h += `<div class="chips" style="margin-top:8px">${chip(!!o.maxQuality, 'enhance-opt', `data-key="maxQuality" data-value="${!o.maxQuality}"`, 'Maximale Qualität (8× langsamer)')}</div>` +
    `<div class="desc">Jedes Bild wird 8× gerechnet (gedreht und gespiegelt) und gemittelt – weniger Artefakte und ruhigere Details${o.preset === 'anime' ? ', bei Real-CUGAN zusätzlich mit dem „Pro“-Modell (2× und 3×)' : ''}. Für kurze Ausschnitte.</div>`;
  h += `<div class="chips" style="margin-top:8px">${chip(!!enhanceUi.autoWatch, 'enhance-auto', `data-value="${!enhanceUi.autoWatch}"`, 'Gleich ansehen, sobald es ohne Pausen reicht')}</div>` +
    `<div class="desc">Fertige Abschnitte lassen sich schon ansehen, während der Rest noch rechnet. Ist das Netz schneller als das Video, geht es sofort; sonst rechnet FluxPlayer den nötigen Vorsprung aus der gemessenen Geschwindigkeit aus.</div>`;
  if (pv && pv.plan) {
    const p = pv.plan;
    // Bilder pro Sekunde: 1 … Videobildrate (bei Halbbildern bis zur doppelten)
    const num = (x) => String(Math.round(x * 100) / 100).replace('.', ',');
    const fpsChips = [[p.baseFps, `Wie das Video (${num(p.baseFps)})`], [p.baseFps / 2, `Hälfte (${num(p.baseFps / 2)})`], [p.baseFps / 3, `Drittel (${num(p.baseFps / 3)})`]];
    if (p.maxFps > p.baseFps) fpsChips.push([p.maxFps, `Alle Halbbilder (${num(p.maxFps)})`]);
    h += `<div class="sec">Bilder pro Sekunde</div><div class="cut-row"><input id="enh-fps-range" type="range" min="1" max="${Math.floor(p.maxFps)}" step="1" value="${Math.round(p.fps)}" style="flex:1;min-width:140px">` +
      `<input id="enh-fps" class="field" type="text" value="${num(p.fps)}" spellcheck="false" style="width:64px"><span class="meta">von 1 bis ${num(p.maxFps)}</span></div>` +
      `<div class="chips">` + fpsChips.map(([v, l]) => chip(Math.abs(p.fps - v) < 0.01, 'enhance-opt', `data-key="fps" data-value="${Math.round(v * 1000) / 1000}"`, l)).join('') + `</div>` +
      `<div class="desc">Weniger Bilder = entsprechend schneller fertig (die Hälfte ≈ halbe Zeit). Die Frame-Generierung rechnet beim Abspielen die Zwischenbilder dazu; unter etwa 10 Bildern/s wird schnelle Bewegung aber unsauber.` +
      (p.deinterlace ? ' Zeilensprung erkannt (alte Kamera): mehr als ' + num(p.baseFps) + ' Bilder/s kommen aus den einzelnen Halbbildern.' : '') + `</div>`;
    const len = (p.endAt || p.duration) - p.startAt;
    h += `<div class="info">Ergebnis: ${p.outW}×${p.outH}, ${fmtTime(len)} = ${p.frames} Bilder (${p.scale}× KI` + (p.outH < p.upH ? `, dann fein verkleinert` : '') + `)<br>` +
      `Dauer: ${p.estimateSeconds < 60 ? 'unter 1 min' : 'ca. ' + fmtSpan(p.estimateSeconds)} (≈ ${String(p.framesPerSecond).replace('.', ',')} Bilder/s, ` +
      (p.estimateMeasured ? 'auf diesem PC gemessen' : 'geschätzt für eine RTX 2070 Super – nach dem ersten Lauf misst FluxPlayer selbst') + `)</div>`;
    if (p.estimateSeconds > 4 * 3600) {
      h += `<div class="msg err">Sehr lang. Schneller: einen Ausschnitt wählen${p.fps > 12 ? ', weniger Bilder pro Sekunde (z. B. ' + Math.round(p.fps / 2) + ' statt ' + Math.round(p.fps) + ' = halbe Zeit)' : ''}${p.tta ? ', ohne „Maximale Qualität“ (8× schneller)' : ''}${p.preset !== 'fast' ? ', oder „Schnell“ (um ein Vielfaches schneller)' : ''}. Die Zielauflösung ändert an der Rechenzeit kaum etwas.</div>`;
    }
    if (p.srcH >= o.targetHeight) h += `<div class="desc">Das Video hat schon diese Auflösung – das Netz entrauscht und schärft dann nur.</div>`;
  }
  if (st && !st.ffmpeg) h += `<div class="msg">Dafür wird FFmpeg gebraucht (einmalig ≈ 90 MB).</div><button class="btn small" data-act="ffmpeg-download">FFmpeg laden</button>`;
  if (enhanceUi.msg) h += msgHtml(enhanceUi.msg);
  if (enhanceUi.dl) h += `<div class="desc">${esc(enhanceUi.dl.name)} wird geladen … ${Math.round(enhanceUi.dl.p * 100)} %</div><progress max="1" value="${enhanceUi.dl.p}"></progress>`;
  else h += `<div style="margin-top:12px"><button class="btn primary" data-act="enhance-start" ${pv && (pv.plan || pv.web) ? '' : 'disabled'}>${isLink(file) ? 'Laden & verbessern' : 'Verbessern starten'}</button></div>`;
  h += `<div class="desc" style="margin-top:12px">Gespeichert wird ${isLink(file) ? 'unter Videos\\FluxPlayer' : 'neben dem Original'} als „Name (verbessert ${pv && pv.plan ? pv.plan.outH : o.targetHeight}p).mkv“ mit Originalton${isLink(file) ? '' : ' und Untertiteln'}. Läuft im Hintergrund weiter, auch wenn du etwas anderes ansiehst.</div>`;
  return h;
}

function catalogHtml() {
  let h = `<div class="desc">Getestete Upscaler direkt von den Projektseiten (gleicher Katalog wie auf Android). „Aufwand“ = Rechenzeit im Vergleich zu KI S.</div>`;
  if (catalogMsg) h += msgHtml(catalogMsg);
  let group = '';
  for (const e of D.catalog) {
    if (e.groupTitle !== group) { group = e.groupTitle; h += `<div class="sec">${esc(group)}</div>`; }
    const inst = customList.includes(e.fileName);
    const active = S.upscaler === 'CUSTOM' && S.customUpscaler === e.fileName && S.upscalerEnabled && !S.upscalerAuto;
    const btn = downloads[e.id] ? '<progress></progress>' : active ? '<span class="meta">Aktiv</span>'
      : inst ? `<button class="btn small" data-act="custom-use" data-name="${esc(e.fileName)}">Verwenden</button>` : `<button class="btn primary small" data-act="catalog-download" data-id="${e.id}">Laden</button>`;
    h += `<div class="cat-item"><div class="top"><div class="grow"><b>${esc(e.name)}</b><div class="meta">${esc(e.speed)} · Aufwand ${esc(e.costLabel)} · ${e.sizeKb >= 1024 ? (e.sizeKb / 1024).toFixed(1).replace('.', ',') + ' MB' : e.sizeKb + ' KB'} · ${esc(e.license)}</div></div>${btn}</div><div class="desc">${esc(e.description)} Quelle: ${esc(e.project)}.</div></div>`;
  }
  h += `<div class="sec">Von einer Webseite laden</div><div class="url-row"><input id="cat-url" class="field" type="text" placeholder="Adresse eines .glsl/.hook-Shaders" spellcheck="false"><button class="btn" data-act="catalog-url" ${downloads.__url ? 'disabled' : ''}>Laden</button></div>`;
  h += `<div class="desc">GitHub-Links (auch …/blob/…), Gists, GitLab, Codeberg und direkte Datei-Links. Compute-Shader (CuNNy, neue ArtCNN-Versionen) laufen nicht – ArtCNN steht oben als passende Version.</div><div class="chips">` + D.sites.map((s) => `<button class="chip" data-act="site" data-url="${esc(s.url)}">${esc(s.name)}</button>`).join('') + `</div>`;
  return h;
}

function pictureHtml() {
  let h = valueSlider('zoom', 25, 1000, 5, 'Mausrad = Zoom an der Mausposition, Ziehen = verschieben, Z = zurücksetzen.');
  h += valueChips('zoom', [[50, '50 %'], [100, '100 %'], [125, '125 %'], [150, '150 %'], [200, '200 %'], [300, '300 %']]).replace(/<div class="custom-row">[\s\S]*$/, '') + `<div style="margin-top:6px"><button class="btn small" data-act="zoom-reset">Zoom zurücksetzen</button></div>`;
  const own = S.aspect === 'CUSTOM';
  h += `<div class="sec">Seitenverhältnis</div><div class="chips">` + D.aspects.map((a) => chip(S.aspect === a.id, 'aspect', `data-value="${a.id}"`, esc(a.label))).join('') +
    chip(own, 'custom-open', 'data-key="aspectCustom" title="Eigenes Seitenverhältnis"', own ? '✎ ' + esc(ratioLabel(S.aspectCustom)) : '✎ Eigenes…') + `</div>`;
  if (panelState.custom === 'aspectCustom') h += customEditor('aspectCustom');
  const adj = R ? R.adjustments : [0, 1, 1, 1];
  const row = (i, label, min, max, step) => `<div class="desc">${label}: <b id="adj-lbl-${i}">${(+adj[i]).toFixed(2).replace('.', ',')}</b></div><div class="slider-row"><input type="range" min="${min}" max="${max}" step="${step}" value="${adj[i]}" data-adj="${i}"></div>`;
  h += `<div class="sec">Bildeinstellungen</div>` + row(0, 'Helligkeit', -0.5, 0.5, 0.01) + row(1, 'Kontrast', 0.5, 2, 0.01) + row(2, 'Sättigung', 0, 2.5, 0.01) + row(3, 'Gamma', 0.4, 2.5, 0.01);
  h += `<div style="margin-top:6px"><button class="btn small" data-act="adj-reset">Bild zurücksetzen</button></div>`;
  return h;
}

// ------------------------------------------------------------------ Qualität (Stufen eines HLS-Streams)
function qualityLevelsNow() { return hls ? PlayerFeatures.qualityLevels(hls.levels) : []; }
/** Knopf in der Steuerleiste: „Auto · 720p“ bzw. feste Stufe „1080p“; versteckt bei nur einer Qualität */
function updateQualityChip() {
  const el = $('#chip-quality');
  if (!el) return;
  const lv = qualityLevelsNow();
  el.hidden = lv.length < 2;
  if (el.hidden) return;
  const auto = hls.manualLevel < 0;
  const cur = hls.levels[hls.currentLevel];
  const h = cur && cur.height;
  el.textContent = auto ? 'Auto' + (h ? ' · ' + PlayerFeatures.qualityShort(h) : '') : (h ? PlayerFeatures.qualityShort(h) : 'Qualität');
  el.classList.toggle('on', !auto);
}
function qualityHtml() {
  const lv = qualityLevelsNow();
  if (!lv.length) return '<div class="desc">Dieses Video gibt es nur in einer Qualität.</div>';
  const manual = hls.manualLevel;
  const cur = hls.levels[hls.currentLevel];
  let h = `<label class="opt"><input type="radio" name="qual" data-act="quality" data-value="-1" ${manual < 0 ? 'checked' : ''}><div><div class="t">Automatisch</div><div class="desc">Passt sich der Verbindung an${cur && cur.height ? ' – gerade ' + PlayerFeatures.qualityShort(cur.height) : ''}</div></div></label>`;
  for (const l of lv) h += `<label class="opt"><input type="radio" name="qual" data-act="quality" data-value="${l.index}" ${manual === l.index ? 'checked' : ''}><div><div class="t">${esc(l.label)}</div><div class="desc">${esc(l.detail || '')}</div></div></label>`;
  return h;
}
/** Stufe wählen (-1 = Automatisch); wechselt sofort an derselben Stelle */
function setQuality(i) {
  if (!hls) return;
  const lv = qualityLevelsNow().find((l) => l.index === i);
  hls.currentLevel = lv ? i : -1;
  updateQualityChip();
  if (panel === 'quality') renderPanel();
  feedback('Qualität: ' + (lv ? lv.label : 'Automatisch'), 1200);
}

function speedHtml() {
  const r = V.playbackRate || 1;
  const pos = Math.round(Math.log(r / 0.0625) / Math.log(16 / 0.0625) * 1000);
  let h = `<div class="speed-big" id="speed-big">${speedLabel(r)}</div>`;
  h += `<div class="slider-row"><button class="btn small" data-act="speed-step" data-dir="-1">−</button><input id="speed-range" type="range" min="0" max="1000" step="1" value="${pos}"><button class="btn small" data-act="speed-step" data-dir="1">+</button><button class="btn small" data-act="speed" data-value="1">1×</button></div>`;
  h += `<div class="sec">Zeitlupe</div>` + valueChips('speed', [[0.0625, '1/16'], [0.1, '0,1×'], [0.15, '0,15×'], [0.2, '0,2×'], [0.25, '0,25×'], [0.33, '0,33×'], [0.5, '0,5×'], [0.75, '0,75×']], { customActive: false }).replace(/<div class="custom-row">[\s\S]*$/, '').replace(/<button class="chip[^"]*" data-act="custom-open"[^>]*>[^<]*<\/button>/, '');
  h += `<div class="sec">Schneller</div>` + valueChips('speed', [[1, '1×'], [1.25, '1,25×'], [1.5, '1,5×'], [1.75, '1,75×'], [2, '2×'], [2.5, '2,5×'], [3, '3×'], [4, '4×'], [8, '8×']]);
  h += `<div class="desc" style="margin-top:10px">Eigene Werte von 0,0625× (1/16) bis 16×, z. B. 1,37×. Unter 0,1× ohne Ton. Mit Frame-Generierung bleibt auch die Zeitlupe flüssig. Tempo beim Öffnen neuer Videos: Menü → Wiedergabe & Untertitel.</div>`;
  return h;
}

async function networkHtml() {
  const me = await flux.lan.me();
  if (panelState.browse) return libraryHtml(panelState.browse);
  let h = msgHtml(panelState.msg);
  h += sw('lanEnabled', 'FluxLink', 'Mit FluxPlayer auf dem Handy (und anderen PCs) im selben WLAN verbinden');
  if (!S.lanEnabled) return h;
  h += `<div class="sec">Kopplungscode dieses PCs</div><div style="display:flex;align-items:center;gap:10px"><div class="code">${esc(me.code.slice(0, 3))} ${esc(me.code.slice(3))}</div><button class="btn small" data-act="lan-code">Neuer Code</button></div>`;
  const mesh = me.mesh || [];
  const lanAddr = me.addresses.filter((a) => !mesh.some((m) => m.address === a));
  const portTxt = me.port && me.port !== 47821 ? ':' + me.port : '';
  h += `<div class="desc">Auf dem Handy in FluxPlayer → Geräte diesen PC antippen und den Code eingeben.${lanAddr.length ? ` Adresse für „Per IP hinzufügen“: <b>${lanAddr.map(esc).join(', ')}</b>${portTxt}` : ''}</div>`;
  if (mesh.length) {
    const nord = mesh.some((m) => m.nord);
    h += `<div class="sec">${nord ? 'NordVPN Meshnet' : 'Meshnet / Tailscale'}</div><div class="remote"><div>✓ Meshnet-Adresse dieses PCs: <b>${mesh.map((m) => esc(m.address)).join(', ')}</b>${portTxt}</div>` +
      `<div class="desc">So verbindest du Geräte darüber – auch unterwegs, ohne gemeinsames WLAN: ${nord ? 'NordVPN mit eingeschaltetem Meshnet auf beiden Geräten (gleiches Konto oder verknüpft), ' : 'das Meshnet auf beiden Geräten aktiv, '}dann auf dem Handy unter Geräte → <b>„Per IP-Adresse hinzufügen“</b> diese Adresse${nord ? ' oder den Meshnet-Namen (…<b>.nord</b>)' : ''} eingeben und einmal koppeln. Danach finden sich die Geräte von selbst wieder. ${nord ? 'Klappt Spiegeln/Senden nicht, in NordVPN → Meshnet bei diesem PC für das Handy <b>„Fernzugriff“</b> (eingehende Verbindungen) erlauben' : 'Klappt Spiegeln/Senden nicht, eingehende Verbindungen im Meshnet erlauben'} und unten die Windows-Firewall freigeben.</div></div>`;
  } else if (me.vpn && me.vpn.length) {
    h += `<div class="sec">VPN aktiv</div><div class="remote"><div style="color:var(--error)">VPN erkannt: ${me.vpn.map(esc).join(', ')}</div>` +
      `<div class="desc">VPNs wie NordVPN sperren oft das lokale Netz – dann findet das Handy den PC nicht oder kann nichts abholen. Lokal streamen geht trotzdem: In NordVPN die Einstellung <b>„Unsichtbar im LAN“ ausschalten</b> bzw. <b>„LAN-Erkennung“ erlauben</b> (Name je nach Version), oder FluxPlayer im <b>Split-Tunneling</b> vom VPN ausnehmen. Läuft NordVPN auf dem Handy, dort ebenso. Alternative: NordVPN <b>Meshnet</b> auf beiden Geräten – dann am Handy den PC über seine Meshnet-IP „Per IP hinzufügen“ (geht sogar unterwegs).</div></div>`;
  }
  h += firewallHtml();
  h += `<div class="sec">Gerätename</div><input id="dev-name" class="field" style="width:100%" value="${esc(me.name)}">`;
  h += `<div class="sec">Freigegebene Ordner</div><div class="desc">Diese Ordner sehen gekoppelte Geräte (z. B. dein Handy) und können sie streamen.</div>`;
  for (const f of S.sharedFolders || []) h += `<div class="row"><span>📁</span><div class="grow name">${esc(f)}</div><button class="icon" data-act="folder-remove" data-path="${esc(f)}" title="Entfernen">✕</button></div>`;
  h += `<button class="btn small" data-act="folder-add">Ordner hinzufügen…</button>`;
  h += `<div class="sec">Geräte im Netzwerk</div>`;
  if (!devices.length) h += `<div class="desc">Noch keine Geräte gefunden. Öffne FluxPlayer auf dem Handy (Tab „Geräte“) im selben WLAN. Klappt die automatische Suche nicht (Windows-Firewall: „Private Netzwerke“ erlauben) oder seid ihr nur über NordVPN Meshnet verbunden, unten die IP bzw. Meshnet-Adresse des Handys eingeben.</div>`;
  for (const d of devices) {
    const viaMesh = isMeshHost(d.host);
    const reachTxt = d.paired && d.online ? (d.reachable === false ? ` · <span style="color:var(--error)">erreicht diesen PC nicht (${viaMesh ? 'Meshnet-Fernzugriff/Firewall' : 'Firewall'})</span>` : d.reachable ? ' · beide Richtungen ✓' : '') : '';
    h += `<div class="row" style="cursor:default"><span class="dot ${d.online ? 'on' : ''}"></span><div class="grow"><div class="name">${esc(d.name)}</div><div class="meta">${d.platform === 'android' ? 'Android' : d.platform === 'windows' ? 'Windows' : esc(d.platform)} · ${d.online ? 'online' : 'offline'}${viaMesh && d.online ? ' über Meshnet' : ''} · ${d.paired ? 'gekoppelt' : 'nicht gekoppelt'}${reachTxt}</div></div>` +
      (d.paired && d.online ? `<button class="btn small" data-act="lan-check" data-id="${esc(d.id)}" title="Prüfen, ob das Gerät diesen PC erreicht">Prüfen</button>` : '') +
      (d.paired ? `<button class="btn small" data-act="lan-browse" data-id="${esc(d.id)}" ${d.online ? '' : 'disabled'}>Videos</button><button class="icon" data-act="lan-forget" data-id="${esc(d.id)}" title="Kopplung entfernen">✕</button>`
        : d.online ? `<button class="btn small primary" data-act="lan-pair-start" data-id="${esc(d.id)}">Koppeln</button>` : '') + `</div>`;
    if (panelState.pairing === d.id && !d.paired) {
      h += `<div class="remote"><div class="desc">Code eingeben, den FluxPlayer auf „${esc(d.name)}“ unter „Geräte“ anzeigt:</div><div class="url-row"><input id="pair-code" class="field" type="text" inputmode="numeric" maxlength="7" placeholder="123 456" autofocus><button class="btn primary" data-act="lan-pair" data-id="${esc(d.id)}">Koppeln</button></div></div>`;
    }
  }
  h += `<div class="url-row" style="margin-top:10px"><input id="lan-ip" class="field" type="text" placeholder="IP oder Meshnet-Adresse, z. B. 192.168.1.23" spellcheck="false"><button class="btn" data-act="lan-add">OK</button></div>`;
  if (me.clients.length) {
    h += `<div class="sec">Dürfen auf diesen PC zugreifen</div>`;
    for (const c of me.clients) h += `<div class="row" style="cursor:default"><span>${c.platform === 'android' ? '📱' : '💻'}</span><div class="grow name">${esc(c.name)}</div><button class="icon" data-act="lan-client-remove" data-id="${esc(c.id)}" title="Zugriff entfernen">✕</button></div>`;
  }
  const trusted = await flux.remote.trusted();
  h += `<div class="sec">Fernsteuerung ohne Nachfrage</div>`;
  if (!trusted.length) h += `<div class="desc">Keine Geräte. Fragt ein Gerät nach Fernsteuerung, kann im Dialog „künftig ohne Nachfrage erlauben“ angekreuzt werden – dann geht es vom Handy aus direkt, ohne am PC zu klicken.</div>`;
  for (const t of trusted) h += `<div class="row" style="cursor:default"><span>🖱</span><div class="grow name">${esc(t.name)}</div><button class="icon" data-act="remote-untrust" data-id="${esc(t.id)}" title="Wieder nachfragen">✕</button></div>`;
  return h;
}

/** Gerät über NordVPN Meshnet/Tailscale (100.64.0.0/10 oder *.nord)? */
function isMeshHost(h) {
  const p = String(h || '').split('.').map(Number);
  return (p.length === 4 && p[0] === 100 && (p[1] & 0xc0) === 64) || /\.nord\.?$/i.test(String(h || ''));
}

function firewallHtml() {
  if (!isWin) return '';
  if (!fwStatus) {
    refreshFirewall();
    return `<div class="sec">Windows-Firewall</div><div class="desc">Wird geprüft …</div>`;
  }
  if (fwStatus.state === 'ok') return `<div class="sec">Windows-Firewall</div><div class="desc">✓ FluxPlayer ist freigegeben – das Handy kann diesen PC erreichen.</div>`;
  const why = fwStatus.state === 'blocked' ? esc(fwStatus.reason || 'Die Windows-Firewall blockiert FluxPlayer.') : 'Status unbekannt.';
  return `<div class="sec">Windows-Firewall</div><div class="remote"><div style="color:${fwStatus.state === 'blocked' ? 'var(--error)' : 'var(--muted)'}">${why}</div>` +
    `<div class="desc">Dann kann sich das Handy nicht mit diesem PC koppeln und kein Live-Bild bzw. keine Videos von hier abholen (der PC erreicht das Handy trotzdem). Ein Klick setzt die passende Regel – Windows fragt einmal nach Administratorrechten.</div>` +
    `<button class="btn small primary" data-act="fw-allow">Windows-Firewall freigeben</button></div>`;
}

function libraryHtml(id) {
  let h = `<button class="btn small" data-act="lan-back">← Zurück</button> <b style="margin-left:8px">${esc(devName(id))}</b>` + msgHtml(panelState.msg);
  const items = panelState.items;
  if (!items) return h + '<div class="desc" style="margin-top:12px"><span class="spinner" style="display:inline-block;width:14px;height:14px;vertical-align:middle"></span> Lade Videos…</div>';
  if (!items.length) return h + `<div class="desc" style="margin-top:12px">Keine Videos freigegeben. Auf dem Handy in FluxPlayer → Geräte „Videos dieses Handys freigeben“ einschalten (und Zugriff auf Videos erlauben).</div>`;
  let folder = null;
  for (const it of items) {
    if (it.folder !== folder) { folder = it.folder; h += `<div class="sec">📁 ${esc(folder || 'Videos')}</div>`; }
    h += `<div class="row" data-act="lan-play" data-dev="${esc(id)}" data-item="${esc(it.id)}"><span>🎞</span><div class="grow"><div class="name">${esc(it.title)}</div><div class="meta">${fmtSize(it.size)}</div></div><button class="icon" data-act="lan-play-there" data-dev="${esc(id)}" data-item="${esc(it.id)}" title="Auf ${esc(devName(id))} abspielen">⇪</button></div>`;
  }
  return h;
}

/** Was gespiegelt wird: nur das FluxPlayer-Bild oder der ganze Bildschirm (zuletzt gewählt; sonst je nach laufendem Video). */
function mirrorTarget() { return S.mirrorTarget === 'player' || S.mirrorTarget === 'screen' ? S.mirrorTarget : (current ? 'player' : 'screen'); }

function mirrorSectionHtml() {
  const st = streamS();
  const target = mirrorTarget();
  let h = `<div class="sec">Live spiegeln</div><div class="chips" style="margin-bottom:6px">` +
    chip(target === 'player', 'mirror-target', 'data-v="player"', '▶ Nur FluxPlayer-Bild') +
    chip(target === 'screen', 'mirror-target', 'data-v="screen"', '🖥 Ganzer Bildschirm') + `</div>`;
  h += target === 'screen'
    ? `<div class="desc">Zeigt den kompletten Bildschirm dieses PCs – auch andere Programme, Desktop und Spiele – live auf dem anderen Gerät (mit PC-Ton); auf Wunsch steuert es Maus und Tastatur.</div>` +
      (screenShare ? '' : `<label class="switch"><div class="grow"><div>Steuerung erlauben</div><div class="desc">Das andere Gerät darf Maus und Tastatur dieses PCs bedienen</div></div><input type="checkbox" id="screen-control" ${S.shareControl !== false ? 'checked' : ''}></label>`)
    : `<div class="desc">Zeigt das fertige Bild des Players – mit Frame-Generierung, Upscaler und Zoom – live auf dem anderen Gerät (mit Ton). Ideal, wenn das Handy das Video selbst nicht so flüssig/scharf darstellen kann.</div>`;
  h += `<div class="row" data-act="panel" data-panel="stream"><span>⚙</span><div class="grow"><div class="name">Übertragung: ${esc(PRESET_NAMES[st.preset])}</div><div class="meta">${st.fps} fps · ${st.resolution ? (st.resolution === 2160 ? '4K' : st.resolution + 'p') : 'Original'} · ${st.bitrate ? st.bitrate + ' Mbit/s' : 'Bitrate automatisch'} · Puffer ${st.bufferMode === 'fixed' ? st.bufferMs + ' ms' : st.bufferMin + '–' + st.bufferMax + ' ms'}</div></div><span class="v">›</span></div>`;
  const online = devices.filter((d) => d.online && d.paired);
  if (mirror) {
    h += `<div class="remote"><b>● Spiegelung läuft</b><div class="desc">${mirror.clients} Empfänger · ${mirror.w}×${mirror.h} · ${esc(mirror.cfg.codec.startsWith('avc') ? 'H.264' : 'VP8')}</div>` +
      online.filter((d) => !mirror.targets.includes(d.id)).map((d) => `<button class="btn small" data-act="mirror-invite" data-id="${esc(d.id)}">Auch an ${esc(d.name)}</button> `).join('') +
      `<div style="display:flex;gap:8px;margin-top:8px"><button class="btn small primary" data-act="mirror-stop">Spiegelung beenden</button><button class="btn small ${panelState.sendInfo ? 'on' : ''}" data-act="mirror-send-info">ⓘ Info</button></div>` +
      (panelState.sendInfo ? `<div id="mirror-send-info" class="kv-box">${kvTable(sendInfo(mirror))}</div>` : '') + `</div>`;
  } else if (screenShare) {
    h += screenStatusHtml();
  } else if (!online.length) {
    h += `<div class="desc">Erst ein Gerät koppeln (Netzwerk).</div>`;
  } else {
    const label = target === 'screen' ? (S.shareControl !== false ? 'Spiegeln + Steuern' : 'Spiegeln') : 'Spiegeln';
    for (const d of online) h += `<div class="row" style="cursor:default"><span class="dot on"></span><div class="grow name">${esc(d.name)}</div><button class="btn small primary" data-act="mirror-start" data-id="${esc(d.id)}">${label}</button></div>`;
  }
  if (target === 'screen' || screenShare) {
    h += `<div class="desc" style="margin-top:10px">Hinweis-Leiste oben am Bildschirm zeigen für</div>` +
      valueChips('shareBanner', [[3, '3 s'], [5, '5 s'], [10, '10 s'], [30, '30 s'], [0, 'Immer'], [-1, 'Aus']], { eq: (a, b) => Number(a) === Number(b) });
  }
  return h;
}

function castHtml() {
  let h = msgHtml(panelState.msg);
  if (remote) {
    const r = remote;
    const pos = r.drag !== undefined ? r.drag : r.position;
    h += `<div class="remote"><b>Läuft auf ${esc(r.name)}</b><div>${esc(r.title)}</div><div class="desc">${r.state === 'playing' ? 'Wiedergabe' : r.state === 'paused' ? 'Pausiert' : 'Wird gestartet…'}${r.duration ? ` · ${fmtTime(pos / 1000)} / ${fmtTime(r.duration / 1000)}` : ''}</div>` +
      (r.duration ? `<input id="remote-seek" type="range" min="0" max="${r.duration}" value="${pos}" style="width:100%">` : '') +
      `<div style="display:flex;gap:8px;margin-top:8px"><button class="btn small" data-act="remote" data-cmd="seek" data-pos="${Math.max(0, r.position - 10000)}">−10 s</button><button class="btn small primary" data-act="remote" data-cmd="toggle">${r.state === 'playing' ? 'Pause' : 'Abspielen'}</button><button class="btn small" data-act="remote" data-cmd="seek" data-pos="${r.position + 10000}">+10 s</button></div>` +
      `<div style="display:flex;gap:8px;margin-top:10px"><button class="btn small" data-act="remote-end" data-back="1">Hier weiterschauen</button><button class="btn small" data-act="remote-end" data-back="0">Dort beenden</button></div></div>`;
    return h;
  }
  h += mirrorSectionHtml();
  h += screenSectionHtml();
  h += `<div class="sec">Video senden</div><div class="desc">Das aktuelle Video läuft auf dem anderen Gerät ab der aktuellen Stelle weiter; dieser PC wird zur Fernbedienung. Lokale Dateien werden dafür im WLAN freigegeben.</div>`;
  if (!current) h += `<div class="desc">Es läuft gerade kein Video.</div>`;
  const usable = devices.filter((d) => d.online);
  if (!usable.length) h += `<div class="desc">Keine Geräte gefunden – FluxPlayer auf dem Handy öffnen (Tab „Geräte“), gleiches WLAN.</div>`;
  for (const d of usable) {
    h += `<div class="row" style="cursor:default"><span class="dot on"></span><div class="grow"><div class="name">${esc(d.name)}</div><div class="meta">${d.paired ? 'gekoppelt' : 'erst koppeln (Netzwerk)'}</div></div>` +
      (d.paired ? `<button class="btn small primary" data-act="cast" data-id="${esc(d.id)}" ${current ? '' : 'disabled'}>Senden</button>` : `<button class="btn small" data-act="panel" data-panel="network">Koppeln</button>`) + `</div>`;
  }
  return h;
}

// Fernbedienungs-Schieberegler: beim Loslassen springen
document.addEventListener('change', (e) => { if (e.target.id === 'remote-seek') remoteControl('seek-drag'); });
