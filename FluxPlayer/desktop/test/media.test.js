'use strict';
// Kompatibilitätsmodus: Entscheidung (direkt/umverpacken/umrechnen), ZIP-Entpacker, FFmpeg-Stream ab beliebiger Stelle.
// Der Stream-Teil braucht ffmpeg/ffprobe im PATH (oder FLUX_FFMPEG) und wird sonst übersprungen.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync, spawnSync } = require('child_process');
const TP = require('../src/renderer/player/transcode-plan');
const zip = require('../src/main/media/zip');
const { MediaTool, locate, parseProbe, streamArgs, fieldParity, parseIdet, interlaceVerdict, mayBeInterlaced } = require('../src/main/media/ffmpeg');

test('Entscheidung: direkt, umverpacken oder umrechnen', () => {
  const h264 = { codec: 'h264', profile: 'High', level: 41, pixFmt: 'yuv420p' };
  assert.equal(TP.plan(null, 'a.mp4').mode, 'native');
  assert.equal(TP.plan(null, 'a.avi').mode, 'needs-ffmpeg', 'ohne FFmpeg: AVI braucht FFmpeg');
  assert.equal(TP.plan({ video: h264, audio: { codec: 'aac' } }, 'a.mp4').mode, 'native');
  const ac3 = TP.plan({ video: h264, audio: { codec: 'ac3' } }, 'film.mkv');
  assert.deepEqual([ac3.mode, ac3.videoCopy, ac3.audio], ['remux', true, true], 'AC3-Ton: Video bleibt, Ton -> AAC');
  assert.equal(ac3.mime, 'video/mp4; codecs="avc1.640029, mp4a.40.2"');
  const xvid = TP.plan({ video: { codec: 'mpeg4', profile: 'Advanced Simple Profile' }, audio: { codec: 'mp3' } }, 'alt.avi');
  assert.deepEqual([xvid.mode, xvid.videoCopy], ['transcode', false], 'Xvid/DivX -> H.264');
  assert.equal(TP.plan({ video: h264, audio: { codec: 'mp3' } }, 'x.ts').mode, 'remux', 'H.264 im TS: nur umverpacken');
  assert.equal(TP.plan({ video: { codec: 'wmv3' }, audio: { codec: 'wmav2' } }, 'x.wmv').mode, 'transcode');
  assert.equal(TP.plan({ video: { ...h264, profile: 'High 10', pixFmt: 'yuv420p10le' }, audio: null }, 'x.mkv').mode, 'transcode', '10-Bit-H.264 kann Chromium nicht');
  const hevc = { video: { codec: 'hevc', profile: 'Main', pixFmt: 'yuv420p' }, audio: { codec: 'aac' } };
  assert.equal(TP.plan(hevc, 'x.mkv', () => false).mode, 'transcode');
  assert.equal(TP.plan(hevc, 'x.mkv', () => true).mode, 'native', 'HEVC, wenn die Grafikkarte es kann');
  assert.equal(TP.plan({ video: null, audio: { codec: 'wmav2' } }, 'x.wma').mode, 'audio');
  assert.equal(TP.avcCodec({ profile: 'Main', level: 31 }), 'avc1.4D401F');
  assert.equal(TP.avcCodec({ profile: 'Constrained Baseline', level: 30 }), 'avc1.42E01E');
  assert.ok(TP.VIDEO_EXT.includes('avi') && TP.VIDEO_EXT.includes('rmvb') && !TP.VIDEO_EXT.includes('wma'));
});

test('ffprobe-Ausgabe und Argumente', () => {
  const p = parseProbe({ format: { duration: '12.5', format_name: 'avi' }, streams: [
    { codec_type: 'video', codec_name: 'mpeg4', profile: 'Simple Profile', width: 640, height: 360, avg_frame_rate: '25/1', pix_fmt: 'yuv420p' },
    { codec_type: 'audio', codec_name: 'mp3', channels: 2 }] });
  assert.equal(p.duration, 12.5);
  assert.equal(p.video.fps, 25);
  assert.equal(p.audio.codec, 'mp3');
  const a = streamArgs('in.avi', { mode: 'transcode', videoCopy: false, audio: true }, 7.25, 'h264_nvenc');
  assert.deepEqual(a.slice(a.indexOf('-ss'), a.indexOf('-ss') + 2), ['-ss', '7.250']);
  assert.ok(a.includes('h264_nvenc') && a.includes('aac') && a.at(-1) === 'pipe:1');
  const r = streamArgs('in.mkv', { mode: 'remux', videoCopy: true, audio: true }, 0, null);
  assert.ok(!r.includes('-ss') && r.includes('copy'));
});

