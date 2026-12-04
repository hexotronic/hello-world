'use strict';
// Ende-zu-Ende: „Umwandeln & verkleinern“ – Vorgabe wählen, Videos in die Warteschlange (auch per Rechtsklick in der
// Mediathek), Fortschritt, Ergebnis mit Größenvergleich, Ergebnis abspielen.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/convert.e2e.test.js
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

test('Umwandeln: Warteschlange, Fortschritt, Ergebnis', { timeout: 240000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const loc = locate(null);
  if (!loc) return t.skip('ffmpeg nicht installiert');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-conve2e-'));
  const vids = path.join(work, 'Videos');
  fs.mkdirSync(vids);
  const mk = (name, d, size) => {
    const f = path.join(vids, name);
    execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', `testsrc2=s=${size}:r=25:d=${d}`, '-f', 'lavfi', '-i', `sine=f=330:d=${d}`,
      '-c:v', 'libx264', '-preset', 'ultrafast', '-qp', '12', '-pix_fmt', 'yuv420p', '-c:a', 'ac3', '-shortest', f]);
    return f;
  };
  const a = mk('Urlaub am Meer.mkv', 3, '1280x720');
  const b = mk('Geburtstag.mkv', 12, '1920x1080');
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', '--autoplay-policy=no-user-gesture-required', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: path.join(work, 'user'), FLUX_FFMPEG: loc.ffmpeg, FLUX_FFPROBE: loc.ffprobe, FLUX_CONVERT_SW: '1' }
  });
  try {
    const page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    const ev = (fn, arg) => page.evaluate(fn, arg);
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof setS === 'function' && typeof showConvert === 'function');
    await page.setViewportSize({ width: 1280, height: 820 }).catch(() => {});
    await ev(() => setS({ frameGenMode: 'OFF', muted: true }));

    // 1) Ansicht öffnen: Vorgaben und Ablage-Hinweis
    await page.click('.lib-nav [data-act="conv-show"]');
    await page.waitForSelector('#conv-view:not([hidden]) .conv-preset');
    assert.equal(await page.locator('#conv-view .conv-preset').count(), 5);
    assert.match(await page.textContent('#conv-queue'), /Videos hierher ziehen/);
    assert.ok(await page.isVisible('.lib-nav [data-act="conv-show"].on'));
    // Vorgabe „Zielgröße“: Feld + Schnellwahl; dann „Kleiner (H.265)“ mit Qualität
    await page.click('[data-act="conv-preset"][data-preset="size"]');
    await page.waitForSelector('#conv-mb');
    await page.click('[data-act="conv-mb"][data-mb="10"]');
    assert.equal(await page.inputValue('#conv-mb'), '10');
    await page.click('[data-act="conv-preset"][data-preset="small"]');
    await page.waitForSelector('#conv-quality');
    assert.ok(!(await page.isVisible('#conv-mb')));
    assert.equal(await ev(() => S.convOpts.preset), 'small');
    assert.equal(await ev(() => S.convOpts.targetMB), 10, 'Einstellungen bleiben gespeichert');

    // 2) zwei Videos in die Warteschlange (wie per Ziehen)
    await ev((files) => convAdd(files), [a, b]);
    await page.waitForFunction(() => document.querySelectorAll('#conv-queue .conv-job').length === 2);
    await page.waitForSelector('#conv-queue .conv-job.run .cbar', { timeout: 30000 });
    await page.waitForFunction(() => /Kleiner \(H\.265\) · Prozessor · \d+ %/.test((document.querySelector('#conv-queue .conv-job.run .meta') || {}).textContent || ''),
      null, { timeout: 30000 });
    // in Arbeit: Zähler an „Umwandeln“
    assert.ok(Number(await page.getAttribute('.lib-nav [data-act="conv-show"]', 'data-badge')) >= 1);
    await page.waitForFunction(() => document.querySelectorAll('#conv-queue .conv-job.run, #conv-queue .conv-job.wait').length === 1 &&
      document.querySelectorAll('#conv-queue .conv-job.done').length === 1, null, { timeout: 120000 });
    if (process.env.FLUX_SHOTS) {
      await page.waitForFunction(() => /[1-9]\d* %/.test((document.querySelector('#conv-queue .conv-job.run .meta') || {}).textContent || ''), null, { timeout: 30000 }).catch(() => {});
      await page.screenshot({ path: path.join(process.env.FLUX_SHOTS, 'windows-umwandeln.png') });
    }
    await page.waitForFunction(() => document.querySelectorAll('#conv-queue .conv-job.done').length === 2, null, { timeout: 180000 });
    const done = await page.textContent('#conv-queue');
    assert.match(done, /Urlaub am Meer\.mkv[\s\S]*Fertig · \d+ (KB|MB) → \d+ (KB|MB) \(−\d+ %\)/);
    assert.equal(await page.getAttribute('.lib-nav [data-act="conv-show"]', 'data-badge'), '');
    const outA = path.join(vids, 'Urlaub am Meer (klein).mp4');
    assert.ok(fs.existsSync(outA));

    // 3) Mediathek-Rechtsklick: „Umwandeln / verkleinern“ und „Ganzen Ordner umwandeln“
    await ev(() => { showView('home'); });
    const menu = await ev((f) => {
      libItems = [{ path: f, dir: f.replace(/[\\/][^\\/]+$/, ''), name: f.split(/[\\/]/).pop(), size: 1, mtime: 1 }];
      openLibMenu(f, 100, 100);
      return document.querySelector('.ctx-menu').textContent;
    }, a);
    assert.match(menu, /Umwandeln \/ verkleinern[\s\S]*Ganzen Ordner umwandeln/);
    await ev(() => setS({ convOpts: { ...S.convOpts, preset: 'audio' } }));
    await page.click('.ctx-menu [data-act="lib-convert"]');
    await page.waitForSelector('#conv-view:not([hidden])');
    await page.waitForFunction(() => document.querySelectorAll('#conv-queue .conv-job.done').length === 3, null, { timeout: 60000 });
    assert.ok(fs.existsSync(path.join(vids, 'Urlaub am Meer (Ton).m4a')));

    // 4) Erledigte entfernen, Ergebnis abspielen
    await page.click('#conv-queue .conv-job.done [data-act="conv-play"]');
    await page.waitForFunction((f) => current && current.src === f && V.currentTime > 0.2, outA, { timeout: 30000 });
    await ev(() => { V.pause(); showLibrary(true); showView('convert'); });
    await page.click('[data-act="conv-clear"]');
    await page.waitForFunction(() => document.querySelectorAll('#conv-queue .conv-job').length === 0);
    assert.deepEqual(errors, []);
  } finally {
    await app.close().catch(() => {});
    fs.rmSync(work, { recursive: true, force: true });
  }
});
