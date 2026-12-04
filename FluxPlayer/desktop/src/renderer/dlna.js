'use strict';
/* global PlayerFeatures, ic, flux, S, $, esc, fmtTime, fmtSize, setS, playList, feedback, hydrateIcons, fmtLeft, thumbCache */
// Heimnetz-Server (DLNA/UPnP): Fritz!Box, NAS, Windows-Medienstreaming, Jellyfin, Plex, Kodi … finden, Ordner
// durchsuchen und abspielen. Die Suche und das Durchsuchen laufen im Hauptprozess (src/main/dlna.js).

const dlna = {
  servers: new Map(), // id -> Server
  searching: false,
  searched: false,
  server: null, // geöffneter Server
  path: [], // [{id, title}] – Brotkrumen ab der Wurzel
  listing: null, // {containers, items, truncated}
  loading: false,
  error: '',
  q: '',
  adding: false,
  cache: new Map(), // `${server.id}|${objectId}` -> listing
  seq: 0
};

function dlnaOpts() { return { mode: 'grid', sort: 'server', ...(S.dlnaView || {}) }; }
function setDlnaOpts(patch) { setS({ dlnaView: { ...dlnaOpts(), ...patch } }); }

/** Ansicht anzeigen (aus showView) – sucht beim ersten Mal automatisch */
function showDlna() {
  renderDlna();
  if (!dlna.searched && !dlna.searching) dlnaSearch();
}

let dlnaUnsub = null;
async function dlnaSearch() {
  dlna.searching = true;
  dlna.searched = true;
  renderDlna();
  if (!dlnaUnsub) dlnaUnsub = flux.on('dlna:found', (srv) => { dlna.servers.set(srv.id, srv); if (!dlna.server) renderDlnaBody(); });
  try {
    const list = await flux.dlna.discover();
    for (const s of list) dlna.servers.set(s.id, s);
  } catch (e) { dlna.error = e.message; }
  dlna.searching = false;
  if (!dlna.server) renderDlna();
}

async function dlnaOpen(server, objectId = '0', title, push = true) {
  if (!server) return;
  dlna.server = server;
  if (push === 'root') dlna.path = [{ id: '0', title: server.name }];
  else if (push) dlna.path.push({ id: objectId, title });
  dlna.q = '';
  const key = server.id + '|' + objectId;
  const seq = ++dlna.seq;
  dlna.error = '';
  dlna.listing = dlna.cache.get(key) || null;
  dlna.loading = !dlna.listing;
  renderDlna();
  if (dlna.listing) return;
  try {
    const r = await flux.dlna.browse(server, objectId);
    if (seq !== dlna.seq) return;
    dlna.cache.set(key, r);
    dlna.listing = r;
  } catch (e) {
    if (seq !== dlna.seq) return;
    dlna.error = 'Ordner konnte nicht geladen werden: ' + e.message;
  }
  dlna.loading = false;
  renderDlna();
}

function dlnaCurrentId() { return dlna.path.length ? dlna.path[dlna.path.length - 1].id : '0'; }

/** Brotkrume i anklicken (0 = Wurzel des Servers) */
function dlnaCrumb(i) {
  if (!dlna.server) return;
  dlna.path = dlna.path.slice(0, i + 1);
  const p = dlna.path[i];
  dlnaOpen(dlna.server, p.id, p.title, false);
}

function dlnaBack() {
  if (!dlna.server) return;
  if (dlna.path.length <= 1) { dlna.server = null; dlna.path = []; dlna.listing = null; dlna.error = ''; renderDlna(); return; }
  dlnaCrumb(dlna.path.length - 2);
}

