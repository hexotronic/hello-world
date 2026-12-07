'use strict';
/* global PlayerFeatures, ic, flux, S, $, esc, fmtTime, fmtSize, fmtLeft, setS, playList, feedback, hydrateIcons, thumbCache, showView, startView,
   addLibraryFolder, convAdd, setWatched, libMeta, saveLibMeta */
// Google Drive: mit eigener App-Kennung anmelden (ganze Ablage, für mich freigegeben, geteilte Ablagen) oder
// Freigabe-Links ohne Anmeldung öffnen. Zugriff und Streaming laufen im Hauptprozess (src/main/gdrive/); Dateien heißen
// hier gdrive://<Konto>/<ID>/<Name> und laufen damit durch den ganzen Player (Fortsetzen, Untertitel, Umwandeln …).

const gdUi = {
  st: null, // Stand aus dem Hauptprozess {clientId, hasSecret, configured, accounts, links, loggingIn}
  acct: null, // geöffnetes Konto (ID oder „link“)
  stack: [], // [{id, rk, name}] – Ordnerweg
  listing: null,
  loading: false,
  error: '',
  errorCode: '',
  q: '',
  setup: false, // Einrichtung aufgeklappt
  link: '',
  busy: '',
  cache: new Map(),
  seq: 0,
  thumbBusy: false
};

function gdOpts() { return { mode: 'grid', sort: 'name', ...(S.gdriveView || {}) }; }
function setGdOpts(patch) { setS({ gdriveView: { ...gdOpts(), ...patch } }); }
const GD_ROOT_NAMES = { root: 'Meine Ablage', _shared: 'Für mich freigegeben', _drives: 'Geteilte Ablagen' };

async function showGdrive() {
  await gdLoad();
  renderGd();
}
async function gdLoad() { try { gdUi.st = await flux.gdrive.state(); } catch (e) { gdUi.error = e.message; } }

function gdAccountName(id) {
  if (id === 'link') return 'Freigabe-Link';
  const a = ((gdUi.st && gdUi.st.accounts) || []).find((x) => x.id === id);
  return a ? a.email || a.name || 'Google-Konto' : 'Google-Konto';
}

// ------------------------------------------------------------------ Durchsuchen
async function gdOpen(acct, stack, preset) {
  gdUi.acct = acct;
  gdUi.stack = stack;
  gdUi.q = '';
  gdUi.error = ''; gdUi.errorCode = '';
  const top = stack[stack.length - 1];
  const key = `${acct}|${top.id}`;
  const seq = ++gdUi.seq;
  if (preset) gdUi.cache.set(key, preset);
  gdUi.listing = gdUi.cache.get(key) || null;
  gdUi.loading = !gdUi.listing;
  renderGd();
  if (gdUi.listing) return;
  const r = await flux.gdrive.list(acct, top.id, top.rk || '').catch((e) => ({ ok: false, error: e.message }));
  if (seq !== gdUi.seq) return;
  if (r.ok) { gdUi.cache.set(key, r); gdUi.listing = r; } else { gdUi.error = r.error; gdUi.errorCode = r.code || ''; if (r.code === 'EAUTH') gdLoad().then(() => {}); }
  gdUi.loading = false;
  renderGd();
}
function gdClose() { gdUi.acct = null; gdUi.stack = []; gdUi.listing = null; gdUi.error = ''; gdUi.seq++; renderGd(); }
function gdBack() {
  if (!gdUi.acct) return;
  if (gdUi.stack.length <= 1) { gdClose(); return; }
  gdOpen(gdUi.acct, gdUi.stack.slice(0, -1));
}
/** Adresse des geöffneten Ordners (für die Mediathek) */
function gdCurrent() {
  const top = gdUi.stack[gdUi.stack.length - 1];
  if (!top || top.id === '_shared' || top.id === '_drives') return '';
  return PlayerFeatures.gdSrc(gdUi.acct, top.id, top.rk, top.name);
}

