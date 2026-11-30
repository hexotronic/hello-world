'use strict';
const test = require('node:test');
const assert = require('node:assert');
const http = require('http');
const { FluxServer } = require('../src/main/lan/server');
const { PairingStore } = require('../src/main/lan/pairing');
const { client } = require('../src/main/lan/client');
const P = require('../src/renderer/player/mirror-protocol');

test('Paketformat: bauen und stückweise lesen', () => {
  const frame = new Uint8Array([0, 0, 0, 1, 0x67, 0x64, 0x00, 0x28, 0xac, 0, 0, 0, 1, 0x68, 0xee, 0, 0, 1, 0x65, 1, 2, 3]);
  const stream = [P.header(), P.configPacket({ video: { codec: 'avc', width: 1920, height: 1080, fps: 60 }, audio: { rate: 48000, channels: 2, format: 's16le' } }, 0),
    P.videoPacket(5_000_123_456, true, frame), P.packet('A', 5_000_200_000, new Uint8Array([1, 2, 3, 4])), P.packet('E', 0)];
  const all = new Uint8Array(stream.reduce((n, b) => n + b.length, 0));
  let o = 0;
  for (const b of stream) { all.set(b, o); o += b.length; }
  const parser = new P.MirrorParser();
  const got = [];
  for (let i = 0; i < all.length; i += 7) got.push(...parser.push(all.subarray(i, i + 7))); // in kleinen Stücken
  assert.deepEqual(got.map((p) => p.type), ['C', 'V', 'A', 'E']);
  assert.equal(got[0].config.video.width, 1920);
  assert.equal(got[1].key, true);
  assert.equal(got[1].ts, 5_000_123_456, '64-Bit-Zeitstempel');
  assert.deepEqual([...got[1].frame], [...frame]);
  assert.deepEqual([...got[2].data], [1, 2, 3, 4]);
  assert.equal(P.avcCodecString(frame), 'avc1.640028');
  assert.throws(() => new P.MirrorParser().push(new Uint8Array([1, 2, 3, 4, 5])), /Kein FluxLink/);
});

function readStream(port, path, onPackets) {
  return new Promise((resolve, reject) => {
    const parser = new P.MirrorParser();
    const packets = [];
    const req = http.get({ host: '127.0.0.1', port, path }, (res) => {
      res.on('data', (c) => { if (res.statusCode !== 200) return; const ps = parser.push(c); packets.push(...ps); if (onPackets) onPackets(packets, req); });
      res.on('end', () => resolve({ status: res.statusCode, packets, type: res.headers['content-type'] }));
    });
    req.on('error', reject);
  });
}

