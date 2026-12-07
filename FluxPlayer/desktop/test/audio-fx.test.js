'use strict';
// „Dialog verstärken“ und Ton-Versatz je Gerät; Bildverzögerung im Renderer (Chromium, WebGL2 per SwiftShader).
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const A = require('../src/renderer/player/audio-fx.js');

const root = path.join(__dirname, '..');
let chromium;
try { ({ chromium } = require('playwright')); } catch (_) { chromium = null; }

test('Ton-Versatz: Gerätename, Aufteilung Ton/Bild, je Gerät gemerkt', () => {
  assert.equal(A.deviceKey('Standard - Kopfhörer (WH-1000XM4 Stereo)'), 'Kopfhörer (WH-1000XM4 Stereo)');
  assert.equal(A.deviceKey('Default - Speakers (Realtek(R) Audio)'), 'Speakers (Realtek(R) Audio)');
  assert.equal(A.deviceKey('Kommunikation - Headset (AirPods Pro)'), 'Headset (AirPods Pro)');
  assert.equal(A.deviceKey(''), '');
  assert.ok(A.isBluetooth('Kopfhörer (WH-1000XM4 Stereo)'));
  assert.ok(A.isBluetooth('Headset (AirPods Pro)'));
  assert.ok(!A.isBluetooth('Lautsprecher (Realtek(R) Audio)'));
  // negativ = Ton früher -> Bild verzögern; positiv = Ton verzögern
  assert.deepEqual(A.split(-200), { audio: 0, video: 0.2 });
  assert.deepEqual(A.split(150), { audio: 0.15, video: 0 });
  assert.deepEqual(A.split(-5000), { audio: 0, video: 1 });
  assert.deepEqual(A.split('x'), { audio: 0, video: 0 });
  // je Gerät, sonst allgemein
  let m = A.withDelay({}, 'Kopfhörer (WH-1000XM4 Stereo)', -230);
  assert.equal(A.delayFor(m, 'Kopfhörer (WH-1000XM4 Stereo)', 40), -230);
  assert.equal(A.delayFor(m, 'Lautsprecher', 40), 40);
  assert.equal(A.delayFor(m, '', 40), 40);
  m = A.withDelay(m, 'Kopfhörer (WH-1000XM4 Stereo)', null);
  assert.deepEqual(m, {});
  // höchstens 30 Geräte, älteste fallen heraus
  for (let i = 0; i < 35; i++) m = A.withDelay(m, 'Gerät ' + i, -i);
  assert.equal(Object.keys(m).length, 30);
  assert.ok(!('Gerät 0' in m) && 'Gerät 34' in m);
  assert.deepEqual(A.DIALOG_IDS, ['off', 'light', 'strong']);
  assert.equal(A.dialogLevel('off'), null);
  assert.equal(A.dialogLevel('kaputt'), null);
});

test('Dialog verstärken: Stimme in der Mitte lauter, Seiten leiser (WebAudio, auch 5.1)', { timeout: 120000 }, async (t) => {
  if (!chromium) return t.skip('playwright nicht installiert');
  const browser = await chromium.launch();
  try {
    const page = await browser.newPage();
    await page.setContent('<!doctype html><html><body></body></html>');
    await page.addScriptTag({ content: fs.readFileSync(path.join(root, 'src/renderer/player/audio-fx.js'), 'utf8') });
    const r = await page.evaluate(async () => {
      const SR = 48000; const N = SR;
      // Mitte: „Stimme“ 1,8 kHz (links = rechts); Seiten: „Musik“ 400 Hz (links = −rechts)
      async function run(level, channels) {
        const ctx = new OfflineAudioContext(2, N, SR);
        const buf = ctx.createBuffer(channels, N, SR);
        for (let i = 0; i < N; i++) {
          const v = 0.25 * Math.sin(2 * Math.PI * 1800 * i / SR);
          const m = 0.25 * Math.sin(2 * Math.PI * 400 * i / SR);
          if (channels === 2) { buf.getChannelData(0)[i] = v + m; buf.getChannelData(1)[i] = v - m; } else {
            // 5.1: L, R, C, LFE, SL, SR – Stimme im Center, Musik links/rechts gegenphasig
            buf.getChannelData(0)[i] = m; buf.getChannelData(1)[i] = -m; buf.getChannelData(2)[i] = v;
          }
        }
        const src = ctx.createBufferSource(); src.buffer = buf;
        const st = AudioFx.createDialogStage(ctx);
        st.set(level, 0);
        src.connect(st.input); st.output.connect(ctx.destination);
        src.start();
        const out = await ctx.startRendering();
        // Goertzel über die zweite Hälfte (nach dem Einschwingen), Mitte und Seite getrennt
        const L = out.getChannelData(0); const R = out.getChannelData(1);
        const amp = (f, sig) => {
          const k = 2 * Math.cos(2 * Math.PI * f / SR); let s1 = 0; let s2 = 0;
          for (let i = N / 2; i < N; i++) { const s0 = sig(i) + k * s1 - s2; s2 = s1; s1 = s0; }
          return Math.sqrt(s1 * s1 + s2 * s2 - k * s1 * s2) / (N / 4);
        };
        return {
          voice: amp(1800, (i) => (L[i] + R[i]) / 2),
          music: amp(400, (i) => (L[i] - R[i]) / 2),
          peak: Math.max(...L.subarray(N / 2).map(Math.abs), ...R.subarray(N / 2).map(Math.abs))
        };
      }
      return { off: await run('off', 2), light: await run('light', 2), strong: await run('strong', 2), off6: await run('off', 6), strong6: await run('strong', 6) };
    });
    const db = (a, b) => 20 * Math.log10(a / b);
    const rel = (x) => db(x.voice, x.music); // Stimme gegenüber Musik
    console.log('Dialog', Object.fromEntries(Object.entries(r).map(([k, v]) => [k, { voice: v.voice.toFixed(3), music: v.music.toFixed(3), relDb: rel(v).toFixed(1) }])));
    assert.ok(Math.abs(rel(r.off)) < 0.5, 'aus: unverändert');
    assert.ok(rel(r.light) - rel(r.off) > 3, `leicht: Stimme ${(rel(r.light) - rel(r.off)).toFixed(1)} dB deutlicher`);
    assert.ok(rel(r.strong) - rel(r.off) > 8, `stark: Stimme ${(rel(r.strong) - rel(r.off)).toFixed(1)} dB deutlicher`);
    assert.ok(rel(r.strong) > rel(r.light));
    assert.ok(r.strong.peak < 1, 'nicht übersteuert');
    // 5.1: Center landet in der Mitte und wird angehoben
    assert.ok(rel(r.strong6) - rel(r.off6) > 6, `5.1: Stimme ${(rel(r.strong6) - rel(r.off6)).toFixed(1)} dB deutlicher`);
  } finally {
    await browser.close();
  }
});