/** Freigabe-Link öffnen: Ordner anzeigen, Datei gleich abspielen */
async function gdOpenLink(link) {
  const u = String(link || '').trim();
  if (!u) return;
  gdUi.busy = 'link';
  if (startView === 'gdrive') renderGdBody();
  const r = await flux.gdrive.openLink(u).catch((e) => ({ ok: false, error: e.message }));
  gdUi.busy = '';
  await gdLoad();
  if (!r.ok) {
    feedback(r.error || 'Link konnte nicht geöffnet werden', 4000);
    if (startView === 'gdrive') { gdUi.error = ''; renderGd(); }
    return;
  }
  gdUi.link = '';
  if (r.kind === 'file') { playList([{ src: r.src, title: r.name.replace(/\.[^.]+$/, ''), kind: 'file' }], 0); return; }
  const p = PlayerFeatures.gdParse(r.src);
  if (startView !== 'gdrive') showView('gdrive');
  gdOpen(r.acct, [{ id: p.id, rk: p.rk, name: r.name }], r.listing ? { ok: true, ...r.listing } : null);
}

async function gdLogin() {
  gdUi.busy = 'login';
  renderGdBody();
  const r = await flux.gdrive.login().catch((e) => ({ ok: false, error: e.message }));
  gdUi.busy = '';
  await gdLoad();
  if (r.ok) { feedback('Angemeldet: ' + (r.account.email || r.account.name), 2200); gdUi.setup = false; } else if (r.code !== 'ECANCEL') feedback(r.error, 5000);
  renderGd();
}

async function gdSaveClient() {
  const id = ($('#gd-client-id') || {}).value || '';
  const secret = ($('#gd-client-secret') || {}).value || '';
  const r = await flux.gdrive.setClient(id.trim(), secret.trim() ? secret.trim() : null);
  if (!r.ok) { feedback(r.error, 4000); return false; }
  gdUi.st = r.state;
  return true;
}

// ------------------------------------------------------------------ Darstellung
function renderGd() {
  const el = $('#gd-view');
  if (!el) return;
  if (!gdUi.acct) {
    el.innerHTML = `<div class="lib-head"><h1>Google Drive</h1><span class="spacer"></span>` +
      (gdUi.st && gdUi.st.configured ? `<button class="btn small primary" data-act="gd-login"${gdUi.busy === 'login' ? ' disabled' : ''}>${ic('add')}${gdUi.st.accounts.length ? 'Weiteres Konto' : 'Bei Google anmelden'}</button>` : '') +
      `</div><div id="gd-body"></div>`;
  } else {
    const o = gdOpts();
    const sorts = Object.entries(PlayerFeatures.NAS_SORTS).map(([k, v]) => `<option value="${k}"${o.sort === k ? ' selected' : ''}>${esc(v)}</option>`).join('');
    const parts = [gdAccountName(gdUi.acct), ...gdUi.stack.map((s) => s.name)];
    if (gdUi.acct === 'link') parts.shift();
    const crumbs = parts.map((p, i) => i === parts.length - 1 ? `<span class="crumb cur">${esc(p)}</span>`
      : `<button class="crumb" data-act="gd-crumb" data-i="${gdUi.acct === 'link' ? i + 1 : i}">${esc(p)}</button>`).join(`<span class="crumb-sep">›</span>`);
    const lib = !!gdCurrent();
    el.innerHTML = `<div class="lib-head"><button class="icon" data-act="gd-back" title="Zurück">${ic('back')}</button><div class="crumbs">${crumbs}</div>` +
      `<span class="lib-count" id="gd-count"></span><span class="spacer"></span>` +
      `<button class="icon" data-act="gd-refresh" title="Ordner neu laden">${ic('replay')}</button>` +
      (lib ? `<button class="btn small" data-act="gd-to-library" title="Diesen Ordner mit Fortschritt in die Mediathek aufnehmen">${ic('library')}Zur Mediathek</button>` : '') +
      `<button class="btn small primary" data-act="gd-play-all" title="Alle Videos dieses Ordners nacheinander">${ic('play')}Alle abspielen</button></div>` +
      `<div class="lib-tools"><label class="lib-search">${ic('search')}<input id="gd-q" type="text" placeholder="In diesem Ordner suchen" value="${esc(gdUi.q)}" spellcheck="false" autocomplete="off"></label>` +
      `<select id="gd-sort" class="field lib-sort" title="Sortieren">${sorts}</select>` +
      `<div class="seg"><button class="${o.mode === 'grid' ? 'on' : ''}" data-act="gd-mode" data-mode="grid" title="Raster">${ic('image')}</button>` +
      `<button class="${o.mode === 'list' ? 'on' : ''}" data-act="gd-mode" data-mode="list" title="Liste">${ic('menu')}</button></div></div>` +
      `<div id="gd-body"></div>`;
  }
  hydrateIcons(el);
  renderGdBody();
}

