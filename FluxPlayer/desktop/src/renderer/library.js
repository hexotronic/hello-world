'use strict';
/* global PlayerFeatures, ContinueSync, ic, flux, S, V, C, $, esc, fmtTime, current, devices, isWin, fwStatus, fileKey, setS, playList, feedback */
// Startseite / Bibliothek: „Weiterschauen“ mit Vorschaubildern, Geräte im Netzwerk, zuletzt geöffnet.

const thumbCache = new Map(); // src -> dataURL | '' (keins)
let lastThumbAt = 0;

function showLibrary(on) {
  $('#start').hidden = !on;
  document.body.classList.toggle('library', !!on);
  if (on) { renderStart(); if (typeof refreshLibraryIfVisible === 'function') refreshLibraryIfVisible(); }
}

function renderStart() {
  const recent = S.recent || [];
  const watched = S.watched || {};
  const fs = S.fileState || {};
  // Weiterschauen: angefangene, nicht fertig gesehene Videos
  const cont = PlayerFeatures.continueList(recent, S.positions, fs, watched, 8);
  // dazu: auf einem gekoppelten Gerät angefangene Videos (FluxLink), die es hier nicht gibt
  const remoteCards = remoteCont.map((e, i) => {
    const pos = e.position / 1000;
    const dur = e.duration / 1000;
    const frac = dur > 0 ? Math.min(1, pos / dur) : 0;
    const from = (e.platform === 'android' ? 'vom Handy' : 'vom PC') + ' · ' + e.peerName;
    const title = ContinueSync.displayTitle(e.title);
    return `<div class="vcard remote-cont" data-act="continue-remote" data-i="${i}" title="${esc(title + ' – ' + from)}">` +
      `<div class="thumb">${ic(e.platform === 'android' ? 'phone' : 'screen')}<div class="play">${ic('play')}</div>` +
      (frac ? `<div class="prog"><i style="width:${(frac * 100).toFixed(1)}%"></i></div>` : '') + `</div>` +
      `<div class="ct"><div class="name">${esc(title)}</div><div class="meta">${esc(from)} · ${dur > pos ? 'noch ' + fmtLeft(dur - pos) : 'bei ' + fmtTime(pos)}</div></div>` +
      `<button class="icon x" data-act="continue-remote-remove" data-i="${i}" title="Hier nicht mehr anbieten">${ic('close')}</button></div>`;
  }).join('');
  $('#continue').innerHTML = cont.length || remoteCards ? `<div class="list-title">${ic('history')}Weiterschauen</div><div class="cards">` + cont.map((r) => {
    const i = recent.findIndex((x) => x.src === r.src);
    return `<div class="vcard" data-act="recent" data-i="${i}" title="${esc(r.src)}">` +
      `<div class="thumb" data-thumb="${esc(r.src)}">${ic(r.kind === 'file' ? 'movie' : r.dlna ? 'server' : 'link')}<div class="play">${ic('play')}</div>` +
      (r.frac ? `<div class="prog"><i style="width:${(r.frac * 100).toFixed(1)}%"></i></div>` : '') + `</div>` +
      `<div class="ct"><div class="name">${esc(r.title)}</div><div class="meta">${r.left ? 'noch ' + fmtLeft(r.left) : 'bei ' + fmtTime(r.pos)}</div></div>` +
      `<button class="icon x" data-act="continue-remove" data-i="${i}" title="Aus „Weiterschauen“ entfernen">${ic('close')}</button></div>`;
  }).join('') + remoteCards + `</div>` : '';
  syncContinue();

  // Geräte im Netzwerk (+ Firewall-Warnung unter Windows)
  const fwWarn = isWin && S.lanEnabled && fwStatus && fwStatus.state === 'blocked'
    ? `<div class="remote" style="margin-top:14px">${ic('warn')} <b style="color:var(--error)">Handy erreicht diesen PC nicht</b><div class="desc">${esc(fwStatus.reason || '')} Ohne Freigabe kann sich das Handy nicht koppeln und keine Live-Bilder/Videos von hier abholen.</div><button class="btn small primary" data-act="fw-allow">Windows-Firewall freigeben</button></div>` : '';
  const online = (devices || []).filter((d) => d.online);
  $('#start-devices').innerHTML = fwWarn + (online.length ? `<div class="list-title">${ic('wifi')}Geräte im Netzwerk</div><div class="dev-cards">` + online.map((d) =>
    `<div class="dev-card" ${d.paired ? `data-act="lan-browse" data-id="${esc(d.id)}"` : `data-act="panel" data-panel="network" data-pair="${esc(d.id)}"`}>${ic(d.platform === 'android' ? 'phone' : 'screen')}` +
    `<div class="grow"><div class="name">${esc(d.name)}</div><div class="meta">${d.paired ? 'Gekoppelt – Videos ansehen' : 'Klicken zum Koppeln'}</div></div><span class="dot on"></span></div>`).join('') + `</div>` : '');

  // Zuletzt geöffnet
  let h = '';
  if (S.history === false) {
    h = `<div class="list-title">${ic('history')}Verlauf</div><div class="desc">Der Verlauf ist ausgeschaltet (Einstellungen → Wiedergabe).</div>`;
  } else if (recent.length) {
    h = `<div class="list-title">${ic('history')}Zuletzt geöffnet<span class="spacer"></span><button class="btn small" data-act="history-clear">${ic('delete')}Verlauf leeren</button></div><div class="recent-list">` +
      recent.map((r, i) => {
        const pos = (S.positions || {})[r.src];
        const dur = (fs[r.src] || {}).dur;
        const meta = watched[r.src] ? 'Fertig gesehen' : pos ? 'Angesehen bis ' + fmtTime(pos) + (dur ? ' von ' + fmtTime(dur) : '') : dur ? fmtTime(dur) : '';
        return `<div class="row" data-act="recent" data-i="${i}" title="${esc(r.src)}">${ic(r.kind === 'file' ? 'movie' : r.dlna ? 'server' : 'link')}` +
          `<div class="grow"><div class="name">${esc(r.title)}</div><div class="meta">${esc([meta, shortPath(r.src)].filter(Boolean).join(' · '))}</div></div>` +
          (watched[r.src] ? ic('checkCircle', 'done') : '') + `<button class="icon x" data-act="recent-remove" data-i="${i}" title="Aus dem Verlauf entfernen">${ic('close')}</button></div>`;
      }).join('') + `</div>`;
  }
  $('#recent').innerHTML = h;
  // Tipp passend zur Mausrad-Einstellung
  const wa = S.wheelAction || 'zoom';
  const hint = $('#start-hint');
  if (hint) {
    hint.querySelector('.wheel-a').textContent = wa === 'zoom' ? 'Zoom' : wa === 'seek' ? 'Spulen' : 'Lautstärke';
    hint.querySelector('.wheel-b').textContent = wa === 'zoom' ? 'Lautstärke' : 'Zoom';
  }
  loadThumbs();
}

