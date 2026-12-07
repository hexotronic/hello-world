'use strict';
/* global PlayerFeatures, ic, flux, S, $, esc, fmtTime, fmtSize, setS, playList, baseName, feedback, thumbCache, hydrateIcons, fmtLeft */
// Mediathek: Ordner mit Videos dauerhaft hinzufügen, als Raster oder Liste mit Vorschaubildern, Suche, Sortierung,
// Gruppen je Unterordner (Serien/Staffeln), Fortschritt, „Gesehen“ und „Neu“. Vorschaubilder entstehen nach und nach
// (sichtbare Karten zuerst) über ein unsichtbares Video bzw. – für AVI & Co. – über FFmpeg im Hauptprozess.

let startView = 'home';
let libItems = null; // [{path, name, dir, root, size, mtime}]
let libScanning = false;
let libMissing = [];
let libTruncated = false;
let libMetaCache = null;
let libMetaTimer = 0;
let libLimit = 400;
let libObserver = null;
const libQueue = [];
let libThumbBusy = false;
const libFailed = new Set();
let libMenu = null;
let libQ = '';

const LIB_NATIVE = ['mp4', 'm4v', 'mov', 'webm', 'mkv', 'ogv'];

function libOpts() { return { sort: 'name', mode: 'grid', folder: 'all', unwatched: false, ...(S.libView || {}) }; }
function setLibOpts(patch) { setS({ libView: { ...libOpts(), ...patch } }); }

/** Dauer/Auflösung je Datei (nur für die Anzeige; bleibt auf diesem PC im Browser-Speicher) */
function libMeta() {
  if (!libMetaCache) { try { libMetaCache = JSON.parse(localStorage.getItem('flux.libmeta') || '{}') || {}; } catch (_) { libMetaCache = {}; } }
  return libMetaCache;
}
function saveLibMeta() {
  clearTimeout(libMetaTimer);
  libMetaTimer = setTimeout(() => { try { localStorage.setItem('flux.libmeta', JSON.stringify(libMetaCache || {})); } catch (_) { /* voll/gesperrt */ } }, 800);
}

function showView(view) {
  startView = view === 'library' || view === 'dlna' || view === 'nas' || view === 'gdrive' || view === 'convert' ? view : 'home';
  const home = $('#home-view');
  const lib = $('#lib-view');
  if (!home || !lib) return;
  home.hidden = startView !== 'home';
  lib.hidden = startView !== 'library';
  const dl = $('#dlna-view');
  if (dl) dl.hidden = startView !== 'dlna';
  const nv = $('#nas-view');
  if (nv) nv.hidden = startView !== 'nas';
  const gv = $('#gd-view');
  if (gv) gv.hidden = startView !== 'gdrive';
  const cv = $('#conv-view');
  if (cv) cv.hidden = startView !== 'convert';
  for (const b of document.querySelectorAll('.lib-nav .nav-item')) {
    b.classList.toggle('on', (b.dataset.act === 'lib-top' && startView === 'home') || (b.dataset.act === 'lib-show' && startView === 'library') ||
      (b.dataset.act === 'dlna-show' && startView === 'dlna') || (b.dataset.act === 'nas-show' && startView === 'nas') || (b.dataset.act === 'gd-show' && startView === 'gdrive') || (b.dataset.act === 'conv-show' && startView === 'convert'));
  }
  const sc = $('.start-scroll');
  if (sc) sc.scrollTop = 0;
  closeLibMenu();
  if (startView === 'library') {
    renderLibrary();
    if (!libItems && !libScanning) scanLibrary();
  }
  if (startView === 'dlna' && typeof showDlna === 'function') showDlna();
  if (startView === 'nas' && typeof showNas === 'function') showNas();
  if (startView === 'gdrive' && typeof showGdrive === 'function') showGdrive();
  if (startView === 'convert' && typeof showConvert === 'function') showConvert();
}

async function scanLibrary() {
  const folders = S.libraryFolders || [];
  if (!folders.length) { libItems = []; renderLibContent(); return; }
  libScanning = true;
  renderLibContent();
  try {
    const r = await flux.library.scan(folders);
    libItems = r.items;
    libMissing = r.missing || [];
    libTruncated = !!r.truncated;
  } catch (e) {
    libItems = libItems || [];
    feedback('Mediathek konnte nicht gelesen werden: ' + (e.message || e), 3000);
  }
  libScanning = false;
  renderLibrary();
}