function gdHomeHtml() {
  const st = gdUi.st || { accounts: [], links: [] };
  let h = `<div class="gd-link"><div class="list-title">${ic('link')}Freigabe-Link öffnen</div>` +
    `<form class="gd-link-row" id="gd-link-form"><input id="gd-link" class="field" type="text" placeholder="https://drive.google.com/…  (Datei oder Ordner)" value="${esc(gdUi.link)}" spellcheck="false" autocomplete="off">` +
    `<button class="btn primary" type="submit"${gdUi.busy === 'link' ? ' disabled' : ''}>${gdUi.busy === 'link' ? 'Öffne…' : 'Öffnen'}</button></form>` +
    `<p class="small">Klappt ohne Anmeldung, wenn die Freigabe auf „Jeder mit dem Link“ steht. Mit Anmeldung auch Links, die nur für dich freigegeben sind.</p></div>`;
  if (st.accounts.length) {
    h += `<div class="list-title">${ic('cloud')}Angemeldet</div><div class="gd-accounts">` + st.accounts.map((a) => `<div class="gd-acct${a.expired ? ' expired' : ''}">` +
      `<div class="gd-acct-head">${ic('cloud')}<div class="grow"><div class="name">${esc(a.email || a.name)}</div><div class="meta">${a.expired ? 'Anmeldung abgelaufen' : esc(a.name || 'Google Drive')}</div></div>` +
      `<button class="icon" data-act="gd-logout" data-acct="${esc(a.id)}" title="Abmelden">${ic('close')}</button></div>` +
      (a.expired ? `<div class="btn-row"><button class="btn primary" data-act="gd-login">${ic('replay')}Erneut anmelden</button></div>`
        : `<div class="gd-roots">` + Object.entries(GD_ROOT_NAMES).map(([id, name]) => `<button class="btn" data-act="gd-root" data-acct="${esc(a.id)}" data-id="${id}">${ic(id === 'root' ? 'folder' : id === '_shared' ? 'link' : 'server')}${esc(name)}</button>`).join('') + `</div>`) +
      `</div>`).join('') + `</div>`;
  }
  if (st.links.length) {
    h += `<div class="list-title">${ic('history')}Zuletzt geöffnete Links</div><div class="lib-list gd-links">` + st.links.map((l) => `<div class="lrow" data-act="gd-recent" data-src="${esc(l.src)}" data-kind="${l.kind}" data-name="${esc(l.name)}" data-acct="${esc(l.acct)}" title="${esc(l.name)}">` +
      `<div class="thumb sm">${ic(l.kind === 'folder' ? 'folder' : 'movie')}</div><div class="grow"><div class="name">${esc(l.name)}</div><div class="meta">${l.kind === 'folder' ? 'Ordner' : 'Video'} · ${esc(l.acct === 'link' ? 'öffentlich' : gdAccountName(l.acct))}</div></div>` +
      `<button class="icon more" data-act="gd-forget" data-src="${esc(l.src)}" title="Aus der Liste entfernen">${ic('close')}</button></div>`).join('') + `</div>`;
  }
  // Einrichtung (eigene App-Kennung bei Google)
  const open = gdUi.setup || !st.configured;
  h += `<div class="gd-setup${open ? ' open' : ''}"><button class="list-title gd-setup-toggle" data-act="gd-setup-toggle">${ic('settings')}Anmeldung einrichten${st.configured ? ' (App-Kennung eingetragen)' : ''}${ic(open ? 'up' : 'down')}</button>`;
  if (open) {
    h += `<p>Mit Anmeldung siehst du deine ganze Ablage. Dafür braucht FluxPlayer einmalig eine <b>eigene App-Kennung</b> von Google (kostenlos, ca. 5 Minuten). ` +
      `Es gibt keinen FluxPlayer-Server: Der Zugang bleibt verschlüsselt auf diesem PC, FluxPlayer liest nur (keine Änderungen an deinen Dateien).</p>` +
      `<ol class="gd-steps">` +
      `<li><button class="linkish" data-act="gd-console">Google Cloud Console</button> öffnen und ein Projekt anlegen (z. B. „FluxPlayer“).</li>` +
      `<li>Unter <b>APIs &amp; Dienste → Bibliothek</b> die <b>Google Drive API</b> aktivieren.</li>` +
      `<li><b>OAuth-Zustimmungsbildschirm</b> (Google Auth Platform): Zielgruppe <b>Extern</b>, App-Name und deine E-Mail eintragen. ` +
      `Unter <b>Zielgruppe → Testnutzer</b> deine Google-Adresse hinzufügen – oder die App <b>veröffentlichen</b> (sonst läuft die Anmeldung nach 7 Tagen ab).</li>` +
      `<li>Unter <b>Clients</b> einen neuen Client erstellen, Typ <b>Desktop-App</b>. Client-ID und Clientschlüssel hier einfügen.</li>` +
      `<li><b>Bei Google anmelden</b> klicken. Bei veröffentlichter, nicht überprüfter App zeigt Google „Diese App wurde nicht überprüft“ → <b>Erweitert → Weiter zu FluxPlayer</b>.</li></ol>` +
      `<div class="gd-form"><label>Client-ID<input id="gd-client-id" class="field" type="text" placeholder="…apps.googleusercontent.com" value="${esc(st.clientId || '')}" spellcheck="false" autocomplete="off"></label>` +
      `<label>Clientschlüssel<input id="gd-client-secret" class="field" type="password" placeholder="${st.hasSecret ? '(gespeichert – zum Ändern neu eingeben)' : 'GOCSPX-…'}" autocomplete="off"></label>` +
      `<div class="btn-row"><button class="btn primary" data-act="gd-save-login"${gdUi.busy === 'login' ? ' disabled' : ''}>${gdUi.busy === 'login' ? 'Warte auf den Browser…' : 'Speichern und bei Google anmelden'}</button>` +
      (gdUi.busy === 'login' ? `<button class="btn" data-act="gd-cancel-login">Abbrechen</button>` : '') + `</div></div>`;
  }
  h += `</div>`;
  if (gdUi.busy === 'login') h = `<div class="gd-wait">${ic('globe')}<p>Der Browser ist geöffnet – dort das Google-Konto wählen und <b>Zulassen</b> klicken.</p><button class="btn" data-act="gd-cancel-login">Abbrechen</button></div>` + h;
  return h;
}

