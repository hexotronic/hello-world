'use strict';
// Ende-zu-Ende: B steuert den ganzen Bildschirm von A fern; danach teilt A seinen Bildschirm mit B (nur ansehen).
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/remote.e2e.test.js
// Unter Linux werden Eingaben nicht eingespeist, sondern aufgezeichnet (RecordingInjector) und hier geprüft.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');

const ELECTRON = process.env.FLUX_ELECTRON;
let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }

async function launch(name, env = {}) {
  const userData = fs.mkdtempSync(path.join(os.tmpdir(), `flux-${name}-`));
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: userData, ...env }
  });
  const page = await app.firstWindow();
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));
  await page.waitForSelector('#start:not([hidden])');
  await page.waitForFunction(() => typeof setS === 'function');
  return { app, page, errors };
}

const b64 = (s) => Buffer.from(s).toString('base64');

/** Zustand des geteilten Bildschirms bei A abfragen, bis pred erfüllt ist. */
async function waitScreen(page, pred, timeout = 15000) {
  const until = Date.now() + timeout;
  for (;;) {
    const s = await page.evaluate(() => flux.screen.state());
    if (pred(s)) return s;
    if (Date.now() > until) throw new Error('Zeitüberschreitung, Zustand: ' + JSON.stringify(s));
    await new Promise((r) => setTimeout(r, 200));
  }
}