async function addLibraryFolder(dir) {
  const d = dir || await flux.dialogs.openFolder();
  if (!d) return;
  const list = S.libraryFolders || [];
  const norm = (x) => String(x).replace(/[\\/]+$/, '').toLowerCase();
  if (list.some((x) => norm(x) === norm(d))) { feedback('Dieser Ordner ist schon in der Mediathek', 1600); return; }
  setS({ libraryFolders: [...list, d] });
  feedback('Ordner hinzugefügt: ' + libFolderLabel(d), 1600);
  if (startView !== 'library') showView('library');
  await scanLibrary();
}

/** Anzeigename eines Mediathek-Ordners: letzter Teil, bei NAS-Ordnern „Gerät › Ordner“ */
function libFolderLabel(f) {
  const g = PlayerFeatures.gdParse(f);
  if (g) return g.name || 'Google Drive';
  const p = PlayerFeatures.nasParse(f);
  if (!p) return String(f).split(/[\\/]/).filter(Boolean).pop() || f;
  return p.segs.length ? p.segs[p.segs.length - 1] : libNasName(p.id);
}
function libFolderTitle(f) {
  const g = PlayerFeatures.gdParse(f);
  if (g) return `Google Drive: ${g.name}`;
  const p = PlayerFeatures.nasParse(f);
  return p ? `NAS ${libNasName(p.id)}: ${p.segs.join(' › ')}` : f;
}
function libNasName(id) { const list = typeof nasUi !== 'undefined' && nasUi.loaded ? nasUi.devices : S.nas || []; const d = list.find((x) => x.id === id); return d ? d.name : 'NAS'; }

function removeLibraryFolder(dir) {
  setS({ libraryFolders: (S.libraryFolders || []).filter((x) => x !== dir) });
  if (libOpts().folder === dir) setLibOpts({ folder: 'all' });
  if (libItems) libItems = libItems.filter((x) => x.root !== dir);
  renderLibrary();
}

function libContext() {
  const opened = {};
  (S.recent || []).forEach((r, i) => { opened[r.src] = 1e15 - i; });
  return { positions: S.positions, watched: S.watched, fileState: S.fileState, meta: libMeta(), opened };
}

function renderLibrary() {
  const el = $('#lib-view');
  if (!el) return;
  const o = libOpts();
  const folders = S.libraryFolders || [];
  const sorts = Object.entries(PlayerFeatures.LIB_SORTS).map(([k, v]) => `<option value="${k}"${o.sort === k ? ' selected' : ''}>${esc(v)}</option>`).join('');
  el.innerHTML = `<div class="lib-head"><h1>Mediathek</h1><span class="lib-count" id="lib-count"></span><span class="spacer"></span>` +
    `<button class="btn small" data-act="lib-rescan" title="Ordner neu durchsuchen">${ic('replay')}Aktualisieren</button>` +
    `<button class="btn small primary" data-act="lib-add">${ic('add')}Ordner hinzufügen</button></div>` +
    (folders.length ? `<div class="lib-tools">` +
      `<label class="lib-search">${ic('search')}<input id="lib-q" type="text" placeholder="Videos suchen" value="${esc(libQ)}" spellcheck="false" autocomplete="off"></label>` +
      `<select id="lib-sort" class="field lib-sort" title="Sortieren">${sorts}</select>` +
      `<button class="chip${o.unwatched ? ' on' : ''}" data-act="lib-unwatched" title="Nur Videos, die noch nicht fertig gesehen sind">${ic('eye')}Ungesehen</button>` +
      `<div class="seg"><button class="${o.mode === 'grid' ? 'on' : ''}" data-act="lib-mode" data-mode="grid" title="Raster">${ic('image')}</button>` +
      `<button class="${o.mode === 'list' ? 'on' : ''}" data-act="lib-mode" data-mode="list" title="Liste">${ic('menu')}</button></div></div>` +
      `<div class="lib-folders"><button class="chip${o.folder === 'all' ? ' on' : ''}" data-act="lib-folder" data-dir="all">Alle</button>` +
      folders.map((f) => `<span class="chip folder${o.folder === f ? ' on' : ''}" data-act="lib-folder" data-dir="${esc(f)}" title="${esc(libFolderTitle(f))}">${ic(PlayerFeatures.gdParse(f) ? 'cloud' : PlayerFeatures.nasParse(f) ? 'nas' : 'folder')}${esc(libFolderLabel(f))}` +
        `<button class="x" data-act="lib-remove" data-dir="${esc(f)}" title="Aus der Mediathek entfernen (Dateien bleiben)">${ic('close')}</button></span>`).join('') + `</div>` : '') +
    `<div id="lib-content"></div>`;
  hydrateIcons(el);
  renderLibContent();
}

