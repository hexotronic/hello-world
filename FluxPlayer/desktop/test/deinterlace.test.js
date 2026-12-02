'use strict';
// GPU-Test des Deinterlacers in Chromium (WebGL2, SwiftShader): Halbbild-Videos (zwei Zeitpunkte ineinander
// verschachtelt) werden erkannt und entkämmt, Vollbild-Videos mit feinen Linien bleiben unverändert.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');

const root = path.join(__dirname, '..');
const scripts = ['src/generated/flux-shaders.js', 'src/generated/flux-upscalers.js', 'src/renderer/player/mpvhook.js', 'src/renderer/player/flux-renderer.js']
  .map((f) => fs.readFileSync(path.join(root, f), 'utf8'));

let chromium;
try { ({ chromium } = require('playwright')); } catch (_) { chromium = null; }

test('Deinterlacer: Kämme weg, Vollbilder unverändert', { timeout: 180000 }, async (t) => {
  if (!chromium) return t.skip('playwright nicht installiert');
  const browser = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] });
  try {
    const page = await browser.newPage();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    await page.setContent('<!doctype html><html><body style="margin:0;background:#000"><canvas id="c"></canvas></body></html>');
    for (const s of scripts) await page.addScriptTag({ content: s });

    const res = await page.evaluate(() => {
      const W = 360; const H = 288;
      const canvas = document.getElementById('c'); canvas.width = W; canvas.height = H;
      const a = document.createElement('canvas'); a.width = W; a.height = H;
      const b = document.createElement('canvas'); b.width = W; b.height = H;
      const out = document.createElement('canvas'); out.width = W; out.height = H;
      // Szene: Verlauf, bewegte Kästen mit Muster, feste 1-px-Linien (alle 3 Zeilen) und Text
      function scene(ctx, x) {
        const g = ctx.createLinearGradient(0, 0, W, H); g.addColorStop(0, '#203048'); g.addColorStop(1, '#605040');
        ctx.fillStyle = g; ctx.fillRect(0, 0, W, H);
        for (let i = 0; i < 6; i++) {
          const px = (x * (1 + i % 3) + i * 61) % (W + 60) - 40;
          ctx.fillStyle = `hsl(${i * 57},70%,${35 + i * 7}%)`; ctx.fillRect(px, 20 + i * 42, 46, 34);
          ctx.fillStyle = '#fff'; ctx.fillRect(px + 8, 28 + i * 42, 6, 18);
        }
        ctx.fillStyle = '#e0e0e0';
        for (let y = 200; y < 240; y += 3) ctx.fillRect(200, y, 140, 1);
        ctx.font = 'bold 22px sans-serif'; ctx.fillText('Kamera 1998', 16, 270);
      }
      // Halbbild-Bild: gerade Zeilen von Zeitpunkt t, ungerade von t + ½
      function woven(x, dx) {
        scene(a.getContext('2d'), x); scene(b.getContext('2d'), x + dx / 2);
        const da = a.getContext('2d').getImageData(0, 0, W, H); const db = b.getContext('2d').getImageData(0, 0, W, H).data;
        for (let y = 1; y < H; y += 2) da.data.set(db.subarray(y * W * 4, (y + 1) * W * 4), y * W * 4);
        out.getContext('2d').putImageData(da, 0, 0);
        return out;
      }
      function progressive(x) { scene(out.getContext('2d'), x); return out; }
      function teeth(px) { // Stellen, an denen eine Zeile gegenüber beiden Nachbarzeilen deutlich springt
        const L = (x, y) => { const i = (y * W + x) * 4; return 0.299 * px[i] + 0.587 * px[i + 1] + 0.114 * px[i + 2]; };
        let n = 0;
        // nur der Bereich der bewegten Kästen (Bildzeilen 2–190; GL liest von unten)
        for (let y = H - 190; y < H - 2; y++) for (let x = 0; x < W; x++) {
          const c = L(x, y); const u = L(x, y - 1); const d = L(x, y + 1);
          if (Math.max(c - Math.max(u, d), Math.min(u, d) - c) > 40) n++;
        }
        return n;
      }
      function run(frameFn, deinterlace) {
        const r = new FluxRenderer(canvas, { shaders: FLUX_SHADERS, upscalers: FLUX_UPSCALERS, onError: (m) => { window.__err = m; } });
        r.upscaler = 'OFF'; r.mode = 'OFF'; r.deinterlace = deinterlace; r.setVideoSize(W, H);
        for (let i = 0; i < 8; i++) r.ingest(frameFn(i * 14), i / 25);
        const gl = r.gl;
        const px = new Uint8Array(W * H * 4);
        gl.bindFramebuffer(gl.FRAMEBUFFER, r.srcFbo);
        gl.readPixels(0, 0, W, H, gl.RGBA, gl.UNSIGNED_BYTE, px);
        const st = r.deinterlaceState(true);
        return { px, teeth: teeth(px), on: st.on, score: st.score, srcW: r.srcW, srcH: r.srcH };
      }
      // kleines Fenster: Quelle wird auf Anzeigegröße verkleinert – getrennt wird trotzdem in voller Zeilenzahl
      canvas.width = 180; canvas.height = 144;
      const rs = new FluxRenderer(canvas, { shaders: FLUX_SHADERS, upscalers: FLUX_UPSCALERS, onError: (m) => { window.__err = m; } });
      rs.upscaler = 'OFF'; rs.mode = 'OFF'; rs.downscaleToDisplay = true; rs.setVideoSize(W, H);
      for (let i = 0; i < 8; i++) rs.ingest(woven(i * 14, 14), i / 25);
      const small = { size: [rs.srcW, rs.srcH], on: rs.deinterlaceState(true).on };
      canvas.width = W; canvas.height = H;
      const wOff = run((x) => woven(x, 14), false);
      const wOn = run((x) => woven(x, 14), true);
      const pOff = run(progressive, false);
      const pOn = run(progressive, true);
      let changed = 0;
      for (let i = 0; i < pOn.px.length; i += 4) if (Math.abs(pOn.px[i] - pOff.px[i]) > 2 || Math.abs(pOn.px[i + 1] - pOff.px[i + 1]) > 2) changed++;
      return {
        wovenOff: wOff.teeth, wovenOn: wOn.teeth, wovenDetected: wOn.on, wovenScore: wOn.score,
        progOff: pOff.teeth, progOn: pOn.teeth, progDetected: pOn.on, progScore: pOn.score, progChanged: changed,
        size: [wOn.srcW, wOn.srcH], small, err: window.__err || null
      };
    });
    console.log('Deinterlacer', res);
    assert.equal(res.err, null);
    assert.deepEqual(res.size, [360, 288], 'volle Zeilenzahl');
    assert.ok(res.wovenOff > 1500, 'ohne Deinterlacer deutliche Kämme: ' + res.wovenOff);
    assert.ok(res.wovenDetected, 'Zeilensprung erkannt (Anteil ' + res.wovenScore + ')');
    assert.ok(res.wovenOn < res.wovenOff * 0.05, `Kämme fast weg: ${res.wovenOff} -> ${res.wovenOn}`);
    assert.ok(!res.progDetected, 'Vollbild-Video nicht als Zeilensprung erkannt (Anteil ' + res.progScore + ')');
    assert.equal(res.progChanged, 0, 'Vollbild-Video bleibt pixelgenau gleich');
    assert.ok(res.small.size[0] < 360 && res.small.on, 'verkleinerte Quelle: trotzdem erkannt ' + JSON.stringify(res.small));
    assert.deepEqual(errors, []);
  } finally {
    await browser.close();
  }
});
