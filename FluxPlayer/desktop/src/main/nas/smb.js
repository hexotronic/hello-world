'use strict';
// SMB2/SMB3-Client (MS-SMB2) für NAS-Freigaben – UGREEN (UGOS), Synology, QNAP, Fritz!Box, Windows-Freigaben.
// Kann: Anmelden (NTLMv2, Gast, anonym), signieren (HMAC-SHA256 / AES-CMAC), verschlüsseln (AES-128-GCM/-CCM),
// Freigaben auflisten (srvsvc), Ordner lesen, Dateien stückweise lesen (mehrere Anfragen gleichzeitig).
// Nur lesend – FluxPlayer verändert nichts auf dem NAS.
const net = require('net');
const crypto = require('crypto');
const { EventEmitter } = require('events');
const ntlm = require('./ntlm');
const sc = require('./crypto');

const CMD = { NEGOTIATE: 0, SESSION_SETUP: 1, LOGOFF: 2, TREE_CONNECT: 3, TREE_DISCONNECT: 4, CREATE: 5, CLOSE: 6, READ: 8, WRITE: 9, IOCTL: 11, ECHO: 13, QUERY_DIRECTORY: 14, QUERY_INFO: 16 };
const ST = {
  SUCCESS: 0, PENDING: 0x00000103, BUFFER_OVERFLOW: 0x80000005, NO_MORE_FILES: 0x80000006, MORE_PROCESSING: 0xc0000016,
  END_OF_FILE: 0xc0000011, INVALID_PARAMETER: 0xc000000d, NO_SUCH_FILE: 0xc000000f, ACCESS_DENIED: 0xc0000022, OBJECT_NAME_INVALID: 0xc0000033,
  OBJECT_NAME_NOT_FOUND: 0xc0000034, OBJECT_PATH_NOT_FOUND: 0xc000003a, OBJECT_PATH_SYNTAX_BAD: 0xc000003b, SHARING_VIOLATION: 0xc0000043,
  LOGON_FAILURE: 0xc000006d, ACCOUNT_RESTRICTION: 0xc000006e, PASSWORD_EXPIRED: 0xc0000071, ACCOUNT_DISABLED: 0xc0000072, NOT_SUPPORTED: 0xc00000bb,
  NETWORK_NAME_DELETED: 0xc00000c9, BAD_NETWORK_NAME: 0xc00000cc, NOT_A_DIRECTORY: 0xc0000103, FILE_CLOSED: 0xc0000128, CANCELLED: 0xc0000120,
  USER_SESSION_DELETED: 0xc0000203, NETWORK_SESSION_EXPIRED: 0xc000035c, ACCOUNT_LOCKED_OUT: 0xc0000234, FILE_IS_A_DIRECTORY: 0xc00000ba,
  INSUFFICIENT_RESOURCES: 0xc000009a, IO_TIMEOUT: 0xc00000b5, PASSWORD_MUST_CHANGE: 0xc0000224, NOT_FOUND: 0xc0000225
};
const MESSAGES = {
  [ST.LOGON_FAILURE]: 'Benutzername oder Passwort falsch',
  [ST.ACCOUNT_RESTRICTION]: 'Anmeldung für dieses Konto nicht erlaubt (leeres Passwort?)',
  [ST.ACCOUNT_DISABLED]: 'Dieses Benutzerkonto ist auf dem NAS deaktiviert',
  [ST.ACCOUNT_LOCKED_OUT]: 'Dieses Benutzerkonto ist nach zu vielen Fehlversuchen gesperrt',
  [ST.PASSWORD_EXPIRED]: 'Das Passwort ist abgelaufen – bitte auf dem NAS ändern',
  [ST.PASSWORD_MUST_CHANGE]: 'Das Passwort muss auf dem NAS geändert werden',
  [ST.ACCESS_DENIED]: 'Kein Zugriff – dieser Benutzer darf hier nicht lesen',
  [ST.BAD_NETWORK_NAME]: 'Freigabe nicht gefunden',
  [ST.OBJECT_NAME_NOT_FOUND]: 'Datei oder Ordner nicht gefunden',
  [ST.OBJECT_PATH_NOT_FOUND]: 'Ordner nicht gefunden',
  [ST.NO_SUCH_FILE]: 'Datei nicht gefunden',
  [ST.NOT_A_DIRECTORY]: 'Das ist kein Ordner',
  [ST.FILE_IS_A_DIRECTORY]: 'Das ist ein Ordner',
  [ST.SHARING_VIOLATION]: 'Die Datei wird gerade exklusiv von einem anderen Programm benutzt',
  [ST.NOT_SUPPORTED]: 'Vom NAS nicht unterstützt',
  [ST.NETWORK_SESSION_EXPIRED]: 'Anmeldung abgelaufen',
  [ST.USER_SESSION_DELETED]: 'Verbindung vom NAS beendet'
};

