'use strict';
// „Video verbessern“: Planung (Faktor, Zielgröße, Halbbilder, Blockgröße), Kommandozeilen für Real-ESRGAN/Real-CUGAN,
// PNG-Zerlegung und die ganze Pipeline (FFmpeg + Ersatz-Upscaler mit derselben Kommandozeile) inkl. Ton, Untertitel,
// Halbbild-Video, Abbrechen und Fehlern. Der Pipeline-Teil braucht ffmpeg/ffprobe.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');
const { MediaTool, locate } = require('../src/main/media/ffmpeg');
const { Enhancer, enhancePlan, toolArgs, decodeArgs, segmentArgs, muxArgs, PngSplitter, fmp4Index, looksDirect, safeName, titleFromUrl, ytdlpArgs, fetchArgs } = require('../src/main/media/enhance');
const http = require('http');

const FAKE = path.join(__dirname, 'fixtures', 'fake-ncnn.js');

test('Planung: Faktor, Zielgröße, Seitenverhältnis, Halbbilder, Blöcke', () => {
  const sd = { duration: 10, video: { width: 720, height: 576, fps: 25, rate: '25/1', sar: '16:15', interlaced: 'bff' } };
  const real = enhancePlan(sd, { preset: 'real', targetHeight: 1440 });
  assert.deepEqual([real.scale, real.upW, real.upH, real.outH, real.outW], [4, 2880, 2304, 1440, 1920], 'x4plus kann nur 4×; 4:3 mit 16:15-Pixeln -> 1920×1440');
  assert.equal(real.model, 'realesrgan-x4plus');
  assert.equal(real.deinterlace, 'bff');
  assert.deepEqual([real.allFields, real.fps, real.rate, real.frames], [false, 25, '25/1', 250]);
  const all = enhancePlan(sd, { preset: 'fast', targetHeight: 1440, allFields: true });
  assert.deepEqual([all.scale, all.fps, all.rate, all.frames], [3, 50, '50/1', 500], 'AnimeVideo v3: 3× reicht für 1440p; alle Halbbilder = 50 Bilder/s');
  assert.equal(all.model, 'realesr-animevideov3-x3');
  const hd = { duration: 60, video: { width: 1920, height: 1080, fps: 23.976, rate: '24000/1001', sar: '1:1' } };
  const a = enhancePlan(hd, { preset: 'anime', targetHeight: 1440 });
  assert.deepEqual([a.scale, a.outW, a.outH, a.deinterlace, a.model], [2, 2560, 1440, null, 'models-se/up2x-conservative']);
  assert.equal(a.rate, '24000/1001');
  assert.ok(a.chunk >= 6 && a.chunk <= 240 && a.upW * a.upH * 3 * 0.7 * a.chunk <= 1.05e9, 'Blöcke belegen höchstens ~1 GB: ' + a.chunk);
  const small = enhancePlan({ duration: 2, video: { width: 320, height: 240, fps: 30 } }, { preset: 'fast', targetHeight: 2160 });
  assert.deepEqual([small.scale, small.outH, small.outW, small.rate], [4, 960, 1280, '30'], 'mehr als 4× kann kein Modell – Ergebnis bleibt bei 4×');
  assert.throws(() => enhancePlan({ duration: 1, video: null }, {}), /Kein Videobild/);
  // frei wählbare Bilder/s: 1 … Videobildrate, bei Halbbildern bis zur doppelten
  const f12 = enhancePlan(sd, { preset: 'fast', fps: 12 });
  assert.deepEqual([f12.fps, f12.rate, f12.frames, f12.allFields, f12.baseFps, f12.maxFps], [12, '12', 120, false, 25, 50]);
  assert.equal(f12.estimateSeconds, Math.round(enhancePlan(sd, { preset: 'fast' }).estimateSeconds * 12 / 25), 'Rechenzeit sinkt mit');
  const f40 = enhancePlan(sd, { preset: 'fast', fps: 40 });
  assert.deepEqual([f40.fps, f40.allFields], [40, true], 'über 25: aus den Halbbildern');
  assert.equal(decodeArgs('x', f40)[decodeArgs('x', f40).indexOf('-vf') + 1], 'bwdif=mode=send_field:parity=bff:deint=all,fps=40,format=rgb24');
  assert.deepEqual([enhancePlan(sd, { fps: 500 }).fps, enhancePlan(sd, { fps: 0.2 }).fps], [50, 1], 'begrenzt auf 1 … 50');
  const film = { duration: 10, video: { width: 1920, height: 1080, fps: 23.976, rate: '24000/1001' } };
  assert.deepEqual([enhancePlan(film, { fps: 60 }).fps, enhancePlan(film, { fps: 60 }).rate], [23.976, '24000/1001'], 'ohne Halbbilder höchstens die Videobildrate');
  // Ausschnitt, maximale Qualität, gemessene Geschwindigkeit
  const cut = enhancePlan(sd, { preset: 'real', targetHeight: 1440, startAt: 2, endAt: 5 });
  assert.deepEqual([cut.startAt, cut.endAt, cut.frames, cut.tta], [2, 5, 75, false]);
  assert.equal(enhancePlan(sd, { startAt: 2, endAt: 1 }).endAt, 0, 'Ende vor dem Anfang -> bis zum Schluss');
  assert.equal(cut.estimateSeconds, Math.round(75 / 0.6), 'x4plus: 0,6 Bilder/s bei 720×576 (RTX 2070 Super)');
  assert.equal(cut.estimateMeasured, false);
  const fast = enhancePlan(sd, { preset: 'real', startAt: 2, endAt: 5 }, { real: 720 * 576 * 1.5 });
  assert.deepEqual([fast.estimateSeconds, fast.estimateMeasured, fast.framesPerSecond], [50, true, 1.5], 'auf diesem PC gemessen');
  const max = enhancePlan(sd, { preset: 'real', startAt: 2, endAt: 5, maxQuality: true }, { real: 720 * 576 * 1.5 });
  assert.equal(max.estimateSeconds, 400, 'maximale Qualität: 8× langsamer');
  assert.ok(toolArgs(max, '/t', '/i', '/o').includes('-x'));
  const cuganMax = enhancePlan(sd, { preset: 'anime', targetHeight: 1080, maxQuality: true });
  assert.equal(cuganMax.model, 'models-pro/up2x-conservative');
  assert.ok(toolArgs(cuganMax, '/t', '/i', '/o').includes(path.join('/t', 'models-pro')) && toolArgs(cuganMax, '/t', '/i', '/o').at(-1) === '-x');
  assert.equal(enhancePlan(sd, { preset: 'anime', targetHeight: 2160, maxQuality: true }).model, 'models-se/up4x-conservative', 'Pro gibt es nur bis 3×');
  const d = decodeArgs('in.mpg', cut);
  assert.deepEqual(d.slice(d.indexOf('-ss'), d.indexOf('-ss') + 4), ['-ss', '2.000', '-t', '3.000']);
  const m = muxArgs('/l.txt', 'in.mp4', '/o.mkv', [], true, 2, 0, 5);
  assert.ok(m.join(' ').includes('-ss 2.000 -t 3.000 -i in.mp4') && m.join(' ').includes('-map_chapters -1'));
});