function libCard(it, mode) {
  const meta = [];
  if (it.watched) meta.push('Gesehen');
  else if (it.frac > 0) meta.push(it.dur > 0 ? 'noch ' + fmtLeft(it.dur - it.pos) : 'bei ' + fmtTime(it.pos));
  else if (it.dur > 0) meta.push(fmtTime(it.dur));
  if (it.size > 0) meta.push(fmtSize(it.size));
  const badges = (it.isNew ? `<span class="lbadge new">NEU</span>` : '') + (it.watched ? `<span class="lbadge done">${ic('check')}</span>` : '') +
    (it.dur > 0 && mode === 'grid' ? `<span class="lbadge dur">${fmtTime(it.dur)}</span>` : '');
  const prog = it.frac > 0 ? `<div class="prog"><i style="width:${(it.frac * 100).toFixed(1)}%"></i></div>` : '';
  if (mode === 'list') {
    return `<div class="lrow" data-act="lib-play" data-path="${esc(it.path)}" title="${esc(it.path)}">` +
      `<div class="thumb sm" data-lthumb="${esc(it.path)}">${ic('movie')}${prog}</div>` +
      `<div class="grow"><div class="name">${esc(it.name)}</div><div class="meta">${esc(meta.join(' · '))}</div></div>${badges}` +
      `<button class="icon more" data-act="lib-menu" data-path="${esc(it.path)}" title="Mehr">${ic('more')}</button></div>`;
  }
  return `<div class="vcard lcard" data-act="lib-play" data-path="${esc(it.path)}" title="${esc(it.path)}">` +
    `<div class="thumb" data-lthumb="${esc(it.path)}">${ic('movie')}<div class="play">${ic('play')}</div>${badges}${prog}</div>` +
    `<div class="ct"><div class="name">${esc(it.name)}</div><div class="meta">${esc(meta.join(' · '))}</div></div>` +
    `<button class="icon x more" data-act="lib-menu" data-path="${esc(it.path)}" title="Mehr">${ic('more')}</button></div>`;
}

function renderLibContent() {
  const el = $('#lib-content');
  if (!el) return;
  const folders = S.libraryFolders || [];
  const count = $('#lib-count');
  if (!folders.length) {
    if (count) count.textContent = '';
    el.innerHTML = `<div class="lib-empty">${ic('library')}<h2>Deine Videos an einem Ort</h2>` +
      `<p>Füge Ordner hinzu (z. B. „Videos“, Filme, Serien oder eine externe Festplatte). FluxPlayer zeigt alle Videos darin mit Vorschaubild, ` +
      `Fortschritt und „Gesehen“-Markierung – Unterordner werden als Gruppen angezeigt. Du kannst Ordner auch einfach hierher ziehen.</p>` +
      `<button class="btn primary" data-act="lib-add">${ic('add')}Ordner hinzufügen</button></div>`;
    hydrateIcons(el);
    return;
  }
  if (libScanning && !libItems) {
    el.innerHTML = `<div class="lib-empty"><div class="spinner"></div><p>Ordner werden durchsucht…</p></div>`;
    return;
  }
  const o = libOpts();
  const v = PlayerFeatures.libraryView(libItems || [], { ...o, q: libQ }, libContext());
  if (count) count.textContent = v.count === v.total ? `${v.total} Videos` : `${v.count} von ${v.total} Videos`;
  let h = '';
  if (libMissing.length) h += `<div class="lib-note">${ic('warn')} Nicht erreichbar: ${esc(libMissing.join(', '))} (Laufwerk getrennt?)</div>`;
  if (libTruncated) h += `<div class="lib-note">${ic('warn')} Sehr viele Dateien – es werden die ersten 10 000 angezeigt.</div>`;
  if (!v.count) {
    h += `<div class="lib-empty"><p>${libQ || o.unwatched ? 'Keine passenden Videos.' : 'In diesen Ordnern wurden keine Videos gefunden.'}</p></div>`;
  }
  let shown = 0;
  for (const g of v.groups) {
    if (shown >= libLimit) break;
    const items = g.items.slice(0, libLimit - shown);
    shown += items.length;
    if (g.title) {
      h += `<div class="list-title lib-group">${ic('folder')}${esc(g.title)}<span class="n">${g.items.length}</span><span class="spacer"></span>` +
        `<button class="btn small" data-act="lib-play-dir" data-dir="${esc(g.dir)}">${ic('play')}Alle abspielen</button></div>`;
    }
    h += o.mode === 'list' ? `<div class="lib-list">${items.map((it) => libCard(it, 'list')).join('')}</div>` : `<div class="cards lib-cards">${items.map((it) => libCard(it, 'grid')).join('')}</div>`;
  }
  if (v.count > libLimit) h += `<div class="lib-more"><button class="btn" data-act="lib-more">Weitere ${v.count - libLimit} Videos anzeigen</button></div>`;
  el.innerHTML = h;
  hydrateIcons(el);
  observeLibThumbs();
}

