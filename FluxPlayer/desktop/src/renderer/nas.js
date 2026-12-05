'use strict';
/* global PlayerFeatures, ic, flux, S, $, esc, fmtTime, fmtSize, fmtLeft, setS, playList, feedback, hydrateIcons, thumbCache, showView, startView,
   addLibraryFolder, convAdd, setWatched, libMeta, saveLibMeta, videoThumb, LIB_NATIVE */
// NAS (UGREEN NASync und andere): Freigaben über SMB (Heimnetz) oder WebDAV (auch unterwegs) durchsuchen und abspielen.
// Verbindung, Suche und Dateizugriff laufen im Hauptprozess (src/main/nas/); Dateien heißen hier nas://<Gerät>/<Freigabe>/<Pfad>
// und laufen damit durch den ganzen Player (Fortsetzen, Untertitel, Umwandeln, Video verbessern, Ausschnitt, An Gerät senden).

const nasUi = {
  devices: [], // eingerichtete Geräte (ohne Passwörter)
  loaded: false,
  found: new Map(), // Adresse -> im Netzwerk gefundenes Gerät
  searching: false,
  searched: false,
  dev: null, // geöffnetes Gerät
  segs: [], // [Freigabe, Ordner, …]
  listing: null,
  loading: false,
  error: '',
  errorCode: '',
  q: '',
  form: null, // Einrichten/Anmelden: {id?, proto, host, port, https, user, guest, name, …, busy, error, cert, trust}
  cache: new Map(), // `${id}|${segs}` -> listing
  seq: 0,
  thumbQueue: [],
  thumbBusy: false,
  thumbFailed: new Set()
};
const NAS_AUTH = /^(SMB_c000006[de]|SMB_c0000071|SMB_c0000072|SMB_c0000224|SMB_c0000234|SMB_c0000022|EAUTH|EACCES)$/;

function nasOpts() { return { mode: 'grid', sort: 'name', ...(S.nasView || {}) }; }
function setNasOpts(patch) { setS({ nasView: { ...nasOpts(), ...patch } }); }

/** Ansicht anzeigen (aus showView) – Geräte laden, beim ersten Mal im Netzwerk suchen */
async function showNas() {
  renderNas();
  if (!nasUi.loaded) await nasLoadDevices();
  if (!nasUi.searched && !nasUi.searching) nasSearch();
}

async function nasLoadDevices() {
  try { nasUi.devices = await flux.nas.devices(); } catch (e) { nasUi.error = e.message; }
  nasUi.loaded = true;
  if (!nasUi.dev) renderNas();
}

let nasUnsub = null;
async function nasSearch() {
  nasUi.searching = true;
  nasUi.searched = true;
  if (!nasUi.dev) renderNas();
  if (!nasUnsub) nasUnsub = flux.on('nas:found', (d) => { nasUi.found.set(d.address, d); if (!nasUi.dev) renderNasBody(); });
  try {
    const list = await flux.nas.discover();
    for (const d of list) nasUi.found.set(d.address, d);
  } catch (e) { nasUi.error = 'Suche fehlgeschlagen: ' + e.message; }
  nasUi.searching = false;
  if (!nasUi.dev) renderNas();
}

/** Gefundenes Gerät schon eingerichtet? (gleiche Adresse oder gleiche Server-GUID) */
function nasSavedFor(d) {
  return nasUi.devices.find((e) => e.host === d.address || (d.serverGuid && e.serverGuid === d.serverGuid) || (d.dnsName && e.host && e.host.toLowerCase() === d.dnsName.toLowerCase()));
}

// ------------------------------------------------------------------ Durchsuchen
async function nasOpen(dev, segs = []) {
  if (!dev) return;
  nasUi.dev = dev;
  nasUi.segs = segs;
  nasUi.q = '';
  nasUi.error = ''; nasUi.errorCode = '';
  const key = dev.id + '|' + segs.join('/');
  const seq = ++nasUi.seq;
  nasUi.listing = nasUi.cache.get(key) || null;
  nasUi.loading = !nasUi.listing;
  renderNas();
  if (nasUi.listing) return;
  const r = await flux.nas.list(dev.id, segs).catch((e) => ({ ok: false, error: e.message }));
  if (seq !== nasUi.seq) return;
  if (r.ok) { nasUi.cache.set(key, r); nasUi.listing = r; } else { nasUi.error = r.error; nasUi.errorCode = r.code || ''; }
  nasUi.loading = false;
  renderNas();
}

function nasBack() {
  if (!nasUi.dev) return;
  if (!nasUi.segs.length) { nasClose(); return; }
  nasOpen(nasUi.dev, nasUi.segs.slice(0, -1));
}
function nasClose() { nasUi.dev = null; nasUi.segs = []; nasUi.listing = null; nasUi.error = ''; nasUi.seq++; renderNas(); }

function nasCurrent() { return nasUi.dev ? PlayerFeatures.nasSrc(nasUi.dev.id, nasUi.segs) : ''; }

