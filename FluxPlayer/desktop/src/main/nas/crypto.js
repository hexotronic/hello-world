'use strict';
// Krypto-Bausteine für SMB/NTLM, die nicht überall eingebaut sind: Node (OpenSSL 3) kennt kein MD4/RC4 mehr,
// Electron (BoringSSL) kein AES-CCM. Alles hier läuft deshalb auf AES-ECB/CTR/CBC, HMAC und SHA aus „crypto“.
const crypto = require('crypto');

/** MD4 (RFC 1320) – nur für den NT-Hash des Passworts */
function md4(input) {
  const msg = Buffer.from(input);
  const len = msg.length;
  const padLen = ((len + 8) >> 6) * 64 + 64;
  const buf = Buffer.alloc(padLen);
  msg.copy(buf);
  buf[len] = 0x80;
  buf.writeUInt32LE((len * 8) >>> 0, padLen - 8);
  buf.writeUInt32LE(Math.floor(len / 0x20000000), padLen - 4);
  let a = 0x67452301; let b = 0xefcdab89; let c = 0x98badcfe; let d = 0x10325476;
  const rotl = (x, n) => (x << n) | (x >>> (32 - n));
  const F = (x, y, z) => (x & y) | (~x & z);
  const G = (x, y, z) => (x & y) | (x & z) | (y & z);
  const H = (x, y, z) => x ^ y ^ z;
  const X = new Array(16);
  for (let off = 0; off < padLen; off += 64) {
    for (let i = 0; i < 16; i++) X[i] = buf.readUInt32LE(off + i * 4);
    const aa = a; const bb = b; const cc = c; const dd = d;
    const r1 = (p, q, r, s, k, sh) => rotl((p + F(q, r, s) + X[k]) | 0, sh);
    const r2 = (p, q, r, s, k, sh) => rotl((p + G(q, r, s) + X[k] + 0x5a827999) | 0, sh);
    const r3 = (p, q, r, s, k, sh) => rotl((p + H(q, r, s) + X[k] + 0x6ed9eba1) | 0, sh);
    for (const k of [0, 4, 8, 12]) {
      a = r1(a, b, c, d, k, 3); d = r1(d, a, b, c, k + 1, 7); c = r1(c, d, a, b, k + 2, 11); b = r1(b, c, d, a, k + 3, 19);
    }
    for (const k of [0, 1, 2, 3]) {
      a = r2(a, b, c, d, k, 3); d = r2(d, a, b, c, k + 4, 5); c = r2(c, d, a, b, k + 8, 9); b = r2(b, c, d, a, k + 12, 13);
    }
    for (const k of [0, 2, 1, 3]) {
      a = r3(a, b, c, d, k, 3); d = r3(d, a, b, c, k + 8, 9); c = r3(c, d, a, b, k + 4, 11); b = r3(b, c, d, a, k + 12, 15);
    }
    a = (a + aa) | 0; b = (b + bb) | 0; c = (c + cc) | 0; d = (d + dd) | 0;
  }
  const out = Buffer.alloc(16);
  out.writeInt32LE(a, 0); out.writeInt32LE(b, 4); out.writeInt32LE(c, 8); out.writeInt32LE(d, 12);
  return out;
}

/** RC4 – nur für den ausgetauschten NTLM-Sitzungsschlüssel (16 Byte) */
function rc4(key, data) {
  const s = new Uint8Array(256);
  for (let i = 0; i < 256; i++) s[i] = i;
  for (let i = 0, j = 0; i < 256; i++) {
    j = (j + s[i] + key[i % key.length]) & 255;
    const t = s[i]; s[i] = s[j]; s[j] = t;
  }
  const out = Buffer.alloc(data.length);
  for (let n = 0, i = 0, j = 0; n < data.length; n++) {
    i = (i + 1) & 255; j = (j + s[i]) & 255;
    const t = s[i]; s[i] = s[j]; s[j] = t;
    out[n] = data[n] ^ s[(s[i] + s[j]) & 255];
  }
  return out;
}

const hmac = (alg, key, ...parts) => { const h = crypto.createHmac(alg, key); for (const p of parts) h.update(p); return h.digest(); };

function aesEcb(key, block) {
  const c = crypto.createCipheriv(`aes-${key.length * 8}-ecb`, key, null);
  c.setAutoPadding(false);
  return Buffer.concat([c.update(block), c.final()]);
}

/** AES-CMAC (RFC 4493) – SMB-3-Signatur */
function cmac(key, msg) {
  const L = aesEcb(key, Buffer.alloc(16));
  const dbl = (x) => {
    const o = Buffer.alloc(16);
    for (let i = 0; i < 16; i++) o[i] = ((x[i] << 1) | (i < 15 ? x[i + 1] >> 7 : 0)) & 255;
    if (x[0] & 0x80) o[15] ^= 0x87;
    return o;
  };
  const k1 = dbl(L); const k2 = dbl(k1);
  const n = Math.max(1, Math.ceil(msg.length / 16));
  const complete = msg.length > 0 && msg.length % 16 === 0;
  const last = Buffer.alloc(16);
  if (complete) { for (let i = 0; i < 16; i++) last[i] = msg[(n - 1) * 16 + i] ^ k1[i]; } else {
    const rest = msg.subarray((n - 1) * 16);
    rest.copy(last); last[rest.length] = 0x80;
    for (let i = 0; i < 16; i++) last[i] ^= k2[i];
  }
  // CBC-MAC über alle Blöcke: aes-cbc mit IV 0 und letzter Block = Ergebnis
  const body = Buffer.concat([msg.subarray(0, (n - 1) * 16), last]);
  const c = crypto.createCipheriv(`aes-${key.length * 8}-cbc`, key, Buffer.alloc(16));
  c.setAutoPadding(false);
  const enc = Buffer.concat([c.update(body), c.final()]);
  return enc.subarray(enc.length - 16);
}

