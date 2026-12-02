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

test('Vorschau: schon ansehen, während gerechnet wird', { timeout: 300000 }, async (t) => {
  const loc = locate(null);
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  if (!loc) return t.skip('ffmpeg/ffprobe nicht installiert');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-enh-pv-'));
  const src = path.join(dir, 'Clip.mp4');
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=320x240:r=25:d=8', '-f', 'lavfi', '-i', 'sine=f=330:d=8',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', src]);
  const fake = path.join(__dirname, 'fixtures', 'fake-ncnn.js');
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', '--autoplay-policy=no-user-gesture-required', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    // langsamer als das Video (~10 statt 25 Bilder/s), kleine Abschnitte
    env: { ...process.env, FLUX_USER_DATA: path.join(dir, 'ud'), FLUX_FFMPEG: loc.ffmpeg, FLUX_FFPROBE: loc.ffprobe, FLUX_REALESRGAN: fake, FLUX_REALCUGAN: fake, FAKE_NCNN_DELAY_MS: '60', FLUX_ENHANCE_CHUNK: '12' }
  });
  try {
    const page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof setS === 'function');
    await page.evaluate(() => setS({ frameGenMode: 'OFF', muted: true }));
    await app.evaluate(({ BrowserWindow }, f) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [f]), src);
    await page.waitForFunction(() => document.querySelector('#video').currentTime > 0.3, null, { timeout: 30000 });
    await page.evaluate(() => openPanel('enhance'));
    await page.waitForSelector('#panel [data-act="enhance-start"]:not([disabled])', { timeout: 20000 });
    await page.click('#panel input[data-key="preset"][data-value="fast"]');
    await page.click('#panel [data-key="targetHeight"][data-value="1080"]');
    await page.waitForFunction(() => /1280×960/.test(document.querySelector('#panel-body').textContent));
    await page.click('#panel [data-act="enhance-start"]');
    await page.waitForSelector('#panel [data-act="enhance-watch"]', { timeout: 60000 });
    await page.waitForFunction(() => /Ohne Pausen bis zum Ende ab in ca\.|läuft ohne Pausen/.test(document.querySelector('#panel-body').textContent), null, { timeout: 30000 });
    const head = await page.textContent('#panel-body');
    assert.match(head, /Ohne Pausen bis zum Ende ab in ca\./, 'langsamer als das Video -> Vorsprung nötig');
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-enhance-watch.png') });
    await page.click('#panel [data-act="enhance-watch"]');
    await page.waitForFunction(() => /Vorschau/.test(document.querySelector('#title').textContent) && document.querySelector('#video').videoHeight === 960 && document.querySelector('#video').currentTime > 0.2, null, { timeout: 30000 });
    const pv = await page.evaluate(() => ({ src: document.querySelector('#video').src, ready: enhanceJob.ready, segs: enhanceJob.segments }));
    assert.match(pv.src, /^blob:/, 'über MediaSource');
    // über das Berechnete hinaus spulen -> bleibt im fertigen Teil
    const clamp = await page.evaluate(async () => {
      const v = document.querySelector('#video');
      v.currentTime = 7.5;
      await new Promise((r) => setTimeout(r, 600));
      return { t: v.currentTime, ready: enhanceJob.ready, finished: enhanceJob.finished };
    });
    console.log('Spulen', clamp);
    if (!clamp.finished) assert.ok(clamp.t <= clamp.ready + 0.05, `nicht über das Berechnete hinaus: ${clamp.t} > ${clamp.ready}`);
    // läuft nie über das schon Berechnete hinaus (Bild hält an, bis der nächste Abschnitt da ist)
    const samples = await page.evaluate(async () => {
      const v = document.querySelector('#video');
      const out = [];
      for (let i = 0; i < 16 && stream && stream.vsb; i++) {
        const b = stream.vsb.buffered;
        out.push({ t: v.currentTime, end: b.length ? b.end(b.length - 1) : 0, fin: enhanceJob.finished });
        await new Promise((r) => setTimeout(r, 300));
      }
      return out;
    });
    console.log('Verlauf', samples.map((x) => x.t.toFixed(2) + '/' + x.end.toFixed(2)).join(' '));
    for (const x of samples) if (!x.fin) assert.ok(x.t <= x.end + 0.35, `Wiedergabe ${x.t} über Berechnetes ${x.end} hinaus`);
    // läuft weiter, auch über Abschnittsgrenzen
    const t0 = await page.evaluate(() => document.querySelector('#video').currentTime);
    await page.waitForFunction((a) => document.querySelector('#video').currentTime > a + 1, t0, { timeout: 30000 });
    // fertig -> Wechsel auf die fertige Datei
    await page.waitForFunction(() => document.querySelector('#title').textContent === 'Clip (verbessert 960p)', null, { timeout: 120000 });
    await page.waitForFunction(() => document.querySelector('#video').videoHeight === 960 && !/^blob:/.test(document.querySelector('#video').src), null, { timeout: 30000 });
    assert.deepEqual(errors, []);
  } finally {
    await app.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