// ------------------------------------------------------------------ Vorschaubilder (sichtbare zuerst)
function observeLibThumbs() {
  if (libObserver) libObserver.disconnect();
  const els = [...document.querySelectorAll('#lib-content [data-lthumb]')];
  // schon bekannte sofort setzen
  const unknown = [];
  for (const e of els) {
    const url = thumbCache.get(e.dataset.lthumb);
    if (url) setThumb(e, url); else unknown.push(e);
  }
  if (!unknown.length) return;
  libObserver = new IntersectionObserver((entries) => {
    const want = [];
    for (const en of entries) {
      if (!en.isIntersecting) continue;
      libObserver.unobserve(en.target);
      want.push(en.target);
    }
    if (want.length) loadLibThumbs(want);
  }, { root: $('.start-scroll'), rootMargin: '300px' });
  unknown.forEach((e) => libObserver.observe(e));
}

function setThumb(e, url) { e.style.backgroundImage = `url("${url}")`; e.classList.add('has'); }

async function loadLibThumbs(els) {
  const keys = els.map((e) => e.dataset.lthumb).filter((k) => !thumbCache.has(k));
  if (keys.length) {
    try {
      const got = await flux.thumbs.get(keys);
      for (const k of keys) if (got[k]) thumbCache.set(k, got[k]);
    } catch (_) { /* weiter ohne */ }
  }
  for (const e of els) {
    const url = thumbCache.get(e.dataset.lthumb);
    if (url) setThumb(e, url);
    else if (!libFailed.has(e.dataset.lthumb) && !libQueue.includes(e.dataset.lthumb)) libQueue.push(e.dataset.lthumb);
  }
  pumpLibThumbs();
}

async function pumpLibThumbs() {
  if (libThumbBusy) return;
  libThumbBusy = true;
  try {
    while (libQueue.length) {
      if (startView !== 'library' || document.body.classList.contains('library') === false) break; // nur auf der Startseite
      const file = libQueue.shift();
      let r = null;
      const ext = String(file).split('.').pop().toLowerCase();
      if (LIB_NATIVE.includes(ext)) r = await videoThumb(file).catch(() => null);
      if (!r) r = await flux.library.thumb(file).catch(() => null);
      if (!r) { libFailed.add(file); continue; }
      thumbCache.set(file, r.dataUrl);
      if (r.duration > 0) { libMeta()[file] = { d: Math.round(r.duration), w: r.width || 0, h: r.height || 0 }; saveLibMeta(); }
      for (const e of document.querySelectorAll('#lib-content [data-lthumb]')) if (e.dataset.lthumb === file) setThumb(e, r.dataUrl);
    }
  } finally { libThumbBusy = false; }
}

