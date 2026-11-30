'use strict';
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const { FluxServer } = require('../src/main/lan/server');
const { PairingStore } = require('../src/main/lan/pairing');
const { FolderLibrary } = require('../src/main/lan/library');
const { Discovery, addressFor } = require('../src/main/lan/discovery');
const { client, request } = require('../src/main/lan/client');
const { mimeFor, isMediaFile } = require('../src/main/lan/protocol');

function tmpDir() { return fs.mkdtempSync(path.join(os.tmpdir(), 'flux-')); }

function raw(port, p, headers = {}, method = 'GET') {
  return new Promise((resolve, reject) => {
    const req = http.request({ host: '127.0.0.1', port, path: p, method, headers }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(chunks) }));
    });
    req.on('error', reject);
    req.end();
  });
}

async function setup() {
  const dir = tmpDir();
  const media = path.join(dir, 'Filme');
  fs.mkdirSync(path.join(media, 'Serie'), { recursive: true });
  const data = Buffer.alloc(100000);
  for (let i = 0; i < data.length; i++) data[i] = i % 251;
  fs.writeFileSync(path.join(media, 'Urlaub.mp4'), data);
  fs.writeFileSync(path.join(media, 'Serie', 'Folge 2.mkv'), Buffer.from('mkv'));
  fs.writeFileSync(path.join(media, 'notiz.txt'), 'x');
  fs.mkdirSync(path.join(media, '.versteckt'));
  fs.writeFileSync(path.join(media, '.versteckt', 'geheim.mp4'), 'x');
  const store = new PairingStore(path.join(dir, 'pairing.json'));
  const library = new FolderLibrary(() => [media]);
  const casts = [];
  const controls = [];
  const server = new FluxServer({
    store, library, port: 0, host: '127.0.0.1',
    info: () => ({ name: 'Test-PC', platform: 'windows', version: '1.7.0' }),
    onCast: async (p) => { casts.push(p); return true; },
    onControl: async (p) => { controls.push(p); },
    getStatus: async () => ({ state: 'playing', title: 'Urlaub', position: 1200, duration: 9000, speed: 1 })
  });
  await server.start();
  return { dir, media, store, server, casts, controls, data, peer: { host: '127.0.0.1', port: server.port } };
}

test('Protokoll-Hilfen', () => {
  assert.equal(mimeFor('a/B.MKV'), 'video/x-matroska');
  assert.ok(isMediaFile('x.mp4') && !isMediaFile('x.txt'));
});

test('Kopplungsspeicher: Code, Tokens, Persistenz', () => {
  const dir = tmpDir();
  const f = path.join(dir, 'p.json');
  const s = new PairingStore(f);
  assert.match(s.code, /^\d{6}$/);
  assert.ok(s.checkCode(s.code));
  assert.ok(!s.checkCode('12345'));
  const t1 = s.addClient('handy', 'Pixel', 'android');
  const t2 = s.addClient('handy', 'Pixel', 'android');
  assert.equal(s.clientForToken(t1), null, 'altes Token desselben Geräts ersetzt');
  assert.equal(s.clientForToken(t2).name, 'Pixel');
  const again = new PairingStore(f);
  assert.equal(again.deviceId, s.deviceId);
  assert.equal(again.clientForToken(t2).id, 'handy');
  again.removeClient('handy');
  assert.equal(again.clientForToken(t2), null);
  const old = again.code;
  again.regenerateCode();
  assert.ok(!again.checkCode(old) || again.code === old);
});

test('Server: Info offen, Rest nur gekoppelt, Koppeln mit Sperre', async () => {
  const s = await setup();
  try {
    const info = await client.info('127.0.0.1', s.server.port);
    assert.equal(info.flux, 1);
    assert.equal(info.name, 'Test-PC');
    assert.equal(info.id, s.store.deviceId);
    assert.equal((await request('GET', '127.0.0.1', s.server.port, '/api/library')).status, 401);
    await assert.rejects(client.pair(s.peer, '000000x', { id: 'h', name: 'Handy' }), /Falscher Code/);
    const r = await client.pair(s.peer, s.store.code, { id: 'h', name: 'Handy', platform: 'android' });
    assert.ok(r.token.length >= 32);
    assert.equal(r.name, 'Test-PC');
    // Sperre nach 5 Fehlversuchen
    for (let i = 0; i < 4; i++) await assert.rejects(client.pair(s.peer, '999999', { id: 'x' }));
    await assert.rejects(client.pair(s.peer, '999999', { id: 'x' }));
    const locked = await request('POST', '127.0.0.1', s.server.port, '/api/pair', { body: { code: s.store.code, id: 'x' } });
    assert.equal(locked.status, 429, 'auch der richtige Code wird während der Sperre abgelehnt');
  } finally { s.server.stop(); }
});

