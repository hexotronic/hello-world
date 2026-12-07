'use strict';
// Google Drive: Links/Adressen, Anmeldung (OAuth + PKCE über 127.0.0.1), Ordner (Seiten, Verknüpfungen, geteilte
// Ablagen), Brücke mit Range, Schlüssel erneuern/abgelaufen, Untertitel/Nachbarn/Mediathek, öffentliche Links ohne
// Anmeldung (Ordneransicht, Bestätigungsseite), Abmelden – gegen einen nachgebauten Drive-Server.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const http = require('http');
const { execFile } = require('child_process');
const { createMock } = require('./fixtures/gdrive-mock');
const G = require('../src/main/gdrive');
const { locate } = require('../src/main/media/ffmpeg');

const PAN = fs.readFileSync(path.join(__dirname, 'fixtures', 'pan.webm'));

function get(url, headers = {}, method = 'GET') {
  return new Promise((resolve, reject) => {
    const req = http.request(url, { method, headers }, (res) => { const c = []; res.on('data', (d) => c.push(d)); res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(c) })); });
    req.on('error', reject);
    req.end();
  });
}

/** Drive-Verwaltung wie im Hauptprozess; openExternal spielt den Browser (folgt den Weiterleitungen) */
function drive(mock, extra = {}) {
  let cfg = {};
  const sec = new Map();
  const opened = [];
  const g = new G.GDrive({
    store: { get: () => cfg, set: (o) => { cfg = JSON.parse(JSON.stringify(o)); } },
    secrets: { get: (k) => sec.get(k) || '', set: (k, v) => { if (v) sec.set(k, v); else sec.delete(k); } },
    openExternal: async (url) => { opened.push(url); const r = await fetch(url); await r.text(); },
    endpoints: mock.endpoints(),
    ...extra
  });
  return { g, sec, opened, cfg: () => cfg };
}

test('Drive-Links und gdrive://-Adressen', () => {
  const id = '1AbCdEfGhIjKlMnOpQrStUvWxYz_-012';
  assert.deepStrictEqual(G.parseLink(`https://drive.google.com/file/d/${id}/view?usp=sharing`), { id, rk: '', kind: 'file' });
  assert.deepStrictEqual(G.parseLink(`https://drive.google.com/file/d/${id}/view?usp=drive_link&resourcekey=0-AbC_d`), { id, rk: '0-AbC_d', kind: 'file' });
  assert.deepStrictEqual(G.parseLink(`drive.google.com/drive/folders/${id}?usp=sharing`), { id, rk: '', kind: 'folder' });
  assert.deepStrictEqual(G.parseLink(`https://drive.google.com/drive/u/1/folders/${id}`), { id, rk: '', kind: 'folder' });
  assert.deepStrictEqual(G.parseLink(`https://drive.google.com/open?id=${id}`), { id, rk: '', kind: '' });
  assert.deepStrictEqual(G.parseLink(`https://drive.google.com/uc?id=${id}&export=download`), { id, rk: '', kind: 'file' });
  assert.deepStrictEqual(G.parseLink(`https://drive.usercontent.google.com/download?id=${id}&export=download`), { id, rk: '', kind: 'file' });
  assert.deepStrictEqual(G.parseLink(`https://drive.google.com/folderview?id=${id}`), { id, rk: '', kind: 'folder' });
  assert.deepStrictEqual(G.parseLink(id), { id, rk: '', kind: '' });
  assert.strictEqual(G.parseLink('https://example.com/file/d/' + id), null);
  assert.strictEqual(G.parseLink('https://drive.google.com/file/d/../view'), null);
  assert.strictEqual(G.parseLink('hallo welt'), null);
  const s = G.makeSrc('g1', 'abc_DEF-1', '0-key', 'Ordner/Datei ä%.mkv');
  assert.strictEqual(s, 'gdrive://g1/abc_DEF-1~0-key/Ordner%2FDatei ä%25.mkv');
  assert.deepStrictEqual(G.parseSrc(s), { acct: 'g1', id: 'abc_DEF-1', rk: '0-key', name: 'Ordner/Datei ä%.mkv' });
  assert.throws(() => G.parseSrc('gdrive://g1/../x.mkv'), /Ungültig/);
  assert.ok(G.isGdrive(s) && !G.isGdrive('nas://x/y'));
  assert.strictEqual(G.dispositionName(`attachment; filename="Gro_.mkv"; filename*=UTF-8''Gro%C3%9F.mkv`), 'Groß.mkv');
  assert.strictEqual(G.dispositionName('attachment; filename="a b.mp4"'), 'a b.mp4');
  const fv = G.parseFolderView('<div class="flip-entry" id="entry-abc123" tabindex="0"><a href="https://drive.google.com/file/d/abc123/view?usp=drive_web&amp;resourcekey=0-k"><div class="flip-entry-title">Tom &amp; Jerry.mp4</div></a></div>' +
    '<div class="flip-entry" id="entry-dir9"><a href="https://drive.google.com/drive/folders/dir9"><div class="flip-entry-title">Ordner</div></a></div>');
  assert.deepStrictEqual(fv.map((x) => [x.id, x.rk, x.name, x.dir]), [['abc123', '0-k', 'Tom & Jerry.mp4', false], ['dir9', '', 'Ordner', true]]);
});

