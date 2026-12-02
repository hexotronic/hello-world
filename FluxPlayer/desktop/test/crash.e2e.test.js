'use strict';
// Abstürze überstehen: Grafikprozess (chrome://gpucrash) und Oberfläche (Renderer) stürzen während der Wiedergabe ab.
// Erwartet: das Video läuft weiter bzw. wird an derselben Stelle fortgesetzt, die Frame-Generierung kommt zurück,
// nach zwei Grafikabstürzen pausiert RTX Video, und „FluxPlayer neu starten“ setzt den Stand fort.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/crash.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');

let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }
const ELECTRON = process.env.FLUX_ELECTRON;
const VIDEO = path.join(__dirname, 'fixtures', 'pan.webm');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function launch(userData, env = {}) {
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: userData, ...env }
  });
  const page = await app.firstWindow();
  await page.waitForFunction(() => typeof setS === 'function' && gpu !== null);
  return { app, page };
}
/** Im Fenster auswerten – über den Hauptprozess, denn nach einem Renderer-Absturz hält Playwright die alte Seite fest */
const js = (app, code) => Promise.race([
  app.evaluate(({ BrowserWindow }, c) => BrowserWindow.getAllWindows()[0].webContents.executeJavaScript(c), code),
  sleep(4000).then(() => { throw new Error('keine Antwort vom Fenster'); })
]);
const log = (...a) => { if (process.env.FLUX_DEBUG) console.log('[crash]', ...a); };
async function until(app, code, ms, what) {
  const end = Date.now() + ms;
  let last;
  while (Date.now() < end) {
    try { last = await js(app, code); if (last) { log(what, JSON.stringify(last)); return last; } } catch (e) { last = e.message; }
    await sleep(250);
  }
  assert.fail(what + ' (zuletzt: ' + JSON.stringify(last) + ')');
}
const crashGpu = (app) => app.evaluate(({ BrowserWindow }) => {
  const w = new BrowserWindow({ show: false });
  w.loadURL('chrome://gpucrash').catch(() => {});
  setTimeout(() => { if (!w.isDestroyed()) w.destroy(); }, 1500);
});
const open = (app, f) => app.evaluate(({ BrowserWindow }, file) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [file]), f);
const STATE = `({ t: V.currentTime, paused: V.paused, src: current && current.src, seq: R ? R.seq : -1, lost: glLost, hidden: C.hidden,
  err: !document.querySelector('#error').hidden && document.querySelector('#error .err-text').textContent, fb: document.querySelector('#feedback').textContent })`;

async function advancing(app, what) {
  const a = await js(app, STATE);
  await sleep(700);
  const b = await js(app, STATE);
  assert.ok(Math.abs(b.t - a.t) > 0.15 && !b.paused, what + ': ' + JSON.stringify([a, b]));
  return b;
}