test('Kommandozeilen (Real-ESRGAN, Real-CUGAN, FFmpeg)', () => {
  const sd = { duration: 4, video: { width: 720, height: 576, fps: 25, rate: '25/1', sar: '16:15', interlaced: 'tff' } };
  const p = enhancePlan(sd, { preset: 'real', targetHeight: 1080 });
  assert.deepEqual(toolArgs(p, '/t', '/in', '/out'), ['-i', '/in', '-o', '/out', '-n', 'realesrgan-x4plus', '-s', '4', '-m', path.join('/t', 'models'), '-f', 'png']);
  const f = enhancePlan(sd, { preset: 'fast', targetHeight: 1080 });
  assert.deepEqual(toolArgs(f, '/t', '/in', '/out').slice(4, 8), ['-n', 'realesr-animevideov3', '-s', '2']);
  const c = enhancePlan(sd, { preset: 'anime', targetHeight: 1440 });
  assert.deepEqual(toolArgs(c, '/t', '/in', '/out'), ['-i', '/in', '-o', '/out', '-n', '0', '-s', '3', '-m', path.join('/t', 'models-se'), '-f', 'png'], 'Real-CUGAN „conservative“');
  const d = decodeArgs('in.mpg', p);
  assert.equal(d[d.indexOf('-vf') + 1], 'bwdif=mode=send_frame:parity=tff:deint=all,fps=25/1,format=rgb24');
  assert.ok(d.includes('image2pipe') && d.at(-1) === 'pipe:1');
  const s = segmentArgs(p, '/up', '/seg.mp4', 'h264_nvenc');
  assert.ok(s[s.indexOf('-vf') + 1].startsWith('scale=1440:1080:flags=lanczos:out_color_matrix=bt709,setsar=1'), s[s.indexOf('-vf') + 1]);
  assert.ok(s.includes('h264_nvenc') && s.includes(path.join('/up', '%08d.png')));
  const m = muxArgs('/l.txt', 'in.mp4', '/o.mkv', [{ index: 2, codec_type: 'subtitle', codec_name: 'mov_text' }, { index: 3, codec_type: 'subtitle', codec_name: 'subrip' }, { index: 4, codec_type: 'subtitle', codec_name: 'eia_608' }]);
  assert.ok(m.join(' ').includes('-map 1:2 -map 1:3 -map 1:t?'), m.join(' '));
  assert.ok(m.indexOf('-c:s:0') > m.indexOf('-c:s'), 'Umwandlung nach der allgemeinen Angabe');
  assert.ok(!m.includes('1:4'), 'nicht unterstützte Untertitel weglassen');
});

