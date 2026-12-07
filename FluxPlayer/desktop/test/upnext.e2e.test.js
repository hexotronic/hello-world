'use strict';
// Countdown „Nächstes Video“: zwei Folgen (70 s) mit Abspann-Kapitel ab 50 s. Karte ab dem Abspann mit Titel und
// Restzeit statt „Nächstes Video“-Knopf; Abbrechen -> am Ende kein Wechsel; ohne Eingriff nach 10 s weiter (Rest des
// Abspanns übersprungen); „Jetzt ansehen“; letzte Folge ohne Karte; Countdown aus -> keine Karte.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/upnext.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');
const { locate } = require('../src/main/media/ffmpeg');

let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }
const ELECTRON = process.env.FLUX_ELECTRON;

test('Countdown „Nächstes Video“ ab dem Abspann', { timeout: 300000 }, async (t) => {
  const loc = locate(null);
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  if (!loc) return t.skip('ffmpeg nicht installiert');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-upnext-'));
  const media = path.join(work, 'Serie');
  fs.mkdirSync(media);
  fs.writeFileSync(path.join(work, 'chap.txt'), ';FFMETADATA1\n' + [[0, 50000, 'Teil 1'], [50000, 70000, 'Abspann']]
    .map(([s, e, n]) => `[CHAPTER]\nTIMEBASE=1/1000\nSTART=${s}\nEND=${e}\ntitle=${n}\n`).join(''));
  const first = path.join(media, 'Serie S01E01.mkv');
  execFileSync(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=size=320x180:rate=10:duration=70',
    '-i', path.join(work, 'chap.txt'), '-map', '0:v', '-map_metadata', '1', '-map_chapters', '1',
    '-c:v', 'libx264', '-preset', 'ultrafast', '-g', '10', '-pix_fmt', 'yuv420p', first]);
  fs.copyFileSync(first, path.join(media, 'Serie S01E02.mkv'));
  const userData = path.join(work, 'user');
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: userData, FLUX_FFMPEG: loc.ffmpeg, FLUX_FFPROBE: loc.ffprobe }
  });
  try {
    const page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof setS === 'function' && typeof updateUpNext === 'function');
    await page.evaluate(() => setS({ upscalerEnabled: false, frameGenMode: 'OFF', resume: false }));
    const ev = (fn, arg) => page.evaluate(fn, arg);
    const waitFor = async (fn, arg, ms = 20000) => {
      try { await page.waitForFunction(fn, arg, { timeout: ms, polling: 100 }); } catch (e) {
        console.log('Zustand', await ev(() => ({ index, n: playlist.length, t: V.currentTime, paused: V.paused, chapters: chapters.length, upNext, card: !$('#upnext').hidden, skip: !$('#skip-btn').hidden && $('#skip-btn').textContent })).catch(() => null));
        throw e;
      }
    };
    const card = () => ev(() => ({ shown: !$('#upnext').hidden, sec: +$('#upnext .un-sec').textContent, title: $('#upnext .un-title').textContent }));

    await app.evaluate(({ BrowserWindow }, f) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [f]), first);
    await waitFor(() => current && playlist.length === 2 && chapters.length === 2 && V.currentTime > 0.3, null, 60000);
    // mitten im Video: keine Karte
    await ev(() => { V.currentTime = 30; });
    await waitFor(() => V.currentTime >= 30.2);
    assert.equal((await card()).shown, false);
    // im Abspann: Karte statt „Nächstes Video“-Knopf
    await ev(() => { V.currentTime = 52; });
    await waitFor(() => !$('#upnext').hidden);
    let c = await card();
    assert.ok(c.sec >= 6 && c.sec <= 8, `Restzeit ${c.sec}`);
    assert.match(c.title, /S01E02/);
    assert.equal(await ev(() => $('#skip-btn').hidden), true);
    // Abbrechen: Karte weg, Abspann-Knopf wieder da, am Ende kein Wechsel
    await page.click('#upnext [data-act="upnext-cancel"]');
    await waitFor(() => $('#upnext').hidden && upNext.cancelled && !$('#skip-btn').hidden);
    await ev(() => { V.currentTime = 69.3; });
    await waitFor(() => V.ended, null, 15000);
    await new Promise((r) => setTimeout(r, 600));
    assert.equal(await ev(() => index), 0, 'nach Abbrechen kein automatischer Wechsel');
    // erneut geöffnet: ohne Eingriff nach dem Countdown weiter (ab 50 s + 10 s, Rest des Abspanns übersprungen)
    await ev(() => load(0, 55));
    await waitFor(() => index === 0 && !$('#upnext').hidden && !V.paused, null, 20000);
    await waitFor(() => index === 1 && V.currentTime < 5, null, 20000);
    assert.equal(await ev(() => $('#upnext').hidden), true);
    // letzte Folge: keine Karte (nichts danach)
    await ev(() => { V.currentTime = 52; });
    await waitFor(() => V.currentTime >= 52.2);
    assert.equal((await card()).shown, false);
    // „Jetzt ansehen“
    await ev(() => load(0, 55));
    await waitFor(() => index === 0 && !$('#upnext').hidden);
    c = await card();
    assert.ok(c.sec >= 3 && c.sec <= 5, `Restzeit ${c.sec}`);
    await page.click('#upnext [data-act="upnext-go"]');
    await waitFor(() => index === 1);
    // Countdown aus: keine Karte, am Ende sofort weiter
    await ev(() => setS({ nextCountdown: 0 }));
    await ev(() => load(0, 52));
    await waitFor(() => index === 0 && V.currentTime >= 52.2);
    assert.equal((await card()).shown, false);
    assert.deepStrictEqual(errors, []);
  } finally {
    await app.close().catch(() => {});
    fs.rmSync(work, { recursive: true, force: true });
  }
});