function fmtLeft(s) {
  const m = Math.round(s / 60);
  return m < 1 ? 'unter 1 min' : m < 60 ? m + ' min' : Math.floor(m / 60) + ' h ' + String(m % 60).padStart(2, '0') + ' min';
}
function shortPath(src) {
  const s = String(src);
  if (/^https?:/i.test(s)) { try { return new URL(s).host; } catch (_) { return s; } }
  const parts = s.split(/[\\/]/);
  return parts.length > 2 ? '…' + (s.includes('\\') ? '\\' : '/') + parts.slice(-2, -1)[0] : s;
}

/** Vorschaubilder der „Weiterschauen“-Karten nachladen (gespeichert unter userData/thumbs) */
async function loadThumbs() {
  const els = [...document.querySelectorAll('#continue [data-thumb]')];
  const want = els.map((e) => e.dataset.thumb).filter((k) => !thumbCache.has(k));
  if (want.length) {
    try {
      const got = await flux.thumbs.get(want);
      for (const k of want) thumbCache.set(k, got[k] || '');
    } catch (_) { /* ohne Bilder */ }
  }
  for (const e of els) {
    const url = thumbCache.get(e.dataset.thumb);
    if (url) { e.style.backgroundImage = `url("${url}")`; e.classList.add('has'); }
  }
}

/** Aktuelles Bild als kleines Vorschaubild für „Weiterschauen“ speichern (höchstens alle 20 s) */
function captureThumb() {
  const key = fileKey();
  if (!key || !V.videoWidth || V.readyState < 2) return;
  const now = Date.now();
  if (now - lastThumbAt < 20000 && thumbCache.get(key)) return;
  lastThumbAt = now;
  try {
    const w = 320;
    const h = Math.round(w * V.videoHeight / V.videoWidth);
    const cv = document.createElement('canvas');
    cv.width = w; cv.height = h;
    // Das Video selbst (nicht der WebGL-Canvas: der ist ohne preserveDrawingBuffer schon geleert)
    cv.getContext('2d').drawImage(V, 0, 0, w, h);
    const url = cv.toDataURL('image/jpeg', 0.72);
    if (url.length < 4000) return; // schwarzes/leeres Bild (z. B. RTX-Overlay)
    thumbCache.set(key, url);
    flux.thumbs.save(key, url);
  } catch (_) { /* Quelle ohne Freigabe (CORS) */ }
}

// ------------------------------------------------------------------ Weiterschauen mit gekoppelten Geräten abgleichen
// Positionen von dort übernehmen (neuere gewinnt), dort angefangene Videos hier anbieten. Abfrage höchstens jede Minute
// (oder sofort, wenn ein gekoppeltes Gerät dazukommt), nur solange die Startseite sichtbar ist.
let remoteCont = []; // [{peer, peerName, platform, key, title, position, duration, updated (ms), media | url}]
let contSyncAt = 0;
let contSyncBusy = false;
let contSyncPeers = '';