test('Server: Bibliothek, Range-Streaming, Freigaben, Fernsteuerung, CORS', async () => {
  const s = await setup();
  try {
    const { token } = await client.pair(s.peer, s.store.code, { id: 'h', name: 'Handy' });
    const peer = { ...s.peer, token };
    const items = await client.library(peer);
    assert.deepEqual(items.map((i) => i.title).sort(), ['Folge 2', 'Urlaub']);
    const urlaub = items.find((i) => i.title === 'Urlaub');
    assert.equal(urlaub.size, 100000);
    assert.equal(urlaub.mime, 'video/mp4');
    assert.equal(items.find((i) => i.title === 'Folge 2').folder, 'Serie');

    const mediaPath = new URL(client.mediaUrl(peer, urlaub.id)).pathname + new URL(client.mediaUrl(peer, urlaub.id)).search;
    const full = await raw(s.server.port, mediaPath);
    assert.equal(full.status, 200);
    assert.equal(full.body.length, 100000);
    assert.equal(full.headers['access-control-allow-origin'], '*');
    const part = await raw(s.server.port, mediaPath, { Range: 'bytes=1000-1999' });
    assert.equal(part.status, 206);
    assert.equal(part.headers['content-range'], 'bytes 1000-1999/100000');
    assert.ok(part.body.equals(s.data.subarray(1000, 2000)));
    const tail = await raw(s.server.port, mediaPath, { Range: 'bytes=-500' });
    assert.ok(tail.body.equals(s.data.subarray(99500)));
    const open = await raw(s.server.port, mediaPath, { Range: 'bytes=99990-' });
    assert.equal(open.body.length, 10);
    assert.equal((await raw(s.server.port, mediaPath, { Range: 'bytes=200000-' })).status, 416);
    const head = await raw(s.server.port, mediaPath, {}, 'HEAD');
    assert.equal(head.headers['content-length'], '100000');
    assert.equal((await raw(s.server.port, `/media/${urlaub.id}?t=falsch`)).status, 401);

    // Einzelfreigabe ohne Token (für „An Gerät senden“)
    const key = s.server.shareFile(path.join(s.media, 'Urlaub.mp4'));
    assert.equal(s.server.shareFile(path.join(s.media, 'Urlaub.mp4')), key, 'gleiche Datei -> gleicher Schlüssel');
    const shared = await raw(s.server.port, `/cast/${key}`, { Range: 'bytes=0-9' });
    assert.equal(shared.status, 206);
    assert.equal((await raw(s.server.port, '/cast/unbekannt')).status, 404);

    await client.cast(peer, { url: 'http://192.168.1.5:47821/cast/abc', title: 'Film', position: 5000 });
    assert.deepEqual(s.casts[0], { url: 'http://192.168.1.5:47821/cast/abc', title: 'Film', position: 5000 });
    await assert.rejects(client.cast(peer, { url: 'javascript:alert(1)' }), /Ungültige Adresse/);
    await client.control(peer, { action: 'seek', position: 3000 });
    assert.equal(s.controls[0].action, 'seek');
    assert.equal(s.controls[0].position, 3000);
    await assert.rejects(client.control(peer, { action: 'rm -rf' }));
    const st = await client.status(peer);
    assert.equal(st.state, 'playing');

    const pre = await raw(s.server.port, '/api/library', { Origin: 'file://', 'Access-Control-Request-Method': 'GET' }, 'OPTIONS');
    assert.equal(pre.status, 204);
    assert.match(pre.headers['access-control-allow-headers'], /Authorization/);
  } finally { s.server.stop(); }
});

