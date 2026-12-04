'use strict';
// Ausschnitt speichern: FFmpeg-Argumente, Dateiendungen, Fortschritt; mit installiertem FFmpeg auch echte Ausschnitte (MP4, schnell, GIF, Ton).
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');
const { outExt, clipArgs, parseProgress, partName, ClipExporter } = require('../src/main/clip-export');

const FF = ['/usr/bin/ffmpeg', '/usr/local/bin/ffmpeg'].find((f) => fs.existsSync(f));

test('Dateiendungen je Format', () => {
  assert.equal(outExt('mp4', 'C:\\a\\film.mkv'), 'mp4');
  assert.equal(outExt('gif', 'film.mkv'), 'gif');
  assert.equal(outExt('audio', 'film.avi'), 'm4a');
  assert.equal(outExt('copy', 'film.MKV'), 'mkv', 'schnell behält den Container');
  assert.equal(outExt('copy', 'film.mp4'), 'mp4');
  assert.equal(outExt('copy', 'aufnahme.m2ts'), 'ts');
  assert.equal(outExt('copy', 'alt.avi'), 'mkv', 'unbekannte Container -> MKV');
  assert.equal(outExt('???', 'x.mp4'), 'mp4');
});

test('FFmpeg-Argumente', () => {
  const mp4 = clipArgs({ file: 'in.mkv', start: 12.5, end: 20, format: 'mp4', audio: 1 }, 'out.mp4');
  const at = (k) => mp4[mp4.indexOf(k) + 1];
  assert.equal(at('-ss'), '12.500');
  assert.equal(at('-t'), '7.500');
  assert.ok(mp4.indexOf('-ss') < mp4.indexOf('-i'), 'schnelles Suchen vor -i');
  assert.ok(mp4.includes('0:a:1?'), 'gewählte Tonspur');
  assert.equal(at('-c:v'), 'libx264');
  assert.equal(mp4[mp4.length - 1], 'out.mp4');
  assert.ok(mp4.includes('pipe:1'), 'Fortschritt über stdout');

  const copy = clipArgs({ file: 'in.mkv', start: 0, end: 5, format: 'copy' }, 'o.mkv');
  assert.equal(copy[copy.indexOf('-c') + 1], 'copy');
  assert.ok(copy.includes('0:a:0?'));

  const gif = clipArgs({ file: 'in.mp4', start: 1, end: 3, format: 'gif', gifWidth: 5000, gifFps: 99 }, 'o.gif');
  const fc = gif[gif.indexOf('-filter_complex') + 1];
  assert.match(fc, /fps=30,scale=1280:-2/, 'Breite und Bildrate begrenzt');
  assert.match(fc, /palettegen/);
  assert.ok(gif.includes('-an'));

  const aud = clipArgs({ file: 'in.mp4', start: 1, end: 3, format: 'audio', audio: 2 }, 'o.m4a');
  assert.ok(aud.includes('-vn') && aud.includes('0:a:2'));

  // Ende vor Anfang -> mindestens 0,1 s; negative Zeiten -> 0
  const bad = clipArgs({ file: 'x', start: -5, end: -9, format: 'mp4' }, 'o');
  assert.equal(bad[bad.indexOf('-ss') + 1], '0.000');
  assert.equal(bad[bad.indexOf('-t') + 1], '0.100');
});

test('Fortschritt aus -progress', () => {
  assert.equal(parseProgress('frame=10\nout_time_us=2500000\nprogress=continue\n', 10), 0.25);
  assert.equal(parseProgress('out_time_ms=12000000\n', 10), 1, 'begrenzt auf 1');
  assert.equal(parseProgress('bitrate=1\n', 10), null);
  assert.equal(parseProgress('out_time_us=1000000\nprogress=end\n', 10), 1);
});

