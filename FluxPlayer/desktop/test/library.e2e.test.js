'use strict';
// Ende-zu-Ende: Mediathek – Ordner hinzufügen, Gruppen je Unterordner, Vorschaubilder (unsichtbares Video bzw. FFmpeg für AVI),
// Suche, Liste/Raster, Kontextmenü („Als gesehen markieren“), Klick spielt den Ordner als Wiedergabeliste.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/library.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');

const ELECTRON = process.env.FLUX_ELECTRON;
let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }
const FF = ['/usr/bin/ffmpeg', '/usr/local/bin/ffmpeg'].find((f) => fs.existsSync(f));

test('Mediathek', { timeout: 240000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  if (!FF) return t.skip('FFmpeg nicht gefunden');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-lib-e2e-'));
  const root = path.join(work, 'Videos');
  const mk = (rel, hue, fmt) => {
    const f = path.join(root, rel);
    fs.mkdirSync(path.dirname(f), { recursive: true });
    const v = fmt === 'avi' ? ['-c:v', 'mpeg4', '-q:v', '5'] : ['-c:v', 'libx264', '-preset', 'ultrafast', '-pix_fmt', 'yuv420p'];
    execFileSync(FF, ['-hide_banner', '-loglevel', 'error', '-y', '-f', 'lavfi', '-i', `testsrc2=s=320x180:r=25:d=6,hue=h=${hue}`, ...v, '-an', f]);
    return f;
  };
  const films = [mk('Urlaub Ägypten.mp4', 0), mk('Serie/Staffel 1/Folge 2.mp4', 90), mk('Serie/Staffel 1/Folge 10.mp4', 180), mk('Alt/Kamera 1998.avi', 270, 'avi')];
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: path.join(work, 'user'), FLUX_FFMPEG: FF, FLUX_FFPROBE: path.join(path.dirname(FF), 'ffprobe') }
  });
  try {
    const page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof setS === 'function' && typeof initMediathek === 'function');
    await page.setViewportSize({ width: 1280, height: 800 }).catch(() => {});
    await page.evaluate(() => setS({ upscalerEnabled: false, frameGenMode: 'OFF' }));

    // leer: Hinweis + Knopf
    await page.click('.lib-nav [data-act="lib-show"]');
    await page.waitForSelector('#lib-view:not([hidden]) .lib-empty [data-act="lib-add"]');
    assert.equal(await page.isHidden('#home-view'), true);

    // Ordner hinzufügen (wie aus dem Dialog)
    await page.evaluate((d) => addLibraryFolder(d), root);
    await page.waitForFunction(() => document.querySelectorAll('#lib-content .lcard').length === 4, null, { timeout: 20000 }).catch(async (e) => {
      console.log('Zustand', await page.evaluate(() => ({ folders: S.libraryFolders, items: libItems && libItems.length, scanning: libScanning, html: ($('#lib-content') || {}).innerHTML, view: startView })), errors);
      throw e;
    });
    const groups = await page.$$eval('#lib-content .lib-group', (els) => els.map((e) => e.textContent.replace(/Alle abspielen/, '').trim()));
    assert.deepStrictEqual(groups, ['Videos1', 'Videos › Alt1', 'Videos › Serie › Staffel 12'], 'Gruppen je Unterordner mit Anzahl');
    const s1 = await page.$$eval('#lib-content .lib-cards', (els) => [...els[2].querySelectorAll('.name')].map((e) => e.textContent));
    assert.deepStrictEqual(s1, ['Folge 2', 'Folge 10']);
    assert.match(await page.textContent('#lib-count'), /4 Videos/);
    assert.equal(await page.locator('#lib-content .lbadge.new').count(), 4, 'neue Dateien markiert');

    // Vorschaubilder: MP4 über das unsichtbare Video, AVI über FFmpeg; Dauer danach bekannt
    await page.waitForFunction(() => document.querySelectorAll('#lib-content .thumb.has').length === 4, null, { timeout: 60000 });
    await page.waitForFunction(() => Object.keys(libMeta()).length === 4, null, { timeout: 10000 });
    await page.evaluate(() => renderLibContent());
    await page.waitForFunction(() => document.querySelectorAll('#lib-content .lbadge.dur').length === 4, null, { timeout: 5000 });
    assert.ok(/0:06/.test(await page.textContent('#lib-content .lbadge.dur')), 'Dauer auf der Karte');
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-mediathek.png') });

    // Suche (Umlaute tolerant) und zurück
    await page.fill('#lib-q', 'aegypten');
    await page.waitForFunction(() => document.querySelectorAll('#lib-content .lcard').length === 1);
    assert.equal(await page.textContent('#lib-content .lcard .name'), 'Urlaub Ägypten');
    await page.fill('#lib-q', '');
    await page.waitForFunction(() => document.querySelectorAll('#lib-content .lcard').length === 4);

    // Kontextmenü: als gesehen markieren -> Haken, nicht mehr „neu“; Filter „Ungesehen“
    await page.click('#lib-content .lcard[data-path$="Ägypten.mp4"]', { button: 'right' });
    await page.click('.ctx-menu [data-act="lib-watched"]');
    await page.waitForFunction(() => document.querySelector('#lib-content .lcard[data-path$="Ägypten.mp4"] .lbadge.done'));
    assert.ok((await page.evaluate(() => S.watched))[films[0]], 'gespeichert');
    await page.click('[data-act="lib-unwatched"]');
    await page.waitForFunction(() => document.querySelectorAll('#lib-content .lcard').length === 3);
    await page.click('[data-act="lib-unwatched"]');

    // Liste statt Raster, Sortierung „Größe“
    await page.click('[data-act="lib-mode"][data-mode="list"]');
    await page.waitForFunction(() => document.querySelectorAll('#lib-content .lrow').length === 4);
    await page.selectOption('#lib-sort', 'size');
    await page.waitForFunction(() => !document.querySelector('#lib-content .lib-group') && document.querySelectorAll('#lib-content .lrow').length === 4);
    assert.equal((await page.evaluate(() => S.libView)).mode, 'list', 'Ansicht gemerkt');
    await page.click('[data-act="lib-mode"][data-mode="grid"]');
    await page.selectOption('#lib-sort', 'name');

    // Klick auf „Folge 10“: spielt den Staffel-Ordner als Liste (Folge 2, Folge 10) ab Folge 10
    await page.click('#lib-content .lcard[data-path$="Folge 10.mp4"]');
    await page.waitForFunction(() => current && current.title === 'Folge 10' && V.currentTime > 0.3, null, { timeout: 30000 }).catch(async (e) => {
      console.log('Zustand', await page.evaluate(() => ({ cur: current && current.title, t: V.currentTime, paused: V.paused, rs: V.readyState, err: $('#error').hidden ? '' : $('#error').textContent, pl: playlist.map((p) => p.title), lib: document.body.classList.contains('library') })));
      throw e;
    });
    assert.deepStrictEqual(await page.evaluate(() => playlist.map((p) => p.title)), ['Folge 2', 'Folge 10']);

    // zurück zur Startseite: Mediathek ist noch offen
    await page.evaluate(() => { V.pause(); });
    await page.click('#top [data-act="close-media"]');
    await page.waitForSelector('#lib-view:not([hidden]) .lcard');
    // Ordner entfernen
    await page.click(`#lib-view .chip.folder [data-act="lib-remove"]`);
    await page.waitForSelector('#lib-view .lib-empty');
    assert.deepStrictEqual(await page.evaluate(() => S.libraryFolders), []);
    assert.deepStrictEqual(errors, []);
  } finally {
    await app.close();
    fs.rmSync(work, { recursive: true, force: true });
  }
});