function renderGdBody() {
  const el = $('#gd-body');
  if (!el) return;
  if (!gdUi.acct) { el.innerHTML = gdHomeHtml(); hydrateIcons(el); return; }
  const count = $('#gd-count');
  if (gdUi.loading) { el.innerHTML = `<div class="lib-empty"><div class="spinner"></div><p>Ordner wird geladen…</p></div>`; if (count) count.textContent = ''; return; }
  if (gdUi.error) {
    const auth = gdUi.errorCode === 'EAUTH';
    el.innerHTML = `<div class="lib-empty">${ic('warn')}<p>${esc(gdUi.error)}</p><div class="btn-row">` +
      (auth ? `<button class="btn primary" data-act="gd-login">${ic('replay')}Erneut anmelden</button>` : '') +
      `<button class="btn" data-act="gd-refresh">${ic('replay')}Erneut versuchen</button></div></div>`;
    hydrateIcons(el);
    return;
  }
  const o = gdOpts();
  const v = PlayerFeatures.nasView(gdUi.listing, { q: gdUi.q, sort: o.sort }, { positions: S.positions, watched: S.watched, meta: gdMeta() });
  if (count) count.textContent = (v.count === v.total ? `${v.total} Einträge` : `${v.count} von ${v.total}`) + (v.subs ? ` · ${v.subs} Untertitel` : '');
  let h = '';
  if (!v.count) h += `<div class="lib-empty"><p>${gdUi.q ? 'Nichts gefunden.' : 'In diesem Ordner liegen keine Videos oder Musik.'}</p></div>`;
  if (v.folders.length) {
    h += `<div class="cards dlna-folders">` + v.folders.map((f) => `<div class="vcard dlna-folder" data-act="gd-folder" data-src="${esc(f.src)}" title="${esc(f.name)}">` +
      `<div class="thumb folder">${ic(f.drive ? 'server' : 'folder')}</div><div class="ct"><div class="name">${esc(f.name)}</div><div class="meta">${f.drive ? 'Geteilte Ablage' : 'Ordner'}</div></div></div>`).join('') + `</div>`;
  }
  if (v.items.length) {
    h += o.mode === 'list' ? `<div class="lib-list">${v.items.map((it) => gdCard(it, 'list')).join('')}</div>` : `<div class="cards lib-cards">${v.items.map((it) => gdCard(it, 'grid')).join('')}</div>`;
  }
  el.innerHTML = h;
  hydrateIcons(el);
  gdThumbs(el);
}

