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
