'use strict';
// Ende-zu-Ende: zwei FluxPlayer-Instanzen – A spielt ein Video und spiegelt das fertige Bild live an B.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/mirror.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');

const ELECTRON = process.env.FLUX_ELECTRON;
let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }

async function launch(name) {
  const userData = fs.mkdtempSync(path.join(os.tmpdir(), `flux-${name}-`));
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: userData }
  });
  const page = await app.firstWindow();
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));
  await page.waitForSelector('#start:not([hidden])');
  await page.waitForFunction(() => typeof setS === 'function');
  return { app, page, errors };
}

test('Live-Spiegelung PC → PC (mit Ton)', { timeout: 300000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const A = await launch('sender');
  const B = await launch('empfaenger');
  try {
    // A mit B koppeln (wie „Per IP hinzufügen“ + Code)
    const bMe = await B.page.evaluate(() => flux.lan.me());
    const bId = await A.page.evaluate(async ({ port, code }) => {
      const d = await flux.lan.addManual('127.0.0.1:' + port);
      await flux.lan.pair(d.id, code);
      return d.id;
    }, { port: bMe.port, code: bMe.code });
    // A spielt ein Video (Upscaler aus: CPU-Grafik im Container)
    await A.page.evaluate(() => setS({ upscalerEnabled: false }));
    await A.app.evaluate(({ BrowserWindow }, file) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [file]), path.join(__dirname, 'fixtures/pan.webm'));
    await A.page.waitForFunction(() => !document.querySelector('#video').paused && document.querySelector('#video').currentTime > 0.3, null, { timeout: 30000 });
    await A.page.evaluate(() => { document.querySelector('#video').loop = true; });
    // Spiegeln starten
    const started = await A.page.evaluate(async (id) => { await startMirror(id); return mirrorState().sending; }, bId);
    console.log('Sender', started);
    assert.ok(started.codec.startsWith('avc') || started.codec === 'vp8');
    // B zeigt das Live-Bild
    await B.page.waitForSelector('#mirror:not([hidden])', { timeout: 15000 });
    if (process.env.FLUX_DEBUG) {
      A.page.on('console', (m) => console.log('[A]', m.text()));
      B.page.on('console', (m) => console.log('[B]', m.text()));
      for (let i = 0; i < 8; i++) {
        await B.page.waitForTimeout(1500);
        console.log('A', JSON.stringify(await A.page.evaluate(() => ({ s: mirrorState().sending, playing: !document.querySelector('#video').paused, t: document.querySelector('#video').currentTime }))),
          'B', JSON.stringify(await B.page.evaluate(() => ({ r: mirrorState().receiving, st: document.querySelector('#mirror-state').textContent }))));
      }
    }
    await B.page.waitForFunction(() => mirrorState().receiving && mirrorState().receiving.decoded >= 10, null, { timeout: 60000 });
    await B.page.waitForTimeout(800);
    const got = await B.page.evaluate(() => ({ ...mirrorState().receiving, title: document.querySelector('#mirror-title').textContent }));
    const sent = await A.page.evaluate(() => mirrorState().sending);
    console.log('Empfänger', got, 'Sender', sent);
    assert.ok(got.decoded >= 10, 'Bilder dekodiert');
    assert.ok(got.audio > 0, 'Ton kommt an');
    assert.match(got.title, /^Live von /);
    assert.equal(sent.clients, 1);
    // Bildinhalt: nicht schwarz
    const lum = await B.page.evaluate(() => {
      const c = document.querySelector('#mirror-canvas');
      const d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data;
      let s = 0;
      for (let i = 0; i < d.length; i += 4 * 97) s += d[i] + d[i + 1] + d[i + 2];
      return s / (d.length / (4 * 97)) / 3;
    });
    assert.ok(lum > 30, 'Live-Bild hat Inhalt (Helligkeit ' + lum.toFixed(0) + ')');
    await B.page.screenshot({ path: path.join(os.tmpdir(), 'flux-mirror-receiver.png') });

    // Info-Fenster beim Empfänger (Knopf „Info“)
    await B.page.click('.mirror-bar [data-act="mirror-info"]');
    await B.page.waitForFunction(() => /Angezeigt/.test(document.querySelector('#mirror-info').textContent), null, { timeout: 5000 });
    const infoText = await B.page.textContent('#mirror-info');
    assert.match(infoText, /Empfangen\s*[\d.]+ fps/);
    assert.match(infoText, /Puffer/);
    await B.page.screenshot({ path: path.join(os.tmpdir(), 'flux-mirror-info.png') });
    // Info beim Sender
    await A.page.evaluate(() => { openPanel('cast'); panelState.sendInfo = true; renderPanel(); });
    await A.page.waitForFunction(() => document.querySelector('#mirror-send-info') && /Bitrate tatsächlich/.test(document.querySelector('#mirror-send-info').textContent), null, { timeout: 5000 });
    // Einstellungen: Sender auf 30 fps / 720p (live), Empfänger auf festen Puffer 200 ms
    await A.page.evaluate(() => { openPanel('stream'); });
    await A.page.click('#panel-body [data-act="stream-set"][data-key="fps"][data-value="30"]');
    await A.page.click('#panel-body [data-act="stream-set"][data-key="resolution"][data-value="720"]');
    await A.page.waitForFunction(() => mirrorState().sending.fps === 30 && mirrorState().sending.size[1] <= 720, null, { timeout: 5000 });
    assert.equal(await A.page.evaluate(() => streamS().preset), 'custom');
    await A.page.screenshot({ path: path.join(os.tmpdir(), 'flux-stream-settings.png') });
    await B.page.evaluate(() => { openPanel('stream'); });
    await B.page.click(`#panel-body [data-act="stream-set"][data-key="bufferMode"][data-value='"fixed"']`);
    await B.page.waitForFunction(() => mirrorState().receiving.bufferMs === 70, null, { timeout: 5000 }); // Startwert wird fest
    await B.page.evaluate(() => { const el = document.querySelector('[data-stream-num="bufferMs"]'); el.value = 200; el.dispatchEvent(new Event('input', { bubbles: true })); el.dispatchEvent(new Event('change', { bubbles: true })); });
    await B.page.waitForFunction(() => mirrorState().receiving.bufferMs === 200, null, { timeout: 5000 });
    // nach der Umstellung kommen weiter Bilder (neuer Encoder, neue Konfiguration beim Empfänger)
    const before = await B.page.evaluate(() => mirrorState().receiving.decoded);
    await B.page.waitForFunction((n) => mirrorState().receiving.decoded >= n + 5, before, { timeout: 30000 });
    // Profil-Knopf setzt alles zurück
    await A.page.click('#panel-body [data-act="stream-preset"][data-value="balanced"]');
    assert.equal(await A.page.evaluate(() => streamS().preset), 'balanced');
    // Beenden: B schließt die Ansicht
    await A.page.evaluate(() => stopMirror());
    await B.page.waitForSelector('#mirror', { state: 'hidden', timeout: 10000 });
    assert.deepEqual(A.errors, []);
    assert.deepEqual(B.errors, []);
  } finally {
    await A.app.close();
    await B.app.close();
  }
});
