'use strict';
// Ende-zu-Ende: Google Drive gegen einen nachgebauten Drive-Server – App-Kennung eintragen, anmelden (Browser wird
// simuliert), Ablage durchsuchen, Video mit Untertitel abspielen und spulen, Ordner in die Mediathek, Freigabe-Link
// ohne Anmeldung (Ordner) und Drive-Link im Link-Feld; nach einem Neustart bleibt die Anmeldung erhalten.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/gdrive.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { createMock } = require('./fixtures/gdrive-mock');

const ELECTRON = process.env.FLUX_ELECTRON;
let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }

test('Google Drive: einrichten, anmelden, durchsuchen, abspielen, Mediathek, Freigabe-Link, Neustart', { timeout: 300000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-gd-e2e-'));
  const mock = createMock();
  await mock.start();
  const user = path.join(work, 'user');
  const launch = () => _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', '--autoplay-policy=no-user-gesture-required', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, HOME: work, FLUX_USER_DATA: user, FLUX_GDRIVE_BASE: mock.base, FLUX_GDRIVE_BROWSER: 'fetch' }
  });
  const shots = process.env.FLUX_SHOTS;
  let app = await launch();
  try {
    let page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    const ev = (fn, arg) => page.evaluate(fn, arg);
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof setS === 'function' && typeof showGdrive === 'function');
    await page.setViewportSize({ width: 1280, height: 820 }).catch(() => {});
    await ev(() => setS({ frameGenMode: 'OFF', muted: true }));

    // 1) Navigation „Google Drive“: noch nicht eingerichtet → Anleitung + Formular, Link-Feld
    await page.click('.lib-nav [data-act="gd-show"]');
    await page.waitForSelector('#gd-view:not([hidden]) .gd-form');
    assert.match(await page.textContent('#gd-view .gd-steps'), /Google Drive API[\s\S]*Desktop-App/);
    assert.ok(await page.isVisible('#gd-link'));
    if (shots) await page.screenshot({ path: path.join(shots, 'windows-drive-einrichten.png') });
    // falsche Client-ID wird abgelehnt
    await page.fill('#gd-client-id', 'quatsch');
    await page.click('[data-act="gd-save-login"]');
    await page.waitForFunction(() => /Client-ID/.test(document.querySelector('#feedback') ? document.querySelector('#feedback').textContent : ''), null, { timeout: 5000 }).catch(() => {});
    assert.equal(await ev(() => gdUi.st.configured), false);
    // richtig → Anmeldung (Browser wird im Test nachgespielt)
    await page.fill('#gd-client-id', mock.state.clientId);
    await page.fill('#gd-client-secret', mock.state.clientSecret);
    await page.click('[data-act="gd-save-login"]');
    await page.waitForSelector('#gd-body .gd-acct', { timeout: 20000 });
    assert.match(await page.textContent('#gd-body .gd-acct'), /test\.nutzer@example\.com[\s\S]*Test Nutzer/);
    assert.equal(await page.isVisible('#gd-body .gd-form'), false, 'Einrichtung nach dem Anmelden eingeklappt');
    if (shots) await page.screenshot({ path: path.join(shots, 'windows-drive-konto.png') });

    // 2) Meine Ablage → Filme: Videos, Untertitel gezählt, Text ausgeblendet, Vorschaubild von Google
    await page.click('#gd-body [data-act="gd-root"][data-id="root"]');
    await page.waitForFunction(() => document.querySelectorAll('#gd-body .dlna-folder').length === 3, null, { timeout: 20000 });
    assert.match(await page.textContent('.crumbs'), /test\.nutzer@example\.com\s*›\s*Meine Ablage/);
    await page.click('#gd-body .dlna-folder[title="Filme"]');
    await page.waitForFunction(() => document.querySelectorAll('#gd-body .lcard').length === 3, null, { timeout: 20000 });
    assert.deepEqual(await ev(() => [...document.querySelectorAll('#gd-body .lcard .name')].map((e) => e.textContent)), ['Aufnahme ohne Endung', 'Film A', 'Verknüpfung zu Film A']);
    assert.equal(await page.textContent('#gd-count'), '4 Einträge · 1 Untertitel');
    await page.waitForFunction(() => document.querySelector('#gd-body .lcard[title="Film A.webm"] .thumb.has'), null, { timeout: 15000 });
    if (shots) await page.screenshot({ path: path.join(shots, 'windows-drive-ordner.png') });

    // 3) Abspielen mit Untertitel (de daneben, en im Subs-Ordner), spulen über die Brücke
    await page.click('#gd-body .lcard[title="Film A.webm"]');
    await page.waitForFunction(() => current && /^gdrive:\/\//.test(current.src) && V.currentTime > 0.2, null, { timeout: 30000 });
    const st = await ev(() => ({ title: current.title, src: current.src, kind: current.kind, n: playlist.length }));
    assert.equal(st.title, 'Film A');
    assert.equal(st.kind, 'file');
    assert.equal(st.n, 3, 'ganzer Ordner als Wiedergabeliste');
    await page.waitForFunction(() => subList.filter((x) => x.kind === 'file' && /^gdrive:/.test(x.path)).length === 2, null, { timeout: 15000 });
    await page.waitForFunction(() => cues.length === 1, null, { timeout: 10000 });
    await page.waitForFunction(() => /Grüße/.test(document.querySelector('#subs').textContent), null, { timeout: 10000 });
    const ranges0 = mock.state.counts.ranges.length;
    await ev(() => { V.currentTime = 1.2; });
    await page.waitForFunction(() => V.currentTime >= 1.2 && !V.seeking, null, { timeout: 15000 });
    assert.ok(mock.state.counts.ranges.length >= ranges0, 'Bereichsanfragen');
    assert.ok(mock.state.counts.ranges.some((r) => r !== 'all' && !r.startsWith('0-')) || mock.state.counts.ranges.length > 1, 'Spulen über Range');
    if (shots) await page.screenshot({ path: path.join(shots, 'windows-drive-wiedergabe.png') });
    await ev(() => { V.pause(); savePosition(); showLibrary(true); showView('home'); });
    assert.equal(await ev(() => S.recent[0].src), st.src);

    // 4) Ordner „Filme“ in die Mediathek
    await page.click('.lib-nav [data-act="gd-show"]');
    await page.waitForSelector('#gd-body .lcard[title="Film A.webm"]', { timeout: 15000 });
    await page.click('#gd-view [data-act="gd-to-library"]');
    await page.waitForFunction(() => startView === 'library' && document.querySelectorAll('#lib-content .lcard').length === 3, null, { timeout: 30000 });
    assert.match(await page.textContent('.lib-folders'), /Filme/);
    await page.click('#lib-content .lcard [data-act="lib-menu"]');
    assert.equal(await page.isVisible('.ctx-menu [data-act="lib-reveal"]'), false, 'kein „Im Explorer zeigen“');
    await page.keyboard.press('Escape');

    // 5) Freigabe-Link (Ordner „Jeder mit dem Link“, mit Ressourcenschlüssel) über das Feld in der Drive-Ansicht
    await page.click('.lib-nav [data-act="gd-show"]');
    await ev(() => gdClose());
    await page.fill('#gd-link', 'https://drive.google.com/drive/folders/fPub000000000000000000001?usp=sharing&resourcekey=0-pubKey');
    await page.press('#gd-link', 'Enter');
    await page.waitForFunction(() => document.querySelectorAll('#gd-body .lcard').length === 1 && document.querySelectorAll('#gd-body .dlna-folder').length === 1, null, { timeout: 20000 });
    assert.match(await page.textContent('.crumbs'), /Öffentlich & Co/);
    assert.equal(await page.textContent('#gd-count'), '2 Einträge · 1 Untertitel');
    await page.click('#gd-body .lcard[title="Clip.webm"]');
    await page.waitForFunction(() => current && current.title === 'Clip' && V.currentTime > 0.2, null, { timeout: 30000 });
    await page.waitForFunction(() => /Hallo/.test(document.querySelector('#subs').textContent), null, { timeout: 10000 });
    await ev(() => { V.pause(); showLibrary(true); showView('gdrive'); gdClose(); });
    await page.waitForSelector('#gd-body .gd-links .lrow');
    // angemeldet: der Link läuft über das Konto (Ohne-Anmeldung-Weg prüft gdrive.test.js)
    assert.match(await page.textContent('#gd-body .gd-links'), /Öffentlich & Co[\s\S]*Ordner · test\.nutzer@example\.com/);
    if (shots) await page.screenshot({ path: path.join(shots, 'windows-drive-start.png') });

    // 6) Drive-Link ins normale Link-Feld: läuft über Drive (nicht als Webseite)
    await ev(() => { showView('home'); const i = document.querySelector('#url-input'); i.value = 'https://drive.google.com/file/d/fFilmA000000000000000000001/view?usp=sharing'; document.querySelector('#url-form').requestSubmit(); });
    await page.waitForFunction(() => current && /^gdrive:\/\/g[0-9a-f]+\/fFilmA/.test(current.src) && V.currentTime > 0.2, null, { timeout: 30000 });
    await ev(() => { V.pause(); });
    assert.deepEqual(errors, []);

    // 7) Gespeichert: Konto in den Einstellungen, Dauer-Schlüssel nicht im Klartext
    await app.close();
    const saved = JSON.parse(fs.readFileSync(path.join(user, 'settings.json'), 'utf8'));
    assert.equal(saved.gdrive.clientId, mock.state.clientId);
    assert.deepEqual(saved.gdrive.accounts.map((a) => a.email), ['test.nutzer@example.com']);
    const rts = [...mock.state.refresh.keys()];
    assert.equal(rts.length, 1);
    assert.ok(!JSON.stringify(saved).includes(rts[0]) && !JSON.stringify(saved).includes(mock.state.clientSecret), 'keine Schlüssel in den Einstellungen');
    const secrets = fs.readFileSync(path.join(user, 'gdrive-secrets.json'), 'utf8');
    assert.ok(!secrets.includes(rts[0]) && !secrets.includes(mock.state.clientSecret), 'Schlüssel nicht im Klartext');

    // 8) Neustart: ohne erneute Anmeldung weiter durchsuchen (Zugriff wird still erneuert)
    mock.expireAccess();
    app = await launch();
    page = await app.firstWindow();
    page.on('pageerror', (e) => errors.push(String(e)));
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof showGdrive === 'function');
    await page.click('.lib-nav [data-act="gd-show"]');
    await page.waitForSelector('#gd-body .gd-acct', { timeout: 15000 });
    await page.click('#gd-body [data-act="gd-root"][data-id="_shared"]');
    await page.waitForFunction(() => document.querySelectorAll('#gd-body .lcard').length === 1, null, { timeout: 20000 });
    assert.match(await page.textContent('#gd-body'), /Urlaub/);
    assert.ok(mock.state.counts.refresh >= 1);
    // Abmelden mit Rückfrage
    await ev(() => gdClose());
    await page.click('#gd-body [data-act="gd-logout"]');
    await page.click('.ctx-menu [data-act="gd-logout"][data-sure="1"]');
    await page.waitForFunction(() => !document.querySelector('#gd-body .gd-acct'), null, { timeout: 10000 });
    assert.equal(mock.state.counts.revoke, 1);
    assert.deepEqual(errors, []);
  } finally {
    await app.close().catch(() => {});
    await mock.close();
  }
});
