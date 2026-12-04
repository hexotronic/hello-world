'use strict';
// Umwandeln & verkleinern: Argumente, Zielgröße, Dateinamen, Fortschritt; mit installiertem FFmpeg echte Umwandlungen
// (H.265 kleiner, MP4 H.264, 720p, Zielgröße in zwei Durchgängen, nur Ton), Abbrechen und Rückfall von Grafikkarte auf CPU.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');
const C = require('../src/main/convert');
const { MediaTool, locate } = require('../src/main/media/ffmpeg');

const info1080 = {
  duration: 600,
  video: { codec: 'h264', width: 1920, height: 1080, fps: 25, pixFmt: 'yuv420p', fieldOrder: 'progressive' },
  audio: { codec: 'ac3', channels: 6 },
  tracks: { audio: [{ codec: 'ac3', channels: 6 }, { codec: 'aac', channels: 2 }], subs: [] }
};

test('Argumente je Vorgabe', () => {
  const at = (a, k) => a[a.indexOf(k) + 1];
  // kleiner: H.265 mit CRF, alle Tonspuren (AC-3 → AAC 5.1), hvc1 für Apple-Geräte
  const small = C.convertArgs('in.mkv', info1080, { preset: 'small', quality: 'high' }, 'out.mp4.part', 'libx265').passes[0];
  assert.equal(at(small, '-c:v'), 'libx265');
  assert.equal(at(small, '-crf'), '25');
  assert.equal(at(small, '-tag:v'), 'hvc1');
  assert.ok(small.includes('0:a?'), 'alle Tonspuren');
  assert.equal(at(small, '-c:a'), 'aac');
  assert.equal(at(small, '-b:a'), '384k', '5.1 bekommt mehr Bitrate');
  assert.equal(at(small, '-f'), 'mp4');
  assert.equal(small[small.length - 1], 'out.mp4.part');
  assert.ok(!small.includes('-vf'), 'keine Skalierung, kein Deinterlacing');
  // Qualität „Sehr hoch“ = kleinerer CRF
  assert.equal(at(C.convertArgs('in', info1080, { preset: 'compat', quality: 'best' }, 'o', 'libx264').passes[0], '-crf'), '18');
  // Handy: 720p ohne eigene Wahl, kurze Seite (auch Hochkant)
  const phone = C.convertArgs('in', info1080, { preset: 'phone' }, 'o', 'libx264').passes[0];
  assert.match(at(phone, '-vf'), /scale=w='if\(gte\(iw,ih\),-2,720\)'/);
  assert.equal(at(phone, '-pix_fmt'), 'yuv420p');
  // nie hochskalieren
  const small480 = { ...info1080, video: { ...info1080.video, width: 640, height: 480 } };
  assert.ok(!C.convertArgs('in', small480, { preset: 'phone' }, 'o', 'libx264').passes[0].includes('-vf'));
  // Grafikkarte: NVENC mit -cq, QSV/AMF mit format-Filter
  const nv = C.convertArgs('in', info1080, { preset: 'compat' }, 'o', 'h264_nvenc').passes[0];
  assert.equal(at(nv, '-cq'), '21');
  const qsv = C.convertArgs('in', { ...info1080, video: { ...info1080.video, pixFmt: 'yuv420p10le' } }, { preset: 'small' }, 'o', 'hevc_qsv').passes[0];
  assert.match(at(qsv, '-vf'), /format=p010le/, '10 Bit bleibt bei H.265');
  // Zeilensprung → bwdif
  const tv = C.convertArgs('in', { ...info1080, video: { ...info1080.video, fieldOrder: 'tt' } }, { preset: 'compat' }, 'o', 'libx264').passes[0];
  assert.match(at(tv, '-vf'), /^bwdif/);
  // AAC wird kopiert
  const aac = { ...info1080, audio: { codec: 'aac', channels: 2 }, tracks: { audio: [{ codec: 'aac', channels: 2 }] } };
  assert.equal(at(C.convertArgs('in', aac, { preset: 'compat' }, 'o', 'libx264').passes[0], '-c:a'), 'copy');
  // Nur Ton
  const au = C.convertArgs('in', info1080, { preset: 'audio' }, 'o', '').passes[0];
  assert.ok(au.includes('-vn'));
  assert.equal(at(au, '-b:a'), '192k');
  assert.equal(C.convertArgs('in', { duration: 5, video: info1080.video, audio: null }, { preset: 'audio' }, 'o', '').error, 'Die Datei hat keinen Ton.');
});

