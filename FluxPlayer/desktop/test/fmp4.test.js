'use strict';
// fMP4-Muxer (für „RTX Video + Frame-Generierung“): Init-Segment + ein Fragment je Bild.
// Gegenprobe mit ffprobe: echtes H.264 (von FFmpeg kodiert) wird hineingepackt und muss sich vollständig lesen lassen.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');
const FMP4 = require('../src/renderer/player/fmp4');

const tool = (n) => { try { execFileSync(n, ['-version'], { stdio: 'ignore' }); return n; } catch (_) { return null; } };
const FF = process.env.FLUX_FFMPEG || tool('ffmpeg');
const FP = process.env.FLUX_FFPROBE || tool('ffprobe');

/** Annex-B-Strom in NAL-Einheiten zerlegen */
function nals(buf) {
  const starts = [];
  for (let i = 0; i + 3 < buf.length; i++) {
    if (buf[i] === 0 && buf[i + 1] === 0 && (buf[i + 2] === 1 || (buf[i + 2] === 0 && buf[i + 3] === 1))) {
      const len = buf[i + 2] === 1 ? 3 : 4;
      starts.push([i, i + len]);
      i += len - 1;
    }
  }
  return starts.map(([s, d], k) => buf.subarray(d, k + 1 < starts.length ? starts[k + 1][0] : buf.length));
}

test('fMP4: Boxen und Fragment-Aufbau', () => {
  const init = FMP4.initSegment({ width: 320, height: 180, avcC: new Uint8Array([1, 0x64, 0, 0x1f, 0xff, 0xe0, 0]) });
  assert.deepEqual(FMP4.boxes(init).map((b) => b.type), ['ftyp', 'moov']);
  const f = FMP4.fragment({ seq: 3, time: 1e6, duration: 1e6 / 120, key: true, data: new Uint8Array([0, 0, 0, 2, 0x65, 0x88]) });
  const top = FMP4.boxes(f);
  assert.deepEqual(top.map((b) => b.type), ['moof', 'mdat']);
  // trun-Datenoffset zeigt genau auf den Inhalt von mdat
  const moof = f.subarray(0, top[0].size);
  const i = Buffer.from(moof).indexOf('trun');
  const off = Buffer.from(moof).readUInt32BE(i + 12);
  assert.equal(off, top[0].size + 8);
  assert.deepEqual(Array.from(f.subarray(off)), [0, 0, 0, 2, 0x65, 0x88]);
  // tfdt in 90-kHz-Einheiten
  const t = Buffer.from(moof).indexOf('tfdt');
  assert.equal(Buffer.from(moof).readUInt32BE(t + 12), 90000);
});

test('fMP4: echtes H.264 lässt sich lesen', { skip: !(FF && FP) && 'ffmpeg/ffprobe fehlen' }, () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-fmp4-'));
  try {
    const raw = path.join(dir, 'a.h264');
    execFileSync(FF, ['-v', 'error', '-f', 'lavfi', '-i', 'testsrc2=size=320x180:rate=30', '-frames:v', '20', '-c:v', 'libx264', '-bf', '0', '-g', '10', '-pix_fmt', 'yuv420p', '-f', 'h264', raw]);
    const units = nals(fs.readFileSync(raw));
    const sps = units.find((n) => (n[0] & 31) === 7);
    const pps = units.find((n) => (n[0] & 31) === 8);
    const avcC = new Uint8Array([1, sps[1], sps[2], sps[3], 0xff, 0xe1, sps.length >> 8, sps.length & 255, ...sps, 1, pps.length >> 8, pps.length & 255, ...pps]);
    // Bilder: je Slice-NAL (1 oder 5) ein Sample im AVCC-Format
    const frames = [];
    for (const n of units) {
      const type = n[0] & 31;
      if (type !== 1 && type !== 5) continue;
      const d = new Uint8Array(4 + n.length);
      d.set([n.length >>> 24, (n.length >>> 16) & 255, (n.length >>> 8) & 255, n.length & 255]); d.set(n, 4);
      frames.push({ key: type === 5, data: d });
    }
    assert.equal(frames.length, 20);
    const parts = [FMP4.initSegment({ width: 320, height: 180, avcC })];
    frames.forEach((f, k) => parts.push(FMP4.fragment({ seq: k + 1, time: k * 1e6 / 30, duration: 1e6 / 30, key: f.key, data: f.data })));
    const out = path.join(dir, 'a.mp4');
    fs.writeFileSync(out, Buffer.concat(parts.map((p) => Buffer.from(p))));
    const probe = JSON.parse(execFileSync(FP, ['-v', 'error', '-count_frames', '-show_streams', '-show_format', '-of', 'json', out]).toString());
    const v = probe.streams[0];
    assert.equal(v.codec_name, 'h264');
    assert.equal(+v.width, 320);
    assert.equal(+v.nb_read_frames, 20);
    assert.ok(Math.abs(+probe.format.duration - 20 / 30) < 0.05, 'Dauer ' + probe.format.duration);
  } finally { fs.rmSync(dir, { recursive: true, force: true }); }
});