/** Dauer aus Drive (videoMediaMetadata) ergänzt die eigene Messung */
function gdMeta() {
  const m = libMeta();
  for (const f of (gdUi.listing && gdUi.listing.files) || []) if (f.duration > 0 && !m[f.src]) m[f.src] = { d: Math.round(f.duration) };
  return m;
}

function gdCard(it, mode) {
  const meta = [];
  if (it.watched) meta.push('Gesehen');
  else if (it.frac > 0) meta.push('noch ' + fmtLeft(it.dur - it.pos));
  else if (it.dur > 0) meta.push(fmtTime(it.dur));
  if (it.size > 0) meta.push(fmtSize(it.size));
  if (it.kind === 'audio') meta.push('Musik');
  const badges = (it.watched ? `<span class="lbadge done">${ic('check')}</span>` : '') + (it.dur > 0 && mode === 'grid' ? `<span class="lbadge dur">${fmtTime(it.dur)}</span>` : '');
  const prog = it.frac > 0 ? `<div class="prog"><i style="width:${(it.frac * 100).toFixed(1)}%"></i></div>` : '';
  const icon = ic(it.kind === 'audio' ? 'audio' : 'movie');
  const src = esc(it.src);
  const th = it.thumb ? ` data-gthumb="${src}"` : '';
  const more = `<button class="icon ${mode === 'list' ? '' : 'x '}more" data-act="gd-menu" data-src="${src}" title="Mehr">${ic('more')}</button>`;
  if (mode === 'list') {
    return `<div class="lrow" data-act="gd-play" data-src="${src}" title="${esc(it.name)}"><div class="thumb sm"${th}>${icon}${prog}</div>` +
      `<div class="grow"><div class="name">${esc(it.title)}</div><div class="meta">${esc(meta.join(' · '))}</div></div>${badges}${more}</div>`;
  }
  return `<div class="vcard lcard" data-act="gd-play" data-src="${src}" title="${esc(it.name)}">` +
    `<div class="thumb"${th}>${icon}<div class="play">${ic('play')}</div>${badges}${prog}</div>` +
    `<div class="ct"><div class="name">${esc(it.title)}</div><div class="meta">${esc(meta.join(' · '))}</div></div>${more}</div>`;
}

/** Vorschaubilder von Google (klein, schon fertig berechnet) */
async function gdThumbs(root) {
  const els = [...root.querySelectorAll('[data-gthumb]:not(.has)')];
  for (const e of els) { const u = thumbCache.get(e.dataset.gthumb); if (u) { e.style.backgroundImage = `url("${u}")`; e.classList.add('has'); } }
  if (gdUi.thumbBusy) return;
  gdUi.thumbBusy = true;
  try {
    for (const e of els) {
      if (e.classList.contains('has') || !e.isConnected) continue;
      const src = e.dataset.gthumb;
      const u = await flux.gdrive.thumb(src).catch(() => null);
      if (!u) continue;
      thumbCache.set(src, u);
      for (const x of document.querySelectorAll('#gd-body [data-gthumb]')) if (x.dataset.gthumb === src) { x.style.backgroundImage = `url("${u}")`; x.classList.add('has'); }
    }
  } finally { gdUi.thumbBusy = false; }
}