test('Zielgröße: Bitrate, Auflösung senken, zu klein', () => {
  const p = C.sizePlan(info1080, 100); // 10 min in 100 MB
  assert.ok(p.videoK > 1100 && p.videoK < 1300, String(p.videoK));
  assert.equal(p.audioK, 128);
  assert.equal(p.height, 720, '1080p mit ~1,2 Mbit/s wäre matschig → 720p');
  const big = C.sizePlan(info1080, 2000);
  assert.equal(big.height, 0, 'genug Bitrate: Originalgröße');
  assert.match(C.sizePlan(info1080, 5).error, /mindestens etwa \d+ MB/);
  assert.match(C.sizePlan({ duration: 0, video: info1080.video }, 25).error, /Länge/);
  const two = C.convertArgs('in', info1080, { preset: 'size', targetMB: 100 }, 'o.part', 'libx264', '/tmp/log').passes;
  assert.equal(two.length, 2, 'zwei Durchgänge mit der CPU');
  assert.ok(two[0].includes('-pass') && two[0].includes('null'));
  assert.equal(two[1][two[1].indexOf('-pass') + 1], '2');
  assert.ok(two[1].includes('0:a:0?'), 'nur die erste Tonspur');
  const one = C.convertArgs('in', info1080, { preset: 'size', targetMB: 100 }, 'o.part', 'h264_nvenc', '/tmp/log').passes;
  assert.equal(one.length, 1, 'Grafikkarte: ein Durchgang');
  assert.ok(one[0].includes('-maxrate'));
  const x265 = C.convertArgs('in', info1080, { preset: 'size', targetMB: 100, codec: 'hevc' }, 'o.part', 'libx265', '/tmp/log').passes;
  assert.match(x265[0][x265[0].indexOf('-x265-params') + 1], /^pass=1:stats=/);
});

test('Dateinamen und Fortschritt', () => {
  const ex = new Set([path.join('/v', 'Film (klein).mp4')]);
  assert.equal(C.outName('/v/Film.mkv', { preset: 'small' }, (f) => ex.has(f)), path.join('/v', 'Film (klein 2).mp4'));
  assert.equal(C.outName('/v/Film.mkv', { preset: 'size', targetMB: 25 }, () => false), path.join('/v', 'Film (25 MB).mp4'));
  assert.equal(C.outName('/v/Film.mkv', { preset: 'audio', outDir: '/m' }, () => false), path.join('/m', 'Film (Ton).m4a'));
  assert.equal(C.outName('/v/Film.mkv', { preset: 'phone', height: 480 }, () => false), path.join('/v', 'Film (480p).mp4'));
  assert.deepEqual(C.parseProgress('frame=1\nout_time_us=1500000\nspeed=2.5x\nprogress=continue\n'), { t: 1.5, speed: 2.5 });
  assert.equal(C.parseProgress('progress=end\n').end, true);
});

const loc = locate(null);
const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-conv-'));
test.after(() => fs.rmSync(work, { recursive: true, force: true }));

function makeVideo(name, size = '1280x720', d = 4) {
  const f = path.join(work, name);
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', `testsrc2=s=${size}:r=25:d=${d}`, '-f', 'lavfi', '-i', `sine=f=440:d=${d}`,
    '-c:v', 'libx264', '-preset', 'ultrafast', '-qp', '10', '-pix_fmt', 'yuv420p', '-c:a', 'ac3', '-shortest', f]);
  return f;
}

function probe(f) {
  return JSON.parse(execFileSync(loc.ffprobe, ['-v', 'error', '-print_format', 'json', '-show_format', '-show_streams', f]).toString());
}

function waitAll(conv, ms = 120000) {
  return new Promise((resolve, reject) => {
    const t = setTimeout(() => reject(new Error('Zeitüberschreitung: ' + JSON.stringify(conv.list()))), ms);
    const check = () => {
      if (conv.jobs.every((j) => !['wait', 'run'].includes(j.state))) { clearTimeout(t); conv.off('update', check); resolve(conv.list()); }
    };
    conv.on('update', check);
    check();
  });
}

