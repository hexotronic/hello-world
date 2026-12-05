'use strict';
// NAS-Verwaltung: gespeicherte Geräte (UGREEN & Co.), Verbindungen (SMB/WebDAV), Ordner durchsuchen und eine lokale
// HTTP-Brücke (nur 127.0.0.1, mit Zufallsschlüssel), über die Player, FFmpeg, Umwandeln und „Video verbessern“
// NAS-Dateien wie normale Adressen lesen – mit Spulen (Range).
// Adressen im Player: nas://<id>/<Freigabe>/<Ordner>/<Datei> (SMB) bzw. nas://<id>/<Ordner>/<Datei> (WebDAV).
const http = require('http');
const crypto = require('crypto');
const path = require('path');
const { EventEmitter } = require('events');
const { SmbClient } = require('./smb');
const { WebDavClient } = require('./webdav');
const discovery = require('./discover');
const extras = require('../player-extras');

const IDLE_MS = 5 * 60 * 1000;
const HANDLE_IDLE_MS = 30 * 1000;
const SUB_EXT = extras.SUB_EXT;
const SUB_DIRS = ['subs', 'sub', 'subtitles', 'untertitel'];
const AUDIO_EXT = ['mp3', 'm4a', 'aac', 'flac', 'ogg', 'opus', 'wav', 'wma'];
const MIME = {
  mp4: 'video/mp4', m4v: 'video/mp4', mkv: 'video/x-matroska', webm: 'video/webm', mov: 'video/quicktime', avi: 'video/x-msvideo',
  ts: 'video/mp2t', m2ts: 'video/mp2t', mts: 'video/mp2t', wmv: 'video/x-ms-wmv', flv: 'video/x-flv', mpg: 'video/mpeg', mpeg: 'video/mpeg',
  '3gp': 'video/3gpp', ogv: 'video/ogg', mp3: 'audio/mpeg', m4a: 'audio/mp4', aac: 'audio/aac', flac: 'audio/flac', ogg: 'audio/ogg', opus: 'audio/ogg',
  wav: 'audio/wav', srt: 'text/plain; charset=utf-8', vtt: 'text/vtt', ass: 'text/plain', ssa: 'text/plain', jpg: 'image/jpeg', png: 'image/png'
};
// Papierkorb, Vorschaubilder & Co. der NAS-Systeme (UGOS, Synology, QNAP, Windows, macOS) nicht anzeigen
const SYSTEM_RE = /^(#recycle|@eaDir|\.@__thumb|@Recycle|@Recently-Snapshot|lost\+found|\$RECYCLE\.BIN|System Volume Information|\.Trash.*|\.ugreen.*|@appstore|@docker)$/i;
const visible = (x) => !x.hidden && !SYSTEM_RE.test(x.name);
const extOf = (n) => (String(n).match(/\.([^./\\]+)$/) || [])[1]?.toLowerCase() || '';
const isNas = (p) => /^nas:\/\//i.test(String(p || ''));

/** nas://id/a/b → {id, segs:[a,b]} */
function parseSrc(src) {
  const m = String(src || '').match(/^nas:\/\/([^/]+)\/?(.*)$/i);
  if (!m) throw new Error('Keine NAS-Adresse');
  const segs = m[2].split('/').filter(Boolean).map((s) => { try { return decodeURIComponent(s); } catch (_) { return s; } });
  if (segs.some((s) => s === '..' || s === '.')) throw new Error('Ungültiger Pfad');
  return { id: decodeURIComponent(m[1]), segs };
}
/** Pfadteile bleiben lesbar (Titel, Untertitel-Erkennung); nur Steuerzeichen, % und / werden kodiert */
const enc = (s) => String(s).replace(/[%/?#\\\x00-\x1f]/g, (c) => encodeURIComponent(c));
const makeSrc = (id, segs) => `nas://${enc(id)}/${segs.map(enc).join('/')}`;

class NasManager extends EventEmitter {
  /**
   * @param {{store:{get:()=>Array, set:(list:Array)=>void}, secrets:{get:(id:string)=>string, set:(id:string, pw:string|null)=>void}, videoExt?:string[], discoverOpts?:object}} o
   */
  constructor(o) {
    super();
    this.store = o.store;
    this.secrets = o.secrets;
    this.videoExt = o.videoExt || ['mp4', 'mkv', 'webm', 'mov', 'avi', 'm4v', 'ts', 'm2ts', 'wmv', 'mpg', 'mpeg', 'flv', '3gp', 'ogv', 'mts'];
    this.discoverOpts = o.discoverOpts || {};
    this.clients = new Map(); // id -> {client, timer}
    this.handles = new Map(); // src -> {file, refs, timer}
    this.token = crypto.randomBytes(18).toString('hex');
    this.server = null;
    this.port = 0;
  }

  // ---------------------------------------------------------------- gespeicherte Geräte
  entries() { return (this.store.get() || []).filter((e) => e && e.id); }
  entry(id) {
    const e = this.entries().find((x) => x.id === id);
    if (!e) throw new Error('NAS nicht mehr eingerichtet');
    return e;
  }

  /** gespeicherte Geräte (ohne Passwörter/Zertifikatsdaten) */
  devices() {
    return this.entries().map((e) => ({ ...e, trust: e.trust ? { fingerprint: e.trust.fingerprint } : null, hasPassword: !!this.secrets.get(e.id) }));
  }

  _save(list) { this.store.set(list); this.emit('changed'); }

  static normalize(input) {
    const e = { ...input };
    e.proto = e.proto === 'webdav' ? 'webdav' : 'smb';
    if (e.proto === 'webdav') {
      let url = String(e.url || '').trim();
      if (!url && e.host) url = `${e.https === false ? 'http' : 'https'}://${e.host}:${e.port || (e.https === false ? 5005 : 5006)}/`;
      if (!/^https?:\/\//i.test(url)) url = 'https://' + url;
      const u = new URL(url);
      e.url = u.toString();
      e.host = u.hostname;
    } else {
      let host = String(e.host || '').trim().replace(/^smb:\/\//i, '').replace(/^\\\\/, '');
      let port = Number(e.port) || 445;
      const m = host.match(/^\[?([^\]]+?)\]?(?::(\d+))?(?:[\\/].*)?$/);
      if (m) { host = m[1]; if (m[2]) port = Number(m[2]); }
      if (!host) throw new Error('Bitte die Adresse des NAS eingeben (z. B. 192.168.1.20)');
      e.host = host; e.port = port;
    }
    e.user = String(e.user || '').trim();
    e.guest = !e.user;
    e.name = String(e.name || '').trim() || e.host;
    return e;
  }

  _makeClient(e, password, trust) {
    if (e.proto === 'webdav') return new WebDavClient({ url: e.url, user: e.user, password, trust: trust || e.trust, timeout: 15000 });
    return new SmbClient({ host: e.host, port: e.port, user: e.user, password, domain: e.domain || undefined, timeout: 15000 });
  }

  /** Verbindung prüfen (ohne zu speichern); liefert Infos + erste Ebene */
  async test(input, password) {
    const e = NasManager.normalize(input);
    const c = this._makeClient(e, password, input.trust);
    try {
      if (e.proto === 'webdav') {
        const items = await c.list('');
        return { entry: e, roots: items.filter((x) => x.dir && visible(x)).map((x) => ({ name: x.name })), info: {} };
      }
      const info = await c.connect();
      let roots = [];
      try { roots = await c.shares(); } catch (err) { roots = []; e.sharesError = err.message; }
      return { entry: { ...e, serverGuid: info.serverGuid }, roots, info: { dialect: info.dialect, guest: info.guest, signed: info.signed, encrypted: info.encrypted } };
    } finally { await Promise.resolve(c.close()).catch(() => {}); }
  }

  /** Gerät speichern (vorher prüfen); Passwort getrennt im Schlüsselspeicher */
  async add(input, password, o = {}) {
    // Bearbeiten ohne neues Passwort: das gespeicherte weiterverwenden
    if ((password === null || password === undefined) && input.id) password = this.secrets.get(input.id) || '';
    const r = o.skipTest ? { entry: NasManager.normalize(input) } : await this.test(input, password);
    const list = this.entries();
    const e = { ...r.entry, id: input.id || 'n' + crypto.randomBytes(5).toString('hex'), addedAt: Date.now() };
    if (input.trust) e.trust = input.trust;
    for (const k of ['ugreen', 'model', 'web']) if (input[k] !== undefined) e[k] = input[k];
    delete e.sharesError;
    const i = list.findIndex((x) => x.id === e.id);
    if (i >= 0) list[i] = { ...list[i], ...e }; else list.push(e);
    this.secrets.set(e.id, e.guest ? null : password || '');
    this._drop(e.id);
    this._save(list);
    return { ...e, roots: r.roots || [] };
  }

  update(id, patch) {
    const list = this.entries();
    const i = list.findIndex((x) => x.id === id);
    if (i < 0) throw new Error('NAS nicht gefunden');
    list[i] = { ...list[i], ...patch, id };
    this._drop(id);
    this._save(list);
    return list[i];
  }

  remove(id) {
    this._drop(id);
    this.secrets.set(id, null);
    this._save(this.entries().filter((x) => x.id !== id));
  }

  _drop(id) {
    const c = this.clients.get(id);
    if (c) { clearTimeout(c.timer); Promise.resolve(c.client.close()).catch(() => {}); this.clients.delete(id); }
    for (const [src, h] of this.handles) if (src.startsWith(`nas://${enc(id)}/`)) { clearTimeout(h.timer); this.handles.delete(src); }
  }

  client(id) {
    let c = this.clients.get(id);
    if (!c) {
      const e = this.entry(id);
      c = { client: this._makeClient(e, this.secrets.get(id) || ''), entry: e, timer: null };
      this.clients.set(id, c);
    }
    clearTimeout(c.timer);
    c.timer = setTimeout(() => this._drop(id), IDLE_MS);
    if (c.timer.unref) c.timer.unref();
    return c;
  }

  /** Mit Neuversuch: hat das NAS eine neue IP bekommen (DHCP), über die Server-GUID wiederfinden */
  async _with(id, fn) {
    const c = this.client(id);
    try { return await fn(c.client, c.entry); } catch (e) {
      const lost = ['ETIMEDOUT', 'EHOSTUNREACH', 'ECONNREFUSED', 'ENETUNREACH', 'ENOTFOUND'].includes(e.code);
      if (!lost || c.entry.proto !== 'smb' || !c.entry.serverGuid) throw e;
      const moved = await this.relocate(id).catch(() => null);
      if (!moved) throw e;
      const c2 = this.client(id);
      return fn(c2.client, c2.entry);
    }
  }

  async relocate(id) {
    const e = this.entry(id);
    const found = await discovery.discover({ ...this.discoverOpts, smbPort: e.port !== 445 ? e.port : this.discoverOpts.smbPort });
    const hit = found.find((d) => d.serverGuid && d.serverGuid === e.serverGuid && d.address !== e.host);
    if (!hit) return null;
    this.update(id, { host: hit.address });
    return hit.address;
  }

  // ---------------------------------------------------------------- durchsuchen
  /** Oberste Ebene: SMB-Freigaben bzw. WebDAV-Wurzel */
  async roots(id) {
    return this._with(id, async (c, e) => {
      if (e.proto === 'webdav') return (await c.list('')).filter((x) => x.dir && visible(x)).map((x) => ({ name: x.name }));
      return c.shares();
    });
  }

  async _readdir(id, segs) {
    return this._with(id, (c, e) => (e.proto === 'webdav' ? c.list(segs) : c.readdir(segs[0], segs.slice(1).join('/'))));
  }

  /** Ordnerinhalt sortiert: Ordner, Videos, Musik; Untertitel nur zählen */
  async list(id, segs = []) {
    const e = this.entry(id);
    if (e.proto === 'smb' && !segs.length) {
      const shares = await this.roots(id);
      return { folders: shares.map((s) => ({ name: s.name, comment: s.comment || '', src: makeSrc(id, [s.name]) })), files: [], hidden: 0, share: true };
    }
    const all = await this._readdir(id, segs);
    const folders = []; const files = []; let hidden = 0;
    for (const x of all) {
      if (!visible(x)) { hidden++; continue; }
      const src = makeSrc(id, [...segs, x.name]);
      if (x.dir) folders.push({ name: x.name, src, mtime: x.mtime });
      else {
        const ext = extOf(x.name);
        const kind = this.videoExt.includes(ext) ? 'video' : AUDIO_EXT.includes(ext) ? 'audio' : SUB_EXT.includes(ext) ? 'sub' : null;
        if (kind) files.push({ name: x.name, src, size: x.size, mtime: x.mtime, kind });
      }
    }
    const cmp = (a, b) => a.name.localeCompare(b.name, 'de', { numeric: true, sensitivity: 'base' });
    return { folders: folders.sort(cmp), files: files.sort(cmp), hidden };
  }

  async stat(src) {
    const { id, segs } = parseSrc(src);
    return this._with(id, (c, e) => (e.proto === 'webdav' ? c.stat(segs) : c.stat(segs[0], segs.slice(1).join('/'))));
  }

  /** Videos im selben Ordner (für „Weiter mit der nächsten Folge“) */
  async siblings(src) {
    const { id, segs } = parseSrc(src);
    if (segs.length < (this.entry(id).proto === 'smb' ? 2 : 1)) return [src];
    const l = await this.list(id, segs.slice(0, -1));
    const vids = l.files.filter((f) => f.kind !== 'sub').map((f) => f.src);
    return vids.includes(src) ? vids : [src];
  }

  /** Untertitel neben dem Video (gleiche Regeln wie bei lokalen Dateien, auch Subs/-Unterordner) */
  async subtitlesFor(src) {
    const { id, segs } = parseSrc(src);
    const dirSegs = segs.slice(0, -1);
    const vname = segs[segs.length - 1] || '';
    const vbase = vname.replace(/\.[^.]+$/, '');
    const norm = (s) => String(s).toLowerCase().replace(/[\s._\-[\]()]+/g, ' ').trim();
    const want = norm(vbase);
    const out = [];
    const scan = (names, base, loose) => {
      for (const n of names) {
        if (!SUB_EXT.includes(extOf(n))) continue;
        if (!loose && !norm(n.replace(/\.[^.]+$/, '')).startsWith(want)) continue;
        const p = makeSrc(id, [...base, n]);
        out.push({ path: p, name: n, ...extras.subtitleLabel(vbase, n) });
      }
    };
    let entries = [];
    try { entries = await this._readdir(id, dirSegs); } catch (_) { return []; }
    scan(entries.filter((x) => !x.dir).map((x) => x.name), dirSegs, false);
    for (const d of entries.filter((x) => x.dir && SUB_DIRS.includes(x.name.toLowerCase()))) {
      try {
        const inner = await this._readdir(id, [...dirSegs, d.name]);
        const nested = inner.find((x) => x.dir && x.name === vbase);
        if (nested) scan((await this._readdir(id, [...dirSegs, d.name, vbase])).filter((x) => !x.dir).map((x) => x.name), [...dirSegs, d.name, vbase], true);
        else scan(inner.filter((x) => !x.dir).map((x) => x.name), [...dirSegs, d.name], false);
      } catch (_) { /* nicht lesbar */ }
    }
    const rank = (s) => (s.forced ? 10 : 0) + (s.lang === 'Deutsch' ? 0 : s.lang === 'Englisch' ? 1 : s.lang ? 2 : 3);
    return out.sort((a, b) => rank(a) - rank(b) || a.name.localeCompare(b.name, 'de', { numeric: true }));
  }

  /** Kleine Datei komplett lesen (Untertitel, Wiedergabelisten) */
  async readFile(src, max = 8 * 1024 * 1024) {
    const { id, segs } = parseSrc(src);
    return this._with(id, async (c, e) => {
      if (e.proto === 'webdav') {
        const res = await c.get(segs);
        const chunks = []; let n = 0;
        for await (const d of res) { chunks.push(d); n += d.length; if (n > max) { res.destroy(); throw new Error('Datei zu groß'); } }
        return Buffer.concat(chunks);
      }
      const f = await c.open(segs[0], segs.slice(1).join('/'));
      try {
        if (f.size > max) throw new Error('Datei zu groß');
        return await f.read(0, f.size);
      } finally { await f.close(); }
    });
  }

  /** Ordner (rekursiv) nach Videos durchsuchen – für die Mediathek */
  async scan(src, o = {}) {
    const { id, segs } = parseSrc(src);
    const maxDepth = o.maxDepth ?? 6; const max = o.max ?? 5000;
    const out = [];
    const walk = async (s, depth) => {
      if (out.length >= max) return;
      let l;
      try { l = await this.list(id, s); } catch (e) { if (!depth) throw e; return; }
      for (const f of l.files) if (f.kind === 'video' && out.length < max) out.push({ src: f.src, name: f.name, size: f.size, mtime: f.mtime, folder: makeSrc(id, s) });
      if (depth < maxDepth) for (const d of l.folders) await walk(l.share ? [d.name] : [...s, d.name], depth + 1);
    };
    await walk(segs, 0);
    return out;
  }

  // ---------------------------------------------------------------- HTTP-Brücke
  async url(src) {
    const { id, segs } = parseSrc(src);
    this.entry(id);
    await this.startBridge();
    return `http://127.0.0.1:${this.port}/nas/${this.token}/${encodeURIComponent(id)}/${segs.map(encodeURIComponent).join('/')}`;
  }

  startBridge() {
    if (this.server) return this.listening;
    this.server = http.createServer((req, res) => this._serve(req, res).catch((e) => {
      if (!res.headersSent) { res.writeHead(e.code === 'ENOENT' || e.status === 0xc0000034 ? 404 : 502, { 'Content-Type': 'text/plain; charset=utf-8' }); res.end(e.message); } else res.destroy();
    }));
    this.server.keepAliveTimeout = 30000;
    this.listening = new Promise((resolve, reject) => {
      this.server.once('error', reject);
      this.server.listen(0, '127.0.0.1', () => { this.port = this.server.address().port; resolve(this.port); });
    });
    return this.listening;
  }

  async _openFile(id, segs) {
    const key = makeSrc(id, segs);
    let h = this.handles.get(key);
    if (!h) {
      const p = this._with(id, (c) => c.open(segs[0], segs.slice(1).join('/')));
      h = { file: null, wait: p, refs: 0, timer: null };
      this.handles.set(key, h);
      try { h.file = await p; } catch (e) { this.handles.delete(key); throw e; }
    } else if (!h.file) await h.wait;
    h.refs++;
    clearTimeout(h.timer);
    return {
      file: h.file,
      release: () => {
        if (--h.refs > 0) return;
        h.timer = setTimeout(() => { if (h.refs <= 0) { this.handles.delete(key); h.file.close().catch(() => {}); } }, HANDLE_IDLE_MS);
        if (h.timer.unref) h.timer.unref();
      }
    };
  }

  async _serve(req, res) {
    const m = req.url.match(/^\/nas\/([0-9a-f]+)\/([^/?]+)\/([^?]*)/);
    if (!m || m[1].length !== this.token.length || !crypto.timingSafeEqual(Buffer.from(m[1]), Buffer.from(this.token))) { res.writeHead(403); res.end(); return; }
    if (req.method !== 'GET' && req.method !== 'HEAD') { res.writeHead(405); res.end(); return; }
    const id = decodeURIComponent(m[2]);
    const segs = m[3].split('/').filter(Boolean).map(decodeURIComponent);
    if (segs.some((s) => s === '..')) { res.writeHead(400); res.end(); return; }
    const e = this.entry(id);
    const type = MIME[extOf(segs[segs.length - 1] || '')] || 'application/octet-stream';
    if (e.proto === 'webdav') {
      const up = await this._with(id, (c) => c.get(segs, req.headers.range));
      const h = { 'Content-Type': type, 'Accept-Ranges': 'bytes', 'Cache-Control': 'no-store' };
      for (const k of ['content-length', 'content-range', 'last-modified', 'etag']) if (up.headers[k]) h[k] = up.headers[k];
      res.writeHead(up.statusCode, h);
      if (req.method === 'HEAD') { up.destroy(); res.end(); return; }
      up.pipe(res);
      res.on('close', () => up.destroy());
      return;
    }
    const { file, release } = await this._openFile(id, segs);
    try {
      const size = file.size;
      let start = 0; let end = size - 1; let partial = false;
      const r = /bytes=(\d*)-(\d*)/.exec(req.headers.range || '');
      if (r) {
        if (r[1] === '' && r[2] !== '') { start = Math.max(0, size - Number(r[2])); } else { start = Number(r[1]); if (r[2] !== '') end = Math.min(size - 1, Number(r[2])); }
        partial = true;
        if (start >= size || start > end) { res.writeHead(416, { 'Content-Range': `bytes */${size}` }); res.end(); return; }
      }
      const h = { 'Content-Type': type, 'Accept-Ranges': 'bytes', 'Content-Length': end - start + 1, 'Cache-Control': 'no-store' };
      if (partial) h['Content-Range'] = `bytes ${start}-${end}/${size}`;
      res.writeHead(partial ? 206 : 200, h);
      if (req.method === 'HEAD' || size === 0) { res.end(); return; }
      await pump(file, start, end + 1, res);
    } finally { release(); }
  }

  async close() {
    for (const id of [...this.clients.keys()]) this._drop(id);
    for (const h of this.handles.values()) { clearTimeout(h.timer); if (h.file) h.file.close().catch(() => {}); }
    this.handles.clear();
    if (this.server) { const s = this.server; this.server = null; this.listening = null; s.closeAllConnections?.(); await new Promise((r) => s.close(r)); }
  }
}

/** Datei in Stücken mit Vorauslesen (bis zu 4 Anfragen unterwegs) in die HTTP-Antwort schreiben */
async function pump(file, from, to, res) {
  const chunk = Math.min(file.client.chunk, 1024 * 1024);
  const queue = [];
  let next = from;
  let closed = false;
  res.on('close', () => { closed = true; });
  const fill = () => {
    while (queue.length < 4 && next < to) {
      const n = Math.min(chunk, to - next);
      const p = file.read(next, n);
      p.catch(() => {});
      queue.push(p);
      next += n;
    }
  };
  fill();
  while (queue.length && !closed) {
    const buf = await queue.shift();
    if (closed) break;
    if (!buf.length) break;
    fill();
    if (!res.write(buf)) await new Promise((r) => { const done = () => { res.off('drain', done); res.off('close', done); r(); }; res.on('drain', done); res.on('close', done); });
  }
  if (!closed) res.end();
}

module.exports = { NasManager, parseSrc, makeSrc, isNas, MIME, pump };
