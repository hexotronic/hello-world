'use strict';
// „Gemeinsam schauen“: Einladung, Abgleich-Regeln, Runde über echtes HTTP (FluxLink-Server) mit zwei Gästen –
// Uhrenabgleich, nur dieses eine Video, Steuerrechte, Chat, Reaktionen, Warten beim Puffern, Entfernen, eigene Geräte.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const { FluxServer } = require('../src/main/lan/server');
const { PairingStore } = require('../src/main/lan/pairing');
const { PartyHost, PartyClient, WAIT_MS } = require('../src/main/party');
const P = require('../src/renderer/player/party-protocol');

const KEY = '0123456789abcdef0123456789abcdef';

test('Einladungen und Abgleich-Regeln', () => {
  const inv = P.makeInvite(['192.168.1.20', '100.101.5.7', 'pc.tail1234.ts.net', 'böse/host'], 47821, KEY);
  assert.strictEqual(inv, `http://100.101.5.7:47821/party/${KEY}#alt=192.168.1.20,pc.tail1234.ts.net`);
  assert.deepStrictEqual(P.parseInvite('Schau mit: ' + inv + ' bis gleich'), { hosts: ['100.101.5.7', '192.168.1.20', 'pc.tail1234.ts.net'], port: 47821, key: KEY });
  assert.deepStrictEqual(P.parseInvite(`http://[fd7a:115c::1]:47822/party/${KEY}/`), { hosts: ['[fd7a:115c::1]'], port: 47822, key: KEY });
  assert.strictEqual(P.parseInvite(`http://host:99999/party/${KEY}`), null);
  assert.strictEqual(P.parseInvite('http://host:47821/party/zu-kurz'), null);
  assert.strictEqual(P.parseInvite('hallo'), null);
  assert.deepStrictEqual(P.parseInvite(`http://a:1/party/${KEY}#alt=x/y,b,a`).hosts, ['a', 'b'], 'ungültige und doppelte Adressen fallen weg');
  assert.throws(() => P.makeInvite([], 1, KEY), /Adresse/);
  assert.ok(P.isMeshAddress('100.64.0.1') && P.isMeshAddress('100.127.255.1') && !P.isMeshAddress('100.128.0.1') && !P.isMeshAddress('10.0.0.1'));

  // Soll-Stelle beim Gastgeber
  assert.strictEqual(P.predict({ playing: false, pos: 10, at: 0, rate: 1 }, 5000), 10);
  assert.strictEqual(P.predict({ playing: true, pos: 10, at: 1000, rate: 1.5 }, 3000), 13);
  // Abgleich: kleine Abweichung → Tempo, große → springen, Pause → genau hinstellen
  assert.deepStrictEqual(P.syncAdvice(10, 10.05, true, 1), { seek: null, rate: 1 });
  assert.deepStrictEqual(P.syncAdvice(10.4, 10, true, 1), { seek: null, rate: 1.08 });
  assert.deepStrictEqual(P.syncAdvice(10, 10.1, true, 1), { seek: null, rate: 0.95 });
  assert.deepStrictEqual(P.syncAdvice(20, 10, true, 1), { seek: 20, rate: 1 });
  assert.deepStrictEqual(P.syncAdvice(10, 10.2, false, 1.25), { seek: null, rate: 1.25 });
  assert.deepStrictEqual(P.syncAdvice(10, 11, false, 1), { seek: 10, rate: 1 });
  // Uhrenabgleich: Probe mit kürzester Laufzeit
  assert.deepStrictEqual(P.clockOffset([{ t0: 0, server: 5100, t1: 200 }, { t0: 1000, server: 6010, t1: 1020 }, { t0: 5, server: 1, t1: 1 }]), { rtt: 20, offset: 5000 });
  assert.strictEqual(P.cleanName('  Anna‮\u0007  Müller  '.repeat(1)), 'Anna Müller');
  assert.strictEqual(P.cleanName('', 'Gast'), 'Gast');
  assert.strictEqual(P.cleanChat('  hi\u0000\n\n\n\nda '), 'hi\n\nda');
  assert.strictEqual(P.cleanChat('   '), null);
  assert.strictEqual(P.cleanChat('x'.repeat(900)).length, P.MAX_CHAT);
});

