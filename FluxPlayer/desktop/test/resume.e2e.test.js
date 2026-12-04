'use strict';
// Ende-zu-Ende: Zwischenstand langer Aufträge. Umwandeln und „Video verbessern“ lassen sich über die Oberfläche
// pausieren und fortsetzen; stürzt FluxPlayer ab (hier: Prozess hart beendet), bietet der nächste Start das
// Fortsetzen an und es geht ab dem letzten fertigen Abschnitt weiter.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/resume.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');
const { locate } = require('../src/main/media/ffmpeg');

const ELECTRON = process.env.FLUX_ELECTRON;
let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }

function launch(env) {
  return _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', '--autoplay-policy=no-user-gesture-required', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, ...env }
  });
}

async function ready(app) {
  const page = await app.firstWindow();
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));
  await page.waitForSelector('#start:not([hidden])');
  await page.waitForFunction(() => typeof setS === 'function' && typeof showConvert === 'function');
  await page.setViewportSize({ width: 1280, height: 820 }).catch(() => {});
  await page.evaluate(() => setS({ frameGenMode: 'OFF', muted: true }));
  return { page, errors };
}

/** „Absturz“: Electron hart beenden (kein Aufräumen, kein Speichern beim Beenden) */
async function crash(app) {
  const p = app.process();
  const gone = new Promise((r) => p.once('exit', r));
  p.kill('SIGKILL');
  await gone;
  await new Promise((r) => setTimeout(r, 500));
}

const frames = (ffprobe, f) => Number(execFileSync(ffprobe, ['-v', 'error', '-count_frames', '-select_streams', 'v:0', '-show_entries', 'stream=nb_read_frames', '-of', 'csv=p=0', f]).toString().trim().split(/\s+/)[0]);

test('Umwandeln: pausieren, fortsetzen, nach Absturz weitermachen', { timeout: 300000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const loc = locate(null);
  if (!loc) return t.skip('ffmpeg nicht installiert');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-resume-conv-'));
  const src = path.join(work, 'Hochzeit.mkv');
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=1280x720:r=25:d=24', '-f', 'lavfi', '-i', 'sine=f=330:d=24',
    '-c:v', 'libx264', '-preset', 'ultrafast', '-qp', '14', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', src]);
  // kleine Abschnitte (2 s), damit in kurzer Zeit mehrere fertig werden
  const env = { FLUX_USER_DATA: path.join(work, 'user'), FLUX_FFMPEG: loc.ffmpeg, FLUX_FFPROBE: loc.ffprobe, FLUX_CONVERT_SW: '1', FLUX_CONVERT_SEG: '2' };
  let app = await launch(env);
  try {
    let { page, errors } = await ready(app);
    await page.click('.lib-nav [data-act="conv-show"]');
    await page.waitForSelector('#conv-view:not([hidden]) .conv-preset');
    await page.click('[data-act="conv-preset"][data-preset="small"]');
    await page.evaluate((f) => convAdd([f]), src);
    await page.waitForSelector('#conv-queue .conv-job.run .cbar', { timeout: 30000 });
    await page.waitForFunction(() => /\b([1-9]\d?) %/.test((document.querySelector('#conv-queue .conv-job.run .meta') || {}).textContent || ''), null, { timeout: 60000 });
    // 1) Pausieren: angehalten mit Zwischenstand, „Fortsetzen“
    await page.click('[data-act="conv-pause"]');
    await page.waitForSelector('#conv-queue .conv-job.paused', { timeout: 30000 });
    const paused = await page.textContent('#conv-queue .conv-job.paused .meta');
    assert.match(paused, /Angehalten bei \d+ % · Zwischenstand gespeichert/);
    assert.ok(await page.isVisible('#conv-queue [data-act="conv-resume"]'));
    assert.ok(!(await page.isVisible('#conv-queue [data-act="conv-pause"]')));
    assert.equal(await page.getAttribute('.lib-nav [data-act="conv-show"]', 'data-badge'), '1', 'angehalten zählt als offen');
    await page.click('#conv-queue [data-act="conv-resume"]');
    await page.waitForSelector('#conv-queue .conv-job.run', { timeout: 30000 });
    // 2) weiterrechnen lassen, dann „Absturz“
    await page.waitForFunction(() => {
      const m = /(\d+) %/.exec((document.querySelector('#conv-queue .conv-job.run .meta') || {}).textContent || '');
      return m && +m[1] >= 30 && +m[1] < 90;
    }, null, { timeout: 120000 });
    assert.deepEqual(errors, []);
    await crash(app);
    assert.ok(!fs.existsSync(path.join(work, 'Hochzeit (klein).mp4')), 'kein halbes Ergebnis');

    // 3) Neustart: Hinweis mit „Fortsetzen“, Hinweisleiste in der Ansicht
    app = await launch(env);
    ({ page, errors } = await ready(app));
    await page.waitForFunction(() => !document.querySelector('#toast').hidden && /Umwandeln von „Hochzeit\.mkv“ wurde bei \d+ % unterbrochen/.test(document.querySelector('#toast').textContent),
      null, { timeout: 20000 });
    await page.click('.lib-nav [data-act="conv-show"]');
    await page.waitForSelector('#conv-queue .conv-note');
    assert.match(await page.textContent('#conv-queue .conv-job.paused .meta'), /Unterbrochen bei \d+ %/);
    if (process.env.FLUX_SHOTS) await page.screenshot({ path: path.join(process.env.FLUX_SHOTS, 'windows-umwandeln-unterbrochen.png') });
    await page.click('#toast [data-act="toast-action"]');
    await page.waitForSelector('#conv-queue .conv-job.done', { timeout: 180000 });
    assert.match(await page.textContent('#conv-queue .conv-job.done'), /Fertig/);
    const out = path.join(work, 'Hochzeit (klein).mp4');
    assert.equal(frames(loc.ffprobe, out), 600, 'alle Bilder, keins doppelt');
    assert.ok(!(await page.isVisible('#conv-queue .conv-note')), 'Hinweis weg');
    assert.deepEqual(errors, []);
  } finally {
    await app.close().catch(() => {});
    fs.rmSync(work, { recursive: true, force: true });
  }
});

