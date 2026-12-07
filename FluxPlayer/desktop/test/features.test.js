'use strict';
// Player-Bausteine: Zeiteingabe, Untertitel, Kapitel, Sprachen, Equalizer, Wiedergabeliste, Suche, Bibliothek
// sowie die Zusatzfunktionen im Hauptprozess (Untertitel neben dem Video, Ordner, Vorschaubilder, Fenster).
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const F = require('../src/renderer/player/features');
const X = require('../src/main/player-extras');

test('Gehe zu: Zeiteingaben', () => {
  const ctx = { duration: 7200, current: 600 };
  assert.equal(F.parseClock('1:23:45', ctx), 5025);
  assert.equal(F.parseClock('23:45', ctx), 1425);
  assert.equal(F.parseClock('90', ctx), 90);
  assert.equal(F.parseClock('1,5', ctx), 1.5);
  assert.equal(F.parseClock('1h20m', ctx), 4800);
  assert.equal(F.parseClock('5m', ctx), 300);
  assert.equal(F.parseClock('45%', ctx), 3240);
  assert.equal(F.parseClock('+30', ctx), 630);
  assert.equal(F.parseClock('-1:00', ctx), 540);
  assert.equal(F.parseClock('-20:00', ctx), 0, 'nicht vor den Anfang');
  assert.equal(F.parseClock('5:00:00', ctx), 7200, 'nicht hinter das Ende');
  assert.equal(F.parseClock('abc', ctx), null);
  assert.equal(F.parseClock('', ctx), null);
  assert.equal(F.parseClock('50%', {}), null, 'Prozent nur mit bekannter Dauer');
  assert.equal(F.fmtClock(3725), '1:02:05');
  assert.equal(F.fmtClock(65), '1:05');
});

test('Untertitel: SRT mit Kursiv, oben und Windows-Zeilenenden', () => {
  const srt = '1\r\n00:00:01,000 --> 00:00:03,500\r\n<i>Hallo</i> <script>x</script>\r\nWelt\r\n\r\n2\r\n00:00:03,000 --> 00:00:05,000\r\n{\\an8}Oben\r\n\r\n3\r\n00:00:10,000 --> 00:00:11,000\r\n<font color="#ff0">Gelb</font>\r\n';
  const c = F.parseSubtitles(srt, 'srt');
  assert.equal(c.length, 3);
  assert.deepEqual([c[0].start, c[0].end], [1, 3.5]);
  assert.equal(c[0].html, '<i>Hallo</i> &lt;script&gt;x&lt;/script&gt;<br>Welt');
  assert.equal(c[1].top, true);
  assert.equal(c[1].text, 'Oben');
  assert.equal(c[2].html, 'Gelb');
  // überlappend: bei 3,2 s beide Zeilen
  assert.deepEqual(F.activeCues(c, 3.2).map((x) => x.text), ['Hallo x\nWelt', 'Oben']);
  assert.deepEqual(F.activeCues(c, 7), []);
  assert.equal(F.balanceTags('<i>offen'), '<i>offen</i>');
});

test('Untertitel: WebVTT mit Position', () => {
  const vtt = 'WEBVTT\n\n00:01.000 --> 00:02.000 line:5%\nOben\n\n00:00:03.000 --> 00:00:04.250\n<b>Fett</b>\n';
  const c = F.parseSubtitles(vtt, 'vtt');
  assert.equal(c.length, 2);
  assert.equal(c[0].top, true);
  assert.equal(c[1].end, 4.25);
  assert.equal(c[1].html, '<b>Fett</b>');
});

test('Untertitel: ASS mit Stilen, Formatierung und Zeichnungen', () => {
  const ass = `[Script Info]
Title: Test

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Default,Arial,20,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,2,2,10,10,10,1
Style: Sign,Arial,20,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,2,8,10,10,10,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
Dialogue: 0,0:00:01.00,0:00:02.50,Default,,0,0,0,,{\\i1}Hallo, Welt{\\i0}\\Nzweite Zeile
Dialogue: 0,0:00:03.00,0:00:04.00,Sign,,0,0,0,,Schild oben
Dialogue: 0,0:00:05.00,0:00:06.00,Default,,0,0,0,,{\\an8}Auch oben
Dialogue: 0,0:00:07.00,0:00:08.00,Default,,0,0,0,,{\\p1}m 0 0 l 100 0 100 100{\\p0}
`;
  const c = F.parseSubtitles(ass);
  assert.equal(c.length, 3, 'Zeichnung übersprungen');
  assert.equal(c[0].text, 'Hallo, Welt\nzweite Zeile', 'Komma im Text bleibt');
  assert.equal(c[0].html, '<i>Hallo, Welt<br>zweite Zeile</i>');
  assert.equal(c[0].end, 2.5);
  assert.equal(c[0].top, false);
  assert.equal(c[1].top, true, 'Stil mit Ausrichtung 8');
  assert.equal(c[2].top, true, '{\\an8}');
});