test('Zeilensprung: Kennzeichnung, Bildanalyse, Entscheidung, Filter', () => {
  assert.deepEqual(['tt', 'tb', 'bb', 'bt', 'progressive', 'unknown', undefined].map(fieldParity), ['tff', 'tff', 'bff', 'bff', 'progressive', '', '']);
  const log = '[Parsed_idet_0 @ 0x1] Multi frame detection: TFF:     0 BFF:     0 Progressive:     0 Undetermined:     0\n' +
    '[Parsed_idet_0 @ 0x2] Single frame detection: TFF:    10 BFF:     2 Progressive:     5 Undetermined:    60\n' +
    '[Parsed_idet_0 @ 0x2] Multi frame detection: TFF:     3 BFF:    80 Progressive:     1 Undetermined:     2\n';
  assert.deepEqual(parseIdet(log), { tff: 3, bff: 80, progressive: 1, undetermined: 2 }, 'letzte Zeile zählt');
  assert.equal(parseIdet('nichts'), null);
  const idet = (tff, bff, progressive) => ({ tff, bff, progressive, undetermined: 0 });
  assert.equal(interlaceVerdict('unknown', idet(0, 80, 2)), 'bff', 'ungekennzeichnet, aber eindeutige Kämme');
  assert.equal(interlaceVerdict('', idet(4, 3, 90)), null, 'Vollbilder');
  assert.equal(interlaceVerdict('', idet(5, 0, 0)), null, 'zu wenig Hinweise');
  assert.equal(interlaceVerdict('unknown', idet(76, 39, 35)), null, 'gemischte Reihenfolge = feine Muster, kein Zeilensprung');
  assert.equal(interlaceVerdict('tt', idet(0, 0, 3)), 'tff', 'gekennzeichnet, ruhiges Bild: Kennzeichnung gilt');
  assert.equal(interlaceVerdict('tt', null), 'tff');
  assert.equal(interlaceVerdict('tt', idet(2, 0, 120)), null, 'gekennzeichnet, aber klar Vollbilder (z. B. Film auf DVD)');
  assert.equal(interlaceVerdict('tt', idet(2, 70, 0)), 'bff', 'falsche Kennzeichnung: Analyse gewinnt');
  assert.equal(interlaceVerdict('progressive', idet(80, 0, 0)), null);
  assert.ok(mayBeInterlaced({ codec: 'mpeg2video', height: 576, fps: 25, fieldOrder: 'tt' }));
  assert.ok(mayBeInterlaced({ codec: 'h264', height: 1080, fps: 25, fieldOrder: '' }));
  assert.ok(!mayBeInterlaced({ codec: 'h264', height: 1080, fps: 25, fieldOrder: 'progressive' }));
  assert.ok(!mayBeInterlaced({ codec: 'vp9', height: 576, fps: 25 }));
  assert.ok(!mayBeInterlaced({ codec: 'h264', height: 2160, fps: 25 }), '4K gibt es nicht als Zeilensprung');
  assert.ok(!mayBeInterlaced({ codec: 'h264', height: 1080, fps: 50 }), '50 Vollbilder/s');
  // Plan: Zeilensprung wird immer umgerechnet – auch H.264 im MP4, das Chromium sonst direkt abspielt
  const h264i = { codec: 'h264', profile: 'High', level: 40, pixFmt: 'yuv420p', interlaced: 'tff' };
  const pi = TP.plan({ video: h264i, audio: { codec: 'aac' } }, 'kamera.mp4');
  assert.deepEqual([pi.mode, pi.videoCopy, pi.deinterlace], ['transcode', false, 'tff']);
  assert.ok(pi.mime.includes('avc1.64002A'), 'Level 4.2 für doppelte Bildrate');
  assert.equal(TP.plan({ video: h264i, audio: { codec: 'aac' } }, 'kamera.mp4', () => false, { deinterlace: false }).mode, 'native', 'abgeschaltet');
  assert.equal(TP.plan({ video: { ...h264i, interlaced: null }, audio: { codec: 'aac' } }, 'kamera.mp4').mode, 'native');
  const dv = TP.plan({ video: { codec: 'dvvideo', interlaced: 'bff' }, audio: { codec: 'pcm_s16le' } }, 'urlaub.avi');
  assert.equal(dv.deinterlace, 'bff');
  const args = streamArgs('urlaub.avi', dv, 0, 'libx264');
  assert.ok(args[args.indexOf('-vf') + 1].startsWith('bwdif=mode=send_field:parity=bff:deint=all,scale='), args[args.indexOf('-vf') + 1]);
  const plain = streamArgs('x.avi', { mode: 'transcode', videoCopy: false, audio: false }, 0, 'libx264');
  assert.ok(!plain[plain.indexOf('-vf') + 1].includes('bwdif'));
});

