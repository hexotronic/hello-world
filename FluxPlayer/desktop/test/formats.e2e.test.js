'use strict';
// Formate in der ganzen App: viele Container/Codecs als Datei und als Link – mit FFmpeg läuft alles mit Bild und Ton
// (Chromium direkt, sonst Kompatibilitätsmodus, auch als Rückfall, wenn Chromium eine Spur stumm/schwarz lässt);
// ohne FFmpeg nie schwarzes Bild/stummer Ton, sondern ein Hinweis mit dem Codec; fehlt FFmpeg, wird es automatisch
// geladen (hier von einem lokalen Testserver) und das Video startet danach von selbst.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/formats.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const { execFileSync } = require('child_process');
const { locate } = require('../src/main/media/ffmpeg');

let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }
const ELECTRON = process.env.FLUX_ELECTRON;

/** [Datei, ffmpeg-Argumente] – 4 s Testbild + Ton */
const SAMPLES = [
  ['Xvid MP3.avi', ['-c:v', 'mpeg4', '-vtag', 'XVID', '-q:v', '4', '-c:a', 'libmp3lame']],
  ['Windows Media.wmv', ['-c:v', 'wmv2', '-c:a', 'wmav2']],
  ['Flash.flv', ['-c:v', 'flv1', '-c:a', 'libmp3lame', '-ar', '44100']],
  ['Real.rm', ['-c:v', 'rv20', '-c:a', 'ac3']],
  ['DVD.vob', ['-c:v', 'mpeg2video', '-c:a', 'ac3']],
  ['Fernsehen.ts', ['-c:v', 'libx264', '-c:a', 'ac3']],
  ['Film HEVC 10 Bit DTS.mkv', ['-c:v', 'libx265', '-pix_fmt', 'yuv420p10le', '-x265-params', 'log-level=error', '-c:a', 'dca', '-strict', '-2']],
  ['Film AC3.mkv', ['-c:v', 'libx264', '-c:a', 'ac3']],
  ['Handy HEVC.mp4', ['-c:v', 'libx265', '-tag:v', 'hvc1', '-x265-params', 'log-level=error', '-c:a', 'aac']],
  ['Alt DivX.mp4', ['-c:v', 'mpeg4', '-c:a', 'aac']],
  ['Schnitt ProRes.mov', ['-c:v', 'prores_ks', '-c:a', 'pcm_s16le']],
  ['iPhone ALAC.mov', ['-c:v', 'libx264', '-c:a', 'alac']],
  ['Theora.ogv', ['-c:v', 'libtheora', '-c:a', 'libvorbis']],
  ['Web VP9.webm', ['-c:v', 'libvpx-vp9', '-deadline', 'realtime', '-cpu-used', '8', '-c:a', 'libopus']],
  ['Normal.mp4', ['-c:v', 'libx264', '-c:a', 'aac']]
];

function makeSamples(ffmpeg, dir) {
  const out = [];
  for (const [name, args] of SAMPLES) {
    const f = path.join(dir, name);
    try {
      execFileSync(ffmpeg, ['-hide_banner', '-loglevel', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=s=320x240:r=25:d=4', '-f', 'lavfi', '-i', 'sine=f=440:d=4:sample_rate=48000', ...args, '-shortest', f]);
      out.push(f);
    } catch (_) { console.log('Encoder fehlt, übersprungen:', name); }
  }
  return out;
}

/** Statischer Server mit Range-Anfragen (wie ein Webserver/NAS); zählt Anfragen je Pfad */
function serve(root) {
  return new Promise((resolve) => {
    const hits = {};
    const srv = http.createServer((req, res) => {
      const rel = decodeURIComponent(new URL(req.url, 'http://x').pathname).replace(/^\/+/, '');
      hits[rel] = (hits[rel] || 0) + 1;
      const f = path.join(root, rel);
      if (!rel || rel.includes('..') || !fs.existsSync(f)) { res.writeHead(404); res.end(); return; }
      const size = fs.statSync(f).size;
      const m = /bytes=(\d*)-(\d*)/.exec(req.headers.range || '');
      if (m) {
        let a = m[1] === '' ? size - Number(m[2]) : Number(m[1]);
        const b = m[1] === '' || m[2] === '' ? size - 1 : Math.min(size - 1, Number(m[2]));
        a = Math.max(0, a);
        res.writeHead(206, { 'Content-Range': `bytes ${a}-${b}/${size}`, 'Content-Length': b - a + 1, 'Accept-Ranges': 'bytes' });
        fs.createReadStream(f, { start: a, end: b }).pipe(res);
      } else {
        res.writeHead(200, { 'Content-Length': size, 'Accept-Ranges': 'bytes' });
        fs.createReadStream(f).pipe(res);
      }
    });
    srv.hits = hits;
    srv.listen(0, '127.0.0.1', () => resolve(srv));
  });
}

async function launch(env) {
  const userData = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-formats-'));
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: userData, ...env }
  });
  const page = await app.firstWindow();
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));
  await page.waitForSelector('#start:not([hidden])');
  await page.waitForFunction(() => typeof setS === 'function' && typeof vpnAllowsLoad === 'function' && typeof checkNativeDecode === 'function');
  await page.evaluate(() => setS({ frameGenMode: 'OFF', upscalerEnabled: false, resume: false }));
  return { app, page, errors, userData };
}

