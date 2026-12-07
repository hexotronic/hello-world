'use strict';
/* global PlayerFeatures, ic, setIcon, flux, S, setS, V, C, D, stage, $, esc, fmtTime, fmtSpan, speedLabel, current, playlist, index, load, playList,
   openPaths, baseName, stream, hls, currentInfo, mediaStatus, R, rtxOn, zoom, zoomAt, feedback, openPanel, closePanel, renderPanel, panel, panelWide,
   panelBack, showControls, togglePlay, snapshot, resizeCanvas, chip, sw, ipcMsg, kvTable, cues, loadSeq, remote, enhanceJob, closeMedia,
   subsSettingsHtml, audioSettingsHtml, applyAudioFx, captureThumb, renderStart, PRESET_NAMES, streamS */
// Bedienung des Players: Zeitleiste mit Vorschaubild, Untertitel- und Tonspuren, Kapitel, A-B-Wiederholung, Schlaf-Timer,
// Wiedergabeliste, Mini-Player, Schnellmenü, Tastenkürzel, Medien-Info und der Einstellungs-Dialog mit Suche.

const PF = PlayerFeatures;
const clampN = (v, a, b) => Math.min(b, Math.max(a, v));

// ------------------------------------------------------------------ Zustand je Video
let chapters = [];
let subList = []; // {id, kind: 'file'|'embedded'|'loaded', label, lang, forced, default, path, index, codec, isText, content, format}
let subSel = '';
let subSel2 = '';
let cues2 = [];
let subLoading = '';
let lastCueKey = '';
let ab = { a: null, b: null };
let sleep = null; // {end: Zeitpunkt} | {atEnd: true}
let miniOn = false;
let onTop = false;
let played = new Set(); // Zufallswiedergabe: schon gespielte Einträge
let shuffleHistory = [];
let toastAction = null;
let skipShown = '';
let lastChapter = -2;
let hold = null;
let holdTimer = null;
let wheelAcc = 0;
let msTick = 0;
let lastCat = 'playback';
/** Countdown „Nächstes Video“ des laufenden Videos: Ziel (einmal gewählt, wichtig bei Zufall), abgebrochen, angezeigt */
let upNext = { idx: null, cancelled: false, armed: false };

function resetMediaState() {
  chapters = []; subList = []; subSel = ''; subSel2 = ''; cues = []; cues2 = []; subLoading = '';
  ab = { a: null, b: null };
  lastCueKey = ''; lastChapter = -2; skipShown = '';
  $('#subs').innerHTML = ''; $('#subs2').innerHTML = '';
  $('#chapter-name').textContent = ''; $('#title-sub').textContent = '';
  $('#skip-btn').hidden = true;
  upNext = { idx: null, cancelled: false, armed: false };
  $('#upnext').hidden = true;
  renderMarks();
  hidePreview();
  if (pv) { pv.removeAttribute('src'); pv.load(); pvSrc = ''; }
  if (current && index >= 0) played.add(index);
}