class SmbError extends Error {
  constructor(status, cmd, text) {
    super(text || MESSAGES[status] || `SMB-Fehler 0x${(status >>> 0).toString(16).padStart(8, '0')}`);
    this.status = status >>> 0;
    this.cmd = cmd;
    this.code = 'SMB_' + this.status.toString(16);
  }
}

const DIALECTS = [0x0202, 0x0210, 0x0300, 0x0302, 0x0311];
const CIPHER = { CCM: 1, GCM: 2 };
const FLAG = { RESPONSE: 1, ASYNC: 2, SIGNED: 8 };
const SESSION = { GUEST: 1, NULL: 2, ENCRYPT: 4 };
const SHARE_ENCRYPT = 0x8000;
const ATTR = { READONLY: 1, HIDDEN: 2, SYSTEM: 4, DIRECTORY: 0x10 };
const HEADER = 64;
const RECONNECT_STATUS = new Set([ST.NETWORK_NAME_DELETED, ST.USER_SESSION_DELETED, ST.NETWORK_SESSION_EXPIRED, ST.FILE_CLOSED]);

const u16 = (s) => Buffer.from(String(s), 'utf16le');
const filetime = (b, o) => { const t = b.readBigUInt64LE(o); return t ? Number((t - 116444736000000000n) / 10000n) : 0; };
/** „Ordner/Datei.mkv“ → „Ordner\Datei.mkv“ (ohne führenden Strich, ohne „..“) */
function smbPath(p) {
  const parts = String(p || '').split(/[\\/]+/).filter((x) => x && x !== '.');
  if (parts.some((x) => x === '..')) throw new Error('Ungültiger Pfad');
  return parts.join('\\');
}

class SmbClient extends EventEmitter {
  /**
   * @param {{host:string, port?:number, user?:string, password?:string, domain?:string, timeout?:number, maxDialect?:number, requireSigning?:boolean}} o
   */
  constructor(o) {
    super();
    this.host = String(o.host);
    this.port = Number(o.port) || 445;
    this.user = o.user || '';
    this.password = o.password || '';
    this.domain = o.domain;
    this.timeout = o.timeout || 15000;
    this.maxDialect = o.maxDialect || 0x0311;
    this.requireSigning = !!o.requireSigning;
    this.sock = null;
    this.ready = null; // Promise der laufenden Verbindung
    this.trees = new Map(); // Freigabe → {id, encrypt}
    this.treeWait = new Map();
    this.info = null; // nach dem Verbinden: Dialekt, Server-GUID, Gast …
    this.lastUse = Date.now();
  }

  // ---------------------------------------------------------------- Verbindung
  connect() {
    if (this.ready) return this.ready;
    this.ready = this._connect().catch((e) => { this._drop(e); throw e; });
    return this.ready;
  }

  async _connect() {
    this.closed = false;
    this.pending = new Map();
    this.waiters = [];
    this.credits = 1;
    this.largeMtu = false;
    this.nextMid = 0n;
    this.sessionId = 0n;
    this.signKey = null; this.encKey = null; this.decKey = null;
    this.sign = false; this.encrypt = false;
    this.trees.clear(); this.treeWait.clear();
    this.rx = Buffer.alloc(0);
    await new Promise((resolve, reject) => {
      const s = net.connect({ host: this.host, port: this.port });
      const t = setTimeout(() => { s.destroy(); reject(Object.assign(new Error(`NAS ${this.host} antwortet nicht (Port ${this.port})`), { code: 'ETIMEDOUT' })); }, Math.min(this.timeout, 8000));
      s.once('connect', () => { clearTimeout(t); s.setNoDelay(true); s.setKeepAlive(true, 30000); resolve(); });
      s.once('error', (e) => { clearTimeout(t); reject(netError(e, this)); });
      s.on('data', (d) => this._onData(d));
      s.on('close', () => this._drop(Object.assign(new Error('Verbindung zum NAS getrennt'), { code: 'ECONNRESET' })));
      s.on('error', () => {});
      this.sock = s;
    });
    await this._negotiate();
    await this._sessionSetup();
    return this.info;
  }

  _drop(err) {
    if (this.closed && !this.sock) return;
    this.closed = true;
    const s = this.sock; this.sock = null;
    if (s) s.destroy();
    this.ready = null;
    this.trees.clear(); this.treeWait.clear();
    for (const p of (this.pending || new Map()).values()) { clearTimeout(p.timer); p.reject(err); }
    if (this.pending) this.pending.clear();
    for (const w of this.waiters || []) w.reject(err);
    this.waiters = [];
    this.emit('disconnect', err);
  }

