'use strict';
// NAS-Verwaltung: einrichten, durchsuchen, Untertitel, HTTP-Brücke (Range, FFprobe liest übers Netz), WebDAV mit
// Basic/Digest und selbst signiertem Zertifikat, Suche (mDNS, UGOS-Erkennung, NTLM-Name), neue IP wiederfinden.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const http = require('http');
const dgram = require('dgram');
const crypto = require('crypto');
const { execFileSync, execFile } = require('child_process');
const samba = require('./fixtures/samba');
const webdav = require('./fixtures/webdav');
const { NasManager, parseSrc, makeSrc } = require('../src/main/nas');
const discover = require('../src/main/nas/discover');
const { locate } = require('../src/main/media/ffmpeg');

const skipSmb = samba.available() ? false : 'smbd/Root nicht verfügbar';
const skipDav = webdav.available() ? false : 'wsgidav nicht installiert';
const FIXTURE = path.join(__dirname, 'fixtures', 'pan.webm');

function manager(extra = {}) {
  let list = [];
  const pw = new Map();
  return new NasManager({
    store: { get: () => list, set: (l) => { list = JSON.parse(JSON.stringify(l)); } },
    secrets: { get: (id) => pw.get(id) || '', set: (id, p) => { if (p) pw.set(id, p); else pw.delete(id); } },
    ...extra
  });
}

function get(url, headers = {}) {
  return new Promise((resolve, reject) => {
    http.get(url, { headers }, (res) => { const c = []; res.on('data', (d) => c.push(d)); res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(c) })); }).on('error', reject);
  });
}

function populate(dir) {
  const big = crypto.randomBytes(5 * 1024 * 1024 + 77);
  fs.mkdirSync(path.join(dir, 'Serie', 'Staffel 1', 'Subs', 'Folge 02'), { recursive: true });
  fs.copyFileSync(FIXTURE, path.join(dir, 'Serie', 'Staffel 1', 'Folge 01.webm'));
  fs.writeFileSync(path.join(dir, 'Serie', 'Staffel 1', 'Folge 02.mkv'), big);
  fs.writeFileSync(path.join(dir, 'Serie', 'Staffel 1', 'Folge 10.mp4'), 'x');
  fs.writeFileSync(path.join(dir, 'Serie', 'Staffel 1', 'Folge 01.de.srt'), '1\n00:00:00,500 --> 00:00:02,000\nGrüße\n');
  fs.writeFileSync(path.join(dir, 'Serie', 'Staffel 1', 'Folge 01.en.forced.srt'), '1\n00:00:00,500 --> 00:00:02,000\nHi\n');
  fs.writeFileSync(path.join(dir, 'Serie', 'Staffel 1', 'Subs', 'Folge 02', '2_English.srt'), '1\n00:00:00,500 --> 00:00:02,000\nHi\n');
  fs.writeFileSync(path.join(dir, 'Serie', 'Staffel 1', 'notizen.txt'), 'egal');
  fs.mkdirSync(path.join(dir, '@eaDir'));
  fs.mkdirSync(path.join(dir, '#recycle'));
  return big;
}

test('nas://-Adressen', () => {
  const s = makeSrc('n1', ['Filme', 'Ordner/mit%', 'Datei ä.mkv']);
  assert.strictEqual(s, 'nas://n1/Filme/Ordner%2Fmit%25/Datei ä.mkv');
  assert.deepStrictEqual(parseSrc(s), { id: 'n1', segs: ['Filme', 'Ordner/mit%', 'Datei ä.mkv'] });
  assert.throws(() => parseSrc('nas://n1/a/../b'), /Ungültig/);
  assert.strictEqual(path.basename(s), 'Datei ä.mkv');
});

