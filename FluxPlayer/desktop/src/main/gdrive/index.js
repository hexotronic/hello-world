'use strict';
// Google Drive: Anmeldung mit eigener App-Kennung (OAuth „Desktop-App“, PKCE, Rückkehr über 127.0.0.1), Ordner
// durchsuchen, Freigabe-Links (auch ohne Anmeldung) und eine lokale HTTP-Brücke (nur 127.0.0.1, Zufallsschlüssel),
// über die Player, FFmpeg, Umwandeln & Co. Drive-Dateien wie normale Adressen lesen – mit Spulen (Range).
// Adressen im Player: gdrive://<Konto>/<Datei-ID>[~<Ressourcenschlüssel>]/<Name>; Konto „link“ = öffentlicher Link
// ohne Anmeldung. Kein fremder Server: alles geht direkt zwischen diesem PC und Google.
const http = require('http');
const crypto = require('crypto');
const { EventEmitter } = require('events');
const { Readable } = require('stream');
const extras = require('../player-extras');
const { MIME } = require('../nas');

const SCOPE = 'https://www.googleapis.com/auth/drive.readonly';
const FOLDER = 'application/vnd.google-apps.folder';
const SHORTCUT = 'application/vnd.google-apps.shortcut';
const ENDPOINTS = {
  auth: 'https://accounts.google.com/o/oauth2/v2/auth',
  token: 'https://oauth2.googleapis.com/token',
  revoke: 'https://oauth2.googleapis.com/revoke',
  api: 'https://www.googleapis.com/drive/v3',
  download: 'https://drive.usercontent.google.com/download',
  web: 'https://drive.google.com'
};
const LINK = 'link'; // Konto für öffentliche Links ohne Anmeldung
const SPECIAL = { root: 'Meine Ablage', _shared: 'Für mich freigegeben', _drives: 'Geteilte Ablagen' };
const SUB_EXT = extras.SUB_EXT;
const SUB_DIRS = ['subs', 'sub', 'subtitles', 'untertitel'];
const AUDIO_EXT = ['mp3', 'm4a', 'aac', 'flac', 'ogg', 'opus', 'wav', 'wma'];
const MIME_EXT = { 'video/mp4': 'mp4', 'video/x-matroska': 'mkv', 'video/webm': 'webm', 'video/quicktime': 'mov', 'video/x-msvideo': 'avi', 'video/mp2t': 'ts', 'video/x-ms-wmv': 'wmv', 'video/x-flv': 'flv', 'video/mpeg': 'mpg', 'video/3gpp': '3gp', 'audio/mpeg': 'mp3', 'audio/mp4': 'm4a', 'audio/flac': 'flac', 'audio/ogg': 'ogg', 'audio/wav': 'wav' };
const LOGIN_MS = 5 * 60 * 1000;
const extOf = (n) => (String(n).match(/\.([^./\\]+)$/) || [])[1]?.toLowerCase() || '';
const isGdrive = (p) => /^gdrive:\/\//i.test(String(p || ''));
/** Kennung eines Kontos: g + 10 Hex-Zeichen von sha256(E-Mail klein); ohne E-Mail zufällig */
const acctIdFor = (email) => {
  const e = String(email || '').trim().toLowerCase();
  return 'g' + (e ? crypto.createHash('sha256').update(e).digest('hex').slice(0, 10) : crypto.randomBytes(5).toString('hex'));
};
const b64url = (b) => Buffer.from(b).toString('base64').replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const ID_RE = /^[\w-]{1,200}$/;