  /** Ohne Anmeldung: Name, Arbeitsgruppe und GUID des Servers (aus Aushandlung und NTLM-Begrüßung) */
  async peek() {
    this.closed = false;
    this.pending = new Map(); this.waiters = []; this.credits = 1; this.nextMid = 0n; this.sessionId = 0n; this.largeMtu = false; this.rx = Buffer.alloc(0);
    try {
      await new Promise((resolve, reject) => {
        const s = net.connect({ host: this.host, port: this.port });
        const t = setTimeout(() => { s.destroy(); reject(new Error('Zeitüberschreitung')); }, Math.min(this.timeout, 5000));
        s.once('connect', () => { clearTimeout(t); resolve(); });
        s.once('error', (e) => { clearTimeout(t); reject(e); });
        s.on('data', (d) => this._onData(d));
        s.on('close', () => this._drop(Object.assign(new Error('getrennt'), { code: 'ECONNRESET' })));
        s.on('error', () => {});
        this.sock = s;
      });
      await this._negotiate();
      const b = Buffer.alloc(24);
      b.writeUInt16LE(25, 0); b.writeUInt8(1, 3); b.writeUInt16LE(HEADER + 24, 12);
      const tok = ntlm.spnegoInit(ntlm.negotiateMessage());
      b.writeUInt16LE(tok.length, 14);
      const r = await this.request(CMD.SESSION_SETUP, Buffer.concat([b, tok]), { ok: [ST.MORE_PROCESSING] });
      const chal = ntlm.parseChallenge(ntlm.spnegoToken(r.msg.subarray(r.body.readUInt16LE(4), r.body.readUInt16LE(4) + r.body.readUInt16LE(6))));
      const s = (id) => (chal.av.get(id) ? chal.av.get(id).toString('utf16le') : '');
      return { name: s(ntlm.AV.NB_COMPUTER), dnsName: s(ntlm.AV.DNS_COMPUTER), domain: s(ntlm.AV.NB_DOMAIN), serverGuid: this.info.serverGuid, dialect: this.info.dialect };
    } finally { this._drop(Object.assign(new Error('fertig'), { code: 'ECLOSED' })); }
  }

  async close() {
    if (!this.ready) return;
    try { if (this.sessionId) await this.request(CMD.LOGOFF, Buffer.from([4, 0, 0, 0]), { timeout: 2000 }); } catch (_) { /* egal */ }
    this._drop(Object.assign(new Error('Verbindung beendet'), { code: 'ECLOSED' }));
  }

  // ---------------------------------------------------------------- Empfangen
  _onData(d) {
    this.rx = this.rx.length ? Buffer.concat([this.rx, d]) : d;
    while (this.rx.length >= 4) {
      const len = this.rx.readUInt32BE(0) & 0xffffff;
      if (this.rx.length < 4 + len) break;
      const pdu = this.rx.subarray(4, 4 + len);
      this.rx = this.rx.subarray(4 + len);
      try { this._onPdu(pdu); } catch (e) { this._drop(e); return; }
    }
  }

  _onPdu(pdu) {
    let msg = pdu;
    let wasEncrypted = false;
    if (pdu.readUInt32BE(0) === 0xfd534d42) { msg = this._decrypt(pdu); wasEncrypted = true; } else if (pdu.readUInt32BE(0) !== 0xfe534d42) throw new Error('Keine SMB2-Antwort – ist das wirklich eine SMB-Freigabe?');
    for (let off = 0; off < msg.length;) {
      const next = msg.readUInt32LE(off + 20);
      const one = next ? msg.subarray(off, off + next) : msg.subarray(off);
      this._onMessage(one, wasEncrypted);
      if (!next) break;
      off += next;
    }
  }

  _onMessage(m, wasEncrypted) {
    const status = m.readUInt32LE(8);
    const flags = m.readUInt32LE(16);
    const mid = m.readBigUInt64LE(24);
    const granted = m.readUInt16LE(14);
    if (mid === 0xffffffffffffffffn) return; // Oplock-Mitteilung – ignorieren
    const p = this.pending.get(mid);
    if ((flags & FLAG.ASYNC) && status === ST.PENDING) {
      // Zwischenantwort: der Server arbeitet noch – Gutschriften zählen, weiter warten
      this._grant(granted);
      if (p) { clearTimeout(p.timer); p.timer = setTimeout(() => this._timeout(mid), Math.max(p.timeout, 60000)); }
      return;
    }
    if (!p) return;
    this.pending.delete(mid);
    clearTimeout(p.timer);
    this._grant(granted);
    if ((flags & FLAG.SIGNED) && !wasEncrypted && this.signKey && p.cmd !== CMD.SESSION_SETUP && !this._verify(m)) {
      p.reject(new Error('Signatur der NAS-Antwort ungültig'));
      return;
    }
    p.resolve({ status, flags, header: m.subarray(0, HEADER), body: m.subarray(HEADER), msg: m, sessionId: m.readBigUInt64LE(40), treeId: m.readUInt32LE(36) });
  }

  _grant(n) {
    this.credits += n;
    while (this.waiters.length && this.waiters[0].charge <= this.credits) {
      const w = this.waiters.shift();
      this.credits -= w.charge;
      w.resolve();
    }
  }

  _timeout(mid) {
    const p = this.pending.get(mid);
    if (!p) return;
    this.pending.delete(mid);
    // ohne Antwort ist die Verbindung nicht mehr verlässlich (Gutschriften/Reihenfolge) – neu aufbauen
    p.reject(Object.assign(new Error(`NAS ${this.host} antwortet nicht mehr`), { code: 'ETIMEDOUT' }));
    this._drop(Object.assign(new Error('Zeitüberschreitung'), { code: 'ETIMEDOUT' }));
  }

