'use strict';
// Ende-zu-Ende: „Weiterschauen“ zwischen PC und Handy (FluxLink /api/continue). Das „Handy“ ist ein FluxLink-Server
// im Test (gleiches Protokoll wie die Android-App) mit einem dort angefangenen Video aus seiner Bibliothek.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/continue.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');
const { FluxServer } = require('../src/main/lan/server');
const { PairingStore } = require('../src/main/lan/pairing');
const { FolderLibrary, idFor } = require('../src/main/lan/library');
const { client } = require('../src/main/lan/client');
const { locate } = require('../src/main/media/ffmpeg');

const ELECTRON = process.env.FLUX_ELECTRON;
let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }

test('Weiterschauen: Positionen vom Handy übernehmen, dort angefangene Videos am PC anbieten und zurückmelden', { timeout: 240000 }, async (t) => {
  const loc = locate(null);
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  if (!loc) return t.skip('ffmpeg nicht installiert');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-cont-'));
  const pcDir = path.join(work, 'pc');
  const phoneDir = path.join(work, 'handy');
  fs.mkdirSync(pcDir);
  fs.mkdirSync(phoneDir);
  const pcFile = path.join(pcDir, 'Serie.S01E02.German.mp4');
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=size=320x180:rate=10:duration=70',
    '-c:v', 'libx264', '-preset', 'ultrafast', '-g', '10', '-pix_fmt', 'yuv420p', '-movflags', '+faststart', pcFile]);
  const phoneFile = path.join(phoneDir, 'Urlaub_2025.mp4');
  fs.copyFileSync(pcFile, phoneFile);

  const now = Date.now();
  const phoneItems = [
    // am Handy weitergeschaut (gleicher Dateiname, andere Schreibweise)
    { key: 'serie s01e02 german', title: 'Serie_S01E02_German.mp4', position: 50000, duration: 70000, updated: now - 60000, media: 'v41' },
    // nur am Handy: aus dessen Bibliothek abspielbar
    { key: 'urlaub 2025', title: 'Urlaub_2025.mp4', position: 20000, duration: 70000, updated: now - 120000, media: idFor(phoneFile) },
    // nur am Handy, aber nicht freigegeben: kann der PC nicht öffnen
    { key: 'privat', title: 'privat.mp4', position: 30000, duration: 70000, updated: now - 30000 }
  ];
  const store = new PairingStore(null);
  const phone = new FluxServer({
    store, port: 0, host: '127.0.0.1', library: new FolderLibrary(() => [phoneDir]),
    info: () => ({ name: 'Pixel', platform: 'android', version: '3.5.0' }),
    continueList: async () => phoneItems
  });
  await phone.start();
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: path.join(work, 'user'), FLUX_FFMPEG: loc.ffmpeg, FLUX_FFPROBE: loc.ffprobe }
  });
  try {
    const page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    const ev = (fn, arg) => page.evaluate(fn, arg);
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof setS === 'function' && typeof syncContinue === 'function');
    await page.setViewportSize({ width: 1280, height: 860 }).catch(() => {});
    // Am PC: dieselbe Folge früher bis 0:30 gesehen
    await ev(([f]) => setS({
      lanEnabled: true, recent: [{ src: f, title: 'Serie.S01E02.German', kind: 'file' }],
      positions: { [f]: 30 }, posAt: { [f]: Date.now() - 3600000 }, fileState: { [f]: { dur: 70 } }
    }), [pcFile]);
    await page.waitForFunction(() => flux.lan.me().then((m) => m.running), null, { timeout: 20000 });
    // koppeln (gegenseitig: das „Handy“ bekommt ein Token für den PC)
    await ev((u) => flux.lan.addManual(u), `127.0.0.1:${phone.port}`);
    const id = await ev(async () => { devices = await flux.lan.devices(); return devices.find((d) => d.name === 'Pixel').id; });
    await ev(([i, c]) => flux.lan.pair(i, c), [id, store.code]);
    await ev(async () => { devices = await flux.lan.devices(); contSyncPeers = ''; showLibrary(true); });

    // Position vom Handy übernommen, Video nur vom Handy als Karte
    await page.waitForFunction((f) => S.positions[f] === 50 && remoteCont.length === 1, pcFile, { timeout: 15000 });
    const st = await ev((f) => ({ posAt: S.posAt[f], cards: [...document.querySelectorAll('#continue .vcard')].map((c) => c.innerText.replace(/\s+/g, ' ').trim()) }), pcFile);
    assert.equal(st.posAt, now - 60000);
    assert.equal(st.cards.length, 2, JSON.stringify(st.cards));
    assert.match(st.cards[0], /Serie\.S01E02\.German.*noch 20 s|Serie\.S01E02\.German.*unter 1 min/);
    assert.match(st.cards[1], /Urlaub_2025 vom Handy · Pixel/);
    if (process.env.FLUX_SHOTS) {
      fs.mkdirSync(process.env.FLUX_SHOTS, { recursive: true });
      await page.screenshot({ path: path.join(process.env.FLUX_SHOTS, 'windows-continue-sync.png') });
    }

    // Was der PC dem Handy meldet: dieselbe Position mit dem Zeitpunkt vom Handy (kein Hin und Her)
    const peer = store.peers()[0];
    assert.ok(peer && peer.token, 'gegenseitig gekoppelt');
    const target = { host: '127.0.0.1', port: peer.port, token: peer.token };
    let fromPc = await client.continueList(target);
    assert.deepStrictEqual(fromPc.map((x) => [x.key, x.position, x.updated]), [['serie s01e02 german', 50000, now - 60000]]);

    // Video vom Handy am PC weiterschauen: startet bei 0:20 aus der Bibliothek des Handys
    await page.click('#continue [data-act="continue-remote"]');
    await page.waitForFunction(() => current && current.remote && V.currentTime >= 20 && !V.paused, null, { timeout: 30000 });
    const playing = await ev(() => ({ src: current.src, title: current.title, key: current.syncKey }));
    assert.match(playing.src, /\/media\//);
    assert.equal(playing.title, 'Urlaub_2025');
    assert.equal(playing.key, 'urlaub 2025');
    await page.waitForFunction(() => V.currentTime >= 22, null, { timeout: 20000 });
    await ev(() => V.pause());
    await page.waitForFunction(() => (S.recent || []).some((r) => r.remote && r.syncKey === 'urlaub 2025'), null, { timeout: 5000 });

    // …und der PC meldet den neuen Stand zurück (Schlüssel wie am Handy, ohne Adresse)
    fromPc = await client.continueList(target);
    const u = fromPc.find((x) => x.key === 'urlaub 2025');
    assert.ok(u, JSON.stringify(fromPc));
    assert.ok(u.position >= 22000 && u.position < 40000, String(u.position));
    assert.ok(u.updated > now, 'neuer Zeitpunkt');
    assert.equal(u.media, undefined);
    assert.equal(u.url, undefined);

    // Startseite: die Karte vom Handy ist jetzt ein eigener Eintrag (nicht doppelt)
    await ev(() => { contSyncPeers = ''; showLibrary(true); });
    await page.waitForFunction(() => remoteCont.length === 0 && document.querySelectorAll('#continue .vcard').length === 2, null, { timeout: 15000 });

    // Abgleich ausgeschaltet: keine Karten vom Handy, nichts für das Handy
    await ev(() => setS({ syncContinue: false }));
    assert.deepStrictEqual(await client.continueList(target), []);
    assert.deepEqual(errors, []);
  } finally {
    await app.close().catch(() => {});
    phone.stop();
  }
});