test('Google Drive: anmelden, durchsuchen, abspielen mit Range, Schlüssel erneuern', { timeout: 60000 }, async () => {
  const mock = createMock({ pageMax: 3 });
  await mock.start();
  const { g, sec, opened, cfg } = drive(mock);
  try {
    // ohne Client-ID geht es nicht
    await assert.rejects(g.login(), /Client-ID/);
    assert.throws(() => g.setClient('nicht-gültig'), /Client-ID/);
    g.setClient(mock.state.clientId, mock.state.clientSecret);
    assert.strictEqual(g.state().hasSecret, true);
    const acct = await g.login();
    assert.strictEqual(acct.email, 'test.nutzer@example.com');
    // Browser bekam die Google-Seite mit PKCE, Nur-Lesen-Zugriff und Rückkehr über 127.0.0.1
    const q = new URL(opened[0]).searchParams;
    assert.strictEqual(q.get('code_challenge_method'), 'S256');
    assert.strictEqual(q.get('scope'), G.SCOPE);
    assert.match(q.get('redirect_uri'), /^http:\/\/127\.0\.0\.1:\d+$/);
    assert.strictEqual(q.get('access_type'), 'offline');
    assert.ok(sec.get('rt:' + acct.id), 'Dauer-Schlüssel im Schlüsselspeicher');
    assert.ok(!JSON.stringify(cfg()).includes(sec.get('rt:' + acct.id)), 'nicht in den Einstellungen');
    assert.deepStrictEqual(g.state().accounts.map((a) => a.email), ['test.nutzer@example.com']);

    // Meine Ablage
    const root = await g.list(acct.id, 'root');
    assert.deepStrictEqual(root.folders.map((f) => f.name), ['Filme', 'Serie', 'Viele']);
    const filme = G.parseSrc(root.folders[0].src);
    const l = await g.list(acct.id, filme.id);
    assert.deepStrictEqual(l.folders.map((f) => f.name), ['Subs']);
    // Verknüpfung zeigt aufs Ziel, Datei ohne Endung bekommt eine (Player entscheidet nach Endung), Text bleibt weg
    assert.deepStrictEqual(l.files.map((f) => [f.name, f.kind]), [['Aufnahme ohne Endung.webm', 'video'], ['Film A.de.srt', 'sub'], ['Film A.webm', 'video'], ['Verknüpfung zu Film A.webm', 'video']]);
    assert.strictEqual(l.hidden, 1);
    const filmA = l.files.find((f) => f.name === 'Film A.webm');
    assert.strictEqual(filmA.size, PAN.length);
    assert.strictEqual(filmA.duration, 2);
    assert.strictEqual(G.parseSrc(l.files[3].src).id, G.parseSrc(filmA.src).id);
    // mehrere Seiten (Server liefert höchstens 3 je Seite)
    const viele = await g.list(acct.id, G.parseSrc(root.folders[2].src).id);
    assert.strictEqual(viele.files.length, 7);
    assert.strictEqual(viele.files[6].name, 'Clip 7.mp4');
    // für mich freigegeben, geteilte Ablagen
    assert.deepStrictEqual((await g.list(acct.id, '_shared')).files.map((f) => f.name), ['Urlaub.mp4']);
    const drives = await g.list(acct.id, '_drives');
    assert.deepStrictEqual(drives.folders.map((f) => f.name), ['Team']);
    assert.deepStrictEqual((await g.list(acct.id, G.parseSrc(drives.folders[0].src).id)).files.map((f) => f.name), ['Team-Video.mp4']);

    // Brücke: ganz, Bereich, Ende, HEAD, falscher Schlüssel
    const url = await g.url(filmA.src);
    assert.match(url, /^http:\/\/127\.0\.0\.1:\d+\/gd\/[0-9a-f]+\//);
    const all = await get(url);
    assert.strictEqual(all.status, 200);
    assert.strictEqual(all.headers['content-type'], 'video/webm');
    assert.ok(all.body.equals(PAN));
    const serie = await g.list(acct.id, G.parseSrc(root.folders[1].src).id);
    const f1 = serie.files[0];
    const big = (await get(await g.url(f1.src))).body;
    assert.strictEqual(big.length, 3 * 1024 * 1024 + 123);
    const part = await get(await g.url(f1.src), { Range: 'bytes=1000000-1999999' });
    assert.strictEqual(part.status, 206);
    assert.strictEqual(part.headers['content-range'], `bytes 1000000-1999999/${big.length}`);
    assert.ok(part.body.equals(big.subarray(1000000, 2000000)));
    const tail = await get(await g.url(f1.src), { Range: 'bytes=-100' });
    assert.ok(tail.body.equals(big.subarray(big.length - 100)));
    const head = await get(await g.url(f1.src), {}, 'HEAD');
    assert.strictEqual(Number(head.headers['content-length']), big.length);
    assert.strictEqual(head.headers['accept-ranges'], 'bytes');
    assert.strictEqual((await get(url.replace(/\/gd\/[0-9a-f]+\//, '/gd/' + 'a'.repeat(36) + '/'))).status, 403);

    // Zugriffsschlüssel abgelaufen: still erneuern
    const before = mock.state.counts.refresh;
    mock.expireAccess();
    assert.ok((await get(await g.url(filmA.src), { Range: 'bytes=0-9' })).body.equals(PAN.subarray(0, 10)));
    assert.strictEqual((await g.list(acct.id, 'root')).folders.length, 3);
    assert.strictEqual(mock.state.counts.refresh, before + 1, 'nur einmal erneuert');

    // Untertitel (daneben und im Subs-Ordner), Nachbarn, Mediathek, Vorschaubild, Größe
    const subs = await g.subtitlesFor(filmA.src);
    assert.deepStrictEqual(subs.map((s) => [s.name, s.lang]), [['Film A.de.srt', 'Deutsch'], ['Film A.en.srt', 'Englisch']]);
    assert.match((await g.readFile(subs[0].path)).toString('utf8'), /Grüße/);
    g.parents.clear(); // ohne Zwischenspeicher: Ordner über die API
    assert.deepStrictEqual((await g.siblings(f1.src)).map((s) => G.parseSrc(s).name), ['Folge 1.mkv', 'Folge 2.mkv']);
    assert.strictEqual((await g.siblings(f1.src))[0], f1.src);
    const scanned = await g.scan(root.folders[0].src);
    assert.deepStrictEqual(scanned.map((x) => x.name).sort(), ['Aufnahme ohne Endung.webm', 'Film A.webm', 'Verknüpfung zu Film A.webm']);
    assert.strictEqual(scanned[0].folder, root.folders[0].src);
    assert.match(await g.thumb(filmA.src), /^data:image\/png;base64,/);
    assert.deepStrictEqual(await g.stat(f1.src), { size: big.length, mtime: Date.parse('2026-11-20T10:00:00.000Z'), dir: false });

    // FFprobe liest über die Brücke
    const loc = locate(null);
    if (loc.ffprobe) {
      const out = JSON.parse(await new Promise((resolve, reject) => execFile(loc.ffprobe, ['-v', 'error', '-show_streams', '-of', 'json', url], (err, so) => (err ? reject(err) : resolve(so)))));
      assert.strictEqual(out.streams[0].codec_type, 'video');
    }

    // Link mit Anmeldung: läuft über die API (mit Ressourcenschlüssel)
    const viaApi = await g.openLink('https://drive.google.com/file/d/fClip000000000000000000001/view?usp=sharing&resourcekey=0-clipKey');
    assert.strictEqual(viaApi.kind, 'file');
    assert.strictEqual(viaApi.acct, acct.id);
    const media0 = mock.state.counts.media;
    assert.ok((await get(await g.url(viaApi.src))).body.equals(PAN));
    assert.strictEqual(mock.state.counts.media, media0 + 1);
    assert.strictEqual(g.state().links[0].name, 'Clip.webm');

    // Dauer-Schlüssel widerrufen (z. B. App im Testmodus nach 7 Tagen): klare Meldung, Konto als abgelaufen markiert
    mock.revokeAll();
    g.tokens.clear();
    await assert.rejects(g.list(acct.id, 'root'), (e) => e.code === 'EAUTH' && /erneut/.test(e.message));
    assert.strictEqual(g.state().accounts[0].expired, true);
    const r401 = await get(await g.url(filmA.src));
    assert.strictEqual(r401.status, 401);
    // erneut anmelden: dasselbe Konto (gleiche E-Mail), wieder gültig
    const again = await g.login();
    assert.strictEqual(again.id, acct.id);
    assert.strictEqual(g.state().accounts.length, 1);
    assert.strictEqual(g.state().accounts[0].expired, false);
    // abmelden: Google widerruft, alles vergessen
    await g.logout(acct.id);
    assert.strictEqual(mock.state.counts.revoke, 1);
    assert.strictEqual(sec.get('rt:' + acct.id), undefined);
    assert.deepStrictEqual(g.state().accounts, []);
  } finally { await g.close(); await mock.close(); }
});

test('Google-Anmeldung: abgelehnt, falscher Clientschlüssel', { timeout: 30000 }, async () => {
  const mock = createMock();
  await mock.start();
  const { g } = drive(mock);
  try {
    g.setClient(mock.state.clientId, 'falsch');
    await assert.rejects(g.login(), (e) => e.code === 'ECLIENT');
    g.setClient(mock.state.clientId, mock.state.clientSecret);
    mock.state.deny = true;
    await assert.rejects(g.login(), (e) => e.code === 'ECANCEL');
    assert.strictEqual(g.state().loggingIn, false);
  } finally { await g.close(); await mock.close(); }
});

test('Freigabe-Links ohne Anmeldung: Ordner, Unterordner, Untertitel, Bestätigungsseite, private Dateien', { timeout: 60000 }, async () => {
  const mock = createMock();
  await mock.start();
  const { g } = drive(mock);
  try {
    const folder = await g.openLink('https://drive.google.com/drive/folders/fPub000000000000000000001?usp=sharing&resourcekey=0-pubKey');
    assert.strictEqual(folder.kind, 'folder');
    assert.strictEqual(folder.acct, G.LINK);
    assert.strictEqual(folder.name, 'Öffentlich & Co');
    assert.deepStrictEqual(folder.listing.folders.map((f) => f.name), ['Mehr']);
    assert.deepStrictEqual(folder.listing.files.map((f) => f.name), ['Clip.de.srt', 'Clip.webm']);
    const clip = folder.listing.files[1];
    assert.strictEqual(G.parseSrc(clip.src).rk, '0-clipKey', 'Schlüssel aus dem Link der Datei');
    assert.strictEqual(clip.thumb, true);
    const url = await g.url(clip.src);
    const all = await get(url);
    assert.strictEqual(all.status, 200);
    assert.ok(all.body.equals(PAN));
    const part = await get(url, { Range: 'bytes=100-199' });
    assert.strictEqual(part.status, 206);
    assert.ok(part.body.equals(PAN.subarray(100, 200)));
    assert.deepStrictEqual((await g.subtitlesFor(clip.src)).map((s) => s.name), ['Clip.de.srt']);
    assert.match((await g.readFile((await g.subtitlesFor(clip.src))[0].path)).toString(), /Hallo/);
    const sub = await g.list(G.LINK, G.parseSrc(folder.listing.folders[0].src).id);
    assert.deepStrictEqual(sub.files.map((f) => f.name), ['Clip 2.mp4']);
    assert.deepStrictEqual((await g.scan(folder.src)).map((x) => x.name), ['Clip.webm', 'Clip 2.mp4']);
    assert.match(await g.thumb(clip.src), /^data:image\/png/);

    // große Datei: Google zeigt erst „kann nicht auf Viren prüfen“ – wird übersprungen, danach Spulen
    const big = await g.openLink('https://drive.google.com/file/d/fGross00000000000000000001/view?usp=sharing');
    assert.strictEqual(big.kind, 'file');
    assert.strictEqual(G.parseSrc(big.src).name, 'Groß.mkv');
    const bu = await g.url(big.src);
    const bpart = await get(bu, { Range: 'bytes=2000000-2000099' });
    assert.strictEqual(bpart.status, 206);
    assert.strictEqual(bpart.body.length, 100);
    assert.strictEqual(mock.state.counts.confirmPages, 1, 'Bestätigung nur einmal');
    assert.strictEqual((await g.stat(big.src)).size, 3 * 1024 * 1024 + 123);

    // open?id= ohne Art: als Datei erkannt
    const plain = await g.openLink('https://drive.google.com/open?id=fClip2000000000000000000001');
    assert.strictEqual(plain.kind, 'file');
    assert.strictEqual(G.parseSrc(plain.src).name, 'Clip 2.mp4');
    // private Datei / Ordner ohne Schlüssel / kein Video / kein Link
    await assert.rejects(g.openLink('https://drive.google.com/file/d/fPrivat00000000000000000001/view'), (e) => e.code === 'EPRIVATE' && /nicht öffentlich/.test(e.message));
    await assert.rejects(g.openLink('https://drive.google.com/drive/folders/fPub000000000000000000001'), (e) => e.code === 'EPRIVATE');
    await assert.rejects(g.openLink('https://example.com/x'), (e) => e.code === 'EBADLINK');
    assert.strictEqual((await get((await g.url(G.makeSrc(G.LINK, 'fPrivat00000000000000000001', '', 'Privat.mp4'))))).status, 403);
    // gemerkte Links (neueste zuerst), vergessen
    assert.deepStrictEqual(g.state().links.map((x) => x.name), ['Clip 2.mp4', 'Groß.mkv', 'Öffentlich & Co']);
    g.forgetLink(plain.src);
    assert.strictEqual(g.state().links.length, 2);
  } finally { await g.close(); await mock.close(); }
});