const title = (f) => path.basename(f).replace(/\.[^.]+$/, '');
async function open(app, page, src, asUrl) {
  // vorheriges Video anhalten: sonst zählt dessen Laufzeit, bevor das neue geladen ist
  await page.evaluate(() => { const v = document.querySelector('#video'); v.pause(); });
  if (asUrl) await page.evaluate(([u, t]) => playList([{ src: u, title: t, kind: 'url' }], 0), [src, title(decodeURIComponent(src))]);
  else await app.evaluate(({ BrowserWindow }, f) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [f]), src);
}
/** Spielt es (Zeit läuft über 3 s – nach der Prüfung bei 1,2 s) oder kommt ein Hinweis? */
async function outcome(page, t) {
  await page.waitForFunction((t) => {
    const v = document.querySelector('#video');
    if (document.querySelector('#title').textContent !== t) return false;
    const err = !document.querySelector('#error').hidden && document.querySelector('#error .err-text').textContent;
    return err || (v.currentTime > 3 && !v.paused);
  }, t, { timeout: 60000, polling: 150 });
  return page.evaluate(() => {
    const v = document.querySelector('#video');
    const err = !document.querySelector('#error').hidden ? document.querySelector('#error .err-text').textContent : '';
    return { err, w: v.videoWidth, audio: v.webkitAudioDecodedByteCount, mode: stream && stream.plan ? stream.plan.mode : 'native', button: !!document.querySelector('#error .err-extra [data-act="ffmpeg-download"]') };
  });
}