  // ---------------------------------------------------------------- Senden
  _creditsFor(charge) {
    if (this.credits >= charge && !this.waiters.length) { this.credits -= charge; return null; }
    return new Promise((resolve, reject) => this.waiters.push({ charge, resolve, reject }));
  }

  /**
   * Eine Anfrage schicken und auf die Antwort warten.
   * @param {number} cmd
   * @param {Buffer} body
   * @param {{tree?:object, charge?:number, timeout?:number, ok?:number[], sign?:boolean, raw?:boolean}} o
   */
  async request(cmd, body, o = {}) {
    if (!this.sock) throw Object.assign(new Error('Nicht verbunden'), { code: 'ENOTCONN' });
    const large = this.largeMtu;
    const charge = large ? Math.max(1, o.charge || 1) : 1;
    const wait = this._creditsFor(charge);
    if (wait) await wait;
    if (!this.sock) throw Object.assign(new Error('Nicht verbunden'), { code: 'ENOTCONN' });
    const mid = this.nextMid;
    this.nextMid += BigInt(charge);
    const h = Buffer.alloc(HEADER);
    h.writeUInt32BE(0xfe534d42, 0);
    h.writeUInt16LE(64, 4);
    h.writeUInt16LE(large ? charge : 0, 6);
    h.writeUInt16LE(cmd, 12);
    h.writeUInt16LE(Math.max(charge, 256), 14); // reichlich Gutschriften anfordern (für parallele Lesezugriffe)
    h.writeBigUInt64LE(mid, 24);
    h.writeUInt32LE(0xfeff, 32);
    h.writeUInt32LE(o.tree ? o.tree.id : 0, 36);
    h.writeBigUInt64LE(this.sessionId, 40);
    const msg = Buffer.concat([h, body]);
    const encrypt = this.encKey && (this.encrypt || (o.tree && o.tree.encrypt)) && cmd !== CMD.NEGOTIATE && cmd !== CMD.SESSION_SETUP;
    const sign = !encrypt && this.signKey && (this.sign || o.sign) && cmd !== CMD.NEGOTIATE && !(cmd === CMD.SESSION_SETUP && !o.sign);
    if (sign) { msg.writeUInt32LE(msg.readUInt32LE(16) | FLAG.SIGNED, 16); this._sign(msg).copy(msg, 48); }
    if (o.onSent) o.onSent(msg);
    const out = encrypt ? this._encryptMsg(msg) : msg;
    const timeout = o.timeout || this.timeout;
    const res = await new Promise((resolve, reject) => {
      const timer = setTimeout(() => this._timeout(mid), timeout);
      this.pending.set(mid, { resolve, reject, timer, cmd, timeout });
      const nb = Buffer.alloc(4); nb.writeUInt32BE(out.length);
      this.sock.write(Buffer.concat([nb, out]));
    });
    this.lastUse = Date.now();
    const ok = o.ok || [ST.SUCCESS];
    if (!ok.includes(res.status)) throw new SmbError(res.status, cmd);
    return res;
  }

  _sign(msg) {
    const m = Buffer.from(msg); m.fill(0, 48, 64);
    if (this.info.dialect >= 0x0300) return sc.cmac(this.signKey, m);
    return sc.hmac('sha256', this.signKey, m).subarray(0, 16);
  }

  _verify(msg) {
    const want = msg.subarray(48, 64);
    return this._sign(msg).equals(want);
  }

  _encryptMsg(msg) {
    const gcm = this.info.cipher === CIPHER.GCM;
    const th = Buffer.alloc(52);
    th.writeUInt32BE(0xfd534d42, 0);
    crypto.randomBytes(gcm ? 12 : 11).copy(th, 20);
    th.writeUInt32LE(msg.length, 36);
    th.writeUInt16LE(1, 42);
    th.writeBigUInt64LE(this.sessionId, 44);
    const nonce = th.subarray(20, 20 + (gcm ? 12 : 11));
    const aad = th.subarray(20, 52);
    const r = gcm ? sc.gcmEncrypt(this.encKey, nonce, aad, msg) : sc.ccmEncrypt(this.encKey, nonce, aad, msg);
    r.tag.copy(th, 4);
    return Buffer.concat([th, r.enc]);
  }

  _decrypt(pdu) {
    if (!this.decKey) throw new Error('Verschlüsselte Antwort ohne Schlüssel');
    const gcm = this.info.cipher === CIPHER.GCM;
    const nonce = pdu.subarray(20, 20 + (gcm ? 12 : 11));
    const aad = pdu.subarray(20, 52);
    const tag = pdu.subarray(4, 20);
    const enc = pdu.subarray(52);
    return gcm ? sc.gcmDecrypt(this.decKey, nonce, aad, enc, tag) : sc.ccmDecrypt(this.decKey, nonce, aad, enc, tag);
  }