test('Echte Umwandlungen in der Warteschlange', { timeout: 300000 }, async (t) => {
  if (!loc) return t.skip('ffmpeg nicht installiert');
  const tool = new MediaTool(null);
  const src = makeVideo('Urlaub am Meer.mkv');
  const big = makeVideo('Hochformat.mp4', '1080x1920', 2);
  const used = [];
  const conv = new C.Converter({
    ffmpeg: loc.ffmpeg,
    probe: (f) => tool.probe(f, { deinterlace: false }),
    // erst „Grafikkarte“ melden (gibt es hier nicht) → Rückfall auf die CPU muss klappen
    encoder: async (codec) => { const e = codec === 'hevc' ? 'hevc_nvenc' : 'libx264'; used.push(e); return e; }
  });
  const updates = [];
  conv.on('update', (l) => updates.push(l));
  conv.add([src], { preset: 'small' });
  conv.add([src], { preset: 'compat' });
  conv.add([big], { preset: 'phone' });
  conv.add([src], { preset: 'size', targetMB: 0.3 });
  conv.add([src], { preset: 'audio' });
  const list = await waitAll(conv);
  assert.deepEqual(list.map((j) => j.state), ['done', 'done', 'done', 'done', 'done'], JSON.stringify(list.map((j) => j.error)));
  assert.ok(used.includes('hevc_nvenc'));

  const [small, compat, phone, size, audio] = list;
  assert.equal(path.basename(small.out), 'Urlaub am Meer (klein).mp4');
  const ps = probe(small.out);
  assert.equal(ps.streams[0].codec_name, 'hevc', 'nach Rückfall: x265');
  assert.equal(ps.streams[0].codec_tag_string, 'hvc1');
  assert.equal(ps.streams.find((s) => s.codec_type === 'audio').codec_name, 'aac', 'AC-3 → AAC');
  assert.equal(small.encoder, 'libx265');
  assert.ok(small.sizeOut > 0 && small.sizeOut < small.sizeIn, 'kleiner als das (fast verlustfreie) Original');

  const pc = probe(compat.out);
  assert.equal(pc.streams[0].codec_name, 'h264');
  assert.equal(pc.streams[0].pix_fmt, 'yuv420p');
  assert.equal(path.basename(compat.out), 'Urlaub am Meer (MP4).mp4');

  const pp = probe(phone.out);
  assert.deepEqual([pp.streams[0].width, pp.streams[0].height], [720, 1280], 'Hochkant: kurze Seite 720');

  // Zielgröße 0,3 MB für 4 s: zwei Durchgänge, Ergebnis nahe am Ziel (±25 %)
  assert.equal(size.passes, 2);
  const target = 0.3 * 1024 * 1024;
  assert.ok(Math.abs(size.sizeOut - target) / target < 0.25, `Größe ${size.sizeOut} statt ~${Math.round(target)}`);

  const pa = probe(audio.out);
  assert.equal(pa.streams.length, 1);
  assert.equal(pa.streams[0].codec_name, 'aac');
  assert.match(audio.out, /\(Ton\)\.m4a$/);

  // keine Reste (.part, Durchgangs-Protokolle)
  assert.deepEqual(fs.readdirSync(work).filter((f) => f.endsWith('.part')), []);
  assert.deepEqual(fs.readdirSync(os.tmpdir()).filter((f) => f.startsWith(`flux-conv-${process.pid}-`)), []);
  // Fortschritt wurde gemeldet
  assert.ok(updates.some((l) => l.some((j) => j.state === 'run' && j.progress > 0 && j.progress < 1)));
});