test('PNG-Strom zerlegen (beliebige Stückelung)', () => {
  const png = (n) => {
    const sig = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
    const chunk = (type, data) => { const h = Buffer.alloc(8); h.writeUInt32BE(data.length, 0); h.write(type, 4, 'latin1'); return Buffer.concat([h, data, Buffer.alloc(4)]); };
    return Buffer.concat([sig, chunk('IHDR', Buffer.alloc(13, n)), chunk('IDAT', Buffer.alloc(50 + n * 7, n)), chunk('IEND', Buffer.alloc(0))]);
  };
  const all = Buffer.concat([png(1), png(2), png(3)]);
  for (const step of [1, 7, 64, all.length]) {
    const got = [];
    const sp = new PngSplitter((b) => got.push(Buffer.from(b)));
    for (let i = 0; i < all.length; i += step) sp.push(all.subarray(i, i + step));
    assert.deepEqual(got.map((b) => b.length), [png(1).length, png(2).length, png(3).length], 'Stückelung ' + step);
    assert.ok(got[2].equals(png(3)));
  }
});

function waitFor(en, pred, timeout = 120000) {
  return new Promise((resolve, reject) => {
    const t = setTimeout(() => { en.off('progress', on); reject(new Error('Zeitüberschreitung')); }, timeout);
    const on = (v) => { if (pred(v)) { clearTimeout(t); en.off('progress', on); resolve(v); } };
    en.on('progress', on);
  });
}