// ------------------------------------------------------------------ Darstellung
function renderNas() {
  const el = $('#nas-view');
  if (!el) return;
  if (!nasUi.dev) {
    const n = nasUi.devices.length;
    el.innerHTML = `<div class="lib-head"><h1>NAS</h1><span class="lib-count">${n ? n + (n === 1 ? ' Gerät eingerichtet' : ' Geräte eingerichtet') : ''}</span><span class="spacer"></span>` +
      `<button class="btn small" data-act="nas-search"${nasUi.searching ? ' disabled' : ''}>${ic('replay')}${nasUi.searching ? 'Suche läuft…' : 'Erneut suchen'}</button>` +
      `<button class="btn small primary" data-act="nas-add-show">${ic('add')}NAS hinzufügen</button></div><div id="nas-body"></div>`;
  } else {
    const o = nasOpts();
    const sorts = Object.entries(PlayerFeatures.NAS_SORTS).map(([k, v]) => `<option value="${k}"${o.sort === k ? ' selected' : ''}>${esc(v)}</option>`).join('');
    const parts = [nasUi.dev.name, ...nasUi.segs];
    const crumbs = parts.map((p, i) => i === parts.length - 1 ? `<span class="crumb cur">${esc(p)}</span>`
      : `<button class="crumb" data-act="nas-crumb" data-i="${i}">${esc(p)}</button>`).join(`<span class="crumb-sep">›</span>`);
    const inFolder = nasUi.segs.length > 0;
    el.innerHTML = `<div class="lib-head"><button class="icon" data-act="nas-back" title="Zurück">${ic('back')}</button><div class="crumbs">${crumbs}</div>` +
      `<span class="lib-count" id="nas-count"></span><span class="spacer"></span>` +
      `<button class="icon" data-act="nas-refresh" title="Ordner neu laden">${ic('replay')}</button>` +
      (inFolder ? `<button class="btn small" data-act="nas-to-library" title="Diesen Ordner mit Vorschaubildern und Fortschritt in die Mediathek aufnehmen">${ic('library')}Zur Mediathek</button>` : '') +
      (inFolder ? `<button class="btn small" data-act="nas-convert-dir" title="Alle Videos dieses Ordners umwandeln/verkleinern">${ic('compress')}Umwandeln</button>` : '') +
      (inFolder ? `<button class="btn small primary" data-act="nas-play-all" title="Alle Videos dieses Ordners nacheinander">${ic('play')}Alle abspielen</button>` : '') + `</div>` +
      (inFolder ? `<div class="lib-tools"><label class="lib-search">${ic('search')}<input id="nas-q" type="text" placeholder="In diesem Ordner suchen" value="${esc(nasUi.q)}" spellcheck="false" autocomplete="off"></label>` +
        `<select id="nas-sort" class="field lib-sort" title="Sortieren">${sorts}</select>` +
        `<div class="seg"><button class="${o.mode === 'grid' ? 'on' : ''}" data-act="nas-mode" data-mode="grid" title="Raster">${ic('image')}</button>` +
        `<button class="${o.mode === 'list' ? 'on' : ''}" data-act="nas-mode" data-mode="list" title="Liste">${ic('menu')}</button></div></div>` : '') +
      `<div id="nas-body"></div>`;
  }
  hydrateIcons(el);
  renderNasBody();
}

function renderNasBody() {
  const el = $('#nas-body');
  if (!el) return;
  if (!nasUi.dev) { el.innerHTML = nasDevicesHtml(); hydrateIcons(el); nasFocusForm(); return; }
  const count = $('#nas-count');
  if (nasUi.loading) { el.innerHTML = `<div class="lib-empty"><div class="spinner"></div><p>${nasUi.segs.length ? 'Ordner wird geladen…' : 'Verbinde mit ' + esc(nasUi.dev.name) + '…'}</p></div>`; if (count) count.textContent = ''; return; }
  if (nasUi.error) {
    const auth = NAS_AUTH.test(nasUi.errorCode) || /CERT_/.test(nasUi.errorCode);
    el.innerHTML = `<div class="lib-empty">${ic('warn')}<p>${esc(nasUi.error)}</p><div class="btn-row">` +
      (auth ? `<button class="btn primary" data-act="nas-edit" data-id="${esc(nasUi.dev.id)}">${ic('settings')}Anmeldung ändern</button>` : '') +
      `<button class="btn" data-act="nas-refresh">${ic('replay')}Erneut versuchen</button></div>` +
      (!auth ? `<p class="small">Ist das NAS eingeschaltet und im selben Netz? Unterwegs klappt der Zugriff über WebDAV (HTTPS) oder ein VPN.</p>` : '') + `</div>`;
    hydrateIcons(el);
    return;
  }
  const o = nasOpts();
  const v = PlayerFeatures.nasView(nasUi.listing, { q: nasUi.q, sort: o.sort }, { positions: S.positions, watched: S.watched, meta: libMeta() });
  if (count) count.textContent = nasUi.listing && nasUi.listing.share ? `${v.folders.length} ${v.folders.length === 1 ? 'Freigabe' : 'Freigaben'}`
    : (v.count === v.total ? `${v.total} Einträge` : `${v.count} von ${v.total}`) + (v.subs ? ` · ${v.subs} Untertitel` : '');
  let h = '';
  if (!v.count) {
    h += nasUi.listing && nasUi.listing.share
      ? `<div class="lib-empty">${ic('folder')}<h2>Keine Freigaben sichtbar</h2><p>Dieser Benutzer darf keine Freigabe lesen – in UGOS unter den Benutzer-Berechtigungen den Ordner freigeben.</p></div>`
      : `<div class="lib-empty"><p>${nasUi.q ? 'Nichts gefunden.' : 'In diesem Ordner liegen keine Videos oder Musik.'}</p></div>`;
  }
  if (v.folders.length) {
    const share = nasUi.listing && nasUi.listing.share;
    h += `<div class="cards dlna-folders">` + v.folders.map((f) => `<div class="vcard dlna-folder" data-act="nas-folder" data-name="${esc(f.name)}" title="${esc(f.name)}">` +
      `<div class="thumb folder">${ic(share ? 'folderOpen' : 'folder')}</div><div class="ct"><div class="name">${esc(f.name)}</div>` +
      `<div class="meta">${esc(share ? (f.comment || 'Freigabe') : 'Ordner')}</div></div></div>`).join('') + `</div>`;
  }
  if (v.items.length) {
    h += o.mode === 'list' ? `<div class="lib-list">${v.items.map((it) => nasCard(it, 'list')).join('')}</div>`
      : `<div class="cards lib-cards">${v.items.map((it) => nasCard(it, 'grid')).join('')}</div>`;
  }
  el.innerHTML = h;
  hydrateIcons(el);
  nasThumbs(el);
}

