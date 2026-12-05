'use strict';
// WebDAV-Client (RFC 4918) – UGOS: Systemsteuerung → Dateidienste → WebDAV, Port 5005 (HTTP) / 5006 (HTTPS).
// Gut für unterwegs (Portfreigabe/DDNS/VPN). Anmeldung per Basic oder Digest; selbst signierte NAS-Zertifikate
// werden nach Rückfrage fest hinterlegt (Fingerabdruck) und nur genau dieses Zertifikat akzeptiert.
const http = require('http');
const https = require('https');
const tls = require('tls');
const crypto = require('crypto');

const entities = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'" };
const unxml = (s) => String(s).replace(/&(#x[0-9a-f]+|#\d+|\w+);/gi, (m, e) => (e[0] === '#' ? String.fromCodePoint(e[1] === 'x' || e[1] === 'X' ? parseInt(e.slice(2), 16) : Number(e.slice(1))) : entities[e] !== undefined ? entities[e] : m));
const tag = (name) => new RegExp(`<(?:[\\w.-]+:)?${name}(?:\\s[^>]*)?>([\\s\\S]*?)</(?:[\\w.-]+:)?${name}>`, 'i');

/** Multistatus-Antwort → [{href, dir, size, mtime, name}] */
function parseMultistatus(xml) {
  const out = [];
  const re = /<(?:[\w.-]+:)?response(?:\s[^>]*)?>([\s\S]*?)<\/(?:[\w.-]+:)?response>/gi;
  for (let m; (m = re.exec(xml));) {
    const block = m[1];
    const href = (block.match(tag('href')) || [])[1];
    if (!href) continue;
    // nur Eigenschaften mit Status 200 berücksichtigen
    const props = [];
    const ps = /<(?:[\w.-]+:)?propstat(?:\s[^>]*)?>([\s\S]*?)<\/(?:[\w.-]+:)?propstat>/gi;
    for (let p; (p = ps.exec(block));) { const st = (p[1].match(tag('status')) || [])[1] || '200'; if (/\s2\d\d\s/.test(` ${st} `) || !/\d{3}/.test(st)) props.push(p[1]); }
    const all = props.join('\n') || block;
    const dir = /<(?:[\w.-]+:)?collection\b/i.test((all.match(tag('resourcetype')) || [])[1] || '');
    const len = (all.match(tag('getcontentlength')) || [])[1];
    const mod = (all.match(tag('getlastmodified')) || [])[1];
    const disp = (all.match(tag('displayname')) || [])[1];
    const h = unxml(href.trim());
    let name = '';
    try { name = decodeURIComponent(new URL(h, 'http://x').pathname.replace(/\/+$/, '').split('/').pop() || ''); } catch (_) { name = h.split('/').filter(Boolean).pop() || ''; }
    out.push({ href: h, dir, size: Number(len) || 0, mtime: mod ? Date.parse(unxml(mod)) || 0 : 0, name: name || (disp ? unxml(disp) : '') });
  }
  return out;
}

function parseChallenges(headers) {
  const raw = [].concat(headers['www-authenticate'] || []);
  const out = [];
  for (const h of raw) {
    // mehrere Verfahren können in einer Zeile stehen: „Digest realm=…, Basic realm=…“
    const parts = h.split(/,?\s*(?=\b(?:Basic|Digest|Bearer|Negotiate|NTLM)\b)/i).filter((x) => x.trim());
    for (const p of parts) {
      const m = p.trim().match(/^(\w+)\s*(.*)$/);
      if (!m) continue;
      const params = {};
      for (const kv of m[2].matchAll(/(\w+)=("([^"]*)"|[^,\s]*)/g)) params[kv[1].toLowerCase()] = kv[3] !== undefined ? kv[3] : kv[2];
      out.push({ scheme: m[1].toLowerCase(), params });
    }
  }
  return out;
}

class WebDavError extends Error {
  constructor(msg, code, extra) { super(msg); this.code = code; Object.assign(this, extra || {}); }
}

class WebDavClient {
  /**
   * @param {{url:string, user?:string, password?:string, trust?:{fingerprint:string, pem:string}, timeout?:number}} o
   */
  constructor(o) {
    const u = new URL(o.url);
    if (!/^https?:$/.test(u.protocol)) throw new Error('WebDAV-Adresse muss mit http:// oder https:// beginnen');
    this.base = u;
    this.basePath = u.pathname.replace(/\/*$/, '/');
    this.user = o.user || '';
    this.password = o.password || '';
    this.trust = o.trust || null;
    this.timeout = o.timeout || 15000;
    this.auth = null; // {scheme, params, nc}
    this.agent = this._agent();
  }

  _agent() {
    if (this.base.protocol !== 'https:') return new http.Agent({ keepAlive: true, maxSockets: 8 });
    const opt = { keepAlive: true, maxSockets: 8 };
    // hinterlegtes Zertifikat als einzige Vertrauensstelle; Name nicht prüfen (NAS-Zertifikate passen selten zur IP)
    if (this.trust && this.trust.pem) Object.assign(opt, { ca: [this.trust.pem], checkServerIdentity: () => undefined });
    return new https.Agent(opt);
  }

  /** Zertifikat des Servers ansehen (ohne Anmeldedaten zu schicken) */
  certificate() {
    return new Promise((resolve, reject) => {
      const s = tls.connect({ host: this.base.hostname, port: Number(this.base.port) || 443, servername: net0(this.base.hostname) ? undefined : this.base.hostname, rejectUnauthorized: false }, () => {
        const leaf = s.getPeerCertificate(true);
        let top = leaf;
        for (let i = 0; i < 8 && top.issuerCertificate && top.issuerCertificate !== top && top.issuerCertificate.raw; i++) top = top.issuerCertificate;
        const pem = (c) => `-----BEGIN CERTIFICATE-----\n${c.raw.toString('base64').match(/.{1,64}/g).join('\n')}\n-----END CERTIFICATE-----\n`;
        const r = { authorized: s.authorized, fingerprint: leaf.fingerprint256, pem: pem(top), subject: (leaf.subject && (leaf.subject.CN || leaf.subject.O)) || '', validTo: leaf.valid_to };
        s.end();
        resolve(r);
      });
      s.setTimeout(this.timeout, () => { s.destroy(); reject(new WebDavError('NAS antwortet nicht', 'ETIMEDOUT')); });
      s.on('error', (e) => reject(netError(e, this.base)));
    });
  }

  _url(rel) {
    const segs = (Array.isArray(rel) ? rel : String(rel || '').split('/')).filter((x) => x && x !== '.');
    if (segs.some((x) => x === '..')) throw new Error('Ungültiger Pfad');
    return this.basePath + segs.map(encodeURIComponent).join('/');
  }

  _authHeader(method, path) {
    const a = this.auth;
    if (!a || !this.user) return null;
    if (a.scheme === 'basic') return 'Basic ' + Buffer.from(`${this.user}:${this.password}`).toString('base64');
    const p = a.params;
    const alg = (p.algorithm || 'MD5').toUpperCase();
    const H = (s) => crypto.createHash(alg.startsWith('SHA-256') ? 'sha256' : 'md5').update(s).digest('hex');
    a.nc = (a.nc || 0) + 1;
    const nc = a.nc.toString(16).padStart(8, '0');
    const cnonce = crypto.randomBytes(8).toString('hex');
    let ha1 = H(`${this.user}:${p.realm}:${this.password}`);
    if (alg.endsWith('-SESS')) ha1 = H(`${ha1}:${p.nonce}:${cnonce}`);
    const ha2 = H(`${method}:${path}`);
    const qop = p.qop ? (p.qop.split(',').map((x) => x.trim()).includes('auth') ? 'auth' : null) : null;
    const response = qop ? H(`${ha1}:${p.nonce}:${nc}:${cnonce}:${qop}:${ha2}`) : H(`${ha1}:${p.nonce}:${ha2}`);
    const f = [`username="${this.user.replace(/"/g, '\\"')}"`, `realm="${p.realm}"`, `nonce="${p.nonce}"`, `uri="${path}"`, `response="${response}"`, `algorithm=${p.algorithm || 'MD5'}`];
    if (p.opaque !== undefined) f.push(`opaque="${p.opaque}"`);
    if (qop) f.push(`qop=${qop}`, `nc=${nc}`, `cnonce="${cnonce}"`);
    return 'Digest ' + f.join(', ');
  }

  /** Rohe Anfrage; liefert die Antwort (Strom) – für GET mit Range an die Brücke weitergereicht */
  async request(method, rel, { headers = {}, body = null, stream = false, dir = false } = {}) {
    let path = this._url(rel);
    if (dir && !path.endsWith('/')) path += '/';
    for (let attempt = 0; attempt < 3; attempt++) {
      const res = await this._send(method, path, headers, body);
      if (res.statusCode === 401 && this.user && attempt < 2) {
        res.resume();
        const ch = parseChallenges(res.headers);
        const pick = ch.find((c) => c.scheme === 'digest') || ch.find((c) => c.scheme === 'basic');
        if (!pick) throw new WebDavError('Das NAS verlangt ein nicht unterstütztes Anmeldeverfahren', 'EAUTH');
        const stale = this.auth && this.auth.scheme === 'digest' && /true/i.test(pick.params.stale || '');
        if (this.auth && !stale && attempt > 0) throw new WebDavError('Benutzername oder Passwort falsch', 'EAUTH');
        this.auth = { scheme: pick.scheme, params: pick.params, nc: 0 };
        continue;
      }
      if (res.statusCode === 401) { res.resume(); throw new WebDavError(this.user ? 'Benutzername oder Passwort falsch' : 'Anmeldung nötig – bitte Benutzername und Passwort eingeben', 'EAUTH'); }
      if (res.statusCode === 403) { res.resume(); throw new WebDavError('Kein Zugriff – dieser Benutzer darf hier nicht lesen', 'EACCES'); }
      if (res.statusCode === 404) { res.resume(); throw new WebDavError('Datei oder Ordner nicht gefunden', 'ENOENT'); }
      if (res.statusCode === 405 && method === 'PROPFIND') { res.resume(); throw new WebDavError('Hier ist kein WebDAV eingeschaltet (UGOS: Systemsteuerung → Dateidienste → WebDAV)', 'ENOTDAV'); }
      if (res.statusCode >= 400) { res.resume(); throw new WebDavError(`NAS meldet HTTP ${res.statusCode}`, 'EHTTP', { status: res.statusCode }); }
      if (stream) return res;
      const chunks = [];
      for await (const c of res) chunks.push(c);
      return { status: res.statusCode, headers: res.headers, body: Buffer.concat(chunks) };
    }
    throw new WebDavError('Anmeldung fehlgeschlagen', 'EAUTH');
  }

  _send(method, path, headers, body) {
    const mod = this.base.protocol === 'https:' ? https : http;
    const auth = this._authHeader(method, path);
    const h = { 'User-Agent': 'FluxPlayer', ...headers, ...(auth ? { Authorization: auth } : {}) };
    if (body) h['Content-Length'] = Buffer.byteLength(body);
    return new Promise((resolve, reject) => {
      const req = mod.request({ host: this.base.hostname, port: this.base.port || undefined, method, path, headers: h, agent: this.agent, timeout: this.timeout }, resolve);
      req.on('timeout', () => req.destroy(new WebDavError(`NAS ${this.base.hostname} antwortet nicht`, 'ETIMEDOUT')));
      req.on('error', async (e) => {
        if (this.base.protocol === 'https:' && isCertError(e)) {
          try {
            const c = await this.certificate();
            reject(new WebDavError(this.trust ? 'Das Zertifikat des NAS hat sich geändert' : 'Das NAS nutzt ein eigenes (selbst signiertes) Zertifikat', this.trust ? 'CERT_CHANGED' : 'CERT_UNTRUSTED', { cert: c }));
          } catch (e2) { reject(e2); }
          return;
        }
        reject(e instanceof WebDavError ? e : netError(e, this.base));
      });
      if (body) req.write(body);
      req.end();
    });
  }

  /** Ordnerinhalt (ohne den Ordner selbst) */
  async list(rel = '') {
    const body = '<?xml version="1.0" encoding="utf-8"?><D:propfind xmlns:D="DAV:"><D:prop><D:resourcetype/><D:getcontentlength/><D:getlastmodified/><D:displayname/></D:prop></D:propfind>';
    const r = await this.request('PROPFIND', rel, { headers: { Depth: '1', 'Content-Type': 'application/xml; charset=utf-8' }, body, dir: true });
    const self = this._url(rel).replace(/\/+$/, '');
    const norm = (h) => { try { return decodeURIComponent(new URL(h, this.base).pathname).replace(/\/+$/, ''); } catch (_) { return h; } };
    const selfN = decodeURIComponent(self);
    return parseMultistatus(r.body.toString('utf8'))
      .filter((e) => norm(e.href) !== selfN && e.name)
      .map((e) => ({ name: e.name, dir: e.dir, size: e.size, mtime: e.mtime, hidden: e.name.startsWith('.') }));
  }

  async stat(rel) {
    const body = '<?xml version="1.0" encoding="utf-8"?><D:propfind xmlns:D="DAV:"><D:prop><D:resourcetype/><D:getcontentlength/><D:getlastmodified/></D:prop></D:propfind>';
    const r = await this.request('PROPFIND', rel, { headers: { Depth: '0', 'Content-Type': 'application/xml; charset=utf-8' }, body });
    const e = parseMultistatus(r.body.toString('utf8'))[0];
    if (!e) throw new WebDavError('Datei oder Ordner nicht gefunden', 'ENOENT');
    return { size: e.size, mtime: e.mtime, dir: e.dir };
  }

  /** GET (optional mit Range) als Strom */
  get(rel, range) { return this.request('GET', rel, { headers: range ? { Range: range } : {}, stream: true }); }

  close() { this.agent.destroy(); }
}

const net0 = (h) => /^[\d.]+$/.test(h) || h.includes(':');
function isCertError(e) {
  return /CERT|SELF_SIGNED|UNABLE_TO_VERIFY|unable to verify|self[- ]signed|certificate/i.test(`${e.code || ''} ${e.message || ''}`);
}

function netError(e, u) {
  const host = u.hostname;
  const map = {
    ECONNREFUSED: `NAS ${host} lehnt die Verbindung ab – ist WebDAV auf dem NAS eingeschaltet (Port ${u.port || (u.protocol === 'https:' ? 443 : 80)})?`,
    EHOSTUNREACH: `NAS ${host} ist nicht erreichbar`,
    ENETUNREACH: `NAS ${host} ist nicht erreichbar (kein Netz)`,
    ENOTFOUND: `NAS „${host}“ nicht gefunden`,
    EAI_AGAIN: `NAS „${host}“ nicht gefunden`,
    ECONNRESET: `Verbindung zu ${host} abgebrochen`,
    EPROTO: `Verschlüsselte Verbindung zu ${host} nicht möglich – Port und http/https prüfen`
  };
  return new WebDavError(map[e.code] || e.message, e.code || 'ENET');
}

module.exports = { WebDavClient, WebDavError, parseMultistatus, parseChallenges };
