'use strict';
const http = require('http');
const fs = require('fs');
const crypto = require('crypto');
const { EventEmitter } = require('events');
const { PROTOCOL, HTTP_PORT, HTTP_PORT_MAX, mimeFor } = require('./protocol');
const { MirrorHub } = require('./mirror-hub');
const RP = require('../../renderer/player/remote-protocol');

const MAX_BODY = 64 * 1024;
const MAX_FAILS = 5;
const LOCK_MS = 30000;

/**
 * FluxLink-HTTP-Server.
 * options: store (PairingStore), info() -> {name, platform, version}, library {list(), resolve(id)},
 * onCast(payload, client), onControl(payload, client), getStatus(), continueList(client) -> [{key, title, position, duration,
 * updated, media?, url?}] (ms), port (0 = beliebig), host.
 */
class FluxServer extends EventEmitter {
  constructor(options) {
    super();
    this.o = options;
    this.shares = new Map(); // Schlüssel -> {path, title, size}
    this.mirrors = new Map(); // Schlüssel -> MirrorHub (Live-Spiegelung)
    this.fails = new Map(); // IP -> {n, until}
    this.server = null;
    this.port = 0;
  }

  async start() {
    const first = this.o.port === undefined ? HTTP_PORT : this.o.port;
    const last = first === 0 ? 0 : (this.o.portMax || HTTP_PORT_MAX);
    for (let p = first; p <= last; p++) {
      try {
        await this._listen(p);
        return this.port;
      } catch (e) {
        if (e.code !== 'EADDRINUSE' || p === last) throw e;
      }
    }
    return this.port;
  }

  _listen(port) {
    return new Promise((resolve, reject) => {
      const srv = http.createServer((req, res) => this._handle(req, res).catch((e) => {
        if (!res.headersSent) this._json(res, 500, { error: String(e && e.message || e) });
        else res.destroy();
      }));
      srv.keepAliveTimeout = 5000;
      srv.once('error', reject);
      srv.listen(port, this.o.host || '0.0.0.0', () => {
        srv.removeListener('error', reject);
        this.server = srv;
        this.port = srv.address().port;
        resolve();
      });
    });
  }

  stop() {
    if (this.server) {
      this.server.close();
      if (this.server.closeAllConnections) this.server.closeAllConnections();
    }
    this.server = null;
  }

  /** Gibt eine einzelne Datei unter /cast/<key> frei (für „An Gerät senden“ und lokale Wiedergabe). */
  shareFile(filePath, title) {
    for (const [k, v] of this.shares) if (v.path === filePath) return k;
    const key = crypto.randomBytes(16).toString('hex');
    this.shares.set(key, { path: filePath, title: title || require('path').basename(filePath) });
    if (this.shares.size > 200) this.shares.delete(this.shares.keys().next().value);
    return key;
  }

  shareUrl(key, host) {
    return `http://${host}:${this.port}/cast/${key}`;
  }

  /** Neue Live-Spiegelung: Empfänger öffnen /mirror/<key>. */
  createMirror() {
    const key = crypto.randomBytes(16).toString('hex');
    const hub = new MirrorHub();
    this.mirrors.set(key, hub);
    return { key, hub };
  }

  endMirror(key) {
    const hub = this.mirrors.get(key);
    if (hub) hub.end();
    this.mirrors.delete(key);
  }

  mirrorUrl(key, host) {
    return `http://${host}:${this.port}/mirror/${key}`;
  }

  // ------------------------------------------------------------------ Anfragen

