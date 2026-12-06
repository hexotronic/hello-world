'use strict';
// Ende-zu-Ende: VPN-Status oben rechts und „Web-Videos nur mit VPN“. Die Netzwerkverbindungen kommen aus einer
// Datei (FLUX_TEST_IFACES), so lässt sich das VPN an- und abschalten. Das „Web-Video“ liegt auf einem lokalen Server,
// den Chromium unter einem Internet-Namen erreicht (host-resolver-rules).
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/vpn.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const http = require('http');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');
const { locate } = require('../src/main/media/ffmpeg');

const ELECTRON = process.env.FLUX_ELECTRON;
let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }

const ZERO = '00:00:00:00:00:00';
const HOME = { lo: [{ address: '127.0.0.1', netmask: '255.0.0.0', family: 'IPv4', mac: ZERO, internal: true }],
  eth0: [{ address: '192.168.178.23', netmask: '255.255.255.0', family: 'IPv4', mac: 'a4:5e:60:11:22:33', internal: false }] };
const WITH_VPN = { ...HOME, tailscale0: [{ address: '100.101.102.103', netmask: '255.255.255.255', family: 'IPv4', mac: ZERO, internal: false }] };

function serve(file) {
  const size = fs.statSync(file).size;
  const srv = http.createServer((req, res) => {
    srv.hits = (srv.hits || 0) + 1;
    const m = /bytes=(\d+)-(\d*)/.exec(req.headers.range || '');
    const start = m ? Number(m[1]) : 0;
    const end = m && m[2] ? Number(m[2]) : size - 1;
    res.writeHead(m ? 206 : 200, { 'Content-Type': 'video/webm', 'Accept-Ranges': 'bytes', 'Content-Length': end - start + 1, ...(m ? { 'Content-Range': `bytes ${start}-${end}/${size}` } : {}) });
    fs.createReadStream(file, { start, end }).pipe(res);
  });
  return new Promise((r) => srv.listen(0, '127.0.0.1', () => r(srv)));
}

test('VPN-Status und „Web-Videos nur mit VPN“', { timeout: 180000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const loc = locate(null);
  if (!loc) return t.skip('ffmpeg nicht installiert');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-vpn-'));
  const video = path.join(work, 'web.webm');
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=320x180:r=25:d=40', '-c:v', 'libvpx', '-b:v', '300k', '-deadline', 'realtime', video]);
  const ifaces = path.join(work, 'ifaces.json');
  const setNet = (o) => fs.writeFileSync(ifaces, JSON.stringify(o));
  setNet(HOME);
  const srv = await serve(video);
  const port = srv.address().port;
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--autoplay-policy=no-user-gesture-required',
      '--no-proxy-server', '--host-resolver-rules=MAP videos.example.com 127.0.0.1', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: path.join(work, 'user'), FLUX_TEST_IFACES: ifaces, FLUX_FFMPEG: loc.ffmpeg, FLUX_FFPROBE: loc.ffprobe }
  });
  try {
    const page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof setS === 'function' && typeof vpnHtml === 'function');
    await page.setViewportSize({ width: 1280, height: 820 }).catch(() => {});
    await page.evaluate(() => setS({ frameGenMode: 'OFF', muted: true, resume: false }));
    // 1) Startseite: „Kein VPN“ oben rechts
    await page.waitForSelector('#vpn-badge.off:not([hidden])');
    assert.equal((await page.textContent('#vpn-badge')).trim(), 'Kein VPN');
    // 2) Einstellung an, Web-Video ohne VPN: startet nicht
    await page.evaluate(() => setS({ vpnOnlyWeb: true }));
    const web = `http://videos.example.com:${port}/film.webm`;
    await page.evaluate((u) => playList([{ src: u, title: 'Web-Film', kind: 'url' }], 0), web);
    await page.waitForSelector('#error:not([hidden])');
    assert.match(await page.textContent('#error .err-text'), /Kein VPN verbunden – Videos von Webseiten starten nur mit VPN/);
    assert.equal(await page.evaluate(() => V.currentSrc || ''), '', 'nichts geladen');
    // Netzwerk-Ebene: auch sonst keine Verbindung zur Internet-Adresse (Seite auslesen, Teile nachladen …)
    const direct = await page.evaluate((u) => fetch(u).then(() => 'verbunden', () => 'gesperrt'), web);
    assert.equal(direct, 'gesperrt');
    assert.ok(await page.evaluate(() => flux.vpn.blocked()) >= 1);
    // Hauptprozess (FFmpeg): ebenso
    await assert.rejects(page.evaluate((u) => flux.media.probe(u, {}), web), /Kein VPN verbunden/);
    assert.equal(srv.hits || 0, 0, 'der Server hat ohne VPN keine einzige Anfrage bekommen');
    // 3) VPN verbindet: Anzeige grün, Video startet von selbst
    setNet(WITH_VPN);
    await page.waitForSelector('#vpn-badge.on');
    assert.match(await page.textContent('#vpn-badge'), /VPN · Tailscale/);
    await page.waitForFunction(() => V.currentTime > 1.5, null, { timeout: 30000 });
    assert.ok(await page.isHidden('#error'));
    // 4) VPN fällt weg: angehalten und Verbindung zu
    setNet(HOME);
    await page.waitForFunction(() => !document.querySelector('#error').hidden && /VPN getrennt/.test(document.querySelector('#error .err-text').textContent), null, { timeout: 10000 });
    const held = await page.evaluate(() => vpnHeld && vpnHeld.pos);
    assert.ok(held > 1, 'Stelle gemerkt: ' + held);
    assert.equal(await page.evaluate(() => V.getAttribute('src')), null, 'Quelle entfernt – kein Nachladen ohne VPN');
    // 5) VPN wieder da: weiter an derselben Stelle
    setNet(WITH_VPN);
    await page.waitForFunction((h) => V.currentTime >= h - 0.5 && !V.paused, held, { timeout: 30000 });
    assert.ok(await page.isHidden('#error'));
    // 6) Heimnetz-Adresse läuft auch ohne VPN
    setNet(HOME);
    await page.waitForSelector('#vpn-badge.off');
    await page.evaluate((u) => playList([{ src: u, title: 'Heimnetz', kind: 'url' }], 0), `http://127.0.0.1:${port}/film.webm`);
    await page.waitForFunction(() => V.currentTime > 1, null, { timeout: 30000 });
    assert.ok(await page.isHidden('#error'));
    // 7) VPN-Fenster: Status, Schalter, Anzeige „Nur wenn verbunden“
    await page.evaluate(() => closeMedia());
    await page.click('#vpn-badge');
    await page.waitForSelector('#panel:not([hidden]) .vpn-state.off');
    assert.match(await page.textContent('#panel-body'), /Web-Videos nur mit VPN/);
    assert.ok(await page.isChecked('#panel-body [data-set-bool="vpnOnlyWeb"]'));
    await page.click('#panel-body [data-key="vpnBadge"][data-value="on"]');
    await page.waitForSelector('#vpn-badge[hidden]', { state: 'attached' });
    setNet(WITH_VPN);
    await page.waitForSelector('#vpn-badge.on:not([hidden])');
    await page.waitForSelector('#panel-body .vpn-state.on');
    assert.match(await page.textContent('#panel-body'), /tailscale0.*100\.101\.102\.103/s);
    if (process.env.FLUX_SHOTS) await page.screenshot({ path: path.join(process.env.FLUX_SHOTS, 'windows-vpn.png') });
    assert.deepEqual(errors, []);
  } finally {
    await app.close().catch(() => {});
    srv.close();
  }
});
