'use strict';
/* global PlayerFeatures, ic, flux, S, V, $, esc, fmtTime, feedback, current, chapters, ab, fileKey, fileState, rememberFile, mediaDur,
   audioTracks, toast, openPanel, renderPanel, panel, playlist, index, played, updateTitleSub, mediaStatus, hydrateIcons, thumbCache */
// Werkzeuge im Player: Lesezeichen (Taste B, mit Vorschaubild und Marken auf der Zeitleiste), Ausschnitt speichern
// (MP4 / schnell ohne Neukodierung / GIF / Ton) und Wiedergabeliste per Ziehen umsortieren bzw. als M3U speichern.

// ------------------------------------------------------------------ Lesezeichen
function bookmarks() { return (fileState().bm || []).slice().sort((a, b) => a.t - b.t); }
function bmThumbKey(t) { return fileKey() + '#bm' + Math.round(t * 10); }

function addBookmark(name) {
  if (!fileKey() || !mediaDur()) { feedback('Lesezeichen gibt es für Dateien und Videos mit Länge', 1500); return; }
  const t = Math.round(V.currentTime * 10) / 10;
  const list = bookmarks();
  if (list.some((b) => Math.abs(b.t - t) < 1)) { feedback('Hier ist schon ein Lesezeichen', 1200); return; }
  const n = name || (chapters.length ? (chapters[PlayerFeatures.chapterAt(chapters, t)] || {}).title : '') || 'Lesezeichen ' + (list.length + 1);
  rememberFile({ bm: [...list, { t, name: n }].slice(-100) });
  // kleines Vorschaubild
  try {
    const w = 192;
    const cv = document.createElement('canvas');
    cv.width = w; cv.height = Math.round(w * (V.videoHeight || 9) / (V.videoWidth || 16));
    cv.getContext('2d').drawImage(V, 0, 0, cv.width, cv.height);
    const url = cv.toDataURL('image/jpeg', 0.7);
    if (url.length > 2000) { thumbCache.set(bmThumbKey(t), url); flux.thumbs.save(bmThumbKey(t), url); }
  } catch (_) { /* ohne Bild */ }
  feedback('Lesezeichen bei ' + fmtTime(t) + ' (B) – Liste: Umschalt+B', 1600);
  renderBookmarkMarks();
  if (panel === 'bookmarks') renderPanel();
}

function removeBookmark(t) {
  rememberFile({ bm: bookmarks().filter((b) => Math.abs(b.t - t) > 0.05) });
  flux.thumbs.remove(bmThumbKey(t));
  renderBookmarkMarks();
  if (panel === 'bookmarks') renderPanel();
}

function renameBookmark(t, name) {
  rememberFile({ bm: bookmarks().map((b) => (Math.abs(b.t - t) < 0.05 ? { ...b, name: String(name).slice(0, 80) || b.name } : b)) });
  renderBookmarkMarks();
}

/** Nächstes/vorheriges Lesezeichen (Strg+B / Strg+Umschalt+B) */
function jumpBookmark(dir) {
  const list = bookmarks();
  if (!list.length) { feedback('Keine Lesezeichen – mit B setzen', 1200); return; }
  const t = V.currentTime;
  const b = dir > 0 ? list.find((x) => x.t > t + 0.5) : [...list].reverse().find((x) => x.t < t - 1.5);
  if (!b) { feedback(dir > 0 ? 'Kein weiteres Lesezeichen' : 'Kein früheres Lesezeichen', 900); return; }
  V.currentTime = b.t;
  feedback('★ ' + b.name + ' · ' + fmtTime(b.t), 1200);
}

function renderBookmarkMarks() {
  const el = $('.sb-bm');
  if (!el) return;
  const d = mediaDur();
  el.innerHTML = d ? bookmarks().map((b) => `<b style="left:${(b.t / d * 100).toFixed(3)}%" title="${esc(b.name)} · ${fmtTime(b.t)}"></b>`).join('') : '';
}