test('echte Ausschnitte mit FFmpeg', { timeout: 120000 }, async (t) => {
  if (!FF) return t.skip('FFmpeg nicht gefunden');
  const probe = path.join(path.dirname(FF), 'ffprobe');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-clip-'));
  const src = path.join(work, 'quelle.mkv');
  const chap = path.join(work, 'chap.txt');
  fs.writeFileSync(chap, ';FFMETADATA1\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=0\nEND=4000\ntitle=Eins\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=4000\nEND=8000\ntitle=Zwei\n');
  execFileSync(FF, ['-hide_banner', '-loglevel', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=s=320x180:r=25:d=8', '-f', 'lavfi', '-i', 'sine=f=440:d=8',
    '-f', 'lavfi', '-i', 'sine=f=880:d=8', '-i', chap, '-map', '0', '-map', '1', '-map', '2', '-map_chapters', '3', '-c:v', 'libx264', '-preset', 'ultrafast', '-g', '25', '-c:a', 'aac', '-shortest', src]);
  const info = (f) => JSON.parse(execFileSync(probe, ['-v', 'error', '-show_entries', 'format=duration:stream=codec_type,codec_name,width', '-of', 'json', f], { encoding: 'utf8' }));
  const ex = new ClipExporter();
  const cases = [
    ['mp4', 'a.mp4', (j) => { assert.deepStrictEqual(j.streams.map((s) => s.codec_name), ['h264', 'aac']); assert.ok(Math.abs(j.format.duration - 3) < 0.15, 'genau 3 s: ' + j.format.duration); }],
    ['copy', 'b.mkv', (j) => { assert.deepStrictEqual(j.streams.map((s) => s.codec_type), ['video', 'audio']); assert.ok(j.format.duration > 2 && j.format.duration < 4.2, 'ungefähr 3 s: ' + j.format.duration); }],
    ['gif', 'c.gif', (j) => { assert.equal(j.streams[0].codec_name, 'gif'); assert.equal(j.streams[0].width, 480); assert.equal(j.streams.length, 1); }],
    ['audio', 'd.m4a', (j) => { assert.deepStrictEqual(j.streams.map((s) => s.codec_name), ['aac']); assert.ok(Math.abs(j.format.duration - 3) < 0.15); }]
  ];
  for (const [format, name, check] of cases) {
    const out = path.join(work, name);
    const prog = [];
    const r = await ex.run(FF, { file: src, start: 2, end: 5, format, audio: 1 }, out, (f) => prog.push(f));
    assert.equal(r, out);
    assert.ok(fs.statSync(out).size > 1000, format + ' geschrieben');
    assert.ok(prog.length && prog[prog.length - 1] === 1, format + ': Fortschritt endet bei 100 %');
    check(info(out));
    assert.equal(ex.busy, false);
  }
  // zweite Tonspur (880 Hz) gewählt: Lautstärke-Analyse wäre aufwendig – Zahl der Tonspuren genügt (genau eine)
  // Abbrechen
  const long = ex.run(FF, { file: src, start: 0, end: 8, format: 'gif', gifWidth: 1280, gifFps: 30 }, path.join(work, 'e.gif'));
  assert.equal(ex.busy, true);
  await assert.rejects(ex.run(FF, { file: src, start: 0, end: 1, format: 'mp4' }, path.join(work, 'f.mp4')), /schon/);
  ex.cancel();
  await assert.rejects(long, /Abgebrochen/);
  assert.ok(!fs.existsSync(path.join(work, 'e.gif')) && !fs.existsSync(path.join(work, 'e.part.gif')), 'abgebrochen: keine (halbe) Datei');
  // Fehler: Datei fehlt
  await assert.rejects(ex.run(FF, { file: path.join(work, 'fehlt.mkv'), start: 0, end: 1, format: 'mp4' }, path.join(work, 'g.mp4')), /fehlt\.mkv|No such file/);
  assert.ok(!fs.existsSync(path.join(work, 'g.part.mp4')), 'Fehler: keine halbe Datei');
  fs.rmSync(work, { recursive: true, force: true });
});

test('Absturz beim Speichern: keine halbe Datei, erneut speichern', { timeout: 120000 }, async (t) => {
  if (!FF) return t.skip('FFmpeg nicht gefunden');
  assert.equal(partName('C:\\Videos\\Film (00-02 bis 00-05).mp4'), 'C:\\Videos\\Film (00-02 bis 00-05).part.mp4');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-clip-crash-'));
  const src = path.join(work, 'quelle.mp4');
  execFileSync(FF, ['-hide_banner', '-loglevel', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=s=640x360:r=30:d=8', '-c:v', 'libx264', '-preset', 'ultrafast', src]);
  const state = path.join(work, 'userData', 'clip-pending.json');
  const out = path.join(work, 'Ausschnitt.gif');
  const { spawn } = require('child_process');
  const kid = spawn(process.execPath, [path.join(__dirname, 'fixtures', 'clip-worker.js'), FF, state, src, out, 'gif'], { stdio: ['ignore', 'pipe', 'inherit'] });
  await new Promise((resolve, reject) => {
    let buf = '';
    kid.stdout.on('data', (d) => {
      buf += d;
      const lines = buf.split('\n');
      buf = lines.pop();
      for (const l of lines) {
        const v = JSON.parse(l);
        if (v.done || v.error) reject(new Error('zu früh fertig: ' + l));
        if (v.f > 0.05 && !kid.killed) { kid.kill('SIGKILL'); resolve(); }
      }
    });
    kid.on('exit', () => resolve());
  });
  if (kid.exitCode === null && !kid.signalCode) await new Promise((r) => kid.once('exit', r));
  // FFmpeg des abgestürzten Prozesses kurz auslaufen lassen (stirbt mit der Pipe)
  await new Promise((r) => setTimeout(r, 300));
  assert.ok(!fs.existsSync(out), 'kein halbes Ergebnis unter dem richtigen Namen');
  assert.ok(fs.existsSync(state), 'Auftrag gemerkt');
  // „Neustart“
  const ex = new ClipExporter(state);
  const p = ex.takePending();
  assert.deepEqual([p.name, p.format, p.sourceOk, p.start, p.end], ['Ausschnitt.gif', 'gif', true, 0, 8]);
  assert.ok(!fs.existsSync(partName(out)), 'halbe Zwischendatei gelöscht');
  assert.ok(!fs.existsSync(state), 'nur einmal angeboten');
  assert.equal(new ClipExporter(state).takePending(), null);
  const prog = [];
  const r = await ex.redo(FF, (f) => prog.push(f));
  assert.equal(r, out);
  assert.ok(fs.statSync(out).size > 10000, 'neu gespeichert');
  assert.ok(prog.length && prog[prog.length - 1] === 1);
  assert.ok(!fs.existsSync(state) && !fs.existsSync(partName(out)));
  await assert.rejects(ex.redo(FF), /Nichts/);
  fs.rmSync(work, { recursive: true, force: true });
});