  // ---------------------------------------------------------------- Aushandeln und Anmelden
  async _negotiate() {
    const dialects = DIALECTS.filter((d) => d <= this.maxDialect);
    const with311 = dialects.includes(0x0311);
    const b = Buffer.alloc(36 + dialects.length * 2);
    b.writeUInt16LE(36, 0);
    b.writeUInt16LE(dialects.length, 2);
    b.writeUInt16LE(this.requireSigning ? 3 : 1, 4);
    b.writeUInt32LE(0x44 | 0x04, 8); // Verschlüsselung + große Pakete (LARGE_MTU)
    this.clientGuid = crypto.randomBytes(16);
    this.clientGuid.copy(b, 12);
    dialects.forEach((d, i) => b.writeUInt16LE(d, 36 + i * 2));
    let body = b;
    if (with311) {
      const ctx = (type, data) => { const h = Buffer.alloc(8); h.writeUInt16LE(type); h.writeUInt16LE(data.length, 2); return Buffer.concat([h, data]); };
      const salt = crypto.randomBytes(32);
      const preauth = Buffer.concat([Buffer.from([1, 0, 32, 0, 1, 0]), salt]);
      const ciphers = Buffer.from([2, 0, CIPHER.GCM, 0, CIPHER.CCM, 0]);
      const signing = Buffer.from([1, 0, 1, 0]); // AES-CMAC
      const ctxs = [ctx(1, preauth), ctx(2, ciphers), ctx(8, signing)];
      const pad8 = (n) => (8 - (n % 8)) % 8;
      let start = HEADER + body.length; const pre = pad8(start); start += pre;
      body.writeUInt32LE(start, 28);
      body.writeUInt16LE(ctxs.length, 32);
      const parts = [body, Buffer.alloc(pre)];
      ctxs.forEach((c, i) => { parts.push(c); if (i < ctxs.length - 1) parts.push(Buffer.alloc(pad8(c.length))); });
      body = Buffer.concat(parts);
    }
    let reqMsg = null;
    const r = await this.request(CMD.NEGOTIATE, body, { onSent: (m) => { reqMsg = m; }, timeout: Math.min(this.timeout, 10000) });
    const rb = r.body;
    const dialect = rb.readUInt16LE(4);
    if (!DIALECTS.includes(dialect)) throw new Error('Das NAS spricht kein SMB2/3 (nur das alte SMB1?) – SMB2 in den NAS-Einstellungen erlauben');
    const secMode = rb.readUInt16LE(2);
    const info = {
      dialect, serverGuid: rb.subarray(8, 24).toString('hex'), capabilities: rb.readUInt32LE(24),
      maxTransact: rb.readUInt32LE(28), maxRead: rb.readUInt32LE(32), signingRequired: !!(secMode & 2), cipher: dialect >= 0x0300 && dialect < 0x0311 ? CIPHER.CCM : 0
    };
    const secOff = rb.readUInt16LE(56); const secLen = rb.readUInt16LE(58);
    info.secBlob = r.msg.subarray(secOff, secOff + secLen);
    if (dialect === 0x0311) {
      let off = rb.readUInt32LE(60);
      const count = rb.readUInt16LE(6);
      for (let i = 0; i < count && off + 8 <= r.msg.length; i++) {
        const type = r.msg.readUInt16LE(off); const len = r.msg.readUInt16LE(off + 2);
        const data = r.msg.subarray(off + 8, off + 8 + len);
        if (type === 2 && data.length >= 4 && data.readUInt16LE(0) >= 1) info.cipher = data.readUInt16LE(2);
        off += 8 + len; off += (8 - (off % 8)) % 8;
      }
      this.preauth = crypto.createHash('sha512').update(Buffer.alloc(64)).update(reqMsg).digest();
      this.preauth = crypto.createHash('sha512').update(this.preauth).update(r.msg).digest();
    }
    this.info = info;
    this.largeMtu = dialect >= 0x0210 && !!(info.capabilities & 0x04);
  }