test('Server: Spiegelstrom an mehrere Empfänger, Start beim Schlüsselbild, /api/mirror', async () => {
  const store = new PairingStore(null);
  const mirrored = [];
  const srv = new FluxServer({ store, library: null, port: 0, host: '127.0.0.1', info: () => ({ name: 'PC', platform: 'windows', version: '1' }), onMirror: async (p) => { mirrored.push(p); return true; } });
  await srv.start();
  try {
    const { key, hub } = srv.createMirror();
    let needKey = 0;
    hub.on('need-key', () => needKey++);
    hub.setConfig({ video: { codec: 'avc', width: 64, height: 64, fps: 30 }, audio: null, title: 'Test' });
    const a = readStream(srv.port, '/mirror/' + key);
    const b = readStream(srv.port, '/mirror/' + key);
    while (hub.count < 2) await new Promise((r) => setTimeout(r, 10));
    assert.ok(needKey >= 2, 'neue Empfänger fordern ein Schlüsselbild an');
    // Empfänger fordert nach verworfenen Bildern ein Schlüsselbild an (gedrosselt)
    const before = needKey;
    const post = (path) => new Promise((resolve, reject) => {
      const r = http.request({ host: '127.0.0.1', port: srv.port, path, method: 'POST' }, (res) => { res.resume(); res.on('end', () => resolve(res.statusCode)); });
      r.on('error', reject);
      r.end();
    });
    assert.equal(await post('/mirror/' + key + '/key'), 200);
    assert.equal(await post('/mirror/' + key + '/key'), 200);
    assert.equal(needKey, before + 1, 'zweite Anfrage innerhalb von 300 ms gedrosselt');
    assert.equal(await post('/mirror/falsch/key'), 404);
    hub.video(1000, false, new Uint8Array([9])); // vor dem Schlüsselbild -> verworfen
    hub.video(2000, true, new Uint8Array([1, 1]));
    hub.video(3000, false, new Uint8Array([2]));
    hub.audio(3000, new Uint8Array([7, 7]));
    await new Promise((r) => setTimeout(r, 50));
    hub.end();
    const [ra, rb] = await Promise.all([a, b]);
    for (const r of [ra, rb]) {
      assert.equal(r.status, 200);
      assert.equal(r.type, 'application/x-fluxmirror');
      assert.deepEqual(r.packets.map((p) => p.type + (p.type === 'V' ? p.ts : '')), ['C', 'V2000', 'V3000', 'A', 'E']);
    }
    srv.endMirror(key);
    assert.equal((await readStream(srv.port, '/mirror/' + key)).status, 404, 'beendet');
    assert.equal(await post('/mirror/' + key + '/key'), 404);
    // Empfänger bitten, einen Strom zu zeigen
    const { token } = await client.pair({ host: '127.0.0.1', port: srv.port }, store.code, { id: 'x', name: 'Handy' });
    await client.mirror({ host: '127.0.0.1', port: srv.port, token }, { url: 'http://10.0.0.5:47821/mirror/abc', title: 'Live' });
    assert.deepEqual(mirrored, [{ url: 'http://10.0.0.5:47821/mirror/abc', title: 'Live' }]);
    await assert.rejects(client.mirror({ host: '127.0.0.1', port: srv.port, token }, { url: 'file:///etc/passwd' }), /Ungültige Adresse/);
    const info = await client.info('127.0.0.1', srv.port);
    assert.ok(info.features.includes('mirror'));
  } finally { srv.stop(); }
});

test('Verteiler: langsamer Empfänger wird bis zum nächsten Schlüsselbild übersprungen', () => {
  const { MirrorHub, MAX_BACKLOG } = require('../src/main/lan/mirror-hub');
  const hub = new MirrorHub();
  const written = [];
  const fake = { writableLength: 0, write: (b) => written.push(b.length), writeHead() {}, on() {}, end() {}, socket: null };
  hub.attach({ on() {} }, fake);
  let need = 0;
  hub.on('need-key', () => need++);
  hub.video(1, true, new Uint8Array(10));
  const n = written.length;
  fake.writableLength = MAX_BACKLOG + 1;
  hub.video(2, false, new Uint8Array(10));
  assert.equal(written.length, n, 'nicht geschrieben');
  assert.equal(need, 1, 'Schlüsselbild angefordert');
  fake.writableLength = 0;
  hub.video(3, false, new Uint8Array(10));
  assert.equal(written.length, n, 'Zwischenbilder weiter verworfen');
  hub.video(4, true, new Uint8Array(10));
  assert.equal(written.length, n + 1, 'ab Schlüsselbild wieder dabei');
});