function bookmarksHtml() {
  const list = bookmarks();
  let h = `<div class="btn-line" style="margin-top:0"><button class="btn primary small" data-act="bm-add">${ic('add')}Lesezeichen hier setzen (B)</button></div>`;
  if (!fileKey()) return h + `<div class="desc">Lesezeichen gibt es für Dateien auf diesem PC und Links.</div>`;
  if (!list.length) return h + `<div class="desc">Markiere Lieblingsstellen, Szenen oder Stellen zum Weiterschauen. Sie bleiben für dieses Video gespeichert und erscheinen als gelbe Marken auf der Zeitleiste. Strg+B springt zum nächsten.</div>`;
  h += `<div class="bm-list">` + list.map((b) => {
    const key = bmThumbKey(b.t);
    const url = thumbCache.get(key);
    return `<div class="bm" data-act="bm-go" data-t="${b.t}"><div class="thumb${url ? ' has' : ''}" data-bmthumb="${esc(key)}" ${url ? `style="background-image:url('${url}')"` : ''}>${ic('pin')}</div>` +
      `<div class="grow"><input class="bm-name" data-t="${b.t}" value="${esc(b.name)}" spellcheck="false" title="Umbenennen"><div class="meta">${fmtTime(b.t)}</div></div>` +
      `<button class="icon x" data-act="bm-del" data-t="${b.t}" title="Löschen">${ic('delete')}</button></div>`;
  }).join('') + `</div><div class="desc">Klick springt hin · Namen direkt umbenennen · Strg+B / Strg+Umschalt+B: nächstes / vorheriges.</div>`;
  setTimeout(loadBookmarkThumbs, 0);
  return h;
}

async function loadBookmarkThumbs() {
  const els = [...document.querySelectorAll('[data-bmthumb]:not(.has)')];
  if (!els.length) return;
  const got = await flux.thumbs.get(els.map((e) => e.dataset.bmthumb)).catch(() => ({}));
  for (const e of els) {
    const url = got[e.dataset.bmthumb];
    if (url) { thumbCache.set(e.dataset.bmthumb, url); e.style.backgroundImage = `url("${url}")`; e.classList.add('has'); }
  }
}

// ------------------------------------------------------------------ Ausschnitt speichern
/** Zeit mit Zehntelsekunden („1:02,4“) – liest PlayerFeatures.parseClock wieder genau ein */
function fmtClip(t) {
  const ds = Math.round(Math.max(0, t || 0) * 10);
  return fmtTime(Math.floor(ds / 10)) + ',' + (ds % 10);
}
let clip = null; // {start, end, format, busy, frac, err}

function clipDefaults() {
  const t = V.currentTime || 0;
  const d = mediaDur();
  if (ab.a !== null && ab.b !== null) return { start: ab.a, end: ab.b, src: 'A-B' };
  const ci = chapters.length ? PlayerFeatures.chapterAt(chapters, t) : -1;
  if (ci >= 0 && chapters[ci].end - chapters[ci].start < 600) return { start: chapters[ci].start, end: chapters[ci].end, src: 'Kapitel' };
  return { start: t, end: Math.min(d || t + 10, t + 10), src: '' };
}