test('Untertitel: Versatz bis zur nächsten Zeile', () => {
  const c = F.parseSubtitles('1\n00:00:10,000 --> 00:00:12,000\nA\n\n2\n00:00:20,000 --> 00:00:22,000\nB\n', 'srt');
  assert.equal(F.shiftToNeighbour(c, 15, 1), -5, 'nächste Zeile jetzt zeigen');
  assert.equal(F.shiftToNeighbour(c, 21, -1), 11, 'vorige Zeile jetzt zeigen');
});

test('Kapitel und Überspringen', () => {
  const ch = [{ start: 0, end: 90, title: 'Intro' }, { start: 90, end: 1300, title: 'Teil 1' }, { start: 1300, end: 1400, title: 'Abspann' }];
  assert.equal(F.chapterAt(ch, 30), 0);
  assert.equal(F.chapterAt(ch, 90), 1);
  assert.equal(F.chapterAt(ch, 1350), 2);
  assert.equal(F.chapterAt([], 5), -1);
  assert.equal(F.skipKind('Intro'), 'intro');
  assert.equal(F.skipKind('Opening'), 'intro');
  assert.equal(F.skipKind('OP'), 'intro');
  assert.equal(F.skipKind('Previously on'), 'intro');
  assert.equal(F.skipKind('Ending Credits'), 'credits');
  assert.equal(F.skipKind('Abspann'), 'credits');
  assert.equal(F.skipKind('ED'), 'credits');
  assert.equal(F.skipKind('Kapitel 3'), null);
  assert.equal(F.skipKind('Operation'), null, 'kein Fehlalarm bei „Op…“');
});

test('Sprachen und Spurwahl', () => {
  assert.equal(F.normLang('ger'), 'de');
  assert.equal(F.normLang('Deutsch'), 'de');
  assert.equal(F.normLang('en-US'), 'en');
  assert.equal(F.normLang('und'), '');
  assert.equal(F.langName('jpn'), 'Japanisch');
  const subs = [{ lang: 'eng' }, { lang: 'ger', forced: true }, { lang: 'ger' }, { lang: 'fre', default: true }];
  assert.equal(F.pickTrack(subs, 'de,en'), 2, 'Deutsch, aber nicht die erzwungenen');
  assert.equal(F.pickTrack(subs, 'de,en', { forced: true }), 1);
  assert.equal(F.pickTrack([{ lang: 'jpn' }, { lang: 'eng' }], 'de,en'), 1);
  assert.equal(F.pickTrack([{ lang: 'jpn' }], 'de,en'), -1);
  assert.equal(F.pickTrack([{ lang: 'jpn' }, { lang: 'kor', default: true }], 'de', { anyLang: true }), 1);
});

test('Equalizer und Lautstärke angleichen', () => {
  assert.equal(F.EQ_BANDS.length, 10);
  for (const p of Object.values(F.EQ_PRESETS)) assert.equal(p.g.length, 10);
  assert.deepEqual(F.eqGains([3, 'x', 40]), [3, 0, 12, 0, 0, 0, 0, 0, 0, 0]);
  assert.equal(F.eqLabel(16000), '16k');
  // leise Quelle: Verstärkung steigt langsam, laute Quelle: sinkt schnell
  let g = 1;
  for (let i = 0; i < 10; i++) g = F.agcGain(g, -32, 0.1);
  assert.ok(g > 1 && g < 2, 'nach 1 s noch nicht voll hochgeregelt: ' + g);
  let h = 1;
  for (let i = 0; i < 10; i++) h = F.agcGain(h, -8, 0.1);
  assert.ok(h < 0.4, 'laut wird schnell leiser: ' + h);
  assert.equal(F.agcGain(1.7, -70, 0.1), 1.7, 'Stille ändert nichts');
});