test('Abbrechen, Fehler, Warteschlange aufräumen', { timeout: 120000 }, async (t) => {
  if (!loc) return t.skip('ffmpeg nicht installiert');
  const tool = new MediaTool(null);
  const src = makeVideo('Lang.mkv', '1920x1080', 30);
  const conv = new C.Converter({ ffmpeg: loc.ffmpeg, probe: (f) => tool.probe(f, { deinterlace: false }), encoder: async (c) => C.SW[c] });
  const [a, b] = conv.add([src, src], { preset: 'small', quality: 'best' });
  // läuft erst einmal an
  await new Promise((r) => { const h = (l) => { if (l.some((j) => j.id === a && j.progress > 0)) { conv.off('update', h); r(); } }; conv.on('update', h); });
  assert.equal(conv.cancel(b), true, 'Wartenden abbrechen');
  assert.equal(conv.cancel(a), true, 'Laufenden abbrechen');
  const list = await waitAll(conv);
  assert.deepEqual(list.map((j) => j.state), ['cancelled', 'cancelled']);
  assert.ok(!fs.existsSync(path.join(work, 'Lang (klein).mp4')));
  assert.deepEqual(fs.readdirSync(work).filter((f) => f.endsWith('.part')), [], 'Teil-Datei gelöscht');

  // Fehler: Datei ohne Ton → „Nur Ton“ geht nicht; kaputte Datei
  const silent = path.join(work, 'Stumm.mp4');
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=320x240:r=25:d=1', '-c:v', 'libx264', '-preset', 'ultrafast', silent]);
  const broken = path.join(work, 'Kaputt.mp4');
  fs.writeFileSync(broken, 'kein Video');
  conv.add([silent], { preset: 'audio' });
  conv.add([broken], { preset: 'compat' });
  const l2 = await waitAll(conv);
  assert.equal(l2[2].state, 'error');
  assert.equal(l2[2].error, 'Die Datei hat keinen Ton.');
  assert.equal(l2[3].state, 'error');
  assert.ok(l2[3].error.length > 0);
  conv.remove();
  assert.equal(conv.list().length, 0, 'Erledigte entfernt');
});

test('Bausteine für Abschnitte: Lauf, Fortsetzen, Sprungprobe, Zusammenfügen', () => {
  const at = (a, k) => a[a.indexOf(k) + 1];
  const parts = C.videoParts(info1080, { preset: 'small' }, 'libx265');
  // erster Lauf: keine Sprungstelle, gemeinsame Zeitachse, Abschnitte als TS, Schlüsselbild an jeder Grenze
  const r1 = C.runArgs('in.mkv', parts, 'libx265', { t0: -0.006, from: C.OFF, seek: false, pass: 0, run: 1, seg: 30 });
  assert.ok(r1.includes('-copyts'));
  assert.ok(!r1.includes('-ss'));
  assert.equal(at(r1, '-vf'), 'setpts=PTS-(-10.006000)/TB');
  assert.equal(at(r1, '-segment_format'), 'mpegts');
  assert.equal(at(r1, '-segment_time'), '30');
  assert.equal(at(r1, '-force_key_frames'), 'expr:gte(t,n_forced*30)');
  assert.equal(at(r1, '-forced-idr'), '1');
  assert.equal(r1[r1.length - 1], 'r1-%05d.ts');
  assert.ok(!r1.includes('-tag:v'), 'hvc1 erst beim Zusammenfügen (TS kennt das nicht)');
  // Fortsetzen bei 130 s: Sprung 60 s davor, trim genau auf die Grenze (Zeitachse der Quelle)
  const r2 = C.runArgs('in.mkv', parts, 'libx265', { t0: 1.4, from: C.OFF + 130, seek: true, pass: 0, run: 2, startNo: 5, seg: 30 });
  assert.equal(at(r2, '-ss'), '70.000000');
  assert.ok(r2.includes('-noaccurate_seek'));
  assert.equal(at(r2, '-vf'), 'trim=start=131.399500,setpts=PTS-(-8.600000)/TB');
  assert.equal(at(r2, '-segment_start_number'), '5');
  assert.ok(!C.runArgs('in', parts, 'libx265', { t0: 0, from: C.OFF + 130, seek: false, pass: 0, run: 2 }).includes('-ss'), 'Probe misslungen: von vorn dekodieren');
  // Zeilensprung: bwdif vor trim (sieht die Bilder davor)
  const tv = C.videoParts({ ...info1080, video: { ...info1080.video, fieldOrder: 'tt' } }, { preset: 'phone' }, 'libx264');
  assert.match(at(C.runArgs('in', tv, 'libx264', { t0: 0, from: C.OFF + 40, seek: false, pass: 0, run: 2 }), '-vf'), /^bwdif=[^,]+,trim=start=[\d.]+,setpts=[^,]+,scale=/);
  // zwei Durchgänge: Durchgang 1 ohne Ausgabe, Protokoll relativ (Windows-Laufwerksbuchstaben stören x265-Parameter)
  const two = C.videoParts(info1080, { preset: 'size', targetMB: 100, codec: 'hevc' }, 'libx265');
  const p1 = C.runArgs('in', two, 'libx265', { t0: 0, from: C.OFF, pass: 1, passlog: 'pass1', run: 1 });
  assert.deepEqual(p1.slice(-3), ['-f', 'null', '-']);
  assert.equal(at(p1, '-x265-params'), 'pass=1:stats=pass1.log');
  // Sprungprobe + framemd5
  const probe = C.seekProbeArgs('in', parts, 0, C.OFF + 100, 60);
  assert.equal(at(probe, '-ss'), '40.000000');
  assert.equal(at(probe, '-f'), 'framemd5');
  assert.equal(C.parseFrameMd5('#format: frame checksums\n#tb 0: 1/90000\n#media_type 0: video\n0,    3601787,    3601787,     3003,   345600, eb00\n'), 3601787 / 90000);
  assert.equal(C.parseFrameMd5('nichts'), null);
  // Zusammenfügen: Bild kopiert (Versatz zum Ton), Ton/Kapitel aus der Quelle, hvc1
  const asm = C.assembleArgs('in.mkv', info1080, parts, 'concat:r1-00000.ts|r1-00001.ts', 0.29, 'out.mp4.part');
  assert.equal(at(asm, '-itsoffset'), '0.290000');
  assert.equal(at(asm, '-c:v'), 'copy');
  assert.equal(at(asm, '-tag:v'), 'hvc1');
  assert.ok(asm.includes('1:a?'), 'Ton aus der Quelle (zweite Eingabe)');
  assert.equal(at(asm, '-map_chapters'), '1');
  assert.deepEqual(C.readCsv(__filename).length >= 0, true);
});