test('Formate: mit FFmpeg als Datei und als Link immer Bild und Ton', { timeout: 900000 }, async (t) => {
  const loc = locate(null);
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  if (!loc) return t.skip('ffmpeg/ffprobe nicht installiert');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-fmt-'));
  const files = makeSamples(loc.ffmpeg, dir);
  const srv = await serve(dir);
  const { app, page, errors } = await launch({ FLUX_FFMPEG: loc.ffmpeg, FLUX_FFPROBE: loc.ffprobe });
  try {
    const rows = [];
    for (const asUrl of [false, true]) {
      for (const f of files) {
        const src = asUrl ? `http://127.0.0.1:${srv.address().port}/${encodeURIComponent(path.basename(f))}` : f;
        await open(app, page, src, asUrl);
        const r = await outcome(page, title(f));
        rows.push(`${asUrl ? 'Link ' : 'Datei'} ${path.basename(f).padEnd(28)} ${r.err ? 'FEHLER ' + r.err : `${r.mode} ${r.w} px, Ton ${r.audio} B`}`);
        assert.equal(r.err, '', `${path.basename(f)} (${asUrl ? 'Link' : 'Datei'}): ${r.err}`);
        assert.ok(r.w > 0, `${path.basename(f)}: Bild`);
        assert.ok(r.audio > 0, `${path.basename(f)} (${asUrl ? 'Link' : 'Datei'}, ${r.mode}): Ton wird dekodiert`);
        await page.evaluate(() => document.querySelector('#video').pause());
      }
    }
    console.log(rows.join('\n'));
    // Links mit AC3/ALAC-Ton: erst direkt (Chromium spielt sie stumm), dann automatisch über FFmpeg
    assert.ok(rows.some((x) => /Link\s+Film AC3\.mkv\s+remux/.test(x)), 'AC3-Link wechselt in den Kompatibilitätsmodus');
    assert.ok(rows.some((x) => /Link\s+iPhone ALAC\.mov\s+remux/.test(x)), 'ALAC-Link wechselt in den Kompatibilitätsmodus');
    assert.ok(rows.some((x) => /Link\s+Normal\.mp4\s+native/.test(x)), 'normale Links bleiben direkt');
    assert.deepEqual(errors, []);
  } finally {
    await app.close();
    srv.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('Formate ohne FFmpeg: Hinweis mit Codec statt schwarz/stumm, dann FFmpeg automatisch laden', { timeout: 600000 }, async (t) => {
  const loc = locate(null);
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  if (!loc) return t.skip('ffmpeg/ffprobe nicht installiert');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-fmt0-'));
  const files = makeSamples(loc.ffmpeg, dir);
  const by = (n) => files.find((f) => path.basename(f) === n);
  try {
    // 1) ohne FFmpeg (und ohne automatisches Laden): was nicht geht, wird genau benannt
    {
      const { app, page, errors } = await launch({ FLUX_FFMPEG: path.join(dir, 'gibt-es-nicht') });
      try {
        const want = {
          'Film AC3.mkv': /Ton im Format Dolby Digital \(AC3\)/,
          'Film HEVC 10 Bit DTS.mkv': /Video im Format HEVC \(H\.265\) und Ton im Format DTS/,
          'Alt DivX.mp4': /Video im Format MPEG-4 Part 2 \(DivX\/Xvid\)/,
          'Schnitt ProRes.mov': /Video im Format ProRes/,
          'iPhone ALAC.mov': /Ton im Format Apple Lossless/,
          'Theora.ogv': /Video im Format Theora/,
          'Xvid MP3.avi': /„AVI“ kann der eingebaute Player nicht abspielen/
        };
        for (const [n, re] of Object.entries(want)) {
          if (!by(n)) continue;
          await open(app, page, by(n), false);
          const r = await outcome(page, title(n));
          assert.match(r.err, re, n);
          assert.match(r.err, /Kompatibilitätsmodus \(FFmpeg\)/);
        }
        for (const n of ['Normal.mp4', 'Web VP9.webm']) {
          await open(app, page, by(n), false);
          const r = await outcome(page, title(n));
          assert.equal(r.err, '', n);
          assert.ok(r.w > 0 && r.audio > 0, n + ': Bild und Ton ' + JSON.stringify(r));
        }
        assert.deepEqual(errors, []);
      } finally { await app.close(); }
    }

    // 2) FFmpeg fehlt, Windows-Fall: wird beim ersten Video, das es braucht, automatisch geladen (Testserver statt GitHub)
    const pkg = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-ffpkg-'));
    const z = path.join(pkg, 'ffmpeg-test.zip');
    try {
      execFileSync('python3', ['-c', `
import zipfile,sys
with zipfile.ZipFile(sys.argv[1],'w') as z:
    for n in ('ffmpeg','ffprobe'):
        z.writestr('ffmpeg-test-gpl-shared/bin/' + n, '#!/bin/sh\\nexec ' + sys.argv[2] + '/' + n + ' "$@"\\n', compress_type=zipfile.ZIP_DEFLATED)
    z.writestr('ffmpeg-test-gpl-shared/bin/ffplay', 'x')
    z.writestr('ffmpeg-test-gpl-shared/doc/README.txt', 'x')
`, z, path.dirname(loc.ffmpeg)]);
    } catch (_) { return t.skip('python3 fehlt'); }
    const srv = await serve(pkg);
    const { app, page, errors, userData } = await launch({ FLUX_FFMPEG: path.join(dir, 'gibt-es-nicht'), FLUX_FFMPEG_URL: `http://127.0.0.1:${srv.address().port}/ffmpeg-test.zip` });
    try {
      await page.evaluate(() => {
        window.__err = [];
        new MutationObserver(() => window.__err.push(document.querySelector('#error .err-text').textContent)).observe(document.querySelector('#error .err-text'), { childList: true, characterData: true, subtree: true });
      });
      await open(app, page, by('Film AC3.mkv'), false);
      const r = await outcome(page, 'Film AC3');
      const seen = await page.evaluate(() => window.__err);
      console.log('automatisch geladen:', r, seen.slice(0, 3));
      assert.equal(r.err, '', 'nach dem Laden startet das Video von selbst');
      assert.equal(r.mode, 'remux');
      assert.ok(r.w > 0 && r.audio > 0, 'Bild und Ton');
      assert.ok(seen.some((x) => /Ton im Format Dolby Digital \(AC3\)/.test(x)), 'zuerst der Grund');
      assert.ok(seen.some((x) => /Kompatibilitätsmodus wird eingerichtet/.test(x)), 'dann der Fortschritt');
      assert.equal(srv.hits['ffmpeg-test.zip'], 1, 'einmal geladen');
      const own = fs.readdirSync(path.join(userData, 'ffmpeg')).sort();
      assert.deepEqual(own, ['ffmpeg', 'ffprobe'], 'nur ffmpeg/ffprobe aus bin/ (kein ffplay, keine Doku)');
      // ab jetzt ohne erneutes Laden: AVI direkt über den Kompatibilitätsmodus
      await open(app, page, by('Xvid MP3.avi'), false);
      const r2 = await outcome(page, 'Xvid MP3');
      assert.equal(r2.err, '');
      assert.equal(r2.mode, 'transcode');
      assert.equal(srv.hits['ffmpeg-test.zip'], 1);
      // Einstellungen zeigen den Stand
      await page.evaluate(() => openPanel('playback'));
      await page.waitForSelector('#panel:not([hidden])');
      assert.match(await page.textContent('#panel'), /FFmpeg ist bereit/);
      assert.deepEqual(errors, []);
    } finally {
      await app.close();
      srv.close();
      fs.rmSync(pkg, { recursive: true, force: true });
    }
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