test('Absturz des Grafikprozesses und der Oberfläche', { timeout: 240000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-crash-'));
  try {
    // ---- Grafikprozess stürzt zweimal ab: WebGL-Kontext kommt zurück, Video läuft durch
    {
      const { app, page } = await launch(path.join(dir, 'ud-gpu'));
      const errors = [];
      page.on('pageerror', (e) => errors.push(String(e)));
      try {
        await page.evaluate(() => setS({ frameGenMode: 'MOTION', loopMode: 'one' }));
        await open(app, VIDEO);
        await until(app, 'V.currentTime > 0.5 && R && R.seq > 3', 30000, 'Wiedergabe startet');
        await js(app, "window.__lost = 0; C.addEventListener('webglcontextlost', () => window.__lost++); true");
        for (let k = 1; k <= 2; k++) {
          await crashGpu(app);
          await until(app, `window.__lost >= ${k}`, 10000, `Absturz ${k}: Kontextverlust`);
          const st = await until(app, `!glLost && R && R.seq > 3 && !C.hidden && ${STATE}`, 15000, `Absturz ${k}: Frame-Generierung wieder aktiv`);
          assert.ok(!st.err, 'keine Fehlermeldung: ' + st.err);
          await advancing(app, `Absturz ${k}: Video läuft weiter`);
        }
        assert.deepEqual(errors, []);
      } finally { await app.close(); }
    }

    // ---- RTX Video (simulierte NVIDIA-Karte): nach zwei Grafikabstürzen pausiert, per Knopf wieder an
    {
      const { app, page } = await launch(path.join(dir, 'ud-rtx'), { FLUX_FAKE_GPU: 'NVIDIA GeForce RTX 2070 SUPER' });
      try {
        await page.evaluate(() => setS({ rtxVideo: true, frameGenMode: 'MOTION', loopMode: 'one' }));
        await open(app, VIDEO);
        await until(app, 'V.currentTime > 0.5 && rtxOn', 30000, 'Wiedergabe mit RTX Video');
        await crashGpu(app);
        await sleep(4000);
        assert.strictEqual(await js(app, 'rtxOn'), true, 'nach einem Absturz bleibt RTX Video an');
        await crashGpu(app);
        await until(app, '!rtxOn && rtxSuspended && S.rtxVideo', 10000, 'nach dem zweiten Absturz ist RTX Video pausiert (Einstellung bleibt)');
        await advancing(app, 'Video läuft ohne RTX weiter');
        await page.evaluate(() => openPanel('upscaler'));
        await until(app, "document.querySelector('#panel-body [data-act=\"rtx-resume\"]') !== null", 5000, 'Knopf „Wieder einschalten“');
        await js(app, "document.querySelector('#panel-body [data-act=\"rtx-resume\"]').click()");
        await until(app, 'rtxOn && !rtxSuspended', 5000, 'RTX Video wieder an');
      } finally { await app.close(); }
    }

    // ---- Oberfläche stürzt ab: Fenster lädt neu, dasselbe Video an derselben Stelle (auch pausiert)
    const ud = path.join(dir, 'ud-renderer');
    let saved;
    {
      const { app, page } = await launch(ud);
      try {
        await page.evaluate(() => setS({ frameGenMode: 'MOTION', loopMode: 'one' }));
        await open(app, VIDEO);
        await until(app, 'V.currentTime > 0.5', 30000, 'Wiedergabe startet');
        // pausiert bei 1,7 s
        await js(app, 'V.pause(); V.currentTime = 1.7; new Promise((r) => V.addEventListener("seeked", () => r(true), { once: true }))');
        const before = await js(app, STATE);
        await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].webContents.forcefullyCrashRenderer());
        const after = await until(app, `typeof current !== 'undefined' && current && V.readyState >= 2 && ${STATE}`, 20000, 'Fenster neu geladen, Video wieder da');
        assert.strictEqual(after.src, before.src, 'dasselbe Video');
        assert.ok(after.paused, 'bleibt pausiert');
        assert.ok(Math.abs(after.t - 1.7) < 0.1, 'an derselben Stelle: ' + after.t);
        assert.match(after.fb, /abgestürzt/);
        // läuft weiter, Frame-Generierung arbeitet
        await js(app, 'V.play(); true');
        await until(app, 'R && R.seq > 3', 10000, 'Frame-Generierung nach dem Neuladen');
        await advancing(app, 'Wiedergabe nach dem Neuladen');
        // Stand für „FluxPlayer neu starten“
        await js(app, 'V.pause(); V.currentTime = 2.2; new Promise((r) => V.addEventListener("seeked", () => r(true), { once: true }))');
        saved = await js(app, 'sessionData()');
        assert.ok(saved && saved.items.length === 1 && Math.abs(saved.time - 2.2) < 0.05, JSON.stringify(saved));
      } finally { await app.close(); }
    }

    // ---- „FluxPlayer neu starten“: gesicherter Stand wird beim Start fortgesetzt (Datei danach weg)
    {
      fs.writeFileSync(path.join(ud, 'restore.json'), JSON.stringify({ ...saved, reason: 'relaunch', at: Date.now() }));
      const { app } = await launch(ud);
      try {
        const st = await until(app, `current && V.readyState >= 2 && ${STATE}`, 20000, 'Stand nach dem Neustart');
        assert.strictEqual(st.src, saved.items[0].src);
        assert.ok(st.paused && Math.abs(st.t - 2.2) < 0.1, JSON.stringify(st));
        assert.match(st.fb, /Neu gestartet/);
        assert.ok(!fs.existsSync(path.join(ud, 'restore.json')), 'Datei wird nur einmal verwendet');
      } finally { await app.close(); }
    }
  } finally { fs.rmSync(dir, { recursive: true, force: true }); }
});
