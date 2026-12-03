'use strict';
// Ende-zu-Ende: Netzwerk-Panel mit NordVPN Meshnet (Meshnet-Adresse über FLUX_FAKE_MESH vorgetäuscht),
// Gerät per Adresse im URL-Format hinzufügen, koppeln und dessen Videos abrufen.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/meshnet.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { FluxServer } = require('../src/main/lan/server');
const { PairingStore } = require('../src/main/lan/pairing');
const { FolderLibrary } = require('../src/main/lan/library');

const ELECTRON = process.env.FLUX_ELECTRON;
let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }

test('Meshnet: Hinweis mit eigener Adresse, Gerät per Adresse koppeln', { timeout: 120000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-mesh-'));
  const media = path.join(work, 'media');
  fs.mkdirSync(media);
  fs.writeFileSync(path.join(media, 'Urlaub.mp4'), Buffer.alloc(4096));
  // „Handy“ als Gegenstelle (gleiches Protokoll wie die Android-App)
  const store = new PairingStore(null);
  const phone = new FluxServer({ store, port: 0, host: '127.0.0.1', library: new FolderLibrary(() => [media]), info: () => ({ name: 'Pixel unterwegs', platform: 'android', version: '3.1.1' }) });
  await phone.start();
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: path.join(work, 'user'), FLUX_FAKE_MESH: '100.70.1.2' }
  });
  try {
    const page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    const ev = (fn, arg) => page.evaluate(fn, arg);
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof setS === 'function' && typeof openPanel === 'function');
    await page.setViewportSize({ width: 1280, height: 860 }).catch(() => {});
    await ev(() => setS({ lanEnabled: true }));
    await page.waitForFunction(() => flux.lan.me().then((m) => m.running), null, { timeout: 20000 }).catch(() => {});
    await ev(() => openPanel('network'));
    await page.waitForFunction(() => /Meshnet-Adresse dieses PCs/.test(document.body.innerText), null, { timeout: 15000 });
    const text = await ev(() => document.body.innerText);
    assert.match(text, /NordVPN Meshnet/);
    assert.match(text, /100\.70\.1\.2/);
    assert.match(text, /Fernzugriff/);
    assert.doesNotMatch(text, /VPN erkannt/); // keine rote VPN-Warnung, wenn Meshnet genutzt wird

    // Adresse als Link eingeben (z. B. aus der Zwischenablage), dann koppeln
    await page.fill('#lan-ip', `http://127.0.0.1:${phone.port}/`);
    await page.click('[data-act="lan-add"]');
    await page.waitForFunction(() => devices.some((d) => d.name === 'Pixel unterwegs'), null, { timeout: 15000 });
    const id = await ev(() => devices.find((d) => d.name === 'Pixel unterwegs').id);
    const r = await ev(([i, c]) => flux.lan.pair(i, c), [id, store.code]);
    assert.ok(r);
    const items = await ev((i) => flux.lan.library(i), id);
    assert.deepEqual(items.map((x) => x.title), ['Urlaub']);
    await ev(() => renderPanel());
    if (process.env.FLUX_SHOTS) {
      fs.mkdirSync(process.env.FLUX_SHOTS, { recursive: true });
      await page.screenshot({ path: path.join(process.env.FLUX_SHOTS, 'windows-meshnet.png') });
    }
    assert.deepEqual(errors, []);
  } finally {
    await app.close().catch(() => {});
    phone.stop();
  }
});