test('Video verbessern: pausieren, fortsetzen, nach Absturz weitermachen', { timeout: 300000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const loc = locate(null);
  if (!loc) return t.skip('ffmpeg nicht installiert');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-resume-enh-'));
  const src = path.join(work, 'Garten.mp4');
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=320x240:r=25:d=8', '-f', 'lavfi', '-i', 'sine=f=330:d=8',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', src]);
  const fake = path.join(__dirname, 'fixtures', 'fake-ncnn.js');
  const env = { FLUX_USER_DATA: path.join(work, 'ud'), FLUX_FFMPEG: loc.ffmpeg, FLUX_FFPROBE: loc.ffprobe, FLUX_REALESRGAN: fake, FLUX_REALCUGAN: fake, FAKE_NCNN_DELAY_MS: '60', FLUX_ENHANCE_CHUNK: '10' };
  let app = await launch(env);
  try {
    let { page, errors } = await ready(app);
    await app.evaluate(({ BrowserWindow }, f) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [f]), src);
    await page.waitForFunction(() => document.querySelector('#video').currentTime > 0.3, null, { timeout: 30000 });
    await page.evaluate(() => { document.querySelector('#video').pause(); openPanel('enhance'); });
    await page.waitForSelector('#panel [data-act="enhance-start"]:not([disabled])', { timeout: 20000 });
    await page.click('#panel input[data-key="preset"][data-value="fast"]');
    await page.click('#panel [data-key="targetHeight"][data-value="1080"]');
    await page.waitForFunction(() => /1280×960/.test(document.querySelector('#panel-body').textContent));
    await page.click('#panel [data-act="enhance-start"]');
    await page.waitForFunction(() => enhanceJob && enhanceJob.segments >= 2, null, { timeout: 60000 });
    // 1) Pausieren
    await page.click('#panel [data-act="enhance-pause"]');
    await page.waitForFunction(() => /Angehalten bei \d+ % – fertige Abschnitte sind gespeichert/.test(document.querySelector('#panel-body').textContent), null, { timeout: 30000 });
    assert.ok(await page.isVisible('#panel [data-act="enhance-resume"]'));
    // Fenster zu: der Chip zeigt den angehaltenen Stand
    await page.evaluate(() => closePanel());
    await page.waitForFunction(() => !document.querySelector('#enhance-chip').hidden && /Verbessern angehalten \(\d+ %\)/.test(document.querySelector('#enhance-chip').textContent));
    await page.evaluate(() => openPanel('enhance'));
    await page.waitForSelector('#panel [data-act="enhance-resume"]');
    await page.click('#panel [data-act="enhance-resume"]');
    await page.waitForFunction(() => /Fortgesetzt bei \d+ %/.test(document.querySelector('#panel-body').textContent), null, { timeout: 30000 });
    // 2) weiterrechnen lassen, dann „Absturz“
    await page.waitForFunction(() => enhanceJob && enhanceJob.segments >= 8 && !enhanceJob.finished, null, { timeout: 120000 });
    assert.deepEqual(errors, []);
    await crash(app);

    // 3) Neustart: Hinweis mit „Fortsetzen“, Liste „Unterbrochen“ im Verbessern-Fenster
    app = await launch(env);
    ({ page, errors } = await ready(app));
    await page.waitForFunction(() => !document.querySelector('#toast').hidden && /„Video verbessern“ \(Garten\.mp4\) wurde unterbrochen – \d+ % sind gespeichert/.test(document.querySelector('#toast').textContent),
      null, { timeout: 20000 });
    await page.evaluate(() => openPanel('enhance'));
    await page.waitForFunction(() => /Unterbrochen – Zwischenstand gespeichert/.test(document.querySelector('#panel-body').textContent) &&
      /abgebrochen durch Absturz/.test(document.querySelector('#panel-body').textContent), null, { timeout: 20000 });
    if (process.env.FLUX_SHOTS) await page.screenshot({ path: path.join(process.env.FLUX_SHOTS, 'windows-verbessern-unterbrochen.png') });
    // „Fortsetzen“ in der Liste (der Hinweis unten liegt jetzt unter dem Fenster)
    await page.click('#panel .enh-saved [data-act="enhance-resume"]');
    await page.waitForFunction(() => /Fortgesetzt bei \d+ %/.test(document.querySelector('#panel-body').textContent), null, { timeout: 30000 });
    await page.waitForFunction(() => enhanceJob && enhanceJob.finished && !enhanceJob.error, null, { timeout: 120000 });
    const out = await page.evaluate(() => enhanceJob.output);
    assert.equal(path.basename(out), 'Garten (verbessert 960p).mkv');
    assert.equal(frames(loc.ffprobe, out), 200, 'alle Bilder, keins doppelt');
    const ud = path.join(work, 'ud', 'enhance', 'jobs');
    assert.deepEqual(fs.existsSync(ud) ? fs.readdirSync(ud) : [], [], 'Zwischenstand nach dem Fertigwerden gelöscht');
    assert.deepEqual(errors, []);
  } finally {
    await app.close().catch(() => {});
    fs.rmSync(work, { recursive: true, force: true });
  }
});