  async _sessionSetup() {
    const neg = ntlm.negotiateMessage();
    const setup = (token, onSent) => {
      const b = Buffer.alloc(24);
      b.writeUInt16LE(25, 0);
      b.writeUInt8(this.requireSigning ? 2 : 1, 3);
      b.writeUInt32LE(1, 4);
      b.writeUInt16LE(HEADER + 24, 12);
      b.writeUInt16LE(token.length, 14);
      return this.request(CMD.SESSION_SETUP, Buffer.concat([b, token]), { ok: [ST.SUCCESS, ST.MORE_PROCESSING], onSent, timeout: Math.min(this.timeout, 15000) });
    };
    let hash = this.preauth;
    const upd = (m) => { if (hash) hash = crypto.createHash('sha512').update(hash).update(m).digest(); };
    const r1 = await setup(ntlm.spnegoInit(neg), upd);
    if (r1.status !== ST.MORE_PROCESSING) throw new Error('NAS hat die Anmeldung nicht begonnen');
    this.sessionId = r1.sessionId;
    upd(r1.msg);
    const tok = ntlm.spnegoToken(r1.msg.subarray(r1.body.readUInt16LE(4), r1.body.readUInt16LE(4) + r1.body.readUInt16LE(6)));
    if (!tok) throw new Error('NAS bietet keine NTLM-Anmeldung an');
    const chal = ntlm.parseChallenge(tok);
    const auth = ntlm.authenticateMessage(neg, chal, { user: this.user, password: this.password, domain: this.domain, spn: 'cifs/' + this.host });
    let r2;
    const mic = auth.sessionKey && !auth.anonymous && (auth.flags & ntlm.F.SIGN) ? ntlm.mechListMic(auth.sessionKey, auth.flags) : null;
    try { r2 = await setup(ntlm.spnegoResponse(auth.message, mic), upd); } catch (e) {
      if (e.status === ST.LOGON_FAILURE && !this.user) throw new SmbError(e.status, CMD.SESSION_SETUP, 'Ohne Anmeldung kein Zugriff – bitte Benutzername und Passwort eingeben');
      throw e;
    }
    if (r2.status !== ST.SUCCESS) throw new Error('Anmeldung am NAS nicht abgeschlossen');
    const flags = r2.body.readUInt16LE(2);
    const guest = !!(flags & (SESSION.GUEST | SESSION.NULL)) || auth.anonymous;
    this.info.guest = guest;
    this.info.anonymous = !!(flags & SESSION.NULL) || auth.anonymous;
    if (!guest && auth.sessionKey) {
      const sk = auth.sessionKey;
      const d = this.info.dialect;
      if (d >= 0x0311) {
        this.signKey = sc.kdf(sk, Buffer.from('SMBSigningKey\0'), hash);
        this.encKey = sc.kdf(sk, Buffer.from('SMBC2SCipherKey\0'), hash);
        this.decKey = sc.kdf(sk, Buffer.from('SMBS2CCipherKey\0'), hash);
      } else if (d >= 0x0300) {
        this.signKey = sc.kdf(sk, Buffer.from('SMB2AESCMAC\0'), Buffer.from('SmbSign\0'));
        this.encKey = sc.kdf(sk, Buffer.from('SMB2AESCCM\0'), Buffer.from('ServerIn \0'));
        this.decKey = sc.kdf(sk, Buffer.from('SMB2AESCCM\0'), Buffer.from('ServerOut\0'));
      } else this.signKey = sk;
      // Schlüssel prüfen: die letzte Antwort ist ab SMB 3.1.1 immer signiert
      if ((r2.flags & FLAG.SIGNED) && !this._verify(r2.msg)) throw new Error('Anmeldung: Signatur des NAS passt nicht');
      this.sign = this.info.signingRequired || this.requireSigning;
      this.encrypt = !!(flags & SESSION.ENCRYPT) && this.info.dialect >= 0x0300;
      if (!this.info.cipher) this.encKey = this.decKey = null;
    } else if (this.info.signingRequired && !guest) throw new Error('Das NAS verlangt signierte Verbindungen, die Anmeldung lieferte aber keinen Schlüssel');
    this.info.signed = this.sign;
    this.info.encrypted = this.encrypt;
  }

  // ---------------------------------------------------------------- Freigaben
  async tree(share) {
    await this.connect();
    const key = String(share).toLowerCase();
    if (this.trees.has(key)) return this.trees.get(key);
    if (this.treeWait.has(key)) return this.treeWait.get(key);
    const p = (async () => {
      const path = u16(`\\\\${this.host}\\${share}`);
      const b = Buffer.alloc(8);
      b.writeUInt16LE(9, 0);
      b.writeUInt16LE(HEADER + 8, 4);
      b.writeUInt16LE(path.length, 6);
      const r = await this.request(CMD.TREE_CONNECT, Buffer.concat([b, path]), { sign: this.info.dialect >= 0x0311 && !this.info.guest });
      const t = { id: r.treeId, share, type: r.body.readUInt8(2), encrypt: !!(r.body.readUInt32LE(4) & SHARE_ENCRYPT) && !!this.encKey };
      if ((r.body.readUInt32LE(4) & SHARE_ENCRYPT) && !this.encKey) throw new Error('Diese Freigabe verlangt Verschlüsselung – mit Gastzugang nicht möglich, bitte mit Benutzerkonto anmelden');
      this.trees.set(key, t);
      return t;
    })();
    this.treeWait.set(key, p);
    try { return await p; } finally { this.treeWait.delete(key); }
  }