/** Bilder (Zeitstempel) und Fehler beim Dekodieren */
function framesOf(f) {
  return JSON.parse(execFileSync(loc.ffprobe, ['-v', 'error', '-select_streams', 'v:0', '-show_entries', 'frame=pts_time', '-of', 'json', f]).toString()).frames.map((x) => Number(x.pts_time));
}

async function crashAndResume(t, src, preset, killAfter, expectSeek) {
  const { spawn } = require('child_process');
  const data = fs.mkdtempSync(path.join(work, 'daten-'));
  const env = { ...process.env, FLUX_CONVERT_SEG: '2', FLUX_CONVERT_SEEK_MARGIN: '3' };
  const old = { seg: process.env.FLUX_CONVERT_SEG, m: process.env.FLUX_CONVERT_SEEK_MARGIN };
  // 1) Umwandeln in einem eigenen Prozess, nach killAfter fertigen Abschnitten hart beenden (wie ein Absturz)
  const worker = spawn(process.execPath, [path.join(__dirname, 'fixtures', 'convert-worker.js'), data, src, preset], { env, stdio: ['ignore', 'pipe', 'inherit'] });
  const jobsDir = path.join(data, 'convert', 'jobs');
  const killed = await new Promise((resolve) => {
    const iv = setInterval(() => {
      try {
        const id = fs.readdirSync(jobsDir)[0];
        const n = id ? C.readCsv(path.join(jobsDir, id, 'run1.csv')).length : 0;
        if (n >= killAfter) { clearInterval(iv); worker.kill('SIGKILL'); resolve(n); }
      } catch (_) { /* noch nicht da */ }
    }, 15);
    worker.on('close', () => { clearInterval(iv); resolve(0); });
  });
  assert.ok(killed >= killAfter, 'Prozess wurde mitten im Umwandeln beendet');
  const id = fs.readdirSync(jobsDir)[0];
  const st1 = JSON.parse(fs.readFileSync(path.join(jobsDir, id, 'job.json'), 'utf8'));
  assert.equal(st1.videoDone, false);
  // 2) „Neustart“: Warteschlange wiederherstellen – unterbrochen und angehalten
  process.env.FLUX_CONVERT_SEG = '2';
  process.env.FLUX_CONVERT_SEEK_MARGIN = '3';
  const tool = new MediaTool(null);
  const conv = new C.Converter({ ffmpeg: loc.ffmpeg, ffprobe: loc.ffprobe, probe: (f) => tool.probe(f, { deinterlace: false }), encoder: async (c) => C.SW[c] }, data);
  for (const [k, v] of [['FLUX_CONVERT_SEG', old.seg], ['FLUX_CONVERT_SEEK_MARGIN', old.m]]) { if (v === undefined) delete process.env[k]; else process.env[k] = v; }
  const l0 = conv.list();
  assert.equal(l0.length, 1);
  assert.equal(l0[0].state, 'paused');
  assert.equal(l0[0].interrupted, true);
  assert.ok(l0[0].progress > 0, 'Fortschritt bleibt sichtbar');
  // 3) Fortsetzen: Lauf 2 beginnt am Ende des letzten fertigen Abschnitts
  let run2 = null;
  const iv = setInterval(() => {
    const st = (() => { try { return JSON.parse(fs.readFileSync(path.join(jobsDir, id, 'job.json'), 'utf8')); } catch (_) { return null; } })();
    if (st && st.runs.length >= 2 && !run2) run2 = { ...st.runs[1], done: st.done.length };
  }, 10);
  conv.resume();
  const list = await waitAll(conv);
  clearInterval(iv);
  assert.equal(list[0].state, 'done', list[0].error);
  assert.ok(run2, 'zweiter Lauf gestartet');
  assert.ok(run2.from > C.OFF + 1 && run2.done >= killAfter - 1, `fortgesetzt bei ${run2.from - C.OFF} s nach ${run2.done} Abschnitten`);
  assert.equal(run2.seek, expectSeek, 'Sprung in die Quelle ' + (expectSeek ? 'genutzt' : 'verworfen (Probe)'));
  assert.ok(!fs.existsSync(path.join(jobsDir, id)), 'Zwischenstand aufgeräumt');
  // 4) Ergebnis: jedes Bild genau einmal, gleichmäßige Zeitstempel, Ton dabei, sauber dekodierbar
  const out = list[0].out;
  const a = framesOf(out);
  const b = framesOf(src);
  assert.equal(a.length, b.length, 'gleich viele Bilder');
  let maxd = 0;
  for (let i = 1; i < a.length; i++) maxd = Math.max(maxd, Math.abs((a[i] - a[0]) - (b[i] - b[0])));
  assert.ok(maxd < 0.002, 'Zeitstempel wie in der Quelle, Abweichung ' + maxd);
  const pr = probe(out);
  assert.ok(pr.streams.some((s) => s.codec_type === 'audio'), 'Ton übernommen');
  assert.ok(Math.abs(Number(pr.format.duration) - Number(probe(src).format.duration)) < 0.15, 'Dauer');
  const errs = execFileSync(loc.ffmpeg, ['-v', 'error', '-i', out, '-f', 'null', '-'], { stdio: ['ignore', 'pipe', 'pipe'] }).toString();
  assert.equal(errs.trim(), '', 'ohne Dekodierfehler');
  t.diagnostic(`abgebrochen nach ${killed} Abschnitten, fortgesetzt bei ${(run2.from - C.OFF).toFixed(2)} s, Sprung ${run2.seek}`);
  return pr;
}