test('Gleichmäßiger Sendetakt, Ausgleichspuffer, Bitraten-Regler', () => {
  assert.equal(P.mirrorStride(60), 1);
  assert.equal(P.mirrorStride(120), 2);
  assert.equal(P.mirrorStride(144), 3); // 48 fps statt 2/3-Wechsel
  assert.equal(P.mirrorStride(165), 3);
  assert.equal(P.mirrorStride(90), 2);
  assert.equal(P.mirrorStride(0), 1);

  // Pakete alle 16,7 ms mit WLAN-Schwankung ±20 ms: alle Bilder werden gleichmäßig (Abstand 16,7 ms) angezeigt
  const clock = new P.PlayoutClock({ start: 80 });
  let seed = 7;
  const rnd = () => { seed = (seed * 1103515245 + 12345) % 2147483648; return seed / 2147483648; };
  const due = [];
  let late = 0;
  for (let i = 0; i < 600; i++) {
    const ts = 1_000_000 + i * 16_667; // µs beim Sender
    const arrival = 5000 + i * 16.667 + rnd() * 40; // ms beim Empfänger
    const d = clock.arrive(ts, arrival);
    if (d < arrival) late++;
    due.push(d);
  }
  const gaps = due.slice(1).map((d, i) => d - due[i]);
  const steady = gaps.slice(50).filter((g) => Math.abs(g - 16.667) > 0.01).length;
  assert.ok(steady < 5, 'gleichmäßige Abstände nach der Einschwingphase (Ausreißer: ' + steady + ')');
  assert.ok(late < 10, 'kaum verspätete Bilder: ' + late);
  assert.ok(clock.delay >= 50 && clock.delay <= 250);

  // Bitrate: Stau -> runter, ruhige Leitung -> langsam wieder hoch
  const g = new P.BitrateGovernor(12_000_000);
  assert.equal(g.update(1_000_000, 10_000), 8_400_000);
  assert.equal(g.update(1_000_000, 10_500), null, 'nicht zu oft');
  assert.equal(g.update(1_000_000, 12_000), 5_880_000);
  let r = null;
  for (let t = 13_000; t < 40_000 && !r; t += 500) r = g.update(0, t);
  assert.ok(r > 5_880_000 && r <= 12_000_000);
});

test('Übertragungs-Einstellungen: Grenzen, Profile, Größe, Bitrate, Puffer', () => {
  const d = P.streamSettings(undefined);
  assert.equal(d.preset, 'balanced');
  const s = P.streamSettings({ fps: 7, bitrate: -3, keyframeSec: 99.6, audioOffsetMs: -900, bufferMin: 900, bufferMax: 100, codec: 'x', fit: 'cover', dropLate: 'ja', resolution: 999 });
  assert.equal(s.fps, 10);
  assert.equal(s.bitrate, 0);
  assert.equal(s.keyframeSec, 30);
  assert.equal(s.audioOffsetMs, -500);
  assert.equal(s.bufferMin, 100, 'Minimum nie über Maximum');
  assert.equal(s.codec, 'auto');
  assert.equal(s.fit, 'cover');
  assert.equal(s.dropLate, true);
  assert.equal(s.resolution, 1080);
  assert.equal(s.preset, 'custom');
  for (const name of Object.keys(P.STREAM_PRESETS)) assert.equal(P.applyStreamPreset(s, name).preset, name);
  assert.equal(P.applyStreamPreset(s, 'latency').fit, 'cover', 'Profil ändert nur seine eigenen Werte');
  assert.equal(P.setStreamValue(d, 'fps', 30).preset, 'custom');
  assert.deepEqual(P.encodeSize(1080, 2400, 1080, 16), [864, 1920]);
  assert.deepEqual(P.encodeSize(1280, 720, 1080, 2), [1280, 720], 'nie größer als die Quelle');
  assert.deepEqual(P.encodeSize(3840, 2160, 720, 2), [1280, 720]);
  assert.equal(P.targetBitrate({ ...d, bitrate: 25 }, 1920, 1080, 60), 25e6);
  assert.equal(P.targetBitrate(d, 1920, 1080, 60), 14929920);
  assert.deepEqual(P.clockOptions({ ...d, bufferMode: 'fixed', bufferMs: 300 }), { start: 300, min: 300, max: 300 });
  assert.deepEqual(P.clockOptions({ ...d, bufferMs: 10 }), { start: 50, min: 50, max: 250 });
  // Puffer-Grenzen live ändern
  const c = new P.PlayoutClock({ start: 80 });
  c.arrive(1_000_000, 5000);
  c.setLimits(200, 200);
  assert.equal(c.delay, 200);
  assert.equal(c.time(1_000_000), 5000 + 200);
  // fester Puffer wächst nicht bei verspäteten Paketen
  c.arrive(1_100_000, 5400);
  assert.equal(c.delay, 200);
  // Messung pro Sekunde
  const m = new P.RateMeter();
  for (let t = 0; t < 2000; t += 20) m.add(t, 100);
  assert.equal(m.rate(2000), 5000);
});