test('ZIP-Entpacker (nur bin/*.exe/dll, nie außerhalb des Zielordners)', (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-zip-'));
  const z = path.join(dir, 't.zip');
  try {
    execFileSync('python3', ['-c', `
import zipfile,sys
with zipfile.ZipFile(sys.argv[1],'w') as z:
    z.writestr('ffmpeg-x/bin/ffmpeg.exe', b'A'*5000, compress_type=zipfile.ZIP_DEFLATED)
    z.writestr('ffmpeg-x/bin/avcodec-61.dll', b'B'*100, compress_type=zipfile.ZIP_STORED)
    z.writestr('ffmpeg-x/bin/ffplay.exe', b'C')
    z.writestr('ffmpeg-x/doc/readme.txt', b'D')
    z.writestr('../../böse.exe', b'E')
`, z]);
  } catch (_) { return t.skip('python3 fehlt'); }
  const out = path.join(dir, 'out');
  const files = zip.extract(z, out, (n) => (/\/bin\/[^/]+\.(exe|dll)$/i.test(n) && !/ffplay/.test(n) ? path.basename(n) : null));
  assert.deepEqual(files.map((f) => path.basename(f)).sort(), ['avcodec-61.dll', 'ffmpeg.exe']);
  assert.equal(fs.readFileSync(path.join(out, 'ffmpeg.exe')).length, 5000);
  const evil = zip.extract(z, out, (n) => n); // Pfad-Anteile werden verworfen
  assert.ok(evil.every((f) => path.dirname(f) === out));
  fs.rmSync(dir, { recursive: true, force: true });
});