function raw(port, p, headers = {}, method = 'GET') {
  return new Promise((resolve, reject) => {
    const req = http.request({ host: '127.0.0.1', port, path: p, method, headers }, (res) => {
      const c = [];
      res.on('data', (d) => c.push(d));
      res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(c) }));
    });
    req.on('error', reject);
    req.end();
  });
}

/** wartet auf ein Ereignis (mit Bedingung) */
function next(em, name, pred = () => true, ms = 8000) {
  return new Promise((resolve, reject) => {
    const t = setTimeout(() => { em.removeListener(name, on); reject(new Error('kein ' + name)); }, ms);
    function on(ev) { if (pred(ev)) { clearTimeout(t); em.removeListener(name, on); resolve(ev); } }
    em.on(name, on);
  });
}

async function setup(skew = 0) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-party-'));
  const file = path.join(dir, 'Film (2024).mkv');
  const data = Buffer.alloc(300000);
  for (let i = 0; i < data.length; i++) data[i] = (i * 7) % 253;
  fs.writeFileSync(file, data);
  fs.writeFileSync(path.join(dir, 'Film (2024).de.srt'), '1\n00:00:01,000 --> 00:00:02,000\nHallo\n');
  const store = new PairingStore(path.join(dir, 'pairing.json'));
  const host = new PartyHost({ name: () => 'Wohnzimmer-PC', platform: 'windows', now: () => Date.now() + skew, isPaired: (t) => store.clientForToken(t) });
  const server = new FluxServer({ store, library: null, info: () => ({ name: 'Wohnzimmer-PC', platform: 'windows', version: 't' }), port: 0, host: '127.0.0.1', party: () => host });
  await server.start();
  return { dir, file, data, store, host, server };
}

