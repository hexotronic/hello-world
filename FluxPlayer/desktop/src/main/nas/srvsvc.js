'use strict';
// Freigaben eines SMB-Servers auflisten: DCE/RPC über die benannte Pipe „srvsvc“, Aufruf NetrShareEnum (Level 1).
// Gleiche Methode wie Windows-Explorer („\\NAS“ öffnen) und smbclient -L.

const SRVSVC = { uuid: '4b324fc8-1670-01d3-1278-5a47bf6ee188', ver: 3 };
const NDR = { uuid: '8a885d04-1ceb-11c9-9fe8-08002b104860', ver: 2 };
const PT = { REQUEST: 0, RESPONSE: 2, FAULT: 3, BIND: 11, BIND_ACK: 12, BIND_NAK: 13 };
const FIRST = 1; const LAST = 2;

function uuidBytes(s) {
  const h = s.replace(/-/g, '');
  const b = Buffer.from(h, 'hex');
  // die ersten drei Felder stehen in Little Endian
  b.subarray(0, 4).reverse(); b.subarray(4, 6).reverse(); b.subarray(6, 8).reverse();
  return b;
}

function header(type, callId, body) {
  const h = Buffer.alloc(16);
  h[0] = 5; h[1] = 0; h[2] = type; h[3] = FIRST | LAST;
  h[4] = 0x10; // Little Endian, ASCII, IEEE
  h.writeUInt16LE(16 + body.length, 8);
  h.writeUInt32LE(callId, 12);
  return Buffer.concat([h, body]);
}

function bind(callId) {
  const b = Buffer.alloc(56);
  b.writeUInt16LE(4280, 0); b.writeUInt16LE(4280, 2);
  b[8] = 1; // ein Kontext
  b.writeUInt16LE(0, 12); b[14] = 1;
  uuidBytes(SRVSVC.uuid).copy(b, 16); b.writeUInt16LE(SRVSVC.ver, 32); b.writeUInt16LE(0, 34);
  uuidBytes(NDR.uuid).copy(b, 36); b.writeUInt32LE(NDR.ver, 52);
  return header(PT.BIND, callId, b);
}

/** NDR-Schreiber mit Ausrichtung */
class W {
  constructor() { this.parts = []; this.len = 0; }
  push(b) { this.parts.push(b); this.len += b.length; }
  align(n) { const p = (n - (this.len % n)) % n; if (p) this.push(Buffer.alloc(p)); }
  u32(v) { this.align(4); const b = Buffer.alloc(4); b.writeUInt32LE(v >>> 0); this.push(b); }
  wstr(s) {
    const t = Buffer.from(s + '\0', 'utf16le');
    const n = t.length / 2;
    this.u32(n); this.u32(0); this.u32(n); this.push(t);
  }
  buf() { return Buffer.concat(this.parts); }
}

function netShareEnum(callId, host) {
  const w = new W();
  w.u32(0x00020000); w.wstr('\\\\' + host); // ServerName (unique-Zeiger)
  w.u32(1); w.u32(1); w.u32(0x00020004); // InfoStruct: Level 1, Union-Schalter 1, Zeiger auf Container
  w.u32(0); w.u32(0); // Container: 0 Einträge, Buffer = NULL
  w.u32(0xffffffff); // PreferedMaximumLength
  w.u32(0x00020008); w.u32(0); // ResumeHandle
  const stub = w.buf();
  const req = Buffer.alloc(8);
  req.writeUInt32LE(stub.length, 0); // alloc_hint
  req.writeUInt16LE(0, 4); // Kontext
  req.writeUInt16LE(15, 6); // opnum NetrShareEnum
  return header(PT.REQUEST, callId, Buffer.concat([req, stub]));
}

/** Fragmente einer Antwort zerlegen; null, solange das letzte Fragment noch fehlt */
function fragments(buf) {
  const out = [];
  for (let o = 0; o + 16 <= buf.length;) {
    const len = buf.readUInt16LE(o + 8);
    if (len < 16 || o + len > buf.length) return null;
    const last = buf[o + 3] & LAST;
    out.push(buf.subarray(o, o + len));
    o += len;
    if (last && o === buf.length) return out;
  }
  return null;
}

const complete = (buf) => fragments(buf) !== null;

function checkBindAck(buf) {
  const f = fragments(buf);
  if (!f || f[0][2] !== PT.BIND_ACK) throw new Error('Freigabenliste: Dienst „srvsvc“ abgelehnt');
  // Ergebnisliste hinter der sekundären Adresse: Anzahl, dann je Ergebnis (2 Byte), Grund (2 Byte), Syntax (20 Byte)
  const b = f[0];
  const secLen = b.readUInt16LE(24);
  let o = 26 + secLen; o += (4 - (o % 4)) % 4;
  if (b[o] < 1 || b.readUInt16LE(o + 4) !== 0) throw new Error('Freigabenliste: Protokoll nicht akzeptiert');
}

function stub(buf) {
  const f = fragments(buf);
  if (!f) throw new Error('Freigabenliste: unvollständige Antwort');
  const parts = [];
  for (const p of f) {
    if (p[2] === PT.FAULT) throw new Error('Freigabenliste: Fehler 0x' + p.readUInt32LE(24).toString(16));
    if (p[2] !== PT.RESPONSE) throw new Error('Freigabenliste: unerwartete Antwort');
    const authLen = p.readUInt16LE(10);
    parts.push(p.subarray(24, p.length - (authLen ? authLen + 8 : 0)));
  }
  return Buffer.concat(parts);
}

/** NDR-Leser */
class R {
  constructor(b) { this.b = b; this.o = 0; }
  align(n) { this.o += (n - (this.o % n)) % n; }
  u32() { this.align(4); if (this.o + 4 > this.b.length) throw new Error('Freigabenliste: Antwort zu kurz'); const v = this.b.readUInt32LE(this.o); this.o += 4; return v; }
  wstr() {
    this.u32(); this.u32(); const n = this.u32();
    const s = this.b.subarray(this.o, this.o + n * 2).toString('utf16le').replace(/\0+$/, '');
    this.o += n * 2;
    return s;
  }
}

function parseShareEnum(buf) {
  const r = new R(stub(buf));
  r.u32(); r.u32(); // Level, Schalter
  if (!r.u32()) return []; // Container-Zeiger
  const count = r.u32();
  if (!r.u32()) return []; // Buffer-Zeiger
  const max = r.u32();
  const entries = [];
  for (let i = 0; i < Math.min(count, max); i++) entries.push({ namePtr: r.u32(), type: r.u32(), commentPtr: r.u32() });
  for (const e of entries) {
    e.name = e.namePtr ? r.wstr() : '';
    e.comment = e.commentPtr ? r.wstr() : '';
  }
  r.u32(); // TotalEntries
  if (r.u32()) r.u32(); // ResumeHandle
  const err = r.u32();
  if (err) throw new Error('Freigabenliste: Fehler ' + err);
  return entries.map((e) => ({ name: e.name, type: e.type, comment: e.comment }));
}

module.exports = { bind, netShareEnum, checkBindAck, parseShareEnum, complete, fragments, uuidBytes };
