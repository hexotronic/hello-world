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
      // Zoom 400 %: Element bleibt im Fenster (ein riesiges Overlay brachte den Treiber zum Absturz), gezeigt wird der
      // Ausschnitt über object-view-box – Bildinhalt wie die vergrößerte Mitte des Videos
      await page.evaluate(() => { closePanel(); setS({ showStats: false }); document.querySelector('#video').pause(); zoom.s = 4; updateRect(); stage.classList.remove('controls-on'); });
      await page.waitForTimeout(400);
      const z = await page.evaluate(() => {
        const v = document.querySelector('#video'); const st = document.querySelector('#stage').getBoundingClientRect(); const r = v.getBoundingClientRect();
        return { rect: [r.x - st.x, r.y - st.y, r.width, r.height], stage: [st.width, st.height], ovb: getComputedStyle(v).getPropertyValue('object-view-box'), vw: v.videoWidth, vh: v.videoHeight };
      });
      console.log('Zoom 400 %', z);
      assert.ok(z.rect[0] >= -1 && z.rect[1] >= -1 && z.rect[2] <= z.stage[0] + 1 && z.rect[3] <= z.stage[1] + 1, 'Element nicht größer als das Fenster');
      assert.match(z.ovb, /^inset\(/);
      const shot = await page.screenshot({ clip: { x: z.rect[0] + 40, y: z.rect[1] + 40, width: z.rect[2] - 80, height: z.rect[3] - 80 } });
      const cmp = await page.evaluate(async ({ png, z }) => {
        const img = new Image(); img.src = 'data:image/png;base64,' + png; await img.decode();
        const W = 64; const H = 36;
        const a = document.createElement('canvas'); a.width = W; a.height = H; a.getContext('2d').drawImage(img, 0, 0, W, H);
        // erwarteter Ausschnitt: gleiche Stelle im Video (Element-Rand je 40 px weggelassen)
        const v = document.querySelector('#video'); const st = document.querySelector('#stage').getBoundingClientRect();
        const r = [0.5 + (baseRect()[0] - 0.5) * 4, 0.5 + (baseRect()[1] - 0.5) * 4, 0.5 + (baseRect()[2] - 0.5) * 4, 0.5 + (baseRect()[3] - 0.5) * 4];
        const fx = (px) => ((px / st.width) - r[0]) / (r[2] - r[0]) * v.videoWidth; const fy = (py) => ((py / st.height) - r[1]) / (r[3] - r[1]) * v.videoHeight;
        const sx = fx(z.rect[0] + 40); const sy = fy(z.rect[1] + 40); const ex = fx(z.rect[0] + z.rect[2] - 40); const ey = fy(z.rect[1] + z.rect[3] - 40);
        const b = document.createElement('canvas'); b.width = W; b.height = H; b.getContext('2d').drawImage(v, sx, sy, ex - sx, ey - sy, 0, 0, W, H);
        const pa = a.getContext('2d').getImageData(0, 0, W, H).data; const pb = b.getContext('2d').getImageData(0, 0, W, H).data;
        let d = 0; let dWrong = 0;
        const c = document.createElement('canvas'); c.width = W; c.height = H; c.getContext('2d').drawImage(v, 0, 0, W, H); const pc = c.getContext('2d').getImageData(0, 0, W, H).data;
        for (let i = 0; i < pa.length; i += 4) for (let k = 0; k < 3; k++) { d += Math.abs(pa[i + k] - pb[i + k]); dWrong += Math.abs(pa[i + k] - pc[i + k]); }
        return { diff: d / (W * H * 3), diffWhole: dWrong / (W * H * 3), a: a.toDataURL(), b: b.toDataURL() };
      }, { png: shot.toString('base64'), z });
      if (process.env.FLUX_DEBUG_DIR) { fs.writeFileSync(path.join(process.env.FLUX_DEBUG_DIR, 'zoom-a.png'), Buffer.from(cmp.a.split(',')[1], 'base64')); fs.writeFileSync(path.join(process.env.FLUX_DEBUG_DIR, 'zoom-b.png'), Buffer.from(cmp.b.split(',')[1], 'base64')); fs.writeFileSync(path.join(process.env.FLUX_DEBUG_DIR, 'zoom-shot.png'), shot); }
      console.log('Ausschnitt-Vergleich', cmp.diff, cmp.diffWhole);
      assert.ok(cmp.diff < 25 && cmp.diff < cmp.diffWhole * 0.6, `zeigt den vergrößerten Ausschnitt: ${cmp.diff} (ganzes Video ${cmp.diffWhole})`);
      await page.evaluate(() => { resetZoom(); setS({ showStats: true }); document.querySelector('#video').play(); openPanel('upscaler'); });
      assert.equal(await page.evaluate(() => getComputedStyle(document.querySelector('#video')).getPropertyValue('object-view-box')), 'none');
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

test('NVIDIA RTX Video + Frame-Generierung (live kodiert)', { timeout: 180000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-rtxfg-'));
  try {
    const { app, page } = await launch({ FLUX_FAKE_GPU: 'NVIDIA GeForce RTX 2070 SUPER' }, dir);
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    try {
      await page.evaluate(() => setS({ frameGenMode: 'MOTION', aspect: 'FIT', showStats: true, loopMode: 'one', rtxVideo: true, rtxFrameGen: true }));
      await app.evaluate(({ BrowserWindow }, f) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [f]), VIDEO);
      await page.waitForFunction(() => rtxFg && rtxFg.stats().state === 'ready' && rtxFg.stats().shown > 10, null, { timeout: 40000 });
      const res = await page.evaluate(async () => {
        const w = document.querySelector('#rtxvideo');
        const s0 = rtxFg.stats(); const i0 = R.seq; const t0 = performance.now();
        await new Promise((r) => setTimeout(r, 3000));
        const s1 = rtxFg.stats(); const sec = (performance.now() - t0) / 1000;
        // Inhalt des sichtbaren (kodierten) Videos: nicht schwarz, mit Struktur
        const c = document.createElement('canvas'); c.width = w.videoWidth; c.height = w.videoHeight;
        const x = c.getContext('2d'); x.drawImage(w, 0, 0); const px = x.getImageData(0, 0, c.width, c.height).data;
        let sum = 0; let sq = 0; const n = px.length / 4;
        for (let i = 0; i < px.length; i += 4) { const l = (px[i] + px[i + 1] + px[i + 2]) / 3; sum += l; sq += l * l; }
        const mean = sum / n;
        const vr = w.getBoundingClientRect(); const st = document.querySelector('#stage').getBoundingClientRect();
        return {
          cls: [...document.querySelector('#stage').classList], viewHidden: w.hidden, viewPlaying: !w.paused, size: [w.videoWidth, w.videoHeight], canvas: [C.width, C.height],
          srcVis: getComputedStyle(document.querySelector('#video')).visibility,
          ingestFps: (R.seq - i0) / sec, generated: R.stats.generatedPct, encFps: (s1.encoded - s0.encoded) / sec, shownFps: (s1.shown - s0.shown) / sec,
          stats: s1, mean, sd: Math.sqrt(Math.max(0, sq / n - mean * mean)), rect: [vr.width, vr.height], stage: [st.width, st.height],
          lag: R.lag(), delay: rtxFg.delay(), upscaler: R.upscaler, chip: document.querySelector('#chip-fg').textContent,
          statsText: document.querySelector('#stats').textContent
        };
      });
      console.log('RTX + Frame-Gen', res);
      assert.ok(res.cls.includes('rtx') && res.cls.includes('rtxfg'));
      assert.equal(res.viewHidden, false);
      assert.ok(res.viewPlaying, 'kodiertes Video läuft');
      assert.deepEqual(res.size, [320, 180], 'Originalgröße – hochrechnen macht der Treiber');
      assert.deepEqual(res.canvas, [320, 180]);
      assert.equal(res.srcVis, 'hidden', 'Quellvideo verdeckt (nur ein Video im Overlay)');
      assert.equal(res.upscaler, 'OFF', 'kein eigener Upscaler vor RTX Video');
      // Software-GPU und Software-Encoder: hier nur wenige Bilder/s – auf einer RTX-Karte kodiert der Hardware-Encoder
      assert.ok(res.ingestFps > 5, 'Quellbilder kommen trotz verdecktem Video an: ' + res.ingestFps);
      assert.ok(res.generated > 0, 'Zwischenbilder werden erzeugt: ' + res.generated + ' %');
      assert.ok(res.encFps > 4 && res.shownFps > 4, `kodiert ${res.encFps}/s, angezeigt ${res.shownFps}/s`);
      assert.ok(res.mean > 20 && res.sd > 10, `Bild nicht schwarz/leer: ${res.mean} ± ${res.sd}`);
      assert.ok(Math.abs(res.rect[0] - res.stage[0]) < 2 || Math.abs(res.rect[1] - res.stage[1]) < 2, 'füllt das Fenster');
      assert.ok(res.delay > 0 && res.delay < 1, 'Verzögerung gemessen: ' + res.delay);
      assert.notEqual(res.chip, 'Aus (RTX)');
      assert.match(res.statsText, /RTX \+ Frame-Gen: 320×180 live kodiert/);
      await page.screenshot({ path: path.join(os.tmpdir(), 'flux-rtxfg.png') });
      // ausschalten -> nur RTX Video, eigene Pipeline ruht wieder
      await page.evaluate(() => setS({ rtxFrameGen: false }));
      const off = await page.evaluate(async () => {
        await new Promise((r) => setTimeout(r, 300));
        const s0 = R.seq;
        await new Promise((r) => setTimeout(r, 1200));
        return { cls: [...document.querySelector('#stage').classList], view: document.querySelector('#rtxvideo').hidden, seq: R.seq - s0, srcVis: getComputedStyle(document.querySelector('#video')).visibility, fg: rtxFg };
      });
      assert.deepEqual([off.cls.includes('rtx'), off.cls.includes('rtxfg'), off.view, off.seq, off.srcVis, off.fg], [true, false, true, 0, 'visible', null]);
      assert.deepEqual(errors, []);
    } finally { await app.close(); }
  } finally { fs.rmSync(dir, { recursive: true, force: true }); }
});
