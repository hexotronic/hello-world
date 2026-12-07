'use strict';
// Qualitäts-Schnellwahl: HLS-Stream mit zwei Auflösungen -> Knopf in der Steuerleiste („Auto · …“), Panel mit
// Automatisch + Stufen, feste Stufe wechselt das Bild an derselben Stelle, zurück auf Automatisch.
// Einzelnes Video ohne Stufen -> kein Knopf.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/quality.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const { execFileSync } = require('child_process');
const { locate } = require('../src/main/media/ffmpeg');

let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }
const ELECTRON = process.env.FLUX_ELECTRON;

function serve(root) {
  return new Promise((resolve) => {
    const srv = http.createServer((req, res) => {
      const rel = decodeURIComponent(new URL(req.url, 'http://x').pathname).replace(/^\/+/, '');
      const f = path.join(root, rel);
      if (!rel || rel.includes('..') || !fs.existsSync(f)) { res.writeHead(404); res.end(); return; }
      const type = f.endsWith('.m3u8') ? 'application/vnd.apple.mpegurl' : f.endsWith('.ts') ? 'video/mp2t' : 'video/mp4';
      res.writeHead(200, { 'Content-Type': type, 'Content-Length': fs.statSync(f).size, 'Access-Control-Allow-Origin': '*' });
      fs.createReadStream(f).pipe(res);
    });
    srv.listen(0, '127.0.0.1', () => resolve(srv));
  });
}

test('Qualität: Stufen eines HLS-Streams in der Steuerleiste wählen', { timeout: 300000 }, async (t) => {
  const loc = locate(null);
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  if (!loc) return t.skip('ffmpeg nicht installiert');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-quality-'));
  // zwei Auflösungen (360p/180p) mit Ton, 1-s-Stücke, Master-Playlist
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-y',
    '-f', 'lavfi', '-i', 'testsrc2=size=640x360:rate=25:duration=12', '-f', 'lavfi', '-i', 'sine=f=440:duration=12',
    '-filter_complex', '[0:v]split=2[a][b];[b]scale=320:180[b2]',
    '-map', '[a]', '-map', '[b2]', '-map', '1:a', '-map', '1:a',
    '-c:v', 'libx264', '-preset', 'ultrafast', '-g', '25', '-keyint_min', '25', '-sc_threshold', '0', '-b:v:0', '1200k', '-b:v:1', '300k',
    '-c:a', 'aac', '-b:a', '64k',
    '-f', 'hls', '-hls_time', '1', '-hls_playlist_type', 'vod', '-master_pl_name', 'master.m3u8',
    '-var_stream_map', 'v:0,a:0 v:1,a:1', path.join(dir, 'v%v', 'index.m3u8')]);
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=size=320x240:rate=25:duration=4', '-c:v', 'libx264', '-preset', 'ultrafast', path.join(dir, 'einzeln.mp4')]);
  const srv = await serve(dir);
  const base = `http://127.0.0.1:${srv.address().port}`;
  const userData = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-quality-user-'));
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: userData }
  });
  try {
    const page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof setS === 'function' && typeof vpnAllowsLoad === 'function' && typeof updateQualityChip === 'function');
    await page.evaluate(() => setS({ frameGenMode: 'OFF', upscalerEnabled: false, resume: false }));
    const ev = (fn, arg) => page.evaluate(fn, arg);
    const waitFor = (fn, arg, ms = 30000) => page.waitForFunction(fn, arg, { timeout: ms, polling: 100 });

    await ev((u) => playList([{ src: u, title: 'Stream', kind: 'url' }], 0), base + '/master.m3u8');
    await waitFor(() => !!hls && hls.levels.length === 2 && V.currentTime > 0.5);
    await waitFor(() => !$('#chip-quality').hidden && /^Auto/.test($('#chip-quality').textContent));
    assert.equal(await ev(() => $('#chip-quality').classList.contains('on')), false);
    // Panel: Automatisch + 360p + 180p
    await ev(() => showControls());
    await page.click('#chip-quality');
    await waitFor(() => panel === 'quality' && document.querySelectorAll('#panel-body input[name="qual"]').length === 3);
    const rows = await ev(() => [...document.querySelectorAll('#panel-body label.opt .t')].map((x) => x.textContent));
    assert.deepStrictEqual(rows, ['Automatisch', '360p', '180p']);
    assert.equal(await ev(() => document.querySelector('#panel-body input[name="qual"][data-value="-1"]').checked), true);
    // feste Stufe 180p: an derselben Stelle weiter, Bild 320×180
    const before = await ev(() => V.currentTime);
    const idx180 = await ev(() => hls.levels.findIndex((l) => l.height === 180));
    await page.click(`#panel-body input[name="qual"][data-value="${idx180}"]`);
    await waitFor((i) => hls.manualLevel === i && hls.currentLevel === i, idx180);
    try { await waitFor(() => V.videoHeight === 180 && !V.paused, null, 30000); } catch (e) {
      console.log(await ev(() => JSON.stringify({ h: V.videoHeight, p: V.paused, t: V.currentTime, d: V.duration, ended: V.ended, rs: V.readyState, lvl: hls.currentLevel, load: hls.loadLevel, next: hls.nextLevel, chip: $('#chip-quality').textContent, err: V.error && V.error.message })));
      throw e;
    }
    assert.ok(await ev(() => V.currentTime) >= before - 0.5, 'Position bleibt');
    await waitFor(() => $('#chip-quality').textContent === '180p' && $('#chip-quality').classList.contains('on'));
    // zurück auf Automatisch
    await page.click('#panel-body input[name="qual"][data-value="-1"]');
    await waitFor(() => hls.manualLevel === -1 && /^Auto/.test($('#chip-quality').textContent) && !$('#chip-quality').classList.contains('on'));

    // einzelnes Video: kein Knopf
    await ev(() => closePanel());
    await ev((u) => playList([{ src: u, title: 'Einzeln', kind: 'url' }], 0), base + '/einzeln.mp4');
    await waitFor(() => V.currentTime > 0.5 && $('#title').textContent === 'Einzeln');
    assert.equal(await ev(() => $('#chip-quality').hidden), true);
    assert.deepStrictEqual(errors, []);
  } finally {
    await app.close().catch(() => {});
    srv.close();
    fs.rmSync(dir, { recursive: true, force: true });
    fs.rmSync(userData, { recursive: true, force: true });
  }
});