function gdPlay(src, fromStart) {
  if (!gdUi.listing) return;
  const items = PlayerFeatures.nasView(gdUi.listing, { sort: gdOpts().sort }, {}).items;
  if (!items.length) { feedback('Keine Videos in diesem Ordner', 1800); return; }
  const i = src ? items.findIndex((x) => x.src === src) : 0;
  if (fromStart && src) setS({ positions: { ...(S.positions || {}), [src]: 0 } });
  playList(items.map((x) => ({ src: x.src, title: x.title, kind: 'file' })), Math.max(0, i));
}

let gdMenuEl = null;
function gdCloseMenu() { if (gdMenuEl) { gdMenuEl.remove(); gdMenuEl = null; } }
function gdMenu(html, anchor) {
  gdCloseMenu();
  gdMenuEl = document.createElement('div');
  gdMenuEl.className = 'ctx-menu';
  gdMenuEl.innerHTML = html;
  document.body.appendChild(gdMenuEl);
  hydrateIcons(gdMenuEl);
  const a = anchor ? anchor.getBoundingClientRect() : { left: innerWidth / 2, bottom: innerHeight / 2 };
  const r = gdMenuEl.getBoundingClientRect();
  gdMenuEl.style.left = Math.max(8, Math.min(a.left, innerWidth - r.width - 8)) + 'px';
  gdMenuEl.style.top = Math.min(a.bottom + 4, innerHeight - r.height - 8) + 'px';
}
function gdFileMenu(src, anchor) {
  const watched = !!(S.watched || {})[src];
  const hasPos = (S.positions || {})[src] > 0;
  const e = esc(src);
  gdMenu(`<button data-act="gd-play" data-src="${e}">${ic('play')}Abspielen</button>` +
    (hasPos ? `<button data-act="gd-play-start" data-src="${e}">${ic('replay')}Von vorne abspielen</button>` : '') +
    `<button data-act="gd-watched" data-src="${e}" data-on="${watched ? '0' : '1'}">${ic(watched ? 'eye' : 'checkCircle')}${watched ? 'Als ungesehen markieren' : 'Als gesehen markieren'}</button>` +
    `<button data-act="gd-convert" data-src="${e}">${ic('compress')}Umwandeln / verkleinern</button>` +
    `<button data-act="gd-copy-link" data-src="${e}">${ic('copy')}Drive-Link kopieren</button>`, anchor);
}