  async _handle(req, res) {
    res.setHeader('Access-Control-Allow-Origin', '*');
    res.setHeader('Access-Control-Expose-Headers', 'Content-Length, Content-Range, Accept-Ranges');
    if (req.method === 'OPTIONS') {
      res.writeHead(204, {
        'Access-Control-Allow-Methods': 'GET, HEAD, POST, OPTIONS',
        'Access-Control-Allow-Headers': 'Authorization, Content-Type, Range',
        'Access-Control-Max-Age': '600'
      });
      return res.end();
    }
    const url = new URL(req.url, 'http://x');
    const p = url.pathname;
    const ip = (req.socket.remoteAddress || '').replace(/^::ffff:/, '');

    if (p === '/api/info' && req.method === 'GET') {
      const i = this.o.info();
      return this._json(res, 200, {
        flux: PROTOCOL, id: this.o.store.deviceId, name: i.name, platform: i.platform, version: i.version,
        features: ['library', 'cast', 'control', 'mirror', 'screen', 'remote', 'continue', 'party']
      });
    }
    if (p === '/api/pair' && req.method === 'POST') {
      const lock = this.fails.get(ip);
      if (lock && lock.until > Date.now()) return this._json(res, 429, { error: 'Zu viele Fehlversuche – bitte kurz warten.' });
      const body = await this._body(req);
      if (!this.o.store.checkCode(body.code)) {
        const f = this.fails.get(ip) || { n: 0, until: 0 };
        f.n++;
        if (f.n >= MAX_FAILS) { f.until = Date.now() + LOCK_MS; f.n = 0; }
        this.fails.set(ip, f);
        return this._json(res, 403, { error: 'Falscher Code.' });
      }
      this.fails.delete(ip);
      const token = this.o.store.addClient(body.id, body.name, body.platform);
      // gegenseitig koppeln: der Anfragende schickt ein Token für sich selbst mit
      const back = body.back;
      if (back && typeof back.token === 'string' && /^[0-9a-f]{16,128}$/i.test(back.token) && Number(back.port) > 0 && Number(back.port) < 65536 && body.id) {
        this.o.store.setPeer(String(body.id), { name: String(body.name || 'Gerät').slice(0, 80), platform: String(body.platform || ''), token: back.token, host: ip, port: Number(back.port) });
      }
      this.emit('paired', { id: body.id, name: body.name, platform: body.platform, ip, mutual: !!back });
      const i = this.o.info();
      return this._json(res, 200, { token, id: this.o.store.deviceId, name: i.name, platform: i.platform });
    }
    const inp = /^\/remote\/([0-9a-f]{32})\/input$/.exec(p);
    if (inp && req.method === 'POST') {
      // Eingaben (Maus/Tastatur/Touch) für eine geteilte Bildschirm-Sitzung: NDJSON, beliebig lang (chunked)
      const hub = this.mirrors.get(inp[1]);
      if (!hub || typeof hub.onInput !== 'function') return this._json(res, 404, { error: 'Keine Fernsteuerung aktiv.' });
      if (req.socket) req.socket.setNoDelay(true);
      const lines = new RP.LineSplitter();
      let n = 0;
      req.on('data', (c) => {
        let list;
        try { list = lines.push(c); } catch (_) { req.destroy(); return; }
        for (const line of list) for (const ev of RP.eventsFromLine(line)) { n++; try { hub.onInput(ev); } catch (_) { /* Einspeisen fehlgeschlagen */ } }
      });
      req.on('end', () => { if (!res.headersSent) this._json(res, 200, { ok: true, events: n }); });
      req.on('error', () => {});
      return;
    }
    if (p.startsWith('/mirror/') && p.endsWith('/key') && req.method === 'POST') {
      // Empfänger hat Bilder verworfen und braucht ein neues Schlüsselbild (Schlüssel = Berechtigung)
      const hub = this.mirrors.get(p.slice(8, -4));
      if (!hub) return this._json(res, 404, { error: 'Spiegelung beendet.' });
      hub.requestKey();
      return this._json(res, 200, { ok: true });
    }
    if (p.startsWith('/mirror/') && req.method === 'GET') {
      const hub = this.mirrors.get(p.slice(8));
      if (!hub) return this._json(res, 404, { error: 'Spiegelung beendet.' });
      return hub.attach(req, res);
    }
    if (p.startsWith('/party/')) {
      // „Gemeinsam schauen“: der Schlüssel der Runde ist die Berechtigung (Freunde ohne Kopplung sehen nur dieses Video)
      const party = this.o.party ? this.o.party() : null;
      if (party && await party.handle(req, res, url, ip, this, this._token(req, url))) return;
      return this._json(res, 404, { error: 'Diese Runde gibt es nicht (mehr).' });
    }
    if (p.startsWith('/cast/') && (req.method === 'GET' || req.method === 'HEAD')) {
      const share = this.shares.get(p.slice(6));
      if (!share) return this._json(res, 404, { error: 'Freigabe nicht gefunden.' });
      return this._sendFile(req, res, share.path);
    }

    // ab hier nur mit Token
    const client = this.o.store.clientForToken(this._token(req, url));
    if (!client) return this._json(res, 401, { error: 'Nicht gekoppelt.' });

    if (p === '/api/library' && req.method === 'GET') {
      const items = this.o.library ? await this.o.library.list() : [];
      return this._json(res, 200, { items });
    }
    if (p.startsWith('/media/') && (req.method === 'GET' || req.method === 'HEAD')) {
      const item = this.o.library ? await this.o.library.resolve(decodeURIComponent(p.slice(7))) : null;
      if (!item) return this._json(res, 404, { error: 'Datei nicht gefunden.' });
      return this._sendFile(req, res, item.path);
    }
    if (p === '/api/cast' && req.method === 'POST') {
      const body = await this._body(req);
      if (!body.url || !/^(https?|rtsps?|rtmps?):\/\//i.test(body.url)) return this._json(res, 400, { error: 'Ungültige Adresse.' });
      const ok = this.o.onCast ? await this.o.onCast({ url: String(body.url), title: String(body.title || ''), position: Number(body.position) || 0 }, client) : false;
      return this._json(res, ok === false ? 503 : 200, { ok: ok !== false });
    }
    if (p === '/api/probe' && req.method === 'POST') {
      // Erreichbarkeit prüfen: Dieses Gerät ruft /api/info der Gegenstelle ab (z. B. blockiert die Windows-Firewall?)
      const body = await this._body(req);
      if (!/^http:\/\/[^/\s]+\/api\/info$/.test(String(body.url || ''))) return this._json(res, 400, { error: 'Ungültige Adresse.' });
      return this._json(res, 200, await probeUrl(body.url));
    }
    if (p === '/api/mirror' && req.method === 'POST') {
      const body = await this._body(req);
      if (!body.url || !/^https?:\/\//i.test(body.url)) return this._json(res, 400, { error: 'Ungültige Adresse.' });
      if (body.input !== undefined && !/^http:\/\/[^/\s]+\/remote\/[0-9a-f]{32}\/input$/.test(String(body.input))) return this._json(res, 400, { error: 'Ungültige Adresse.' });
      const payload = { url: String(body.url), title: String(body.title || '') };
      if (body.input) payload.input = String(body.input); // geteilter Bildschirm mit erlaubter Steuerung
      if (body.kind === 'screen') payload.kind = 'screen';
      if (body.platform) payload.platform = String(body.platform).slice(0, 20);
      const ok = this.o.onMirror ? await this.o.onMirror(payload, client) : false;
      return this._json(res, ok === false ? 503 : 200, { ok: ok !== false });
    }
    if (p === '/api/remote' && req.method === 'POST') {
      // Gegenstelle möchte diesen Bildschirm sehen und steuern: hier fragt das Gerät seinen Nutzer (bis 60 s)
      if (!this.o.onRemote) return this._json(res, 501, { error: 'Fernsteuerung wird von diesem Gerät nicht unterstützt.' });
      let r;
      try { r = await this.o.onRemote(client, ip); } catch (e) { return this._json(res, e.status || 500, { error: e.message || String(e) }); }
      const host = (req.socket.localAddress || '127.0.0.1').replace(/^::ffff:/, '');
      const base = `http://${host.includes(':') ? '[' + host + ']' : host}:${this.port}`;
      return this._json(res, 200, {
        url: `${base}/mirror/${r.key}`, input: r.control === false ? null : `${base}/remote/${r.key}/input`,
        platform: this.o.info().platform, title: r.title || '', control: r.control !== false, note: r.note || ''
      });
    }
    if (p === '/api/control' && req.method === 'POST') {
      const body = await this._body(req);
      const allowed = ['play', 'pause', 'toggle', 'seek', 'stop', 'volume'];
      if (!allowed.includes(body.action)) return this._json(res, 400, { error: 'Unbekannte Aktion.' });
      if (this.o.onControl) await this.o.onControl({ action: body.action, position: Number(body.position) || 0, value: Number(body.value) }, client);
      return this._json(res, 200, { ok: true });
    }
    if (p === '/api/continue' && req.method === 'GET') {
      // „Weiterschauen“: angefangene Videos mit Position, damit das andere Gerät dort weitermachen kann
      const items = this.o.continueList ? await this.o.continueList(client) : [];
      return this._json(res, 200, { items: Array.isArray(items) ? items.slice(0, 20) : [] });
    }
    if (p === '/api/party' && req.method === 'GET') {
      // eigene Geräte sehen eine laufende Runde und treten ohne Einladung bei
      const party = this.o.party ? this.o.party() : null;
      if (!party || !party.active) return this._json(res, 200, { active: false });
      return this._json(res, 200, { active: true, key: party.key, title: party.media.title, members: party.members.size + 1 });
    }
    if (p === '/api/status' && req.method === 'GET') {
      const st = this.o.getStatus ? await this.o.getStatus() : { state: 'idle' };
      return this._json(res, 200, st);
    }
    return this._json(res, 404, { error: 'Unbekannter Pfad.' });
  }

  _token(req, url) {
    const h = req.headers.authorization || '';
    if (h.startsWith('Bearer ')) return h.slice(7).trim();
    return url.searchParams.get('t') || '';
  }

  _body(req) {
    return new Promise((resolve, reject) => {
      let size = 0;
      const chunks = [];
      req.on('data', (c) => {
        size += c.length;
        if (size > MAX_BODY) { reject(new Error('Anfrage zu groß')); req.destroy(); return; }
        chunks.push(c);
      });
      req.on('end', () => {
        try { resolve(chunks.length ? JSON.parse(Buffer.concat(chunks).toString('utf8')) : {}); } catch (_) { resolve({}); }
      });
      req.on('error', reject);
    });
  }

  _json(res, code, obj) {
    const s = JSON.stringify(obj);
    res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(s), 'Cache-Control': 'no-store' });
    res.end(s);
  }