/** gdrive://konto/ID~RK/Name → {acct, id, rk, name} */
function parseSrc(src) {
  const m = String(src || '').match(/^gdrive:\/\/([^/]+)\/([^/]+)\/?(.*)$/i);
  if (!m) throw new Error('Keine Google-Drive-Adresse');
  const dec = (x) => { try { return decodeURIComponent(x); } catch (_) { return x; } };
  const [id, rk = ''] = dec(m[2]).split('~');
  if (!ID_RE.test(id) || (rk && !ID_RE.test(rk))) throw new Error('Ungültige Drive-Adresse');
  return { acct: dec(m[1]), id, rk, name: dec(m[3].replace(/\/+$/, '')) };
}
const enc = (s) => String(s).replace(/[%/?#\\\x00-\x1f]/g, (c) => encodeURIComponent(c));
const makeSrc = (acct, id, rk, name) => `gdrive://${enc(acct)}/${id}${rk ? '~' + rk : ''}/${enc(name || '')}`;

/**
 * Freigabe-Link (oder reine ID) → {id, rk, kind: 'file'|'folder'|''}; null, wenn es kein Drive-Link ist.
 * drive.google.com/file/d/ID/view, …/drive/folders/ID, open?id=, uc?id=, drive.usercontent.google.com/download?id=
 */
function parseLink(input) {
  const s = String(input || '').trim();
  let u;
  try { u = new URL(/^[a-z]+:\/\//i.test(s) ? s : /^(drive|docs)\.google\.com\//i.test(s) ? 'https://' + s : 'x:'); } catch (_) { u = null; }
  if (!u || !/^https?:$/.test(u.protocol)) return /^[\w-]{25,}$/.test(s) ? { id: s, rk: '', kind: '' } : null;
  if (!/(^|\.)(google\.com|googleusercontent\.com)$/i.test(u.hostname)) return null;
  const rk = (u.searchParams.get('resourcekey') || '').trim();
  const ok = (id, kind) => (ID_RE.test(id || '') && (!rk || ID_RE.test(rk)) ? { id, rk, kind } : null);
  let m = u.pathname.match(/\/folders\/([\w-]+)/);
  if (m) return ok(m[1], 'folder');
  if (/\/(embedded)?folderview$/.test(u.pathname)) return ok(u.searchParams.get('id'), 'folder');
  m = u.pathname.match(/\/(?:file|document|presentation|spreadsheets)\/(?:u\/\d+\/)?d\/([\w-]+)/);
  if (m) return ok(m[1], 'file');
  if (u.searchParams.get('id')) return ok(u.searchParams.get('id'), /\/uc$|\/download$/.test(u.pathname) ? 'file' : '');
  return null;
}

const htmlDecode = (s) => String(s).replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n))).replace(/&#x([0-9a-f]+);/gi, (_, n) => String.fromCodePoint(parseInt(n, 16)))
  .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&#39;|&apos;/g, "'").replace(/&amp;/g, '&');

/** Öffentliche Ordneransicht (embeddedfolderview) lesen: [{id, rk, name, dir, thumb}] */
function parseFolderView(html) {
  const out = [];
  const dec = htmlDecode;
  const parts = String(html).split(/<div class="flip-entry"/).slice(1);
  for (const p of parts) {
    const id = (p.match(/id="entry-([\w-]+)"/) || [])[1];
    const name = (p.match(/class="flip-entry-title">([^<]*)</) || [])[1];
    if (!id || name === undefined) continue;
    const href = dec((p.match(/<a href="([^"]+)"/) || [])[1] || '');
    const dir = /\/folders\/|folderview/.test(href);
    const rk = (href.match(/[?&]resourcekey=([\w-]+)/) || [])[1] || '';
    const thumb = dec((p.match(/<img src="([^"]+)"/) || [])[1] || '');
    out.push({ id, rk, name: dec(name).trim(), dir, thumb });
  }
  return out;
}

/** Dateiname aus Content-Disposition (RFC 5987 oder einfach) */
function dispositionName(h) {
  const s = String(h || '');
  const star = s.match(/filename\*\s*=\s*(?:UTF-8|utf-8)''([^;]+)/);
  if (star) { try { return decodeURIComponent(star[1].trim()); } catch (_) { /* weiter */ } }
  const q = s.match(/filename\s*=\s*"((?:[^"\\]|\\.)*)"/) || s.match(/filename\s*=\s*([^;]+)/);
  return q ? q[1].replace(/\\(.)/g, '$1').trim() : '';
}

function gErr(msg, code, status) { const e = new Error(msg); e.code = code || ''; if (status) e.status = status; return e; }

class GDrive extends EventEmitter {
  /**
   * @param {{store:{get:()=>object, set:(o:object)=>void}, secrets:{get:(k:string)=>string, set:(k:string, v:string|null)=>void},
   *   openExternal:(url:string)=>any, videoExt?:string[], endpoints?:object, fetch?:Function}} o
   */
  constructor(o) {
    super();
    this.store = o.store;
    this.secrets = o.secrets;
    this.openExternal = o.openExternal || (() => {});
    this.videoExt = o.videoExt || ['mp4', 'mkv', 'webm', 'mov', 'avi', 'm4v', 'ts', 'm2ts', 'wmv', 'mpg', 'mpeg', 'flv', '3gp', 'ogv', 'mts'];
    this.ep = { ...ENDPOINTS, ...(o.endpoints || {}) };
    this.fetch = o.fetch || globalThis.fetch;
    this.tokens = new Map(); // Konto -> {token, exp, pending}
    this.parents = new Map(); // Datei-ID -> {acct, id, rk, name} (Ordner, in dem sie zuletzt gesehen wurde)
    this.thumbs = new Map(); // Datei-ID -> Vorschaubild-Adresse
    this.publicMeta = new Map(); // Datei-ID -> {name, size, extra}
    this.token = crypto.randomBytes(18).toString('hex');
    this.server = null;
    this.port = 0;
    this._login = null;
  }

  // ---------------------------------------------------------------- Einstellungen & Konten
  _cfg() { const c = this.store.get(); return c && typeof c === 'object' ? c : {}; }
  _save(patch) { this.store.set({ ...this._cfg(), ...patch }); this.emit('changed'); }

  /** Stand für die Oberfläche (ohne Schlüssel) */
  state() {
    const c = this._cfg();
    return {
      clientId: c.clientId || '', hasSecret: !!this.secrets.get('client'), configured: !!c.clientId,
      accounts: (c.accounts || []).map((a) => ({ id: a.id, email: a.email || '', name: a.name || '', addedAt: a.addedAt || 0, expired: !!a.expired })),
      links: (c.links || []).slice(0, 30), loggingIn: !!this._login
    };
  }

  setClient(clientId, clientSecret) {
    const id = String(clientId || '').trim();
    if (id && !/^[\w.-]+\.apps\.googleusercontent\.com$/.test(id)) throw new Error('Das sieht nicht nach einer Client-ID aus (endet auf .apps.googleusercontent.com)');
    if (clientSecret !== undefined && clientSecret !== null) this.secrets.set('client', String(clientSecret).trim() || null);
    if (id !== (this._cfg().clientId || '')) this.tokens.clear();
    this._save({ clientId: id });
    return this.state();
  }

  _account(acct) {
    const a = (this._cfg().accounts || []).find((x) => x.id === acct);
    if (!a) throw gErr('Google-Konto nicht mehr angemeldet', 'EAUTH');
    return a;
  }

  async _tokenRequest(params) {
    const c = this._cfg();
    if (!c.clientId) throw gErr('Bitte zuerst die Client-ID eintragen (Einrichtung siehe Anleitung)', 'ENOCLIENT');
    const body = new URLSearchParams({ client_id: c.clientId, ...params });
    const secret = this.secrets.get('client');
    if (secret) body.set('client_secret', secret);
    const r = await this.fetch(this.ep.token, { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, body: body.toString() });
    let j = {};
    try { j = await r.json(); } catch (_) { j = {}; }
    if (!r.ok || !j.access_token) {
      const code = j.error || 'HTTP ' + r.status;
      if (code === 'invalid_grant') throw gErr('Anmeldung abgelaufen – bitte erneut bei Google anmelden', 'EAUTH');
      if (code === 'invalid_client' || code === 'unauthorized_client') throw gErr('Google lehnt die App-Kennung ab (Client-ID/Clientschlüssel prüfen)', 'ECLIENT');
      throw gErr('Google-Anmeldung fehlgeschlagen: ' + (j.error_description || code), 'EAUTH');
    }
    return j;
  }

  /** Gültiger Zugriffsschlüssel (erneuert sich selbst über den gespeicherten Dauer-Schlüssel) */
  async accessToken(acct, force = false) {
    this._account(acct);
    const c = this.tokens.get(acct);
    if (c && c.pending) return c.pending;
    if (!force && c && c.token && c.exp > Date.now() + 60000) return c.token;
    const refresh = this.secrets.get('rt:' + acct);
    if (!refresh) { this._markExpired(acct, true); throw gErr('Bitte erneut bei Google anmelden', 'EAUTH'); }
    const pending = this._tokenRequest({ grant_type: 'refresh_token', refresh_token: refresh }).then((j) => {
      this.tokens.set(acct, { token: j.access_token, exp: Date.now() + (Number(j.expires_in) || 3600) * 1000 });
      this._markExpired(acct, false);
      return j.access_token;
    }, (e) => {
      this.tokens.delete(acct);
      if (e.code === 'EAUTH') this._markExpired(acct, true);
      throw e;
    });
    this.tokens.set(acct, { ...(c || {}), pending });
    return pending;
  }

  _markExpired(acct, on) {
    const list = this._cfg().accounts || [];
    const a = list.find((x) => x.id === acct);
    if (a && !!a.expired !== on) { a.expired = on; this._save({ accounts: list }); }
  }

  /** Im Browser bei Google anmelden; Google leitet auf http://127.0.0.1:<Port> zurück */
  async login() {
    const c = this._cfg();
    if (!c.clientId) throw gErr('Bitte zuerst die Client-ID eintragen (Einrichtung siehe Anleitung)', 'ENOCLIENT');
    if (this._login) this._login.cancel();
    const verifier = b64url(crypto.randomBytes(48));
    const challenge = b64url(crypto.createHash('sha256').update(verifier).digest());
    const state = b64url(crypto.randomBytes(18));
    const srv = http.createServer();
    await new Promise((resolve, reject) => { srv.once('error', reject); srv.listen(0, '127.0.0.1', resolve); });
    const redirect = `http://127.0.0.1:${srv.address().port}`;
    let timer = null;
    try {
      const code = await new Promise((resolve, reject) => {
        const page = (res, ok, text) => {
          res.writeHead(ok ? 200 : 400, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
          res.end(`<!doctype html><meta charset="utf-8"><title>FluxPlayer</title><body style="font:16px system-ui;background:#111;color:#eee;display:grid;place-items:center;height:90vh">` +
            `<div><h2>${ok ? '✓ ' : ''}${text}</h2><p>Dieses Fenster kann geschlossen werden.</p></div>`);
        };
        srv.on('request', (req, res) => {
          const u = new URL(req.url, redirect);
          if (u.pathname !== '/' || (!u.searchParams.get('code') && !u.searchParams.get('error'))) { res.writeHead(404); res.end(); return; }
          if (u.searchParams.get('state') !== state) { page(res, false, 'Ungültige Anmeldung'); return; }
          if (u.searchParams.get('error')) { page(res, false, 'Anmeldung abgebrochen'); reject(gErr('Anmeldung bei Google abgebrochen', 'ECANCEL')); return; }
          page(res, true, 'In FluxPlayer angemeldet');
          resolve(u.searchParams.get('code'));
        });
        timer = setTimeout(() => reject(gErr('Anmeldung abgebrochen (keine Antwort vom Browser)', 'ECANCEL')), LOGIN_MS);
        this._login = { cancel: () => reject(gErr('Anmeldung abgebrochen', 'ECANCEL')) };
        this.emit('changed');
        const q = new URLSearchParams({
          client_id: c.clientId, redirect_uri: redirect, response_type: 'code', scope: SCOPE, code_challenge: challenge,
          code_challenge_method: 'S256', state, access_type: 'offline', prompt: 'consent select_account'
        });
        Promise.resolve(this.openExternal(`${this.ep.auth}?${q}`)).catch((e) => reject(e));
      });
      const tok = await this._tokenRequest({ grant_type: 'authorization_code', code, redirect_uri: redirect, code_verifier: verifier });
      if (!tok.refresh_token) throw gErr('Google hat keinen dauerhaften Zugang geliefert – bitte erneut anmelden', 'EAUTH');
      const about = await this._json(`${this.ep.api}/about?fields=user(displayName,emailAddress)`, { Authorization: 'Bearer ' + tok.access_token });
      const user = about.user || {};
      const list = this._cfg().accounts || [];
      const email = String(user.emailAddress || '');
      let a = email ? list.find((x) => x.email === email) : null;
      // Konto-Kennung aus der E-Mail abgeleitet: gleiche Adressen auf PC und Handy (Weiterschauen-Abgleich)
      if (!a) { a = { id: acctIdFor(email), addedAt: Date.now() }; list.push(a); }
      a.email = email; a.name = String(user.displayName || ''); a.expired = false;
      this.secrets.set('rt:' + a.id, tok.refresh_token);
      this.tokens.set(a.id, { token: tok.access_token, exp: Date.now() + (Number(tok.expires_in) || 3600) * 1000 });
      this._save({ accounts: list });
      return { id: a.id, email: a.email, name: a.name };
    } finally {
      clearTimeout(timer);
      this._login = null;
      srv.closeAllConnections?.();
      srv.close();
      this.emit('changed');
    }
  }

  cancelLogin() { if (this._login) this._login.cancel(); }

  /** Abmelden: Zugang bei Google zurückziehen (wenn erreichbar) und vergessen */
  async logout(acct) {
    const rt = this.secrets.get('rt:' + acct);
    if (rt) { try { await this.fetch(this.ep.revoke, { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, body: 'token=' + encodeURIComponent(rt), signal: AbortSignal.timeout(5000) }); } catch (_) { /* offline: trotzdem vergessen */ } }
    this.secrets.set('rt:' + acct, null);
    this.tokens.delete(acct);
    this._save({ accounts: (this._cfg().accounts || []).filter((a) => a.id !== acct) });
  }

  // ---------------------------------------------------------------- Drive-API
  async _json(url, headers) {
    const r = await this.fetch(url, { headers: { Accept: 'application/json', ...headers } });
    let j = null;
    try { j = await r.json(); } catch (_) { j = null; }
    if (!r.ok) {
      const reason = j && j.error && (j.error.errors?.[0]?.reason || j.error.status) || '';
      const msg = r.status === 404 ? 'Nicht gefunden (gelöscht oder kein Zugriff)' : r.status === 403 && /rate|quota/i.test(reason) ? 'Google drosselt gerade (zu viele Anfragen) – bitte gleich noch einmal'
        : r.status === 403 ? 'Kein Zugriff auf diese Datei' : r.status === 401 ? 'Anmeldung abgelaufen' : `Google Drive: HTTP ${r.status}`;
      throw gErr(msg, r.status === 401 ? 'E401' : r.status === 404 ? 'ENOENT' : 'EHTTP', r.status);
    }
    return j || {};
  }

  _rkHeader(id, rk) { return rk ? { 'X-Goog-Drive-Resource-Keys': `${id}/${rk}` } : {}; }

  /** API-Aufruf mit Konto; bei 401 einmal neuen Schlüssel holen */
  async api(acct, p, query = {}, headers = {}) {
    const q = new URLSearchParams();
    for (const [k, v] of Object.entries(query)) if (v !== undefined && v !== '' && v !== null) q.set(k, String(v));
    const url = `${this.ep.api}${p}${q.toString() ? '?' + q : ''}`;
    const run = async (force) => this._json(url, { Authorization: 'Bearer ' + (await this.accessToken(acct, force)), ...headers });
    try { return await run(false); } catch (e) { if (e.code !== 'E401') throw e; return run(true); }
  }

  _kind(name, mime) {
    const ext = extOf(name);
    if (this.videoExt.includes(ext)) return 'video';
    if (AUDIO_EXT.includes(ext)) return 'audio';
    if (SUB_EXT.includes(ext)) return 'sub';
    if (/^video\//.test(mime || '')) return 'video';
    if (/^audio\//.test(mime || '')) return 'audio';
    return null;
  }

  /** Name mit passender Endung (Player/FFmpeg entscheiden nach der Endung) */
  _nameWithExt(name, mime) {
    const ext = extOf(name);
    if (ext && (this.videoExt.includes(ext) || AUDIO_EXT.includes(ext) || SUB_EXT.includes(ext))) return name;
    const e = MIME_EXT[String(mime || '').split(';')[0]];
    return e ? `${name}.${e}` : name;
  }

  _sortListing(folders, files) {
    const cmp = (a, b) => a.name.localeCompare(b.name, 'de', { numeric: true, sensitivity: 'base' });
    return { folders: folders.sort(cmp), files: files.sort(cmp) };
  }

  /**
   * Ordnerinhalt: Ordner, Videos, Musik, Untertitel. id: Ordner-ID oder „root“ (Meine Ablage), „_shared“
   * (Für mich freigegeben), „_drives“ (Geteilte Ablagen).
   */
  async list(acct, id = 'root', rk = '') {
    if (acct === LINK) return this._publicList(id, rk);
    const parent = { acct, id, rk };
    const folders = []; const files = []; let hidden = 0;
    if (id === '_drives') {
      let pageToken = '';
      do {
        const r = await this.api(acct, '/drives', { pageSize: 100, pageToken, fields: 'nextPageToken,drives(id,name)' });
        for (const d of r.drives || []) folders.push({ name: d.name, src: makeSrc(acct, d.id, '', d.name), drive: true });
        pageToken = r.nextPageToken || '';
      } while (pageToken && folders.length < 1000);
      return { ...this._sortListing(folders, files), hidden };
    }
    const q = id === '_shared' ? 'sharedWithMe = true and trashed = false' : `'${id}' in parents and trashed = false`;
    const fields = 'nextPageToken,files(id,name,mimeType,size,modifiedTime,resourceKey,thumbnailLink,shortcutDetails,videoMediaMetadata(durationMillis))';
    let pageToken = '';
    let n = 0;
    do {
      const r = await this.api(acct, '/files', { q, fields, pageSize: 1000, pageToken, supportsAllDrives: true, includeItemsFromAllDrives: true, spaces: 'drive' }, this._rkHeader(id, rk));
      for (let f of r.files || []) {
        n++;
        if (f.mimeType === SHORTCUT && f.shortcutDetails) {
          f = { ...f, id: f.shortcutDetails.targetId, mimeType: f.shortcutDetails.targetMimeType, resourceKey: f.shortcutDetails.targetResourceKey || '', size: undefined };
        }
        if (!f.id || !ID_RE.test(f.id)) continue;
        const frk = f.resourceKey && ID_RE.test(f.resourceKey) ? f.resourceKey : '';
        const mtime = f.modifiedTime ? Date.parse(f.modifiedTime) || 0 : 0;
        if (f.mimeType === FOLDER) { folders.push({ name: f.name, src: makeSrc(acct, f.id, frk, f.name), mtime }); continue; }
        const kind = this._kind(f.name, f.mimeType);
        if (!kind) { hidden++; continue; }
        const name = this._nameWithExt(f.name, f.mimeType);
        this.parents.set(f.id, parent);
        if (f.thumbnailLink) this.thumbs.set(f.id, { url: f.thumbnailLink, acct });
        const dur = f.videoMediaMetadata && Number(f.videoMediaMetadata.durationMillis) > 0 ? Number(f.videoMediaMetadata.durationMillis) / 1000 : 0;
        files.push({ name, src: makeSrc(acct, f.id, frk, name), size: Number(f.size) || 0, mtime, kind, thumb: !!f.thumbnailLink, duration: dur });
      }
      pageToken = r.nextPageToken || '';
    } while (pageToken && n < 20000);
    return { ...this._sortListing(folders, files), hidden };
  }

  /** Öffentlicher Ordner ohne Anmeldung (Ansicht, die Google zum Einbetten anbietet) */
  async _publicList(id, rk) {
    const u = new URL(`${this.ep.web}/embeddedfolderview`);
    u.searchParams.set('id', id);
    if (rk) u.searchParams.set('resourcekey', rk);
    const r = await this.fetch(u.toString(), { headers: { 'Accept-Language': 'de-DE,de;q=0.9,en;q=0.5' } });
    const html = await r.text();
    if (r.status === 404) throw gErr('Ordner nicht gefunden – Link prüfen', 'ENOENT', 404);
    if (!r.ok) throw gErr(`Google Drive: HTTP ${r.status}`, 'EHTTP', r.status);
    if (!/flip-entries|flip-entry/.test(html)) throw gErr('Dieser Ordner ist nicht öffentlich freigegeben („Jeder mit dem Link“) – oder bei Google anmelden', 'EPRIVATE', 403);
    const parent = { acct: LINK, id, rk };
    const folders = []; const files = []; let hidden = 0;
    for (const x of parseFolderView(html)) {
      if (x.dir) { folders.push({ name: x.name, src: makeSrc(LINK, x.id, x.rk, x.name) }); continue; }
      const kind = this._kind(x.name, '');
      if (!kind) { hidden++; continue; }
      this.parents.set(x.id, parent);
      // Vorschaubilder nur von Google selbst laden
      const thumb = /^https:\/\/[\w.-]+\.(googleusercontent|google)\.com\//.test(x.thumb) || (x.thumb && x.thumb.startsWith(this.ep.web + '/')) ? x.thumb : '';
      if (thumb) this.thumbs.set(x.id, { url: thumb, acct: LINK });
      files.push({ name: x.name, src: makeSrc(LINK, x.id, x.rk, x.name), size: 0, mtime: 0, kind, thumb: !!thumb });
    }
    return { ...this._sortListing(folders, files), hidden, public: true };
  }

  // ---------------------------------------------------------------- Freigabe-Links
  /**
   * Link öffnen: mit Anmeldung über die API (auch private Freigaben an dieses Konto), sonst öffentlich.
   * Rückgabe {kind:'file'|'folder', src, name, acct}
   */
  async openLink(input, prefer) {
    const l = parseLink(input);
    if (!l) throw gErr('Das ist kein Google-Drive-Link', 'EBADLINK');
    const accounts = (this._cfg().accounts || []).filter((a) => !a.expired && this.secrets.get('rt:' + a.id));
    const order = prefer ? [...accounts.filter((a) => a.id === prefer), ...accounts.filter((a) => a.id !== prefer)] : accounts;
    let lastErr = null;
    for (const a of order) {
      try {
        const f = await this.api(a.id, `/files/${l.id}`, { fields: 'id,name,mimeType,resourceKey,shortcutDetails', supportsAllDrives: true }, this._rkHeader(l.id, l.rk));
        let { id, mimeType } = f; let rk = f.resourceKey || l.rk;
        if (mimeType === SHORTCUT && f.shortcutDetails) { id = f.shortcutDetails.targetId; mimeType = f.shortcutDetails.targetMimeType; rk = f.shortcutDetails.targetResourceKey || ''; }
        const kind = mimeType === FOLDER ? 'folder' : 'file';
        const name = kind === 'file' ? this._nameWithExt(f.name, mimeType) : f.name;
        if (kind === 'file' && !this._kind(name, mimeType)) throw gErr('Das ist kein Video', 'ENOTVIDEO');
        return this._remember({ kind, src: makeSrc(a.id, id, rk && ID_RE.test(rk) ? rk : '', name), name, acct: a.id });
      } catch (e) { if (e.code === 'ENOTVIDEO') throw e; lastErr = e; }
    }
    // ohne Anmeldung (oder das Konto darf nicht): öffentlich versuchen – erst als Datei, dann als Ordner
    if (l.kind !== 'folder') {
      try {
        const meta = await this._publicMeta(l.id, l.rk);
        const name = this._nameWithExt(meta.name, meta.type);
        if (!this._kind(name, meta.type)) throw gErr('Das ist kein Video', 'ENOTVIDEO');
        return this._remember({ kind: 'file', src: makeSrc(LINK, l.id, l.rk, name), name, acct: LINK });
      } catch (e) { if (l.kind === 'file' || e.code === 'ENOTVIDEO') throw e; lastErr = e; }
    }
    try {
      const listing = await this._publicList(l.id, l.rk);
      const name = await this._publicFolderName(l.id, l.rk).catch(() => '') || 'Freigegebener Ordner';
      return this._remember({ kind: 'folder', src: makeSrc(LINK, l.id, l.rk, name), name, acct: LINK, listing });
    } catch (e) { throw l.kind === 'folder' || !lastErr ? e : lastErr; }
  }

  async _publicFolderName(id, rk) {
    const u = new URL(`${this.ep.web}/embeddedfolderview`);
    u.searchParams.set('id', id);
    if (rk) u.searchParams.set('resourcekey', rk);
    const html = await (await this.fetch(u.toString())).text();
    const t = (html.match(/<title>([^<]*)<\/title>/) || [])[1] || '';
    return htmlDecode(t).replace(/\s*[-–]\s*Google Drive\s*$/i, '').trim();
  }

  _remember(r) {
    const links = (this._cfg().links || []).filter((x) => x.src !== r.src);
    links.unshift({ src: r.src, name: r.name, kind: r.kind, acct: r.acct, at: Date.now() });
    this._save({ links: links.slice(0, 30) });
    return r;
  }

  forgetLink(src) { this._save({ links: (this._cfg().links || []).filter((x) => x.src !== src) }); }

  // ---------------------------------------------------------------- Dateizugriff
  _publicUrl(id, rk, extra) {
    const u = new URL(this.ep.download);
    u.searchParams.set('id', id);
    u.searchParams.set('export', 'download');
    u.searchParams.set('confirm', 't');
    if (rk) u.searchParams.set('resourcekey', rk);
    for (const [k, v] of Object.entries(extra || {})) u.searchParams.set(k, v);
    return u.toString();
  }

  /** Bestätigungsseite („Virenprüfung nicht möglich“) → deren Formularfelder */
  static confirmFields(html) {
    const form = String(html).match(/<form[^>]*id="download-form"[\s\S]*?<\/form>/);
    if (!form) return null;
    const out = {};
    for (const m of form[0].matchAll(/<input[^>]*type="hidden"[^>]*name="([^"]+)"[^>]*value="([^"]*)"/g)) out[m[1]] = m[2];
    return Object.keys(out).length ? out : null;
  }

  /**
   * Antwort für die Datei holen (mit Range). Öffentlich: Bestätigungsseite einmal überspringen.
   * Rückgabe: fetch-Response mit Body (Video) oder Fehler.
   */
  async _media(acct, id, rk, range, signal) {
    const headers = range ? { Range: range } : {};
    if (acct !== LINK) {
      const url = `${this.ep.api}/files/${id}?alt=media&supportsAllDrives=true&acknowledgeAbuse=false`;
      const go = async (force) => this.fetch(url, { headers: { ...headers, ...this._rkHeader(id, rk), Authorization: 'Bearer ' + (await this.accessToken(acct, force)) }, signal });
      let r = await go(false);
      if (r.status === 401) { r.body?.cancel().catch(() => {}); r = await go(true); }
      if (!r.ok) {
        const t = await r.text().catch(() => '');
        throw gErr(r.status === 404 ? 'Datei nicht gefunden' : r.status === 403 && /downloadQuotaExceeded|quota/i.test(t) ? 'Download-Kontingent dieser Datei bei Google erschöpft – später erneut versuchen'
          : r.status === 403 ? 'Kein Zugriff auf diese Datei' : r.status === 416 ? 'Bereich nicht verfügbar' : `Google Drive: HTTP ${r.status}`, r.status === 404 ? 'ENOENT' : 'EHTTP', r.status);
      }
      return r;
    }
    const known = this.publicMeta.get(id);
    let r = await this.fetch(this._publicUrl(id, rk, known && known.extra), { headers, signal });
    if (r.ok && /text\/html/i.test(r.headers.get('content-type') || '')) {
      const html = await r.text();
      const extra = GDrive.confirmFields(html);
      if (extra) {
        delete extra.id; delete extra.resourcekey;
        this.publicMeta.set(id, { ...(known || {}), extra });
        r = await this.fetch(this._publicUrl(id, rk, extra), { headers, signal });
      }
      if (/text\/html/i.test(r.headers.get('content-type') || '')) {
        if (!r.bodyUsed) r.body?.cancel().catch(() => {});
        throw gErr(/quota|Kontingent|too many users/i.test(html) ? 'Download-Kontingent dieser Datei bei Google erschöpft – später erneut versuchen'
          : 'Datei ist nicht öffentlich freigegeben („Jeder mit dem Link“) – oder bei Google anmelden', 'EPRIVATE', 403);
      }
    }
    if (!r.ok) {
      r.body?.cancel().catch(() => {});
      throw gErr(r.status === 404 ? 'Datei nicht gefunden – Link prüfen' : r.status === 403 || r.status === 401 ? 'Datei ist nicht öffentlich freigegeben' : r.status === 416 ? 'Bereich nicht verfügbar' : `Google Drive: HTTP ${r.status}`,
        r.status === 404 ? 'ENOENT' : 'EHTTP', r.status);
    }
    return r;
  }

  /** Name/Größe einer öffentlichen Datei (erstes Byte anfragen) */
  async _publicMeta(id, rk) {
    const r = await this._media(LINK, id, rk, 'bytes=0-0');
    r.body?.cancel().catch(() => {});
    const total = Number((r.headers.get('content-range') || '').split('/')[1]) || Number(r.headers.get('content-length')) || 0;
    const meta = { ...(this.publicMeta.get(id) || {}), name: dispositionName(r.headers.get('content-disposition')) || id, size: total, type: (r.headers.get('content-type') || '').split(';')[0] };
    this.publicMeta.set(id, meta);
    return meta;
  }

  async stat(src) {
    const { acct, id, rk } = parseSrc(src);
    if (acct === LINK) { const m = await this._publicMeta(id, rk); return { size: m.size, mtime: 0, dir: false }; }
    const f = await this.api(acct, `/files/${id}`, { fields: 'size,modifiedTime,mimeType', supportsAllDrives: true }, this._rkHeader(id, rk));
    return { size: Number(f.size) || 0, mtime: f.modifiedTime ? Date.parse(f.modifiedTime) || 0 : 0, dir: f.mimeType === FOLDER };
  }

  /** Ordner, in dem die Datei liegt (zuletzt gesehen oder über die API) */
  async _parentOf(src) {
    const { acct, id } = parseSrc(src);
    const known = this.parents.get(id);
    if (known) return known;
    if (acct === LINK) return null;
    const f = await this.api(acct, `/files/${id}`, { fields: 'parents', supportsAllDrives: true }).catch(() => null);
    const p = f && f.parents && f.parents[0];
    return p ? { acct, id: p, rk: '' } : null;
  }

  /** Videos im selben Ordner (für „Weiter mit der nächsten Folge“) */
  async siblings(src) {
    const p = await this._parentOf(src).catch(() => null);
    if (!p) return [src];
    const l = await this.list(p.acct, p.id, p.rk).catch(() => null);
    if (!l) return [src];
    const vids = l.files.filter((f) => f.kind !== 'sub').map((f) => f.src);
    const { id } = parseSrc(src);
    const i = vids.findIndex((s) => parseSrc(s).id === id);
    if (i < 0) return [src];
    vids[i] = src;
    return vids;
  }

  /** Untertitel neben dem Video (gleiche Regeln wie lokal, auch Subs/-Unterordner) */
  async subtitlesFor(src) {
    const p = await this._parentOf(src).catch(() => null);
    if (!p) return [];
    const { name } = parseSrc(src);
    const vbase = name.replace(/\.[^.]+$/, '');
    const norm = (s) => String(s).toLowerCase().replace(/[\s._\-[\]()]+/g, ' ').trim();
    const want = norm(vbase);
    const out = [];
    const scan = (files, loose) => {
      for (const f of files) {
        if (f.kind !== 'sub') continue;
        if (!loose && !norm(f.name.replace(/\.[^.]+$/, '')).startsWith(want)) continue;
        out.push({ path: f.src, name: f.name, ...extras.subtitleLabel(vbase, f.name) });
      }
    };
    let l;
    try { l = await this.list(p.acct, p.id, p.rk); } catch (_) { return []; }
    scan(l.files, false);
    for (const d of l.folders.filter((x) => SUB_DIRS.includes(x.name.toLowerCase())).slice(0, 2)) {
      try {
        const ds = parseSrc(d.src);
        const inner = await this.list(p.acct, ds.id, ds.rk);
        const nested = inner.folders.find((x) => x.name === vbase);
        if (nested) { const ns = parseSrc(nested.src); scan((await this.list(p.acct, ns.id, ns.rk)).files, true); } else scan(inner.files, false);
      } catch (_) { /* nicht lesbar */ }
    }
    const rank = (s) => (s.forced ? 10 : 0) + (s.lang === 'Deutsch' ? 0 : s.lang === 'Englisch' ? 1 : s.lang ? 2 : 3);
    return out.sort((a, b) => rank(a) - rank(b) || a.name.localeCompare(b.name, 'de', { numeric: true }));
  }

  /** Kleine Datei komplett lesen (Untertitel) */
  async readFile(src, max = 8 * 1024 * 1024) {
    const { acct, id, rk } = parseSrc(src);
    const r = await this._media(acct, id, rk, '');
    if (Number(r.headers.get('content-length')) > max) { r.body?.cancel().catch(() => {}); throw new Error('Datei zu groß'); }
    const chunks = []; let n = 0;
    for await (const d of Readable.fromWeb(r.body)) { chunks.push(d); n += d.length; if (n > max) throw new Error('Datei zu groß'); }
    return Buffer.concat(chunks);
  }

  /** Ordner (rekursiv) nach Videos durchsuchen – für die Mediathek */
  async scan(src, o = {}) {
    const root = parseSrc(src);
    const maxDepth = o.maxDepth ?? 6; const max = o.max ?? 5000;
    const out = [];
    const seen = new Set();
    const walk = async (f, depth) => {
      if (out.length >= max || seen.has(f.id)) return;
      seen.add(f.id);
      let l;
      try { l = await this.list(root.acct, f.id, f.rk); } catch (e) { if (!depth) throw e; return; }
      const folder = makeSrc(root.acct, f.id, f.rk, f.name);
      for (const x of l.files) if (x.kind === 'video' && out.length < max) out.push({ src: x.src, name: x.name, size: x.size, mtime: x.mtime, folder, duration: x.duration || 0 });
      if (depth < maxDepth) for (const d of l.folders) await walk(parseSrc(d.src), depth + 1);
    };
    await walk(root, 0);
    return out;
  }

  /** Vorschaubild (von Google berechnet) als data:-Adresse */
  async thumb(src) {
    const { id } = parseSrc(src);
    const t = this.thumbs.get(id);
    if (!t) return null;
    const url = t.url.replace(/=s\d+$/, '=s400');
    const headers = t.acct !== LINK && /googleapis|googleusercontent/.test(url) ? { Authorization: 'Bearer ' + (await this.accessToken(t.acct)) } : {};
    let r = await this.fetch(url, { headers });
    if (r.status === 401 || r.status === 403) r = await this.fetch(url); // manche Vorschaubilder wollen keinen Schlüssel
    if (!r.ok) return null;
    const type = (r.headers.get('content-type') || 'image/jpeg').split(';')[0];
    if (!/^image\//.test(type)) return null;
    const buf = Buffer.from(await r.arrayBuffer());
    if (buf.length > 2 * 1024 * 1024) return null;
    return `data:${type};base64,${buf.toString('base64')}`;
  }

  // ---------------------------------------------------------------- HTTP-Brücke
  async url(src) {
    const { acct, id, rk, name } = parseSrc(src);
    if (acct !== LINK) this._account(acct);
    await this.startBridge();
    return `http://127.0.0.1:${this.port}/gd/${this.token}/${encodeURIComponent(acct)}/${id}${rk ? '~' + rk : ''}/${encodeURIComponent(name || 'video')}`;
  }

  startBridge() {
    if (this.server) return this.listening;
    this.server = http.createServer((req, res) => this._serve(req, res).catch((e) => {
      if (!res.headersSent) {
        res.writeHead(e.status === 404 ? 404 : e.status === 416 ? 416 : e.status === 403 || e.code === 'EPRIVATE' ? 403 : e.code === 'EAUTH' ? 401 : 502, { 'Content-Type': 'text/plain; charset=utf-8' });
        res.end(e.message);
      } else res.destroy();
    }));
    this.server.keepAliveTimeout = 30000;
    this.listening = new Promise((resolve, reject) => {
      this.server.once('error', reject);
      this.server.listen(0, '127.0.0.1', () => { this.port = this.server.address().port; resolve(this.port); });
    });
    return this.listening;
  }

  async _serve(req, res) {
    const m = req.url.match(/^\/gd\/([0-9a-f]+)\/([^/?]+)\/([\w~-]+)\/([^?]*)/);
    if (!m || m[1].length !== this.token.length || !crypto.timingSafeEqual(Buffer.from(m[1]), Buffer.from(this.token))) { res.writeHead(403); res.end(); return; }
    if (req.method !== 'GET' && req.method !== 'HEAD') { res.writeHead(405); res.end(); return; }
    const acct = decodeURIComponent(m[2]);
    const [id, rk = ''] = m[3].split('~');
    if (!ID_RE.test(id) || (rk && !ID_RE.test(rk))) { res.writeHead(400); res.end(); return; }
    let name = '';
    try { name = decodeURIComponent(m[4]); } catch (_) { name = m[4]; }
    const ac = new AbortController();
    res.on('close', () => ac.abort());
    const range = /^bytes=\d*-\d*$/.test(String(req.headers.range || '')) ? req.headers.range : '';
    const up = await this._media(acct, id, rk, range, ac.signal);
    const upType = (up.headers.get('content-type') || '').split(';')[0];
    const h = { 'Content-Type': MIME[extOf(name)] || (/^(video|audio)\//.test(upType) ? upType : 'application/octet-stream'), 'Accept-Ranges': 'bytes', 'Cache-Control': 'no-store' };
    for (const k of ['content-length', 'content-range', 'last-modified', 'etag']) if (up.headers.get(k)) h[k] = up.headers.get(k);
    res.writeHead(up.status, h);
    if (req.method === 'HEAD' || !up.body) { up.body?.cancel().catch(() => {}); res.end(); return; }
    const body = Readable.fromWeb(up.body);
    body.on('error', () => res.destroy());
    body.pipe(res);
  }

  async close() {
    this.cancelLogin();
    if (this.server) { const s = this.server; this.server = null; this.listening = null; s.closeAllConnections?.(); await new Promise((r) => s.close(r)); }
  }
}

module.exports = { GDrive, acctIdFor, parseSrc, makeSrc, parseLink, parseFolderView, dispositionName, isGdrive, LINK, SPECIAL, SCOPE, ENDPOINTS };