  /** Freigaben des NAS (ohne versteckte wie „IPC$“) */
  async shares() {
    const srvsvc = require('./srvsvc');
    const t = await this.tree('IPC$');
    const fid = await this._create(t, 'srvsvc', { access: 0x0012019f, options: 0, share: 3 });
    try {
      const call = async (pdu) => {
        const r = await this._ioctl(t, fid.id, 0x0011c017, pdu, 65536);
        let out = r.data;
        // lange Antworten kommen in mehreren Fragmenten – den Rest aus der Pipe lesen
        for (let i = 0; i < 1000 && !srvsvc.complete(out); i++) {
          const more = await this._read(t, fid.id, 0, 65536);
          if (!more.length) break;
          out = Buffer.concat([out, more]);
        }
        return out;
      };
      srvsvc.checkBindAck(await call(srvsvc.bind(1)));
      return srvsvc.parseShareEnum(await call(srvsvc.netShareEnum(2, this.host)))
        .filter((s) => (s.type & 0x0fffffff) === 0 && !(s.type & 0x80000000) && !s.name.endsWith('$'))
        .map((s) => ({ name: s.name, comment: s.comment }));
    } finally { await this._close(t, fid.id).catch(() => {}); }
  }

  // ---------------------------------------------------------------- Dateien
  async _create(tree, name, o = {}) {
    const n = u16(smbPath(name));
    const b = Buffer.alloc(56);
    b.writeUInt16LE(57, 0);
    b.writeUInt32LE(2, 4); // Impersonation
    b.writeUInt32LE(o.access || 0x00120089, 24); // Lesen + Attribute + SYNCHRONIZE
    b.writeUInt32LE(o.share === undefined ? 7 : o.share, 32);
    b.writeUInt32LE(1, 36); // FILE_OPEN
    b.writeUInt32LE(o.options === undefined ? 0 : o.options, 40);
    b.writeUInt16LE(HEADER + 56, 44);
    b.writeUInt16LE(n.length, 46);
    const r = await this.request(CMD.CREATE, Buffer.concat([b, n.length ? n : Buffer.alloc(1)]), { tree });
    const rb = r.body;
    return { id: Buffer.from(rb.subarray(64, 80)), size: Number(rb.readBigUInt64LE(48)), mtime: filetime(rb, 24), dir: !!(rb.readUInt32LE(56) & ATTR.DIRECTORY), attrs: rb.readUInt32LE(56) };
  }

  async _close(tree, fid) {
    if (!this.sock) return;
    const b = Buffer.alloc(24); b.writeUInt16LE(24, 0); fid.copy(b, 8);
    await this.request(CMD.CLOSE, b, { tree, ok: [ST.SUCCESS, ST.FILE_CLOSED, ST.NETWORK_NAME_DELETED] });
  }

  async _read(tree, fid, offset, length, o = {}) {
    const b = Buffer.alloc(49);
    b.writeUInt16LE(49, 0);
    b.writeUInt8(0x50, 2);
    b.writeUInt32LE(length, 4);
    b.writeBigUInt64LE(BigInt(offset), 8);
    fid.copy(b, 16);
    const charge = Math.ceil(length / 65536);
    const r = await this.request(CMD.READ, b, { tree, charge, ok: [ST.SUCCESS, ST.END_OF_FILE, ST.BUFFER_OVERFLOW], timeout: o.timeout || Math.max(this.timeout, 30000) });
    if (r.status === ST.END_OF_FILE) return Buffer.alloc(0);
    const off = r.body.readUInt8(2); const len = r.body.readUInt32LE(4);
    return r.msg.subarray(off, off + len);
  }

  async _ioctl(tree, fid, code, input, maxOut) {
    const b = Buffer.alloc(56);
    b.writeUInt16LE(57, 0);
    b.writeUInt32LE(code, 4);
    fid.copy(b, 8);
    b.writeUInt32LE(HEADER + 56, 24);
    b.writeUInt32LE(input.length, 28);
    b.writeUInt32LE(maxOut, 44);
    b.writeUInt32LE(1, 48); // FSCTL
    const charge = Math.ceil(Math.max(input.length, maxOut) / 65536);
    const r = await this.request(CMD.IOCTL, Buffer.concat([b, input]), { tree, charge, ok: [ST.SUCCESS, ST.BUFFER_OVERFLOW] });
    const off = r.body.readUInt32LE(32); const len = r.body.readUInt32LE(36);
    return { data: Buffer.from(r.msg.subarray(off, off + len)), more: r.status === ST.BUFFER_OVERFLOW };
  }