test('Wiedergabeliste: weiter, zurück, Zufall, Wiederholen', () => {
  assert.equal(F.nextIndex(5, 2), 3);
  assert.equal(F.nextIndex(5, 4), -1);
  assert.equal(F.nextIndex(5, 4, { loop: true }), 0);
  assert.equal(F.nextIndex(5, 0, { dir: -1 }), -1);
  assert.equal(F.nextIndex(5, 0, { dir: -1, loop: true }), 4);
  const seen = new Set([0]);
  let cur = 0;
  for (let i = 0; i < 4; i++) { cur = F.nextIndex(5, cur, { shuffle: true, played: [...seen], rand: () => 0.6 }); assert.ok(!seen.has(cur)); seen.add(cur); }
  assert.equal(F.nextIndex(5, cur, { shuffle: true, played: [...seen] }), -1, 'alle gespielt');
  assert.notEqual(F.nextIndex(5, cur, { shuffle: true, played: [...seen], loop: true }), -1);
  assert.equal(F.nextIndex(0, 0), -1);
});

test('Titel für die Untertitel-Suche und „Weiterschauen“', () => {
  assert.equal(F.cleanTitle('Der.Film.2019.German.DL.1080p.BluRay.x264-GRP.mkv'), 'Der Film 2019');
  assert.equal(F.cleanTitle('Serie.S01E02.Titel.720p.WEB-DL.mkv'), 'Serie S01E02 Titel');
  assert.equal(F.cleanTitle('[Gruppe] Anime - 05 (1080p).mkv'), 'Anime - 05');
  assert.equal(F.cleanTitle('Urlaub 2023'), 'Urlaub 2023');
  const recent = [{ src: 'a', title: 'A' }, { src: 'b', title: 'B' }, { src: 'c', title: 'C' }, { src: 'd', title: 'D' }];
  const list = F.continueList(recent, { a: 100, b: 50, d: 30 }, { a: { dur: 400 } }, { b: 1 });
  assert.deepEqual(list.map((x) => x.src), ['a', 'd'], 'fertig gesehene und nicht angefangene fehlen');
  assert.equal(list[0].frac, 0.25);
  assert.equal(list[0].left, 300);
  assert.equal(list[1].frac, 0, 'ohne Dauer kein Fortschritt');
  assert.deepEqual(Object.keys(F.pruneMap({ a: 1, b: 2, c: 3 }, 2)), ['b', 'c']);
});

test('Einstellungen durchsuchen und Tastenkürzel', () => {
  const r = F.searchSettings('untertitel grösse'.replace('ö', 'ö'));
  assert.ok(r.length >= 1);
  assert.equal(F.searchSettings('equalizer')[0].cat, 'audio');
  assert.equal(F.searchSettings('rtx')[0].cat, 'upscaler');
  assert.equal(F.searchSettings('mausrad')[0].cat, 'controls');
  assert.equal(F.searchSettings('groesse')[0].title, 'Größe', 'Umlaute auch umschrieben');
  assert.deepEqual(F.searchSettings('   '), []);
  for (const [cat] of F.SETTINGS_INDEX) assert.ok(F.SETTINGS_CATS.some((c) => c[0] === cat), cat);
  assert.ok(F.SHORTCUTS.length > 25);
});