function nasCard(it, mode) {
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
  const more = `<button class="icon ${mode === 'list' ? '' : 'x '}more" data-act="nas-menu" data-src="${src}" title="Mehr">${ic('more')}</button>`;
  if (mode === 'list') {
    return `<div class="lrow" data-act="nas-play" data-src="${src}" title="${esc(it.name)}"><div class="thumb sm" data-nthumb="${src}" data-kind="${it.kind}">${icon}${prog}</div>` +
      `<div class="grow"><div class="name">${esc(it.title)}</div><div class="meta">${esc(meta.join(' · '))}</div></div>${badges}${more}</div>`;
  }
  return `<div class="vcard lcard" data-act="nas-play" data-src="${src}" title="${esc(it.name)}">` +
    `<div class="thumb" data-nthumb="${src}" data-kind="${it.kind}">${icon}<div class="play">${ic('play')}</div>${badges}${prog}</div>` +
    `<div class="ct"><div class="name">${esc(it.title)}</div><div class="meta">${esc(meta.join(' · '))}</div></div>${more}</div>`;
}

function nasDevicesHtml() {
  let h = nasUi.form ? nasFormHtml() : '';
  if (nasUi.devices.length) {
    h += `<div class="list-title">${ic('nas')}Eingerichtet</div><div class="cards dlna-servers">` + nasUi.devices.map((d) =>
      `<div class="vcard dlna-server nas-dev" data-act="nas-open" data-id="${esc(d.id)}" title="${esc(PlayerFeatures.nasDeviceMeta(d))}">` +
      `<div class="thumb srv">${ic('nas')}${d.ugreen ? '<span class="nas-brand">UGREEN</span>' : ''}${d.trust ? `<span class="nas-lock" title="Zertifikat geprüft">${ic('check')}</span>` : ''}</div>` +
      `<div class="ct"><div class="name">${esc(d.name)}</div><div class="meta">${esc(PlayerFeatures.nasDeviceMeta(d))}</div></div>` +
      `<button class="icon x more" data-act="nas-dev-menu" data-id="${esc(d.id)}" title="Bearbeiten">${ic('more')}</button></div>`).join('') + `</div>`;
  }
  const fresh = [...nasUi.found.values()].filter((d) => (d.smb || (d.webdav && (d.webdav.http || d.webdav.https))) && !nasSavedFor(d));
  if (fresh.length) {
    h += `<div class="list-title">${ic('wifi')}Im Netzwerk gefunden</div><div class="cards dlna-servers">` + fresh.map((d) => {
      const what = [d.model || (d.ugreen ? 'UGREEN NAS' : ''), d.address, d.smb ? 'SMB' : '', d.webdav && (d.webdav.https || d.webdav.http) ? 'WebDAV' : ''].filter(Boolean).join(' · ');
      return `<div class="vcard dlna-server nas-found" data-act="nas-setup" data-addr="${esc(d.address)}" title="Einrichten">` +
        `<div class="thumb srv">${ic('nas')}${d.ugreen ? '<span class="nas-brand">UGREEN</span>' : ''}</div>` +
        `<div class="ct"><div class="name">${esc(d.name || d.dnsName || d.address)}</div><div class="meta">${esc(what)}</div></div>` +
        `<span class="nas-setup-hint">${ic('add')}Einrichten</span></div>`;
    }).join('') + `</div>`;
  }
  if (!nasUi.devices.length && !fresh.length && !nasUi.form) {
    if (nasUi.searching) h += `<div class="lib-empty"><div class="spinner"></div><p>Suche NAS im Heimnetz…</p></div>`;
    else {
      h += `<div class="lib-empty">${ic('nas')}<h2>Kein NAS gefunden</h2>` +
        `<p>FluxPlayer findet NAS-Geräte mit <b>SMB</b>-Freigaben im Heimnetz – UGREEN NASync (DXP/DH-Serie) wird erkannt, Synology, QNAP, ` +
        `Fritz!Box-Speicher und Windows-Freigaben funktionieren genauso.</p>` +
        `<p>Nicht dabei? In UGOS bei den Dateidiensten <b>SMB</b> einschalten, PC und NAS im selben Netz – oder die Adresse von Hand eingeben. ` +
        `Für unterwegs <b>WebDAV</b> (HTTPS, Port 5006) einschalten.</p>` +
        `<button class="btn primary" data-act="nas-add-show">${ic('add')}NAS hinzufügen</button></div>`;
    }
  } else if (nasUi.searching) h += `<div class="lib-note"><div class="spinner sm"></div> Suche läuft…</div>`;
  if (nasUi.error) h += `<div class="lib-note">${ic('warn')} ${esc(nasUi.error)}</div>`;
  return h;
}

