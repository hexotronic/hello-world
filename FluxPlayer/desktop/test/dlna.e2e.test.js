'use strict';
// Ende-zu-Ende: Heimnetz-Server (DLNA) – Server finden, Ordner durchsuchen, filtern, Video vom Server abspielen
// (mit Untertitel vom Server), danach erscheint es unter „Zuletzt geöffnet“; Server per Adresse hinzufügen.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/dlna.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');
const { locate } = require('../src/main/media/ffmpeg');
const { startFakeDlna } = require('./fixtures/fake-dlna');

const ELECTRON = process.env.FLUX_ELECTRON;
let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }

test('Heimnetz-Server: finden, durchsuchen, abspielen', { timeout: 180000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const loc = locate(null);
  if (!loc) return t.skip('ffmpeg nicht installiert (für das Testvideo)');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-dlna-'));
  const video = path.join(work, 'urlaub.mp4');
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=320x240:r=25:d=4', '-f', 'lavfi', '-i', 'sine=f=330:d=4',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', '-movflags', '+faststart', video]);
  const srv = await startFakeDlna({ name: 'Wohnzimmer-NAS', video });
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', '--autoplay-policy=no-user-gesture-required', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: path.join(work, 'user'), FLUX_DLNA_TARGETS: `127.0.0.1:${srv.ssdpPort}`, FLUX_DLNA_TIMEOUT: '1500', FLUX_FFMPEG: loc.ffmpeg, FLUX_FFPROBE: loc.ffprobe }
  });
  try {
    const page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    const ev = (fn, arg) => page.evaluate(fn, arg);
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof setS === 'function' && typeof showDlna === 'function');
    await page.setViewportSize({ width: 1280, height: 820 }).catch(() => {});
    await ev(() => setS({ frameGenMode: 'OFF', muted: true }));

    // 1) Navigation „Heimnetz-Server“ → Suche findet den Server
    await page.click('.lib-nav [data-act="dlna-show"]');
    await page.waitForSelector('#dlna-view:not([hidden]) .dlna-server', { timeout: 15000 });
    assert.match(await page.textContent('#dlna-view .dlna-server'), /Wohnzimmer-NAS[\s\S]*FakeDLNA 1\.0[\s\S]*127\.0\.0\.1/);
    assert.ok(await page.isVisible('#dlna-view .dlna-server img'), 'Symbol des Servers');

    // 2) Ordner durchsuchen
    await page.click('#dlna-view .dlna-server');
    await page.waitForFunction(() => document.querySelectorAll('#dlna-body .dlna-folder').length === 3, null, { timeout: 15000 });
    assert.match(await page.textContent('#dlna-body'), /Filme[\s\S]*4 Einträge[\s\S]*Serien[\s\S]*Leer/);
    await page.click('#dlna-body .dlna-folder[data-title="Serien"]');
    await page.waitForSelector('#dlna-body .dlna-folder[data-title="Staffel 1"]');
    await page.click('#dlna-body .dlna-folder[data-title="Staffel 1"]');
    await page.waitForFunction(() => document.querySelectorAll('#dlna-body .lcard').length === 230, null, { timeout: 15000 });
    assert.match(await page.textContent('.crumbs'), /Wohnzimmer-NAS\s*›\s*Serien\s*›\s*Staffel 1/);
    assert.equal(await page.textContent('#dlna-count'), '230 Einträge');
    // Brotkrume zurück zur Wurzel, dann „Filme“
    await page.click('.crumbs [data-act="dlna-crumb"][data-i="0"]');
    await page.waitForSelector('#dlna-body .dlna-folder[data-title="Filme"]');
    await page.click('#dlna-body .dlna-folder[data-title="Filme"]');
    await page.waitForFunction(() => document.querySelectorAll('#dlna-body .lcard').length === 3, null, { timeout: 15000 });
    const filme = await page.textContent('#dlna-body');
    assert.match(filme, /Urlaub am Meer[\s\S]*1080p/);
    assert.match(filme, /Tom & Jerry – Größte Hits[\s\S]*1:02:03[\s\S]*720p/);
    assert.match(filme, /Lied[\s\S]*Musik/);
    assert.doesNotMatch(filme, /Foto/);
    // Suche im Ordner (Umlaute egal)
    await page.fill('#dlna-q', 'groesste');
    await page.waitForFunction(() => document.querySelectorAll('#dlna-body .lcard').length === 1);
    await page.fill('#dlna-q', '');
    await page.waitForFunction(() => document.querySelectorAll('#dlna-body .lcard').length === 3);
    // Listenansicht
    await page.click('[data-act="dlna-mode"][data-mode="list"]');
    await page.waitForFunction(() => document.querySelectorAll('#dlna-body .lrow').length === 3);
    await page.click('[data-act="dlna-mode"][data-mode="grid"]');
    await page.waitForFunction(() => document.querySelectorAll('#dlna-body .lcard').length === 3);
    if (process.env.FLUX_SHOTS) await page.screenshot({ path: path.join(process.env.FLUX_SHOTS, 'windows-heimnetz-server.png') });

    // 3) Abspielen: Video vom Server, Untertitel vom Server, Wiedergabeliste = Ordner
    await page.click('#dlna-body .lcard[title="Urlaub am Meer"]');
    await page.waitForFunction(() => current && current.dlna && V.currentTime > 0.3, null, { timeout: 30000 });
    const st = await ev(() => ({ title: current.title, src: current.src, n: playlist.length, titles: playlist.map((x) => x.title) }));
    assert.equal(st.title, 'Urlaub am Meer');
    assert.equal(st.src, srv.base + '/media/urlaub.mp4');
    assert.deepEqual(st.titles, ['Urlaub am Meer', 'Tom & Jerry – Größte Hits', 'Lied']);
    await page.waitForFunction(() => subList.some((x) => x.kind === 'url') && subSel && cues.length === 1, null, { timeout: 15000 });
    await page.waitForFunction(() => /Hallo vom Server – Grüße/.test(document.querySelector('#subs').textContent), null, { timeout: 10000 });
    if (process.env.FLUX_SHOTS) await page.screenshot({ path: path.join(process.env.FLUX_SHOTS, 'windows-heimnetz-wiedergabe.png') });

    // 4) Zurück zum Start: unter „Zuletzt geöffnet“/Weiterschauen
    await ev(() => { V.pause(); showLibrary(true); showView('home'); });
    const recent = await ev(() => S.recent[0]);
    assert.equal(recent.src, srv.base + '/media/urlaub.mp4');
    assert.equal(recent.dlna, true);
    assert.equal(recent.mime, 'video/mp4');

    // 5) Server von Hand hinzufügen (z. B. über VPN): Adresse ohne Pfad, Fehlermeldung bei falscher Adresse
    await page.click('.lib-nav [data-act="dlna-show"]');
    await page.waitForSelector('#dlna-view:not([hidden])');
    await ev(() => { dlna.server = null; dlna.path = []; renderDlna(); });
    await page.click('#dlna-view [data-act="dlna-add-show"]');
    await page.fill('#dlna-addr', '127.0.0.1:1');
    await page.click('[data-act="dlna-add"]');
    await page.waitForFunction(() => /kein Medienserver gefunden/.test(document.querySelector('#dlna-body').textContent), null, { timeout: 30000 });
    await page.fill('#dlna-addr', srv.base.replace('http://', ''));
    await page.press('#dlna-addr', 'Enter');
    await page.waitForFunction(() => (S.dlnaManual || []).length === 1 && !document.querySelector('#dlna-addr'), null, { timeout: 15000 });
    assert.ok(await page.isVisible('#dlna-view [data-act="dlna-forget"]'), 'von Hand hinzugefügter Server lässt sich entfernen');
    const saved = await app.evaluate(() => new Promise((r) => setTimeout(r, 500)));
    void saved;
    assert.deepEqual(errors, []);
  } finally {
    await app.close().catch(() => {});
    await srv.close();
  }
});
