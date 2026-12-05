'use strict';
// NTLMv2-Anmeldung (MS-NLMP) in SPNEGO verpackt (RFC 4178) – so melden sich Windows, macOS und VLC an NAS-Freigaben an.
const crypto = require('crypto');
const { md4, rc4, hmac } = require('./crypto');

const F = {
  UNICODE: 0x00000001, REQUEST_TARGET: 0x00000004, SIGN: 0x00000010, SEAL: 0x00000020, NTLM: 0x00000200,
  ANONYMOUS: 0x00000800, ALWAYS_SIGN: 0x00008000, EXTENDED_SESSIONSECURITY: 0x00080000, TARGET_INFO: 0x00800000,
  VERSION: 0x02000000, N128: 0x20000000, KEY_EXCH: 0x40000000, N56: 0x80000000
};
const AV = { EOL: 0, NB_COMPUTER: 1, NB_DOMAIN: 2, DNS_COMPUTER: 3, DNS_DOMAIN: 4, DNS_TREE: 5, FLAGS: 6, TIMESTAMP: 7, TARGET_NAME: 9 };
const SIG = Buffer.from('NTLMSSP\0', 'latin1');
const VERSION = Buffer.from([10, 0, 0x61, 0x4a, 0, 0, 0, 15]); // Windows 10 (19041), NTLM-Revision 15

const u16 = (s) => Buffer.from(String(s || ''), 'utf16le');

function negotiateMessage() {
  const b = Buffer.alloc(40);
  SIG.copy(b, 0);
  b.writeUInt32LE(1, 8);
  b.writeUInt32LE((F.UNICODE | F.REQUEST_TARGET | F.SIGN | F.NTLM | F.ALWAYS_SIGN | F.EXTENDED_SESSIONSECURITY |
    F.TARGET_INFO | F.VERSION | F.N128 | F.KEY_EXCH | F.N56) >>> 0, 12);
  // Domain- und Rechnerfelder leer (Länge 0, Offset hinter dem Kopf)
  b.writeUInt32LE(40, 20); b.writeUInt32LE(40, 28);
  VERSION.copy(b, 32);
  return b;
}

function field(b, off) {
  const len = b.readUInt16LE(off); const at = b.readUInt32LE(off + 4);
  if (at + len > b.length) throw new Error('NTLM: ungültige Antwort');
  return b.subarray(at, at + len);
}

function parseChallenge(b) {
  if (b.length < 32 || !b.subarray(0, 8).equals(SIG) || b.readUInt32LE(8) !== 2) throw new Error('NTLM: unerwartete Antwort des Servers');
  const flags = b.readUInt32LE(20);
  const targetInfo = b.length >= 48 ? field(b, 40) : Buffer.alloc(0);
  const av = new Map();
  for (let o = 0; o + 4 <= targetInfo.length;) {
    const id = targetInfo.readUInt16LE(o); const len = targetInfo.readUInt16LE(o + 2);
    if (id === AV.EOL) break;
    av.set(id, targetInfo.subarray(o + 4, o + 4 + len));
    o += 4 + len;
  }
  const domain = av.get(AV.NB_DOMAIN);
  return { flags, challenge: b.subarray(24, 32), targetInfo, av, domain: domain ? domain.toString('utf16le') : '', raw: b };
}

function avPairs(list) {
  const parts = [];
  for (const [id, val] of list) {
    const h = Buffer.alloc(4); h.writeUInt16LE(id); h.writeUInt16LE(val.length, 2);
    parts.push(h, val);
  }
  parts.push(Buffer.alloc(4)); // EOL
  return Buffer.concat(parts);
}

function filetimeNow() {
  const t = BigInt(Date.now()) * 10000n + 116444736000000000n;
  const b = Buffer.alloc(8); b.writeBigUInt64LE(t); return b;
}

/**
 * AUTHENTICATE_MESSAGE bauen.
 * @returns {{message: Buffer, sessionKey: Buffer|null, anonymous: boolean}}
 */
