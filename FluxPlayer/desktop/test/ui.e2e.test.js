'use strict';
// Ende-zu-Ende: Darstellung (Design, Akzent, Ecken, Größe) und eigene Werte in allen Panels.
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/ui.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');

const ELECTRON = process.env.FLUX_ELECTRON;
let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }

test('Darstellung und eigene Werte', { timeout: 240000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const userData = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-ui-'));
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: userData }
  });
  try {
    const page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    await page.waitForSelector('#start:not([hidden])');
    // Skripte geladen? (#start steht schon im HTML, bevor app.js läuft)
    await page.waitForFunction(() => typeof setS === 'function' && typeof applyTheme === 'function');
    await page.setViewportSize({ width: 1280, height: 800 }).catch(() => {});
    const cssVar = (name) => page.evaluate((n) => getComputedStyle(document.documentElement).getPropertyValue(n).trim(), name);
    assert.equal(await cssVar('--accent'), '#ff7a3d', 'Standard-Akzent wie bisher');

    // Eigener Wert eingeben: Chip „✎“ öffnen, Text eintippen, Enter
    async function custom(key, text) {
      await page.click(`#panel-body [data-act="custom-open"][data-key="${key}"]`);
      await page.fill('#custom-input', text);
      await page.press('#custom-input', 'Enter');
      await page.waitForTimeout(150);
    }

    // Darstellung
    await page.click('#start [data-panel="menu"]');
    await page.waitForSelector('#panel-body .menu-group');
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-ui-menu.png') });
    await page.click('#panel-body [data-panel="appearance"]');
    await page.click('#panel-body [data-act="theme-base"][data-value="light"]');
    assert.equal(await cssVar('--bg'), '#f4f4f6');
    assert.ok(await page.evaluate(() => document.body.classList.contains('theme-light')));
    await page.click('#panel-body [data-act="theme-accent"][data-value="#4d8dff"]');
    assert.equal(await cssVar('--accent'), '#4d8dff');
    await page.fill('#accent-hex', '0A7');
    await page.click('#panel-body [data-act="theme-accent-hex"]');
    assert.equal(await cssVar('--accent'), '#00aa77');
    await page.click('#panel-body [data-act="value-set"][data-key="radius"][data-value="0"]');
    assert.equal(await cssVar('--radius'), '0px');
    await custom('uiScale', '120');
    assert.equal(await cssVar('--ui-scale'), '1.2');
    await custom('uiScale', 'abc');
    assert.match(await page.textContent('#panel-body'), /Ungültiger Wert/);
    await page.click('#panel-body [data-act="custom-cancel"]');
    await page.click('#panel-body [data-act="set"][data-key="font"][data-value="bahnschrift"]');
    assert.match(await cssVar('--font'), /Bahnschrift/);
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-ui-appearance-light.png') });
    const saved = await page.evaluate(() => flux.settings.get());
    assert.equal(saved.themeBase, 'light');
    assert.equal(saved.accent, '#00aa77');
    assert.equal(saved.uiScale, 120);

    // zurück auf dunkel (für die übrigen Screenshots), Größe normal
    await page.click('#panel-body [data-act="theme-reset"]');
    assert.equal(await cssVar('--accent'), '#ff7a3d');
    assert.equal(await cssVar('--ui-scale'), '1');

    // Video öffnen (für Tempo/Zoom)
    await page.evaluate(() => setS({ upscalerEnabled: false }));
    await app.evaluate(({ BrowserWindow }, file) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [file]), path.join(__dirname, 'fixtures/pan.webm'));
    await page.waitForFunction(() => document.querySelector('#video').currentTime > 0.3, null, { timeout: 30000 });
    await page.evaluate(() => { document.querySelector('#video').loop = true; });

    // Geschwindigkeit: eigener Wert
    await page.evaluate(() => openPanel('speed'));
    await custom('speed', '1,37');
    assert.equal(await page.evaluate(() => document.querySelector('#video').playbackRate), 1.37);
    assert.match(await page.textContent('#panel-body'), /✎ 1,37×/);
    await custom('speed', '20');
    assert.equal(await page.evaluate(() => document.querySelector('#video').playbackRate), 16, 'auf 16× begrenzt');
    await page.evaluate(() => setSpeed(1));

    // Upscaler: eigener Faktor
    await page.evaluate(() => { setS({ upscalerAuto: false }); openPanel('upscaler'); });
    await custom('upscaleFactor', '1,7');
    assert.equal(await page.evaluate(() => [S.upscaleFactor, R.upscaleFactor]).then((x) => x.join()), '1.7,1.7');
    await custom('sharpness', '42');
    assert.equal(await page.evaluate(() => S.sharpness), 0.42);

    // Frame-Generierung: eigene Bildrate, eigene Qualität, Render-Auflösung
    await page.evaluate(() => openPanel('framegen'));
    await custom('fpsCap', '75');
    assert.equal(await page.evaluate(() => S.fpsCap), 75);
    await page.click('#panel-body input[name="fgq"][data-value="CUSTOM"]');
    await page.click('#panel-body [data-act="quality-param"][data-key="fineLod"][data-value="1"]');
    await page.click('#panel-body [data-act="quality-param"][data-key="bidirectional"][data-value="true"]');
    assert.deepEqual(await page.evaluate(() => R.customQuality), { fineLod: 1, coarseLod: 5, bidirectional: true, label: 'Eigene' });
    assert.equal(await page.evaluate(() => S.frameGenQuality), 'CUSTOM');
    await custom('renderScale', '80');
    assert.equal(await page.evaluate(() => S.renderScale), 80);
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-ui-framegen.png') });

    // Bild: eigenes Seitenverhältnis und Zoom
    await page.evaluate(() => openPanel('picture'));
    await custom('aspectCustom', '2,39:1');
    assert.deepEqual(await page.evaluate(() => [S.aspect, S.aspectCustom]), ['CUSTOM', 2.39]);
    await custom('zoom', '137');
    assert.equal(await page.evaluate(() => Math.round(zoom.s * 100)), 137);

    // Wiedergabe & Untertitel
    await page.evaluate(() => openPanel('playback'));
    await custom('seekStep', '7');
    assert.equal(await page.evaluate(() => S.seekStep), 7);
    await page.click('#panel-body [data-act="set"][data-key="loopMode"][data-value="one"]');
    assert.equal(await page.evaluate(() => document.querySelector('#video').loop), true);
    await custom('volumeMax', '300');
    assert.equal(await page.evaluate(() => document.querySelector('#volume').max), '300');
    await custom('subSize', '150');
    assert.equal(await cssVar('--sub-scale'), '1.5');
    await page.click('#panel-body [data-act="set"][data-key="subColor"][data-value="#ffe14d"]');
    assert.equal(await cssVar('--sub-color'), '#ffe14d');
    await custom('subDelayMs', '-1,5');
    assert.equal(await page.evaluate(() => S.subDelayMs), 0, 'ms auf 50er-Schritte gerundet');
    await custom('subDelayMs', '-750');
    assert.equal(await page.evaluate(() => S.subDelayMs), -750);
    await custom('audioDelayMs', '120');
    assert.equal(await page.evaluate(() => S.audioDelayMs), 120);
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-ui-playback.png') });

    // Steuerleiste: kompakt, ohne Beschriftung, Ausblendzeit
    await page.evaluate(() => openPanel('appearance'));
    await page.click('#panel-body [data-act="set"][data-key="controlSize"][data-value="compact"]');
    await custom('controlsHide', '5');
    assert.equal(await page.evaluate(() => [document.body.classList.contains('controls-compact'), S.controlsHideMs].join()), 'true,5000');

    // Kleines Fenster: Startseite bleibt komplett erreichbar und zwischen den Leisten, nichts ragt hinaus
    await page.evaluate(() => {
      closePanel();
      closeMedia(); // zurück zur Startseite
      setS({ controlSize: 'normal', recent: Array.from({ length: 15 }, (_, i) => ({ src: 'E:\\videos\\Ordner mit langem Namen\\Aufnahme ' + i + '.mp4', title: 'Aufnahme ' + i, kind: 'file' })) });
      renderStart();
    });
    for (const [w, h, scale] of [[1050, 560, 100], [520, 380, 100], [520, 380, 140]]) {
      await page.evaluate((sc) => setS({ uiScale: sc }), scale);
      await app.evaluate(({ BrowserWindow }, [w, h]) => { const b = BrowserWindow.getAllWindows()[0]; b.setMinimumSize(200, 200); b.setContentSize(w, h); }, [w, h]);
      await page.waitForTimeout(400);
      await page.mouse.move(w / 2, h / 2);
      const m = await page.evaluate(() => {
        const r = (s) => document.querySelector(s).getBoundingClientRect();
        const sc = document.querySelector('.start-scroll');
        sc.scrollTop = 0;
        const first = r('#start h1');
        const top = r('#top').bottom, ctr = r('#controls').top, box = r('.start-scroll');
        sc.scrollTop = 1e6;
        const last = r('#start .hint');
        sc.scrollTop = 0;
        const row = document.querySelector('#controls .btn-row');
        return { firstTop: first.top, firstLeft: first.left, top, ctr, boxTop: box.top, boxBottom: box.bottom, lastBottom: last.bottom,
          ctrlOverflow: Math.max(...[...row.children].filter((e) => e.offsetParent).map((e) => e.getBoundingClientRect().right)) - innerWidth };
      });
      const tag = `${w}×${h} @${scale} %`;
      assert.ok(m.boxTop >= m.top - 1 && m.boxBottom <= m.ctr + 1, `${tag}: Scrollbereich zwischen den Leisten ${JSON.stringify(m)}`);
      assert.ok(m.firstTop >= m.boxTop - 1 && m.firstLeft >= 0, `${tag}: Überschrift sichtbar ${JSON.stringify(m)}`);
      assert.ok(m.lastBottom <= m.boxBottom + 1, `${tag}: Listenende erreichbar ${JSON.stringify(m)}`);
      assert.ok(m.ctrlOverflow <= 1, `${tag}: Steuerleiste passt ins Fenster ${JSON.stringify(m)}`);
    }
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-ui-small.png') });
    assert.deepEqual(errors, []);
  } finally {
    await app.close();
  }
});
