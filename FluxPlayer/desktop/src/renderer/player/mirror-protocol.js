// FluxLink-Spiegelung: Paketformat (siehe docs/FluxLink.md). Läuft im Hauptprozess (Node) und in der Oberfläche.
(function (root) {
  'use strict';

  const MAGIC = [0x46, 0x4c, 0x58, 0x4d]; // "FLXM"
  const VERSION = 1;
  const HEADER = 13; // Typ + Länge + Zeitstempel
  const MAX_PACKET = 16 * 1024 * 1024;

  function header() { return new Uint8Array([...MAGIC, VERSION]); }

  /** Paket bauen: type = 'C' | 'V' | 'A' | 'E', ts in Mikrosekunden, payload Uint8Array. */
  function packet(type, ts, payload) {
    const data = payload || new Uint8Array(0);
    const out = new Uint8Array(HEADER + data.length);
    const dv = new DataView(out.buffer);
    out[0] = type.charCodeAt(0);
    dv.setUint32(1, data.length);
    const t = Math.max(0, Math.floor(ts || 0));
    dv.setUint32(5, Math.floor(t / 4294967296));
    dv.setUint32(9, t >>> 0);
    out.set(data, HEADER);
    return out;
  }

  function configPacket(cfg, ts) { return packet('C', ts, new TextEncoder().encode(JSON.stringify(cfg))); }
  function videoPacket(ts, key, frame) {
    const p = new Uint8Array(frame.length + 1);
    p[0] = key ? 1 : 0;
    p.set(frame, 1);
    return packet('V', ts, p);
  }

  /** Liest einen Datenstrom stückweise und liefert vollständige Pakete. */
  class MirrorParser {
    constructor() { this.buf = new Uint8Array(0); this.ok = false; }
    push(chunk) {
      const c = chunk instanceof Uint8Array ? chunk : new Uint8Array(chunk);
      const merged = new Uint8Array(this.buf.length + c.length);
      merged.set(this.buf, 0);
      merged.set(c, this.buf.length);
      let pos = 0;
      const out = [];
      if (!this.ok) {
        if (merged.length < 5) { this.buf = merged; return out; }
        for (let i = 0; i < 4; i++) if (merged[i] !== MAGIC[i]) throw new Error('Kein FluxLink-Spiegelstrom');
        if (merged[4] !== VERSION) throw new Error('Spiegel-Version ' + merged[4] + ' wird nicht unterstützt');
        this.ok = true;
        pos = 5;
      }
      const dv = new DataView(merged.buffer, merged.byteOffset, merged.byteLength);
      while (merged.length - pos >= HEADER) {
        const len = dv.getUint32(pos + 1);
        if (len > MAX_PACKET) throw new Error('Paket zu groß');
        if (merged.length - pos < HEADER + len) break;
        const type = String.fromCharCode(merged[pos]);
        const ts = dv.getUint32(pos + 5) * 4294967296 + dv.getUint32(pos + 9);
        const data = merged.slice(pos + HEADER, pos + HEADER + len);
        const p = { type, ts, data };
        if (type === 'C') p.config = JSON.parse(new TextDecoder().decode(data));
        if (type === 'V') { p.key = (data[0] & 1) === 1; p.frame = data.subarray(1); }
        out.push(p);
        pos += HEADER + len;
      }
      this.buf = merged.slice(pos);
      return out;
    }
  }

  /** H.264-Codec-Kennung für WebCodecs aus dem SPS eines Annex-B-Schlüsselbilds (z. B. avc1.640028). */
  function avcCodecString(frame) {
    for (let i = 0; i + 4 < frame.length; i++) {
      const three = frame[i] === 0 && frame[i + 1] === 0 && frame[i + 2] === 1;
      if (!three) continue;
      const nal = frame[i + 3];
      if ((nal & 0x1f) === 7 && i + 6 < frame.length) {
        const hex = (b) => b.toString(16).padStart(2, '0').toUpperCase();
        return 'avc1.' + hex(frame[i + 4]) + hex(frame[i + 5]) + hex(frame[i + 6]);
      }
    }
    return 'avc1.42E01F';
  }

  const api = { MAGIC, VERSION, header, packet, configPacket, videoPacket, MirrorParser, avcCodecString };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.MirrorProtocol = api;
})(typeof self !== 'undefined' ? self : this);
