'use strict';
// Ende-zu-Ende-Test der App (Electron). Läuft mit FLUX_ELECTRON=<Pfad zur electron-Datei> unter einem Bildschirm
// (Linux: xvfb-run). Prüft: Start, Video öffnen, Frame-Generierung, Panels, FluxLink (Koppeln, Senden, Fernsteuerung).
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { client } = require('../src/main/lan/client');

const ELECTRON = process.env.FLUX_ELECTRON;
let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }

test('FluxPlayer-App Ende-zu-Ende', { timeout: 240000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const userData = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-e2e-'));
  const media = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-media-'));
  fs.copyFileSync(path.join(__dirname, 'fixtures/pan.webm'), path.join(media, 'Kamerafahrt.webm'));
  // „Handy“: echter FluxLink-Server (mit Range-Anfragen), der ein Video zum Senden freigibt
  const { FluxServer } = require('../src/main/lan/server');
  const { PairingStore } = require('../src/main/lan/pairing');
  const phone = new FluxServer({ store: new PairingStore(null), library: null, port: 0, host: '127.0.0.1', info: () => ({ name: 'Test-Handy', platform: 'android', version: '1.7.0' }) });
  await phone.start();
  const phoneUrl = phone.shareUrl(phone.shareFile(path.join(__dirname, 'fixtures/pan.webm')), '127.0.0.1');
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: userData }
  });
  try {
    const page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    await page.waitForSelector('#start:not([hidden])');
    // Skripte geladen? (#start steht schon im HTML, bevor app.js läuft)
    await page.waitForFunction(() => typeof setS === 'function' && typeof applyTheme === 'function');
    assert.equal(await page.title(), 'FluxPlayer');
    await page.setViewportSize({ width: 1280, height: 720 }).catch(() => {});

    // In der CPU-Grafikemulation (SwiftShader) ist 4×-Upscaling zu langsam – Frame-Generierung hier ohne Upscaler prüfen
    await page.evaluate(() => setS({ upscalerEnabled: false, frameGenMode: 'MOTION' }));
    // Video öffnen (wie „Öffnen mit“ / Ziehen ins Fenster)
    await app.evaluate(({ BrowserWindow }, file) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [file]), path.join(media, 'Kamerafahrt.webm'));
    await page.waitForFunction(() => !document.querySelector('#video').paused && document.querySelector('#video').currentTime > 0.8, null, { timeout: 30000 });
    await page.evaluate(() => { document.querySelector('#video').loop = true; }); // 3-s-Testvideo
    await page.waitForFunction(() => R.stats.generatedPct > 0, null, { timeout: 15000 }).catch(() => {});
    const st = await page.evaluate(() => ({ stats: R.stats, title: document.querySelector('#title').textContent, src: document.querySelector('#video').src, info: R.upscaleInfo }));
    console.log('Wiedergabe', st);
    assert.equal(st.title, 'Kamerafahrt');
    assert.match(st.src, /^http:\/\/127\.0\.0\.1:\d+\/cast\//);
    assert.ok(st.stats.generatedPct > 0, 'Zwischenbilder werden erzeugt');
    await page.mouse.move(600, 400);
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-e2e-player.png') });

    await page.evaluate(() => setS({ upscalerEnabled: true }));
    // Panels öffnen (keine Fehler)
    for (const p of ['menu', 'framegen', 'upscaler', 'catalog', 'picture', 'speed', 'cast', 'network', 'subs', 'audio', 'playlist', 'chapters', 'sleep', 'info', 'keys', 'goto']) {
      await page.evaluate((name) => openPanel(name), p);
      await page.waitForTimeout(150);
      assert.ok((await page.textContent('#panel-body')).length > 20, 'Panel ' + p);
    }
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-e2e-network.png') });
    // Zoom per Strg+Mausrad (Mausrad allein = Lautstärke)
    await page.evaluate(() => closePanel());
    await page.mouse.move(640, 360);
    await page.keyboard.down('Control');
    for (let i = 0; i < 8; i++) await page.mouse.wheel(0, -120);
    await page.keyboard.up('Control');
    await page.waitForTimeout(400);
    const zoomed = await page.evaluate(() => ({ zoom: Math.round(zoom.s * 100), info: R.upscaleInfo }));
    console.log('Zoom', zoomed);
    assert.ok(zoomed.zoom > 200);
    await page.keyboard.press('z');

    // FluxLink: Handy koppelt sich, sieht die freigegebene Bibliothek, sendet ein Video, steuert fern
    await page.evaluate((dir) => flux.settings.set({ sharedFolders: [dir] }), media);
    const me = await page.evaluate(() => flux.lan.me());
    assert.match(me.code, /^\d{6}$/);
    const pc = { host: '127.0.0.1', port: me.port };
    const pair = await client.pair(pc, me.code, { id: 'e2e-phone', name: 'Test-Handy', platform: 'android' });
    const peer = { ...pc, token: pair.token };
    const lib = await client.library(peer);
    assert.deepEqual(lib.map((i) => i.title), ['Kamerafahrt']);
    await client.cast(peer, { url: phoneUrl, title: 'Vom Handy', position: 1000 });
    await page.waitForFunction(() => document.querySelector('#title').textContent === 'Vom Handy' && document.querySelector('#video').currentTime > 0.5, null, { timeout: 20000 });
    await client.control(peer, { action: 'pause' });
    await page.waitForFunction(() => document.querySelector('#video').paused, null, { timeout: 5000 });
    const status = await client.status(peer);
    assert.equal(status.state, 'paused');
    assert.equal(status.title, 'Vom Handy');
    await client.control(peer, { action: 'seek', position: 2000 });
    await page.waitForFunction(() => Math.abs(document.querySelector('#video').currentTime - 2) < 0.3, null, { timeout: 5000 });
    const clients = await page.evaluate(() => flux.lan.me().then((m) => m.clients.map((c) => c.name)));
    assert.deepEqual(clients, ['Test-Handy']);
    assert.deepEqual(errors, []);
  } finally {
    await app.close();
    phone.stop();
  }
});