function clipHtml() {
  if (!current || current.kind !== 'file') return `<div class="desc">Ausschnitte lassen sich aus Dateien auf diesem PC speichern.</div>`;
  if (!clip || clip.file !== current.src) clip = { file: current.src, format: 'mp4', ...clipDefaults() };
  const fmts = [['mp4', 'MP4', 'Genau auf das Bild, überall abspielbar (neu kodiert)'], ['copy', 'Schnell', 'Ohne Neukodierung, volle Qualität – beginnt am nächsten Schlüsselbild'],
    ['gif', 'GIF', 'Animation ohne Ton (480 px, 15 Bilder/s)'], ['audio', 'Nur Ton', 'M4A (AAC) der aktuellen Tonspur']];
  const len = Math.max(0, clip.end - clip.start);
  let h = `<div class="desc">Speichert einen Abschnitt als eigene Datei – z. B. eine Szene zum Teilen oder als GIF.${clip.src ? ` Vorgabe: aktuelle${clip.src === 'A-B' ? ' A-B-Wiederholung' : 's Kapitel'}.` : ''}</div>` +
    `<div class="clip-row"><span class="lbl">Von</span><input class="field mono" id="clip-start" value="${fmtClip(clip.start)}"><button class="btn small" data-act="clip-set" data-which="start" title="Aktuelle Stelle übernehmen">${ic('pin')}Jetzt</button></div>` +
    `<div class="clip-row"><span class="lbl">Bis</span><input class="field mono" id="clip-end" value="${fmtClip(clip.end)}"><button class="btn small" data-act="clip-set" data-which="end" title="Aktuelle Stelle übernehmen">${ic('pin')}Jetzt</button></div>` +
    `<div class="desc" id="clip-len">${clipLenHtml()}</div>` +
    `<div class="sec">Format</div><div class="trk-list">` +
    fmts.map(([id, name, meta]) => `<div class="trk ${clip.format === id ? 'on' : ''}" data-act="clip-format" data-f="${id}">${ic('check', 'lead')}<div class="grow"><div class="name">${name}</div><div class="meta">${meta}</div></div></div>`).join('') + `</div>`;
  if (!mediaStatus || !mediaStatus.available) {
    h += `<div class="msg">Ausschnitte speichert FluxPlayer mit FFmpeg (Kompatibilitätsmodus).</div>` +
      (mediaStatus && mediaStatus.canDownload ? `<div class="btn-line"><button class="btn primary small" data-act="clip-ffmpeg">${ic('download')}FFmpeg laden (ca. 90 MB)</button></div>` : '');
    return h;
  }
  if (clip.busy) {
    h += `<div class="progress"><i style="width:${Math.round((clip.frac || 0) * 100)}%"></i></div><div class="btn-line"><span class="desc">Wird gespeichert … ${Math.round((clip.frac || 0) * 100)} %</span><button class="btn small" data-act="clip-cancel">Abbrechen</button></div>`;
  } else {
    h += (clip.err ? `<div class="msg err">✗ ${esc(clip.err)}</div>` : '') +
      `<div class="btn-line"><button class="btn primary" data-act="clip-save" ${len < 0.1 ? 'disabled' : ''}>${ic('download')}Speichern unter…</button>` +
      `<button class="btn small" data-act="clip-preview">${ic('play')}Abschnitt ansehen</button></div>`;
  }
  return h;
}

function clipLenHtml() {
  const len = Math.max(0, clip.end - clip.start);
  return `Länge: <b>${fmtClip(len).replace(/,0$/, '')}</b>${len > 60 && clip.format === 'gif' ? ' – lange GIFs werden sehr groß' : ''}`;
}

/** Nach Eingabe: Werte übernehmen, ohne das Panel neu aufzubauen (sonst ginge der Fokus im anderen Feld verloren) */
function updateClipInfo() {
  readClipInputs();
  if (!clip) return;
  for (const [id, v] of [['#clip-start', clip.start], ['#clip-end', clip.end]]) {
    const el = $(id);
    if (el && el !== document.activeElement) el.value = fmtClip(v);
  }
  const len = $('#clip-len');
  if (len) len.innerHTML = clipLenHtml();
  const btn = document.querySelector('#panel [data-act="clip-save"]');
  if (btn) btn.disabled = clip.end - clip.start < 0.1;
}

