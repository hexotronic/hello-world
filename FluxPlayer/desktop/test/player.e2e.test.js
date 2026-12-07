'use strict';
// Ende-zu-Ende: Player-Funktionen aus der Nutzer-Recherche – Untertitel (Datei daneben + eingebettet, Versatz, zweite Zeile),
// Tonspuren, Kapitel + „Intro überspringen“, A-B, Gehe zu, Bild für Bild, Vorschaubild auf der Zeitleiste,
// Merken je Video, Mausrad/Gedrückthalten, Schlaf-Timer, Wiedergabeliste, Mini-Player, Einstellungs-Suche, Startseite.
// Braucht FFmpeg zum Erzeugen des Testvideos (MKV mit Kapiteln, 2 Tonspuren, Untertitelspur).
// Aufruf: FLUX_ELECTRON=<electron> xvfb-run node --test test/player.e2e.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');

const ELECTRON = process.env.FLUX_ELECTRON;
let _electron;
try { ({ _electron } = require('playwright')); } catch (_) { _electron = null; }

function findFfmpeg() {
  for (const f of [process.env.FLUX_FFMPEG, '/usr/bin/ffmpeg', '/usr/local/bin/ffmpeg']) {
    if (!f) continue;
    try { execFileSync(f, ['-version'], { stdio: 'ignore' }); return f; } catch (_) { /* weiter */ }
  }
  return null;
}

function makeFixture(dir, ff) {
  fs.writeFileSync(path.join(dir, 'chap.txt'), ';FFMETADATA1\n' + [[0, 4000, 'Intro'], [4000, 14000, 'Die Reise beginnt'], [14000, 20000, 'Abspann']]
    .map(([s, e, t]) => `[CHAPTER]\nTIMEBASE=1/1000\nSTART=${s}\nEND=${e}\ntitle=${t}\n`).join(''));
  fs.writeFileSync(path.join(dir, 'en.srt'), '1\n00:00:00,500 --> 00:00:03,000\nHello from the <i>embedded</i> track.\n\n2\n00:00:05,000 --> 00:00:09,000\nSecond English line.\n');
  // Windows-1252 mit Umlauten (alte deutsche .srt) – muss richtig dekodiert werden
  fs.writeFileSync(path.join(dir, 'Mein Film (2024).de.srt'), Buffer.from('1\r\n00:00:00,500 --> 00:00:03,500\r\nHallo, das ist <b>Deutsch</b> mit Umlauten: \xe4\xf6\xfc\xdf\r\n\r\n2\r\n00:00:05,000 --> 00:00:09,000\r\nZweite deutsche Zeile.\r\n', 'latin1'));
  const out = path.join(dir, 'Mein Film (2024).mkv');
  execFileSync(ff, ['-hide_banner', '-loglevel', 'error', '-y',
    '-f', 'lavfi', '-i', 'testsrc2=size=320x180:rate=25:duration=20', '-f', 'lavfi', '-i', 'sine=f=440:duration=20', '-f', 'lavfi', '-i', 'sine=f=660:duration=20',
    '-i', path.join(dir, 'en.srt'), '-i', path.join(dir, 'chap.txt'),
    '-map', '0:v', '-map', '1:a', '-map', '2:a', '-map', '3:s', '-map_metadata', '4', '-map_chapters', '4',
    '-c:v', 'libx264', '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-b:a', '64k', '-c:s', 'srt',
    '-metadata:s:a:0', 'language=eng', '-metadata:s:a:0', 'title=Original', '-metadata:s:a:1', 'language=ger', '-metadata:s:a:1', 'title=Synchro',
    '-metadata:s:s:0', 'language=eng', out]);
  fs.copyFileSync(out, path.join(dir, 'Noch ein Film.mkv')); // im Ordner danach -> Wiedergabeliste
  return out;
}