// ------------------------------------------------------------------ Einrichten / Anmelden
function nasFormFrom(d, existing) {
  if (existing) {
    const e = existing;
    let host = e.host; let port = e.port || ''; let https = true;
    if (e.proto === 'webdav') { try { const u = new URL(e.url); host = u.hostname; port = u.port || (u.protocol === 'https:' ? 443 : 80); https = u.protocol === 'https:'; } catch (_) { /* wie gespeichert */ } }
    return { id: e.id, proto: e.proto, host, port: String(port || ''), https, user: e.user || '', guest: !!e.guest, name: e.name, ugreen: e.ugreen, model: e.model, web: e.web,
      hasPassword: e.hasPassword, oldFp: e.trust ? e.trust.fingerprint : '', password: '' };
  }
  d = d || {};
  const dav = d.webdav || {};
  const proto = d.smb || (!dav.https && !dav.http) ? 'smb' : 'webdav';
  return { proto, host: d.address || '', port: proto === 'webdav' ? String(dav.https || dav.http || 5006) : '', https: proto === 'webdav' ? !!dav.https || !dav.http : true,
    user: '', guest: false, password: '', name: d.name || d.dnsName || '', ugreen: !!d.ugreen, model: d.model || '', web: d.web || '', webdav: dav };
}

function nasFormHtml() {
  const f = nasUi.form;
  const title = f.id ? `Anmeldung für „${esc(f.name)}“ ändern` : f.ugreen ? `UGREEN-NAS einrichten${f.model ? ' (' + esc(f.model) + ')' : ''}` : 'NAS einrichten';
  const dav = f.proto === 'webdav';
  let h = `<div class="nas-form"><h3>${ic('nas')}${title}</h3>` +
    `<div class="seg nas-proto"><button class="${!dav ? 'on' : ''}" data-act="nas-proto" data-proto="smb">SMB – im Heimnetz</button>` +
    `<button class="${dav ? 'on' : ''}" data-act="nas-proto" data-proto="webdav">WebDAV – auch unterwegs</button></div>` +
    `<div class="nas-grid">` +
    `<label>Adresse<input id="nas-f-host" class="field" type="text" value="${esc(f.host)}" placeholder="${dav ? 'nas.meine-domain.de oder 192.168.1.20' : '192.168.1.20 oder \\\\NAS-Name'}" spellcheck="false" autocomplete="off"></label>` +
    `<label class="nas-port">Port<input id="nas-f-port" class="field" type="text" inputmode="numeric" value="${esc(f.port)}" placeholder="${dav ? (f.https ? '5006' : '5005') : '445'}"></label>` +
    `<label>Benutzer<input id="nas-f-user" class="field" type="text" value="${esc(f.user)}" placeholder="UGOS-Benutzername" spellcheck="false" autocomplete="off"${f.guest ? ' disabled' : ''}></label>` +
    `<label>Passwort<input id="nas-f-pw" class="field" type="password" value="${esc(f.password)}" placeholder="${f.id && f.hasPassword ? 'unverändert lassen' : ''}" autocomplete="off"${f.guest ? ' disabled' : ''}></label>` +
    `<label class="nas-wide">Anzeigename (optional)<input id="nas-f-name" class="field" type="text" value="${esc(f.name)}" placeholder="z. B. Wohnzimmer-NAS" spellcheck="false" autocomplete="off"></label>` +
    `</div><div class="nas-checks">` +
    (!dav ? `<label class="check"><input type="checkbox" id="nas-f-guest"${f.guest ? ' checked' : ''}> Als Gast (ohne Anmeldung)</label>` : '') +
    (dav ? `<label class="check"><input type="checkbox" id="nas-f-https"${f.https ? ' checked' : ''}> Verschlüsselt (HTTPS)</label>` : '') + `</div>` +
    `<p class="small">${dav ? 'WebDAV muss in UGOS bei den Dateidiensten eingeschaltet sein (Standard: HTTPS 5006, HTTP 5005). Für unterwegs eine Portweiterleitung, den ' +
      'Fernzugriff des NAS oder ein VPN nutzen; ohne HTTPS gehen Passwort und Videos unverschlüsselt durchs Internet.'
      : 'SMB ist im Heimnetz am schnellsten. Das Passwort wird nur auf diesem PC gespeichert, verschlüsselt mit deinem Windows-Konto.'}</p>`;
  if (f.cert) {
    const changed = f.cert.changed;
    h += `<div class="nas-cert${changed ? ' bad' : ''}">${ic('warn')}<div><b>${changed ? 'Das Zertifikat des NAS hat sich geändert!' : 'Das NAS verwendet ein eigenes Zertifikat'}</b>` +
      `<p>${changed ? 'Wenn du das Zertifikat auf dem NAS nicht selbst erneuert hast, könnte jemand die Verbindung umleiten – dann nicht verbinden.'
        : 'Bei UGREEN und anderen NAS ist ein selbst ausgestelltes Zertifikat üblich. FluxPlayer merkt sich diesen Fingerabdruck und warnt, falls er sich ändert.'}</p>` +
      `<dl><dt>Ausgestellt für</dt><dd>${esc(f.cert.subject || '–')}</dd><dt>Gültig bis</dt><dd>${esc(f.cert.validTo || '–')}</dd>` +
      `<dt>SHA-256</dt><dd class="fp">${esc(f.cert.fingerprint || '')}</dd></dl>` +
      `<button class="btn ${changed ? '' : 'primary'}" data-act="nas-trust">${changed ? 'Neues Zertifikat trotzdem vertrauen' : 'Vertrauen und verbinden'}</button></div></div>`;
  }
  if (f.error) h += `<div class="nas-err">${ic('warn')} ${esc(f.error)}</div>`;
  h += `<div class="btn-row"><button class="btn primary" data-act="nas-save"${f.busy ? ' disabled' : ''}>${f.busy ? 'Verbinde…' : f.id ? 'Speichern' : 'Verbinden'}</button>` +
    `<button class="btn" data-act="nas-add-hide">Abbrechen</button>` +
    (f.web ? `<span class="spacer"></span><button class="btn small" data-act="nas-web" data-url="${esc(f.web)}" title="UGOS im Browser öffnen">${ic('globe')}UGOS öffnen</button>` : '') + `</div></div>`;
  return h;
}