function readClipInputs() {
  if (!clip) return;
  const d = mediaDur();
  const s = PlayerFeatures.parseClock(($('#clip-start') || {}).value || '', { duration: d, current: V.currentTime });
  const e = PlayerFeatures.parseClock(($('#clip-end') || {}).value || '', { duration: d, current: V.currentTime });
  if (s !== null) clip.start = Math.max(0, Math.min(d || s, s));
  if (e !== null) clip.end = Math.max(0, Math.min(d || e, e));
  if (clip.end < clip.start) [clip.start, clip.end] = [clip.end, clip.start];
}

async function saveClip() {
  readClipInputs();
  if (!clip || clip.busy) return;
  const aud = (audioTracks().find((x) => x.on) || {}).n || 0;
  clip.busy = true; clip.frac = 0; clip.err = '';
  renderPanel();
  const off = flux.on('clip:progress', (f) => {
    if (!clip) return;
    clip.frac = f;
    const bar = document.querySelector('#panel .progress i');
    if (bar) bar.style.width = Math.round(f * 100) + '%';
    const lbl = document.querySelector('#panel .progress + .btn-line .desc');
    if (lbl) lbl.textContent = `Wird gespeichert … ${Math.round(f * 100)} %`;
  });
  try {
    const out = await flux.clip.export({ file: clip.file, start: clip.start, end: clip.end, format: clip.format, audio: aud });
    clip.busy = false;
    if (out) toast('Ausschnitt gespeichert: ' + out.split(/[\\/]/).pop(), { label: 'Im Ordner zeigen', act: 'show-file', data: out, ms: 8000 });
  } catch (e) {
    clip.busy = false;
    clip.err = String(e.message || e).replace(/^Error invoking remote method '[^']+': (Error: )?/, '');
  }
  if (typeof off === 'function') off();
  if (panel === 'clip') renderPanel();
}

// ------------------------------------------------------------------ Wiedergabeliste: Ziehen zum Umsortieren, als M3U speichern
let plDrag = -1;

function movePlaylistItem(from, to) {
  if (from === to || from < 0 || to < 0 || from >= playlist.length || to >= playlist.length) return;
  const cur = playlist[index];
  const [it] = playlist.splice(from, 1);
  playlist.splice(to, 0, it);
  index = playlist.indexOf(cur); // eslint-disable-line no-global-assign
  played = new Set(); // eslint-disable-line no-global-assign
  updateTitleSub();
  if (panel === 'playlist') renderPanel();
}

/** nach einem Absturz: unterbrochenes „Ausschnitt speichern“ einmal anbieten (die halbe Datei ist schon gelöscht) */
async function clipStartupNotice() {
  let p = null;
  try { p = await flux.clip.pending(); } catch (_) { return; }
  if (!p) return;
  if (!p.sourceOk) { toast(`„${p.name}“ wurde beim Absturz nicht fertig gespeichert (die halbe Datei ist gelöscht).`, { ms: 8000, queue: true }); return; }
  toast(`„${p.name}“ wurde beim Absturz nicht fertig gespeichert – die halbe Datei ist gelöscht.`, { label: 'Neu speichern', ms: 15000, queue: true, fn: redoClip });
}