test('SMB-NAS einrichten, durchsuchen, Untertitel, Brücke mit Range, FFprobe übers Netz', { skip: skipSmb }, async () => {
  const s = await samba.start({ signing: true });
  const m = manager();
  try {
    const big = populate(s.dir('Filme'));
    execFileSync('chown', ['-R', samba.USER, s.dir('Filme')]);
    await assert.rejects(m.add({ proto: 'smb', host: '127.0.0.1', port: s.port, user: s.user }, 'falsch'), /Passwort falsch/);
    const e = await m.add({ proto: 'smb', host: `127.0.0.1:${s.port}`, user: s.user, name: 'Mein UGREEN', ugreen: true, model: 'DXP4800 Plus' }, s.pass);
    assert.strictEqual(e.port, s.port);
    assert.ok(e.serverGuid);
    assert.deepStrictEqual(e.roots.map((r) => r.name).sort(), ['Filme', 'Serien', 'Öffentlich'].sort());
    assert.strictEqual(m.devices()[0].hasPassword, true);
    assert.strictEqual(m.devices()[0].ugreen, true);
    const top = await m.list(e.id, []);
    assert.ok(top.share);
    const root = await m.list(e.id, ['Filme']);
    assert.deepStrictEqual(root.folders.map((f) => f.name), ['Serie']);
    assert.strictEqual(root.hidden, 2, '@eaDir/#recycle ausgeblendet');
    const st1 = await m.list(e.id, ['Filme', 'Serie', 'Staffel 1']);
    assert.deepStrictEqual(st1.files.filter((f) => f.kind === 'video').map((f) => f.name), ['Folge 01.webm', 'Folge 02.mkv', 'Folge 10.mp4']);
    assert.ok(!st1.files.some((f) => f.name === 'notizen.txt'));
    const f1 = makeSrc(e.id, ['Filme', 'Serie', 'Staffel 1', 'Folge 01.webm']);
    const f2 = makeSrc(e.id, ['Filme', 'Serie', 'Staffel 1', 'Folge 02.mkv']);
    assert.deepStrictEqual((await m.siblings(f1)).map((x) => path.basename(x)), ['Folge 01.webm', 'Folge 02.mkv', 'Folge 10.mp4']);
    const subs = await m.subtitlesFor(f1);
    assert.deepStrictEqual(subs.map((x) => [x.name, x.lang, !!x.forced]), [['Folge 01.de.srt', 'Deutsch', false], ['Folge 01.en.forced.srt', 'Englisch', true]]);
    assert.match((await m.readFile(subs[0].path)).toString('utf8'), /Grüße/);
    assert.deepStrictEqual((await m.subtitlesFor(f2)).map((x) => x.name), ['2_English.srt']);
    const scan = await m.scan(makeSrc(e.id, ['Filme']));
    assert.strictEqual(scan.length, 3);
    // Brücke
    const url = await m.url(f2);
    assert.match(url, /^http:\/\/127\.0\.0\.1:\d+\/nas\/[0-9a-f]+\//);
    const all = await get(url);
    assert.strictEqual(all.status, 200);
    assert.strictEqual(all.headers['content-type'], 'video/x-matroska');
    assert.ok(all.body.equals(big));
    const part = await get(url, { Range: 'bytes=1000000-1999999' });
    assert.strictEqual(part.status, 206);
    assert.strictEqual(part.headers['content-range'], `bytes 1000000-1999999/${big.length}`);
    assert.ok(part.body.equals(big.subarray(1000000, 2000000)));
    const tail = await get(url, { Range: 'bytes=-100' });
    assert.ok(tail.body.equals(big.subarray(big.length - 100)));
    assert.strictEqual((await get(url, { Range: `bytes=${big.length + 5}-` })).status, 416);
    assert.strictEqual((await get(url.replace(/\/nas\/[0-9a-f]+\//, '/nas/' + 'a'.repeat(36) + '/'))).status, 403);
    const loc = locate(null);
    if (loc.ffprobe) {
      // asynchron: die Brücke läuft im selben Prozess
      const u1 = await m.url(f1);
      const out = JSON.parse(await new Promise((resolve, reject) => execFile(loc.ffprobe, ['-v', 'error', '-show_streams', '-of', 'json', u1], (err, so) => (err ? reject(err) : resolve(so)))));
      assert.strictEqual(out.streams[0].codec_type, 'video');
    }
  } finally { await m.close(); await s.stop(); }
});

test('NAS hat eine neue IP bekommen: über die Server-GUID wiederfinden', { skip: skipSmb }, async () => {
  const s = await samba.start({});
  const m = manager({ discoverOpts: { scan: false, extra: ['127.0.0.1'], mdnsTargets: [{ address: '127.0.0.1', port: 9 }], timeout: 200, ugosPorts: {}, webdavPorts: { http: 1, https: 1 } } });
  try {
    fs.writeFileSync(path.join(s.dir('Filme'), 'a.mkv'), 'x');
    const e = await m.add({ proto: 'smb', host: '127.0.0.1', port: s.port, user: s.user }, s.pass);
    m.discoverOpts.smbPort = s.port;
    m.update(e.id, { host: '127.0.0.9' });
    const l = await m.list(e.id, ['Filme']);
    assert.deepStrictEqual(l.files.map((f) => f.name), ['a.mkv']);
    assert.strictEqual(m.entry(e.id).host, '127.0.0.1');
  } finally { await m.close(); await s.stop(); }
});

test('WebDAV (Digest und Basic) über die Brücke', { skip: skipDav }, async () => {
  for (const digest of [true, false]) {
    const d = await webdav.start({ digest, basic: !digest });
    const m = manager();
    try {
      const big = populate(d.root);
      await assert.rejects(m.add({ proto: 'webdav', url: d.url, user: d.user }, 'falsch'), /Passwort falsch/);
      await assert.rejects(m.add({ proto: 'webdav', url: d.url }, ''), /Anmeldung nötig/);
      const e = await m.add({ proto: 'webdav', url: d.url, user: d.user }, d.pass);
      assert.deepStrictEqual(e.roots.map((r) => r.name), ['Serie']);
      const l = await m.list(e.id, ['Serie', 'Staffel 1']);
      assert.deepStrictEqual(l.files.filter((f) => f.kind === 'video').map((f) => f.name), ['Folge 01.webm', 'Folge 02.mkv', 'Folge 10.mp4']);
      assert.strictEqual(l.files.find((f) => f.name === 'Folge 02.mkv').size, big.length);
      const f2 = makeSrc(e.id, ['Serie', 'Staffel 1', 'Folge 02.mkv']);
      const part = await get(await m.url(f2), { Range: 'bytes=10-20009' });
      assert.strictEqual(part.status, 206);
      assert.ok(part.body.equals(big.subarray(10, 20010)));
      const subs = await m.subtitlesFor(makeSrc(e.id, ['Serie', 'Staffel 1', 'Folge 01.webm']));
      assert.strictEqual(subs.length, 2);
      assert.match((await m.readFile(subs[0].path)).toString(), /Grüße/);
    } finally { await m.close(); await d.stop(); }
  }
});

test('WebDAV über HTTPS mit selbst signiertem Zertifikat: erst fragen, dann nur genau dieses akzeptieren', { skip: skipDav }, async () => {
  const d = await webdav.start({ https: true });
  const m = manager();
  try {
    fs.writeFileSync(path.join(d.root, 'film.mp4'), 'abc');
    fs.mkdirSync(path.join(d.root, 'Videos'));
    let err;
    try { await m.add({ proto: 'webdav', url: d.url, user: d.user }, d.pass); } catch (e) { err = e; }
    assert.strictEqual(err && err.code, 'CERT_UNTRUSTED');
    assert.match(err.cert.fingerprint, /^([0-9A-F]{2}:){31}[0-9A-F]{2}$/);
    assert.strictEqual(err.cert.subject, 'UGREEN-NAS');
    const e = await m.add({ proto: 'webdav', url: d.url, user: d.user, trust: { fingerprint: err.cert.fingerprint, pem: err.cert.pem } }, d.pass);
    assert.deepStrictEqual((await m.list(e.id, [])).folders.map((f) => f.name), ['Videos']);
    const r = await get(await m.url(makeSrc(e.id, ['film.mp4'])));
    assert.strictEqual(r.body.toString(), 'abc');
    // anderes Zertifikat (z. B. Angreifer im Netz oder neu erzeugt): abgelehnt
    const other = await webdav.start({ https: true });
    try {
      const e2 = await m.add({ proto: 'webdav', url: other.url, user: d.user, trust: { fingerprint: err.cert.fingerprint, pem: err.cert.pem } }, d.pass, { skipTest: true });
      let e3;
      try { await m.list(e2.id, []); } catch (x) { e3 = x; }
      assert.strictEqual(e3 && e3.code, 'CERT_CHANGED');
    } finally { await other.stop(); }
  } finally { await m.close(); await d.stop(); }
});

test('Suche: mDNS-Antwort (wie UGOS), UGOS-Weboberfläche und Name aus der SMB-Begrüßung', { skip: skipSmb }, async () => {
  const s = await samba.start({});
  // Fake-UGOS-Weboberfläche
  const ugos = http.createServer((req, res) => { res.writeHead(200, { 'Content-Type': 'text/html' }); res.end('<!doctype html><html><head><title>UGOS Pro</title></head><body>UGREEN NASync DXP4800 Plus</body></html>'); });
  await new Promise((r) => ugos.listen(0, '127.0.0.1', r));
  // mDNS-Antwort auf unsere Legacy-Unicast-Anfrage
  const responder = dgram.createSocket('udp4');
  await new Promise((r) => responder.bind(0, '127.0.0.1', r));
  responder.on('message', (msg, rinfo) => {
    const id = msg.readUInt16BE(0);
    const rr = (name, type, data) => { const h = Buffer.alloc(10); h.writeUInt16BE(type, 0); h.writeUInt16BE(1, 2); h.writeUInt32BE(10, 4); h.writeUInt16BE(data.length, 8); return Buffer.concat([discover.encodeName(name), h, data]); };
    const srv = Buffer.concat([Buffer.from([0, 0, 0, 0]), Buffer.from([s.port >> 8, s.port & 255]), discover.encodeName('DXP4800PLUS-1A2B.local')]);
    const txt = Buffer.concat([Buffer.from([12]), Buffer.from('model=Xserve')]);
    const hdr = Buffer.alloc(12); hdr.writeUInt16BE(id, 0); hdr.writeUInt16BE(0x8400, 2); hdr.writeUInt16BE(1, 6); hdr.writeUInt16BE(3, 10);
    const pkt = Buffer.concat([hdr,
      rr('_smb._tcp.local', 12, discover.encodeName('DXP4800PLUS-1A2B._smb._tcp.local')),
      rr('DXP4800PLUS-1A2B._smb._tcp.local', 33, srv),
      rr('DXP4800PLUS-1A2B._smb._tcp.local', 16, txt),
      rr('DXP4800PLUS-1A2B.local', 1, Buffer.from([127, 0, 0, 1]))]);
    responder.send(pkt, rinfo.port, rinfo.address);
  });
  try {
    const recs = await discover.mdns({ targets: [{ address: '127.0.0.1', port: responder.address().port }], timeout: 500 });
    const devs = discover.devicesFromRecords(recs);
    assert.deepStrictEqual(devs.map((d) => [d.address, d.name, d.host, d.services.smb]), [['127.0.0.1', 'DXP4800PLUS-1A2B', 'DXP4800PLUS-1A2B.local', s.port]]);
    const seen = [];
    const found = await discover.discover({
      scan: false, timeout: 500, smbPort: s.port, mdnsTargets: [{ address: '127.0.0.1', port: responder.address().port }],
      ugosPorts: { http: ugos.address().port }, webdavPorts: { http: 1, https: 1 }, onDevice: (d) => seen.push(d)
    });
    assert.strictEqual(found.length, 1);
    const d = found[0];
    assert.strictEqual(d.address, '127.0.0.1');
    assert.strictEqual(d.name, 'DXP4800PLUS-1A2B');
    assert.strictEqual(d.ugreen, true);
    assert.strictEqual(d.model, 'DXP4800 Plus');
    assert.strictEqual(d.smb, true);
    assert.ok(d.serverGuid);
    assert.ok(seen.length >= 1);
    // ohne Bonjour: Name aus der NTLM-Begrüßung
    const p = await discover.probe('127.0.0.1', { smbPort: s.port, ugosPorts: {}, webdavPorts: { http: 1, https: 1 } });
    assert.strictEqual(p.name, 'UGREEN-TEST');
    assert.strictEqual(p.ugreen, true, 'Name enthält UGREEN');
  } finally { responder.close(); ugos.close(); await s.stop(); }
});