async function onGdAction(a, d, el) {
  if (!a.startsWith('gd-')) return false;
  gdCloseMenu();
  switch (a) {
    case 'gd-show': showView('gdrive'); return true;
    case 'gd-login': await gdLogin(); return true;
    case 'gd-cancel-login': flux.gdrive.cancelLogin(); return true;
    case 'gd-save-login': if (await gdSaveClient()) await gdLogin(); return true;
    case 'gd-setup-toggle': gdUi.setup = !gdUi.setup; renderGdBody(); return true;
    case 'gd-console': flux.openExternal('https://console.cloud.google.com/apis/credentials'); return true;
    case 'gd-logout': {
      if (d.sure !== '1') {
        gdMenu(`<button data-act="gd-logout" data-acct="${esc(d.acct)}" data-sure="1" class="danger">${ic('close')}Ja, abmelden</button><button data-act="gd-menu-close">${ic('back')}Abbrechen</button>`, el);
        return true;
      }
      await flux.gdrive.logout(d.acct);
      await gdLoad();
      for (const k of [...gdUi.cache.keys()]) if (k.startsWith(d.acct + '|')) gdUi.cache.delete(k);
      renderGd();
      return true;
    }
    case 'gd-menu-close': return true;
    case 'gd-root': gdOpen(d.acct, [{ id: d.id, rk: '', name: GD_ROOT_NAMES[d.id] || 'Ordner' }]); return true;
    case 'gd-recent': {
      if (d.kind === 'file') { playList([{ src: d.src, title: d.name.replace(/\.[^.]+$/, ''), kind: 'file' }], 0); return true; }
      const p = PlayerFeatures.gdParse(d.src);
      if (p) gdOpen(p.acct, [{ id: p.id, rk: p.rk, name: d.name }]);
      return true;
    }
    case 'gd-forget': await flux.gdrive.forgetLink(d.src); await gdLoad(); renderGdBody(); return true;
    case 'gd-folder': { const p = PlayerFeatures.gdParse(d.src); if (p) gdOpen(gdUi.acct, [...gdUi.stack, { id: p.id, rk: p.rk, name: p.name }]); return true; }
    case 'gd-crumb': { const i = +d.i; if (i === 0) gdClose(); else gdOpen(gdUi.acct, gdUi.stack.slice(0, i)); return true; }
    case 'gd-back': gdBack(); return true;
    case 'gd-refresh': {
      const top = gdUi.stack[gdUi.stack.length - 1];
      if (top) { gdUi.cache.delete(`${gdUi.acct}|${top.id}`); gdOpen(gdUi.acct, gdUi.stack); }
      return true;
    }
    case 'gd-mode': setGdOpts({ mode: d.mode === 'list' ? 'list' : 'grid' }); renderGd(); return true;
    case 'gd-play': gdPlay(d.src, false); return true;
    case 'gd-play-start': gdPlay(d.src, true); return true;
    case 'gd-play-all': gdPlay(null, false); return true;
    case 'gd-menu': gdFileMenu(d.src, el); return true;
    case 'gd-watched': setWatched(d.src, d.on === '1'); renderGdBody(); return true;
    case 'gd-convert': if (typeof convAdd === 'function') convAdd([d.src]); return true;
    case 'gd-to-library': { const c = gdCurrent(); if (c) await addLibraryFolder(c); return true; }
    case 'gd-copy-link': {
      const p = PlayerFeatures.gdParse(d.src);
      const link = p ? `https://drive.google.com/file/d/${p.id}/view${p.rk ? '?resourcekey=' + p.rk : ''}` : '';
      try { await navigator.clipboard.writeText(link); feedback('Link kopiert', 1500); } catch (_) { feedback(link, 3000); }
      return true;
    }
    default: return false;
  }
}

function initGdrive() {
  document.addEventListener('input', (e) => {
    if (e.target.id === 'gd-q') { gdUi.q = e.target.value; renderGdBody(); }
    if (e.target.id === 'gd-link') gdUi.link = e.target.value;
  });
  document.addEventListener('change', (e) => { if (e.target.id === 'gd-sort') { setGdOpts({ sort: e.target.value }); renderGdBody(); } });
  document.addEventListener('submit', (e) => {
    if (e.target.id !== 'gd-link-form') return;
    e.preventDefault();
    gdOpenLink(($('#gd-link') || {}).value);
  });
  document.addEventListener('pointerdown', (e) => {
    if (gdMenuEl && !gdMenuEl.contains(e.target) && !(e.target.closest && e.target.closest('[data-act="gd-menu"],[data-act="gd-logout"]'))) gdCloseMenu();
  }, true);
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && gdMenuEl) { gdCloseMenu(); e.stopPropagation(); return; }
    const here = typeof startView !== 'undefined' && startView === 'gdrive' && document.body.classList.contains('library');
    if (!here || /^(INPUT|TEXTAREA|SELECT)$/.test(e.target.tagName)) return;
    if (e.key === 'Backspace' && gdUi.acct) { e.preventDefault(); e.stopPropagation(); gdBack(); }
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'f') { const q = $('#gd-q'); if (q) { e.preventDefault(); e.stopPropagation(); q.focus(); q.select(); } }
  }, true);
  flux.on('gdrive:changed', (st) => { gdUi.st = st; if (startView === 'gdrive' && !gdUi.acct) renderGdBody(); });
}

function refreshGdIfVisible() { if (typeof startView !== 'undefined' && startView === 'gdrive' && gdUi.acct && gdUi.listing) renderGdBody(); }