/** Bild bei ~10 % der Laufzeit über ein unsichtbares Video (ohne FFmpeg, für MP4/MKV/WebM) */
async function videoThumb(file) {
  const url = await flux.files.url(file);
  const v = document.createElement('video');
  v.muted = true; v.preload = 'auto'; v.crossOrigin = 'anonymous';
  try {
    const wait = (ev, ms) => new Promise((res, rej) => {
      const t = setTimeout(() => rej(new Error('Zeitüberschreitung')), ms);
      v.addEventListener(ev, () => { clearTimeout(t); res(); }, { once: true });
      v.addEventListener('error', () => { clearTimeout(t); rej(new Error('Fehler')); }, { once: true });
    });
    v.src = url;
    await wait('loadedmetadata', 8000);
    if (!v.videoWidth) throw new Error('Kein Bild');
    const dur = isFinite(v.duration) ? v.duration : 0;
    v.currentTime = dur > 0 ? Math.min(Math.max(dur * 0.1, 1), 120) : 2;
    await wait('seeked', 8000);
    const w = 320;
    const h = Math.round(w * v.videoHeight / v.videoWidth);
    const cv = document.createElement('canvas');
    cv.width = w; cv.height = h;
    cv.getContext('2d').drawImage(v, 0, 0, w, h);
    const dataUrl = cv.toDataURL('image/jpeg', 0.72);
    if (dataUrl.length < 3000) throw new Error('Leeres Bild');
    await flux.thumbs.save(file, dataUrl);
    return { dataUrl, duration: dur, width: v.videoWidth, height: v.videoHeight };
  } finally {
    v.removeAttribute('src');
    v.load();
  }
}

// ------------------------------------------------------------------ Kontextmenü einer Karte
function openLibMenu(file, x, y) {
  closeLibMenu();
  const it = (libItems || []).find((i) => i.path === file);
  if (!it) return;
  const watched = !!(S.watched || {})[file];
  const hasPos = (S.positions || {})[file] > 0;
  libMenu = document.createElement('div');
  libMenu.className = 'ctx-menu';
  libMenu.innerHTML = `<button data-act="lib-play" data-path="${esc(file)}">${ic('play')}Abspielen</button>` +
    (hasPos ? `<button data-act="lib-play-start" data-path="${esc(file)}">${ic('replay')}Von vorne abspielen</button>` : '') +
    `<button data-act="lib-watched" data-path="${esc(file)}" data-on="${watched ? '0' : '1'}">${ic(watched ? 'eye' : 'checkCircle')}${watched ? 'Als ungesehen markieren' : 'Als gesehen markieren'}</button>` +
    `<button data-act="lib-play-dir" data-dir="${esc(it.dir)}">${ic('playlist')}Ganzen Ordner abspielen</button>` +
    `<button data-act="lib-convert" data-path="${esc(file)}">${ic('compress')}Umwandeln / verkleinern</button>` +
    `<button data-act="lib-convert-dir" data-dir="${esc(it.dir)}">${ic('compress')}Ganzen Ordner umwandeln</button>` +
    (PlayerFeatures.nasParse(file) || PlayerFeatures.gdParse(file) ? '' : `<button data-act="lib-reveal" data-path="${esc(file)}">${ic('folderOpen')}Im Explorer zeigen</button>`) +
    `<button data-act="lib-rethumb" data-path="${esc(file)}">${ic('image')}Vorschaubild neu erstellen</button>`;
  document.body.appendChild(libMenu);
  hydrateIcons(libMenu);
  const r = libMenu.getBoundingClientRect();
  libMenu.style.left = Math.min(x, innerWidth - r.width - 8) + 'px';
  libMenu.style.top = Math.min(y, innerHeight - r.height - 8) + 'px';
}
function closeLibMenu() { if (libMenu) { libMenu.remove(); libMenu = null; } }

function playLibFile(file, fromStart) {
  const { list, index } = PlayerFeatures.libFolderList(libItems || [], file);
  if (fromStart) setS({ positions: { ...(S.positions || {}), [file]: 0 } });
  playList(list.map((p) => ({ src: p, title: baseName(p), kind: 'file' })), Math.max(0, index));
}

function setWatched(file, on) {
  const w = { ...(S.watched || {}) };
  if (on) w[file] = Date.now(); else delete w[file];
  const pos = { ...(S.positions || {}) };
  if (on) delete pos[file];
  setS({ watched: PlayerFeatures.pruneMap(w, 1000), positions: pos });
  renderLibContent();
}