let nasFormFocused = false;
function nasFocusForm() {
  if (!nasUi.form || nasFormFocused) return;
  nasFormFocused = true;
  const f = nasUi.form;
  const el = !f.host ? $('#nas-f-host') : !f.guest && !f.user ? $('#nas-f-user') : !f.guest ? $('#nas-f-pw') : null;
  if (el) el.focus();
}

function nasFormRead() {
  const f = nasUi.form;
  if (!f) return;
  const v = (id) => { const e = $(id); return e ? e.value : undefined; };
  for (const [k, id] of [['host', '#nas-f-host'], ['port', '#nas-f-port'], ['user', '#nas-f-user'], ['password', '#nas-f-pw'], ['name', '#nas-f-name']]) {
    const x = v(id);
    if (x !== undefined) f[k] = x;
  }
  const g = $('#nas-f-guest'); if (g) f.guest = g.checked;
  const s = $('#nas-f-https'); if (s) f.https = s.checked;
}

function nasShowForm(form) {
  nasUi.form = form;
  nasFormFocused = false;
  if (nasUi.dev) nasClose(); else renderNasBody();
  const sc = $('.start-scroll');
  if (sc) sc.scrollTop = 0;
}

/** Eingaben → Eintrag für den Hauptprozess */
function nasFormEntry(f) {
  const host = f.host.trim();
  const port = Number(f.port) || undefined;
  const e = { proto: f.proto, user: f.guest ? '' : f.user.trim(), name: f.name.trim(), ugreen: !!f.ugreen, model: f.model || '', web: f.web || '' };
  if (f.id) e.id = f.id;
  if (f.proto === 'webdav') {
    e.url = /^https?:\/\//i.test(host) ? host : `${f.https ? 'https' : 'http'}://${host.replace(/\/+$/, '')}:${port || (f.https ? 5006 : 5005)}/`;
  } else {
    e.host = host;
    if (port) e.port = port;
  }
  if (f.trust) e.trust = f.trust;
  return e;
}