async function redoClip() {
  feedback('Ausschnitt wird neu gespeichert …', 1500);
  try {
    const out = await flux.clip.redo();
    if (out) toast('Ausschnitt gespeichert: ' + out.split(/[\\/]/).pop(), { label: 'Im Ordner zeigen', act: 'show-file', data: out, ms: 8000 });
  } catch (e) {
    feedback('Ausschnitt speichern: ' + String(e.message || e).replace(/^Error invoking remote method '[^']+': (Error: )?/, ''), 4000);
  }
}

function initTools() {
  setTimeout(clipStartupNotice, 1500);
  document.addEventListener('dragstart', (e) => {
    const row = e.target.closest && e.target.closest('#panel .trk[data-act="pl-play"]');
    if (!row) return;
    plDrag = +row.dataset.i;
    e.dataTransfer.effectAllowed = 'move';
    e.dataTransfer.setData('text/plain', String(plDrag));
    row.classList.add('dragging');
  });
  document.addEventListener('dragover', (e) => {
    if (plDrag < 0) return;
    const row = e.target.closest && e.target.closest('#panel .trk[data-act="pl-play"]');
    if (!row) return;
    e.preventDefault();
    for (const r of document.querySelectorAll('#panel .trk.drop-before, #panel .trk.drop-after')) r.classList.remove('drop-before', 'drop-after');
    const rc = row.getBoundingClientRect();
    row.classList.add(e.clientY < rc.top + rc.height / 2 ? 'drop-before' : 'drop-after');
  });
  document.addEventListener('drop', (e) => {
    if (plDrag < 0) return;
    const row = e.target.closest && e.target.closest('#panel .trk[data-act="pl-play"]');
    e.preventDefault();
    e.stopPropagation();
    if (row) {
      let to = +row.dataset.i;
      const rc = row.getBoundingClientRect();
      if (e.clientY >= rc.top + rc.height / 2) to += 1;
      if (to > plDrag) to -= 1;
      movePlaylistItem(plDrag, Math.max(0, Math.min(playlist.length - 1, to)));
    }
    plDrag = -1;
  }, true);
  document.addEventListener('dragend', () => {
    plDrag = -1;
    for (const r of document.querySelectorAll('#panel .trk.dragging, #panel .trk.drop-before, #panel .trk.drop-after')) r.classList.remove('dragging', 'drop-before', 'drop-after');
  });
  // Lesezeichen umbenennen
  document.addEventListener('change', (e) => {
    if (e.target.classList && e.target.classList.contains('bm-name')) renameBookmark(+e.target.dataset.t, e.target.value.trim());
    if (e.target.id === 'clip-start' || e.target.id === 'clip-end') updateClipInfo();
  });
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && e.target.classList && (e.target.classList.contains('bm-name') || /^clip-(start|end)$/.test(e.target.id))) e.target.blur();
  });
}

/** Aktionen der Werkzeuge; true = erledigt */
async function onToolAction(a, d) {
  switch (a) {
    case 'bm-add': addBookmark(); return true;
    case 'bm-go': if (document.activeElement && document.activeElement.classList.contains('bm-name')) return true; V.currentTime = +d.t; feedback('★ ' + fmtTime(+d.t), 800); return true;
    case 'bm-del': removeBookmark(+d.t); return true;
    case 'clip-set': readClipInputs(); clip[d.which] = V.currentTime; if (clip.end < clip.start) [clip.start, clip.end] = [clip.end, clip.start]; clip.src = ''; renderPanel(); return true;
    case 'clip-format': readClipInputs(); clip.format = d.f; renderPanel(); return true;
    case 'clip-save': await saveClip(); return true;
    case 'clip-cancel': flux.clip.cancel(); return true;
    case 'clip-preview': readClipInputs(); V.currentTime = clip.start; V.play(); feedback('Vorschau ' + fmtTime(clip.start) + ' – ' + fmtTime(clip.end), 1500); return true;
    case 'clip-ffmpeg': {
      feedback('FFmpeg wird geladen …', 4000);
      try { mediaStatus = await flux.media.download(); feedback('FFmpeg bereit', 1500); } catch (e) { feedback('FFmpeg konnte nicht geladen werden: ' + (e.message || e), 4000); } // eslint-disable-line no-global-assign
      renderPanel();
      return true;
    }
    case 'pl-save': {
      const out = await flux.dialogs.savePlaylist(playlist.map((p) => ({ src: p.src, title: p.title })));
      if (out) toast('Wiedergabeliste gespeichert', { label: 'Im Ordner zeigen', act: 'show-file', data: out, ms: 6000 });
      return true;
    }
    case 'pl-up': case 'pl-down': movePlaylistItem(+d.i, +d.i + (a === 'pl-up' ? -1 : 1)); return true;
    default: return false;
  }
}
