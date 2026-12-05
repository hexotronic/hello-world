'use strict';
// SMB-Client gegen einen echten Samba-Server (so wie auf UGREEN/UGOS-NAS): Anmeldung, Signatur, Verschlüsselung,
// alte Protokolle, Gast, Freigabenliste (auch sehr viele), große Ordner, Lesen, Verbindungsabbruch.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const samba = require('./fixtures/samba');
const { SmbClient } = require('../src/main/nas/smb');
const sc = require('../src/main/nas/crypto');

const skip = samba.available() ? false : 'smbd/Root nicht verfügbar';

async function withServer(opts, fn) {
  const s = await samba.start(opts);
  try { return await fn(s); } finally { await s.stop(); }
}

function fill(s, size = 2 * 1024 * 1024 + 4321) {
  const data = crypto.randomBytes(size);
  fs.mkdirSync(path.join(s.dir('Filme'), 'Sommer 2024'), { recursive: true });
  fs.writeFileSync(path.join(s.dir('Filme'), 'Sommer 2024', 'Strand – Tag 1 ä.mkv'), data);
  fs.writeFileSync(path.join(s.dir('Filme'), 'Strand – Tag 1 ä.srt'), '1\n00:00:01,000 --> 00:00:02,000\nHallo\n');
  fs.writeFileSync(path.join(s.dir('Filme'), '.versteckt'), 'x');
  fs.writeFileSync(path.join(s.dir('Öffentlich'), 'frei.mp4'), 'hallo');
  return data;
}

async function check(s, client, data) {
  const info = await client.connect();
  const shares = (await client.shares()).map((x) => x.name);
  assert.deepStrictEqual(shares.sort(), ['Filme', 'Serien', 'Öffentlich'].sort());
  const root = await client.readdir('Filme', '');
  assert.deepStrictEqual(root.map((e) => e.name + (e.dir ? '/' : '')).sort(), ['.versteckt', 'Sommer 2024/', 'Strand – Tag 1 ä.srt'].sort());
  assert.ok(root.find((e) => e.name === '.versteckt').hidden);
  const f = await client.open('Filme', 'Sommer 2024/Strand – Tag 1 ä.mkv');
  assert.strictEqual(f.size, data.length);
  assert.ok((await f.read(0, f.size)).equals(data), 'ganze Datei');
  assert.ok((await f.read(1234567, 300001)).equals(data.subarray(1234567, 1234567 + 300001)), 'Ausschnitt');
  assert.strictEqual((await f.read(data.length - 10, 100)).length, 10, 'kürzer am Ende');
  assert.strictEqual((await f.read(data.length + 5, 100)).length, 0, 'hinter dem Ende');
  await f.close();
  const st = await client.stat('Filme', 'Sommer 2024');
  assert.ok(st.dir);
  return info;
}

test('SMB 3.1.1 mit Benutzer: Freigaben, Ordner, Lesen; Signatur der Anmeldung geprüft', { skip }, async () => {
  await withServer({}, async (s) => {
    const data = fill(s);
    const c = new SmbClient({ host: '127.0.0.1', port: s.port, user: s.user, password: s.pass });
    const info = await check(s, c, data);
    assert.strictEqual(info.dialect, 0x0311);
    assert.strictEqual(info.guest, false);
    assert.match(info.serverGuid, /^[0-9a-f]{32}$/);
    await c.close();
  });
});

test('Samba verlangt Signatur (wie bei vielen NAS-Voreinstellungen) – SMB 3.1.1, 3.0, 2.1, 2.0.2', { skip }, async () => {
  for (const [maxProtocol, dialect] of [['SMB3', 0x0311], ['SMB3_00', 0x0300], ['SMB2_10', 0x0210], ['SMB2_02', 0x0202]]) {
    await withServer({ signing: true, maxProtocol }, async (s) => {
      const data = fill(s);
      const c = new SmbClient({ host: '127.0.0.1', port: s.port, user: s.user, password: s.pass });
      const info = await check(s, c, data);
      assert.strictEqual(info.dialect, dialect, maxProtocol);
      assert.ok(info.signed, 'signiert ' + maxProtocol);
      await c.close();
    });
  }
});