  /** Ordnerinhalt: [{name, dir, size, mtime, hidden}] */
  async readdir(share, dir = '') {
    const t = await this.tree(share);
    const h = await this._create(t, dir, { options: 1, access: 0x00100081 }); // FILE_DIRECTORY_FILE, LIST_DIRECTORY
    const out = [];
    try {
      const pattern = u16('*');
      const max = Math.min(this.info.maxTransact || 65536, this.largeMtu ? 262144 : 65536);
      for (let first = true; ; first = false) {
        const b = Buffer.alloc(32);
        b.writeUInt16LE(33, 0);
        b.writeUInt8(1, 2); // FileDirectoryInformation
        b.writeUInt8(first ? 1 : 0, 3); // RESTART_SCANS
        h.id.copy(b, 8);
        b.writeUInt16LE(HEADER + 32, 24);
        b.writeUInt16LE(pattern.length, 26);
        b.writeUInt32LE(max, 28);
        const r = await this.request(CMD.QUERY_DIRECTORY, Buffer.concat([b, pattern]), { tree: t, charge: Math.ceil(max / 65536), ok: [ST.SUCCESS, ST.NO_MORE_FILES, ST.NO_SUCH_FILE] });
        if (r.status !== ST.SUCCESS) break;
        const off = r.body.readUInt16LE(2); const len = r.body.readUInt32LE(4);
        const buf = r.msg.subarray(off, off + len);
        for (let o = 0; o < buf.length;) {
          const next = buf.readUInt32LE(o);
          const attrs = buf.readUInt32LE(o + 56);
          const nameLen = buf.readUInt32LE(o + 60);
          const name = buf.subarray(o + 64, o + 64 + nameLen).toString('utf16le');
          if (name !== '.' && name !== '..') {
            out.push({ name, dir: !!(attrs & ATTR.DIRECTORY), size: Number(buf.readBigUInt64LE(o + 40)), mtime: filetime(buf, o + 24), hidden: !!(attrs & (ATTR.HIDDEN | ATTR.SYSTEM)) || name.startsWith('.') });
          }
          if (!next) break;
          o += next;
        }
        if (out.length > 100000) break;
      }
    } finally { await this._close(t, h.id).catch(() => {}); }
    return out;
  }

  async stat(share, file) {
    const t = await this.tree(share);
    const h = await this._create(t, file, { access: 0x00100080 }); // nur Attribute
    await this._close(t, h.id).catch(() => {});
    return { size: h.size, mtime: h.mtime, dir: h.dir };
  }

  /** Datei zum Lesen öffnen */
  async open(share, file) {
    const t = await this.tree(share);
    const h = await this._create(t, file, { options: 0x40 }); // FILE_NON_DIRECTORY_FILE
    return new SmbFile(this, share, file, t, h);
  }

  /** Größter sinnvoller Einzel-Lesezugriff */
  get chunk() {
    if (!this.info) return 65536;
    if (!this.largeMtu) return 65536;
    return Math.max(65536, Math.min(this.info.maxRead || 65536, 1024 * 1024));
  }
}

/** Geöffnete Datei: liest beliebige Stücke, auch mehrere gleichzeitig; nach Verbindungsabbruch automatisch wieder öffnen */
class SmbFile {
  constructor(client, share, file, tree, h) {
    this.client = client; this.share = share; this.file = file; this.tree = tree; this.h = h;
    this.size = h.size; this.mtime = h.mtime;
    this.gen = client.ready;
  }

  async _reopen() {
    await this.client.connect();
    this.tree = await this.client.tree(this.share);
    this.h = await this.client._create(this.tree, this.file, { options: 0x40 });
    this.size = this.h.size;
    this.gen = this.client.ready;
  }

  /** bis zu `length` Byte ab `offset` (kürzer am Dateiende) */
  async read(offset, length) {
    const max = this.client.chunk;
    const parts = [];
    for (let o = offset, end = Math.min(offset + length, this.size); o < end; o += max) parts.push([o, Math.min(max, end - o)]);
    const bufs = await Promise.all(parts.map(([o, n]) => this._readOne(o, n)));
    return Buffer.concat(bufs);
  }

  async _readOne(offset, length) {
    for (let attempt = 0; ; attempt++) {
      try {
        if (this.gen !== this.client.ready || !this.client.ready) {
          if (!this.reopening) this.reopening = this._reopen().finally(() => { this.reopening = null; });
          await this.reopening;
        }
        return await this.client._read(this.tree, this.h.id, offset, length);
      } catch (e) {
        const retry = attempt < 2 && (e.code === 'ECONNRESET' || e.code === 'ENOTCONN' || e.code === 'ETIMEDOUT' || RECONNECT_STATUS.has(e.status));
        if (!retry) throw e;
        if (RECONNECT_STATUS.has(e.status)) this.client._drop(Object.assign(new Error('neu verbinden'), { code: 'ECONNRESET' }));
        this.gen = null;
      }
    }
  }

  async close() {
    if (this.gen === this.client.ready && this.client.ready) await this.client._close(this.tree, this.h.id).catch(() => {});
  }
}

function netError(e, c) {
  const map = {
    ECONNREFUSED: `NAS ${c.host} lehnt die Verbindung ab – ist SMB auf dem NAS eingeschaltet?`,
    EHOSTUNREACH: `NAS ${c.host} ist nicht erreichbar`,
    ENETUNREACH: `NAS ${c.host} ist nicht erreichbar (kein Netz)`,
    ENOTFOUND: `NAS „${c.host}“ nicht gefunden – Name falsch oder nicht im Netz`,
    EAI_AGAIN: `NAS „${c.host}“ nicht gefunden – Name falsch oder nicht im Netz`,
    ETIMEDOUT: `NAS ${c.host} antwortet nicht`
  };
  return Object.assign(new Error(map[e.code] || e.message), { code: e.code });
}

module.exports = { SmbClient, SmbError, ST, CMD, smbPath, MESSAGES };