test('Absturz mitten im Umwandeln: Fortsetzen ab dem letzten fertigen Abschnitt (bildgenau)', { timeout: 300000 }, async (t) => {
  if (!loc) return t.skip('ffmpeg nicht installiert');
  // MKV mit B-Bildern und AC-3, H.265 (langsam genug zum Abbrechen); Sprung in die Quelle klappt
  const mkv = path.join(work, 'Film.mkv');
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=640x360:r=25:d=24', '-f', 'lavfi', '-i', 'sine=f=330:d=24',
    '-c:v', 'libx264', '-preset', 'ultrafast', '-bf', '3', '-g', '50', '-c:a', 'ac3', '-shortest', mkv]);
  const pr = await crashAndResume(t, mkv, 'small', 4, true);
  assert.equal(pr.streams[0].codec_name, 'hevc');
  assert.equal(pr.streams[0].codec_tag_string, 'hvc1');
  // Fernseh-Aufnahme (TS): Ton beginnt vor dem Bild, Schlüsselbilder nur alle 10 s -> beim Fortsetzen nach ~6 s
  // fände der Sprung kein Schlüsselbild davor: die Probe verwirft ihn, es wird von vorn dekodiert
  const ts = path.join(work, 'Aufnahme.ts');
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=640x360:r=30000/1001:d=24', '-f', 'lavfi', '-i', 'sine=f=440:d=24.3',
    '-filter_complex', '[0:v]setpts=PTS+0.3/TB[v]', '-map', '[v]', '-map', '1:a', '-c:v', 'libx264', '-preset', 'ultrafast', '-bf', '2', '-g', '300', '-c:a', 'aac', '-f', 'mpegts', ts]);
  const p2 = await crashAndResume(t, ts, 'small', 3, false);
  const vs = p2.streams.find((s) => s.codec_type === 'video');
  const as = p2.streams.find((s) => s.codec_type === 'audio');
  assert.ok(Math.abs((Number(vs.start_time) - Number(as.start_time)) - 0.3) < 0.03, `Bild 0,3 s nach dem Ton: ${vs.start_time} / ${as.start_time}`);
});