function authenticateMessage(neg, chal, { user, password, domain, workstation = 'FLUXPLAYER', spn }) {
  const anonymous = !user;
  // anonym: ohne Sitzungsschlüssel, also auch ohne Schlüsselaustausch/Signatur
  const flags = anonymous ? ((chal.flags & (F.UNICODE | F.NTLM | F.EXTENDED_SESSIONSECURITY | F.TARGET_INFO | F.VERSION | F.N128 | F.N56)) | F.ANONYMOUS) >>> 0
    : (chal.flags & (F.UNICODE | F.SIGN | F.NTLM | F.ALWAYS_SIGN | F.EXTENDED_SESSIONSECURITY | F.TARGET_INFO | F.VERSION | F.N128 | F.KEY_EXCH | F.N56)) >>> 0;
  let lm; let nt; let sessionKey = null; let encKey = Buffer.alloc(0);
  const timestamp = chal.av.get(AV.TIMESTAMP);
  const dom = domain !== undefined && domain !== null && domain !== '' ? domain : chal.domain;
  if (anonymous) {
    lm = Buffer.alloc(1); nt = Buffer.alloc(0);
  } else {
    const ntHash = md4(u16(password));
    const v2Hash = hmac('md5', ntHash, u16(String(user).toUpperCase() + dom));
    const clientChallenge = crypto.randomBytes(8);
    const pairs = [...chal.av.entries()].filter(([id]) => id !== AV.FLAGS && id !== AV.TARGET_NAME);
    if (timestamp) pairs.push([AV.FLAGS, Buffer.from([2, 0, 0, 0])]); // MIC folgt
    if (spn) pairs.push([AV.TARGET_NAME, u16(spn)]);
    const temp = Buffer.concat([Buffer.from([1, 1, 0, 0, 0, 0, 0, 0]), timestamp || filetimeNow(), clientChallenge, Buffer.alloc(4), avPairs(pairs), Buffer.alloc(4)]);
    const proof = hmac('md5', v2Hash, chal.challenge, temp);
    nt = Buffer.concat([proof, temp]);
    lm = timestamp ? Buffer.alloc(24) : Buffer.concat([hmac('md5', v2Hash, chal.challenge, clientChallenge), clientChallenge]);
    const baseKey = hmac('md5', v2Hash, proof);
    if (flags & F.KEY_EXCH) {
      sessionKey = crypto.randomBytes(16);
      encKey = rc4(baseKey, sessionKey);
    } else sessionKey = baseKey;
  }
  const payload = [lm, nt, u16(dom), u16(user), u16(workstation), encKey];
  const head = Buffer.alloc(88);
  SIG.copy(head, 0);
  head.writeUInt32LE(3, 8);
  let off = 88;
  [12, 20, 28, 36, 44, 52].forEach((pos, i) => {
    head.writeUInt16LE(payload[i].length, pos); head.writeUInt16LE(payload[i].length, pos + 2); head.writeUInt32LE(off, pos + 4);
    off += payload[i].length;
  });
  head.writeUInt32LE(flags, 60);
  VERSION.copy(head, 64);
  const message = Buffer.concat([head, ...payload]);
  if (!anonymous && timestamp) hmac('md5', sessionKey, neg, chal.raw, message).copy(message, 72); // MIC
  return { message, sessionKey, anonymous, flags };
}

// ------------------------------------------------------------------ SPNEGO (DER)
const NTLMSSP_OID = Buffer.from([0x06, 0x0a, 0x2b, 0x06, 0x01, 0x04, 0x01, 0x82, 0x37, 0x02, 0x02, 0x0a]);
const SPNEGO_OID = Buffer.from([0x06, 0x06, 0x2b, 0x06, 0x01, 0x05, 0x05, 0x02]);