function syncContinue() {
  const peers = (devices || []).filter((d) => d.paired && d.online).map((d) => d.id).sort().join(',');
  if (S.syncContinue === false || S.history === false || !S.lanEnabled || !peers) {
    contSyncPeers = '';
    if (remoteCont.length) { remoteCont = []; setTimeout(() => { if (!$('#start').hidden) renderStart(); }, 0); }
    return;
  }
  if (contSyncBusy || $('#start').hidden) return;
  if (peers === contSyncPeers && Date.now() - contSyncAt < 60000) return;
  contSyncBusy = true;
  contSyncAt = Date.now();
  contSyncPeers = peers;
  flux.lan.continue().then((list) => applyContinue(list), () => false).then((changed) => {
    contSyncBusy = false;
    if (changed && !$('#start').hidden) renderStart();
  });
}

/** Einträge dieses PCs für den Abgleich (Positionen in ms) */
function localContinue(st) {
  return (S.recent || []).map((r) => {
    const doneAt = Number(st.watched[r.src]) || 0;
    return {
      key: r.syncKey || ContinueSync.syncKey(r.src, r.title), src: r.src, position: (st.positions[r.src] || 0) * 1000,
      duration: ((st.fileState[r.src] || {}).dur || 0) * 1000, updated: Math.max(Number(st.posAt[r.src]) || 0, doneAt), done: !!doneAt
    };
  });
}

/** Antworten der Geräte übernehmen; true = Startseite neu zeichnen */
function applyContinue(peers) {
  const st = { positions: { ...(S.positions || {}) }, posAt: { ...(S.posAt || {}) }, watched: { ...(S.watched || {}) }, fileState: { ...(S.fileState || {}) } };
  let updated = 0;
  const extras = [];
  for (const p of peers || []) {
    const { updates, extras: ex } = ContinueSync.plan(localContinue(st), p.items);
    for (const u of updates) {
      if (current && current.src === u.src && !V.paused) continue; // läuft gerade hier
      if (u.done) { st.watched[u.src] = u.updated; delete st.positions[u.src]; } else { st.positions[u.src] = Math.round(u.position / 1000); delete st.watched[u.src]; }
      st.posAt[u.src] = u.updated;
      if (u.duration && !(st.fileState[u.src] || {}).dur) st.fileState[u.src] = { ...(st.fileState[u.src] || {}), dur: Math.round(u.duration / 1000) };
      updated++;
    }
    for (const e of ex) extras.push({ ...e, peer: p.id, peerName: p.name || 'Gerät', platform: p.platform || '' });
  }
  if (updated) setS(st);
  // dasselbe Video auf mehreren Geräten: das neueste; hier entfernte erst nach neuem Fortschritt wieder anbieten
  const dismissed = S.contDismissed || {};
  const byKey = new Map();
  for (const e of extras.sort((a, b) => b.updated - a.updated)) if (!byKey.has(e.key) && !(Number(dismissed[e.key]) >= e.updated)) byKey.set(e.key, e);
  const next = [...byKey.values()].slice(0, 8);
  const changed = JSON.stringify(next) !== JSON.stringify(remoteCont);
  remoteCont = next;
  return changed || updated > 0;
}

/** „Weiterschauen“-Karte eines anderen Geräts abspielen: aus dessen Bibliothek (FluxLink) oder über die Adresse */
async function playRemoteContinue(i) {
  const e = remoteCont[i];
  if (!e) return;
  let src = e.url;
  if (e.media) {
    try { src = await flux.lan.mediaUrl(e.peer, e.media); } catch (err) { feedback('Gerät nicht erreichbar: ' + (err.message || err), 2500); return; }
  }
  const item = { src, title: ContinueSync.displayTitle(e.title), kind: 'url', syncKey: e.key, ...(e.media ? { remote: { peer: e.peer, media: e.media } } : {}) };
  // Position und Zeitpunkt wie dort, damit der nächste Abgleich nichts zurückdreht
  setS({ positions: { ...(S.positions || {}), [src]: Math.round(e.position / 1000) }, posAt: { ...(S.posAt || {}), [src]: e.updated } });
  remoteCont = remoteCont.filter((x) => x !== e);
  playList([item], 0, e.position / 1000);
}

/** Aus „Zuletzt geöffnet“: Video eines gekoppelten Geräts – Adresse neu holen (das Gerät kann eine neue IP haben) */
async function openRecentRemote(r) {
  let src = r.src;
  try { src = await flux.lan.mediaUrl(r.remote.peer, r.remote.media); } catch (_) { /* nicht mehr gekoppelt: alte Adresse versuchen */ }
  if (src !== r.src) {
    const move = (m) => { const o = { ...(m || {}) }; if (r.src in o) { o[src] = o[r.src]; delete o[r.src]; } return o; };
    setS({ recent: (S.recent || []).map((x) => (x.src === r.src ? { ...x, src } : x)), positions: move(S.positions), posAt: move(S.posAt), watched: move(S.watched), fileState: move(S.fileState) });
  }
  playList([{ ...r, src }], 0);
}