test('Runde: beitreten, nur dieses Video, Abgleich, Rechte, Chat, Reaktionen, Warten, Entfernen', { timeout: 60000 }, async () => {
  const { file, data, store, host, server } = await setup(5000);
  const clients = [];
  try {
    const { key } = host.start({ src: file, title: 'Film (2024)', name: 'Film (2024).mkv', duration: 5400, subs: [{ label: 'Deutsch · SRT', lang: 'Deutsch', path: file.replace('.mkv', '.de.srt'), name: 'Film (2024).de.srt' }] }, { playing: false, pos: 12 });
    const invite = P.makeInvite(['nicht-da.invalid', '127.0.0.1'], server.port, key);
    // Einladung im Browser: kurze Anleitung
    const page = await raw(server.port, `/party/${key}`, { Accept: 'text/html' });
    assert.match(page.body.toString(), /Einladung zu „Film \(2024\)“/);
    assert.strictEqual((await raw(server.port, `/party/${'f'.repeat(32)}/time`)).status, 404);

    const anna = new PartyClient({ name: 'Anna', platform: 'android', device: 'anna-handy-1' });
    const ben = new PartyClient({ name: 'Ben‮', platform: 'windows', device: 'ben-pc-0001' });
    clients.push(anna, ben);
    const hello = await anna.join(invite);
    await ben.join(invite);
    assert.strictEqual(anna.base, `http://127.0.0.1:${server.port}`, 'erreichbare Adresse gewählt');
    assert.strictEqual(hello.title, 'Film (2024)');
    assert.strictEqual(hello.host.name, 'Wohnzimmer-PC');
    assert.strictEqual(hello.you.name, 'Anna');
    assert.strictEqual(hello.you.own, false);
    assert.strictEqual(hello.you.control, true, 'anfangs dürfen alle steuern');
    assert.deepStrictEqual(hello.media.subs, [{ i: 0, label: 'Deutsch · SRT', lang: 'Deutsch', name: 'Film (2024).de.srt' }]);
    // Uhr des Gastgebers geht 5 s vor
    assert.ok(Math.abs(anna.offset - 5000) < 50, 'Versatz ' + anna.offset);
    await next(ben, 'members', (e) => e.members.length === 3).catch(() => {});
    assert.deepStrictEqual(host.memberList().map((m) => m.name), ['Wohnzimmer-PC', 'Anna', 'Ben']);

    // nur dieses Video (mit Spulen), Untertitel; sonst nichts
    const mu = new URL(anna.mediaUrl());
    assert.match(mu.pathname, /\/media\/Film%20\(2024\)\.mkv$/);
    const part = await raw(server.port, mu.pathname + mu.search, { Range: 'bytes=1000-1999' });
    assert.strictEqual(part.status, 206);
    assert.ok(part.body.equals(data.subarray(1000, 2000)));
    const su = new URL(anna.subUrl(0));
    assert.match((await raw(server.port, su.pathname + su.search)).body.toString(), /Hallo/);
    assert.strictEqual((await raw(server.port, mu.pathname + '?m=' + 'a'.repeat(32))).status, 403);
    assert.strictEqual((await raw(server.port, '/api/library?t=' + anna.member)).status, 401, 'keine Bibliothek für Gäste');
    assert.strictEqual((await raw(server.port, `/party/${key}/sub/5?m=${anna.member}`)).status, 404);

    // Gastgeber spielt ab → Gäste bekommen den Zustand
    const st = next(anna, 'state');
    assert.ok(host.update({ playing: true, pos: 12, rate: 1 }));
    const ev = await st;
    assert.strictEqual(ev.action, 'play');
    assert.ok(Math.abs(P.predict(ev.state, anna.hostNow()) - 12) < 0.3);
    assert.strictEqual(host.update({ playing: true, pos: host.predicted() + 0.2 }), false, 'kleine Abweichung wird nicht verteilt');

    // Gast pausiert → Gastgeber-Player bekommt den Befehl, der andere Gast den Zustand (mit Namen)
    const cmd = next(host, 'command');
    const seen = next(ben, 'state', (e) => e.action === 'pause');
    await anna.act('pause', { pos: host.predicted() });
    assert.strictEqual((await cmd).type, 'pause');
    assert.strictEqual((await seen).by.name, 'Anna');
    await anna.act('seek', { pos: 99999 });
    assert.strictEqual(host.state.pos, 5400, 'nicht hinter das Ende');

    // Steuerrechte: nur Gastgeber; einzeln erlauben
    host.setAllControl(false);
    await next(anna, 'members', (e) => e.allControl === false);
    await assert.rejects(anna.act('play'), (e) => e.status === 403 && /Gastgeber/.test(e.message));
    host.setControl(anna.id, true);
    await anna.act('play');
    await assert.rejects(ben.act('pause'), (e) => e.status === 403);
    assert.strictEqual(host.state.playing, true);

    // Chat und Reaktionen (gesäubert, gebremst)
    const chat = next(ben, 'chat', (e) => e.msg.from === anna.id);
    await anna.act('chat', { text: '  Gleich kommt die beste Stelle! \u0000 ' });
    assert.strictEqual((await chat).msg.text, 'Gleich kommt die beste Stelle!');
    await assert.rejects(anna.act('chat', { text: '   ' }), (e) => e.status === 400);
    const react = next(ben, 'react');
    await anna.act('react', { emoji: '😂' });
    assert.deepStrictEqual([(await react).emoji, (await react).name], ['😂', 'Anna']);
    await assert.rejects(anna.act('react', { emoji: '<script>' }), (e) => e.status === 400);
    let limited = false;
    for (let i = 0; i < 10 && !limited; i++) await anna.act('chat', { text: 'x' + i }).catch((e) => { limited = e.status === 429; });
    assert.ok(limited, 'zu viele Nachrichten werden gebremst');
    const hostMsg = next(anna, 'chat', (e) => e.msg.from === 'host');
    host.say('Popcorn ist fertig');
    assert.strictEqual((await hostMsg).msg.name, 'Wohnzimmer-PC');

    // Puffern: alle warten auf Ben, danach geht es von selbst weiter
    const wait = next(host, 'command', (c) => c.auto && c.type === 'pause', WAIT_MS + 4000);
    const waitState = next(anna, 'state', (e) => e.action === 'wait', WAIT_MS + 4000);
    await ben.act('status', { buffering: true });
    const w = await wait;
    assert.deepStrictEqual(w.waiting, ['Ben']);
    assert.deepStrictEqual((await waitState).waiting, ['Ben']);
    assert.strictEqual(host.state.playing, false);
    const resume = next(anna, 'state', (e) => e.action === 'resume');
    await ben.act('status', { buffering: false });
    await resume;
    assert.strictEqual(host.state.playing, true);

    // eigenes Gerät (gekoppelt): ohne Einschränkung, darf steuern
    const token = store.addClient('handy-id', 'Mein Handy', 'android');
    const own = new PartyClient({ name: 'Mein Handy', platform: 'android', device: 'mein-handy-01', pairedToken: () => token });
    clients.push(own);
    const ownHello = await own.join(invite);
    assert.strictEqual(ownHello.you.own, true);
    assert.strictEqual(ownHello.you.control, true);
    const info = JSON.parse((await raw(server.port, '/api/party', { Authorization: 'Bearer ' + token })).body);
    assert.deepStrictEqual([info.active, info.key, info.title], [true, key, 'Film (2024)']);

    // anderes Video (nächste Folge)
    const media = next(anna, 'media');
    host.setMedia({ src: file, title: 'Folge 2', name: 'Folge 2.mkv' }, { playing: true, pos: 0 });
    assert.strictEqual((await media).media.title, 'Folge 2');
    assert.match(anna.mediaUrl(), /Folge%202\.mkv\?m=[0-9a-f]+&v=2$/);

    // entfernen: Ben fliegt raus und kommt nicht wieder rein
    const kicked = next(ben, 'end');
    host.kick(ben.id);
    assert.deepStrictEqual(await kicked, { reason: 'Du wurdest aus der Runde entfernt.', kicked: true });
    await assert.rejects(new PartyClient({ name: 'Ben2' }).join(invite), /entfernt/);

    // gehen und beenden
    await own.leave();
    assert.ok(!host.memberList().some((m) => m.name === 'Mein Handy'));
    const ended = next(anna, 'end');
    host.end();
    assert.match((await ended).reason, /beendet/);
    assert.strictEqual((await raw(server.port, `/party/${key}`)).status, 404);
    assert.deepStrictEqual(JSON.parse((await raw(server.port, '/api/party', { Authorization: 'Bearer ' + token })).body), { active: false });
  } finally {
    for (const c of clients) c.close();
    host.end();
    server.stop();
  }
});

test('Gast kommt nach Verbindungsabbruch wieder (gleicher Platz)', { timeout: 30000 }, async () => {
  const { file, host, server } = await setup();
  try {
    const { key } = host.start({ src: file, title: 'Film', name: 'Film.mkv' }, { playing: true, pos: 0 });
    const invite = P.makeInvite(['127.0.0.1'], server.port, key);
    const a = new PartyClient({ name: 'Anna', device: 'anna-handy-1' });
    await a.join(invite);
    const id = a.id;
    a.close();
    const b = new PartyClient({ name: 'Anna', device: 'anna-handy-1' });
    await b.join(invite);
    assert.strictEqual(b.id, id, 'gleicher Platz in der Runde');
    assert.strictEqual(host.memberList().length, 2);
    // Ereignisstrom bricht ab (z. B. WLAN weg): der Gast verbindet sich neu und bekommt den Stand
    const again = next(b, 'hello');
    for (const s of host.members.get(id).streams) s.destroy();
    await again;
    b.close();
  } finally { host.end(); server.stop(); }
});