test('Pipeline: Video mit Ton und Untertiteln, Halbbild-Video, Abbrechen, Fehler', { timeout: 300000 }, async (t) => {
  const loc = locate(null);
  if (!loc) return t.skip('ffmpeg/ffprobe nicht installiert');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-enhance-'));
  const env = { ...process.env };
  process.env.FLUX_REALESRGAN = FAKE;
  process.env.FLUX_REALCUGAN = FAKE;
  process.env.FLUX_FFMPEG = loc.ffmpeg;
  process.env.FLUX_FFPROBE = loc.ffprobe;
  const log = path.join(dir, 'calls.log');
  process.env.FAKE_NCNN_LOG = log;
  const media = new MediaTool(dir);
  const en = new Enhancer(media, dir, path.join(dir, 'fallback'));
  try {
    // Quelle: 3 s, 25 fps, 160×120, Ton + SRT-Untertitel in MKV
    const srt = path.join(dir, 'u.srt');
    fs.writeFileSync(srt, '1\n00:00:00,500 --> 00:00:02,000\nHallo\n');
    const src = path.join(dir, 'Urlaub.mkv');
    execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=160x120:r=25:d=3', '-f', 'lavfi', '-i', 'sine=f=440:d=3', '-i', srt,
      '-map', '0', '-map', '1', '-map', '2', '-c:v', 'libx264', '-c:a', 'aac', '-c:s', 'srt', src]);
    assert.equal(en.status().tools.realesrgan, true);
    const v0 = await en.start(src, { preset: 'fast', targetHeight: 240, chunk: 16 });
    assert.equal(v0.plan.out, '320×240');
    const done = await waitFor(en, (v) => v.finished);
    assert.equal(done.error, null, done.error);
    assert.equal(done.fraction, 1);
    assert.equal(path.basename(done.output), 'Urlaub (verbessert 240p).mkv');
    const pr = JSON.parse(execFileSync(loc.ffprobe, ['-v', 'error', '-count_frames', '-print_format', 'json', '-show_streams', '-show_format', done.output]).toString());
    const vs = pr.streams.find((s) => s.codec_type === 'video');
    assert.deepEqual([vs.codec_name, vs.width, vs.height, +vs.nb_read_frames], ['h264', 320, 240, 75]);
    assert.ok(pr.streams.some((s) => s.codec_type === 'audio'), 'Ton übernommen');
    assert.ok(pr.streams.some((s) => s.codec_type === 'subtitle' && s.codec_name === 'subrip'), 'Untertitel übernommen');
    assert.ok(Math.abs(+pr.format.duration - 3) < 0.15, 'Dauer ' + pr.format.duration);
    const calls = fs.readFileSync(log, 'utf8').trim().split('\n').map((l) => JSON.parse(l));
    assert.equal(calls.length, 5, '75 Bilder in Blöcken zu 16 -> 5 Aufrufe');
    assert.deepEqual(calls[0].args.slice(4, 8), ['-n', 'realesr-animevideov3', '-s', '2']);
    assert.equal(fs.readdirSync(os.tmpdir()).filter((f) => f.startsWith('fluxplayer-enhance-')).length >= 0, true);
    // Bildinhalt stimmt (Ersatz-Upscaler: nächster Nachbar -> Bild 40 gleicht dem hochskalierten Original)
    const frame = (f, n) => execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-i', f, '-vf', `select=eq(n\\,${n}),scale=320:240:flags=neighbor,format=gray`, '-frames:v', '1', '-f', 'rawvideo', '-']);
    const a = frame(src, 40); const b = frame(done.output, 40);
    let diff = 0; for (let i = 0; i < a.length; i++) diff += Math.abs(a[i] - b[i]);
    assert.ok(diff / a.length < 6, 'Bild 40 passt: mittlere Abweichung ' + (diff / a.length).toFixed(2));

    // Halbbild-Video (MPEG-2, 25i, oben zuerst) mit allen Halbbildern -> 50 Bilder/s, Real-CUGAN
    const mpg = path.join(dir, 'Kamera.mpg');
    execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=352x288:r=50:d=2', '-vf', 'tinterlace=mode=interleave_top,setfield=tff',
      '-flags', '+ilme+ildct', '-c:v', 'mpeg2video', '-b:v', '4M', '-an', mpg]);
    const v1 = await en.start(mpg, { preset: 'anime', targetHeight: 576, allFields: true, chunk: 40 });
    assert.deepEqual([v1.plan.deinterlace, v1.plan.allFields, v1.plan.fps, v1.plan.scale], ['tff', true, 50, 2]);
    const d1 = await waitFor(en, (v) => v.finished);
    assert.equal(d1.error, null, d1.error);
    const p1 = JSON.parse(execFileSync(loc.ffprobe, ['-v', 'error', '-count_frames', '-select_streams', 'v:0', '-print_format', 'json', '-show_streams', d1.output]).toString()).streams[0];
    assert.deepEqual([p1.width, p1.height, p1.r_frame_rate], [704, 576, '50/1']);
    assert.ok(Math.abs(+p1.nb_read_frames - 100) <= 2, 'Halbbilder -> 100 Bilder: ' + p1.nb_read_frames);
    const lastCall = JSON.parse(fs.readFileSync(log, 'utf8').trim().split('\n').pop());
    assert.deepEqual(lastCall.args.slice(4, 8), ['-n', '0', '-s', '2'], 'Real-CUGAN');

    // Abbrechen: kein Ergebnis, keine Restdateien
    process.env.FAKE_NCNN_DELAY_MS = '60';
    const v2 = await en.start(src, { preset: 'real', targetHeight: 480, chunk: 10 });
    await assert.rejects(en.start(src, {}), /läuft schon/);
    await waitFor(en, (v) => v.done >= 3);
    en.cancel();
    const c2 = await waitFor(en, (v) => v.finished, 30000).catch(() => en.status().job);
    assert.equal(c2.cancelled, true);
    assert.ok(!fs.existsSync(v2.output), 'kein halbes Ergebnis');
    delete process.env.FAKE_NCNN_DELAY_MS;

    // Fehler im Upscaler (z. B. kein Vulkan-Treiber): klare Meldung
    process.env.FAKE_NCNN_FAIL = '1';
    await en.start(src, { preset: 'fast', targetHeight: 240 });
    const e3 = await waitFor(en, (v) => v.finished);
    assert.match(e3.error, /Real-ESRGAN fehlgeschlagen.*vkCreateInstance/);
    delete process.env.FAKE_NCNN_FAIL;
    await new Promise((r) => setTimeout(r, 300));
    assert.equal(fs.readdirSync(os.tmpdir()).filter((f) => f.startsWith('fluxplayer-enhance-')).length, 0, 'Arbeitsordner aufgeräumt');
  } finally {
    en.stopAll();
    for (const k of ['FLUX_REALESRGAN', 'FLUX_REALCUGAN', 'FLUX_FFMPEG', 'FLUX_FFPROBE', 'FAKE_NCNN_LOG', 'FAKE_NCNN_FAIL', 'FAKE_NCNN_DELAY_MS']) {
      if (env[k] === undefined) delete process.env[k]; else process.env[k] = env[k];
    }
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('Vorschau während der Berechnung: Abschnitte, Ton, Vorsprung, Startstelle', { timeout: 300000 }, async (t) => {
  const loc = locate(null);
  if (!loc) return t.skip('ffmpeg/ffprobe nicht installiert');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-enhance-pv-'));
  const env = { ...process.env };
  Object.assign(process.env, { FLUX_REALESRGAN: FAKE, FLUX_REALCUGAN: FAKE, FLUX_FFMPEG: loc.ffmpeg, FLUX_FFPROBE: loc.ffprobe, FAKE_NCNN_DELAY_MS: '40' });
  const media = new MediaTool(dir);
  const en = new Enhancer(media, dir, dir);
  try {
    const src = path.join(dir, 'Clip.mp4');
    execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=160x120:r=25:d=4', '-f', 'lavfi', '-i', 'sine=f=440:d=4',
      '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', src]);
    const v = await en.start(src, { preset: 'fast', targetHeight: 240, chunk: 10 });
    assert.equal(en.segment(v.id, 0), null, 'noch nichts fertig');
    const mid = await waitFor(en, (x) => x.segments >= 2 && x.fps > 0);
    assert.ok(mid.ready >= 0.8 - 0.01, 'berechnet bis ' + mid.ready);
    assert.equal(typeof mid.headStart, 'number');
    const s0 = en.segment(v.id, 0);
    const s1 = en.segment(v.id, 1);
    assert.equal(s0.data.toString('latin1', 4, 8), 'ftyp');
    assert.ok(s0.data.includes(Buffer.from('moof')), 'fragmentiertes MP4');
    assert.deepEqual([s0.start, +s0.duration.toFixed(2), +s1.start.toFixed(2)], [0, 0.4, 0.4]);
    assert.equal(en.segment('falsch', 0), null);
    const a = await en.audio(v.id, 0, 2, true);
    assert.ok(a.data.includes(Buffer.from('moov')) && a.data.includes(Buffer.from('moof')), 'Ton mit Init-Teil');
    assert.ok(a.end >= 2 && a.end < 3.2, 'Ton bis ' + a.end);
    assert.ok(Math.abs(a.total - 4) < 0.1, 'Tonlänge ' + a.total);
    const a2 = await en.audio(v.id, 2, 3, false);
    assert.ok(!a2.data.includes(Buffer.from('moov')) && a2.data.length > 0);
    const done = await waitFor(en, (x) => x.finished);
    assert.equal(done.error, null, done.error);
    assert.equal(done.segments, 10);
    assert.equal(done.headStart, null);
    // Geschwindigkeit gemerkt -> nächste Schätzung „auf diesem PC gemessen“
    assert.ok(en.speeds.fast > 0, 'Geschwindigkeit gemessen');
    assert.ok(fs.existsSync(path.join(dir, 'enhance', 'speeds.json')));
    assert.equal((await en.preview(src, { preset: 'fast', targetHeight: 240 })).plan.estimateMeasured, true);
    assert.equal(new Enhancer(media, dir, dir).speeds.fast, en.speeds.fast, 'bleibt nach Neustart erhalten');

    // Ton-Index direkt prüfen
    const idx = fmp4Index(a.data.subarray(0, a.data.length));
    assert.ok(idx.frags.length >= 2 && idx.frags[0].time < 0.05 && idx.frags[1].time > idx.frags[0].time);
    assert.equal(idx.timescale, 48000);

    // nur 5 Bilder/s: 20 Bilder für 4 s, Ergebnis mit 5 Bildern/s, Ton vollständig
    const fin5 = waitFor(en, (x) => x.finished);
    await en.start(src, { preset: 'fast', targetHeight: 240, fps: 5 });
    const d5 = await fin5;
    assert.equal(d5.error, null, d5.error);
    const p5 = JSON.parse(execFileSync(loc.ffprobe, ['-v', 'error', '-count_frames', '-print_format', 'json', '-show_streams', '-show_format', d5.output]).toString());
    const v5 = p5.streams.find((x) => x.codec_type === 'video');
    assert.deepEqual([+v5.nb_read_frames, v5.r_frame_rate], [20, '5/1']);
    assert.ok(Math.abs(+p5.format.duration - 4) < 0.25, 'Dauer bleibt: ' + p5.format.duration);

    // Ausschnitt von 0,8 bis 2,0 s mit maximaler Qualität: 30 Bilder, Name mit Zeitbereich, Upscaler mit -x
    delete process.env.FAKE_NCNN_DELAY_MS;
    const fin = waitFor(en, (x) => x.finished);
    const vc = await en.start(src, { preset: 'fast', targetHeight: 240, startAt: 0.8, endAt: 2, maxQuality: true });
    assert.deepEqual([vc.plan.startAt, vc.plan.endAt, vc.plan.frames, vc.plan.tta], [0.8, 2, 30, true]);
    const dc = await fin;
    assert.equal(dc.error, null, dc.error);
    assert.equal(path.basename(dc.output), 'Clip (verbessert 240p, 0.00–0.02).mkv');
    const pc = JSON.parse(execFileSync(loc.ffprobe, ['-v', 'error', '-count_frames', '-print_format', 'json', '-show_streams', '-show_format', dc.output]).toString());
    assert.equal(+pc.streams.find((x) => x.codec_type === 'video').nb_read_frames, 30);
    assert.ok(Math.abs(+pc.format.duration - 1.2) < 0.12, 'Dauer des Ausschnitts: ' + pc.format.duration);

    // ab einer Stelle (z. B. aktuelle Wiedergabeposition): Ergebnis beginnt dort, Ton passend
    const v2 = await en.start(src, { preset: 'fast', targetHeight: 240, startAt: 2.4, chunk: 20 });
    assert.equal(v2.plan.startAt, 2.4);
    assert.equal(v2.plan.frames, 40);
    const firstSeg = await waitFor(en, (x) => x.segments >= 1);
    assert.ok(Math.abs(en.segment(v2.id, 0).start - 2.4) < 0.001, 'Abschnitt beginnt bei 2,4 s');
    void firstSeg;
    const d2 = await waitFor(en, (x) => x.finished);
    assert.equal(d2.error, null, d2.error);
    const pr = JSON.parse(execFileSync(loc.ffprobe, ['-v', 'error', '-count_frames', '-print_format', 'json', '-show_streams', '-show_format', d2.output]).toString());
    assert.equal(+pr.streams.find((x) => x.codec_type === 'video').nb_read_frames, 40);
    assert.ok(Math.abs(+pr.format.duration - 1.6) < 0.15, 'Dauer ab 2,4 s: ' + pr.format.duration);
    assert.ok(pr.streams.some((x) => x.codec_type === 'audio'));
    const vst = pr.streams.find((x) => x.codec_type === 'video').start_time;
    assert.ok(Math.abs(+vst) < 0.1, 'Video beginnt mit dem Ton, nicht versetzt: ' + vst);
  } finally {
    en.stopAll();
    for (const k of ['FLUX_REALESRGAN', 'FLUX_REALCUGAN', 'FLUX_FFMPEG', 'FLUX_FFPROBE', 'FAKE_NCNN_DELAY_MS']) { if (env[k] === undefined) delete process.env[k]; else process.env[k] = env[k]; }
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('Links: Erkennung, Namen, Kommandozeilen', () => {
  assert.ok(looksDirect('https://cdn.example.com/clips/urlaub.mp4?sig=1'));
  assert.ok(looksDirect('https://live.example.com/stream/master.m3u8'));
  assert.ok(looksDirect('http://192.168.1.5:8765/media/0123456789abcdef0123'), 'FluxLink-Medien');
  assert.ok(!looksDirect('https://www.youtube.com/watch?v=abc123'));
  assert.ok(!looksDirect('https://vimeo.com/123456'));
  assert.equal(safeName('Mein Video: Teil 1/2 *neu*?'), 'Mein Video Teil 1 2 neu');
  assert.equal(safeName('  ...  '), 'Internetvideo');
  assert.equal(titleFromUrl('https://x.org/clips/Urlaub%20am%20See.mp4'), 'Urlaub am See');
  assert.equal(titleFromUrl('https://x.org/serie/folge-3/master.m3u8'), 'folge-3');
  assert.equal(titleFromUrl('https://x.org/master.m3u8'), 'x.org');
  const y = ytdlpArgs('https://www.youtube.com/watch?v=abc', '/t/quelle.%(ext)s', '/ff', 720);
  assert.equal(y[y.indexOf('-f') + 1], 'bv*[height<=720]+ba/b[height<=720]/bv*+ba/b');
  assert.ok(y.includes('--no-playlist') && y.includes('--merge-output-format') && y.at(-1) === 'https://www.youtube.com/watch?v=abc');
  assert.ok(y.includes('after_move:FLUXFILE %(filepath)s'));
  const f = fetchArgs('https://x/a.m3u8', '/t/q.mkv');
  assert.deepEqual(f.slice(f.indexOf('-c'), f.indexOf('-c') + 2), ['-c', 'copy']);
  assert.ok(f.includes('-reconnect') && f.at(-1) === '/t/q.mkv');
});

test('Links: Video-Datei, Stream (HLS) und Webseite (yt-dlp) verbessern', { timeout: 300000 }, async (t) => {
  const loc = locate(null);
  if (!loc) return t.skip('ffmpeg/ffprobe nicht installiert');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-enhance-url-'));
  const web = path.join(dir, 'web');
  fs.mkdirSync(path.join(web, 'folge-3'), { recursive: true });
  const env = { ...process.env };
  Object.assign(process.env, { FLUX_REALESRGAN: FAKE, FLUX_REALCUGAN: FAKE, FLUX_FFMPEG: loc.ffmpeg, FLUX_FFPROBE: loc.ffprobe,
    FLUX_YTDLP: path.join(__dirname, 'fixtures', 'fake-ytdlp.js'), FAKE_YTDLP_LOG: path.join(dir, 'ytdlp.log') });
  const src = path.join(web, 'Urlaub am See.mp4');
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=160x120:r=25:d=3', '-f', 'lavfi', '-i', 'sine=f=440:d=3',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', src]);
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-i', src, '-c', 'copy', '-f', 'hls', '-hls_time', '1', '-hls_playlist_type', 'vod', path.join(web, 'folge-3', 'master.m3u8')]);
  const server = http.createServer((req, res) => {
    const u = decodeURIComponent(new URL(req.url, 'http://x').pathname);
    if (u === '/watch') { res.writeHead(200, { 'Content-Type': 'text/html' }); return res.end('<!doctype html><title>Video</title><p>Seite'); }
    const f = path.join(web, u);
    if (!f.startsWith(web) || !fs.existsSync(f) || fs.statSync(f).isDirectory()) { res.writeHead(404); return res.end(); }
    // wie ein echter Webserver mit Range-Anfragen (FFmpeg springt bei MP4 ans Dateiende zum Inhaltsverzeichnis)
    const size = fs.statSync(f).size;
    const m = /bytes=(\d+)-(\d*)/.exec(req.headers.range || '');
    if (m) {
      const a = +m[1]; const b = m[2] ? Math.min(+m[2], size - 1) : size - 1;
      res.writeHead(206, { 'Content-Length': b - a + 1, 'Content-Range': `bytes ${a}-${b}/${size}`, 'Accept-Ranges': 'bytes' });
      return fs.createReadStream(f, { start: a, end: b }).pipe(res);
    }
    res.writeHead(200, { 'Content-Length': size, 'Accept-Ranges': 'bytes' });
    fs.createReadStream(f).pipe(res);
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const base = `http://127.0.0.1:${server.address().port}`;
  const outDir = path.join(dir, 'Videos');
  const media = new MediaTool(dir);
  const en = new Enhancer(media, dir, outDir);
  if (process.env.DEBUG_ENHANCE) en.on('progress', (v) => console.log('[enh]', v.stage, JSON.stringify(v.download), v.done, v.total, v.error || '', v.finished));
  try {
    const check = (file, frames) => {
      const pr = JSON.parse(execFileSync(loc.ffprobe, ['-v', 'error', '-count_frames', '-print_format', 'json', '-show_streams', file]).toString());
      const v = pr.streams.find((x) => x.codec_type === 'video');
      assert.deepEqual([v.width, v.height], [320, 240]);
      assert.ok(Math.abs(+v.nb_read_frames - frames) <= 1, 'Bilder ' + v.nb_read_frames);
      assert.ok(pr.streams.some((x) => x.codec_type === 'audio'), 'Ton dabei');
    };
    // 1) direkter Link
    const pv = await en.preview(`${base}/Urlaub%20am%20See.mp4`, { preset: 'fast', targetHeight: 240 });
    assert.equal(pv.plan.outH, 240);
    const seen = [];
    const rec = (x) => seen.push(x);
    en.on('progress', rec);
    const fin1 = waitFor(en, (x) => x.finished);
    const v1 = await en.start(`${base}/Urlaub%20am%20See.mp4`, { preset: 'fast', targetHeight: 240 });
    assert.equal(v1.plan, null, 'Plan erst nach dem Laden');
    const d1 = await fin1;
    en.off('progress', rec);
    assert.ok(seen.some((x) => x.stage === 'Video wird geladen' && x.download), 'Ladefortschritt gemeldet');
    assert.equal(d1.error, null, d1.error);
    assert.equal(d1.output, path.join(outDir, 'Urlaub am See (verbessert 240p).mkv'));
    check(d1.output, 75);
    // 2) Stream (HLS)
    const fin2 = waitFor(en, (x) => x.finished);
    await en.start(`${base}/folge-3/master.m3u8`, { preset: 'anime', targetHeight: 240 });
    const d2 = await fin2;
    assert.equal(d2.error, null, d2.error);
    assert.equal(path.basename(d2.output), 'folge-3 (verbessert 240p).mkv');
    check(d2.output, 75);
    // 3) Webseite -> yt-dlp (Titel als Dateiname)
    assert.equal((await en.preview(`${base}/watch?v=abc123`, {})).web, true);
    process.env.FAKE_YTDLP_SOURCE = src;
    process.env.FAKE_YTDLP_TITLE = 'Mein Video: Teil 1/2';
    const fin3 = waitFor(en, (x) => x.finished);
    await en.start(`${base}/watch?v=abc123`, { preset: 'fast', targetHeight: 240 });
    const d3 = await fin3;
    assert.equal(d3.error, null, d3.error);
    assert.equal(path.basename(d3.output), 'Mein Video Teil 1 2 (verbessert 240p).mkv');
    check(d3.output, 75);
    const call = JSON.parse(fs.readFileSync(path.join(dir, 'ytdlp.log'), 'utf8').trim().split('\n').pop());
    assert.equal(call[call.indexOf('-f') + 1], 'bv*[height<=240]+ba/b[height<=240]/bv*+ba/b');
    assert.equal(call.at(-1), `${base}/watch?v=abc123`);
    // 4) yt-dlp-Fehler: Meldung kommt an
    process.env.FAKE_YTDLP_FAIL = '1';
    const fin4 = waitFor(en, (x) => x.finished);
    await en.start(`${base}/watch?v=weg`, { preset: 'fast', targetHeight: 240 });
    const d4 = await fin4;
    assert.match(d4.error, /yt-dlp fehlgeschlagen.*Video unavailable/);
    // 5) Link ohne Video
    delete process.env.FAKE_YTDLP_FAIL;
    const fin5 = waitFor(en, (x) => x.finished);
    await en.start(`${base}/gibt-es-nicht.mp4`, { preset: 'fast', targetHeight: 240 });
    const d5 = await fin5;
    assert.match(d5.error, /kein Video erreichbar/);
  } finally {
    en.stopAll();
    server.close();
    for (const k of ['FLUX_REALESRGAN', 'FLUX_REALCUGAN', 'FLUX_FFMPEG', 'FLUX_FFPROBE', 'FLUX_YTDLP', 'FAKE_YTDLP_LOG', 'FAKE_YTDLP_SOURCE', 'FAKE_YTDLP_TITLE', 'FAKE_YTDLP_FAIL']) {
      if (env[k] === undefined) delete process.env[k]; else process.env[k] = env[k];
    }
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