test('Bildverzögerung: Renderer zeigt das Bild von vor X ms, Pause zeigt die aktuelle Stelle', { timeout: 120000 }, async (t) => {
  if (!chromium) return t.skip('playwright nicht installiert');
  const scripts = ['src/generated/flux-shaders.js', 'src/generated/flux-upscalers.js', 'src/renderer/player/mpvhook.js', 'src/renderer/player/flux-renderer.js']
    .map((f) => fs.readFileSync(path.join(root, f), 'utf8'));
  const browser = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] });
  try {
    const page = await browser.newPage();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    await page.setContent('<!doctype html><html><body><canvas id="c" width="320" height="180"></canvas></body></html>');
    for (const s of scripts) await page.addScriptTag({ content: s });
    const r = await page.evaluate(() => {
      const canvas = document.getElementById('c');
      const R = new FluxRenderer(canvas, { shaders: FLUX_SHADERS, upscalers: FLUX_UPSCALERS, onError: (m) => { window.__err = m; } });
      R.mode = 'OFF'; R.upscaler = 'OFF';
      const src = document.createElement('canvas'); src.width = 160; src.height = 90;
      const g = src.getContext('2d');
      R.setVideoSize(160, 90);
      const out = {};
      const step = (k) => { g.fillStyle = `rgb(${k * 10},0,0)`; g.fillRect(0, 0, 160, 90); return k / 25; };
      // ohne Verzögerung: das neueste Bild
      R.render(0, true, 1);
      for (let k = 0; k < 10; k++) { const ts = step(k); R.ingest(src, ts); R.render(ts, true, 1); }
      out.none = R.displayed.ts;
      // 200 ms Bildverzögerung
      R.videoDelay = 0.2;
      for (let k = 10; k < 40; k++) { const ts = step(k); R.ingest(src, ts); R.render(ts, true, 1); }
      out.delayed = R.displayed.ts; out.pos = 39 / 25; out.queued = R.delayedFrames;
      // Spulen: Puffer wird verworfen
      const ts = step(5); R.ingest(src, ts); out.afterSeekQueued = R.delayedFrames;
      R.render(ts, true, 1);
      // Pause: alles Gepufferte sofort -> aktuelle Stelle
      for (let k = 6; k < 12; k++) { const t2 = step(k); R.ingest(src, t2); R.render(t2, true, 1); }
      R.render(11 / 25, false, 1);
      out.paused = R.displayed.ts; out.pausedQueued = R.delayedFrames;
      // Verzögerung aus: nächstes Bild direkt
      R.videoDelay = 0;
      R.render(11 / 25, true, 1);
      const t3 = step(12); R.ingest(src, t3); R.render(t3, true, 1);
      out.off = R.displayed.ts;
      out.err = window.__err || null;
      return out;
    });
    console.log('Bildverzögerung', r);
    assert.equal(r.err, null);
    assert.ok(Math.abs(r.none - 9 / 25) < 1e-6, 'ohne Verzögerung neuestes Bild');
    assert.ok(r.delayed <= r.pos - 0.2 + 1e-6 && r.delayed > r.pos - 0.2 - 0.05, `verzögert: ${r.delayed} bei Position ${r.pos}`);
    assert.ok(r.queued >= 4 && r.queued <= 6, `etwa 5 Bilder gepuffert (${r.queued})`);
    assert.equal(r.afterSeekQueued, 1, 'nach dem Spulen nur das neue Bild im Puffer');
    assert.ok(Math.abs(r.paused - 11 / 25) < 1e-6, 'Pause: aktuelles Bild');
    assert.equal(r.pausedQueued, 0);
    assert.ok(Math.abs(r.off - 12 / 25) < 1e-6, 'ohne Verzögerung wieder direkt');
    assert.deepEqual(errors, []);
  } finally {
    await browser.close();
  }
});