function renderDlna() {
  const el = $('#dlna-view');
  if (!el) return;
  if (!dlna.server) {
    const n = dlna.servers.size;
    el.innerHTML = `<div class="lib-head"><h1>Heimnetz-Server</h1><span class="lib-count">${n ? n + (n === 1 ? ' Server' : ' Server') : ''}</span><span class="spacer"></span>` +
      `<button class="btn small" data-act="dlna-search"${dlna.searching ? ' disabled' : ''}>${ic('replay')}${dlna.searching ? 'Suche läuft…' : 'Erneut suchen'}</button>` +
      `<button class="btn small primary" data-act="dlna-add-show">${ic('add')}Adresse eingeben</button></div>` +
      `<div id="dlna-body"></div>`;
  } else {
    const o = dlnaOpts();
    const sorts = Object.entries(PlayerFeatures.DLNA_SORTS).map(([k, v]) => `<option value="${k}"${o.sort === k ? ' selected' : ''}>${esc(v)}</option>`).join('');
    const crumbs = dlna.path.map((p, i) => i === dlna.path.length - 1 ? `<span class="crumb cur">${esc(p.title)}</span>`
      : `<button class="crumb" data-act="dlna-crumb" data-i="${i}">${esc(p.title)}</button>`).join(`<span class="crumb-sep">›</span>`);
    el.innerHTML = `<div class="lib-head"><button class="icon" data-act="dlna-back" title="Zurück">${ic('back')}</button><div class="crumbs">${crumbs}</div>` +
      `<span class="lib-count" id="dlna-count"></span><span class="spacer"></span>` +
      `<button class="btn small" data-act="dlna-refresh" title="Ordner neu laden">${ic('replay')}Neu laden</button>` +
      `<button class="btn small primary" data-act="dlna-play-all" title="Alle Videos dieses Ordners nacheinander">${ic('play')}Alle abspielen</button></div>` +
      `<div class="lib-tools"><label class="lib-search">${ic('search')}<input id="dlna-q" type="text" placeholder="In diesem Ordner suchen" value="${esc(dlna.q)}" spellcheck="false" autocomplete="off"></label>` +
      `<select id="dlna-sort" class="field lib-sort" title="Sortieren">${sorts}</select>` +
      `<div class="seg"><button class="${o.mode === 'grid' ? 'on' : ''}" data-act="dlna-mode" data-mode="grid" title="Raster">${ic('image')}</button>` +
      `<button class="${o.mode === 'list' ? 'on' : ''}" data-act="dlna-mode" data-mode="list" title="Liste">${ic('menu')}</button></div></div>` +
      `<div id="dlna-body"></div>`;
  }
  hydrateIcons(el);
  renderDlnaBody();
}