test('Player-Funktionen (Untertitel, Tonspuren, Kapitel, Bedienung)', { timeout: 300000 }, async (t) => {
  if (!ELECTRON || !_electron || !fs.existsSync(ELECTRON)) return t.skip('FLUX_ELECTRON nicht gesetzt');
  const ff = findFfmpeg();
  if (!ff) return t.skip('FFmpeg nicht gefunden');
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-player-'));
  const userData = path.join(work, 'user');
  const media = path.join(work, 'media');
  fs.mkdirSync(media);
  const film = makeFixture(media, ff);
  const app = await _electron.launch({
    executablePath: ELECTRON,
    args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist', process.env.FLUX_APP_DIR || path.join(__dirname, '..')],
    env: { ...process.env, FLUX_USER_DATA: userData, FLUX_FFMPEG: ff, FLUX_FFPROBE: process.env.FLUX_FFPROBE || path.join(path.dirname(ff), 'ffprobe') }
  });
  try {
    const page = await app.firstWindow();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e)));
    await page.waitForSelector('#start:not([hidden])');
    await page.waitForFunction(() => typeof setS === 'function' && typeof initPlayerUi === 'function');
    await page.setViewportSize({ width: 1280, height: 760 }).catch(() => {});
    await page.evaluate(() => setS({ upscalerEnabled: false, frameGenMode: 'OFF' })); // SwiftShader: schlank halten
    const ev = (fn, arg) => page.evaluate(fn, arg);
    const waitFor = async (fn, arg, ms = 20000) => {
      try { await page.waitForFunction(fn, arg, { timeout: ms }); } catch (e) {
        console.log('Zustand', await page.evaluate(() => ({ title: current && current.title, t: V.currentTime, paused: V.paused, chapters: chapters.length, subs: subList.map((x) => x.id), subSel, cues: cues.length, err: $('#error').hidden ? '' : $('#error').textContent, panel })).catch(() => null));
        throw e;
      }
    };

    // ---- Öffnen: Kapitel, Untertitel (Datei daneben automatisch, Deutsch zuerst), Tonspuren
    await app.evaluate(({ BrowserWindow }, f) => BrowserWindow.getAllWindows()[0].webContents.send('open-files', [f]), film);
    await waitFor(() => current && chapters.length === 3 && subList.length === 2 && subSel && cues.length === 2, null, 60000);
    await ev(() => { V.pause(); V.currentTime = 1; });
    await waitFor(() => /Deutsch mit Umlauten: äöüß/.test(document.querySelector('#subs').textContent));
    assert.equal(await page.innerHTML('#subs b'), 'Deutsch', 'Fett aus der SRT bleibt erhalten');
    const st = await ev(() => ({ subs: subList.map((x) => x.kind + ':' + x.label), audio: audioTracks().map((a) => a.label.name + (a.on ? '*' : '')), playlist: playlist.length, title: $('#title-sub').textContent }));
    console.log('geöffnet', st);
    assert.deepEqual(st.subs, ['file:Deutsch · SRT', 'embedded:Englisch · eingebettet']);
    assert.deepEqual(st.audio, ['Englisch – Original*', 'Deutsch – Synchro']);
    assert.equal(st.playlist, 2, 'Ordner als Liste');
    assert.match(st.title, /1 von 2 · 180p · Intro/);

    // ---- Eingebettete Untertitel (FFmpeg) + zweite Zeile oben
    await ev(() => selectSub('e:3'));
    await waitFor(() => /Hello from the embedded track/.test(document.querySelector('#subs').textContent), null, 30000);
    assert.equal(await page.innerHTML('#subs i'), 'embedded');
    await ev(() => selectSub(subList[0].id, 2));
    await waitFor(() => /Deutsch/.test(document.querySelector('#subs2').textContent));
    // Versatz per Taste (X = +0,1 s) wird für dieses Video gemerkt
    await page.mouse.move(640, 300);
    await page.keyboard.press('x');
    await page.keyboard.press('x');
    assert.equal(await ev(() => S.subDelayMs), 200);
    // „Nächste Zeile jetzt“: bei t=1 die Zeile ab 5 s zeigen -> Versatz −4 s (gerundet)
    await ev(() => onActionExtra('sub-step', { dir: '1' }));
    const dl = await ev(() => S.subDelayMs);
    assert.ok(Math.abs(dl + 4000) <= 60, 'Versatz ≈ −4 s: ' + dl);
    await waitFor(() => /Second English line/.test(document.querySelector('#subs').textContent));
    await ev(() => setSubDelay(0));

    // ---- Tonspur wechseln (Taste A) und merken
    await page.keyboard.press('a');
    const aud = await ev(() => ({ on: audioTracks().map((a) => a.on), native: V.audioTracks ? [...Array(V.audioTracks.length)].map((_, i) => V.audioTracks[i].enabled) : null, fs: fileState().audio }));
    console.log('Tonspur', aud);
    assert.deepEqual(aud.on, [false, true]);
    assert.equal(aud.fs, 1);

    // ---- Kapitel: Strg+→ springt ins nächste Kapitel, Intro-Knopf, Kapitelmarken
    await ev(() => { V.currentTime = 0.5; });
    await waitFor(() => !document.querySelector('#skip-btn').hidden && /Intro überspringen/.test(document.querySelector('#skip-btn').textContent));
    assert.equal(await ev(() => document.querySelectorAll('.sb-marks i').length), 2);
    await page.click('#skip-btn');
    await waitFor(() => V.currentTime >= 4 && V.currentTime < 5);
    await page.keyboard.press('Control+ArrowRight');
    await waitFor(() => V.currentTime >= 14 && V.currentTime < 15);
    await waitFor(() => /Nächstes Video/.test(document.querySelector('#skip-btn').textContent) && $('#chapter-name').textContent === 'Abspann');
    await page.keyboard.press('Control+ArrowLeft');
    await waitFor(() => V.currentTime >= 4 && V.currentTime < 5);

    // ---- Gehe zu (Strg+G), Prozent-Sprung, Bild für Bild, Pos1/Ende
    await page.keyboard.press('Control+g');
    await page.waitForSelector('#goto-input');
    await page.fill('#goto-input', '0:12,5');
    await page.press('#goto-input', 'Enter');
    await waitFor(() => Math.abs(V.currentTime - 12.5) < 0.05 && !panel);
    await page.keyboard.press('5');
    await waitFor(() => Math.abs(V.currentTime - 10) < 0.05);
    const t0 = await ev(() => V.currentTime);
    await page.keyboard.press('.');
    await waitFor((a) => Math.abs(V.currentTime - (a + 0.04)) < 0.002 && V.paused, t0);
    await page.keyboard.press(',');
    await waitFor((a) => Math.abs(V.currentTime - a) < 0.002, t0);

    // ---- A-B-Wiederholung (Taste L zweimal)
    await ev(() => { V.currentTime = 6; });
    await page.keyboard.press('l');
    await ev(() => { V.currentTime = 7; });
    await page.keyboard.press('l');
    assert.deepEqual(await ev(() => [ab.a, ab.b]), [6, 7]);
    await ev(() => { V.currentTime = 6.8; V.play(); });
    await waitFor(() => V.currentTime > 6.95 || V.currentTime < 6.5, null, 10000);
    await page.waitForTimeout(600);
    const tAB = await ev(() => V.currentTime);
    assert.ok(tAB >= 6 && tAB < 7.3, 'bleibt im Abschnitt A-B: ' + tAB);
    await page.keyboard.press('l');
    assert.deepEqual(await ev(() => [ab.a, ab.b]), [null, null]);

    // ---- Gedrückt halten = 2×, Mausrad = Lautstärke
    await ev(() => { V.currentTime = 2; V.play(); });
    await waitFor(() => !V.paused && V.currentTime > 2.05);
    await page.mouse.move(640, 300);
    await page.mouse.down();
    await waitFor(() => V.playbackRate === 2, null, 3000);
    await page.mouse.up();
    await waitFor(() => V.playbackRate === 1, null, 3000);
    assert.equal(await ev(() => V.paused), false, 'Loslassen nach dem Halten pausiert nicht');
    // Mausrad allein zoomt, Strg+Rad = Lautstärke
    const vol0 = await ev(() => S.volume);
    await page.mouse.wheel(0, -120);
    await waitFor(() => zoom.s > 1.05, null, 3000);
    assert.equal(await ev(() => S.volume), vol0, 'Rad ohne Strg ändert die Lautstärke nicht');
    await page.keyboard.down('Control');
    await page.mouse.wheel(0, -120);
    await page.keyboard.up('Control');
    await waitFor((v) => S.volume > v, vol0, 3000);
    await page.keyboard.press('z');

    // ---- Vorschaubild über der Zeitleiste
    await ev(() => { V.pause(); showControls(); });
    const sb = await ev(() => { const r = $('#seekbar').getBoundingClientRect(); return { x: r.left, y: r.top + r.height / 2, w: r.width }; });
    await page.mouse.move(sb.x + sb.w * 0.3, sb.y);
    await page.mouse.move(sb.x + sb.w * 0.31, sb.y);
    await waitFor(() => !$('#seek-pop').hidden && !$('#seek-pop').classList.contains('no-thumb') && $('#seek-pop .sp-chap').textContent === 'Die Reise beginnt');
    await waitFor(() => { const d = $('#seek-thumb').getContext('2d').getImageData(0, 0, 40, 40).data; let s = 0; for (let i = 0; i < d.length; i += 4) s += d[i] + d[i + 1] + d[i + 2]; return s > 0; }, null, 10000);
    await page.mouse.move(640, 300);

    // ---- Schlaf-Timer, Infos, Tastenkürzel, Schnellmenü per Rechtsklick
    await ev(() => onActionExtra('sleep', { min: '30' }));
    assert.match(await page.textContent('#sleep-badge'), /noch 30 min/);
    await ev(() => onActionExtra('sleep', { min: '0' }));
    assert.equal(await ev(() => $('#sleep-badge').hidden), true);
    await page.mouse.click(640, 300, { button: 'right' });
    await waitFor(() => panel === 'menu' && document.querySelectorAll('#panel-body .tile').length >= 12);
    await page.click('#panel-body .tile[data-panel="chapters"]');
    await waitFor(() => panel === 'chapters' && !$('#panel-back').hidden);
    await page.click('#panel-back');
    await waitFor(() => panel === 'menu');
    await page.keyboard.press('Escape');
    await page.keyboard.press('?');
    await waitFor(() => panel === 'keys' && /Kapitel/.test($('#panel-body').textContent));
    await ev(() => openPanel('info'));
    assert.match(await page.textContent('#panel-body'), /H264[\s\S]*Englisch – Original[\s\S]*Kapitel3/);
    await ev(() => closePanel());

    // ---- Einstellungs-Dialog: Suche springt in die Kategorie
    await page.keyboard.press('Control+,');
    await page.waitForSelector('#panel.wide');
    await page.fill('#settings-search', 'nachtmodus');
    await page.click('#pn-list [data-act="settings-hit"]');
    await waitFor(() => panel === 'audio' && !!document.querySelector('#panel-body .flash'));
    await page.fill('#settings-search', '');
    await ev(() => closePanel());

    // ---- Wiedergabeliste: nächstes Video, gemerkter Zustand je Datei
    await page.keyboard.press('n');
    await waitFor(() => index === 1 && current.title === 'Noch ein Film' && chapters.length === 3, null, 30000);
    // Eigene (leere) Merkwerte: keine Datei daneben, Ton Englisch (bevorzugte Sprache) -> keine Untertitel, Tonspur 1
    await waitFor(() => subList.length === 1, null, 30000);
    await page.waitForTimeout(500);
    assert.equal(await ev(() => subSel), '');
    assert.deepEqual(await ev(() => audioTracks().map((a) => a.on)), [true, false]);
    await page.keyboard.press('p'); // > 5 s? nein -> vorheriges Video
    await waitFor(() => index === 0 && chapters.length === 3 && subList.length === 2, null, 30000);
    // Zurück bei Film 1: eingebetteter Untertitel, zweite Zeile und Tonspur 2 wieder da
    await waitFor(() => subSel === 'e:3' && cues2.length === 2 && audioTracks()[1].on, null, 30000);

    // ---- Mini-Player
    const big = await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].getBounds());
    await page.keyboard.press('Control+m');
    await waitFor(() => document.body.classList.contains('mini'));
    const mini = await app.evaluate(({ BrowserWindow }) => { const w = BrowserWindow.getAllWindows()[0]; return { ...w.getContentBounds(), top: w.isAlwaysOnTop() }; });
    assert.ok(mini.width <= 480 && mini.top, 'klein und im Vordergrund ' + JSON.stringify(mini));
    await page.keyboard.press('Escape');
    await waitFor(() => !document.body.classList.contains('mini'));
    const back = await app.evaluate(({ BrowserWindow }) => { const w = BrowserWindow.getAllWindows()[0]; return { ...w.getBounds(), top: w.isAlwaysOnTop() }; });
    assert.deepEqual([back.width, back.height, back.top], [big.width, big.height, false]);

    // ---- Startseite: Verlauf mit Merkwerten, Eintrag entfernen
    await page.keyboard.press('Control+w');
    await page.waitForSelector('#start:not([hidden])');
    assert.equal(await ev(() => document.body.classList.contains('library')), true);
    assert.deepEqual(await ev(() => [...document.querySelectorAll('#recent .row .name')].map((e) => e.textContent)), ['Mein Film (2024)', 'Noch ein Film']);
    await ev(() => onActionExtra('recent-remove', { i: '1' }));
    assert.deepEqual(await ev(() => S.recent.map((r) => r.title)), ['Mein Film (2024)']);
    const saved = await ev(() => flux.settings.get());
    assert.deepEqual([saved.fileState[film].sub, saved.fileState[film].audio, saved.fileState[film].dur], ['e:3', 1, 20]);
    assert.deepEqual(errors, []);
  } finally {
    await app.close();
  }
});