// ------------------------------------------------------------------ Je Video merken (Untertitel, Tonspur, Versatz, Dauer)
function fileKey() { return current && current.kind !== 'enhance' && !(current.kind === 'url' && !current.dlna && !current.remote && /\/(cast|media)\//.test(current.src)) ? current.src : null; }
function fileState() { const k = fileKey(); return (k && S.fileState && S.fileState[k]) || {}; }
function rememberFile(patch) {
  const k = fileKey();
  if (!k) return;
  if (S.rememberPerFile === false && !('dur' in patch) && !('bm' in patch)) return; // Dauer und Lesezeichen immer
  const all = { ...(S.fileState || {}) };
  const cur = { ...(all[k] || {}), ...patch };
  delete all[k];
  all[k] = cur; // ans Ende = zuletzt benutzt
  S.fileState = PF.pruneMap(all, 400);
  flux.settings.set({ fileState: S.fileState });
}
function markWatched(on) {
  if (!fileKey()) return;
  const w = { ...(S.watched || {}) };
  if (on) { if (w[current.src]) return; w[current.src] = Date.now(); } else { if (!w[current.src]) return; delete w[current.src]; }
  S.watched = PF.pruneMap(w, 1000);
  flux.settings.set({ watched: S.watched });
}
/** Beim Pausieren/Wechseln: Dauer merken, „fertig gesehen“ setzen, Vorschaubild für die Bibliothek */
function noteProgress() {
  if (!fileKey() || !(V.duration > 0) || !isFinite(V.duration)) return;
  if (Math.round(V.duration) !== fileState().dur) rememberFile({ dur: Math.round(V.duration) });
  const left = V.duration - V.currentTime;
  if (V.duration >= 30 && (V.ended || left < Math.max(10, V.duration * 0.04))) markWatched(true);
  else if (V.currentTime > 30 && left > V.duration * 0.1) markWatched(false); // erneut angefangen
  captureThumb();
}

// ------------------------------------------------------------------ Einstieg
function initPlayerUi() {
  bindSeekbar();
  flux.on('window:mini', (on) => setMiniUi(on));
  document.addEventListener('input', (e) => {
    const el = e.target;
    if (el.id === 'settings-search') renderNav();
    if (el.dataset && el.dataset.eq !== undefined) {
      const g = PF.eqGains(S.eqGains);
      g[+el.dataset.eq] = +el.value;
      const lbl = document.getElementById('eq-v-' + el.dataset.eq);
      if (lbl) lbl.textContent = (g[+el.dataset.eq] > 0 ? '+' : '') + g[+el.dataset.eq];
      setS({ eqGains: g, eqPreset: 'custom', eqOn: true });
    }
  });
  document.addEventListener('change', (e) => { if (e.target.dataset && e.target.dataset.eq !== undefined) renderPanel(); });
  // Enter in den kleinen Eingabefeldern
  document.addEventListener('keydown', (e) => {
    const id = e.target && e.target.id;
    if (e.key !== 'Enter') return;
    if (id === 'goto-input') { e.preventDefault(); gotoFromInput(); } else if (id === 'sleep-min') { e.preventDefault(); onActionExtra('sleep-custom', {}); } else if (id === 'settings-search') {
      e.preventDefault();
      const first = document.querySelector('#pn-list [data-act="settings-hit"]');
      if (first) first.click();
    }
  }, true);
  for (const ev of ['play', 'pause']) V.addEventListener(ev, () => { if ('mediaSession' in navigator) navigator.mediaSession.playbackState = V.paused ? 'paused' : 'playing'; if (panel === 'playlist') renderPanel(); });
  V.addEventListener('loadedmetadata', renderMarks);
  if ('mediaSession' in navigator) {
    const ms = navigator.mediaSession;
    const on = (a, f) => { try { ms.setActionHandler(a, f); } catch (_) { /* nicht unterstützt */ } };
    on('play', () => { if (current) V.play().catch(() => {}); });
    on('pause', () => V.pause());
    on('stop', () => V.pause());
    on('previoustrack', () => prev());
    on('nexttrack', () => next());
    on('seekbackward', (d) => seekBy(-(d.seekOffset || S.seekStep || 10)));
    on('seekforward', (d) => seekBy(d.seekOffset || S.seekStep || 10));
    on('seekto', (d) => { if (current && Number.isFinite(d.seekTime)) V.currentTime = d.seekTime; });
  }
}

/** Nach loadedmetadata: Kapitel, Untertitel (neben dem Video / eingebettet), gemerkte Tonspur, Titelzeile, Medientasten */
async function onMediaReady(seq, opts = {}) {
  if (seq !== loadSeq || !current) return;
  const info = currentInfo;
  chapters = (info && info.chapters) || [];
  renderMarks();
  updateTitleSub();
  updateMediaSession();
  const fs = fileState();
  const list = [];
  if (current.kind === 'file') {
    try {
      for (const x of await flux.files.subtitlesFor(current.src)) list.push({ id: 'f:' + x.path, kind: 'file', label: x.label, lang: x.lang, forced: x.forced, path: x.path });
    } catch (_) { /* Ordner nicht lesbar */ }
  }
  // Untertitel, die der Medienserver mitliefert
  if (current.dlna && current.sub) list.push({ id: 'u:' + current.sub, kind: 'url', url: current.sub, label: 'Vom Medienserver' });
  // Gemeinsam schauen: Untertitel-Dateien des Gastgebers
  if (current.party) for (const s of current.partySubs || []) list.push({ id: 'u:' + s.url, kind: 'url', url: s.url, lang: s.lang, label: (s.label || 'Untertitel') + ' · vom Gastgeber' });
  if (info && info.tracks) {
    for (const t of info.tracks.subs) {
      const lang = PF.langName(t.lang);
      const name = [lang, t.title && t.title !== lang ? t.title : ''].filter(Boolean).join(' – ') || 'Spur ' + (t.n + 1);
      list.push({ id: 'e:' + t.index, kind: 'embedded', index: t.index, codec: t.codec, isText: t.text, lang: t.lang, forced: t.forced, default: t.default,
        label: name + (t.forced ? ' (erzwungen)' : '') + ' · eingebettet' + (t.text ? '' : ' (Bild – nicht lesbar)') });
    }
  }
  if (seq !== loadSeq) return;
  subList = list;
  if (typeof partyMediaReady === 'function') partyMediaReady(); // Gemeinsam schauen: neues Video an die Gäste
  const remember = S.rememberPerFile !== false;
  // Tonspur (direkt abgespielt): gemerkte Spur wieder einschalten
  if (!stream && remember && fs.audio > 0) selectAudio(fs.audio, { quiet: true, noSave: true });
  // Untertitel-Versatz je Video
  if (remember) { const dl = Number.isFinite(fs.subDelayMs) ? fs.subDelayMs : 0; if (dl !== (S.subDelayMs || 0)) setS({ subDelayMs: dl }); }
  let pick = '';
  if (remember && typeof fs.sub === 'string') pick = fs.sub; // '' = bewusst aus
  else if (S.subAuto !== false) pick = autoSub();
  if (pick) await selectSub(pick, 1, { quiet: !!(remember && typeof fs.sub === 'string'), noSave: true, auto: true });
  if (remember && fs.sub2) await selectSub(fs.sub2, 2, { quiet: true, noSave: true });
  if (panel) renderPanel();
}

/** Automatische Untertitel-Wahl: Datei neben dem Video (Wunschsprache zuerst), sonst eingebettete Standardspur oder
 *  Untertitel in der eigenen Sprache, wenn der Ton fremdsprachig ist. */
function autoSub() {
  const files = subList.filter((x) => x.kind === 'file' || x.kind === 'url');
  if (files.length) { const i = PF.pickTrack(files, S.subLangs || 'de,en', { anyLang: true }); return (files[i] || files[0]).id; }
  const emb = subList.filter((x) => x.kind === 'embedded' && x.isText);
  if (!emb.length) return '';
  const def = emb.find((x) => x.default && !x.forced);
  if (def) return def.id;
  const prefs = S.subLangs || 'de,en';
  const audioLang = currentAudioLang();
  if (audioLang && PF.pickTrack([{ lang: audioLang }], prefs) < 0) { const i = PF.pickTrack(emb, prefs); if (i >= 0) return emb[i].id; }
  // erzwungene Untertitel in der Hauptsprache (fremdsprachige Stellen im Film)
  const main = prefs.split(/[,;\s]+/)[0];
  const forced = emb.find((x) => x.forced && PF.normLang(x.lang) === PF.normLang(main));
  return forced ? forced.id : '';
}

// ------------------------------------------------------------------ Untertitel
function showCue() {
  const t = V.currentTime - (S.subDelayMs || 0) / 1000;
  const a = PF.activeCues(cues, t);
  const b = PF.activeCues(cues2, t);
  const key = a.map((c) => c.start + ':' + c.end).join() + '|' + b.map((c) => c.start + ':' + c.end).join();
  if (key === lastCueKey) return;
  lastCueKey = key;
  $('#subs').innerHTML = a.filter((c) => !c.top).map((c) => `<span>${c.html}</span>`).join('');
  $('#subs2').innerHTML = a.filter((c) => c.top).map((c) => `<span>${c.html}</span>`).join('') + b.map((c) => `<span class="s2">${c.html}</span>`).join('');
}

async function selectSub(id, slot = 1, o = {}) {
  const key = slot === 2 ? 'sub2' : 'sub';
  if (!id) {
    if (slot === 2) { subSel2 = ''; cues2 = []; } else { subSel = ''; cues = []; }
    lastCueKey = ''; showCue();
    if (!o.noSave) rememberFile({ [key]: '' });
    if (!o.quiet) feedback(slot === 2 ? 'Zweiter Untertitel aus' : 'Untertitel aus', 900);
    renderIf();
    return;
  }
  let item = subList.find((x) => x.id === id);
  if (!item && id.startsWith('f:')) { item = { id, kind: 'file', path: id.slice(2), label: baseName(id.slice(2)) + ' · geladen' }; subList.push(item); }
  if (!item) return;
  const list = subList;
  try {
    if (item.content == null) {
      subLoading = id; renderIf();
      if (item.kind === 'file') { const r = await flux.files.readSubtitle(item.path); item.content = r.text; item.format = r.format; } else if (item.kind === 'url') {
        item.content = await flux.dlna.text(item.url);
        item.format = (/\.(ass|ssa|vtt|srt)(\?|$)/i.exec(item.url) || [])[1] || '';
      } else if (item.kind === 'embedded') {
        if (!o.quiet) feedback('Untertitel werden aus dem Video gelesen …', 8000);
        const r = await flux.media.extractSubtitle(current.src, item.index, item.codec);
        item.content = r.text; item.format = r.format;
      }
    }
    if (list !== subList) return; // inzwischen anderes Video
    const parsed = PF.parseSubtitles(item.content, item.format);
    if (!parsed.length) throw new Error('keine Untertitelzeilen gefunden');
    if (slot === 2) { subSel2 = id; cues2 = parsed; } else { subSel = id; cues = parsed; if (subSel2 === id) { subSel2 = ''; cues2 = []; } }
    lastCueKey = ''; showCue();
    if (!o.noSave) rememberFile({ [key]: id });
    if (!o.quiet) feedback((slot === 2 ? 'Zweiter Untertitel: ' : 'Untertitel: ') + item.label.replace(/ · .*$/, ''), 1500);
  } catch (e) {
    if (!(o.auto && o.quiet)) feedback('Untertitel: ' + ipcMsg(e), 4000);
  } finally {
    subLoading = '';
    renderIf();
  }
}

/** Untertitel-Datei ins Fenster gezogen */
async function addDroppedSubtitle(file) {
  if (!current) { feedback('Erst ein Video öffnen, dann die Untertitel hineinziehen', 2500); return; }
  const path = flux.files.pathOf(file);
  if (path) {
    const id = 'f:' + path;
    if (!subList.some((x) => x.id === id)) subList.push({ id, kind: 'file', path, label: file.name });
    await selectSub(id);
    return;
  }
  const id = 'l:' + file.name;
  subList = subList.filter((x) => x.id !== id);
  subList.push({ id, kind: 'loaded', label: file.name, content: await file.text(), format: file.name.split('.').pop().toLowerCase() });
  await selectSub(id, 1, { noSave: true });
}

function cycleSubs() {
  if (!current) return;
  const ids = ['', ...subList.filter((x) => x.kind !== 'embedded' || x.isText).map((x) => x.id)];
  if (ids.length < 2) { feedback('Keine Untertitel – Datei ins Fenster ziehen oder im Untertitel-Menü laden', 2200); return; }
  selectSub(ids[(ids.indexOf(subSel) + 1) % ids.length]);
}
const fmtDelay = (ms) => (ms > 0 ? '+' : ms < 0 ? '−' : '') + (Math.abs(ms || 0) / 1000).toFixed(Math.abs(ms) % 100 ? 2 : 1).replace('.', ',') + ' s';
function setSubDelay(ms) {
  const v = Math.round(clampN(ms, -600000, 600000) / 10) * 10;
  setS({ subDelayMs: v });
  rememberFile({ subDelayMs: v });
  lastCueKey = ''; showCue();
}
function nudgeSubDelay(ms) {
  if (!current) return;
  setSubDelay((S.subDelayMs || 0) + ms);
  feedback('Untertitel ' + fmtDelay(S.subDelayMs) + (S.subDelayMs > 0 ? ' (später)' : S.subDelayMs < 0 ? ' (früher)' : ''), 900);
  renderIf('subs');
}

// ------------------------------------------------------------------ Tonspuren
function channelsLabel(c) { return c === 1 ? 'Mono' : c === 2 ? 'Stereo' : c === 6 ? '5.1' : c === 8 ? '7.1' : c ? c + ' Kanäle' : ''; }
function audioTracks() {
  const info = currentInfo && currentInfo.tracks ? currentInfo.tracks.audio : [];
  const label = (p, t, i) => {
    const lang = PF.langName(p.lang || (t && t.language));
    const title = p.title || (t && t.label) || '';
    return { name: [lang || 'Tonspur ' + (i + 1), title && title !== lang ? title : ''].filter(Boolean).join(' – '),
      meta: [(p.codec || '').toUpperCase(), channelsLabel(p.channels), p.default ? 'Standard' : ''].filter(Boolean).join(' · ') };
  };
  const at = V.audioTracks;
  if (!stream && at && at.length > 1) return [...Array(at.length)].map((_, i) => ({ n: i, lang: (info[i] || {}).lang || at[i].language, label: label(info[i] || {}, at[i], i), on: at[i].enabled }));
  if (stream && stream.plan && info.length > 1) return info.map((p, i) => ({ n: i, lang: p.lang, label: label(p, null, i), on: (stream.plan.audioIndex || 0) === i }));
  return info.length ? [{ n: 0, lang: info[0].lang, label: label(info[0], null, 0), on: true }] : [];
}
function currentAudioLang() { const t = audioTracks().find((x) => x.on); return t ? t.lang : ''; }
/** Tonspur für den Kompatibilitätsmodus (FFmpeg wandelt genau eine Spur um) */
function audioIndexFor(src, opts) {
  if (opts && Number.isFinite(opts.audioIndex)) return opts.audioIndex;
  const fs = (S.fileState || {})[src] || {};
  return S.rememberPerFile !== false && fs.audio > 0 ? fs.audio : 0;
}
function selectAudio(n, o = {}) {
  const tracks = audioTracks();
  const t = tracks.find((x) => x.n === n);
  if (!t) return;
  const at = V.audioTracks;
  if (!stream && at && at.length > n) {
    for (let i = 0; i < at.length; i++) at[i].enabled = i === n;
  } else if (stream && stream.plan) {
    if ((stream.plan.audioIndex || 0) === n) return;
    if (!o.noSave) rememberFile({ audio: n });
    feedback('Tonspur: ' + t.label.name + ' – wird geladen …', 1600);
    load(index, V.currentTime, { exact: true, paused: V.paused, audioIndex: n });
    return;
  } else return;
  if (!o.noSave) rememberFile({ audio: n });
  if (!o.quiet) feedback('Tonspur: ' + t.label.name, 1400);
  renderIf();
}
function cycleAudio() {
  if (!current) return;
  const tr = audioTracks();
  if (tr.length < 2) { feedback(tr.length ? 'Dieses Video hat nur eine Tonspur' : 'Keine weiteren Tonspuren', 1500); return; }
  const cur = tr.findIndex((x) => x.on);
  selectAudio(tr[(cur + 1) % tr.length].n);
}

// ------------------------------------------------------------------ Zeitleiste: Ziehen, Puffer, A-B, Kapitel, Vorschaubild
let sbDrag = false;
let sbDragT = 0;
let sbLastSeek = 0;
let pv = null; // zweites, unsichtbares Video nur für Vorschaubilder
let pvSrc = '';
let pvBusy = false;
let pvWant = -1;
const sbEl = () => $('#seekbar');
function mediaDur() { return isFinite(V.duration) && V.duration > 0 ? V.duration : 0; }
function fracAt(e) { const r = sbEl().getBoundingClientRect(); return clampN((e.clientX - r.left) / Math.max(1, r.width), 0, 1); }
function updateSeekUi() {
  const d = mediaDur();
  const t = sbDrag ? sbDragT : V.currentTime;
  const f = d ? clampN(t / d, 0, 1) : 0;
  $('.sb-played').style.width = (f * 100) + '%';
  $('.sb-knob').style.left = (f * 100) + '%';
  let be = 0;
  try { for (let i = 0; i < V.buffered.length; i++) if (V.buffered.start(i) <= V.currentTime + 1) be = Math.max(be, V.buffered.end(i)); } catch (_) { /* leer */ }
  $('.sb-buf').style.width = (d ? clampN(be / d, 0, 1) * 100 : 0) + '%';
  const abEl = $('.sb-ab');
  if (ab.a !== null && d) {
    const b = ab.b !== null ? ab.b : ab.a;
    abEl.hidden = false;
    abEl.style.left = (ab.a / d * 100) + '%';
    abEl.style.width = Math.max(0.25, (b - ab.a) / d * 100) + '%';
  } else abEl.hidden = true;
  $('#time-cur').textContent = fmtTime(t);
  $('#time-dur').textContent = S.showRemaining && d ? '−' + fmtTime(d - t) : fmtTime(d);
  sbEl().setAttribute('aria-valuenow', String(Math.round(f * 100)));
}
function renderMarks() {
  const d = mediaDur();
  $('.sb-marks').innerHTML = d && chapters.length > 1 ? chapters.slice(1).map((c) => `<i style="left:${(c.start / d * 100).toFixed(3)}%"></i>`).join('') : '';
  if (typeof renderBookmarkMarks === 'function') renderBookmarkMarks();
}
function bindSeekbar() {
  const el = sbEl();
  el.addEventListener('pointerdown', (e) => {
    if (!current || !mediaDur() || e.button !== 0) return;
    el.setPointerCapture(e.pointerId);
    sbDrag = true;
    el.classList.add('drag');
    sbDragT = fracAt(e) * mediaDur();
    showPreview(e);
    updateSeekUi();
    liveSeek();
  });
  el.addEventListener('pointermove', (e) => {
    if (!current || !mediaDur()) return;
    if (sbDrag) { sbDragT = fracAt(e) * mediaDur(); updateSeekUi(); liveSeek(); }
    showPreview(e);
  });
  el.addEventListener('pointerup', (e) => {
    if (!sbDrag) return;
    sbDrag = false;
    el.classList.remove('drag');
    sbDragT = fracAt(e) * mediaDur();
    V.currentTime = sbDragT;
    updateSeekUi();
  });
  el.addEventListener('pointercancel', () => { sbDrag = false; el.classList.remove('drag'); });
  el.addEventListener('pointerleave', () => { if (!sbDrag) hidePreview(); });
}
/** Beim Ziehen mitlaufen – nicht im Kompatibilitätsmodus (dort startet FFmpeg bei jedem Sprung neu) */
function liveSeek() {
  if (stream) return;
  const now = performance.now();
  if (now - sbLastSeek < 140) return;
  sbLastSeek = now;
  V.currentTime = sbDragT;
}
function previewOk() { return S.seekPreview !== false && !!current && !stream && !hls && !!V.currentSrc && !/^blob:/.test(V.currentSrc); }
function showPreview(e) {
  const d = mediaDur();
  if (!d) return;
  const f = fracAt(e);
  const t = f * d;
  const pop = $('#seek-pop');
  pop.hidden = false;
  const ok = previewOk();
  pop.classList.toggle('no-thumb', !ok);
  pop.querySelector('.sp-time').textContent = fmtTime(t);
  const ci = PF.chapterAt(chapters, t);
  pop.querySelector('.sp-chap').textContent = ci >= 0 ? chapters[ci].title : '';
  const W = sbEl().offsetWidth;
  const pw = pop.offsetWidth || 200;
  pop.style.left = clampN(f * W, pw / 2 - 6, W - pw / 2 + 6) + 'px';
  if (ok) requestThumb(t);
}
function hidePreview() { const p = $('#seek-pop'); if (p) p.hidden = true; }
function requestThumb(t) {
  if (!pv) {
    pv = document.createElement('video');
    pv.muted = true;
    pv.preload = 'auto';
    pv.crossOrigin = 'anonymous';
    pv.addEventListener('seeked', drawThumb);
    pv.addEventListener('loadeddata', () => { pvBusy = false; seekPv(); });
    pv.addEventListener('error', () => { pvBusy = false; });
  }
  if (pvSrc !== V.currentSrc) { pvSrc = V.currentSrc; pvBusy = true; pv.src = pvSrc; }
  pvWant = t;
  if (!pvBusy && pv.readyState >= 1) seekPv();
}
function seekPv() {
  if (pvWant < 0 || !pv) return;
  pvBusy = true;
  const t = pvWant;
  pvWant = -1;
  try { pv.currentTime = t; } catch (_) { pvBusy = false; }
}
function drawThumb() {
  pvBusy = false;
  const cv = $('#seek-thumb');
  const vw = pv.videoWidth || 16; const vh = pv.videoHeight || 9;
  const h = 108; const w = clampN(Math.round(h * vw / vh), 60, 240);
  if (cv.width !== w) { cv.width = w; cv.style.width = w + 'px'; }
  try { cv.getContext('2d').drawImage(pv, 0, 0, w, h); } catch (_) { /* fremde Quelle */ }
  if (pvWant >= 0) seekPv();
}

// ------------------------------------------------------------------ Springen, Bild für Bild, Kapitel, A-B
function seekBy(s) {
  if (!current) return;
  V.currentTime = clampN(V.currentTime + s, 0, mediaDur() || 0);
  feedback((s < 0 ? '−' : '+') + Math.abs(Math.round(s * 10) / 10).toString().replace('.', ',') + ' s', 600);
}
function frameStep(dir) {
  if (!current) return;
  if (!V.paused) V.pause();
  const fps = (currentInfo && currentInfo.video && currentInfo.video.fps) || (R && R.stats && R.stats.srcFps) || 25;
  V.currentTime = clampN(V.currentTime + dir / fps, 0, mediaDur());
  feedback(dir > 0 ? 'Ein Bild vor' : 'Ein Bild zurück', 500);
}
function chapterNav(dir) {
  if (!current) return;
  if (!chapters.length) { seekBy(dir * (S.seekBig || 60)); return; }
  const t = V.currentTime;
  const i = PF.chapterAt(chapters, t);
  if (dir > 0) {
    const n = chapters[i + 1];
    if (n) { V.currentTime = n.start; feedback('Kapitel: ' + (n.title || i + 2), 1200); } else next();
  } else {
    const k = Math.max(0, i >= 0 && t - chapters[i].start > 3 ? i : i - 1);
    V.currentTime = chapters[k].start;
    feedback('Kapitel: ' + (chapters[k].title || k + 1), 1200);
  }
}
function skipChapter() {
  const ci = PF.chapterAt(chapters, V.currentTime);
  if (ci < 0) return;
  const kind = PF.skipKind(chapters[ci].title);
  if (kind === 'credits' && index + 1 < playlist.length) { next(); return; }
  V.currentTime = Math.min(mediaDur(), chapters[ci].end + 0.05);
  feedback(kind === 'intro' ? 'Intro übersprungen' : 'Abspann übersprungen', 1200);
}
function toggleAB() {
  if (!current) return;
  const t = V.currentTime;
  if (ab.a === null) { ab.a = t; feedback('A-B: Anfang ' + fmtTime(t) + ' – L noch einmal für das Ende', 2000); } else if (ab.b === null) {
    if (t < ab.a) { ab.b = ab.a; ab.a = t; } else ab.b = t;
    if (ab.b - ab.a < 0.3) { ab = { a: null, b: null }; feedback('A-B gelöscht (zu kurz)', 1200); } else { V.currentTime = ab.a; feedback(`A-B: ${fmtTime(ab.a)} – ${fmtTime(ab.b)} wird wiederholt`, 2000); }
  } else { ab = { a: null, b: null }; feedback('A-B-Wiederholung aus', 1000); }
  updateSeekUi();
  renderIf('chapters');
}

// ------------------------------------------------------------------ Laufend (alle 200 ms): A-B, Kapitel, Überspringen, Schlaf-Timer
function tickFeatures() {
  const st = String(S.seekStep || 10);
  for (const n of document.querySelectorAll('.seekbtn .num')) if (n.textContent !== st) n.textContent = st;
  if (sleep && sleep.end) {
    const rem = sleep.end - Date.now();
    if (rem <= 0) { sleep = null; V.pause(); feedback('Schlaf-Timer: angehalten – gute Nacht', 5000); }
    updateSleepBadge();
  }
  if (!current) return;
  const t = V.currentTime;
  if (ab.a !== null && ab.b !== null && t >= ab.b && !V.paused) V.currentTime = ab.a;
  const ci = PF.chapterAt(chapters, t);
  if (ci !== lastChapter) { lastChapter = ci; $('#chapter-name').textContent = ci >= 0 ? chapters[ci].title || '' : ''; updateTitleSub(); if (panel === 'chapters') renderPanel(); }
  let kind = null;
  if (ci >= 0 && S.skipIntro !== false && !miniOn) {
    const c = chapters[ci];
    const k = PF.skipKind(c.title);
    if (k && t < c.end - 1.5 && c.end - c.start < 600) kind = k;
  }
  if (updateUpNext(t) && kind === 'credits') kind = null;
  const key = kind ? kind + ci : '';
  if (key !== skipShown) {
    skipShown = key;
    const b = $('#skip-btn');
    b.hidden = !kind;
    if (kind) b.querySelector('span').textContent = kind === 'intro' ? 'Intro überspringen' : index + 1 < playlist.length ? 'Nächstes Video' : 'Abspann überspringen';
  }
  const now = performance.now();
  if ('mediaSession' in navigator && now - msTick > 1000 && mediaDur()) {
    msTick = now;
    try { navigator.mediaSession.setPositionState({ duration: mediaDur(), playbackRate: V.playbackRate || 1, position: clampN(t, 0, mediaDur()) }); } catch (_) { /* ungültig */ }
  }
}
function updateTitleSub() {
  if (!current) { $('#title-sub').textContent = ''; return; }
  const parts = [];
  if (playlist.length > 1) parts.push(`${index + 1} von ${playlist.length}`);
  if (V.videoHeight) parts.push(V.videoHeight + 'p');
  const ci = PF.chapterAt(chapters, V.currentTime);
  if (ci >= 0 && chapters[ci].title) parts.push(chapters[ci].title);
  $('#title-sub').textContent = parts.join(' · ');
}
function updateMediaSession() {
  if (!('mediaSession' in navigator)) return;
  try {
    navigator.mediaSession.metadata = current ? new MediaMetadata({ title: current.title, artist: 'FluxPlayer', album: playlist.length > 1 ? `${index + 1} / ${playlist.length}` : '' }) : null;
  } catch (_) { /* egal */ }
}

// ------------------------------------------------------------------ Schlaf-Timer
function sleepFade() { if (!sleep || !sleep.end) return 1; const rem = sleep.end - Date.now(); return rem < 30000 ? clampN(rem / 30000, 0, 1) : 1; }
function sleepLabel() { if (!sleep) return ''; if (sleep.atEnd) return 'Videoende'; return 'noch ' + Math.max(1, Math.ceil((sleep.end - Date.now()) / 60000)) + ' min'; }
function updateSleepBadge() {
  const b = $('#sleep-badge');
  b.hidden = !sleep;
  const s = b.querySelector('span');
  const txt = sleepLabel();
  if (s.textContent !== txt) s.textContent = txt;
}
function setSleep(min) {
  if (min === 'end') sleep = { atEnd: true };
  else if (min > 0) sleep = { end: Date.now() + min * 60000 };
  else sleep = null;
  updateSleepBadge();
  feedback(!sleep ? 'Schlaf-Timer aus' : sleep.atEnd ? 'Schlaf-Timer: am Ende dieses Videos' : `Schlaf-Timer: ${min} min`, 1400);
  renderIf('sleep');
}

// ------------------------------------------------------------------ Countdown „Nächstes Video“
/** Welches Video käme automatisch als nächstes (-1 = keins) */
function autoNextIndex() {
  if (!current || S.autoNext === false || S.loopMode === 'one' || (sleep && sleep.atEnd)) return -1;
  const n = PF.nextIndex(playlist.length, index, { shuffle: S.shuffle, loop: S.loopMode === 'all', played: [...played] });
  return n === index ? -1 : n;
}
/** Karte zeigen/aktualisieren; beim Abspann nach Ablauf weiter. Ergebnis: Karte sichtbar */
function updateUpNext(t) {
  const card = $('#upnext');
  const w = !upNext.cancelled && !miniOn ? PF.upNextWindow(mediaDur(), chapters, Number(S.nextCountdown ?? 10)) : null;
  let show = false;
  if (w && t >= w.start && t < w.end) {
    if (upNext.idx === null) upNext.idx = autoNextIndex();
    const item = upNext.idx >= 0 ? playlist[upNext.idx] : null;
    if (item) {
      show = true;
      upNext.armed = true;
      const rem = Math.max(0, w.end - t);
      const sec = String(Math.ceil(rem));
      const s = card.querySelector('.un-sec');
      if (s.textContent !== sec) s.textContent = sec;
      const title = card.querySelector('.un-title');
      if (title.textContent !== item.title) title.textContent = item.title || '';
      card.querySelector('.un-bar i').style.width = (100 * (1 - rem / Math.max(0.1, w.end - w.start))).toFixed(1) + '%';
    }
  } else if (w && t < w.start - 1) {
    // zurückgespult: neu wählen, wenn es wieder so weit ist
    upNext.idx = null; upNext.armed = false;
  }
  if (card.hidden === show) card.hidden = !show;
  // Abspann: nach dem Countdown gleich weiter (ohne Abspann); sonst übernimmt das Videoende (onEnded)
  if (w && w.credits && upNext.armed && t >= w.end && !V.paused && upNext.idx >= 0) goUpNext();
  return show;
}
function goUpNext() {
  const n = upNext.idx !== null && upNext.idx >= 0 ? upNext.idx : autoNextIndex();
  if (n < 0 || !playlist[n]) return;
  shuffleHistory.push(index);
  load(n, 0);
}
function cancelUpNext() {
  upNext.cancelled = true;
  $('#upnext').hidden = true;
  feedback('Dieses Mal nicht automatisch weiter', 1400);
}

// ------------------------------------------------------------------ Liste: weiter, zurück, Ende
function onEnded() {
  if (sleep && sleep.atEnd) { sleep = null; updateSleepBadge(); feedback('Schlaf-Timer: Video zu Ende – angehalten', 5000); return; }
  if (S.loopMode === 'one' || S.autoNext === false || upNext.cancelled) return;
  goUpNext();
}
function next() {
  const n = PF.nextIndex(playlist.length, index, { shuffle: S.shuffle, loop: S.loopMode === 'all' || !!S.shuffle, played: [...played] });
  if (n >= 0) { shuffleHistory.push(index); load(n); } else feedback('Ende der Liste', 900);
}
function prev() {
  if (V.currentTime > 5 || !playlist.length) { V.currentTime = 0; return; }
  if (S.shuffle && shuffleHistory.length) { load(shuffleHistory.pop()); return; }
  const n = PF.nextIndex(playlist.length, index, { dir: -1, loop: S.loopMode === 'all' });
  if (n >= 0) load(n); else V.currentTime = 0;
}

// ------------------------------------------------------------------ Maus: Rad, gedrückt halten
function isVideoSurface(t) { return !!t && (t === C || t === V || t === stage || t.id === 'rtxvideo'); }
/**
 * Was das Mausrad gerade tut: Einstellung (Standard Zoom); Strg tauscht Zoom und Lautstärke, Umschalt spult.
 * Touchpad-Zusammenziehen meldet Chromium als Strg+Rad mit feinen Werten – das bleibt Zoom.
 */
function wheelMode(e) {
  const base = S.wheelAction || 'zoom';
  const pinch = e.ctrlKey && e.deltaMode === 0 && (!Number.isInteger(e.deltaY) || Math.abs(e.deltaY) < 40);
  if (pinch) return 'zoom';
  if (e.ctrlKey) return base === 'zoom' ? 'volume' : 'zoom';
  if (e.shiftKey) return base === 'seek' ? 'volume' : 'seek';
  return base;
}
function onWheel(e) {
  if (e.target.closest('#panel, #start, #scrim, #toast') || !current) return;
  e.preventDefault();
  const mode = wheelMode(e);
  if (mode === 'zoom') {
    const r = stage.getBoundingClientRect();
    // Stärke wie gedreht: eine Raststufe (100) ≈ 12 %, Touchpad in feinen Schritten
    const dy = e.deltaMode === 1 ? e.deltaY * 33 : e.deltaMode === 2 ? e.deltaY * 400 : e.deltaY;
    if (!dy) return;
    zoomAt(Math.exp(-clampN(dy, -300, 300) * 0.0012), (e.clientX - r.left) / r.width, (e.clientY - r.top) / r.height);
    return;
  }
  wheelAcc += e.deltaY || e.deltaX; // Umschalt+Rad liefert unter Windows deltaX
  if (Math.abs(wheelAcc) < 50) return;
  const dir = wheelAcc < 0 ? 1 : -1;
  wheelAcc = 0;
  if (mode === 'seek') seekBy(dir * 5);
  else {
    const st = Math.max(1, Math.round((S.volumeStep || 10) / 2)) / 100;
    setS({ volume: clampN(Math.round(((S.volume ?? 1) + dir * st) * 100) / 100, 0, (S.volumeMax || 200) / 100), muted: false });
    feedback('Lautstärke ' + Math.round(S.volume * 100) + ' %', 600);
  }
  showControls();
}
function startHold() {
  clearTimeout(holdTimer);
  if (!current || !(S.holdSpeed > 0) || V.paused || panel) return;
  holdTimer = setTimeout(() => {
    hold = { rate: V.playbackRate };
    V.playbackRate = S.holdSpeed;
    feedback(speedLabel(S.holdSpeed) + ' ▸▸ (gedrückt halten)', 600000);
  }, 380);
}
function cancelHold() { clearTimeout(holdTimer); if (hold) endHold(); }
function endHold() {
  clearTimeout(holdTimer);
  if (!hold) return false;
  V.playbackRate = hold.rate;
  hold = null;
  $('#feedback').hidden = true;
  return true;
}

// ------------------------------------------------------------------ Fenster: Mini-Player, im Vordergrund
async function toggleMini(on) {
  const want = on === undefined ? !miniOn : !!on;
  if (want && !current) return;
  if (want && panel) closePanel();
  const aspect = V.videoWidth && V.videoHeight ? V.videoWidth / V.videoHeight : 16 / 9;
  setMiniUi(await flux.window.mini(want, aspect));
}
function setMiniUi(on) {
  miniOn = !!on;
  document.body.classList.toggle('mini', miniOn);
  setIcon($('#btn-mini'), miniOn ? 'expand' : 'mini');
  $('#btn-mini').title = miniOn ? 'Zurück zum großen Fenster (Esc)' : 'Mini-Player (Strg+M)';
  skipShown = 'x';
  resizeCanvas();
  showControls();
}
async function toggleOnTop() {
  onTop = await flux.window.onTop(!onTop);
  $('#btn-pin').classList.toggle('on', onTop);
  feedback(onTop ? 'Immer im Vordergrund' : 'Nicht mehr im Vordergrund', 1200);
  renderIf('menu');
}

// ------------------------------------------------------------------ Tastenkürzel mit Strg
function onCtrlKey(e) {
  const k = e.key.length === 1 ? e.key.toLowerCase() : e.key;
  switch (k) {
    case 'ArrowLeft': chapterNav(-1); return true;
    case 'ArrowRight': chapterNav(1); return true;
    case 'o': flux.dialogs.openFiles().then((f) => { if (f.length) openPaths(f); }); return true;
    case 'l': if (panel === 'playlist') closePanel(); else openPanel('playlist'); return true;
    case ',': openSettings(); return true;
    case 'm': toggleMini(); return true;
    case 't': toggleOnTop(); return true;
    case 'g': if (current) openPanel('goto', { focus: 'goto-input' }); return true;
    case 'c': if (String(window.getSelection())) return false; snapshot('copy'); return true; // markierter Text: normal kopieren
    case 'w': if (current) closeMedia(); return true;
    case 'b': if (current) jumpBookmark(e.shiftKey ? -1 : 1); return true;
    default: return false;
  }
}

// ------------------------------------------------------------------ Hinweis mit Knopf (z. B. „Von vorn“)
// o.queue: wartet, bis ein gerade sichtbarer Hinweis mit Knopf weg ist (z. B. mehrere Meldungen beim Start)
function toast(text, o = {}) {
  const t = $('#toast');
  if (o.queue && !t.hidden && toastAction) { (toast.pending = toast.pending || []).push([text, o]); return; }
  t.querySelector('.toast-text').textContent = text;
  t.querySelector('[data-act="toast-action"]').textContent = o.label || '';
  toastAction = o.act || o.fn ? { act: o.act, data: o.data, fn: o.fn } : null;
  t.hidden = false;
  clearTimeout(toast.t);
  toast.t = setTimeout(hideToast, o.ms || 3000);
}
function hideToast() {
  $('#toast').hidden = true;
  toastAction = null;
  const next = toast.pending && toast.pending.shift();
  if (next) setTimeout(() => toast(next[0], next[1]), 300);
}

function gotoFromInput() {
  const el = document.getElementById('goto-input');
  const t = PF.parseClock(el ? el.value : '', { duration: mediaDur(), current: V.currentTime });
  if (t === null) { feedback('Zeit bitte z. B. als 1:23:45, 90 oder 45% eingeben', 2200); return; }
  V.currentTime = t;
  feedback('Gehe zu ' + fmtTime(t), 900);
  closePanel();
}

async function openFolder() {
  const r = await flux.dialogs.openFolderVideos();
  if (!r) return;
  if (!r.files.length) { feedback('Keine Videos in diesem Ordner', 2200); return; }
  playList(r.files.map((f) => ({ src: f, title: baseName(f), kind: 'file' })), 0);
}

function renderIf(name) { if (panel && (!name || panel === name || panel === 'menu')) renderPanel(); }

// ------------------------------------------------------------------ Aktionen (data-act), die app.js nicht kennt
async function onActionExtra(a, d, el) {
  switch (a) {
    case 'settings': openSettings(d.cat); break;
    case 'settings-hit': openSettings(d.cat, d.title); break;
    case 'panel-back': panelBack(); break;
    case 'open-folder': await openFolder(); break;
    case 'lib-top': showView('home'); break;
    case 'restart': V.currentTime = 0; hideToast(); break;
    case 'toast-action': { const ta = toastAction; hideToast(); if (ta) { if (ta.fn) await ta.fn(); else if (ta.act === 'restart') V.currentTime = 0; else if (ta.act === 'show-file') flux.snapshot.show(ta.data); } break; }
    case 'toast-close': hideToast(); break;
    case 'skip-chapter': skipChapter(); break;
    case 'upnext-go': goUpNext(); break;
    case 'upnext-cancel': cancelUpNext(); break;
    case 'time-mode': setS({ showRemaining: !S.showRemaining }); updateSeekUi(); break;
    case 'mini': await toggleMini(); break;
    case 'on-top': await toggleOnTop(); break;
    case 'load-subs': {
      if (!current) break;
      const s = await flux.dialogs.openSubtitle();
      if (!s) break;
      const id = 'f:' + s.path;
      subList = subList.filter((x) => x.id !== id);
      subList.push({ id, kind: 'file', path: s.path, label: s.name, content: s.text, format: s.format });
      await selectSub(id);
      break;
    }
    case 'clear-subs': await selectSub(''); break;
    case 'sub-select': await selectSub(d.id || '', +d.slot || 1); break;
    case 'sub-delay': nudgeSubDelay(+d.ms); break;
    case 'sub-delay-reset': setSubDelay(0); feedback('Untertitel-Versatz 0', 800); renderIf('subs'); break;
    case 'sub-step': { const sh = PF.shiftToNeighbour(cues, V.currentTime - (S.subDelayMs || 0) / 1000, +d.dir); if (sh) nudgeSubDelay(sh * 1000 - 10); break; } // −10 ms: Zeile sicher schon sichtbar trotz Rundung
    case 'audio-select': selectAudio(+d.n); break;
    case 'eq-preset': {
      const p = PF.EQ_PRESETS[d.id];
      setS(p ? { eqOn: d.id !== 'flat', eqPreset: d.id, eqGains: p.g.slice() } : { eqOn: true, eqPreset: 'custom' });
      renderPanel();
      break;
    }
    case 'pl-play': load(+d.i); break;
    case 'pl-remove': {
      const i = +d.i;
      if (i === index) break;
      playlist.splice(i, 1);
      if (i < index) index--; // eslint-disable-line no-global-assign
      played = new Set([...played].filter((x) => x !== i).map((x) => (x > i ? x - 1 : x)));
      updateTitleSub();
      renderPanel();
      break;
    }
    case 'pl-clear': if (current) { playlist.splice(0, playlist.length, current); index = 0; played = new Set([0]); updateTitleSub(); renderPanel(); } break; // eslint-disable-line no-global-assign
    case 'pl-add': {
      const f = await flux.dialogs.openFiles();
      if (!f.length) break;
      const items = f.map((p) => ({ src: p, title: baseName(p), kind: 'file' }));
      if (!current) { playList(items, 0); break; }
      playlist.push(...items);
      feedback(items.length === 1 ? '1 Video angehängt' : items.length + ' Videos angehängt', 1200);
      updateTitleSub();
      renderPanel();
      break;
    }
    case 'pl-shuffle': setS({ shuffle: !S.shuffle }); feedback(S.shuffle ? 'Zufällige Reihenfolge' : 'Der Reihe nach', 1000); renderPanel(); break;
    case 'chapter': { const c = chapters[+d.i]; if (c) { V.currentTime = c.start; feedback('Kapitel: ' + (c.title || +d.i + 1), 1000); } break; }
    case 'ab': toggleAB(); break;
    case 'ab-set': {
      const t = V.currentTime;
      if (d.which === 'a') { ab.a = t; if (ab.b !== null && ab.b <= t) ab.b = null; } else { if (ab.a === null) ab.a = 0; if (t > ab.a + 0.3) ab.b = t; }
      updateSeekUi(); renderPanel();
      break;
    }
    case 'ab-clear': ab = { a: null, b: null }; updateSeekUi(); renderPanel(); break;
    case 'sleep': setSleep(d.min === 'end' ? 'end' : +d.min); break;
    case 'sleep-custom': {
      const v = Number(String(($('#sleep-min') || {}).value || '').replace(',', '.'));
      if (v > 0 && v <= 1440) setSleep(Math.round(v)); else feedback('Minuten bitte als Zahl (1 – 1440)', 1800);
      break;
    }
    case 'goto': gotoFromInput(); break;
    case 'show-file': flux.snapshot.show(d.path); break;
    case 'frame-step': frameStep(+d.dir); break;
    case 'recent-remove': {
      const r = (S.recent || []).slice();
      const [gone] = r.splice(+d.i, 1);
      setS({ recent: r });
      if (gone) { flux.thumbs.remove(gone.src); }
      renderStart();
      break;
    }
    case 'continue-remove': {
      const r = (S.recent || [])[+d.i];
      // Zeitpunkt merken: ältere Positionen von anderen Geräten holen es nicht zurück
      if (r) { const pos = { ...(S.positions || {}) }; delete pos[r.src]; setS({ positions: pos, posAt: { ...(S.posAt || {}), [r.src]: Date.now() } }); }
      renderStart();
      break;
    }
    case 'continue-remote': playRemoteContinue(+d.i); break;
    case 'continue-remote-remove': {
      const e = remoteCont[+d.i];
      if (e) { setS({ contDismissed: PF.pruneMap({ ...(S.contDismissed || {}), [e.key]: e.updated }, 200) }); remoteCont = remoteCont.filter((x) => x !== e); }
      renderStart();
      break;
    }
    case 'history-clear': {
      for (const r of S.recent || []) flux.thumbs.remove(r.src);
      setS({ recent: [], positions: {}, watched: {}, posAt: {} });
      remoteCont = [];
      feedback('Verlauf geleert', 1200);
      renderStart();
      if (panel) renderPanel();
      break;
    }
    default:
      if (typeof onLibAction === 'function' && await onLibAction(a, d, el)) break;
      if (typeof onDlnaAction === 'function' && await onDlnaAction(a, d, el)) break;
      if (typeof onNasAction === 'function' && await onNasAction(a, d, el)) break;
      if (typeof onGdAction === 'function' && await onGdAction(a, d, el)) break;
      if (typeof onPartyAction === 'function' && await onPartyAction(a, d, el)) break;
      if (typeof onConvAction === 'function' && await onConvAction(a, d, el)) break;
      if (typeof onToolAction === 'function') await onToolAction(a, d, el);
  }
}

// ------------------------------------------------------------------ Einstellungs-Dialog mit Kategorien und Suche
function openSettings(cat, highlight) {
  const c = cat || lastCat || 'playback';
  lastCat = c;
  openPanel(c, { wide: true });
  if (highlight) {
    setTimeout(() => {
      const want = highlight.toLowerCase();
      const cands = [...document.querySelectorAll('#panel-body .sec, #panel-body .switch, #panel-body .opt')];
      const el = cands.find((x) => x.textContent.trim().toLowerCase().startsWith(want)) || cands.find((x) => x.textContent.toLowerCase().includes(want));
      if (el) { el.scrollIntoView({ block: 'center' }); el.classList.remove('flash'); void el.offsetWidth; el.classList.add('flash'); }
    }, 60);
  }
}
const catOf = (p) => (p === 'catalog' ? 'upscaler' : p);
function renderNav() {
  const list = $('#pn-list');
  const q = ($('#settings-search') || {}).value || '';
  if (q.trim()) {
    const hits = PF.searchSettings(q);
    list.innerHTML = hits.length ? hits.map((h) => {
      const c = PF.SETTINGS_CATS.find((x) => x[0] === h.cat);
      return `<button class="pn-item" data-act="settings-hit" data-cat="${h.cat}" data-title="${esc(h.title)}">${ic(c[2])}<span>${esc(h.title)}<span class="meta">${esc(c[1])}</span></span></button>`;
    }).join('') : `<div class="pn-empty">Nichts gefunden.</div>`;
  } else {
    list.innerHTML = PF.SETTINGS_CATS.map(([id, label, icon]) => `<button class="pn-item" data-act="settings" data-cat="${id}">${ic(icon)}<span>${esc(label)}</span></button>`).join('');
  }
  markNav();
}
function markNav() {
  if (PF.SETTINGS_CATS.some((c) => c[0] === catOf(panel))) lastCat = catOf(panel);
  for (const b of document.querySelectorAll('#pn-list .pn-item[data-act="settings"]')) b.classList.toggle('on', b.dataset.cat === catOf(panel));
}

// ------------------------------------------------------------------ Panels
const tile = (o) => `<button class="tile ${o.on ? 'on' : ''}" data-act="${o.act || 'panel'}" ${o.panel ? `data-panel="${o.panel}"` : ''} ${o.attrs || ''}>${ic(o.icon)}<span class="t">${esc(o.t)}</span><span class="v">${esc(o.v || '')}</span></button>`;

function menuHtml() {
  const mode = D.modes.find((m) => m.id === S.frameGenMode);
  const sub = subList.find((x) => x.id === subSel);
  const aud = audioTracks().find((t) => t.on);
  let h = '';
  if (current) {
    h += `<div class="mg-title">Wiedergabe</div><div class="tiles">` +
      tile({ icon: 'subs', t: 'Untertitel', v: sub ? sub.label.replace(/ · .*$/, '') : subList.length ? `Aus · ${subList.length} verfügbar` : 'Aus', panel: 'subs', on: !!subSel }) +
      tile({ icon: 'audio', t: 'Ton & Tonspur', v: S.eqOn ? 'Equalizer an' : S.nightMode ? 'Nachtmodus' : aud ? aud.label.name : 'Standard', panel: 'audio', on: !!(S.eqOn || S.nightMode || S.normalize) }) +
      tile({ icon: 'playlist', t: 'Wiedergabeliste', v: playlist.length > 1 ? `${index + 1} von ${playlist.length}` : '1 Video', panel: 'playlist', on: !!S.shuffle }) +
      tile({ icon: 'chapters', t: 'Kapitel & A-B', v: ab.b !== null ? 'A-B läuft' : chapters.length ? chapters.length + ' Kapitel' : 'Abschnitt wiederholen', panel: 'chapters', on: ab.b !== null }) +
      tile({ icon: 'speed', t: 'Geschwindigkeit', v: speedLabel(V.playbackRate || 1), panel: 'speed', on: Math.abs((V.playbackRate || 1) - 1) > 1e-3 }) +
      tile({ icon: 'moon', t: 'Schlaf-Timer', v: sleepLabel() || 'Aus', panel: 'sleep', on: !!sleep }) +
      tile({ icon: 'pin', t: 'Lesezeichen', v: bookmarks().length ? bookmarks().length + ' gesetzt · B' : 'B setzt eins', panel: 'bookmarks', on: bookmarks().length > 0 }) +
      (current.kind === 'file' ? tile({ icon: 'download', t: 'Ausschnitt speichern', v: 'MP4, GIF oder Ton', panel: 'clip' }) : '') + `</div>`;
  }
  h += `<div class="mg-title">Bild</div><div class="tiles">` +
    tile({ icon: 'motion', t: 'Frame-Generierung', v: rtxOn && !S.rtxFrameGen ? 'Aus (RTX)' : mode ? mode.label.replace('Bewegungsinterpolation', 'Bewegung') : 'Aus', panel: 'framegen', on: S.frameGenMode !== 'OFF' && (!rtxOn || S.rtxFrameGen) }) +
    tile({ icon: 'hd', t: 'Upscaler', v: rtxOn ? 'NVIDIA RTX Video' : S.upscalerEnabled ? (S.upscalerAuto ? 'Automatisch' : (D.upscalers.find((u) => u.id === S.upscaler) || {}).label || S.customUpscaler) : 'Aus', panel: 'upscaler', on: !!(S.upscalerEnabled || rtxOn) }) +
    tile({ icon: 'image', t: 'Bild & Zoom', v: Math.round(zoom.s * 100) + ' %', panel: 'picture' }) +
    tile({ icon: 'sparkle', t: 'Video verbessern', v: enhanceJob && !enhanceJob.finished ? Math.round((enhanceJob.fraction || 0) * 100) + ' %' : 'KI, vorberechnet', panel: 'enhance' }) +
    (current ? tile({ icon: 'camera', t: 'Schnappschuss', v: 'S · Strg+C kopiert', act: 'snapshot' }) : '') +
    (current ? tile({ icon: 'info', t: 'Medien-Info', v: V.videoHeight ? `${V.videoWidth}×${V.videoHeight}` : '', panel: 'info' }) : '') + `</div>`;
  h += `<div class="mg-title">Fenster & Verbinden</div><div class="tiles">` +
    (current ? tile({ icon: 'mini', t: 'Mini-Player', v: 'Strg+M', act: 'mini', on: miniOn }) : '') +
    tile({ icon: 'pin', t: 'Im Vordergrund', v: onTop ? 'An' : 'Strg+T', act: 'on-top', on: onTop }) +
    tile({ icon: 'cast', t: 'Senden & Spiegeln', v: remote ? 'Läuft auf ' + remote.name : 'Handy, anderer PC', panel: 'cast' }) +
    tile({ icon: 'wifi', t: 'Netzwerk', v: S.lanEnabled ? 'FluxLink an' : 'Aus', panel: 'network', on: !!S.lanEnabled }) +
    tile({ icon: 'group', t: 'Gemeinsam schauen', v: partyActive() ? (partyIsHost() ? 'Runde · ' : 'Zu Gast · ') + (party.view.members || []).length + ' dabei' : 'Mit Freunden', panel: 'party', on: partyActive() }) +
    (current ? tile({ icon: 'timer', t: 'Gehe zu …', v: 'Strg+G', panel: 'goto', attrs: 'data-focus="goto-input"' }) : '') +
    tile({ icon: 'keyboard', t: 'Tastenkürzel', v: '? oder F1', panel: 'keys' }) + `</div>`;
  h += `<div class="btn-line"><button class="btn primary small" data-act="settings">${ic('settings')}Alle Einstellungen</button><button class="btn small" data-act="open-files">${ic('folderOpen')}Datei öffnen</button>` +
    (current ? `<button class="btn small" data-act="close-media">${ic('eject')}Video schließen</button>` : '') + `</div>`;
  return h;
}

const trkRow = (o) => `<div class="trk ${o.on ? 'on' : ''}" data-act="${o.act}" ${o.attrs || ''}>${ic('check', 'lead')}<div class="grow"><div class="name">${esc(o.name)}</div>${o.meta ? `<div class="meta">${esc(o.meta)}</div>` : ''}</div>${o.busy ? '<span class="spinner" style="width:16px;height:16px;border-width:2px"></span>' : ''}${o.tail || ''}</div>`;

function subsHtml() {
  let h = '';
  if (current) {
    const usable = (x) => x.kind !== 'embedded' || x.isText;
    h += `<div class="trk-list">` + trkRow({ on: !subSel, act: 'sub-select', attrs: 'data-id=""', name: 'Aus' }) +
      subList.map((x) => trkRow({ on: subSel === x.id, act: usable(x) ? 'sub-select' : 'none', attrs: `data-id="${esc(x.id)}"`, name: x.label.replace(/ · .*$/, ''), meta: x.label.includes(' · ') ? x.label.replace(/^.*? · /, '') : '', busy: subLoading === x.id })).join('') + `</div>`;
    if (!subList.length) {
      h += `<div class="desc">Keine Untertitel gefunden. Dateien (.srt, .ass, .vtt) mit gleichem Namen neben dem Video oder im Ordner „Subs“ lädt FluxPlayer automatisch – oder einfach ins Fenster ziehen.` +
        (!mediaStatus || !mediaStatus.available ? ' Eingebettete Untertitel aus MKV/MP4 liest FluxPlayer mit dem Kompatibilitätsmodus (FFmpeg).' : '') + `</div>`;
    }
    const q = PF.cleanTitle(current.title);
    h += `<div class="btn-line"><button class="btn small" data-act="load-subs">${ic('folderOpen')}Datei laden…</button></div>`;
    h += `<div class="desc" style="margin-top:8px">Online suchen nach „${esc(q)}“ (öffnet den Browser; die Datei danach ins Fenster ziehen):</div><div class="chips">` +
      [['OpenSubtitles', `https://www.opensubtitles.org/de/search2/sublanguageid-ger,eng/moviename-${encodeURIComponent(q)}`],
        ['Podnapisi', `https://www.podnapisi.net/de/subtitles/search/?keywords=${encodeURIComponent(q)}`],
        ['SubDL', `https://subdl.com/search/${encodeURIComponent(q)}`]].map(([n, u]) => `<button class="chip" data-act="site" data-url="${esc(u)}">${ic('openNew')}${n}</button>`).join('') + `</div>`;
    h += `<div class="sec">Zeitversatz${S.rememberPerFile !== false ? ' (wird für dieses Video gemerkt)' : ''}</div><div class="step-row">` +
      `<button class="btn small" data-act="sub-delay" data-ms="-500">−0,5 s</button><button class="btn small" data-act="sub-delay" data-ms="-100">−0,1 s</button>` +
      `<span class="val">${fmtDelay(S.subDelayMs || 0)}</span><button class="btn small" data-act="sub-delay" data-ms="100">+0,1 s</button><button class="btn small" data-act="sub-delay" data-ms="500">+0,5 s</button>` +
      `<button class="btn small" data-act="sub-delay-reset">Zurücksetzen</button></div>` +
      `<div class="desc">Tasten Y / X = 0,1 s früher / später. Positiv = Untertitel später (wenn sie zu früh kommen).</div>`;
    if (cues.length) {
      h += `<div class="step-row"><button class="btn small" data-act="sub-step" data-dir="-1">Vorige Zeile jetzt zeigen</button><button class="btn small" data-act="sub-step" data-dir="1">Nächste Zeile jetzt zeigen</button></div>` +
        `<div class="desc">Schnell synchronisieren: wenn der Satz gerade gesprochen wird, klicken – der Versatz passt sich an.</div>`;
    }
    const two = subList.filter((x) => usable(x) && x.id !== subSel);
    if (two.length) {
      h += `<div class="sec">Zweiter Untertitel (oben, z. B. andere Sprache)</div><div class="trk-list">` + trkRow({ on: !subSel2, act: 'sub-select', attrs: 'data-id="" data-slot="2"', name: 'Aus' }) +
        two.map((x) => trkRow({ on: subSel2 === x.id, act: 'sub-select', attrs: `data-id="${esc(x.id)}" data-slot="2"`, name: x.label.replace(/ · .*$/, ''), busy: subLoading === x.id })).join('') + `</div>`;
    }
    h += `<div class="sec big">Darstellung &amp; automatisch laden</div>`;
  }
  return h + subsSettingsHtml();
}

function audioHtml() {
  let h = '';
  if (current) {
    const tr = audioTracks();
    h += `<div class="sec">Tonspur</div>`;
    if (tr.length > 1) {
      h += `<div class="trk-list">${tr.map((t) => trkRow({ on: t.on, act: 'audio-select', attrs: `data-n="${t.n}"`, name: t.label.name, meta: t.label.meta })).join('')}</div>` +
        `<div class="desc">Taste A wechselt die Tonspur${stream ? ' (im Kompatibilitätsmodus wird dafür kurz an derselben Stelle neu geladen)' : ''}.</div>`;
    } else {
      h += `<div class="desc">${tr.length ? 'Eine Tonspur' + (tr[0].label.meta ? ' (' + esc(tr[0].label.meta) + ')' : '') + '.' : 'Keine weiteren Tonspuren.'}` +
        (!currentInfo ? ' Namen und Kanäle der Tonspuren zeigt FluxPlayer mit dem Kompatibilitätsmodus (FFmpeg).' : '') + `</div>`;
    }
  }
  return h + audioSettingsHtml();
}

function playlistHtml() {
  let h = `<div class="chips" style="margin-bottom:10px">` + chip(!!S.shuffle, 'pl-shuffle', '', ic('shuffle') + 'Zufällig') +
    [['off', 'Nicht wiederholen', 'repeat'], ['one', 'Dieses Video', 'repeatOne'], ['all', 'Ganze Liste', 'repeat']].map(([v, l, i]) => chip((S.loopMode || 'off') === v, 'set', `data-key="loopMode" data-value="${v}"`, ic(i) + l)).join('') + `</div>`;
  if (!playlist.length) h += `<div class="desc">Die Liste ist leer – Dateien oder einen Ordner öffnen.</div>`;
  else {
    h += `<div class="trk-list">`;
    playlist.forEach((it, i) => {
      const cur = i === index;
      const w = (S.watched || {})[it.src];
      const pos = (S.positions || {})[it.src];
      h += `<div class="trk ${cur ? 'on' : ''}" data-act="pl-play" data-i="${i}" draggable="true" title="Ziehen zum Umsortieren"><span class="num">${cur ? '' : i + 1}</span>${cur ? ic(V.paused ? 'pause' : 'play', 'lead') : ''}` +
        `<div class="grow"><div class="name">${esc(it.title)}</div>${!cur && pos ? `<div class="meta">angesehen bis ${fmtTime(pos)}</div>` : ''}</div>` +
        (w ? ic('checkCircle', 'done') : '') + (cur ? '' : `<button class="icon x" data-act="pl-remove" data-i="${i}" title="Aus der Liste entfernen">${ic('close')}</button>`) + `</div>`;
    });
    h += `</div>`;
  }
  h += `<div class="btn-line"><button class="btn small" data-act="pl-add">${ic('add')}Dateien anhängen…</button><button class="btn small" data-act="open-folder">${ic('library')}Ordner abspielen…</button>` +
    (playlist.length > 1 ? `<button class="btn small" data-act="pl-clear">${ic('delete')}Nur dieses behalten</button>` : '') +
    (playlist.length ? `<button class="btn small" data-act="pl-save">${ic('download')}Als M3U speichern…</button>` : '') + `</div>`;
  h += sw('autoNext', 'Nächstes Video automatisch', 'Am Ende das nächste Video der Liste starten') + `<div class="desc">Einträge zum Umsortieren ziehen · N / P oder Bild ab / auf = nächstes / vorheriges Video · Strg+L öffnet diese Liste.</div>`;
  return h;
}

function chaptersHtml() {
  let h = `<div class="sec">A-B-Wiederholung</div><div class="step-row">` +
    `<button class="btn small ${ab.a !== null ? 'on' : ''}" data-act="ab-set" data-which="a">A ${ab.a !== null ? '= ' + fmtTime(ab.a) : 'hier setzen'}</button>` +
    `<button class="btn small ${ab.b !== null ? 'on' : ''}" data-act="ab-set" data-which="b">B ${ab.b !== null ? '= ' + fmtTime(ab.b) : 'hier setzen'}</button>` +
    (ab.a !== null ? `<button class="btn small" data-act="ab-clear">Aus</button>` : '') + `</div>` +
    `<div class="desc">Wiederholt einen Abschnitt endlos – zum Üben, Mitschreiben oder für Lieblingsstellen. Taste L: Anfang → Ende → aus.</div>`;
  h += `<div class="sec">Kapitel</div>`;
  if (!chapters.length) h += `<div class="desc">${currentInfo ? 'Dieses Video hat keine Kapitel.' : 'Kapitel aus MKV/MP4 liest FluxPlayer mit dem Kompatibilitätsmodus (FFmpeg).'}</div>`;
  else {
    const ci = PF.chapterAt(chapters, V.currentTime);
    h += `<div class="trk-list">` + chapters.map((c, i) => {
      const k = PF.skipKind(c.title);
      return `<div class="trk ${i === ci ? 'on' : ''}" data-act="chapter" data-i="${i}"><span class="tm">${fmtTime(c.start)}</span><div class="grow"><div class="name">${esc(c.title || 'Kapitel ' + (i + 1))}</div></div>${k ? `<span class="meta">${k === 'intro' ? 'Intro' : 'Abspann'}</span>` : ''}</div>`;
    }).join('') + `</div><div class="desc">Strg+← / Strg+→ = voriges / nächstes Kapitel.</div>`;
  }
  h += sw('skipIntro', '„Intro überspringen“ anbieten', 'Bei Kapiteln wie „Intro“, „Opening“, „Rückblick“ oder „Abspann“ erscheint unten rechts ein Knopf');
  return h;
}

function sleepHtml() {
  let h = sleep ? `<div class="msg">${sleep.atEnd ? 'Hält am Ende dieses Videos an.' : `Hält um ${new Date(sleep.end).toLocaleTimeString('de-DE', { hour: '2-digit', minute: '2-digit' })} Uhr an (${sleepLabel()}). Die letzten 30 Sekunden wird der Ton leiser.`}</div>`
    : `<div class="desc">Hält die Wiedergabe nach der gewählten Zeit an – die letzten 30 Sekunden wird der Ton sanft leiser.</div>`;
  h += `<div class="chips">` + chip(!sleep, 'sleep', 'data-min="0"', 'Aus') + [15, 30, 45, 60, 90, 120].map((m) => chip(false, 'sleep', `data-min="${m}"`, m + ' min')).join('') +
    chip(!!(sleep && sleep.atEnd), 'sleep', 'data-min="end"', 'Ende dieses Videos') + `</div>`;
  h += `<div class="goto-row"><input id="sleep-min" class="field" placeholder="Eigene Minuten, z. B. 25" inputmode="numeric" spellcheck="false" autocomplete="off"><button class="btn small" data-act="sleep-custom">Stellen</button></div>`;
  return h;
}

function infoHtml() {
  if (!current) return '<div class="desc">Es läuft kein Video.</div>';
  const i = currentInfo; const v = i && i.video;
  const q = V.getVideoPlaybackQuality ? V.getVideoPlaybackQuality() : null;
  const mode = stream ? (stream.plan ? ({ remux: 'Kompatibilitätsmodus: umverpackt', transcode: 'Kompatibilitätsmodus: umgewandelt', audio: 'Kompatibilitätsmodus: Ton umgewandelt' }[stream.plan.mode] || 'Kompatibilitätsmodus') : 'Vorschau „Video verbessern“')
    : hls ? 'HLS-Stream' : 'Direkt (Chromium-Decoder)';
  const num = (x, d) => String(Number(x.toFixed(d))).replace('.', ',');
  const st = R ? R.stats : {};
  const tr = audioTracks();
  const groups = [
    ['Datei', [['Titel', current.title], ['Quelle', current.src], ['Dauer', fmtTime(mediaDur())], ['Wiedergabe', mode], playlist.length > 1 && ['Liste', `${index + 1} von ${playlist.length}`]]],
    ['Video', [['Auflösung', V.videoWidth ? `${V.videoWidth}×${V.videoHeight}` : '–'], v && ['Codec', (v.codec || '').toUpperCase() + (v.profile ? ' (' + v.profile + ')' : '')],
      v && v.fps && ['Bildrate', num(v.fps, 3) + ' fps'], v && v.pixFmt && ['Pixelformat', v.pixFmt], v && v.interlaced && ['Zeilensprung', 'ja'],
      q && ['Bilder', `${q.totalVideoFrames} · ausgelassen ${q.droppedVideoFrames}`, q.droppedVideoFrames > q.totalVideoFrames * 0.02]]],
    ['Ton', tr.length ? tr.map((t) => [(t.on ? '▶ ' : '') + t.label.name, t.label.meta || '–']) : [['Tonspur', 'keine Angaben']]],
    ['Untertitel & Kapitel', [['Untertitel', subList.length ? `${subList.length} · ${(subList.find((x) => x.id === subSel) || { label: 'aus' }).label.replace(/ · .*$/, '')}` : 'keine'], ['Kapitel', chapters.length || 'keine']]],
    ['Anzeige', [['Frame-Generierung', rtxOn && !S.rtxFrameGen ? 'aus (RTX Video)' : R ? `${st.active || '–'} · ${Math.round(st.outFps || 0)} fps` : 'aus'],
      ['Upscaler', rtxOn ? 'NVIDIA RTX Video' : st.upscaler || '–'], ['Zoom', Math.round(zoom.s * 100) + ' %'], ['Geschwindigkeit', speedLabel(V.playbackRate || 1)]]]
  ];
  return `<div class="kv-box">${kvTable(groups)}</div>` + (i ? '' : `<div class="desc" style="margin-top:10px">Mehr Angaben (Codec, Tonspuren, Kapitel) mit dem Kompatibilitätsmodus (FFmpeg).</div>`);
}

function keysHtml() {
  let h = `<div class="desc">Alle Tastenkürzel auf einen Blick. Mausrad über dem Video = ${(S.wheelAction || 'zoom') === 'zoom' ? 'Zoom (Strg+Rad: Lautstärke)' : S.wheelAction === 'seek' ? 'Spulen (Strg+Rad: Zoom)' : 'Lautstärke (Strg+Rad: Zoom)'}, Umschalt+Rad = Spulen (änderbar unter Einstellungen → Bedienung).</div>`;
  let group = '';
  for (const [g, k, what] of PF.SHORTCUTS) {
    if (g !== group) { h += (group ? '</table>' : '') + `<div class="sec">${esc(g)}</div><table class="keys">`; group = g; }
    h += `<tr><td>${k.split(' / ').map((x) => x.split(', ').map((y) => `<kbd>${esc(y)}</kbd>`).join(', ')).join(' / ')}</td><td>${esc(what)}</td></tr>`;
  }
  return h + '</table>';
}

function gotoHtml() {
  return `<div class="desc">Zeit eingeben: 1:23:45 · 23:45 · 90 (Sekunden) · 1h20m · 45% · relativ +30 oder −1:00</div>` +
    `<div class="goto-row"><input id="goto-input" class="field" value="${fmtTime(V.currentTime)}" spellcheck="false" autocomplete="off"><button class="btn primary small" data-act="goto">Springen</button></div>` +
    (chapters.length ? `<div class="btn-line"><button class="btn small" data-act="panel" data-panel="chapters">${ic('chapters')}Kapitel…</button></div>` : '');
}
