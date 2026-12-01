'use strict';
// Kompatibilitätsmodus in der ganzen App: AVI (Xvid + MP3) abspielen, spulen, Frame-Generierung läuft;
// ohne FFmpeg ein klarer Hinweis. Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/compat.e2e.test.js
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
    assert.deepEqual(errors, []);
  } finally {
    await app.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
