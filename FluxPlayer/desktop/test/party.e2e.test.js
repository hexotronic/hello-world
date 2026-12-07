'use strict';
// Ende-zu-Ende „Gemeinsam schauen“: zwei FluxPlayer-Instanzen – A teilt ein Video (Gastgeber), B tritt über die
// Einladung bei. Geprüft: Gleichlauf, Pause/Spulen in beide Richtungen, Chat und Reaktionen im Bild, Rechte,
// Untertitel des Gastgebers, Ende der Runde.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/party.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');

const ELECTRON = process.env.FLUX_ELECTRON;
let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }

function hasFfmpeg() { try { execFileSync('ffmpeg', ['-version'], { stdio: 'ignore' }); return true; } catch (_) { return false; } }

async function launch(name) {
  const userData = fs.mkdtempSync(path.join(os.tmpdir(), `flux-${name}-`));
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', '--autoplay-policy=no-user-gesture-required', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: userData }
  });
  const page = await app.firstWindow();
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));
  if (process.env.FLUX_DEBUG) page.on('console', (m) => console.log(`[${name}]`, m.text()));
  await page.waitForSelector('#start:not([hidden])');
  await page.waitForFunction(() => typeof setS === 'function' && typeof partyStart === 'function');
  await page.evaluate(() => setS({ upscalerEnabled: false, frameGenMode: 'OFF', resume: false }));
  return { app, page, errors };
}

/** Wiedergabestand beider Fenster zum (fast) selben Zeitpunkt; B auf A's Zeitpunkt hochgerechnet */
async function gap(A, B) {
  const [a, b] = await Promise.all([
    A.page.evaluate(() => ({ t: V.currentTime, now: Date.now(), playing: !V.paused })),
    B.page.evaluate(() => ({ t: V.currentTime, now: Date.now(), playing: !V.paused, rate: V.playbackRate }))
  ]);
  const bAtA = b.t + (b.playing ? (a.now - b.now) / 1000 * b.rate : 0);
  return { a, b, diff: bAtA - a.t };
}

async function waitSynced(A, B, tol, ms) {
  const end = Date.now() + ms;
  let last;
  while (Date.now() < end) {
    last = await gap(A, B);
    if (Math.abs(last.diff) <= tol && last.a.playing === last.b.playing) return last;
    await new Promise((r) => setTimeout(r, 300));
  }
  throw new Error('nicht im Gleichlauf: ' + JSON.stringify(last));
}

