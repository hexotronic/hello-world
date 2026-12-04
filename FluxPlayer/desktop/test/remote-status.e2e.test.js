'use strict';
// Ende-zu-Ende: PC steuert ein Handy. Das Handy (hier ein Node-FluxServer) meldet im Stream, ob die Steuerung
// wirklich ausgeführt wird (Bedienungshilfe an?). Der PC zeigt dann einen Hinweis, schickt Eingaben trotzdem und
// meldet „Steuerung aktiv“, sobald das Handy bereit ist.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/remote-status.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { FluxServer } = require('../src/main/lan/server');
const { PairingStore } = require('../src/main/lan/pairing');

const ELECTRON = process.env.FLUX_ELECTRON;
let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }

test('Fernsteuerung Handy: Hinweis „Steuerung wartet“, Eingaben kommen an, danach aktiv', { timeout: 120000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-rstat-'));
  const phone = new FluxServer({ store: new PairingStore(null), library: null, port: 0, host: '127.0.0.1', info: () => ({ name: 'Pixel', platform: 'android', version: '3.1.2' }) });
  await phone.start();
  const { key, hub } = phone.createMirror();
  const events = [];
  hub.onInput = (ev) => events.push(ev);
  const note = 'Steuerung am Handy noch aus: dort die Bedienungshilfe „FluxPlayer Fernsteuerung“ einschalten.';
  const cfg = (ready) => ({ video: { codec: 'avc', width: 1080, height: 2400, fps: 30 }, audio: null, title: 'Bildschirm von Pixel', remote: { control: true, ready, note: ready ? '' : note } });
  hub.setConfig(cfg(false));
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: path.join(work, 'user') }
  });
  try {
    const page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    const ev = (fn, arg) => page.evaluate(fn, arg);
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof openMirrorView === 'function');
    await page.setViewportSize({ width: 1280, height: 760 }).catch(() => {});
    const base = `http://127.0.0.1:${phone.port}`;
    await ev((i) => { openMirrorView(i); }, { url: `${base}/mirror/${key}`, input: `${base}/remote/${key}/input`, title: 'Bildschirm von Pixel', from: 'Pixel', platform: 'android', kind: 'screen', ready: false });
    await page.waitForFunction(() => !document.querySelector('#mirror-note').hidden && /Bedienungshilfe/.test(document.querySelector('#mirror-note').textContent), null, { timeout: 15000 });
    assert.match(await ev(() => document.querySelector('#mirror-state').textContent), /Steuerung wartet/);
    assert.match(await ev(() => document.querySelector('#mirror-nav').textContent), /◀/); // Android-Tasten
    if (process.env.FLUX_SHOTS) await page.screenshot({ path: path.join(process.env.FLUX_SHOTS, 'windows-remote-wartet.png') });
    // Eingaben gehen trotzdem raus (das Handy führt sie aus, sobald die Bedienungshilfe an ist)
    const box = await page.locator('#mirror-canvas').boundingBox();
    await page.mouse.click(box.x + box.width / 2, box.y + box.height / 2);
    await page.click('#mirror-nav [data-a="home"]');
    for (let i = 0; i < 100 && !events.some((e) => e.t === 'nav'); i++) await new Promise((r) => setTimeout(r, 50));
    assert.ok(events.some((e) => e.t === 'down'), JSON.stringify(events));
    assert.ok(events.some((e) => e.t === 'up'));
    assert.deepEqual(events.filter((e) => e.t === 'nav'), [{ t: 'nav', a: 'home' }]);
    // Handy meldet: Bedienungshilfe jetzt verbunden
    hub.setConfig(cfg(true));
    await page.waitForFunction(() => /Steuerung aktiv/.test(document.querySelector('#mirror-note').textContent) && !document.querySelector('#mirror-note').hidden, null, { timeout: 10000 });
    assert.doesNotMatch(await ev(() => document.querySelector('#mirror-state').textContent), /wartet/);
    await page.waitForFunction(() => document.querySelector('#mirror-note').hidden, null, { timeout: 6000 }); // verschwindet von selbst
    await ev(() => closeMirrorView());
    assert.equal(await ev(() => document.querySelector('#mirror-note').hidden), true);
    assert.deepEqual(errors, []);
  } finally {
    await app.close().catch(() => {});
    phone.stop();
  }
});