test('Gerätesuche: Abfrage, Antwort, Ablauf', async () => {
  const a = new Discovery({ id: 'A', hello: () => ({ name: 'PC', platform: 'windows', version: '1', port: 1111 }), listenPort: 47940, sendPort: 47941, targets: () => ['127.0.0.1'], interval: 200 });
  const b = new Discovery({ id: 'B', hello: () => ({ name: 'Handy', platform: 'android', version: '1', port: 2222 }), listenPort: 47941, sendPort: 47940, targets: () => ['127.0.0.1'], interval: 200 });
  await a.start();
  await b.start();
  try {
    await new Promise((r) => setTimeout(r, 700));
    const seenByA = a.list();
    assert.equal(seenByA.length, 1);
    assert.equal(seenByA[0].name, 'Handy');
    assert.equal(seenByA[0].port, 2222);
    assert.equal(seenByA[0].host, '127.0.0.1');
    assert.equal(b.list()[0].platform, 'windows');
    // eigene und kaputte Nachrichten werden ignoriert
    a._onMessage(Buffer.from('{"flux":1,"type":"hello","id":"A","port":5}'), { address: '1.2.3.4', port: 1 });
    a._onMessage(Buffer.from('kein json'), { address: '1.2.3.4', port: 1 });
    a._onMessage(Buffer.from('{"flux":1,"type":"hello","id":"C","port":99999}'), { address: '1.2.3.4', port: 1 });
    assert.equal(a.list().length, 1);
  } finally { a.stop(); b.stop(); }
  assert.match(addressFor('127.0.0.1'), /^\d+\.\d+\.\d+\.\d+$/);
});

test('Gegenseitiges Koppeln und Erreichbarkeits-Prüfung', async () => {
  const mk = async (name) => {
    const store = new PairingStore(null);
    const srv = new FluxServer({ store, library: null, port: 0, host: '127.0.0.1', info: () => ({ name, platform: 'windows', version: '1.8.1' }) });
    await srv.start();
    return { store, srv, peer: { host: '127.0.0.1', port: srv.port } };
  };
  const pc = await mk('PC');
  const phone = await mk('Handy');
  try {
    // PC koppelt sich mit dem Handy und gibt ihm gleich ein Token für sich selbst mit
    const back = { token: pc.store.addClient(phone.store.deviceId, 'Handy', 'android'), port: pc.srv.port };
    const r = await client.pair(phone.peer, phone.store.code, { id: pc.store.deviceId, name: 'PC', platform: 'windows' }, back);
    assert.equal(r.name, 'Handy');
    const stored = phone.store.peer(pc.store.deviceId);
    assert.ok(stored, 'Handy kennt den PC jetzt als gekoppelt');
    assert.equal(stored.token, back.token);
    assert.equal(stored.port, pc.srv.port);
    assert.equal(stored.host, '127.0.0.1');
    // Handy kann den PC mit diesem Token benutzen
    const st = await client.status({ host: stored.host, port: stored.port, token: stored.token });
    assert.equal(st.state, 'idle');
    // Erreichbarkeit: PC bittet das Handy, /api/info des PCs abzurufen
    const phoneAsPeer = { ...phone.peer, token: r.token };
    assert.deepEqual(await client.probe(phoneAsPeer, `http://127.0.0.1:${pc.srv.port}/api/info`), { ok: true });
    const dead = await client.probe(phoneAsPeer, 'http://127.0.0.1:9/api/info');
    assert.equal(dead.ok, false);
    await assert.rejects(client.probe(phoneAsPeer, 'http://127.0.0.1:1/etc/passwd'), /Ungültige Adresse/);
    await assert.rejects(client.probe({ ...phone.peer, token: 'falsch' }, `http://127.0.0.1:${pc.srv.port}/api/info`));
    // ungültiges back-Token wird ignoriert
    const p2 = await mk('X');
    await client.pair(p2.peer, p2.store.code, { id: 'zz', name: 'Z', platform: '' }, { token: 'kein hex!', port: 5 });
    assert.equal(p2.store.peer('zz'), null);
    p2.srv.stop();
  } finally { pc.srv.stop(); phone.srv.stop(); }
});