async function nasSave() {
  nasFormRead();
  const f = nasUi.form;
  if (!f || f.busy) return;
  if (!f.host.trim()) { f.error = 'Bitte die Adresse des NAS eingeben.'; renderNasBody(); return; }
  if (f.proto === 'smb' && !f.guest && !f.user.trim()) { f.error = 'Bitte Benutzername eingeben – oder „Als Gast“ wählen.'; renderNasBody(); return; }
  f.busy = true; f.error = '';
  renderNasBody();
  const pw = f.guest ? '' : (f.id && f.hasPassword && !f.password ? null : f.password);
  const r = await flux.nas.add(nasFormEntry(f), pw).catch((e) => ({ ok: false, error: e.message }));
  f.busy = false;
  if (!r.ok) {
    if ((r.code === 'CERT_UNTRUSTED' || r.code === 'CERT_CHANGED') && r.cert) {
      // gleiches Zertifikat wie beim letzten Mal (z. B. Passwort geändert): ohne Rückfrage weiter
      if (f.oldFp && f.oldFp === r.cert.fingerprint && !f.trust) { f.trust = { fingerprint: r.cert.fingerprint, pem: r.cert.pem }; return nasSave(); }
      f.cert = { ...r.cert, changed: r.code === 'CERT_CHANGED' || (!!f.oldFp && f.oldFp !== r.cert.fingerprint) };
      f.error = '';
    } else {
      f.error = r.error || 'Verbindung fehlgeschlagen';
      f.cert = null;
    }
    renderNasBody();
    return;
  }
  const entry = r.entry;
  nasUi.form = null;
  nasUi.cache.clear();
  await nasLoadDevices();
  feedback((f.id ? 'Gespeichert: ' : 'NAS eingerichtet: ') + entry.name, 2000);
  const dev = nasUi.devices.find((d) => d.id === entry.id);
  if (dev) nasOpen(dev, []);
}

// ------------------------------------------------------------------ Vorschaubilder
/** gemerkte Bilder sofort, fehlende im Heimnetz (SMB) nach und nach erzeugen – über WebDAV nicht (Datenvolumen unterwegs) */
async function nasThumbs(root) {
  const els = [...root.querySelectorAll('[data-nthumb]:not(.has)')];
  if (!els.length) return;
  const want = els.map((e) => e.dataset.nthumb).filter((k) => !thumbCache.has(k));
  if (want.length) {
    try { const got = await flux.thumbs.get(want); for (const k of want) if (got[k]) thumbCache.set(k, got[k]); } catch (_) { /* ohne */ }
  }
  const smb = nasUi.dev && nasUi.dev.proto === 'smb';
  for (const e of els) {
    const u = thumbCache.get(e.dataset.nthumb);
    if (u) { e.style.backgroundImage = `url("${u}")`; e.classList.add('has'); } else if (smb && e.dataset.kind === 'video' && !nasUi.thumbFailed.has(e.dataset.nthumb) &&
      !nasUi.thumbQueue.includes(e.dataset.nthumb)) nasUi.thumbQueue.push(e.dataset.nthumb);
  }
  nasPumpThumbs();
}

async function nasPumpThumbs() {
  if (nasUi.thumbBusy) return;
  nasUi.thumbBusy = true;
  try {
    while (nasUi.thumbQueue.length) {
      if (startView !== 'nas' || !document.body.classList.contains('library')) { nasUi.thumbQueue.length = 0; break; }
      const src = nasUi.thumbQueue.shift();
      if (!document.querySelector(`#nas-body [data-nthumb="${CSS.escape(src)}"]`)) continue; // Ordner gewechselt
      const ext = String(src).split('.').pop().toLowerCase();
      let r = null;
      if (LIB_NATIVE.includes(ext)) r = await videoThumb(src).catch(() => null);
      if (!r) r = await flux.library.thumb(src).catch(() => null);
      if (!r) { nasUi.thumbFailed.add(src); continue; }
      thumbCache.set(src, r.dataUrl);
      if (r.duration > 0) { libMeta()[src] = { d: Math.round(r.duration), w: r.width || 0, h: r.height || 0 }; saveLibMeta(); }
      for (const e of document.querySelectorAll('#nas-body [data-nthumb]')) if (e.dataset.nthumb === src) { e.style.backgroundImage = `url("${r.dataUrl}")`; e.classList.add('has'); }
    }
  } finally { nasUi.thumbBusy = false; }
}

// ------------------------------------------------------------------ Abspielen & Co.
/** Alle Videos/Musik des Ordners als Wiedergabeliste (in der angezeigten Reihenfolge) */
function nasPlay(src, fromStart) {
  if (!nasUi.listing) return;
  const items = PlayerFeatures.nasView(nasUi.listing, { sort: nasOpts().sort }, {}).items;
  if (!items.length) { feedback('Keine Videos in diesem Ordner', 1800); return; }
  const i = src ? items.findIndex((x) => x.src === src) : 0;
  if (fromStart && src) setS({ positions: { ...(S.positions || {}), [src]: 0 } });
  playList(items.map((x) => ({ src: x.src, title: x.title, kind: 'file' })), Math.max(0, i));
}