function renderDlnaBody() {
  const el = $('#dlna-body');
  if (!el) return;
  let h = '';
  if (!dlna.server) {
    if (dlna.adding) {
      h += `<div class="dlna-add"><p>Adresse des Medienservers, z. B. <b>192.168.178.1:49000</b> (Fritz!Box), <b>nas.local:8200</b> (MiniDLNA), ` +
        `<b>192.168.1.20:8096</b> (Jellyfin) oder die komplette Adresse der Gerätebeschreibung. Nützlich über VPN/Meshnet, wo die automatische Suche nicht hinkommt.</p>` +
        `<div class="row-input"><input id="dlna-addr" class="field" type="text" placeholder="IP-Adresse oder Name, optional mit :Port" spellcheck="false" autocomplete="off">` +
        `<button class="btn primary" data-act="dlna-add">Hinzufügen</button><button class="btn" data-act="dlna-add-hide">Abbrechen</button></div></div>`;
    }
    const list = [...dlna.servers.values()].sort((a, b) => a.name.localeCompare(b.name, 'de'));
    if (list.length) {
      const manual = new Set((S.dlnaManual || []).map((m) => m.id));
      h += `<div class="cards dlna-servers">` + list.map((s) => `<div class="vcard dlna-server" data-act="dlna-open" data-id="${esc(s.id)}" title="${esc(s.location)}">` +
        `<div class="thumb srv">${s.icon ? `<img src="${esc(s.icon)}" alt="" loading="lazy" onerror="this.remove()">` : ''}${ic('library')}</div>` +
        `<div class="ct"><div class="name">${esc(s.name)}</div><div class="meta">${esc([s.manufacturer && s.manufacturer !== s.model ? s.manufacturer : '', s.model, PlayerFeatures.dlnaHost(s.location)].filter(Boolean).join(' · '))}</div></div>` +
        (manual.has(s.id) ? `<button class="icon x more" data-act="dlna-forget" data-id="${esc(s.id)}" title="Von Hand hinzugefügten Server entfernen">${ic('close')}</button>` : '') + `</div>`).join('') + `</div>`;
    }
    if (dlna.searching && !list.length) h += `<div class="lib-empty"><div class="spinner"></div><p>Suche Medienserver im Heimnetz…</p></div>`;
    else if (!list.length) {
      h += `<div class="lib-empty">${ic('library')}<h2>Kein Medienserver gefunden</h2>` +
        `<p>FluxPlayer sucht Geräte, die Videos per <b>DLNA/UPnP</b> anbieten: Fritz!Box (Heimnetz → Mediaserver einschalten), NAS (Synology, QNAP …), ` +
        `Windows-Medienstreaming, Jellyfin, Plex, Emby, Kodi, MiniDLNA.</p>` +
        `<p>Nicht dabei? Mediaserver im Gerät einschalten, PC und Server im selben Netz, Windows-Firewall für FluxPlayer freigeben (Netzwerk-Panel) – ` +
        `oder die Adresse von Hand eingeben.</p>` +
        `<button class="btn primary" data-act="dlna-add-show">${ic('add')}Adresse eingeben</button></div>`;
    }
    if (dlna.error) h += `<div class="lib-note">${ic('warn')} ${esc(dlna.error)}</div>`;
    el.innerHTML = h;
    hydrateIcons(el);
    const a = $('#dlna-addr');
    if (a && dlna.adding && document.activeElement !== a) a.focus();
    return;
  }
  const count = $('#dlna-count');
  if (dlna.loading) { el.innerHTML = `<div class="lib-empty"><div class="spinner"></div><p>Ordner wird geladen…</p></div>`; if (count) count.textContent = ''; return; }
  if (dlna.error) {
    el.innerHTML = `<div class="lib-empty">${ic('warn')}<p>${esc(dlna.error)}</p><button class="btn" data-act="dlna-refresh">${ic('replay')}Erneut versuchen</button></div>`;
    hydrateIcons(el);
    return;
  }
  const o = dlnaOpts();
  const v = PlayerFeatures.dlnaView(dlna.listing, { q: dlna.q, sort: o.sort }, { positions: S.positions, watched: S.watched });
  if (count) count.textContent = v.count === v.total ? `${v.total} Einträge` : `${v.count} von ${v.total}`;
  if (dlna.listing && dlna.listing.truncated) h += `<div class="lib-note">${ic('warn')} Sehr großer Ordner – es werden die ersten ${v.total} Einträge angezeigt.</div>`;
  if (!v.count) h += `<div class="lib-empty"><p>${dlna.q ? 'Nichts gefunden.' : 'Dieser Ordner ist leer.'}</p></div>`;
  if (v.folders.length) {
    h += `<div class="cards dlna-folders">` + v.folders.map((f) => `<div class="vcard dlna-folder" data-act="dlna-folder" data-id="${esc(f.id)}" data-title="${esc(f.title)}">` +
      `<div class="thumb folder">${ic('folder')}</div><div class="ct"><div class="name">${esc(f.title)}</div>` +
      `<div class="meta">${f.count >= 0 ? f.count + (f.count === 1 ? ' Eintrag' : ' Einträge') : 'Ordner'}</div></div></div>`).join('') + `</div>`;
  }
  if (v.items.length) {
    h += o.mode === 'list' ? `<div class="lib-list">${v.items.map((it) => dlnaCard(it, 'list')).join('')}</div>`
      : `<div class="cards lib-cards">${v.items.map((it) => dlnaCard(it, 'grid')).join('')}</div>`;
  }
  el.innerHTML = h;
  hydrateIcons(el);
  dlnaLocalThumbs(el);
}

