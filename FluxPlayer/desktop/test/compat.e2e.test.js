'use strict';
// Kompatibilitätsmodus in der ganzen App: AVI (Xvid + MP3) abspielen, spulen, Frame-Generierung läuft;
// Halbbild-Video einer alten Kamera wird erkannt und mit 50 Bildern/s abgespielt; ohne FFmpeg ein klarer Hinweis. Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/compat.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');
const { locate } = require('../src/main/media/ffmpeg');

let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }
const ELECTRON = process.env.FLUX_ELECTRON;

async function launch(env) {
  const userData = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-compat-'));
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: userData, ...env }
  });
  const page = await app.firstWindow();
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));
  await page.waitForSelector('#start:not([hidden])');
  await page.waitForFunction(() => typeof setS === 'function');
  return { app, page, errors };
}

test('AVI über den Kompatibilitätsmodus', { timeout: 240000 }, async (t) => {
  const loc = locate(null);
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  if (!loc) return t.skip('ffmpeg/ffprobe nicht installiert');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-avi-'));
  const avi = path.join(dir, 'Urlaub 2009.avi');
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=320x240:r=25:d=10', '-f', 'lavfi', '-i', 'sine=f=440:d=10',
    '-c:v', 'mpeg4', '-vtag', 'XVID', '-q:v', '4', '-c:a', 'libmp3lame', '-shortest', avi]);

  // 1) ohne FFmpeg: verständlicher Hinweis statt Fehler
  {
    const { app, page } = await launch({ FLUX_FFMPEG: path.join(dir, 'gibt-es-nicht') });
    try {
      await app.evaluate(({ BrowserWindow }, f) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [f]), avi);
      await page.waitForSelector('#error:not([hidden])', { timeout: 15000 });
      assert.match(await page.textContent('#error .err-text'), /AVI.*Kompatibilitätsmodus/s);
    } finally { await app.close(); }
  }

  // 2) mit FFmpeg: spielt, kennt die Dauer, Spulen startet ab der Zielstelle, Frame-Generierung arbeitet
  const { app, page, errors } = await launch({ FLUX_FFMPEG: loc.ffmpeg, FLUX_FFPROBE: loc.ffprobe });
  try {
    await page.evaluate(() => setS({ frameGenMode: 'MOTION', upscalerEnabled: false }));
    await app.evaluate(({ BrowserWindow }, f) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [f]), avi);
    await page.waitForFunction(() => { const v = document.querySelector('#video'); return v.currentTime > 1 && !v.paused; }, null, { timeout: 60000 });
    const st = await page.evaluate(() => ({ dur: document.querySelector('#video').duration, w: document.querySelector('#video').videoWidth, title: document.querySelector('#title').textContent, src: document.querySelector('#video').src, err: !document.querySelector('#error').hidden }));
    console.log('AVI', st);
    assert.equal(st.err, false);
    assert.ok(Math.abs(st.dur - 10) < 0.3, 'Dauer bekannt: ' + st.dur);
    assert.equal(st.w, 320);
    assert.equal(st.title, 'Urlaub 2009');
    assert.match(st.src, /^blob:/, 'über MediaSource');
    // Spulen in den noch nicht geladenen Bereich
    await page.evaluate(() => { document.querySelector('#video').currentTime = 7; });
    await page.waitForFunction(() => document.querySelector('#video').currentTime > 7.3, null, { timeout: 30000 });
    await page.waitForFunction(() => R.stats.generatedPct > 0, null, { timeout: 15000 }).catch(() => {});
    const stats = await page.evaluate(() => R.stats);
    console.log('Frame-Generierung', stats.active, stats.generatedPct, stats.source);
    assert.ok(stats.generatedPct > 0, 'Zwischenbilder werden erzeugt');
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-compat-avi.png') });

    // 3) alte Kamera (MPEG-2, Halbbilder, 25i): erkannt, Hinweis, FFmpeg trennt die Halbbilder -> 50 Bilder/s
    const mpg = path.join(dir, 'Camcorder 1998.mpg');
    execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=720x576:r=50:d=14', '-vf', 'tinterlace=mode=interleave_top,setfield=tff',
      '-flags', '+ilme+ildct', '-c:v', 'mpeg2video', '-b:v', '6M', '-an', mpg]);
    await page.evaluate(() => {
      window.__fb = [];
      new MutationObserver(() => window.__fb.push(document.querySelector('#feedback').textContent)).observe(document.querySelector('#feedback'), { childList: true, characterData: true, subtree: true });
    });
    await app.evaluate(({ BrowserWindow }, f) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [f]), mpg);
    // 576 Zeilen = das neue Video (das AVI hat 240); unter Last braucht das Öffnen (Prüfung + Umrechnen) etwas länger
    await page.waitForFunction(() => { const v = document.querySelector('#video'); return v.videoHeight === 576 && v.currentTime > 1.5 && v.currentTime < 10 && !v.paused; }, null, { timeout: 90000, polling: 100 });
    // Bilder pro Sekunde Medienzeit laut Videodecoder (zählt auch Bilder, die die langsame Software-GPU auslässt)
    const il = await page.evaluate(() => new Promise((resolve) => {
      const v = document.querySelector('#video');
      const q0 = v.getVideoPlaybackQuality().totalVideoFrames; const t0 = v.currentTime;
      setTimeout(() => {
        const q1 = v.getVideoPlaybackQuality().totalVideoFrames; const t1 = v.currentTime;
        resolve({ fb: window.__fb, fps: (q1 - q0) / Math.max(0.01, t1 - t0), span: t1 - t0, h: v.videoHeight, title: document.querySelector('#title').textContent, err: !document.querySelector('#error').hidden, plan: stream && stream.plan.deinterlace });
      }, 2500);
    }));
    console.log('Halbbild-Video', il);
    assert.equal(il.err, false);
    assert.equal(il.title, 'Camcorder 1998');
    assert.ok(il.fb.some((x) => /Zeilensprung erkannt.*50 Bilder/.test(x)), 'Hinweis: ' + JSON.stringify(il.fb));
    assert.equal(il.plan, 'tff');
    assert.equal(il.h, 576);
    assert.ok(il.fps > 42 && il.fps < 58, 'getrennte Halbbilder: ~50 Bilder/s statt 25, gemessen ' + il.fps.toFixed(1));
    assert.deepEqual(errors, []);
  } finally {
    await app.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