test('Hauptprozess: Untertitel neben dem Video finden und lesen', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-subs-'));
  const video = path.join(dir, 'Mein Film (2020).mkv');
  fs.writeFileSync(video, '');
  fs.writeFileSync(path.join(dir, 'Mein Film (2020).en.srt'), '1\n00:00:01,000 --> 00:00:02,000\nHello\n');
  fs.writeFileSync(path.join(dir, 'Mein Film (2020).de.srt'), Buffer.from('1\n00:00:01,000 --> 00:00:02,000\nGr\xfc\xdfe\n', 'latin1'));
  fs.writeFileSync(path.join(dir, 'Mein Film (2020).German.forced.ass'), '[Script Info]\n');
  fs.writeFileSync(path.join(dir, 'Anderer Film.srt'), 'x');
  fs.mkdirSync(path.join(dir, 'Subs'));
  fs.writeFileSync(path.join(dir, 'Subs', 'Mein Film (2020).fr.vtt'), 'WEBVTT\n');
  const subs = X.findSubtitles(video);
  assert.deepEqual(subs.map((s) => s.name), ['Mein Film (2020).de.srt', 'Mein Film (2020).en.srt', 'Mein Film (2020).fr.vtt', 'Mein Film (2020).German.forced.ass']);
  assert.equal(subs[0].label, 'Deutsch · SRT');
  assert.equal(subs[3].forced, true);
  assert.match(subs[3].label, /Deutsch \(erzwungen\)/);
  // Windows-1252 (alte deutsche .srt) wird erkannt
  assert.match(X.readSubtitle(subs[0].path).text, /Grüße/);
  // UTF-16 mit BOM
  const u16 = path.join(dir, 'u16.srt');
  fs.writeFileSync(u16, Buffer.concat([Buffer.from([0xff, 0xfe]), Buffer.from('Ä', 'utf16le')]));
  assert.equal(X.readSubtitle(u16).text, 'Ä');
  assert.throws(() => X.readSubtitle(video), /Keine Untertiteldatei/);
  // Serien-Release: Subs/<Videoname>/2_English.srt
  const v2 = path.join(dir, 'Show.S01E01.mkv');
  fs.writeFileSync(v2, '');
  fs.mkdirSync(path.join(dir, 'Subs', 'Show.S01E01'));
  fs.writeFileSync(path.join(dir, 'Subs', 'Show.S01E01', '2_English.srt'), 'x');
  assert.deepEqual(X.findSubtitles(v2).map((s) => s.name), ['2_English.srt']);
  assert.equal(X.findSubtitles(v2)[0].lang, 'Englisch');
  // Ordner als Liste: natürliche Reihenfolge
  for (const n of ['Folge 10.mp4', 'Folge 2.mp4', 'Folge 1.mkv', 'notiz.txt']) fs.writeFileSync(path.join(dir, n), '');
  assert.deepEqual(X.listVideos(dir, ['mp4', 'mkv']).map((f) => path.basename(f)), ['Folge 1.mkv', 'Folge 2.mp4', 'Folge 10.mp4', 'Mein Film (2020).mkv', 'Show.S01E01.mkv']);
});

test('Hauptprozess: Vorschaubilder und Fenstergröße', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-thumbs-'));
  const t = new X.Thumbs(dir);
  const jpg = 'data:image/jpeg;base64,' + Buffer.from([0xff, 0xd8, 0xff, 0xd9]).toString('base64');
  assert.equal(t.save('C:\\Videos\\a.mp4', jpg), true);
  assert.equal(t.save('b', 'data:image/png;base64,AAAA'), false, 'nur JPEG');
  assert.deepEqual(t.get(['C:\\Videos\\a.mp4', 'fehlt']), { 'C:\\Videos\\a.mp4': jpg });
  t.remove('C:\\Videos\\a.mp4');
  assert.deepEqual(t.get(['C:\\Videos\\a.mp4']), {});
  const screen = { getAllDisplays: () => [{ workArea: { x: 0, y: 0, width: 1920, height: 1040 } }] };
  assert.deepEqual(X.restoreBounds({ x: 100, y: 50, width: 1000, height: 600 }, screen), { x: 100, y: 50, width: 1000, height: 600, max: false });
  assert.deepEqual(X.restoreBounds({ x: 3000, y: 50, width: 1000, height: 600, max: true }, screen), { width: 1000, height: 600, max: true }, 'Bildschirm fehlt: nur Größe');
  assert.equal(X.restoreBounds({ x: 0, y: 0, width: 100, height: 100 }, screen), null);
  assert.equal(X.restoreBounds(null, screen), null);
});