test('Verschlüsselung erzwungen: AES-128-GCM (3.1.1) und AES-128-CCM (3.0.2), auch mit eigenem CCM wie in Electron', { skip }, async () => {
  await withServer({ encrypt: true }, async (s) => {
    const data = fill(s);
    const c = new SmbClient({ host: '127.0.0.1', port: s.port, user: s.user, password: s.pass });
    const info = await check(s, c, data);
    assert.ok(info.encrypted);
    assert.strictEqual(info.cipher, 2);
    await c.close();
    for (const native of [true, false]) {
      sc._setNativeCcm(native);
      try {
        const c2 = new SmbClient({ host: '127.0.0.1', port: s.port, user: s.user, password: s.pass, maxDialect: 0x0302 });
        const i2 = await check(s, c2, data);
        assert.strictEqual(i2.dialect, 0x0302);
        assert.strictEqual(i2.cipher, 1);
        assert.ok(i2.encrypted);
        await c2.close();
      } finally { sc._setNativeCcm(null); }
    }
  });
});

test('Gast ohne Anmeldung: öffentliche Freigabe lesbar, geschützte mit klarer Meldung; falsches Passwort', { skip }, async () => {
  await withServer({}, async (s) => {
    fill(s);
    const g = new SmbClient({ host: '127.0.0.1', port: s.port });
    const info = await g.connect();
    assert.ok(info.guest);
    assert.deepStrictEqual((await g.readdir('Öffentlich', '')).map((e) => e.name), ['frei.mp4']);
    await assert.rejects(g.readdir('Filme', ''), /Kein Zugriff|Freigabe nicht gefunden/);
    await g.close();
    const bad = new SmbClient({ host: '127.0.0.1', port: s.port, user: s.user, password: 'falsch' });
    await assert.rejects(bad.connect(), /Benutzername oder Passwort falsch/);
    const c = new SmbClient({ host: '127.0.0.1', port: s.port, user: s.user, password: s.pass });
    await assert.rejects(c.readdir('Gibtsnicht', ''), /Freigabe nicht gefunden/);
    await assert.rejects(c.readdir('Filme', 'fehlt'), /nicht gefunden/);
    await c.close();
  });
});

test('Viele Freigaben (Antwort in mehreren RPC-Fragmenten) und sehr große Ordner', { skip }, async () => {
  const many = {};
  for (let i = 0; i < 120; i++) many[`Ordner Nummer ${String(i).padStart(3, '0')} mit langem Namen`] = 'x' + i;
  await withServer({ shares: many }, async (s) => {
    const dir = path.join(s.dir('Serien'), 'Staffel');
    fs.mkdirSync(dir);
    for (let i = 0; i < 4000; i++) fs.writeFileSync(path.join(dir, `Folge ${String(i).padStart(4, '0')} – ein ziemlich langer Dateiname.mkv`), '');
    const c = new SmbClient({ host: '127.0.0.1', port: s.port, user: s.user, password: s.pass });
    const shares = await c.shares();
    assert.strictEqual(shares.length, 123);
    assert.ok(shares.some((x) => x.name === 'Ordner Nummer 119 mit langem Namen'));
    const list = await c.readdir('Serien', 'Staffel');
    assert.strictEqual(list.length, 4000);
    assert.strictEqual(new Set(list.map((e) => e.name)).size, 4000);
    await c.close();
  });
});

test('Durchsatz und Verbindungsabbruch mitten im Lesen', { skip }, async () => {
  await withServer({ signing: true }, async (s) => {
    const data = fill(s, 64 * 1024 * 1024);
    const c = new SmbClient({ host: '127.0.0.1', port: s.port, user: s.user, password: s.pass });
    const f = await c.open('Filme', 'Sommer 2024/Strand – Tag 1 ä.mkv');
    const t0 = Date.now();
    const got = [];
    for (let o = 0; o < f.size; o += 8 * 1024 * 1024) got.push(await f.read(o, 8 * 1024 * 1024));
    const ms = Date.now() - t0;
    assert.ok(Buffer.concat(got).equals(data));
    const mbit = (data.length * 8) / (ms / 1000) / 1e6;
    console.log(`SMB lesen (signiert): ${Math.round(mbit)} MBit/s`);
    assert.ok(mbit > 200, 'mindestens 200 MBit/s über Loopback');
    // Verbindung hart trennen – nächstes Lesen verbindet und öffnet neu
    c.sock.destroy();
    assert.ok((await f.read(5000000, 100000)).equals(data.subarray(5000000, 5100000)));
    await f.close();
    await c.close();
  });
});