let nasMenuEl = null;
function nasCloseMenu() { if (nasMenuEl) { nasMenuEl.remove(); nasMenuEl = null; } }
let nasMenuAnchor = null;
function nasMenu(html, anchor) {
  nasCloseMenu();
  if (anchor) nasMenuAnchor = anchor;
  anchor = anchor || nasMenuAnchor;
  nasMenuEl = document.createElement('div');
  nasMenuEl.className = 'ctx-menu';
  nasMenuEl.innerHTML = html;
  document.body.appendChild(nasMenuEl);
  hydrateIcons(nasMenuEl);
  const a = anchor ? anchor.getBoundingClientRect() : { left: innerWidth / 2, bottom: innerHeight / 2 };
  const r = nasMenuEl.getBoundingClientRect();
  nasMenuEl.style.left = Math.max(8, Math.min(a.left, innerWidth - r.width - 8)) + 'px';
  nasMenuEl.style.top = Math.min(a.bottom + 4, innerHeight - r.height - 8) + 'px';
}

function nasFileMenu(src, anchor) {
  const watched = !!(S.watched || {})[src];
  const hasPos = (S.positions || {})[src] > 0;
  const e = esc(src);
  nasMenu(`<button data-act="nas-play" data-src="${e}">${ic('play')}Abspielen</button>` +
    (hasPos ? `<button data-act="nas-play-start" data-src="${e}">${ic('replay')}Von vorne abspielen</button>` : '') +
    `<button data-act="nas-watched" data-src="${e}" data-on="${watched ? '0' : '1'}">${ic(watched ? 'eye' : 'checkCircle')}${watched ? 'Als ungesehen markieren' : 'Als gesehen markieren'}</button>` +
    `<button data-act="nas-convert" data-src="${e}">${ic('compress')}Umwandeln / verkleinern</button>` +
    `<button data-act="nas-copy-path" data-src="${e}">${ic('copy')}Netzwerkpfad kopieren</button>`, anchor);
}

function nasDevMenu(id, anchor) {
  const d = nasUi.devices.find((x) => x.id === id);
  if (!d) return;
  nasMenu(`<button data-act="nas-open" data-id="${esc(id)}">${ic('folderOpen')}Öffnen</button>` +
    `<button data-act="nas-edit" data-id="${esc(id)}">${ic('settings')}Anmeldung &amp; Adresse ändern</button>` +
    (d.web ? `<button data-act="nas-web" data-url="${esc(d.web)}">${ic('globe')}UGOS im Browser öffnen</button>` : '') +
    `<button data-act="nas-remove" data-id="${esc(id)}">${ic('delete')}Entfernen</button>`, anchor);
}

/** \\host\Freigabe\Ordner\Datei (SMB) bzw. die WebDAV-Adresse – zum Einfügen im Explorer */
function nasDisplayPath(src) {
  const p = PlayerFeatures.nasParse(src);
  const d = p && nasUi.devices.find((x) => x.id === p.id);
  if (!d) return src;
  if (d.proto === 'webdav') { try { return new URL(p.segs.map(encodeURIComponent).join('/'), d.url).toString(); } catch (_) { return src; } }
  return '\\\\' + d.host + '\\' + p.segs.join('\\');
}