test('Heimnetz-Server: Endung aus dem Dateityp, Ordneransicht filtern/sortieren mit Fortschritt', () => {
  assert.equal(F.dlnaNameFor('video/x-matroska', 'http://nas/MediaItems/22'), 'medienserver.mkv');
  assert.equal(F.dlnaNameFor('video/x-msvideo', 'http://nas/x'), 'medienserver.avi');
  assert.equal(F.dlnaNameFor('application/octet-stream', 'http://nas/Film.WMV?x=1'), 'medienserver.wmv');
  assert.equal(F.dlnaNameFor('', 'http://nas/stream'), 'medienserver');
  const listing = {
    containers: [{ id: '2', title: 'Zebra' }, { id: '1', title: 'Äpfel' }],
    items: [
      { url: 'u10', title: 'Folge 10', duration: 600, date: '2024-01-02' },
      { url: 'u2', title: 'Folge 2', duration: 1200, date: '2024-03-01' },
      { url: 'u3', title: 'Größte Hits', duration: 100, date: '2023-05-05' }
    ]
  };
  const v = F.dlnaView(listing, { sort: 'name' }, { positions: { u2: 300, u10: 50 }, watched: { u10: 1 } });
  assert.deepEqual(v.folders.map((f) => f.title), ['Äpfel', 'Zebra']);
  assert.deepEqual(v.items.map((i) => i.title), ['Folge 2', 'Folge 10', 'Größte Hits'], 'natürliche Reihenfolge');
  assert.equal(v.items[0].frac, 0.25);
  assert.equal(v.items[1].watched, true);
  assert.equal(v.items[1].frac, 0, 'gesehen: kein Fortschrittsbalken');
  assert.equal(v.total, 5);
  assert.deepEqual(F.dlnaView(listing, { q: 'groesste' }).items.map((i) => i.url), ['u3']);
  assert.deepEqual(F.dlnaView(listing, { q: 'aepfel' }).folders.map((f) => f.id), ['1']);
  assert.deepEqual(F.dlnaView(listing, { sort: 'date' }).items.map((i) => i.url), ['u2', 'u10', 'u3']);
  assert.deepEqual(F.dlnaView(listing, { sort: 'length' }).items.map((i) => i.url), ['u2', 'u10', 'u3']);
  assert.deepEqual(F.dlnaView(listing, {}).items.map((i) => i.url), ['u10', 'u2', 'u3'], 'Server-Reihenfolge');
  assert.equal(F.dlnaHost('http://192.168.178.1:49000/MediaServerDevDesc.xml'), '192.168.178.1:49000');
});

test('NAS-Ansicht: Filter, Sortierung, Fortschritt, nas://-Adressen', () => {
  const src = (n) => F.nasSrc('n1', ['Filme', n]);
  const listing = {
    folders: [{ name: 'Zebra', src: 'z', mtime: 1 }, { name: 'Äpfel', src: 'a', mtime: 5 }],
    files: [
      { name: 'Folge 10.mkv', src: src('Folge 10.mkv'), size: 300, mtime: 2, kind: 'video' },
      { name: 'Folge 2.mp4', src: src('Folge 2.mp4'), size: 900, mtime: 9, kind: 'video' },
      { name: 'Größte Hits.flac', src: src('Größte Hits.flac'), size: 100, mtime: 1, kind: 'audio' },
      { name: 'Folge 2.de.srt', src: src('Folge 2.de.srt'), size: 1, mtime: 1, kind: 'sub' }
    ]
  };
  const ctx = { positions: { [src('Folge 2.mp4')]: 300 }, watched: { [src('Folge 10.mkv')]: 1 }, meta: { [src('Folge 2.mp4')]: { d: 1200 } } };
  const v = F.nasView(listing, {}, ctx);
  assert.deepEqual(v.folders.map((f) => f.name), ['Äpfel', 'Zebra']);
  assert.deepEqual(v.items.map((i) => i.title), ['Folge 2', 'Folge 10', 'Größte Hits'], 'natürliche Reihenfolge, ohne Endung');
  assert.equal(v.items[0].frac, 0.25);
  assert.equal(v.items[1].watched, true);
  assert.equal(v.subs, 1, 'Untertitel werden nur gezählt');
  assert.equal(v.total, 5);
  assert.deepEqual(F.nasView(listing, { sort: 'date' }).items.map((i) => i.title), ['Folge 2', 'Folge 10', 'Größte Hits']);
  assert.deepEqual(F.nasView(listing, { sort: 'date' }).folders.map((f) => f.name), ['Äpfel', 'Zebra']);
  assert.deepEqual(F.nasView(listing, { sort: 'size' }).items.map((i) => i.title), ['Folge 2', 'Folge 10', 'Größte Hits']);
  assert.deepEqual(F.nasView(listing, { q: 'groesste' }).items.map((i) => i.title), ['Größte Hits']);
  assert.deepEqual(F.nasView(listing, { q: 'aepfel' }).folders.map((f) => f.name), ['Äpfel']);
  // Adressen: Sonderzeichen bleiben lesbar, nur Trenner werden kodiert
  const s = F.nasSrc('n1', ['Öffentlich', 'Filme 50% #1', 'a/b?.mkv']);
  assert.equal(s, 'nas://n1/Öffentlich/Filme 50%25 %231/a%2Fb%3F.mkv');
  assert.deepEqual(F.nasParse(s), { id: 'n1', segs: ['Öffentlich', 'Filme 50% #1', 'a/b?.mkv'] });
  assert.deepEqual(F.nasParse('nas://n1/'), { id: 'n1', segs: [] });
  assert.equal(F.nasParse('C:\\Filme\\x.mkv'), null);
  assert.equal(F.nasTitle(s), 'a/b?');
  assert.equal(F.nasDeviceMeta({ proto: 'smb', host: '192.168.1.20', port: 445, model: 'DXP4800 Plus', user: 'max' }), 'SMB · 192.168.1.20 · DXP4800 Plus · max');
  assert.equal(F.nasDeviceMeta({ proto: 'webdav', url: 'https://nas.example.org:5006/', guest: true }), 'WebDAV (HTTPS) · nas.example.org:5006 · Gast');
});

