'use strict';
// Geisterbilder der Frame-Generierung messen (WebGL2 in Chromium, SwiftShader): Zwischenbild t = 0,5 gegen die
// echte Mitte. Szenen, bei denen die Bewegungsschätzung ungenau ist: Drehung, Verdeckung, sehr schneller Schwenk,
// laufende Person mit schnell schwingenden Armen/Beinen (aufgedeckter Hintergrund -> früher „Flecken“).
// „Geister“ = Pixel mit mittlerem Fehler (halbtransparente Doppelkontur), „grob“ = ganz falsches Bild.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');

const root = path.join(__dirname, '..');
const scripts = ['src/generated/flux-shaders.js', 'src/generated/flux-upscalers.js', 'src/renderer/player/mpvhook.js', 'src/renderer/player/flux-renderer.js']
  .map((f) => fs.readFileSync(path.join(root, f), 'utf8'));

let chromium;
try { ({ chromium } = require('playwright')); } catch (_) { chromium = null; }

/** Misst die Szenen (480×270 × scale) mit der gegebenen Qualitätsstufe, Ergebnis je Szene { psnr, ghost, big } */
async function measure(scale, quality, only) {
  const browser = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] });
  try {
    const page = await browser.newPage();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    await page.setContent('<!doctype html><html><body><canvas id="c"></canvas></body></html>');
    for (const s of scripts) await page.addScriptTag({ content: s });
    const res = await page.evaluate(({ S, quality, only }) => {
      const W = 480 * S; const H = 270 * S;
      const src = document.createElement('canvas'); src.width = W; src.height = H; const ctx = src.getContext('2d');
      function noise(w, h, seed, f) {
        const c = document.createElement('canvas'); c.width = w; c.height = h; const x = c.getContext('2d'); const d = x.createImageData(w, h);
        let s = seed; const r = () => (s = (s * 16807) % 2147483647) / 2147483647;
        for (let i = 0; i < w * h; i++) { const [a, b, cc] = f(r, i % w, Math.floor(i / w)); d.data[i * 4] = a; d.data[i * 4 + 1] = b; d.data[i * 4 + 2] = cc; d.data[i * 4 + 3] = 255; }
        x.putImageData(d, 0, 0); return c;
      }
      const leaves = noise(900, H, 7, (r, x, y) => { const v = 60 + r() * 90 + 30 * Math.sin(x * 0.15) * Math.sin(y * 0.2); return [v * 0.6, v, v * 0.35]; });
      const fur = noise(160, 110, 3, (r, x, y) => { const v = 90 + r() * 60 + 20 * Math.sin(y * 0.5 + x * 0.1); return [v, v * 0.75, v * 0.5]; });
      const photo = noise(W, H, 11, (r, x, y) => { const v = 120 + 50 * Math.sin(x * 0.05 + Math.sin(y * 0.03) * 3) + r() * 40; const bars = ((x >> 4) + (y >> 4)) % 2 ? 30 : -30; return [v + bars, v * 0.9, v * 0.7 - bars]; });
      const text = (c) => { c.fillStyle = '#fff'; c.font = 'bold 26px sans-serif'; c.fillText('FluxPlayer 2026', 150, 140); c.strokeStyle = '#222'; c.lineWidth = 3; c.strokeRect(120, 100, 240, 70); };
      function limb(c, x, y, a1, l1, a2, l2, w, col) {
        const x1 = x + Math.sin(a1) * l1; const y1 = y + Math.cos(a1) * l1; const x2 = x1 + Math.sin(a1 + a2) * l2; const y2 = y1 + Math.cos(a1 + a2) * l2;
        c.strokeStyle = col; c.lineWidth = w; c.lineCap = 'round'; c.beginPath(); c.moveTo(x, y); c.lineTo(x1, y1); c.lineTo(x2, y2); c.stroke();
      }
      // läuft nach rechts, Kamera schwenkt mit; Arme und Beine schwingen schnell (Periode 8 Bilder)
      function person(c, t) {
        c.drawImage(leaves, -t * 9, 0);
        const x = 170 + t * 14; const y = 95; const sw = Math.sin(t * Math.PI * 2 / 8);
        limb(c, x - 6, y + 70, sw * 0.8, 50, Math.max(0, -sw) * 0.9, 48, 16, '#283a78');
        limb(c, x + 6, y + 70, -sw * 0.8, 50, Math.max(0, sw) * 0.9, 48, 16, '#31468c');
        c.save(); c.beginPath(); c.roundRect(x - 20, y, 40, 75, 8); c.clip(); c.drawImage(fur, x - 40, y - 10); c.restore();
        limb(c, x - 18, y + 6, -sw * 1.1 - 0.1, 38, -0.4 - 0.5 * Math.max(0, sw), 34, 11, '#d9a07a');
        limb(c, x + 18, y + 6, sw * 1.1 + 0.1, 38, 0.4 + 0.5 * Math.max(0, -sw), 34, 11, '#e0aa84');
        c.fillStyle = '#e3b08c'; c.beginPath(); c.arc(x, y - 18, 17, 0, 7); c.fill(); c.fillStyle = '#3a2618'; c.beginPath(); c.arc(x, y - 24, 17, Math.PI, 0); c.fill();
      }
      // Bewegungsunschärfe wie bei einer Kamera (Belichtung über ein halbes Bild)
      const acc = document.createElement('canvas'); acc.width = W; acc.height = H; const actx = acc.getContext('2d');
      function blurred(t, f) {
        const N = 8; const sum = new Float32Array(W * H * 4);
        for (let k = 0; k < N; k++) {
          actx.save(); actx.setTransform(S, 0, 0, S, 0, 0); f(actx, t - 0.25 + 0.5 * k / (N - 1)); actx.restore();
          const d = actx.getImageData(0, 0, W, H).data; for (let i = 0; i < d.length; i++) sum[i] += d[i];
        }
        const img = ctx.createImageData(W, H); for (let i = 0; i < sum.length; i++) img.data[i] = sum[i] / N;
        ctx.setTransform(1, 0, 0, 1, 0, 0); ctx.putImageData(img, 0, 0);
      }
      const scenes = {
        Drehung: (t) => { ctx.drawImage(leaves, 0, 0); ctx.save(); ctx.translate(240, 135); ctx.rotate(t * 0.12); ctx.beginPath(); ctx.arc(0, 0, 110, 0, 7); ctx.clip(); ctx.drawImage(photo, -240, -135); ctx.translate(-240, -135); text(ctx); ctx.restore(); },
        Verdeckung: (t) => { ctx.drawImage(leaves, 0, 0); ctx.save(); ctx.beginPath(); ctx.ellipse(150 + t * 14, 140, 80, 55, 0, 0, Math.PI * 2); ctx.clip(); ctx.drawImage(fur, 70 + t * 14, 85); ctx.restore(); },
        Schnell: (t) => { ctx.drawImage(leaves, -t * 34, 0); ctx.fillStyle = '#eee'; ctx.fillRect(300 - t * 20, 40, 60, 60); },
        Person: (t) => person(ctx, t),
        'Person-Unschärfe': (t) => blurred(t, person)
      };
      const canvas = document.getElementById('c'); canvas.width = W; canvas.height = H;
      const out = {};
      for (const [name, f] of Object.entries(scenes)) {
        if (only && !only.includes(name)) continue;
        const draw = (t) => { ctx.save(); ctx.setTransform(S, 0, 0, S, 0, 0); f(t); ctx.restore(); };
        draw(1.5); const gt = ctx.getImageData(0, 0, W, H).data;
        const r = new FluxRenderer(canvas, { shaders: FLUX_SHADERS, upscalers: FLUX_UPSCALERS, onError: (m) => { window.__err = m; } });
        r.upscaler = 'OFF'; r.mode = 'MOTION'; r.quality = quality; r.contentFps = 24; r.artifactMask = 1; r.setVideoSize(W, H);
        [0, 1, 2].forEach((tt, i) => { draw(tt); r.ingest(src, i / 24); });
        r.vsyncMs = 8; r.render(1.5 / 24 + r.expectedInterval() * 1.05 + 0.012, true, 1);
        const px = new Uint8Array(W * H * 4); r.gl.bindFramebuffer(r.gl.FRAMEBUFFER, null); r.gl.readPixels(0, 0, W, H, r.gl.RGBA, r.gl.UNSIGNED_BYTE, px);
        let se = 0; let ghost = 0; let big = 0;
        for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
          const i = ((H - 1 - y) * W + x) * 4; const j = (y * W + x) * 4; let m = 0;
          for (let c = 0; c < 3; c++) { const d = px[i + c] - gt[j + c]; se += d * d; m = Math.max(m, Math.abs(d)); }
          if (m > 70) big++; else if (m > 15) ghost++;
        }
        const n = W * H;
        out[name] = { psnr: +(10 * Math.log10(65025 * n * 3 / se)).toFixed(2), ghost: +(100 * ghost / n).toFixed(1), big: +(100 * big / n).toFixed(1) };
        r.destroy && r.destroy();
      }
      return { out, err: window.__err || null };
    }, { S: scale, quality, only: only || null });
    return { ...res, errors };
  } finally {
    await browser.close();
  }
}