function der(tag, ...content) {
  const body = Buffer.concat(content);
  const n = body.length;
  const len = n < 0x80 ? Buffer.from([n]) : n < 0x100 ? Buffer.from([0x81, n]) : n < 0x10000 ? Buffer.from([0x82, n >> 8, n & 255]) : Buffer.from([0x83, n >> 16, (n >> 8) & 255, n & 255]);
  return Buffer.concat([Buffer.from([tag]), len, body]);
}

const MECH_TYPES = der(0x30, NTLMSSP_OID);

function spnegoInit(ntlmToken) {
  return der(0x60, SPNEGO_OID, der(0xa0, der(0x30, der(0xa0, MECH_TYPES), der(0xa2, der(0x04, ntlmToken)))));
}

/** Antwort mit NTLM-Token und – wenn vorhanden – mechListMIC (Samba/Windows verlangen sie, sobald NTLM eine MIC trägt) */
function spnegoResponse(ntlmToken, mic) {
  return der(0xa1, der(0x30, der(0xa2, der(0x04, ntlmToken)), ...(mic ? [der(0xa3, der(0x04, mic))] : [])));
}

/**
 * mechListMIC: NTLM-Signatur (Sequenznummer 0) über die angebotene Mechanismenliste – MS-NLMP 3.4.4.2 mit
 * erweiterter Sitzungssicherheit und Schlüsselaustausch
 */
function mechListMic(sessionKey, flags) {
  const md5 = (...p) => { const h = crypto.createHash('md5'); for (const x of p) h.update(x); return h.digest(); };
  const signKey = md5(sessionKey, Buffer.from('session key to client-to-server signing key magic constant\0', 'latin1'));
  const sealKey = md5(sessionKey, Buffer.from('session key to client-to-server sealing key magic constant\0', 'latin1'));
  const seq = Buffer.alloc(4);
  let checksum = hmac('md5', signKey, seq, MECH_TYPES).subarray(0, 8);
  if (flags & F.KEY_EXCH) checksum = rc4(sealKey, checksum);
  const v = Buffer.from([1, 0, 0, 0]);
  return Buffer.concat([v, checksum, seq]);
}

function readDer(b, off) {
  const tag = b[off]; let len = b[off + 1]; let p = off + 2;
  if (len & 0x80) { const n = len & 0x7f; len = 0; for (let i = 0; i < n; i++) len = len * 256 + b[p + i]; p += n; }
  if (p + len > b.length) throw new Error('SPNEGO: ungültige Antwort');
  return { tag, start: p, end: p + len };
}

/** NTLM-Token aus der SPNEGO-Antwort des Servers holen (auch rohes NTLMSSP wird akzeptiert) */
function spnegoToken(b) {
  if (!b || !b.length) return null;
  if (b.subarray(0, 8).equals(SIG)) return b;
  const walk = (start, end) => {
    for (let o = start; o < end;) {
      const e = readDer(b, o);
      if (e.tag === 0x04 && b.subarray(e.start, e.start + 8).equals(SIG)) return b.subarray(e.start, e.end);
      if (e.tag & 0x20) { const r = walk(e.start, e.end); if (r) return r; }
      o = e.end;
    }
    return null;
  };
  return walk(0, b.length);
}

/** Zustand der SPNEGO-Antwort (0 = fertig, 1 = weiter, 2 = abgelehnt) */
function spnegoState(b) {
  try {
    const top = readDer(b, 0);
    if (top.tag !== 0xa1) return -1;
    const seq = readDer(b, top.start);
    for (let o = seq.start; o < seq.end;) {
      const e = readDer(b, o);
      if (e.tag === 0xa0) { const en = readDer(b, e.start); return b[en.start]; }
      o = e.end;
    }
  } catch (_) { /* egal */ }
  return -1;
}

module.exports = { F, AV, negotiateMessage, parseChallenge, authenticateMessage, spnegoInit, spnegoResponse, spnegoToken, spnegoState, mechListMic };
