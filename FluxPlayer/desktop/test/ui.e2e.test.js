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

    // Einstellungen (großer Dialog mit Kategorien) über die Startseite öffnen -> Darstellung
    await page.click('#start .lib-nav [data-act="settings"]');
    await page.waitForSelector('#panel.wide #pn-list .pn-item[data-cat="appearance"]');
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-ui-settings.png') });
    await page.click('#pn-list .pn-item[data-cat="appearance"]');
    await page.waitForSelector('#pn-list .pn-item.on[data-cat="appearance"]');
    // Suche in den Einstellungen
    await page.fill('#settings-search', 'akzent');
    await page.waitForSelector('#pn-list [data-act="settings-hit"]');
    assert.match(await page.textContent('#pn-list'), /Akzentfarbe/);
    await page.fill('#settings-search', '');
    await page.waitForSelector('#pn-list .pn-item[data-cat="playback"]');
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

    // Wiedergabe, Untertitel, Ton (Kategorien im Einstellungs-Dialog)
    await page.evaluate(() => openSettings('playback'));
    await custom('seekStep', '7');
    assert.equal(await page.evaluate(() => S.seekStep), 7);
    await page.click('#panel-body [data-act="set"][data-key="loopMode"][data-value="one"]');
    assert.equal(await page.evaluate(() => document.querySelector('#video').loop), true);
    await page.click('#pn-list .pn-item[data-cat="audio"]');
    await custom('volumeMax', '300');
    assert.equal(await page.evaluate(() => document.querySelector('#volume').max), '300');
    // Ton-Versatz: allgemein (kein Gerät erkannt), je Gerät gemerkt, negativ = Bild verzögern
    await page.evaluate(() => { audioOut = { key: '', label: '' }; renderPanel(); });
    await custom('audioDelayMs', '120');
    assert.equal(await page.evaluate(() => S.audioDelayMs), 120);
    await page.evaluate(() => { audioOut = { key: 'Kopfhörer (Test-Buds)', label: 'Kopfhörer (Test-Buds)' }; onAudioOutChanged(audioOut); });
    assert.match(await page.textContent('#panel-body'), /Ausgabegerät: Kopfhörer \(Test-Buds\)/);
    await custom('audioDelayMs', '-220');
    assert.deepEqual(await page.evaluate(() => [S.audioDelays['Kopfhörer (Test-Buds)'], S.audioDelayMs, currentAudioDelay()]), [-220, 120, -220]);
    await page.evaluate(() => markDirty());
    await page.waitForFunction(() => R && Math.abs(R.videoDelay - 0.22 * (V.playbackRate || 1)) < 1e-6, null, { timeout: 5000 });
    await page.evaluate(() => { audioOut = { key: 'Lautsprecher (Test)', label: 'Lautsprecher (Test)' }; onAudioOutChanged(audioOut); markDirty(); });
    assert.equal(await page.evaluate(() => currentAudioDelay()), 120, 'anderes Gerät: allgemeiner Wert');
    await page.waitForFunction(() => R.videoDelay === 0, null, { timeout: 5000 });
    await page.evaluate(() => { audioOut = { key: 'Kopfhörer (Test-Buds)', label: 'Kopfhörer (Test-Buds)' }; onAudioOutChanged(audioOut); });
    assert.equal(await page.evaluate(() => currentAudioDelay()), -220, 'zurück am Kopfhörer: gemerkter Wert');
    await page.click('#panel-body [data-act="av-test"]');
    assert.ok(await page.$('#av-dot'), 'Testsignal sichtbar');
    await page.waitForFunction(() => document.querySelector('#av-dot.on'), null, { timeout: 5000 }); // blitzt
    await page.evaluate(() => document.querySelector('#av-dot').scrollIntoView());
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-ui-avtest.png') });
    await page.click('#panel-body [data-act="av-test"]');
    assert.equal(await page.$('#av-dot'), null);
    await page.click('#panel-body [data-act="av-delay-reset"]');
    assert.deepEqual(await page.evaluate(() => [Object.keys(S.audioDelays), currentAudioDelay()]), [[], 120]);
    // Dialog verstärken
    await page.click('#panel-body [data-act="set"][data-key="dialog"][data-value="strong"]');
    assert.deepEqual(await page.evaluate(() => [S.dialog, dialogFx && dialogFx.level]), ['strong', 'strong']);
    await page.click('#panel-body [data-act="set"][data-key="dialog"][data-value="off"]');
    assert.deepEqual(await page.evaluate(() => [S.dialog, dialogFx && dialogFx.level]), ['off', 'off']);
    await page.click('#panel-body [data-act="eq-preset"][data-id="voice"]');
    assert.deepEqual(await page.evaluate(() => [S.eqOn, S.eqPreset, S.eqGains[6]]), [true, 'voice', 5]);
    await page.click('#pn-list .pn-item[data-cat="subs"]');
    await custom('subSize', '150');
    assert.equal(await cssVar('--sub-scale'), '1.5');
    await page.click('#panel-body [data-act="set"][data-key="subColor"][data-value="#ffe14d"]');
    assert.equal(await cssVar('--sub-color'), '#ffe14d');
    await custom('subDelayMs', '-1,5');
    assert.equal(await page.evaluate(() => S.subDelayMs), 0, 'ms auf 50er-Schritte gerundet');
    await custom('subDelayMs', '-750');
    assert.equal(await page.evaluate(() => S.subDelayMs), -750);
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-ui-playback.png') });

    // Steuerleiste: kompakt (Darstellung), Ausblendzeit und Mausrad (Bedienung)
    await page.click('#pn-list .pn-item[data-cat="appearance"]');
    await page.click('#panel-body [data-act="set"][data-key="controlSize"][data-value="compact"]');
    await page.click('#pn-list .pn-item[data-cat="controls"]');
    await custom('controlsHide', '5');
    await page.click('#panel-body [data-act="set"][data-key="wheelAction"][data-value="seek"]');
    assert.equal(await page.evaluate(() => S.wheelAction), 'seek');
    assert.equal(await page.evaluate(() => [document.body.classList.contains('controls-compact'), S.controlsHideMs].join()), 'true,5000');

    // Kleines Fenster: Steuerleiste passt (mit Video), Startseite bleibt komplett erreichbar
    await page.evaluate(() => { closePanel(); setS({ controlSize: 'normal', wheelAction: 'volume' }); });
    const sizes = [[1050, 560, 100], [520, 380, 100], [520, 380, 140]];
    const resize = async ([w, h, scale]) => {
      await page.evaluate((sc) => setS({ uiScale: sc }), scale);
      await app.evaluate(({ BrowserWindow }, [w, h]) => { const b = BrowserWindow.getAllWindows()[0]; b.setMinimumSize(200, 200); b.setContentSize(w, h); }, [w, h]);
      await page.waitForTimeout(400);
      await page.mouse.move(w / 2, h / 2);
      await page.mouse.move(w / 2 + 5, h / 2 + 5);
    };
    for (const sz of sizes) {
      await resize(sz);
      const m = await page.evaluate(() => {
        const row = document.querySelector('#controls .btn-row');
        const vis = [...row.children].filter((e) => e.offsetParent);
        return { overflow: Math.max(...vis.map((e) => e.getBoundingClientRect().right)) - innerWidth, play: !!document.querySelector('#play').offsetParent };
      });
      assert.ok(m.overflow <= 1 && m.play, `${sz.join('/')}: Steuerleiste passt ins Fenster ${JSON.stringify(m)}`);
    }
    await page.evaluate(() => {
      closeMedia(); // zurück zur Startseite
      setS({ recent: Array.from({ length: 15 }, (_, i) => ({ src: 'E:\\videos\\Ordner mit langem Namen\\Aufnahme ' + i + '.mp4', title: 'Aufnahme ' + i, kind: 'file' })) });
      renderStart();
    });
    for (const sz of sizes) {
      await resize(sz);
      const m = await page.evaluate(() => {
        const r = (s) => document.querySelector(s).getBoundingClientRect();
        const sc = document.querySelector('.start-scroll');
        sc.scrollTop = 0;
        const first = r('#start h1');
        const box = r('.start-scroll');
        sc.scrollTop = 1e6;
        const last = r('#start .hint');
        sc.scrollTop = 0;
        const nav = r('#start .lib-nav');
        return { firstTop: first.top, firstLeft: first.left, boxTop: box.top, boxBottom: box.bottom, lastBottom: last.bottom, h: innerHeight, w: innerWidth, navRight: nav.right, ctrl: !!document.querySelector('#controls').offsetParent && getComputedStyle(document.querySelector('#controls')).visibility !== 'hidden' };
      });
      const tag = `${sz[0]}×${sz[1]} @${sz[2]} %`;
      assert.ok(m.boxTop >= -1 && m.boxBottom <= m.h + 1, `${tag}: Scrollbereich im Fenster ${JSON.stringify(m)}`);
      assert.ok(m.firstTop >= m.boxTop - 1 && m.firstLeft >= m.navRight - 1, `${tag}: Überschrift sichtbar ${JSON.stringify(m)}`);
      assert.ok(m.lastBottom <= m.boxBottom + 1, `${tag}: Listenende erreichbar ${JSON.stringify(m)}`);
      assert.ok(!m.ctrl, `${tag}: keine Steuerleiste auf der Startseite`);
    }
    await page.screenshot({ path: path.join(os.tmpdir(), 'flux-ui-small.png') });
    assert.deepEqual(errors, []);
  } finally {
    await app.close();
  }
});
