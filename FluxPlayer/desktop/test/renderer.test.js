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

    // 1b) Artefakt-Schutz: schnelles Objekt (30 px/Bild) – ohne Schutz Doppelkonturen, mit Schutz kaum Mischpixel
    const mask = await page.evaluate(() => {
      const W = 320; const H = 180;
      const src = document.createElement('canvas'); src.width = W; src.height = H;
      const ctx = src.getContext('2d');
      const scene = (t) => { ctx.fillStyle = '#203040'; ctx.fillRect(0, 0, W, H); ctx.fillStyle = '#f0f0f0'; ctx.fillRect(40 + t * 30, 60, 50, 50); };
      const canvas = document.getElementById('c'); canvas.width = W; canvas.height = H;
      const out = {};
      for (const mode of ['BLEND', 'MOTION']) for (const m of [0, 1]) {
        const r = new FluxRenderer(canvas, { shaders: FLUX_SHADERS, upscalers: FLUX_UPSCALERS, onError: () => {} });
        r.upscaler = 'OFF'; r.mode = mode; r.quality = 'QUALITY'; r.contentFps = 24; r.artifactMask = m; r.setVideoSize(W, H);
        [0, 1, 2].forEach((t, i) => { scene(t); r.ingest(src, i / 24); });
        r.vsyncMs = 8;
        r.render(1.5 / 24 + r.expectedInterval() * 1.05 + 0.012, true, 1);
        const px = new Uint8Array(W * H * 4); r.gl.readPixels(0, 0, W, H, r.gl.RGBA, r.gl.UNSIGNED_BYTE, px);
        let mixed = 0;
        for (let i = 0; i < px.length; i += 4) { const g = px[i + 1]; if (g > 90 && g < 200) mixed++; } // weder Hintergrund (~48) noch Objekt (240)
        out[mode + m] = mixed;
      }
      return out;
    });
    console.log('Artefakt-Schutz (Mischpixel)', mask);
    assert.ok(mask.BLEND0 > 500 && mask.BLEND1 < mask.BLEND0 * 0.05, 'Überblenden mit Schutz ohne Doppelkontur');
    assert.ok(mask.MOTION1 < mask.MOTION0 * 0.3, 'Bewegung mit Schutz (Vektor-Auswahl an Kanten) deutlich sauberer');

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

    // 2b) PC-Automatik über KI VL hinaus: geladenes schweres Netz (hier Anime4K S als Platzhalter) wird genommen,
    //     wenn das Budget reicht; ein defektes Netz fällt auf KI VL zurück
    const plus = await page.evaluate(() => {
      const canvas = document.getElementById('c'); canvas.width = 320; canvas.height = 180;
      const src = document.createElement('canvas'); src.width = 160; src.height = 90;
      const ctx = src.getContext('2d'); ctx.fillStyle = '#9fd3f0'; ctx.fillRect(0, 0, 160, 90); ctx.fillStyle = '#123'; ctx.fillRect(40, 20, 50, 40);
      const run = (models) => {
        const r = new FluxRenderer(canvas, { shaders: FLUX_SHADERS, upscalers: FLUX_UPSCALERS, onError: () => {} });
        r.mode = 'OFF'; r.upscalerAuto = true; r.upscaler = 'EDGE'; r.contentType = 'anime';
        r.animePlus = models;
        r.upscaleBudgetMs = () => 1e6; // starke Grafikkarte
        r.setVideoSize(160, 90);
        for (let k = 0; k < 24; k++) { r.ingest(src, k / 30); r.render(k / 30 + 0.05, false, 1); }
        return { chosen: r.autoChosen, info: r.upscaleInfo, ladder: r.animeLadder(), stats: r.stats.upscaler };
      };
      const text = FLUX_UPSCALERS['upscalers/Anime4K_Upscale_CNN_x2_S.glsl'] || Object.values(FLUX_UPSCALERS)[0];
      return { ok: run([{ id: 'test-plus', name: 'Testnetz Plus', text }]), broken: run([{ id: 'kaputt', name: 'Kaputt', text: '//!HOOK MAIN\nkein shader' }]) };
    });
    console.log('PC-Automatik', plus);
    assert.equal(plus.ok.chosen, 'EXT:test-plus', 'schweres Netz gewählt');
    assert.match(plus.ok.info, /Testnetz Plus/);
    assert.deepEqual(plus.ok.ladder, ['EDGE', 'AI_S', 'AI_M', 'AI_VL', 'EXT:test-plus']);
    assert.equal(plus.broken.chosen, 'AI_VL', 'defektes Netz -> KI VL');
    assert.deepEqual(plus.broken.ladder, ['EDGE', 'AI_S', 'AI_M', 'AI_VL']);
    assert.match(up.zoom, /Zoom-Ausschnitt/);
    assert.ok(up.snap && up.snap[0] > 0 && Math.abs(up.snap[2] - 16 / 9) < 0.05, 'Schnappschuss im Zoom: sichtbarer Bereich in 16:9');
    assert.deepEqual(up.down, [164, 92], 'Auf Anzeigegröße verkleinert (320×180 → drei 1,25er-Stufen, nicht kleiner als 160×90)');

    // 2b) Schärfe gegen eine hochaufgelöste Vorlage (Spielszene): Zoom mit Upscaler schärfer als ohne, Schärfung 1:1,
    //     Automatik erkennt Spiel vs. Anime (KI nur bei Anime)
    const sharp = await page.evaluate(() => {
      const GW = 1920, GH = 1080, VW = 480, VH = 270;
      function game() {
        const g = document.createElement('canvas'); g.width = GW; g.height = GH; const c = g.getContext('2d');
        const grd = c.createLinearGradient(0, 0, GW, GH); grd.addColorStop(0, '#2a3b55'); grd.addColorStop(1, '#6b4a2f'); c.fillStyle = grd; c.fillRect(0, 0, GW, GH);
        let seed = 7; const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
        for (let i = 0; i < 5000; i++) { c.fillStyle = `hsl(${80 + rnd() * 60},${30 + rnd() * 40}%,${20 + rnd() * 50}%)`; const q = 1 + rnd() * 5; c.fillRect(rnd() * GW, GH * 0.55 + rnd() * GH * 0.45, q, q); }
        for (let i = 0; i < 30; i++) { c.fillStyle = `hsl(${i * 37 % 360},35%,${30 + i % 4 * 12}%)`; c.fillRect(50 + i * 60, 150 + (i % 5) * 30, 45, 250 - (i % 3) * 40); }
        c.fillStyle = '#fff'; [60, 40, 28, 20, 14].forEach((z, i) => { c.font = `bold ${z}px sans-serif`; c.fillText('Valorant 127/350 HP', 1000, 100 + i * 75); });
        c.strokeStyle = '#ffd24d'; c.lineWidth = 2; for (let i = 1; i < 12; i++) { c.beginPath(); c.arc(1500, 800, i * 20, 0, 7); c.stroke(); }
        return g;
      }
      function anime() {
        const g = document.createElement('canvas'); g.width = VW; g.height = VH; const c = g.getContext('2d');
        c.fillStyle = '#9fd3f0'; c.fillRect(0, 0, VW, VH); c.fillStyle = '#7fb069'; c.fillRect(0, VH * 0.6, VW, VH * 0.4);
        for (let i = 0; i < 8; i++) { c.beginPath(); c.ellipse(40 + i * 55, 80 + (i % 3) * 40, 22, 16, i * 0.3, 0, 7); c.fillStyle = `hsl(${i * 47 % 360},65%,60%)`; c.fill(); c.lineWidth = 2; c.strokeStyle = '#1a1a22'; c.stroke(); }
        return g;
      }
      function scaled(src, sx, sy, sw, sh, W, H) {
        let cur = document.createElement('canvas'); cur.width = sw; cur.height = sh; cur.getContext('2d').drawImage(src, sx, sy, sw, sh, 0, 0, sw, sh);
        while (cur.width / 2 >= W) { const n = document.createElement('canvas'); n.width = cur.width / 2; n.height = cur.height / 2; const nc = n.getContext('2d'); nc.imageSmoothingQuality = 'high'; nc.drawImage(cur, 0, 0, n.width, n.height); cur = n; }
        const o = document.createElement('canvas'); o.width = W; o.height = H; const oc = o.getContext('2d'); oc.imageSmoothingQuality = 'high'; oc.drawImage(cur, 0, 0, W, H); return o;
      }
      const G = game();
      const video = scaled(G, 0, 0, GW, GH, VW, VH);
      const canvas = document.getElementById('c'); canvas.width = VW; canvas.height = VH;
      const lum = (d, i) => 0.299 * d[i] + 0.587 * d[i + 1] + 0.114 * d[i + 2];
      function measure(up, sharpness, zoom) {
        const truth = scaled(G, (GW - GW / zoom) / 2, (GH - GH / zoom) / 2, GW / zoom, GH / zoom, VW, VH).getContext('2d').getImageData(0, 0, VW, VH).data;
        const r = new FluxRenderer(canvas, { shaders: FLUX_SHADERS, upscalers: FLUX_UPSCALERS, onError: () => {} });
        r.mode = 'OFF'; r.upscalerAuto = false; r.upscaler = up; r.sharpness = sharpness; r.setVideoSize(VW, VH);
        const hz = zoom / 2; r.displayRect = [0.5 - hz, 0.5 - hz, 0.5 + hz, 0.5 + hz];
        r.ingest(video, 0); r.render(0.1, false, 1);
        const px = new Uint8Array(VW * VH * 4); r.gl.readPixels(0, 0, VW, VH, r.gl.RGBA, r.gl.UNSIGNED_BYTE, px);
        let se = 0, n = 0, go = 0, gt = 0;
        for (let y = 4; y < VH - 4; y++) for (let x = 4; x < VW - 4; x++) {
          const i = (y * VW + x) * 4; const j = ((VH - 1 - y) * VW + x) * 4; // readPixels: unten zuerst
          const a = lum(px, j), b = lum(truth, i);
          se += (a - b) ** 2; n++;
          go += Math.hypot(lum(px, j + 4) - a, lum(px, j - VW * 4) - a); gt += Math.hypot(lum(truth, i + 4) - b, lum(truth, i + VW * 4) - b);
        }
        return { psnr: se ? 10 * Math.log10(65025 * n / se) : 99, sharp: go / gt };
      }
      const out = {
        z1off: measure('OFF', 0, 1), z1edge0: measure('EDGE', 0, 1), z1edge: measure('EDGE', 0.3, 1),
        z2off: measure('OFF', 0, 2), z2edge: measure('EDGE', 0.3, 2), z2ai: measure('AI_S', 0.3, 2)
      };
      // Automatik: Spielszene -> Film/Spiel (keine KI), Anime -> Anime
      function auto(src) {
        const r = new FluxRenderer(canvas, { shaders: FLUX_SHADERS, upscalers: FLUX_UPSCALERS, onError: () => {} });
        r.mode = 'OFF'; r.upscalerAuto = true; r.upscaler = 'EDGE'; r.aiForFilm = false; r.setVideoSize(VW, VH);
        for (let k = 0; k < 12; k++) { r.ingest(src, k / 30); r.render(k / 30 + 0.05, true, 1); }
        return { anime: r.detector.anime, known: r.detector.known, ok: r.contentAnime, label: r.contentLabel, flat: r.detector.flat, edge: r.detector.edge };
      }
      out.autoGame = auto(video);
      out.autoAnime = auto(anime());
      // Realfilm-Modell geladen: Filme & Spiele -> Realfilm-Stufe, Anime -> Anime4K (Netz hier nur als Platzhalter)
      function autoReal(src) {
        const r = new FluxRenderer(canvas, { shaders: FLUX_SHADERS, upscalers: FLUX_UPSCALERS, onError: () => {} });
        r.mode = 'OFF'; r.upscalerAuto = true; r.upscaler = 'EDGE'; r.setVideoSize(VW, VH);
        r.realModel = { name: 'Test-Realfilm', file: 'x.glsl', text: FLUX_UPSCALERS['upscalers/Anime4K_Upscale_CNN_x2_S.glsl'] };
        r.upscaleBudgetMs = () => 1e6; // alles passt ins Budget
        const hz = 1; r.displayRect = [0.5 - hz, 0.5 - hz, 0.5 + hz, 0.5 + hz]; // Zoom 2× -> es wird hochgerechnet
        const seen = new Set();
        for (let k = 0; k < 14; k++) { r.ingest(src, k / 30); r.render(k / 30 + 0.05, true, 1); seen.add(r.autoChosen); }
        return { last: r.autoChosen, seen: [...seen], info: r.upscaleInfo };
      }
      out.realGame = autoReal(video);
      out.realAnime = autoReal(anime());
      return out;
    });
    console.log('Schärfe', sharp);
    assert.ok(sharp.z1edge0.psnr > 60, 'Kantenadaptiv ohne Schärfung bei 1:1 verändert nichts (früher weicher)');
    assert.ok(sharp.z1edge.sharp > 1.05, 'Schärfung wirkt auch bei 1:1');
    assert.ok(sharp.z2edge.psnr > sharp.z2off.psnr + 0.8, `Zoom 2×: Upscaler (${sharp.z2edge.psnr.toFixed(2)} dB) besser als ohne (${sharp.z2off.psnr.toFixed(2)} dB)`);
    assert.ok(sharp.z2edge.sharp > sharp.z2off.sharp * 1.15, 'Zoom 2×: deutlich schärfer als ohne Upscaler');
    // KI-Netze sehen ihre Nachbarpixel (früher blieb _pt = 0 -> Ergebnis wie ohne Upscaler)
    assert.ok(sharp.z2ai.psnr > sharp.z2edge.psnr + 0.5, `Zoom 2×: KI S (${sharp.z2ai.psnr.toFixed(2)} dB) besser als Kantenadaptiv (${sharp.z2edge.psnr.toFixed(2)} dB)`);
    assert.equal(sharp.autoGame.known, true);
    assert.equal(sharp.autoGame.anime, false, 'Spielszene ist kein Anime -> keine KI');
    assert.equal(sharp.autoAnime.anime, true, 'Anime erkannt -> KI erlaubt');
    assert.equal(sharp.realGame.last, 'REAL', 'Spielszene + geladenes Realfilm-Modell -> Realfilm-Stufe');
    assert.match(sharp.realGame.info, /Test-Realfilm/);
    assert.ok(sharp.realAnime.last.startsWith('AI_'), `Anime -> Anime4K (${sharp.realAnime.last})`);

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
        // mind. 2 s; in langsamer CPU-Grafikemulation weiter, bis genug Videobilder da sind (höchstens 10 s)
        function loop(now) {
          r.render(v.currentTime, !v.paused, v.playbackRate, now); draws++;
          const el = performance.now() - t0;
          if (el < 2000 || (frames < 12 && el < 10000)) requestAnimationFrame(loop); else resolve();
        }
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
