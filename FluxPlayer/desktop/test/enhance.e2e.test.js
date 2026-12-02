'use strict';
// „Video verbessern“ in der ganzen App: Panel öffnen, Modell und Zielauflösung wählen, starten, Fortschritt,
// Ergebnis abspielen. Statt Real-ESRGAN läuft ein Ersatzprogramm mit derselben Kommandozeile.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/enhance.e2e.test.js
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

test('Video verbessern über die Oberfläche', { timeout: 240000 }, async (t) => {
  const loc = locate(null);
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  if (!loc) return t.skip('ffmpeg/ffprobe nicht installiert');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-enh-e2e-'));
  const src = path.join(dir, 'Geburtstag 2004.mp4');
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=320x240:r=25:d=2', '-f', 'lavfi', '-i', 'sine=f=330:d=2',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', src]);
  const fake = path.join(__dirname, 'fixtures', 'fake-ncnn.js');
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: path.join(dir, 'ud'), FLUX_FFMPEG: loc.ffmpeg, FLUX_FFPROBE: loc.ffprobe, FLUX_REALESRGAN: fake, FLUX_REALCUGAN: fake }
  });
  try {
    const page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof setS === 'function');
    await page.evaluate(() => setS({ frameGenMode: 'OFF' }));
    await app.evaluate(({ BrowserWindow }, f) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [f]), src);
    await page.waitForFunction(() => document.querySelector('#video').currentTime > 0.3, null, { timeout: 30000 });

    // über das Menü öffnen
    await page.evaluate(() => openPanel('menu'));
    await page.click('#panel [data-panel="enhance"]');
    await page.waitForSelector('#panel [data-act="enhance-start"]:not([disabled])', { timeout: 20000 });
    const before = await page.textContent('#panel-body');
    assert.match(before, /320×240/);
    assert.match(before, /Real-ESRGAN x4plus/);
    // „Schnell“ + 1080p wählen
    await page.click('#panel input[data-key="preset"][data-value="fast"]');
    await page.click('#panel [data-key="targetHeight"][data-value="1080"]');
    await page.waitForFunction(() => /Ergebnis: 1280×960/.test(document.querySelector('#panel-body').textContent), null, { timeout: 10000 });
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-enhance-setup.png') });
    await page.click('#panel [data-act="enhance-start"]');
    await page.waitForFunction(() => /Bild \d+ von|Zusammenfügen|Fertig/.test(document.querySelector('#panel-body').textContent), null, { timeout: 30000 });
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-enhance-running.png') });
    // Fortschritt erscheint, dann „Fertig“
    await page.waitForFunction(() => /Bild \d+ von \d+|Zusammenfügen|Fertig/.test(document.querySelector('#panel-body').textContent), null, { timeout: 30000 });
    await page.waitForSelector('#panel [data-act="enhance-play"]', { timeout: 120000 });
    const doneText = await page.textContent('#panel-body');
    assert.match(doneText, /Geburtstag 2004 \(verbessert 960p\)\.mkv/);
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-enhance-done.png') });
    // Ergebnis abspielen
    await page.click('#panel [data-act="enhance-play"]');
    await page.waitForFunction(() => document.querySelector('#video').videoHeight === 960 && document.querySelector('#video').currentTime > 0.3, null, { timeout: 30000 });
    const title = await page.textContent('#title');
    assert.match(title, /verbessert 960p/);
    assert.ok(fs.existsSync(path.join(dir, 'Geburtstag 2004 (verbessert 960p).mkv')));
    assert.deepEqual(errors, []);
  } finally {
    await app.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
