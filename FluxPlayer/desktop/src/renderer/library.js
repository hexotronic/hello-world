'use strict';
/* global PlayerFeatures, ic, flux, S, V, C, $, esc, fmtTime, current, devices, isWin, fwStatus, fileKey */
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
  $('#continue').innerHTML = cont.length ? `<div class="list-title">${ic('history')}Weiterschauen</div><div class="cards">` + cont.map((r) => {
    const i = recent.findIndex((x) => x.src === r.src);
    return `<div class="vcard" data-act="recent" data-i="${i}" title="${esc(r.src)}">` +
      `<div class="thumb" data-thumb="${esc(r.src)}">${ic(r.kind === 'file' ? 'movie' : r.dlna ? 'server' : 'link')}<div class="play">${ic('play')}</div>` +
      (r.frac ? `<div class="prog"><i style="width:${(r.frac * 100).toFixed(1)}%"></i></div>` : '') + `</div>` +
      `<div class="ct"><div class="name">${esc(r.title)}</div><div class="meta">${r.left ? 'noch ' + fmtLeft(r.left) : 'bei ' + fmtTime(r.pos)}</div></div>` +
      `<button class="icon x" data-act="continue-remove" data-i="${i}" title="Aus „Weiterschauen“ entfernen">${ic('close')}</button></div>`;
  }).join('') + `</div>` : '';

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
