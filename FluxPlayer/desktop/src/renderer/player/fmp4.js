'use strict';
// Kleiner Muxer für fragmentiertes MP4 (H.264, nur Bild): Init-Segment aus dem avcC des Encoders,
// danach je Bild ein Fragment (moof + mdat). Für MediaSource – so läuft live erzeugtes Video
// durch das normale Video-Element (Hardware-Dekodierung, Overlay, NVIDIA RTX Video).
(function (root) {
  const TIMESCALE = 90000;

  function u32(n) { return [(n >>> 24) & 255, (n >>> 16) & 255, (n >>> 8) & 255, n & 255]; }
  function u16(n) { return [(n >>> 8) & 255, n & 255]; }
  function u64(n) { const hi = Math.floor(n / 0x100000000); return [...u32(hi), ...u32(n >>> 0)]; }
  function str(s) { return Array.from(s, (c) => c.charCodeAt(0)); }

  /** Box: Größe + Typ + Inhalt (Zahlen-Arrays oder Uint8Arrays) */
  function box(type, ...parts) {
    let len = 8;
    for (const p of parts) len += p.length;
    const out = new Uint8Array(len);
    out.set(u32(len), 0);
    out.set(str(type), 4);
    let o = 8;
    for (const p of parts) { out.set(p, o); o += p.length; }
    return out;
  }
  const full = (type, version, flags, ...parts) => box(type, [version, (flags >>> 16) & 255, (flags >>> 8) & 255, flags & 255], ...parts);
  const MATRIX = [...u32(0x10000), ...u32(0), ...u32(0), ...u32(0), ...u32(0x10000), ...u32(0), ...u32(0), ...u32(0), ...u32(0x40000000)];

  /** Init-Segment. avcC: decoderConfig.description des VideoEncoders (avc.format = 'avc'). */
  function initSegment({ width, height, avcC }) {
    const desc = avcC instanceof Uint8Array ? avcC : new Uint8Array(avcC.buffer ? avcC.buffer.slice(avcC.byteOffset, avcC.byteOffset + avcC.byteLength) : avcC);
    const ftyp = box('ftyp', str('isom'), u32(512), str('isom'), str('iso5'), str('avc1'), str('mp41'));
    const mvhd = full('mvhd', 0, 0, u32(0), u32(0), u32(TIMESCALE), u32(0), u32(0x10000), u16(0x100), new Array(10).fill(0), MATRIX, new Array(24).fill(0), u32(2));
    const tkhd = full('tkhd', 0, 3, u32(0), u32(0), u32(1), u32(0), u32(0), new Array(8).fill(0), u16(0), u16(0), u16(0), u16(0), MATRIX, u32(width << 16), u32(height << 16));
    const mdhd = full('mdhd', 0, 0, u32(0), u32(0), u32(TIMESCALE), u32(0), u16(0x55c4), u16(0));
    const hdlr = full('hdlr', 0, 0, u32(0), str('vide'), new Array(12).fill(0), str('FluxPlayer\0'));
    const vmhd = full('vmhd', 0, 1, u16(0), u16(0), u16(0), u16(0));
    const dinf = box('dinf', full('dref', 0, 0, u32(1), full('url ', 0, 1)));
    const avc1 = box('avc1', new Array(6).fill(0), u16(1), new Array(16).fill(0), u16(width), u16(height), u32(0x480000), u32(0x480000), u32(0), u16(1),
      new Array(32).fill(0), u16(0x18), u16(0xffff), box('avcC', desc));
    const stbl = box('stbl', full('stsd', 0, 0, u32(1), avc1), full('stts', 0, 0, u32(0)), full('stsc', 0, 0, u32(0)), full('stsz', 0, 0, u32(0), u32(0)), full('stco', 0, 0, u32(0)));
    const trak = box('trak', tkhd, box('mdia', mdhd, hdlr, box('minf', vmhd, dinf, stbl)));
    const mvex = box('mvex', full('trex', 0, 0, u32(1), u32(1), u32(0), u32(0), u32(0)));
    const moov = box('moov', mvhd, trak, mvex);
    const out = new Uint8Array(ftyp.length + moov.length);
    out.set(ftyp, 0); out.set(moov, ftyp.length);
    return out;
  }

  /**
   * Ein Bild als Fragment. time/duration in Mikrosekunden, data: H.264 im AVCC-Format (Längen-Präfixe).
   */
  function fragment({ seq, time, duration, key, data }) {
    const t = Math.round(time * TIMESCALE / 1e6);
    const d = Math.max(1, Math.round(duration * TIMESCALE / 1e6));
    const flags = key ? 0x02000000 : 0x01010000;
    const build = (offset) => box('moof', full('mfhd', 0, 0, u32(seq)),
      box('traf', full('tfhd', 0, 0x020000, u32(1)), full('tfdt', 1, 0, u64(t)), full('trun', 0, 0x000701, u32(1), u32(offset), u32(d), u32(data.length), u32(flags))));
    const moofLen = build(0).length;
    const moof = build(moofLen + 8);
    const mdat = box('mdat', data);
    const out = new Uint8Array(moof.length + mdat.length);
    out.set(moof, 0); out.set(mdat, moof.length);
    return out;
  }

  /** Boxen der obersten Ebene auflisten (für Tests) */
  function boxes(buf, start = 0, end = buf.length) {
    const out = [];
    for (let o = start; o + 8 <= end;) {
      const len = ((buf[o] << 24) | (buf[o + 1] << 16) | (buf[o + 2] << 8) | buf[o + 3]) >>> 0;
      if (len < 8 || o + len > end) break;
      out.push({ type: String.fromCharCode(buf[o + 4], buf[o + 5], buf[o + 6], buf[o + 7]), start: o, size: len });
      o += len;
    }
    return out;
  }

  const api = { TIMESCALE, initSegment, fragment, boxes };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.FMP4 = api;
})(typeof self !== 'undefined' ? self : this);