function dlnaCard(it, mode) {
  const meta = [];
  if (it.watched) meta.push('Gesehen');
  else if (it.frac > 0) meta.push('noch ' + fmtLeft(it.duration - it.pos));
  else if (it.duration > 0) meta.push(fmtTime(it.duration));
  if (it.resolution) { const hgt = Number(it.resolution.split('x')[1]); if (hgt) meta.push(hgt >= 2000 ? '4K' : hgt + 'p'); }
  if (it.size > 0) meta.push(fmtSize(it.size));
  if (it.kind === 'audio') meta.push('Musik');
  const badges = (it.watched ? `<span class="lbadge done">${ic('check')}</span>` : '') + (it.duration > 0 && mode === 'grid' ? `<span class="lbadge dur">${fmtTime(it.duration)}</span>` : '');
  const prog = it.frac > 0 ? `<div class="prog"><i style="width:${(it.frac * 100).toFixed(1)}%"></i></div>` : '';
  const art = it.thumb ? ` style="background-image:url(&quot;${esc(it.thumb)}&quot;)"` : '';
  const thumbAttr = `data-dthumb="${esc(it.url)}"${art}`;
  const cls = it.thumb ? ' has' : '';
  if (mode === 'list') {
    return `<div class="lrow" data-act="dlna-play" data-url="${esc(it.url)}" title="${esc(it.title)}">` +
      `<div class="thumb sm${cls}" ${thumbAttr}>${ic(it.kind === 'audio' ? 'audio' : 'movie')}${prog}</div>` +
      `<div class="grow"><div class="name">${esc(it.title)}</div><div class="meta">${esc(meta.join(' · '))}</div></div>${badges}</div>`;
  }
  return `<div class="vcard lcard" data-act="dlna-play" data-url="${esc(it.url)}" title="${esc(it.title)}">` +
    `<div class="thumb${cls}" ${thumbAttr}>${ic(it.kind === 'audio' ? 'audio' : 'movie')}<div class="play">${ic('play')}</div>${badges}${prog}</div>` +
    `<div class="ct"><div class="name">${esc(it.title)}</div><div class="meta">${esc(meta.join(' · '))}</div></div></div>`;
}

/** Ohne Bild vom Server: Vorschaubild, das FluxPlayer beim Abspielen gemerkt hat */
async function dlnaLocalThumbs(root) {
  const els = [...root.querySelectorAll('[data-dthumb]:not(.has)')];
  if (!els.length) return;
  const want = els.map((e) => e.dataset.dthumb).filter((k) => !thumbCache.has(k));
  if (want.length) {
    try { const got = await flux.thumbs.get(want); for (const k of want) thumbCache.set(k, got[k] || ''); } catch (_) { /* egal */ }
  }
  for (const e of els) {
    const u = thumbCache.get(e.dataset.dthumb);
    if (u) { e.style.backgroundImage = `url("${u}")`; e.classList.add('has'); }
  }
}

/** Abspielen: alle Videos/Musik des Ordners als Wiedergabeliste (in der angezeigten Reihenfolge) */
function dlnaPlay(url, fromStart) {
  if (!dlna.listing) return;
  const v = PlayerFeatures.dlnaView(dlna.listing, { sort: dlnaOpts().sort }, {});
  const items = v.items;
  const i = url ? items.findIndex((x) => x.url === url) : 0;
  if (!items.length) { feedback('Keine Videos in diesem Ordner', 1800); return; }
  if (fromStart && url) setS({ positions: { ...(S.positions || {}), [url]: 0 } });
  const srv = dlna.server ? dlna.server.name : '';
  playList(items.map((x) => ({ src: x.url, title: x.title, kind: 'url', dlna: true, mime: x.mime, sub: x.subtitle || '', server: srv })), Math.max(0, i));
}