/** SP800-108 KDF im Zählermodus mit HMAC-SHA256 (SMB 3.x Schlüsselableitung) */
function kdf(ki, label, context, bits = 128) {
  const i = Buffer.alloc(4); i.writeUInt32BE(1);
  const l = Buffer.alloc(4); l.writeUInt32BE(bits);
  return hmac('sha256', ki, i, label, Buffer.alloc(1), context, l).subarray(0, bits / 8);
}

let nativeCcm = null;
function hasNativeCcm() {
  if (nativeCcm === null) {
    try { crypto.createCipheriv('aes-128-ccm', Buffer.alloc(16), Buffer.alloc(11), { authTagLength: 16 }); nativeCcm = true; } catch (_) { nativeCcm = false; }
  }
  return nativeCcm;
}

/** AES-CCM (RFC 3610, M=16, Nonce 11 Byte → L=4) aus AES-CTR + CBC-MAC – Electron bringt CCM nicht mit */
function ccmParts(key, nonce, aad, data) {
  const L = 15 - nonce.length;
  // CBC-MAC: B0 | Länge(AAD) | AAD | Daten (je auf 16 Byte aufgefüllt)
  const b0 = Buffer.alloc(16);
  b0[0] = (aad.length ? 0x40 : 0) | (((16 - 2) / 2) << 3) | (L - 1);
  nonce.copy(b0, 1);
  for (let i = 0, n = data.length; i < L; i++, n = Math.floor(n / 256)) b0[15 - i] = n & 255;
  const pad = (b) => (b.length % 16 ? Buffer.concat([b, Buffer.alloc(16 - (b.length % 16))]) : b);
  let a = Buffer.alloc(0);
  if (aad.length) {
    const hdr = Buffer.alloc(2); hdr.writeUInt16BE(aad.length); // AAD < 65280 Byte
    a = pad(Buffer.concat([hdr, aad]));
  }
  const macIn = Buffer.concat([b0, a, pad(data)]);
  const c = crypto.createCipheriv(`aes-${key.length * 8}-cbc`, key, Buffer.alloc(16));
  c.setAutoPadding(false);
  const mac = Buffer.concat([c.update(macIn), c.final()]).subarray(macIn.length - 16);
  // CTR ab Zähler 1 für die Daten, Zähler 0 verschlüsselt das Tag
  const ctr0 = Buffer.alloc(16);
  ctr0[0] = L - 1;
  nonce.copy(ctr0, 1);
  const ctr1 = Buffer.from(ctr0); ctr1[15] = 1;
  const xor = (iv, buf) => { const x = crypto.createCipheriv(`aes-${key.length * 8}-ctr`, key, iv); return Buffer.concat([x.update(buf), x.final()]); };
  return { mac, ctr0, ctr1, xor };
}

function ccmEncrypt(key, nonce, aad, plain) {
  if (hasNativeCcm()) {
    const c = crypto.createCipheriv(`aes-${key.length * 8}-ccm`, key, nonce, { authTagLength: 16 });
    c.setAAD(aad, { plaintextLength: plain.length });
    const enc = Buffer.concat([c.update(plain), c.final()]);
    return { enc, tag: c.getAuthTag() };
  }
  const p = ccmParts(key, nonce, aad, plain);
  return { enc: p.xor(p.ctr1, plain), tag: p.xor(p.ctr0, p.mac) };
}

function ccmDecrypt(key, nonce, aad, enc, tag) {
  if (hasNativeCcm()) {
    const d = crypto.createDecipheriv(`aes-${key.length * 8}-ccm`, key, nonce, { authTagLength: 16 });
    d.setAuthTag(tag);
    d.setAAD(aad, { plaintextLength: enc.length });
    return Buffer.concat([d.update(enc), d.final()]);
  }
  const ctr1 = Buffer.alloc(16); ctr1[0] = 15 - nonce.length - 1; nonce.copy(ctr1, 1); ctr1[15] = 1;
  const x = crypto.createCipheriv(`aes-${key.length * 8}-ctr`, key, ctr1);
  const plain = Buffer.concat([x.update(enc), x.final()]);
  const p = ccmParts(key, nonce, aad, plain);
  if (!crypto.timingSafeEqual(p.xor(p.ctr0, p.mac), tag)) throw new Error('Entschlüsselung fehlgeschlagen (Prüfsumme)');
  return plain;
}

function gcmEncrypt(key, nonce, aad, plain) {
  const c = crypto.createCipheriv(`aes-${key.length * 8}-gcm`, key, nonce, { authTagLength: 16 });
  c.setAAD(aad);
  const enc = Buffer.concat([c.update(plain), c.final()]);
  return { enc, tag: c.getAuthTag() };
}

function gcmDecrypt(key, nonce, aad, enc, tag) {
  const d = crypto.createDecipheriv(`aes-${key.length * 8}-gcm`, key, nonce, { authTagLength: 16 });
  d.setAuthTag(tag);
  d.setAAD(aad);
  return Buffer.concat([d.update(enc), d.final()]);
}

module.exports = { md4, rc4, hmac, cmac, kdf, ccmEncrypt, ccmDecrypt, gcmEncrypt, gcmDecrypt, hasNativeCcm, _setNativeCcm: (v) => { nativeCcm = v; } };