test('FFmpeg-Stream: AVI (Xvid + MP3) ab 0 s und ab 3 s', { timeout: 120000 }, async (t) => {
  const loc = locate(null);
  if (!loc) return t.skip('ffmpeg/ffprobe nicht installiert');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-media-'));
  const avi = path.join(dir, 'alt.avi');
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=320x240:r=25:d=6', '-f', 'lavfi', '-i', 'sine=f=440:d=6',
    '-c:v', 'mpeg4', '-vtag', 'XVID', '-q:v', '4', '-c:a', 'libmp3lame', '-shortest', avi]);
  const tool = new MediaTool(dir);
  try {
    const info = await tool.probe(avi);
    assert.equal(info.video.codec, 'mpeg4');
    assert.ok(Math.abs(info.duration - 6) < 0.2, 'Dauer ' + info.duration);
    const plan = TP.plan(info, avi);
    assert.equal(plan.mode, 'transcode');
    const url = await tool.open(avi, plan);
    assert.ok(tool.encoder, 'Encoder gewählt: ' + tool.encoder);
    for (const start of [0, 3]) {
      const res = await fetch(url + '?t=' + start);
      assert.equal(res.status, 200);
      assert.equal(Number(res.headers.get('x-start-time')), start, 'umgerechnet: beginnt genau bei t');
      const buf = Buffer.from(await res.arrayBuffer());
      assert.equal(buf.toString('latin1', 4, 8), 'ftyp', 'fragmentiertes MP4');
      assert.ok(buf.includes(Buffer.from('moof')), 'Fragmente');
      const f = path.join(dir, `out${start}.mp4`);
      fs.writeFileSync(f, buf);
      // Inhalt: erstes Bild zeigt die Stelle t (testsrc2 hat fortlaufende Bildnummern -> Länge der Datei prüfen)
      const dur = Number(execFileSync(loc.ffprobe, ['-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', f]).toString().trim());
      assert.ok(Math.abs(dur - (6 - start)) < 0.25, `Länge ab ${start} s: ${dur}`);
    }
    // umverpacken (H.264 + AC3 in MKV, Schlüsselbild alle 2 s): ab 3 s beginnt der Stream beim Schlüsselbild 2 s
    const mkv = path.join(dir, 'ac3.mkv');
    execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=320x240:r=25:d=6', '-f', 'lavfi', '-i', 'sine=d=6',
      '-c:v', 'libx264', '-g', '50', '-keyint_min', '50', '-sc_threshold', '0', '-c:a', 'ac3', '-shortest', mkv]);
    const ip = TP.plan(await tool.probe(mkv), mkv);
    assert.equal(ip.mode, 'remux');
    const r3 = await fetch((await tool.open(mkv, ip)) + '?t=3');
    assert.equal(r3.status, 200);
    assert.ok(Math.abs(Number(r3.headers.get('x-start-time')) - 2) < 0.05, 'Start am Schlüsselbild: ' + r3.headers.get('x-start-time'));
    assert.equal(Buffer.from(await r3.arrayBuffer()).toString('latin1', 4, 8), 'ftyp');
    // Zeilensprung: gekennzeichnetes MPEG-2 (oben zuerst) und ungekennzeichnetes AVI (unten zuerst) -> 50 Bilder/s
    const progressive = await tool.probe(avi);
    assert.equal(progressive.video.interlaced, null, 'Vollbild-AVI bleibt, wie es ist');
    const mpg = path.join(dir, 'kamera.mpg');
    execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=720x576:r=50:d=4', '-vf', 'tinterlace=mode=interleave_top,setfield=tff',
      '-flags', '+ilme+ildct', '-c:v', 'mpeg2video', '-b:v', '6M', '-an', mpg]);
    const dv = path.join(dir, 'kamera.avi');
    execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=720x576:r=50:d=4', '-vf', 'tinterlace=mode=interleave_bottom',
      '-c:v', 'mpeg4', '-q:v', '3', '-an', dv]);
    for (const [f, parity] of [[mpg, 'tff'], [dv, 'bff']]) {
      const inf = await tool.probe(f);
      assert.equal(inf.video.interlaced, parity, path.basename(f) + ': ' + JSON.stringify(inf.video));
      const pl = TP.plan(inf, f);
      assert.equal(pl.deinterlace, parity);
      const res = await fetch((await tool.open(f, pl)) + '?t=1');
      assert.equal(res.status, 200);
      const out = path.join(dir, 'deint-' + parity + '.mp4');
      fs.writeFileSync(out, Buffer.from(await res.arrayBuffer()));
      const frames = Number(execFileSync(loc.ffprobe, ['-v', 'error', '-count_frames', '-select_streams', 'v:0', '-show_entries', 'stream=nb_read_frames', '-of', 'csv=p=0', out]).toString().trim());
      assert.ok(Math.abs(frames - 150) <= 4, `${path.basename(f)}: 3 s mit 50 Bildern/s, gezählt ${frames}`);
      // getrennte Halbbilder: keine Kammstreifen mehr (idet findet Vollbilder)
      const after = parseIdet(spawnSync(loc.ffmpeg, ['-hide_banner', '-nostdin', '-i', out, '-vf', 'idet', '-f', 'null', '-']).stderr.toString());
      assert.ok(after, 'idet-Ausgabe');
      assert.ok(after.progressive > 3 * (after.tff + after.bff), 'nach dem Trennen: ' + JSON.stringify(after));
    }
    // unbekannter Schlüssel -> 404, kaputte Datei -> Fehlermeldung statt leerem Stream
    assert.equal((await fetch(url.replace(/[0-9a-f]{32}$/, '0'.repeat(32)))).status, 404);
    fs.writeFileSync(path.join(dir, 'kaputt.avi'), require('crypto').randomBytes(4096));
    const bad = await fetch(await tool.open(path.join(dir, 'kaputt.avi'), plan));
    assert.equal(bad.status, 500);
    assert.ok((await bad.text()).length > 0);
  } finally {
    tool.stopAll();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('Codecs aus dem Dateikopf (ohne FFmpeg): MP4/MOV-Probenbeschreibung, Matroska-CodecID, Ogg-Theora', () => {
  // MP4: [Größe][Kennung][6 × 0][Datenreferenz 1] …
  const entry = (cc, extra = Buffer.alloc(0)) => {
    const body = Buffer.concat([Buffer.from(cc, 'latin1'), Buffer.from([0, 0, 0, 0, 0, 0, 0, 1]), Buffer.alloc(70), extra]);
    const size = Buffer.alloc(4); size.writeUInt32BE(body.length + 4);
    return Buffer.concat([size, body]);
  };
  const hvcC = (profile) => Buffer.concat([Buffer.from([0, 0, 0, 30]), Buffer.from('hvcC', 'latin1'), Buffer.from([1, profile]), Buffer.alloc(20)]);
  const mp4 = Buffer.concat([Buffer.from('....ftypisom....moov....stsd', 'latin1'), entry('hvc1', hvcC(2)), entry('ac-3'), entry('mp4a')]);
  const found = TP.sniff(mp4);
  assert.deepEqual(found.map((x) => [x.track, x.codec, x.profile]), [['video', 'hevc', 2], ['audio', 'ac3', undefined]]);
  // HEVC nur, wenn die Grafikkarte das Profil nicht kann; AC3 immer
  assert.deepEqual(TP.blocking(found, () => false).map((x) => x.codec), ['hevc', 'ac3']);
  assert.deepEqual(TP.blocking(found, (m) => m === TP.HEVC10_MIME).map((x) => x.codec), ['ac3']);
  assert.deepEqual(TP.blocking(found, (m) => m === TP.HEVC_MIME).map((x) => x.codec), ['hevc', 'ac3'], 'Main reicht nicht für Main 10');
  // Matroska: CodecID 0x86, Länge, Text; VfW mit FOURCC im BITMAPINFOHEADER
  const ebml = (id) => Buffer.concat([Buffer.from([0x86, 0x80 | id.length]), Buffer.from(id, 'latin1')]);
  const bih = Buffer.alloc(40); bih.writeUInt32LE(40, 0); bih.write('XVID', 16, 'latin1');
  const mkv = Buffer.concat([Buffer.from([0x1a, 0x45, 0xdf, 0xa3]), Buffer.alloc(20), ebml('V_MS/VFW/FOURCC'), Buffer.from([0x63, 0xa2, 0x80 | 40]), bih,
    Buffer.alloc(10), ebml('A_DTS'), Buffer.alloc(10), ebml('A_AAC'), ebml('V_MPEG4/ISO/AVC')]);
  assert.deepEqual(TP.sniff(mkv).map((x) => [x.codec, x.label]), [['mpeg4', 'MPEG-4 Part 2 (DivX/Xvid)'], ['dts', 'DTS']]);
  assert.deepEqual(TP.sniff(Buffer.concat([Buffer.from('OggS', 'latin1'), Buffer.alloc(24), Buffer.from('\x80theora', 'latin1'), Buffer.alloc(30)])).map((x) => x.codec), ['theora']);
  assert.deepEqual(TP.sniff(Buffer.from('nichts Bekanntes hier, nur Text', 'latin1')), []);
  // Entscheidung ohne FFmpeg: klarer Grund statt schwarzem Bild/stummem Ton
  const p = TP.plan(null, 'film.mkv', () => false, { sniff: TP.sniff(mkv) });
  assert.equal(p.mode, 'needs-ffmpeg');
  assert.equal(p.reason, 'Video im Format MPEG-4 Part 2 (DivX/Xvid) und Ton im Format DTS');
  assert.equal(TP.plan(null, 'film.mkv', () => false, { sniff: [] }).mode, 'native');
  // erzwungen (Chromium konnte es doch nicht): nie wieder „direkt“; HEVC Main 10 direkt, wenn die Grafikkarte es meldet
  const h264 = { video: { codec: 'h264', profile: 'High', level: 41, pixFmt: 'yuv420p' }, audio: { codec: 'aac' } };
  assert.equal(TP.plan(h264, 'a.mp4', () => true, { force: true }).mode, 'remux');
  const main10 = { video: { codec: 'hevc', profile: 'Main 10', pixFmt: 'yuv420p10le' }, audio: { codec: 'aac' } };
  assert.equal(TP.plan(main10, 'x.mkv', (m) => m === TP.HEVC_MIME).mode, 'transcode');
  assert.equal(TP.plan(main10, 'x.mp4', () => true).mode, 'native');
  const m10 = TP.plan({ ...main10, audio: { codec: 'eac3' } }, 'x.mkv', () => true);
  assert.deepEqual([m10.mode, m10.videoCopy, m10.mime], ['remux', true, 'video/mp4; codecs="hvc1.2.4.L120.90, mp4a.40.2"']);
});

test('Codecs aus echten Dateien (ffmpeg erzeugt) und Kopf/Ende lesen', { timeout: 120000 }, async (t) => {
  const loc = locate(null);
  if (!loc) return t.skip('ffmpeg nicht installiert');
  const { readHeadTail } = require('../src/main/media/ffmpeg');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-sniff-'));
  const make = (name, args, size = '160x120') => {
    const f = path.join(dir, name);
    execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', `testsrc2=s=${size}:r=25:d=2`, '-f', 'lavfi', '-i', 'sine=d=2:sample_rate=48000', ...args, '-shortest', f]);
    return f;
  };
  const cases = [
    ['ac3.mkv', ['-c:v', 'libx264', '-c:a', 'ac3'], ['ac3']],
    ['eac3.mp4', ['-c:v', 'libx264', '-c:a', 'eac3'], ['eac3']],
    ['xvid.mp4', ['-c:v', 'mpeg4', '-c:a', 'aac'], ['mpeg4']],
    ['xvid.mkv', ['-c:v', 'mpeg4', '-c:a', 'libmp3lame'], ['mpeg4']],
    ['prores.mov', ['-c:v', 'prores_ks', '-c:a', 'pcm_s16le'], ['prores']],
    ['alac.mov', ['-c:v', 'libx264', '-c:a', 'alac'], ['alac']],
    ['theora.ogv', ['-c:v', 'libtheora', '-c:a', 'libvorbis'], ['theora']],
    ['gut.mp4', ['-c:v', 'libx264', '-c:a', 'aac'], []],
    ['gut.mkv', ['-c:v', 'libx264', '-c:a', 'flac'], []]
  ];
  try {
    for (const [name, args, want] of cases) {
      let f;
      try { f = make(name, args); } catch (_) { continue; } // Encoder fehlt in diesem ffmpeg
      const got = TP.blocking(TP.sniff(...(await readHeadTail(f))), () => false).map((x) => x.codec);
      assert.deepEqual(got, want, name);
    }
    // MP4 mit „moov“ am Ende: das Ende wird mitgelesen
    const big = make('hinten.mp4', ['-c:v', 'libx264', '-preset', 'ultrafast', '-qp', '0', '-c:a', 'ac3'], '640x480');
    assert.ok(fs.statSync(big).size > 600 * 1024, 'größer als der gelesene Anfang');
    const [head, tail] = await readHeadTail(big);
    assert.deepEqual(TP.sniff(head).map((x) => x.codec), [], 'Anfang allein reicht nicht');
    assert.deepEqual(TP.sniff(head, tail).map((x) => x.codec), ['ac3']);
  } finally { fs.rmSync(dir, { recursive: true, force: true }); }
});

test('FFmpeg-Download: Ausweichen auf die aktuelle Liste der Builds', () => {
  const { pickAsset } = require('../src/main/media/ffmpeg');
  const a = (name) => ({ name, browser_download_url: 'https://example.invalid/' + name });
  assert.match(pickAsset([a('ffmpeg-n9.1-latest-win64-gpl-shared-9.1.zip'), a('ffmpeg-master-latest-win64-gpl-shared.zip'), a('ffmpeg-master-latest-win64-lgpl-shared.zip')]), /master-latest-win64-gpl-shared\.zip$/);
  assert.match(pickAsset([a('ffmpeg-n8.1-latest-win64-gpl-shared-8.1.zip'), a('ffmpeg-n10.0-latest-win64-gpl-shared-10.0.zip'), a('ffmpeg-n9.1-latest-win64-lgpl-shared-9.1.zip')]), /n10\.0/, 'neueste Version');
  assert.equal(pickAsset([a('ffmpeg-master-latest-linux64-gpl-shared.tar.xz'), a('ffmpeg-n9.1-latest-win64-gpl-9.1.zip')]), null, 'nur win64, GPL, shared, ZIP');
});