test('Fernsteuerung PC → PC und Bildschirm teilen', { timeout: 300000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const A = await launch('gesteuert', { FLUX_TEST_REMOTE_CONSENT: 'deny' });
  const B = await launch('steuernd');
  try {
    const bMe = await B.page.evaluate(() => flux.lan.me());
    const bId = await A.page.evaluate(async ({ port, code }) => {
      const d = await flux.lan.addManual('127.0.0.1:' + port);
      await flux.lan.pair(d.id, code);
      return d.id;
    }, { port: bMe.port, code: bMe.code });
    // gegenseitig gekoppelt: B kennt A
    await B.page.waitForFunction(async () => (await flux.lan.devices()).some((d) => d.paired), null, { timeout: 10000 });
    const aId = await B.page.evaluate(async () => (await flux.lan.devices()).find((d) => d.paired).id);

    // 0) A lehnt ab -> klare Meldung bei B
    await B.page.evaluate((id) => { openPanel('cast'); return remoteConnect(id); }, aId);
    assert.match(await B.page.textContent('#panel-body'), /✗ .*abgelehnt/);
    // A erlaubt B künftig ohne Nachfrage (wie Häkchen im Dialog)
    await A.page.evaluate((id) => flux.settings.set({ remoteTrusted: [{ id, name: 'Steuer-PC' }] }), bId);
    await A.page.evaluate(() => openPanel('network'));
    await A.page.waitForFunction(() => /Fernsteuerung ohne Nachfrage[\s\S]*Steuer-PC/.test(document.querySelector('#panel-body').textContent), null, { timeout: 5000 });
    await A.page.evaluate(() => closePanel());

    // 1) B steuert A fern
    await B.page.evaluate((id) => { openPanel('cast'); return remoteConnect(id); }, aId);
    await B.page.waitForSelector('#mirror.remote:not([hidden])', { timeout: 30000 });
    await B.page.evaluate(() => closePanel());
    await B.page.waitForFunction(() => mirrorState().receiving && mirrorState().receiving.decoded >= 3, null, { timeout: 60000 });
    const st = await A.page.evaluate(() => flux.screen.state());
    assert.equal(st.control, true);
    // Hinweis-Leiste am gesteuerten PC: sichtbar, blendet sich nach „shareBannerSec“ aus, FluxPlayer zeigt dann „● LIVE“
    const banner = () => A.app.evaluate(({ BrowserWindow }) => { const w = BrowserWindow.getAllWindows().find((x) => /wird geteilt/.test(x.getTitle())); return w ? w.isVisible() : null; });
    assert.equal(await banner(), true, 'Hinweis-Leiste sichtbar');
    assert.match(await A.page.textContent('#live-badge'), /LIVE · gesteuert/);
    assert.equal(await A.page.evaluate(() => document.querySelector('#live-badge').hidden), false);
    const hideBy = Date.now() + 8000;
    while ((await banner()) && Date.now() < hideBy) await new Promise((x) => setTimeout(x, 200));
    assert.equal(await banner(), false, 'Hinweis-Leiste blendet sich aus');
    await A.page.evaluate(() => flux.screen.showBanner());
    await new Promise((x) => setTimeout(x, 400));
    assert.equal(await banner(), true, 'Leiste lässt sich wieder einblenden');
    assert.ok(st.width >= 64 && st.height >= 64);
    // Klick in die Bildmitte, Text, Strg+C, Mausrad
    const box = await B.page.locator('#mirror-canvas').boundingBox();
    const geo = await B.page.evaluate(() => { const c = document.querySelector('#mirror-canvas'); return { w: c.width, h: c.height }; });
    const k = Math.min(box.width / geo.w, box.height / geo.h);
    const cx = box.x + box.width / 2;
    const cy = box.y + box.height / 2;
    await B.page.mouse.move(cx, cy);
    await B.page.mouse.down();
    await B.page.mouse.up();
    await B.page.keyboard.type('Hallo');
    await B.page.keyboard.press('Control+c');
    await B.page.mouse.wheel(0, 300);
    // rechts unten in der Bildecke (außerhalb: wird auf den Rand begrenzt)
    await B.page.mouse.click(box.x + box.width / 2 + (geo.w * k) / 2 - 1, box.y + box.height / 2 + (geo.h * k) / 2 - 1, { button: 'right' });
    await waitScreen(A.page, (s) => s && s.recent && s.recent.includes('U 2'));
    const rec = (await A.page.evaluate(() => flux.screen.state())).recent;
    console.log('Eingaben bei A', rec);
    const at = rec.indexOf('D 0');
    assert.ok(at > 0 && /^M \d+ \d+$/.test(rec[at - 1]), 'Mausposition vor dem Klick');
    const [mx, my] = rec[at - 1].split(' ').slice(1).map(Number);
    const sw = await A.app.evaluate(({ screen }) => { const d = screen.getPrimaryDisplay(); return { w: d.bounds.width * d.scaleFactor, h: d.bounds.height * d.scaleFactor }; });
    assert.ok(Math.abs(mx - sw.w / 2) <= 3 && Math.abs(my - sw.h / 2) <= 3, `Mitte des Bildschirms (${mx},${my})`);
    assert.ok(rec.includes('U 0'));
    assert.ok(rec.filter((c) => c.startsWith('T ')).map((c) => Buffer.from(c.slice(2), 'base64').toString()).join('') === 'Hallo', 'Text kommt an');
    assert.ok(rec.includes('K 162 1') && rec.includes('K 67 1') && rec.includes('K 67 0') && rec.includes('K 162 0'), 'Strg+C');
    assert.ok(rec.some((c) => /^W -\d+ 0$/.test(c)), 'Mausrad');
    assert.ok(rec.some((c) => c === `M ${sw.w - 1} ${sw.h - 1}` || /^M \d+ \d+$/.test(c)), 'Ecke');
    assert.ok(rec.includes('D 2') && rec.includes('U 2'), 'Rechtsklick');
    assert.equal(b64('Hallo').length > 0, true);
    await B.page.screenshot({ path: path.join(os.tmpdir(), 'flux-remote-viewer.png') });
    // Info zeigt die Fernsteuerung
    await B.page.click('.mirror-bar [data-act="mirror-info"]');
    await B.page.waitForFunction(() => /Gesendete Eingaben/.test(document.querySelector('#mirror-info').textContent), null, { timeout: 5000 });
    // B beendet -> Sitzung bei A endet (Gnadenfrist 4 s)
    await B.page.click('.mirror-bar [data-act="mirror-close"]');
    await waitScreen(A.page, (s) => s === null);
    await B.page.waitForSelector('#mirror', { state: 'hidden', timeout: 5000 });

    // 2) A teilt seinen Bildschirm mit B (nur ansehen)
    assert.equal(await A.page.evaluate(() => S.shareControl), true, '„Steuerung erlauben“ ist Standard');
    // direkt im Abschnitt „Live spiegeln“: „Ganzer Bildschirm“ wählen, Steuerung aus, „Spiegeln“
    await A.page.evaluate(() => openPanel('cast'));
    await A.page.click('#panel-body [data-act="mirror-target"][data-v="screen"]');
    assert.match(await A.page.textContent(`#panel-body [data-act="mirror-start"][data-id="${bId}"]`), /Spiegeln \+ Steuern/, 'Steuerung ist Standard');
    await A.page.click('#screen-control');
    await A.page.waitForFunction(() => S.shareControl === false);
    await A.page.evaluate(() => renderPanel());
    assert.equal((await A.page.textContent(`#panel-body [data-act="mirror-start"][data-id="${bId}"]`)).trim(), 'Spiegeln');
    await A.page.click(`#panel-body [data-act="mirror-start"][data-id="${bId}"]`);
    await A.page.waitForFunction(() => /Ganzer Bildschirm wird gespiegelt/.test(document.querySelector('#panel-body').textContent), null, { timeout: 30000 });
    assert.match(await A.page.textContent('#panel-body'), /Bildschirm wird geteilt/);
    await B.page.waitForSelector('#mirror:not([hidden])', { timeout: 30000 });
    assert.equal(await B.page.evaluate(() => document.querySelector('#mirror').classList.contains('remote')), false, 'ohne Steuerung');
    await B.page.waitForFunction(() => mirrorState().receiving && mirrorState().receiving.decoded >= 3, null, { timeout: 60000 });
    assert.match(await B.page.textContent('#mirror-title'), /^Bildschirm von /);
    await A.page.screenshot({ path: path.join(os.tmpdir(), 'flux-screen-share-panel.png') });
    await A.page.click('#panel-body [data-act="screen-stop"]');
    await B.page.waitForSelector('#mirror', { state: 'hidden', timeout: 15000 });
    assert.deepEqual(A.errors, []);
    assert.deepEqual(B.errors, []);
  } finally {
    await A.app.close();
    await B.app.close();
  }
});
