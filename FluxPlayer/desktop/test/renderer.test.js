'use strict';
// GPU-Test der Windows-Pipeline in Chromium (WebGL2, SwiftShader): Zwischenbilder, Upscaler, KI, Zoom, echtes Video.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const http = require('http');
const path = require('path');

const root = path.join(__dirname, '..');
const scripts = ['src/generated/flux-shaders.js', 'src/generated/flux-upscalers.js', 'src/renderer/player/mpvhook.js', 'src/renderer/player/flux-renderer.js']
  .map((f) => fs.readFileSync(path.join(root, f), 'utf8'));

let chromium;
try { ({ chromium } = require('playwright')); } catch (_) { chromium = null; }

test('Windows-Renderer: Zwischenbilder, Upscaler, KI, Zoom, Video', { timeout: 300000 }, async (t) => {
  if (!chromium) return t.skip('playwright nicht installiert');
  // kleiner Server für Seite + Testvideo (gleiche Herkunft -> WebGL darf das Video lesen)
  const server = http.createServer((req, res) => {
    if (req.url.startsWith('/pan.webm')) {
      const data = fs.readFileSync(path.join(__dirname, 'fixtures/pan.webm'));
      res.writeHead(200, { 'Content-Type': 'video/webm', 'Content-Length': data.length, 'Accept-Ranges': 'bytes' });
      return res.end(data);
    }
    res.writeHead(200, { 'Content-Type': 'text/html' });
    res.end('<!doctype html><html><body style="margin:0;background:#000"><canvas id="c" width="640" height="360"></canvas><video id="v" muted playsinline></video></body></html>');
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const browser = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', '--autoplay-policy=no-user-gesture-required'] });
  try {
    const page = await browser.newPage();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    await page.goto(`http://127.0.0.1:${server.address().port}/`);
    for (const s of scripts) await page.addScriptTag({ content: s });

    // 1) synthetische Kamerafahrt: Zwischenbild bei t=0,5 gegen die echte Mitte
    const motion = await page.evaluate(() => {
      const W = 320; const H = 180;
      const src = document.createElement('canvas'); src.width = W; src.height = H;
      const ctx = src.getContext('2d');
      function scene(dx) {
        ctx.fillStyle = '#203040'; ctx.fillRect(0, 0, W, H);
        for (let i = 0; i < 40; i++) {
          const x = ((i * 53) % 400) - 40 + dx; const y = (i * 37) % H;
          ctx.fillStyle = `hsl(${(i * 47) % 360},70%,${40 + (i % 5) * 8}%)`;
          ctx.fillRect(x, y, 18 + (i % 4) * 6, 12 + (i % 3) * 8);
        }
      }
      const canvas = document.getElementById('c');
      canvas.width = W; canvas.height = H;
      const r = new FluxRenderer(canvas, { shaders: FLUX_SHADERS, upscalers: FLUX_UPSCALERS, onError: (m) => { window.__err = m; } });
      r.upscaler = 'OFF'; r.mode = 'MOTION'; r.quality = 'QUALITY'; r.contentFps = 24;
      r.setVideoSize(W, H);
      const frames = [0, 16, 32];
      frames.forEach((dx, i) => { scene(dx); r.ingest(src, i / 24); });
      const gl = r.gl;
      function grab() { const px = new Uint8Array(W * H * 4); gl.readPixels(0, 0, W, H, gl.RGBA, gl.UNSIGNED_BYTE, px); return px; }
      function truth(dx) { scene(dx); const d = ctx.getImageData(0, 0, W, H).data; const out = new Uint8Array(W * H * 4); for (let y = 0; y < H; y++) out.set(d.subarray((H - 1 - y) * W * 4, (H - y) * W * 4), y * W * 4); return out; }
      function psnr(a, b) { let se = 0; let n = 0; for (let y = 16; y < H - 16; y++) for (let x = 24; x < W - 24; x++) { const i = (y * W + x) * 4; for (let c = 0; c < 3; c++) { const d = a[i + c] - b[i + c]; se += d * d; n++; } } return se === 0 ? 99 : 10 * Math.log10(65025 * n / se); }
      // Wiedergabeposition so wählen, dass genau die Mitte zwischen Bild 1 und 2 gezeigt wird
      const lag = r.expectedInterval() * 1.05 + 0.012;
      r.vsyncMs = 8; // „144 Hz“
      r.render(1.5 / 24 + lag, true, 1);
      const mid = grab();
      const gt = truth(24);
      r.mode = 'BLEND';
      r.render(1.5 / 24 + lag, true, 1);
      const blend = grab();
      r.mode = 'MOTION_PRO';
      r.render(1.5 / 24 + lag, true, 1);
      const pro = grab();
      // Pause: genau das letzte Bild
      r.mode = 'MOTION';
      r.render(5, false, 1);
      const paused = grab();
      return { motion: psnr(mid, gt), blend: psnr(blend, gt), pro: psnr(pro, gt), paused: psnr(paused, truth(32)), err: window.__err || null, stats: r.stats };
    });
    console.log('Zwischenbild PSNR', motion);
    assert.equal(motion.err, null);
    assert.ok(motion.paused > 40, 'Pause zeigt das letzte Bild');
    assert.ok(motion.motion > motion.blend + 3, `Bewegung (${motion.motion.toFixed(1)} dB) deutlich besser als Überblenden (${motion.blend.toFixed(1)} dB)`);
    assert.ok(motion.pro > motion.blend + 3);

    // 2) Upscaler: kantenadaptiv, KI S, Zoom-Ausschnitt, Downscaler
    const up = await page.evaluate(() => {
      const canvas = document.getElementById('c');
      canvas.width = 1280; canvas.height = 720;
      const W = 320; const H = 180;
      const src = document.createElement('canvas'); src.width = W; src.height = H;
      const ctx = src.getContext('2d');
      ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, W, H);
      ctx.fillStyle = '#000'; ctx.font = 'bold 40px sans-serif'; ctx.fillText('FluxPlayer', 30, 100);
      const out = {};
      const r = new FluxRenderer(canvas, { shaders: FLUX_SHADERS, upscalers: FLUX_UPSCALERS, onError: (m) => { out.err = m; } });
      r.mode = 'OFF'; r.upscalerAuto = false; r.setVideoSize(W, H);
      r.upscaler = 'EDGE'; r.ingest(src, 0); r.render(0, false, 1);
      out.edge = r.upscaleInfo;
      r.upscaler = 'AI_S'; r.render(0, false, 1);
      out.ai = r.upscaleInfo;
      out.floatTargets = r.floatTargets;
      const px = new Uint8Array(4); r.gl.readPixels(640, 360, 1, 1, r.gl.RGBA, r.gl.UNSIGNED_BYTE, px); out.center = Array.from(px);
      r.displayRect = [-1.5, -1.5, 2.5, 2.5]; // 4x Zoom
      r.render(0, false, 1);
      out.zoom = r.upscaleInfo;
      const snap = r.snapshot(); out.snap = snap ? [snap.width, snap.height, Math.round(snap.aspect * 100) / 100] : null;
      r.displayRect = [0, 0, 1, 1];
      r.upscaler = 'OFF'; r.downscaleToDisplay = true;
      canvas.width = 160; canvas.height = 90; // kleines Fenster (z. B. Bild-in-Bild)
      r.render(0, false, 1);
      out.down = [r.srcW, r.srcH];
      return out;
    });
    console.log('Upscaler', up);
    assert.ok(!up.err, up.err);
    assert.match(up.edge, /320×180 → 1280×720/);
    assert.ok(up.floatTargets);
    assert.match(up.ai, /320×180 → 1280×720/);
    assert.ok(!/KI nicht verfügbar|KI-Fehler/.test(up.ai), up.ai);
    assert.match(up.zoom, /Zoom-Ausschnitt/);
    assert.ok(up.snap && up.snap[0] > 0 && Math.abs(up.snap[2] - 16 / 9) < 0.05, 'Schnappschuss im Zoom: sichtbarer Bereich in 16:9');
    assert.deepEqual(up.down, [164, 92], 'Auf Anzeigegröße verkleinert (320×180 → drei 1,25er-Stufen, nicht kleiner als 160×90)');

    // 3) echtes Video über requestVideoFrameCallback
    const video = await page.evaluate(async () => {
      const canvas = document.getElementById('c');
      canvas.width = 640; canvas.height = 360;
      const v = document.getElementById('v');
      const r = new FluxRenderer(canvas, { shaders: FLUX_SHADERS, upscalers: FLUX_UPSCALERS, onError: (m) => { window.__verr = m; } });
      r.mode = 'MOTION'; r.upscaler = 'EDGE'; r.contentFps = 24;
      let frames = 0;
      const onFrame = (now, meta) => { r.setVideoSize(v.videoWidth, v.videoHeight); r.ingest(v, meta.mediaTime); frames++; v.requestVideoFrameCallback(onFrame); };
      v.requestVideoFrameCallback(onFrame);
      v.src = '/pan.webm';
      await v.play();
      const t0 = performance.now();
      let draws = 0;
      await new Promise((resolve) => {
        function loop(now) { r.render(v.currentTime, !v.paused, v.playbackRate, now); draws++; if (performance.now() - t0 < 2000) requestAnimationFrame(loop); else resolve(); }
        requestAnimationFrame(loop);
      });
      v.pause();
      return { frames, draws, stats: r.stats, err: window.__verr || null, w: v.videoWidth };
    });
    console.log('Video', video);
    assert.equal(video.err, null);
    assert.equal(video.w, 320);
    assert.ok(video.frames >= 10, 'Videobilder angekommen');
    // Anzahl Anzeige- vs. Videobilder hängt in der CPU-Grafikemulation vom Zufall ab – entscheidend ist,
    // dass die Anzeige mithält und Zwischenbilder entstehen
    assert.ok(video.draws >= video.frames * 0.8, 'Anzeige hält mit');
    assert.equal(video.stats.active, 'Bewegung');
    assert.ok(video.stats.generatedPct > 0, 'Zwischenbilder werden erzeugt');
    assert.deepEqual(errors, []);
  } finally {
    await browser.close();
    server.close();
  }
});