test('Frame-Generierung: wenig Geisterbilder und keine Flecken (480×270, Ausgewogen)', { timeout: 600000 }, async (t) => {
  if (!chromium) return t.skip('playwright nicht installiert');
  const res = await measure(1, 'BALANCED');
  console.log('Geisterbilder', res.out);
  assert.equal(res.err, null);
  assert.deepEqual(res.errors, []);
  // Vorher (2.11): Drehung 25,7 dB / 23,6 % Geister, Verdeckung 27,2 dB / 24,8 %, Schnell 22,5 dB / 1,1 % grob
  assert.ok(res.out.Drehung.ghost < 15 && res.out.Drehung.psnr > 26.5, 'Drehung: ' + JSON.stringify(res.out.Drehung));
  assert.ok(res.out.Verdeckung.ghost < 15 && res.out.Verdeckung.psnr > 29.5, 'Verdeckung: ' + JSON.stringify(res.out.Verdeckung));
  assert.ok(res.out.Schnell.psnr > 22.1 && res.out.Schnell.big < 1.8, 'schneller Schwenk nicht schlechter: ' + JSON.stringify(res.out.Schnell));
  // Vorher (2.12): Person 22,0 dB, mit Bewegungsunschärfe 25,0 dB (Flecken aus Vordergrund-Textur hinter Armen/Körper)
  assert.ok(res.out.Person.psnr > 23.2, 'Person: ' + JSON.stringify(res.out.Person));
  assert.ok(res.out['Person-Unschärfe'].psnr > 27.0, 'Person mit Unschärfe: ' + JSON.stringify(res.out['Person-Unschärfe']));
});

test('Frame-Generierung: schneller Schwenk in 1920×1080 bei „Qualität“', { timeout: 600000 }, async (t) => {
  if (!chromium) return t.skip('playwright nicht installiert');
  const res = await measure(4, 'QUALITY', ['Schnell', 'Person']);
  console.log('Geisterbilder 1080p', res.out);
  assert.equal(res.err, null);
  assert.deepEqual(res.errors, []);
  // Vorher (2.12): Suchreichweite zu kurz -> Schnell 20,5 dB / 60 % Geister / 3,3 % grob; Person 26,1 dB
  assert.ok(res.out.Schnell.psnr > 25 && res.out.Schnell.big < 1.5, 'Schnell 1080p: ' + JSON.stringify(res.out.Schnell));
  assert.ok(res.out.Person.psnr > 26.2, 'Person 1080p: ' + JSON.stringify(res.out.Person));
});
