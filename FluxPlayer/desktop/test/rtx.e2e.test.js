'use strict';
// Modus „NVIDIA RTX Video“: Schalter nur mit NVIDIA-Karte, Video wird direkt angezeigt (Canvas unsichtbar, eigene
// Pipeline ruht), Seitenverhältnis/Zoom über die Lage des Video-Elements, zurück per Chip. Die Karte wird simuliert
// (FLUX_FAKE_GPU) – ob der Treiber wirklich hochrechnet, lässt sich nur auf einem PC mit RTX-Karte sehen.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/rtx.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');

let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }
const ELECTRON = process.env.FLUX_ELECTRON;
const VIDEO = path.join(__dirname, 'fixtures', 'pan.webm');

async function launch(env, dir, userData) {
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: userData || path.join(dir, 'ud-' + Math.random().toString(36).slice(2)), ...env }
  });
  const page = await app.firstWindow();
  await page.waitForSelector('#start:not([hidden])');
  await page.waitForFunction(() => typeof setS === 'function' && gpu !== null);
  return { app, page };
}

test('NVIDIA RTX Video', { timeout: 180000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-rtx-'));
  try {
    // ohne NVIDIA-Karte (SwiftShader): kein Schalter
    {
      const { app, page } = await launch({}, dir);
      try {
        await page.evaluate(() => openPanel('upscaler'));
        assert.ok(!(await page.textContent('#panel-body')).includes('RTX Video'), 'ohne NVIDIA kein RTX-Schalter');
      } finally { await app.close(); }
    }
    // Karte war schon einmal erkannt, beim Start meldet der GPU-Prozess sie nicht: RTX Video bleibt an
    {
      const ud = path.join(dir, 'ud-remembered');
      fs.mkdirSync(ud, { recursive: true });
      fs.writeFileSync(path.join(ud, 'settings.json'), JSON.stringify({ rtxVideo: true, rtxGpu: 'NVIDIA GeForce RTX 2070 SUPER' }));
      const { app, page } = await launch({}, dir, ud);
      try {
        const st = await page.evaluate(() => ({ remembered: gpu && gpu.remembered, rtx: document.querySelector('#stage').classList.contains('rtx'), setting: S.rtxVideo }));
        assert.deepEqual(st, { remembered: true, rtx: true, setting: true }, 'zuletzt erkannte Karte gilt weiter');
        await page.evaluate(() => openPanel('upscaler'));
        assert.match(await page.textContent('#panel-body'), /zuletzt erkannt: NVIDIA GeForce RTX 2070 SUPER/);
      } finally { await app.close(); }
    }
    const { app, page } = await launch({ FLUX_FAKE_GPU: 'NVIDIA GeForce RTX 2070 SUPER' }, dir);
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    try {
      await page.evaluate(() => setS({ frameGenMode: 'MOTION', aspect: 'FIT', showStats: true, loopMode: 'one' }));
      await app.evaluate(({ BrowserWindow }, f) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [f]), VIDEO);
      await page.waitForFunction(() => document.querySelector('#video').currentTime > 0.3 && R._sw.ingests > 0, null, { timeout: 30000 });
      assert.deepEqual(await page.evaluate(() => gpu), { nvidia: true, rtx: true, name: 'NVIDIA GeForce RTX 2070 SUPER', nvidiaActive: true });
      await page.evaluate(() => openPanel('upscaler'));
      assert.match(await page.textContent('#panel-body'), /RTX Video Super Resolution/);
      await page.click('#panel input[data-set-bool="rtxVideo"]');
      await page.waitForFunction(() => document.querySelector('#stage').classList.contains('rtx'));
      const on = await page.evaluate(async () => {
        const v = document.querySelector('#video');
        const ing0 = R._sw.ingests + R.seq;
        await new Promise((r) => setTimeout(r, 1500));
        const st = document.querySelector('#stage').getBoundingClientRect();
        const vr = v.getBoundingClientRect();
        return {
          canvas: getComputedStyle(document.querySelector('#canvas')).visibility, fit: getComputedStyle(v).objectFit,
          seqDelta: R.seq - (ing0 - R._sw.ingests), playing: !v.paused, rect: [vr.x - st.x, vr.y - st.y, vr.width, vr.height], stage: [st.width, st.height],
          aspect: v.videoWidth / v.videoHeight, chip: document.querySelector('#chip-up').textContent, fg: document.querySelector('#chip-fg').textContent,
          panel: document.querySelector('#panel-body').textContent, stats: document.querySelector('#stats').textContent
        };
      });
      console.log('RTX an', { ...on, panel: undefined });
      assert.equal(on.canvas, 'hidden');
      assert.equal(on.fit, 'fill');
      assert.equal(on.seqDelta, 0, 'eigene Pipeline ruht (keine neuen Bilder)');
      assert.ok(on.playing);
      // eingepasst, mittig, richtiges Seitenverhältnis
      assert.ok(Math.abs(on.rect[2] / on.rect[3] - on.aspect) < 0.02, 'Seitenverhältnis ' + on.rect[2] / on.rect[3]);
      assert.ok(Math.abs(on.rect[0] * 2 + on.rect[2] - on.stage[0]) < 2 && Math.abs(on.rect[1] * 2 + on.rect[3] - on.stage[1]) < 2, 'mittig');
      assert.ok(Math.abs(on.rect[2] - on.stage[0]) < 2 || Math.abs(on.rect[3] - on.stage[1]) < 2, 'füllt eine Richtung');
      assert.equal(on.chip, 'RTX Video');
      assert.equal(on.fg, 'Aus (RTX)');
      assert.match(on.panel, /NVIDIA App → System → Video/);
      // Prüfliste: Treiber (simuliert 560.94), Vergrößerung, kein Weichzeichner über dem Video
      await page.waitForFunction(() => /NVIDIA-Treiber 560,94/.test(document.querySelector('#panel-body').textContent), null, { timeout: 10000 });
      const diag = await page.evaluate(() => ({ text: document.querySelector('.diag').textContent, blur: getComputedStyle(document.querySelector('#panel')).backdropFilter, body: document.body.classList.contains('rtx') }));
      console.log('Diagnose', diag);
      assert.match(diag.text, /✓ NVIDIA-Treiber 560,94/);
      assert.match(diag.text, /✓ Video 320×180 → angezeigt \d+×\d+ \(wird vergrößert\)/);
      assert.equal(diag.blur, 'none', 'kein Weichzeichner über dem Video (sonst kein Overlay)');
      assert.ok(diag.body);
      assert.match(on.stats, /NVIDIA RTX Video/);
      // Zoom 200 % -> Video-Element doppelt so groß
      await page.evaluate(() => { zoom.s = 2; updateRect(); });
      const z = await page.evaluate(() => document.querySelector('#video').getBoundingClientRect().width);
      assert.ok(Math.abs(z - on.rect[2] * 2) < 3, 'Zoom über die Größe des Video-Elements: ' + z);
      await page.evaluate(() => resetZoom());
      await page.screenshot({ path: path.join(os.tmpdir(), 'flux-rtx-on.png') });
      // Chip „RTX Video“ schaltet nicht mehr aus Versehen ab, sondern öffnet das Menü; dort bewusst ausschalten
      await page.evaluate(() => closePanel());
      await page.click('#chip-up');
      const still = await page.evaluate(() => ({ rtx: document.querySelector('#stage').classList.contains('rtx'), setting: S.rtxVideo, panel: panel }));
      assert.deepEqual(still, { rtx: true, setting: true, panel: 'upscaler' }, 'Chip lässt RTX Video an');
      await page.keyboard.press('Escape');
      await page.evaluate(() => closePanel());
      await page.keyboard.press('u');
      assert.equal(await page.evaluate(() => S.rtxVideo), true, 'Taste U lässt RTX Video an');
      await page.evaluate(() => openPanel('upscaler'));
      await page.click('#panel input[data-set-bool="rtxVideo"]');
      const off = await page.evaluate(async () => {
        const s0 = R.seq;
        await new Promise((r) => setTimeout(r, 1500));
        return { rtx: document.querySelector('#stage').classList.contains('rtx'), canvas: getComputedStyle(document.querySelector('#canvas')).visibility, seq: R.seq - s0, setting: S.rtxVideo, chip: document.querySelector('#chip-up').textContent };
      });
      console.log('RTX aus', off);
      assert.deepEqual([off.rtx, off.canvas, off.setting, off.chip], [false, 'visible', false, 'Upscale']);
      assert.ok(off.seq > 0, 'Pipeline läuft wieder (Software-GPU: wenige Bilder)');
      assert.deepEqual(errors, []);
    } finally { await app.close(); }
  } finally { fs.rmSync(dir, { recursive: true, force: true }); }
});