  async _sendFile(req, res, filePath) {
    // NAS-Datei (nas://…): über die lokale NAS-Brücke durchreichen (mit Range) – so kann auch ein Handy NAS-Videos vom PC bekommen
    if (/^(nas|gdrive):\/\//i.test(filePath)) {
      if (!this.o.remote) return this._json(res, 404, { error: 'Datei nicht gefunden.' });
      let url;
      try { url = await this.o.remote(filePath); } catch (e) { return this._json(res, 502, { error: e.message }); }
      const up = http.request(url, { method: req.method === 'HEAD' ? 'HEAD' : 'GET', headers: req.headers.range ? { Range: req.headers.range } : {} }, (r) => {
        const h = { 'Content-Type': r.headers['content-type'] || mimeFor(filePath), 'Accept-Ranges': 'bytes', 'Cache-Control': 'no-store' };
        for (const k of ['content-length', 'content-range']) if (r.headers[k]) h[k] = r.headers[k];
        res.writeHead(r.statusCode, h);
        r.pipe(res);
      });
      up.on('error', () => res.destroy());
      res.on('close', () => up.destroy());
      up.end();
      return;
    }
    let st;
    try { st = await fs.promises.stat(filePath); } catch (_) { return this._json(res, 404, { error: 'Datei nicht gefunden.' }); }
    if (!st.isFile()) return this._json(res, 404, { error: 'Keine Datei.' });
    const size = st.size;
    const headers = { 'Content-Type': mimeFor(filePath), 'Accept-Ranges': 'bytes', 'Cache-Control': 'no-store' };
    let start = 0;
    let end = size - 1;
    let code = 200;
    const range = req.headers.range;
    if (range) {
      const m = /^bytes=(\d*)-(\d*)$/.exec(range.trim());
      if (!m || (m[1] === '' && m[2] === '')) {
        res.writeHead(416, { 'Content-Range': `bytes */${size}` });
        return res.end();
      }
      if (m[1] === '') { start = Math.max(0, size - Number(m[2])); } else {
        start = Number(m[1]);
        if (m[2] !== '') end = Math.min(size - 1, Number(m[2]));
      }
      if (start >= size || start > end) {
        res.writeHead(416, { 'Content-Range': `bytes */${size}` });
        return res.end();
      }
      code = 206;
      headers['Content-Range'] = `bytes ${start}-${end}/${size}`;
    }
    headers['Content-Length'] = size === 0 ? 0 : end - start + 1;
    res.writeHead(code, headers);
    if (req.method === 'HEAD' || size === 0) return res.end();
    const stream = fs.createReadStream(filePath, { start, end });
    stream.on('error', () => res.destroy());
    res.on('close', () => stream.destroy());
    stream.pipe(res);
  }
}

/** Ruft eine FluxLink-Info-Adresse ab (max. 3 s). */
function probeUrl(url) {
  return new Promise((resolve) => {
    const req = http.get(url, { timeout: 3000 }, (r) => {
      const chunks = [];
      r.on('data', (c) => chunks.push(c));
      r.on('end', () => {
        try { resolve({ ok: r.statusCode === 200 && JSON.parse(Buffer.concat(chunks).toString('utf8')).flux === PROTOCOL }); } catch (_) { resolve({ ok: false, error: 'Keine FluxLink-Antwort' }); }
      });
    });
    req.on('timeout', () => req.destroy(new Error('Zeitüberschreitung')));
    req.on('error', (e) => resolve({ ok: false, error: e.code || e.message }));
  });
}

module.exports = { FluxServer, probeUrl };
