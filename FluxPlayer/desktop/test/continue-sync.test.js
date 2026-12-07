'use strict';
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const C = require('../src/renderer/player/continue-sync');
const { FluxServer } = require('../src/main/lan/server');
const { PairingStore } = require('../src/main/lan/pairing');
const { FolderLibrary, idFor } = require('../src/main/lan/library');
const { client, request } = require('../src/main/lan/client');

// dieselben Fälle prüft das Handy (app/src/test/.../ContinueSyncTest.kt)
const fx = JSON.parse(fs.readFileSync(path.join(__dirname, 'fixtures', 'continue-sync.json'), 'utf8'));

test('Weiterschauen: Schlüssel aus Dateiname bzw. Titel', () => {
  for (const c of fx.syncKey) assert.equal(C.syncKey(c.src, c.title), c.key, JSON.stringify(c));
});

test('Weiterschauen: nur Adressen weitergeben, die das andere Gerät öffnen kann', () => {
  for (const c of fx.sharableUrl) assert.equal(C.sharableUrl(c.src), c.url, c.src);
});

test('Weiterschauen: Abgleichsplan', () => {
  for (const c of fx.plan) assert.deepStrictEqual(C.plan(c.local, c.remote), { updates: c.updates, extras: c.extras }, c.name);
});

test('Weiterschauen: Einträge am PC (Bibliothek, Adressen, fertig gesehen)', () => {
  const lib = new FolderLibrary(() => [fx.localItems.shared]);
  const items = C.localItems(fx.localItems.settings, (p) => lib.idIfShared(p));
  const want = fx.localItems.items.map((it) => (it.media && it.media.startsWith('@') ? { ...it, media: idFor(it.media.slice(1)) } : it));
  assert.deepStrictEqual(items, want);
  // Bibliothek: nur Mediendateien in freigegebenen Ordnern, nicht in versteckten
  assert.equal(lib.idIfShared('/home/u/Videos/a/b.mp4'), idFor('/home/u/Videos/a/b.mp4'));
  assert.equal(lib.idIfShared('/home/u/Videos/.privat/b.mp4'), null);
  assert.equal(lib.idIfShared('/home/u/Videos2/b.mp4'), null);
  assert.equal(lib.idIfShared('/home/u/Videos/notiz.txt'), null);
  assert.equal(lib.idIfShared('https://x/y.mp4'), null);
  // höchstens 20, neueste zuerst wie „Zuletzt geöffnet“
  const many = { recent: [], positions: {}, posAt: {} };
  for (let i = 0; i < 30; i++) { const s = `/v/f${i}.mkv`; many.recent.push({ src: s, title: 'f' + i, kind: 'file' }); many.positions[s] = 100 + i; }
  const l = C.localItems(many, () => null);
  assert.equal(l.length, 20);
  assert.equal(l[0].key, 'f0');
});

test('Weiterschauen: /api/continue nur gekoppelt, ältere Gegenstellen ergeben []', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-cont-'));
  const store = new PairingStore(path.join(dir, 'pairing.json'));
  const asked = [];
  const items = [{ key: 'serie s01e02', title: 'Serie.S01E02', position: 600000, duration: 1500000, updated: 1765000000000, media: 'abc' }];
  const server = new FluxServer({
    store, library: null, port: 0, host: '127.0.0.1',
    info: () => ({ name: 'PC', platform: 'windows', version: '3.5.0' }),
    continueList: async (c) => { asked.push(c.name); return items; }
  });
  await server.start();
  const old = new FluxServer({ store, library: null, port: 0, host: '127.0.0.1', info: () => ({ name: 'alt', platform: 'windows', version: '3.4.0' }) });
  try {
    const info = await client.info('127.0.0.1', server.port);
    assert.ok(info.features.includes('continue'));
    const r = await request('GET', '127.0.0.1', server.port, '/api/continue');
    assert.equal(r.status, 401);
    const token = store.addClient('handy-1', 'Handy', 'android');
    const peer = { host: '127.0.0.1', port: server.port, token };
    assert.deepStrictEqual(await client.continueList(peer), items);
    assert.deepStrictEqual(asked, ['Handy']);
    // Server ohne continueList: leere Liste
    await old.start();
    assert.deepStrictEqual(await client.continueList({ host: '127.0.0.1', port: old.port, token }), []);
  } finally {
    server.stop();
    old.stop();
  }
});