test('Gemeinsam schauen: PC ↔ PC', { timeout: 300000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  if (!hasFfmpeg()) return t.skip('ffmpeg fehlt (Testvideo)');
  // 60-s-Testvideo mit Ton und Untertitel daneben
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-party-media-'));
  const video = path.join(dir, 'Filmabend.webm');
  execFileSync('ffmpeg', ['-v', 'error', '-f', 'lavfi', '-i', 'testsrc2=size=320x180:rate=25', '-f', 'lavfi', '-i', 'sine=frequency=440:sample_rate=48000', '-t', '60',
    '-c:v', 'libvpx', '-deadline', 'realtime', '-cpu-used', '8', '-b:v', '300k', '-c:a', 'libopus', '-y', video]);
  fs.writeFileSync(path.join(dir, 'Filmabend.de.srt'), '1\n00:00:01,000 --> 00:00:50,000\nHallo aus der Runde\n');

  const A = await launch('gastgeber');
  const B = await launch('gast');
  try {
    // A spielt das Video und startet eine Runde
    await A.app.evaluate(({ BrowserWindow }, file) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [file]), video);
    await A.page.waitForFunction(() => !V.paused && V.currentTime > 0.5, null, { timeout: 30000 });
    await A.page.waitForFunction(() => subList.some((x) => x.kind === 'file'), null, { timeout: 10000 });
    await A.page.evaluate(() => openPanel('party'));
    await A.page.click('[data-act="party-start"]');
    await A.page.waitForFunction(() => party.view && party.view.role === 'host' && party.view.invite, null, { timeout: 15000 });
    const view = await A.page.evaluate(() => party.view);
    console.log('Einladung', view.invite, view.addresses);
    assert.match(view.invite, /^http:\/\/[^/]+:\d+\/party\/[0-9a-f]{32}/);
    assert.equal(view.media.subs.length, 1);
    await A.page.waitForSelector('#party-inv-out');

    // B tritt über das Adressfeld der Startseite bei (Einladung einfügen)
    await B.page.fill('#url-input', 'Komm dazu: ' + view.invite + ' 🍿');
    await B.page.press('#url-input', 'Enter');
    await B.page.waitForFunction(() => party.view && party.view.role === 'guest' && current && current.party && !V.paused && V.currentTime > 0.3, null, { timeout: 30000 });
    const synced = await waitSynced(A, B, 0.25, 20000);
    console.log('Gleichlauf', synced.diff.toFixed(3), 's');
    const gv = await B.page.evaluate(() => ({ members: party.view.members.length, you: party.view.you, title: $('#title').textContent }));
    assert.equal(gv.members, 2);
    assert.equal(gv.title, 'Filmabend');
    await A.page.waitForFunction(() => party.view.members.length === 2 && document.querySelectorAll('#panel-body .party-mem').length === 2, null, { timeout: 5000 });

    // Untertitel des Gastgebers beim Gast
    await B.page.waitForFunction(() => subList.some((x) => /vom Gastgeber/.test(x.label)), null, { timeout: 10000 });
    await B.page.evaluate(() => selectSub(subList.find((x) => /vom Gastgeber/.test(x.label)).id));
    await B.page.waitForFunction(() => /Hallo aus der Runde/.test(document.querySelector('#subs').textContent), null, { timeout: 8000 });

    // Gastgeber pausiert → Gast pausiert an derselben Stelle
    await A.page.evaluate(() => V.pause());
    await B.page.waitForFunction(() => V.paused, null, { timeout: 5000 });
    const p1 = await waitSynced(A, B, 0.3, 5000);
    console.log('Pause', p1.a.t.toFixed(2), p1.b.t.toFixed(2));

    // Gast spult (wie mit der Seekbar) und startet → Gastgeber folgt
    await B.page.evaluate(() => { V.currentTime = 30; });
    await A.page.waitForFunction(() => Math.abs(V.currentTime - 30) < 0.6, null, { timeout: 6000 });
    await B.page.evaluate(() => V.play());
    await A.page.waitForFunction(() => !V.paused, null, { timeout: 6000 });
    const s2 = await waitSynced(A, B, 0.25, 15000);
    console.log('nach Spulen durch den Gast', s2.a.t.toFixed(2), s2.diff.toFixed(3));
    assert.ok(s2.a.t > 29 && s2.a.t < 40);

    // Chat: Gast schreibt → Blase im Bild beim Gastgeber (und im Panel)
    await B.page.evaluate(() => openPanel('party'));
    await B.page.fill('#party-chat', 'Gleich kommt die beste Stelle!');
    await B.page.press('#party-chat', 'Enter');
    await A.page.waitForFunction(() => [...document.querySelectorAll('#party-layer .pl-msg')].some((e) => /beste Stelle/.test(e.textContent)), null, { timeout: 5000 });
    await A.page.waitForFunction(() => /beste Stelle/.test(document.querySelector('#party-log').textContent), null, { timeout: 5000 });
    assert.equal(await B.page.inputValue('#party-chat'), '');
    // Reaktion vom Gastgeber → fliegt beim Gast durchs Bild
    await A.page.click('[data-act="party-react"][data-e="🔥"]');
    await B.page.waitForFunction(() => [...document.querySelectorAll('#party-layer .pl-float')].some((e) => e.textContent.includes('🔥')), null, { timeout: 5000 });
    await A.page.screenshot({ path: path.join(os.tmpdir(), 'flux-party-host.png') });
    await B.page.screenshot({ path: path.join(os.tmpdir(), 'flux-party-guest.png') });

    // Rechte: nur der Gastgeber steuert → Pause des Gastes wird rückgängig gemacht
    await A.page.click('[data-act="party-all"]');
    await B.page.waitForFunction(() => party.view.you && party.view.you.control === false, null, { timeout: 5000 });
    await B.page.evaluate(() => V.pause());
    await B.page.waitForTimeout(1500);
    assert.equal(await A.page.evaluate(() => V.paused), false, 'Gastgeber spielt weiter');
    assert.equal(await B.page.evaluate(() => V.paused), false, 'Gast läuft wieder mit');
    // Gastgeber gibt den Gast frei
    const gid = await B.page.evaluate(() => party.view.you.id);
    await A.page.click(`[data-act="party-ctl"][data-id="${gid}"]`);
    await B.page.waitForFunction(() => party.view.you.control === true, null, { timeout: 5000 });

    // Gastgeber beendet → Gast bekommt Hinweis, Runde weg
    await A.page.evaluate(() => onPartyAction('party-end', {}));
    await B.page.waitForFunction(() => !party.view && !document.querySelector('#toast').hidden && /Runde vorbei/.test(document.querySelector('#toast').textContent), null, { timeout: 6000 });
    assert.equal(await A.page.evaluate(() => party.view), null);

    assert.deepStrictEqual(A.errors, []);
    assert.deepStrictEqual(B.errors, []);
  } finally {
    await A.app.close().catch(() => {});
    await B.app.close().catch(() => {});
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