async function dlnaAdd() {
  const inp = $('#dlna-addr');
  const v = inp ? inp.value.trim() : '';
  if (!v) { if (inp) inp.focus(); return; }
  const btn = document.querySelector('[data-act="dlna-add"]');
  if (btn) { btn.disabled = true; btn.textContent = 'Wird gesucht…'; }
  try {
    const srv = await flux.dlna.add(v);
    dlna.servers.set(srv.id, srv);
    S.dlnaManual = [...(S.dlnaManual || []).filter((m) => m.id !== srv.id), { id: srv.id, name: srv.name, location: srv.location }];
    dlna.adding = false;
    dlna.error = '';
    feedback('Medienserver hinzugefügt: ' + srv.name, 2000);
    renderDlna();
  } catch (e) {
    dlna.error = e.message;
    renderDlnaBody();
    const i2 = $('#dlna-addr');
    if (i2) i2.value = v;
  }
}

/** Aktionen (aus onActionExtra); true = erledigt */
async function onDlnaAction(a, d) {
  switch (a) {
    case 'dlna-show': showView('dlna'); return true;
    case 'dlna-search': dlna.error = ''; await dlnaSearch(); return true;
    case 'dlna-add-show': dlna.adding = true; dlna.error = ''; renderDlnaBody(); return true;
    case 'dlna-add-hide': dlna.adding = false; dlna.error = ''; renderDlnaBody(); return true;
    case 'dlna-add': await dlnaAdd(); return true;
    case 'dlna-forget': {
      await flux.dlna.forget(d.id);
      S.dlnaManual = (S.dlnaManual || []).filter((m) => m.id !== d.id);
      dlna.servers.delete(d.id);
      renderDlna();
      return true;
    }
    case 'dlna-open': { const s = dlna.servers.get(d.id); if (s) dlnaOpen(s, '0', s.name, 'root'); return true; }
    case 'dlna-folder': dlnaOpen(dlna.server, d.id, d.title, true); return true;
    case 'dlna-crumb': dlnaCrumb(+d.i); return true;
    case 'dlna-back': dlnaBack(); return true;
    case 'dlna-refresh': {
      if (!dlna.server) { await dlnaSearch(); return true; }
      dlna.cache.delete(dlna.server.id + '|' + dlnaCurrentId());
      const p = dlna.path[dlna.path.length - 1];
      dlnaOpen(dlna.server, p.id, p.title, false);
      return true;
    }
    case 'dlna-mode': setDlnaOpts({ mode: d.mode === 'list' ? 'list' : 'grid' }); renderDlna(); return true;
    case 'dlna-play': dlnaPlay(d.url, false); return true;
    case 'dlna-play-all': dlnaPlay(null, false); return true;
    default: return false;
  }
}

function initDlna() {
  document.addEventListener('input', (e) => { if (e.target.id === 'dlna-q') { dlna.q = e.target.value; renderDlnaBody(); } });
  document.addEventListener('change', (e) => { if (e.target.id === 'dlna-sort') { setDlnaOpts({ sort: e.target.value }); renderDlnaBody(); } });
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && e.target.id === 'dlna-addr') { e.preventDefault(); dlnaAdd(); }
    if (e.key === 'Escape' && e.target.id === 'dlna-addr') { dlna.adding = false; renderDlnaBody(); }
    // Rücktaste in der Server-Ansicht: eine Ebene zurück (nicht in Eingabefeldern)
    if (e.key === 'Backspace' && typeof startView !== 'undefined' && startView === 'dlna' && dlna.server && !/^(INPUT|TEXTAREA|SELECT)$/.test(e.target.tagName) &&
      document.body.classList.contains('library')) { e.preventDefault(); e.stopPropagation(); dlnaBack(); }
  }, true);
}

/** Beim Zurückkehren zur Startseite: Fortschritt/Gesehen aktualisieren */
function refreshDlnaIfVisible() { if (typeof startView !== 'undefined' && startView === 'dlna' && dlna.server && dlna.listing) renderDlnaBody(); }