/** Aktionen (aus onActionExtra); true = erledigt */
async function onNasAction(a, d, el) {
  if (!/^nas-/.test(a)) return false;
  const anchor = el && el.closest && el.closest('.ctx-menu') ? null : el;
  if (a !== 'nas-menu' && a !== 'nas-dev-menu' && !(a === 'nas-remove' && d.sure !== '1')) nasCloseMenu();
  switch (a) {
    case 'nas-show': showView('nas'); return true;
    case 'nas-search': nasUi.error = ''; await nasSearch(); return true;
    case 'nas-add-show': nasShowForm(nasFormFrom(null)); return true;
    case 'nas-add-hide': nasUi.form = null; renderNasBody(); return true;
    case 'nas-setup': { const f = nasUi.found.get(d.addr); if (f) nasShowForm(nasFormFrom(f)); return true; }
    case 'nas-edit': { const dev = nasUi.devices.find((x) => x.id === d.id); if (dev) nasShowForm(nasFormFrom(null, dev)); return true; }
    case 'nas-proto': {
      nasFormRead();
      const f = nasUi.form;
      if (f && f.proto !== d.proto) {
        f.proto = d.proto; f.cert = null; f.trust = null; f.error = '';
        const dav = f.webdav || {};
        f.port = d.proto === 'webdav' ? String(dav.https || dav.http || 5006) : '';
        f.https = d.proto === 'webdav' ? !!dav.https || !dav.http : true;
        if (d.proto === 'webdav') f.guest = false;
        renderNasBody();
      }
      return true;
    }
    case 'nas-save': await nasSave(); return true;
    case 'nas-trust': {
      nasFormRead();
      const f = nasUi.form;
      if (f && f.cert) { f.trust = { fingerprint: f.cert.fingerprint, pem: f.cert.pem }; f.oldFp = f.cert.fingerprint; f.cert = null; await nasSave(); }
      return true;
    }
    case 'nas-web': if (d.url) flux.openExternal(d.url); return true;
    case 'nas-remove': {
      const dev = nasUi.devices.find((x) => x.id === d.id);
      if (!dev) return true;
      if (d.sure !== '1') { // zweiter Klick bestätigt
        nasMenu(`<div class="ctx-note">„${esc(dev.name)}“ entfernen? Gespeichertes Passwort und Zertifikat werden gelöscht – die Dateien auf dem NAS bleiben.</div>` +
          `<button data-act="nas-remove" data-id="${esc(dev.id)}" data-sure="1" class="danger">${ic('delete')}Ja, entfernen</button>` +
          `<button data-act="nas-menu-close">${ic('close')}Abbrechen</button>`, anchor || nasMenuAnchor);
        return true;
      }
      await flux.nas.remove(d.id);
      nasUi.cache.clear();
      await nasLoadDevices();
      return true;
    }
    case 'nas-dev-menu': nasDevMenu(d.id, el); return true;
    case 'nas-menu-close': return true;
    case 'nas-open': { const dev = nasUi.devices.find((x) => x.id === d.id); if (dev) { nasUi.form = null; nasOpen(dev, []); } return true; }
    case 'nas-folder': nasOpen(nasUi.dev, [...nasUi.segs, d.name]); return true;
    case 'nas-crumb': { const i = +d.i; if (i === 0) nasOpen(nasUi.dev, []); else nasOpen(nasUi.dev, nasUi.segs.slice(0, i)); return true; }
    case 'nas-back': nasBack(); return true;
    case 'nas-refresh': {
      if (!nasUi.dev) { await nasLoadDevices(); await nasSearch(); return true; }
      nasUi.cache.delete(nasUi.dev.id + '|' + nasUi.segs.join('/'));
      nasOpen(nasUi.dev, nasUi.segs);
      return true;
    }
    case 'nas-mode': setNasOpts({ mode: d.mode === 'list' ? 'list' : 'grid' }); renderNas(); return true;
    case 'nas-play': nasPlay(d.src, false); return true;
    case 'nas-play-start': nasPlay(d.src, true); return true;
    case 'nas-play-all': nasPlay(null, false); return true;
    case 'nas-menu': nasFileMenu(d.src, el); return true;
    case 'nas-watched': setWatched(d.src, d.on === '1'); renderNasBody(); return true;
    case 'nas-convert': if (typeof convAdd === 'function') convAdd([d.src]); return true;
    case 'nas-convert-dir': {
      const items = nasUi.listing ? PlayerFeatures.nasView(nasUi.listing, { sort: nasOpts().sort }, {}).items.filter((x) => x.kind === 'video') : [];
      if (!items.length) { feedback('Keine Videos in diesem Ordner', 1800); return true; }
      if (typeof convAdd === 'function') convAdd(items.map((x) => x.src));
      return true;
    }
    case 'nas-to-library': await addLibraryFolder(nasCurrent()); return true;
    case 'nas-copy-path': { const p = nasDisplayPath(d.src); try { await navigator.clipboard.writeText(p); feedback('Kopiert: ' + p, 1800); } catch (_) { feedback(p, 3000); } return true; }
    default: return false;
  }
}

function initNas() {
  document.addEventListener('input', (e) => {
    if (e.target.id === 'nas-q') { nasUi.q = e.target.value; renderNasBody(); }
    if (e.target.id && e.target.id.startsWith('nas-f-')) nasFormRead();
  });
  document.addEventListener('change', (e) => {
    if (e.target.id === 'nas-sort') { setNasOpts({ sort: e.target.value }); renderNasBody(); }
    if (e.target.id === 'nas-f-guest' || e.target.id === 'nas-f-https') { nasFormRead(); if (nasUi.form) { nasUi.form.cert = null; nasUi.form.trust = null; } renderNasBody(); }
  });
  document.addEventListener('pointerdown', (e) => {
    if (nasMenuEl && !nasMenuEl.contains(e.target) && !(e.target.closest && e.target.closest('[data-act="nas-menu"],[data-act="nas-dev-menu"]'))) nasCloseMenu();
  }, true);
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && nasMenuEl) { nasCloseMenu(); e.stopPropagation(); return; }
    if (e.target.id && e.target.id.startsWith('nas-f-')) {
      if (e.key === 'Enter') { e.preventDefault(); nasSave(); }
      if (e.key === 'Escape') { e.preventDefault(); nasUi.form = null; renderNasBody(); }
      return;
    }
    const here = typeof startView !== 'undefined' && startView === 'nas' && document.body.classList.contains('library');
    if (!here || /^(INPUT|TEXTAREA|SELECT)$/.test(e.target.tagName)) return;
    // Rücktaste: eine Ebene zurück; Strg+F: im Ordner suchen
    if (e.key === 'Backspace' && nasUi.dev) { e.preventDefault(); e.stopPropagation(); nasBack(); }
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'f') { const q = $('#nas-q'); if (q) { e.preventDefault(); e.stopPropagation(); q.focus(); q.select(); } }
  }, true);
}

/** Beim Zurückkehren zur Startseite: Fortschritt/Gesehen aktualisieren */
function refreshNasIfVisible() { if (typeof startView !== 'undefined' && startView === 'nas' && nasUi.dev && nasUi.listing) renderNasBody(); }