/** Aktionen der Mediathek (aus onActionExtra); true = erledigt */
async function onLibAction(a, d, el) {
  switch (a) {
    case 'lib-show': showView('library'); return true;
    case 'lib-add': await addLibraryFolder(); return true;
    case 'lib-rescan': libItems = null; await scanLibrary(); return true;
    case 'lib-remove': removeLibraryFolder(d.dir); return true;
    case 'lib-folder': if (!d.dir) return true; setLibOpts({ folder: d.dir }); libLimit = 400; renderLibrary(); return true;
    case 'lib-mode': setLibOpts({ mode: d.mode === 'list' ? 'list' : 'grid' }); renderLibrary(); return true;
    case 'lib-unwatched': setLibOpts({ unwatched: !libOpts().unwatched }); renderLibrary(); return true;
    case 'lib-more': libLimit += 600; renderLibContent(); return true;
    case 'lib-play': closeLibMenu(); playLibFile(d.path, false); return true;
    case 'lib-play-start': closeLibMenu(); playLibFile(d.path, true); return true;
    case 'lib-play-dir': {
      closeLibMenu();
      const list = (libItems || []).filter((x) => x.dir === d.dir).sort((x, y) => x.name.localeCompare(y.name, 'de', { numeric: true, sensitivity: 'base' }));
      if (list.length) playList(list.map((x) => ({ src: x.path, title: baseName(x.path), kind: 'file' })), 0);
      return true;
    }
    case 'lib-watched': closeLibMenu(); setWatched(d.path, d.on === '1'); return true;
    case 'lib-reveal': closeLibMenu(); flux.snapshot.show(d.path); return true;
    case 'lib-convert': closeLibMenu(); if (typeof convAdd === 'function') convAdd([d.path]); return true;
    case 'lib-convert-dir': {
      closeLibMenu();
      const files = (libItems || []).filter((x) => x.dir === d.dir).sort((x, y) => x.name.localeCompare(y.name, 'de', { numeric: true, sensitivity: 'base' })).map((x) => x.path);
      if (files.length && typeof convAdd === 'function') convAdd(files);
      return true;
    }
    case 'lib-rethumb': {
      closeLibMenu();
      thumbCache.delete(d.path); libFailed.delete(d.path);
      await flux.thumbs.remove(d.path);
      libQueue.unshift(d.path);
      for (const e of document.querySelectorAll('#lib-content [data-lthumb]')) if (e.dataset.lthumb === d.path) { e.style.backgroundImage = ''; e.classList.remove('has'); }
      pumpLibThumbs();
      return true;
    }
    case 'lib-menu': {
      const r = el ? el.getBoundingClientRect() : { left: innerWidth / 2, bottom: innerHeight / 2 };
      openLibMenu(d.path, r.left, r.bottom + 4);
      return true;
    }
    default: return false;
  }
}

function initMediathek() {
  document.addEventListener('input', (e) => {
    if (e.target.id === 'lib-q') { libQ = e.target.value; libLimit = 400; renderLibContent(); }
  });
  document.addEventListener('change', (e) => {
    if (e.target.id === 'lib-sort') { setLibOpts({ sort: e.target.value }); renderLibContent(); }
  });
  document.addEventListener('contextmenu', (e) => {
    const card = e.target.closest && e.target.closest('#lib-content [data-path]');
    if (!card) return;
    e.preventDefault();
    openLibMenu(card.dataset.path, e.clientX, e.clientY);
  });
  document.addEventListener('pointerdown', (e) => { if (libMenu && !libMenu.contains(e.target) && !(e.target.closest && e.target.closest('[data-act="lib-menu"]'))) closeLibMenu(); }, true);
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && libMenu) { closeLibMenu(); e.stopPropagation(); }
    // Strg+F in der Mediathek: Suche
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'f' && startView === 'library' && document.body.classList.contains('library')) {
      const q = $('#lib-q');
      if (q) { e.preventDefault(); q.focus(); q.select(); }
    }
  }, true);
}

/** Beim Zurückkehren zur Startseite: Fortschritt/Gesehen in der Mediathek aktualisieren */
function refreshLibraryIfVisible() {
  if (startView === 'library' && libItems) renderLibContent();
  if (typeof refreshDlnaIfVisible === 'function') refreshDlnaIfVisible();
  if (typeof refreshNasIfVisible === 'function') refreshNasIfVisible();
  if (typeof refreshGdIfVisible === 'function') refreshGdIfVisible();
}
