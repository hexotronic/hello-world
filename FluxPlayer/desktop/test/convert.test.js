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
