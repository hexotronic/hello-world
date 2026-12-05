'use strict';
// Ende-zu-Ende: NAS (UGREEN) gegen einen echten Samba-Server – Gerät finden (UGREEN-Erkennung über die UGOS-Weboberfläche),
// einrichten (falsches Passwort, dann richtig), Freigaben/Ordner durchsuchen, Video mit Untertitel vom NAS abspielen,
// weiterschauen, Ordner in die Mediathek, Umwandeln vom NAS; nach einem Neustart bleibt das Gerät samt Anmeldung erhalten.
// Aufruf (als root, smbd installiert): FLUX_ELECTRON=<electron> xvfb-run node --test test/nas.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const { execFileSync } = require('child_process');
const { locate } = require('../src/main/media/ffmpeg');
const samba = require('./fixtures/samba');

const ELECTRON = process.env.FLUX_ELECTRON;
let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }

test('NAS: finden, einrichten, durchsuchen, abspielen, Mediathek, Umwandeln, Neustart', { timeout: 300000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  if (!samba.available()) return t.skip('smbd/root fehlt');
  const loc = locate(null);
  if (!loc) return t.skip('ffmpeg nicht installiert (für das Testvideo)');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-nas-e2e-'));
  fs.chmodSync(work, 0o755);
  const s = await samba.start({ signing: true });
  const mk = (file, d = 4, f = 330) => execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', `testsrc2=s=320x240:r=25:d=${d}`, '-f', 'lavfi', '-i', `sine=f=${f}:d=${d}`,
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', '-movflags', '+faststart', file]);
  const filme = s.dir('Filme');
  mk(path.join(filme, 'Urlaub am Meer.mp4'), 6);
  fs.writeFileSync(path.join(filme, 'Urlaub am Meer.de.srt'), '1\n00:00:00,000 --> 00:00:05,000\nHallo vom NAS – Grüße\n');
  fs.mkdirSync(path.join(filme, 'Serie #1', 'Staffel 1'), { recursive: true });
  for (const n of [1, 2, 10]) mk(path.join(filme, 'Serie #1', 'Staffel 1', `Folge ${n}.mp4`), 2, 300 + n);
  fs.mkdirSync(path.join(filme, '@eaDir')); fs.mkdirSync(path.join(filme, '#recycle'));
  execFileSync('chown', ['-R', samba.USER, filme]);
  // Fake-UGOS-Weboberfläche (Erkennung als UGREEN mit Modell)
  const ugos = http.createServer((req, res) => { res.writeHead(200, { 'Content-Type': 'text/html' }); res.end('<!doctype html><title>UGOS Pro</title><body>UGREEN NASync DXP4800 Plus</body>'); });
  await new Promise((r) => ugos.listen(0, '127.0.0.1', r));
  const user = path.join(work, 'user');
  const launch = () => _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', '--autoplay-policy=no-user-gesture-required', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: {
      ...process.env, HOME: work, FLUX_USER_DATA: user, FLUX_FFMPEG: loc.ffmpeg, FLUX_FFPROBE: loc.ffprobe,
      FLUX_NAS_SCAN: '0', FLUX_NAS_EXTRA: '127.0.0.1', FLUX_NAS_SMB_PORT: String(s.port), FLUX_NAS_MDNS: '127.0.0.1:9',
      FLUX_NAS_UGOS_PORT: String(ugos.address().port), FLUX_NAS_TIMEOUT: '1500'
    }
  });
  const shots = process.env.FLUX_SHOTS;
  let app = await launch();
  try {
    let page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    const ev = (fn, arg) => page.evaluate(fn, arg);
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof setS === 'function' && typeof showNas === 'function');
    await page.setViewportSize({ width: 1280, height: 820 }).catch(() => {});
    await ev(() => setS({ frameGenMode: 'OFF', muted: true }));

    // 1) Navigation „NAS“ → Suche findet das Gerät, als UGREEN erkannt
    await page.click('.lib-nav [data-act="nas-show"]');
    await page.waitForSelector('#nas-view:not([hidden]) .nas-found', { timeout: 20000 });
    const card = await page.textContent('#nas-view .nas-found');
    assert.match(card, /UGREEN[\s\S]*UGREEN-TEST[\s\S]*DXP4800 Plus[\s\S]*127\.0\.0\.1[\s\S]*SMB/);
    if (shots) await page.screenshot({ path: path.join(shots, 'windows-nas-gefunden.png') });

    // 2) Einrichten: Formular vorausgefüllt, falsches Passwort → Meldung, dann richtig
    await page.click('#nas-view .nas-found');
    await page.waitForSelector('.nas-form');
    assert.equal(await page.inputValue('#nas-f-host'), '127.0.0.1');
    assert.match(await page.textContent('.nas-form h3'), /UGREEN-NAS einrichten \(DXP4800 Plus\)/);
    assert.ok(await page.isVisible('.nas-form [data-act="nas-web"]'), 'Knopf „UGOS öffnen“');
    await page.fill('#nas-f-port', String(s.port));
    await page.fill('#nas-f-user', samba.USER);
    await page.fill('#nas-f-pw', 'falsch');
    await page.click('[data-act="nas-save"]');
    await page.waitForSelector('.nas-err', { timeout: 20000 });
    assert.match(await page.textContent('.nas-err'), /Benutzername oder Passwort falsch/);
    assert.equal(await page.inputValue('#nas-f-user'), samba.USER, 'Eingaben bleiben stehen');
    await page.fill('#nas-f-pw', samba.PASS);
    await page.fill('#nas-f-name', 'Wohnzimmer-NAS');
    if (shots) await page.screenshot({ path: path.join(shots, 'windows-nas-einrichten.png') });
    await page.press('#nas-f-pw', 'Enter');
    // 3) Freigaben
    await page.waitForFunction(() => document.querySelectorAll('#nas-body .dlna-folder').length === 3, null, { timeout: 20000 });
    assert.match(await page.textContent('#nas-body'), /Filme[\s\S]*Filme auf dem NAS[\s\S]*Öffentlich[\s\S]*Serien/);
    assert.equal(await page.textContent('#nas-count'), '3 Freigaben');
    assert.match(await page.textContent('.crumbs'), /Wohnzimmer-NAS/);
    // 4) Ordner: Systemordner ausgeblendet, Untertitel gezählt, Sonderzeichen im Namen
    await page.click('#nas-body .dlna-folder[data-name="Filme"]');
    await page.waitForFunction(() => document.querySelectorAll('#nas-body .lcard').length === 1, null, { timeout: 20000 });
    const inFilme = await page.textContent('#nas-body');
    assert.match(inFilme, /Serie #1[\s\S]*Urlaub am Meer/);
    assert.doesNotMatch(inFilme, /@eaDir|#recycle/);
    assert.equal(await page.textContent('#nas-count'), '2 Einträge · 1 Untertitel');
    await page.click('#nas-body .dlna-folder[data-name="Serie #1"]');
    await page.waitForSelector('#nas-body .dlna-folder[data-name="Staffel 1"]');
    await page.click('#nas-body .dlna-folder[data-name="Staffel 1"]');
    await page.waitForFunction(() => document.querySelectorAll('#nas-body .lcard').length === 3, null, { timeout: 20000 });
    assert.deepEqual(await ev(() => [...document.querySelectorAll('#nas-body .lcard .name')].map((e) => e.textContent)), ['Folge 1', 'Folge 2', 'Folge 10']);
    assert.match(await page.textContent('.crumbs'), /Wohnzimmer-NAS\s*›\s*Filme\s*›\s*Serie #1\s*›\s*Staffel 1/);
    // Vorschaubilder entstehen im Heimnetz nach und nach (SMB)
    await page.waitForFunction(() => document.querySelectorAll('#nas-body .lcard .thumb.has').length === 3, null, { timeout: 30000 });
    await page.fill('#nas-q', 'folge 1');
    await page.waitForFunction(() => document.querySelectorAll('#nas-body .lcard').length === 2);
    await page.fill('#nas-q', '');
    await page.click('[data-act="nas-mode"][data-mode="list"]');
    await page.waitForFunction(() => document.querySelectorAll('#nas-body .lrow').length === 3);
    await page.click('[data-act="nas-mode"][data-mode="grid"]');
    if (shots) await page.screenshot({ path: path.join(shots, 'windows-nas-ordner.png') });
    // Rücktaste: eine Ebene zurück
    await page.click('#nas-view h1, #nas-view .lib-count').catch(() => {});
    await page.keyboard.press('Backspace');
    await page.waitForSelector('#nas-body .dlna-folder[data-name="Staffel 1"]');
    await page.click('.crumbs [data-act="nas-crumb"][data-i="1"]');
    await page.waitForFunction(() => document.querySelectorAll('#nas-body .lcard').length === 1, null, { timeout: 20000 });

    // 5) Abspielen: Video + Untertitel vom NAS
    await page.click('#nas-body .lcard[title="Urlaub am Meer.mp4"]');
    await page.waitForFunction(() => current && /^nas:\/\//.test(current.src) && V.currentTime > 0.3, null, { timeout: 30000 });
    const st = await ev(() => ({ title: current.title, src: current.src, kind: current.kind, n: playlist.length }));
    assert.equal(st.title, 'Urlaub am Meer');
    assert.equal(st.kind, 'file');
    assert.match(st.src, /^nas:\/\/n[0-9a-f]+\/Filme\/Urlaub am Meer\.mp4$/);
    assert.equal(st.n, 1);
    await page.waitForFunction(() => subList.some((x) => x.kind === 'file' && /^nas:/.test(x.path)) && cues.length === 1, null, { timeout: 15000 });
    await page.waitForFunction(() => /Hallo vom NAS – Grüße/.test(document.querySelector('#subs').textContent), null, { timeout: 10000 });
    // Spulen über die Brücke (Range-Anfragen)
    await ev(() => { V.currentTime = 4; });
    await page.waitForFunction(() => V.currentTime > 4.1, null, { timeout: 15000 });
    if (shots) await page.screenshot({ path: path.join(shots, 'windows-nas-wiedergabe.png') });
    await ev(() => { V.pause(); });
    const src = st.src;

    // 6) Zurück: zuletzt geöffnet, Fortschritt
    await ev(() => { savePosition(); showLibrary(true); showView('home'); });
    const recent = await ev(() => S.recent[0]);
    assert.equal(recent.src, src);
    assert.equal(recent.kind, 'file');

    // 7) Ordner „Serie #1“ in die Mediathek
    await page.click('.lib-nav [data-act="nas-show"]');
    await page.waitForSelector('#nas-body .dlna-folder[data-name="Serie #1"]');
    await page.click('#nas-body .dlna-folder[data-name="Serie #1"]');
    await page.waitForSelector('#nas-view [data-act="nas-to-library"]');
    await page.click('#nas-view [data-act="nas-to-library"]');
    await page.waitForFunction(() => startView === 'library' && document.querySelectorAll('#lib-content .lcard').length === 3, null, { timeout: 30000 });
    assert.match(await page.textContent('.lib-folders'), /Serie #1/);
    assert.match(await page.textContent('#lib-content'), /Serie #1\s*›\s*Staffel 1/);
    // Kontextmenü ohne „Im Explorer zeigen“
    await page.click('#lib-content .lcard [data-act="lib-menu"]');
    assert.equal(await page.isVisible('.ctx-menu [data-act="lib-reveal"]'), false);
    await page.keyboard.press('Escape');
    if (shots) await page.screenshot({ path: path.join(shots, 'windows-nas-mediathek.png') });

    // 8) Umwandeln vom NAS (Nur Ton): Ergebnis lokal unter Videos/FluxPlayer
    await page.click('.lib-nav [data-act="nas-show"]');
    await page.waitForSelector('#nas-body .dlna-folder[data-name="Staffel 1"]');
    await page.click('#nas-body .dlna-folder[data-name="Staffel 1"]');
    await page.waitForFunction(() => document.querySelectorAll('#nas-body .lcard').length === 3, null, { timeout: 20000 });
    await ev(() => setConvOpts({ preset: 'audio' }));
    await page.click('#nas-body .lcard[title="Folge 2.mp4"] [data-act="nas-menu"]');
    await page.click('.ctx-menu [data-act="nas-convert"]');
    await page.waitForFunction(() => startView === 'convert', null, { timeout: 10000 });
    await page.waitForSelector('#conv-view [data-act="conv-play"]', { timeout: 90000 });
    const outDir = path.join(work, 'Videos', 'FluxPlayer');
    const made = fs.existsSync(outDir) ? fs.readdirSync(outDir) : [];
    assert.deepEqual(made, ['Folge 2 (Ton).m4a']);
    const dur = Number(execFileSync(loc.ffprobe, ['-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', path.join(outDir, made[0])]).toString());
    assert.ok(Math.abs(dur - 2) < 0.3, 'Ton vollständig: ' + dur);
    assert.deepEqual(errors, []);

    // 9) Gespeichert: Gerät in den Einstellungen, Passwort nicht im Klartext
    await app.close();
    const saved = JSON.parse(fs.readFileSync(path.join(user, 'settings.json'), 'utf8'));
    assert.equal(saved.nas.length, 1);
    assert.equal(saved.nas[0].name, 'Wohnzimmer-NAS');
    assert.equal(saved.nas[0].ugreen, true);
    assert.ok(!JSON.stringify(saved).includes(samba.PASS), 'kein Passwort in den Einstellungen');
    const secrets = fs.readFileSync(path.join(user, 'nas-secrets.json'), 'utf8');
    assert.ok(!secrets.includes(samba.PASS), 'Passwort nicht im Klartext');

    // 10) Neustart: Gerät ist eingerichtet, Öffnen ohne erneute Anmeldung; Weiterschauen vom NAS
    app = await launch();
    page = await app.firstWindow();
    page.on('pageerror', (e) => errors.push(String(e)));
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof showNas === 'function');
    await page.click('.lib-nav [data-act="nas-show"]');
    await page.waitForSelector('#nas-view .nas-dev', { timeout: 15000 });
    assert.match(await page.textContent('#nas-view .nas-dev'), /UGREEN[\s\S]*Wohnzimmer-NAS[\s\S]*SMB · 127\.0\.0\.1:\d+ · DXP4800 Plus · fluxnas/);
    await page.waitForFunction(() => !nasUi.searching, null, { timeout: 20000 });
    assert.equal(await page.$$eval('#nas-view .nas-found', (x) => x.length), 0, 'schon eingerichtetes Gerät nicht doppelt unter „gefunden“');
    if (shots) await page.screenshot({ path: path.join(shots, 'windows-nas-geraete.png') });
    await page.click('#nas-view .nas-dev');
    await page.waitForFunction(() => document.querySelectorAll('#nas-body .dlna-folder').length === 3, null, { timeout: 20000 });
    // „Zuletzt geöffnet“ → spielt wieder vom NAS
    await page.evaluate(() => { showView('home'); renderStart(); });
    await page.click('#recent [data-act="recent"]');
    await page.waitForFunction((x) => current && current.src === x && V.currentTime > 0.2, src, { timeout: 30000 });
    // Gerät entfernen (zwei Klicks)
    await page.evaluate(() => { V.pause(); showLibrary(true); showView('nas'); nasClose(); });
    await page.waitForSelector('#nas-view .nas-dev');
    await page.click('#nas-view .nas-dev [data-act="nas-dev-menu"]');
    await page.click('.ctx-menu [data-act="nas-remove"]');
    await page.click('.ctx-menu [data-act="nas-remove"][data-sure="1"]');
    await page.waitForFunction(() => nasUi.devices.length === 0 && !document.querySelector('#nas-view .nas-dev'), null, { timeout: 10000 });
    assert.deepEqual(errors, []);
  } finally {
    await app.close().catch(() => {});
    ugos.close();
    await s.stop();
    fs.rmSync(work, { recursive: true, force: true });
  }
});

test('NAS über WebDAV (HTTPS, eigenes Zertifikat): vertrauen, abspielen, Zertifikatswechsel erkennen', { timeout: 240000 }, async (t) => {
  const dav = require('./fixtures/webdav');
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  if (!dav.available()) return t.skip('wsgidav fehlt');
  const loc = locate(null);
  if (!loc) return t.skip('ffmpeg nicht installiert (für das Testvideo)');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-nas-dav-'));
  const root = path.join(work, 'root');
  fs.mkdirSync(path.join(root, 'Filme'), { recursive: true });
  fs.mkdirSync(path.join(root, '#recycle'));
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=320x240:r=25:d=4', '-f', 'lavfi', '-i', 'sine=f=330:d=4',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', '-movflags', '+faststart', path.join(root, 'Filme', 'Unterwegs 50%.mp4')]);
  let srv = await dav.start({ https: true, root });
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', '--autoplay-policy=no-user-gesture-required', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, HOME: work, FLUX_USER_DATA: path.join(work, 'user'), FLUX_FFMPEG: loc.ffmpeg, FLUX_FFPROBE: loc.ffprobe, FLUX_NAS_SCAN: '0', FLUX_NAS_MDNS: '127.0.0.1:9', FLUX_NAS_TIMEOUT: '800' }
  });
  try {
    const page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    const ev = (fn, arg) => page.evaluate(fn, arg);
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof showNas === 'function');
    await page.setViewportSize({ width: 1280, height: 820 }).catch(() => {});
    await ev(() => setS({ frameGenMode: 'OFF', muted: true }));
    await page.click('.lib-nav [data-act="nas-show"]');
    await page.waitForFunction(() => !nasUi.searching, null, { timeout: 20000 });
    await page.click('#nas-view [data-act="nas-add-show"]');
    await page.click('.nas-form [data-act="nas-proto"][data-proto="webdav"]');
    assert.equal(await page.inputValue('#nas-f-port'), '5006', 'Standard-Port von UGOS (HTTPS)');
    assert.ok(await page.isChecked('#nas-f-https'));
    assert.equal(await page.isVisible('#nas-f-guest'), false, 'WebDAV ohne Gastzugang');
    await page.fill('#nas-f-host', '127.0.0.1');
    await page.fill('#nas-f-port', String(srv.port));
    await page.fill('#nas-f-user', dav.USER);
    await page.fill('#nas-f-pw', dav.PASS);
    await page.fill('#nas-f-name', 'NAS unterwegs');
    await page.click('[data-act="nas-save"]');
    // eigenes Zertifikat: Rückfrage mit Fingerabdruck
    await page.waitForSelector('.nas-cert', { timeout: 20000 });
    const certText = await page.textContent('.nas-cert');
    assert.match(certText, /eigenes Zertifikat[\s\S]*UGREEN-NAS[\s\S]*SHA-256[\s\S]*([0-9A-F]{2}:){31}[0-9A-F]{2}/);
    assert.equal(await page.isVisible('.nas-cert.bad'), false);
    if (process.env.FLUX_SHOTS) await page.screenshot({ path: path.join(process.env.FLUX_SHOTS, 'windows-nas-zertifikat.png') });
    await page.click('[data-act="nas-trust"]');
    await page.waitForFunction(() => nasUi.dev && document.querySelectorAll('#nas-body .dlna-folder').length === 1, null, { timeout: 20000 });
    assert.match(await page.textContent('#nas-body'), /Filme/);
    assert.doesNotMatch(await page.textContent('#nas-body'), /#recycle/);
    await page.click('#nas-body .dlna-folder[data-name="Filme"]');
    await page.waitForSelector('#nas-body .lcard');
    assert.equal(await page.$$eval('#nas-body .thumb.has', (x) => x.length), 0, 'über WebDAV keine Vorschaubilder vorab (Datenvolumen)');
    await page.click('#nas-body .lcard');
    await page.waitForFunction(() => current && /^nas:/.test(current.src) && V.currentTime > 0.3, null, { timeout: 30000 });
    assert.equal(await ev(() => current.title), 'Unterwegs 50%');
    await ev(() => { V.pause(); showLibrary(true); showView('nas'); nasClose(); });

    // Bearbeiten (Name), gleiches Zertifikat: keine erneute Rückfrage, Passwort bleibt
    await page.click('#nas-view .nas-dev [data-act="nas-dev-menu"]');
    await page.click('.ctx-menu [data-act="nas-edit"]');
    await page.waitForSelector('.nas-form');
    assert.equal(await page.inputValue('#nas-f-pw'), '');
    assert.equal(await page.getAttribute('#nas-f-pw', 'placeholder'), 'unverändert lassen');
    await page.fill('#nas-f-name', 'NAS (Internet)');
    await page.click('[data-act="nas-save"]');
    await page.waitForFunction(() => nasUi.dev && nasUi.dev.name === 'NAS (Internet)' && document.querySelectorAll('#nas-body .dlna-folder').length === 1, null, { timeout: 20000 });
    assert.equal(await page.isVisible('.nas-cert'), false);

    // Zertifikat auf dem „NAS“ gewechselt: Ordner laden schlägt mit Hinweis fehl, beim Bearbeiten deutliche Warnung
    await srv.stop();
    srv = await dav.start({ https: true, root, port: srv.port });
    await page.click('[data-act="nas-refresh"]');
    await page.waitForFunction(() => /Zertifikat/.test(document.querySelector('#nas-body').textContent), null, { timeout: 20000 });
    await page.click('#nas-body [data-act="nas-edit"]');
    await page.waitForSelector('.nas-form');
    await page.click('[data-act="nas-save"]');
    await page.waitForSelector('.nas-cert.bad', { timeout: 20000 });
    assert.match(await page.textContent('.nas-cert.bad'), /Zertifikat des NAS hat sich geändert/);
    if (process.env.FLUX_SHOTS) await page.screenshot({ path: path.join(process.env.FLUX_SHOTS, 'windows-nas-zertifikat-geaendert.png') });
    await page.click('[data-act="nas-trust"]');
    await page.waitForFunction(() => nasUi.dev && document.querySelectorAll('#nas-body .dlna-folder').length === 1, null, { timeout: 20000 });
    assert.deepEqual(errors, []);
  } finally {
    await app.close().catch(() => {});
    await srv.stop();
    fs.rmSync(work, { recursive: true, force: true });
  }
});