test('Google-Drive-Adressen in der Oberfläche (gleiches Format wie im Hauptprozess)', () => {
  const G = require('../src/main/gdrive');
  const s = F.gdSrc('g1', 'abc_DEF-1', '0-key', 'Ordner/Film 50% #1.mkv');
  assert.equal(s, G.makeSrc('g1', 'abc_DEF-1', '0-key', 'Ordner/Film 50% #1.mkv'));
  assert.deepEqual(F.gdParse(s), G.parseSrc(s));
  assert.equal(F.gdTitle(s), 'Ordner/Film 50% #1');
  assert.equal(F.gdParse('nas://x/y'), null);
  const root = F.gdSrc('g1', 'fA', '', 'Serien');
  assert.equal(F.libDirTitle(root, root), 'Serien');
  assert.equal(F.libDirTitle(F.gdSrc('g1', 'fB', '', 'Staffel 1'), root), 'Serien › Staffel 1');
});

test('Qualitätsstufen eines Streams', () => {
  // hls.js-Levels: doppelte Höhe (zwei Bitraten), Angabe nur über RESOLUTION, Stufe ohne Höhe
  const levels = [
    { height: 360, bitrate: 800000 },
    { height: 1080, bitrate: 5200000, frameRate: 60 },
    { height: 720, bitrate: 2500000 },
    { height: 720, bitrate: 3100000 },
    { attrs: { RESOLUTION: '3840x2160' }, bitrate: 16000000 },
    { bitrate: 64000 }
  ];
  const q = F.qualityLevels(levels);
  assert.deepStrictEqual(q.map((l) => [l.index, l.label, l.detail]), [
    [4, '2160p (4K)', '16,0 Mbit/s'], [1, '1080p60', '5,2 Mbit/s'], [3, '720p', '3,1 Mbit/s'], [0, '360p', '800 kbit/s']
  ]);
  assert.equal(F.qualityShort(2160), '4K');
  assert.equal(F.qualityShort(720), '720p');
  // nur eine Auflösung -> kein Knopf
  assert.deepStrictEqual(F.qualityLevels([{ height: 720, bitrate: 1 }, { height: 720, bitrate: 2 }]), []);
  assert.deepStrictEqual(F.qualityLevels(null), []);
});

test('Countdown „Nächstes Video“: letzte Sekunden bzw. ab dem Abspann', () => {
  // ohne Kapitel: die letzten n Sekunden
  assert.deepStrictEqual(F.upNextWindow(1500, [], 10), { start: 1490, end: 1500, credits: false });
  // Abspann-Kapitel im letzten Teil: ab dessen Beginn, nach n Sekunden weiter
  const ch = [{ start: 0, end: 90, title: 'Vorspann' }, { start: 90, end: 1380, title: 'Teil 1' }, { start: 1380, end: 1500, title: 'Abspann' }];
  assert.deepStrictEqual(F.upNextWindow(1500, ch, 10), { start: 1380, end: 1390, credits: true });
  // „Credits“ am Anfang (Vorspann mit Namen) zählt nicht
  assert.equal(F.upNextWindow(1500, [{ start: 0, end: 60, title: 'Credits' }], 10).credits, false);
  // Abspann kürzer als der Countdown: endet mit dem Video
  assert.deepStrictEqual(F.upNextWindow(1500, [{ start: 1495, end: 1500, title: 'End Credits' }], 10), { start: 1490, end: 1500, credits: false });
  // aus, unbekannte Länge, kurze Clips
  assert.equal(F.upNextWindow(1500, [], 0), null);
  assert.equal(F.upNextWindow(NaN, [], 10), null);
  assert.equal(F.upNextWindow(45, [], 10), null);
  assert.equal(F.upNextWindow(90, [], 40), null);
});