test('Pausieren und Fortsetzen; Beenden hält an; Helfer eines Absturzes werden beendet', { timeout: 300000 }, async (t) => {
  if (!loc) return t.skip('ffmpeg nicht installiert');
  const { killOrphans, alive } = require('../src/main/jobstore');
  // verwaiste Helfer: nur Prozesse im Arbeitsordner werden beendet
  const { spawn } = require('child_process');
  const jd = fs.mkdtempSync(path.join(work, 'job-'));
  const mine = spawn(process.execPath, ['-e', 'setTimeout(()=>{}, 60000)'], { cwd: jd });
  const other = spawn(process.execPath, ['-e', 'setTimeout(()=>{}, 60000)'], { cwd: work });
  await new Promise((r) => setTimeout(r, 200));
  assert.equal(killOrphans([mine.pid, other.pid, 999999], jd), 1);
  await new Promise((r) => setTimeout(r, 200));
  assert.equal(alive(mine.pid), false);
  assert.equal(alive(other.pid), true);
  other.kill('SIGKILL');

  const src = path.join(work, 'Pause.mkv');
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=640x360:r=25:d=16', '-f', 'lavfi', '-i', 'sine=f=330:d=16',
    '-c:v', 'libx264', '-preset', 'ultrafast', '-c:a', 'aac', '-shortest', src]);
  const data = fs.mkdtempSync(path.join(work, 'daten-'));
  process.env.FLUX_CONVERT_SEG = '2';
  const tool = new MediaTool(null);
  const mk = () => new C.Converter({ ffmpeg: loc.ffmpeg, ffprobe: loc.ffprobe, probe: (f) => tool.probe(f, { deinterlace: false }), encoder: async (c) => C.SW[c] }, data);
  const conv = mk();
  delete process.env.FLUX_CONVERT_SEG;
  const [id] = conv.add([src], { preset: 'small' });
  const dir = path.join(data, 'convert', 'jobs', id);
  await new Promise((r) => { const iv = setInterval(() => { if (C.readCsv(path.join(dir, 'run1.csv')).length >= 2) { clearInterval(iv); r(); } }, 15); });
  conv.pause();
  await new Promise((r) => { const h = (l) => { if (l[0].state === 'paused') { conv.off('update', h); r(); } }; conv.on('update', h); });
  const p1 = conv.list()[0];
  assert.ok(p1.progress > 0 && p1.progress < 1);
  assert.ok(C.readCsv(path.join(dir, 'run1.csv')).length >= 2, 'fertige Abschnitte bleiben');
  // Warteschlange bleibt angehalten, neue Aufträge warten
  conv.add([src], { preset: 'audio' });
  await new Promise((r) => setTimeout(r, 300));
  assert.deepEqual(conv.list().map((j) => [j.state, j.held]), [['paused', false], ['wait', true]]);
  conv.resume();
  const list = await waitAll(conv);
  assert.deepEqual(list.map((j) => j.state), ['done', 'done'], JSON.stringify(list.map((j) => j.error)));
  assert.equal(framesOf(list[0].out).length, 400, 'alle Bilder');
  // Beenden während des Umwandelns: Zustand „unterbrochen“ steht sofort auf der Platte
  const [id2] = conv.add([src], { preset: 'compat' });
  await new Promise((r) => { const iv = setInterval(() => { if (C.readCsv(path.join(data, 'convert', 'jobs', id2, 'run1.csv')).length >= 1) { clearInterval(iv); r(); } }, 10); });
  conv.shutdown();
  const saved = JSON.parse(fs.readFileSync(path.join(data, 'convert', 'queue.json'), 'utf8')).jobs.find((j) => j.id === id2);
  assert.deepEqual([saved.state, saved.interrupted], ['paused', true]);
  await new Promise((r) => setTimeout(r, 300));
  const again = mk();
  assert.equal(again.list().find((j) => j.id === id2).state, 'paused');
  again.cancel(id2);
  assert.equal(again.list().find((j) => j.id === id2).state, 'cancelled');
  await new Promise((r) => setTimeout(r, 200));
  assert.ok(!fs.existsSync(path.join(data, 'convert', 'jobs', id2)), 'Abbrechen löscht den Zwischenstand');
});
