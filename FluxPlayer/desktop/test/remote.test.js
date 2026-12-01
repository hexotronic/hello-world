'use strict';
const test = require('node:test');
const assert = require('node:assert');
const { FluxServer } = require('../src/main/lan/server');
const { PairingStore } = require('../src/main/lan/pairing');
const { client } = require('../src/main/lan/client');
const RP = require('../src/renderer/player/remote-protocol');
const W = require('../src/main/remote/inject-win');
const { ScreenHost } = require('../src/main/remote/host');

test('Eingabe-Ereignisse prüfen und normalisieren', () => {
  assert.deepEqual(RP.normalizeEvent({ t: 'move', x: 1.5, y: -2 }), { t: 'move', x: 1, y: 0 });
  assert.equal(RP.normalizeEvent({ t: 'move', x: 'a', y: 1 }), null);
  assert.deepEqual(RP.normalizeEvent({ t: 'down', b: 2, x: 0.5, y: 0.5 }), { t: 'down', b: 2, x: 0.5, y: 0.5 });
  assert.deepEqual(RP.normalizeEvent({ t: 'up' }), { t: 'up', b: 0 });
  assert.equal(RP.normalizeEvent({ t: 'down', b: 7 }), null);
  assert.deepEqual(RP.normalizeEvent({ t: 'wheel', dy: 900 }), { t: 'wheel', dx: 0, dy: 50 });
  assert.equal(RP.normalizeEvent({ t: 'wheel', dx: 0, dy: 0 }), null);
  assert.deepEqual(RP.normalizeEvent({ t: 'key', key: 'A', down: false }), { t: 'key', key: 'a', down: false });
  assert.deepEqual(RP.normalizeEvent({ t: 'key', key: 'ArrowLeft' }), { t: 'key', key: 'ArrowLeft', down: true });
  assert.equal(RP.normalizeEvent({ t: 'key', key: 'rm -rf' }), null);
  assert.deepEqual(RP.normalizeEvent({ t: 'text', s: 'Grüße €\u0007' }), { t: 'text', s: 'Grüße €' });
  assert.equal(RP.normalizeEvent({ t: 'text', s: 'x'.repeat(900) }).s.length, 500);
  assert.deepEqual(RP.normalizeEvent({ t: 'nav', a: 'home' }), { t: 'nav', a: 'home' });
  assert.equal(RP.normalizeEvent({ t: 'nav', a: 'reboot' }), null);
  assert.deepEqual(RP.normalizeEvent({ t: 'rel', dx: 0.01, dy: -3 }), { t: 'rel', dx: 0.01, dy: -1 });
  assert.equal(RP.normalizeEvent({ t: 'exec', cmd: 'calc' }), null);

  // Zeilen in Stücken (auch mitten in UTF-8-Zeichen)
  const sp = new RP.LineSplitter();
  const bytes = Buffer.from('[{"t":"text","s":"ä"}]\n{"t":"move","x":0.1,"y":0.2}\nkaputt\n');
  const lines = [];
  for (let i = 0; i < bytes.length; i += 5) lines.push(...sp.push(bytes.subarray(i, i + 5)));
  assert.equal(lines.length, 3);
  assert.deepEqual(lines.flatMap(RP.eventsFromLine), [{ t: 'text', s: 'ä' }, { t: 'move', x: 0.1, y: 0.2 }]);

  // Tastatur: druckbare Zeichen als Text (Layout des Senders), Kombinationen als Tasten, AltGr als Text
  const kb = (key, mods = {}, down = true) => RP.keyboardEvents({ key, ctrlKey: false, altKey: false, metaKey: false, ...mods }, down);
  assert.deepEqual(kb('ö'), [{ t: 'text', s: 'ö' }]);
  assert.deepEqual(kb('ö', {}, false), []);
  assert.deepEqual(kb('c', { ctrlKey: true }), [{ t: 'key', key: 'c', down: true }]);
  assert.deepEqual(kb('@', { ctrlKey: true, altKey: true, altGraph: true }), [{ t: 'text', s: '@' }]);
  assert.deepEqual(kb('Enter'), [{ t: 'key', key: 'Enter', down: true }]);
  assert.deepEqual(kb('OS'), [{ t: 'key', key: 'Meta', down: true }]);
  assert.deepEqual(kb('Dead'), []);

  // Mauskoordinaten im eingepassten Bild
  const r = RP.containRect({ left: 0, top: 0, width: 1000, height: 1000 }, 1920, 1080);
  assert.equal(Math.round(r.height), 563);
  assert.deepEqual(RP.relPos(r, 500, 500), { x: 0.5, y: 0.5 });
  assert.deepEqual(RP.relPos(r, -10, 2000), { x: 0, y: 1 });
});

test('Windows-Einspeisung: Befehle, Tastencodes, Helfer-Skript, gedrückte Tasten lösen', () => {
  const rect = { x: -1920, y: 0, width: 1920, height: 1080 }; // zweiter Monitor links
  assert.deepEqual(W.toCommands({ t: 'move', x: 0, y: 0 }, rect), ['M -1920 0']);
  assert.deepEqual(W.toCommands({ t: 'down', b: 0, x: 1, y: 1 }, rect), ['M -1 1079', 'D 0']);
  assert.deepEqual(W.toCommands({ t: 'up', b: 2 }, rect), ['U 2']);
  assert.deepEqual(W.toCommands({ t: 'wheel', dx: 0, dy: 1 }, rect), ['W -120 0']);
  assert.deepEqual(W.toCommands({ t: 'rel', dx: 0.01, dy: -0.01 }, rect), ['R 19 -11']);
  assert.deepEqual(W.toCommands({ t: 'key', key: 'Control', down: true }, rect), ['K 162 1']);
  assert.deepEqual(W.toCommands({ t: 'key', key: 'c', down: true }, rect), ['K 67 1']);
  assert.deepEqual(W.toCommands({ t: 'key', key: 'ArrowLeft', down: false }, rect), ['K 37 0']);
  assert.deepEqual(W.toCommands({ t: 'key', key: '#', down: true }, rect), ['C ' + Buffer.from('#').toString('base64') + ' 1']);
  assert.deepEqual(W.toCommands({ t: 'text', s: 'Grüße' }, rect), ['T ' + Buffer.from('Grüße').toString('base64')]);
  assert.deepEqual(W.toCommands({ t: 'nav', a: 'back' }, rect), []);
  const s = W.helperScript();
  assert.match(s, /SendInput/);
  assert.match(s, /SetProcessDpiAwarenessContext/);
  assert.match(s, /KEYEVENTF|dwFlags = 4/);
  assert.ok(Buffer.from(s, 'utf16le').toString('base64').length < 30000, 'passt in eine Windows-Befehlszeile');
  const rec = new W.RecordingInjector();
  rec.send(['K 162 1', 'D 0', 'K 67 1', 'K 67 0']);
  rec.stop();
  assert.deepEqual(rec.commands.slice(4).sort(), ['K 162 0', 'U 0'], 'Strg und Maustaste werden beim Beenden gelöst');
  // Helfer-Prozess (nachgebildet): Befehle erst nach „ready“
  const { EventEmitter } = require('events');
  const written = [];
  const fake = new EventEmitter();
  fake.stdout = new EventEmitter();
  fake.stderr = new EventEmitter();
  fake.stdin = { write: (x) => written.push(x), end() {}, on() {} };
  fake.kill = () => {};
  let args = null;
  const inj = new W.WinInjector((cmd, a) => { args = [cmd, a]; return fake; }).start();
  assert.equal(args[0], 'powershell.exe');
  assert.ok(args[1].includes('-EncodedCommand'));
  inj.send(['M 1 2']);
  assert.deepEqual(written, []);
  fake.stdout.emit('data', Buffer.from('ready\r\n'));
  inj.send(['D 0']);
  assert.deepEqual(written, ['M 1 2\n', 'D 0\n']);
  inj.stop();
  assert.deepEqual(written.slice(2), ['U 0\n', 'Q\n']);
});

function fakeCapture(log) {
  return async ({ hub, title }) => {
    hub.setConfig({ video: { codec: 'avc', width: 64, height: 36, fps: 30 }, audio: null, title });
    const t = setInterval(() => hub.video(Date.now() * 1000, true, new Uint8Array([0, 0, 0, 1, 0x65, 1])), 20);
    log.push('capture');
    return { width: 64, height: 36, rect: { x: 0, y: 0, width: 1920, height: 1080 }, stop: async () => { clearInterval(t); log.push('capture-stop'); } };
  };
}

test('Fernsteuerung über das Netz: Zustimmung, Bild, Eingabekanal, Ende', async () => {
  const store = new PairingStore(null);
  let answer = true;
  const log = [];
  const injectors = [];
  const srv = new FluxServer({ store, library: null, port: 0, host: '127.0.0.1', info: () => ({ name: 'PC', platform: 'windows', version: '1' }) });
  const host = new ScreenHost({
    server: srv,
    name: () => 'PC',
    consent: async (from) => { log.push('frage ' + from.name); return answer; },
    capture: fakeCapture(log),
    injector: () => { const r = new W.RecordingInjector(); injectors.push(r); return r; },
    indicator: ({ from, control }) => { log.push(`hinweis ${from} ${control}`); return { close: () => log.push('hinweis-zu'), ping: () => log.push('hinweis-erneut') }; }
  });
  srv.o.onRemote = (c) => host.request(c);
  await srv.start();
  try {
    const { token } = await client.pair({ host: '127.0.0.1', port: srv.port }, store.code, { id: 'h', name: 'Handy' });
    const peer = { host: '127.0.0.1', port: srv.port, token };
    // abgelehnt / keine Antwort
    answer = false;
    await assert.rejects(client.remote(peer), /abgelehnt/);
    answer = 'timeout';
    await assert.rejects(client.remote(peer), (e) => e.status === 408 && /niemand geantwortet/.test(e.message));
    assert.equal(host.active, false);
    // erlaubt
    answer = true;
    const r = await client.remote(peer);
    assert.match(r.url, /^http:\/\/127\.0\.0\.1:\d+\/mirror\/[0-9a-f]{32}$/);
    assert.match(r.input, /\/remote\/[0-9a-f]{32}\/input$/);
    assert.equal(r.platform, 'windows');
    assert.equal(r.control, true);
    assert.deepEqual(log.slice(0, 5), ['frage Handy', 'frage Handy', 'frage Handy', 'capture', 'hinweis Handy true']);
    // zweite Anfrage während einer Sitzung
    await assert.rejects(client.remote(peer), /schon geteilt/);
    // Bild kommt an
    const http = require('http');
    const P = require('../src/renderer/player/mirror-protocol');
    const parser = new P.MirrorParser();
    const got = [];
    const viewer = http.get(r.url, (res) => res.on('data', (c) => got.push(...parser.push(c))));
    while (!got.some((p) => p.type === 'V')) await new Promise((x) => setTimeout(x, 20));
    assert.equal(got[0].type, 'C');
    assert.ok(log.includes('hinweis-erneut'), 'neuer Empfänger -> Hinweis-Leiste wird wieder gezeigt');
    // Eingaben über den Eingabekanal (lang laufende Anfrage, mehrere Stücke)
    const inp = client.openInput(r.input);
    inp.send([{ t: 'move', x: 0.5, y: 0.5 }, { t: 'down', b: 0 }]);
    inp.send([{ t: 'up', b: 0 }, { t: 'text', s: 'Hallo' }, { t: 'exec', cmd: 'böse' }]);
    while (injectors[0].commands.length < 4) await new Promise((x) => setTimeout(x, 10));
    assert.deepEqual(injectors[0].commands, ['M 960 540', 'D 0', 'U 0', 'T ' + Buffer.from('Hallo').toString('base64')]);
    inp.close();
    // falscher Schlüssel
    const bad = await new Promise((resolve) => {
      const q = http.request({ host: '127.0.0.1', port: srv.port, path: '/remote/' + '0'.repeat(32) + '/input', method: 'POST' }, (res) => { res.resume(); resolve(res.statusCode); });
      q.end('[{"t":"move","x":0,"y":0}]\n');
    });
    assert.equal(bad, 404);
    // Empfänger trennt -> Sitzung endet nach kurzer Frist
    viewer.destroy();
    const until = Date.now() + 8000;
    while (host.active && Date.now() < until) await new Promise((x) => setTimeout(x, 50));
    assert.equal(host.active, false, 'Sitzung endet ohne Zuschauer');
    assert.ok(log.includes('capture-stop') && log.includes('hinweis-zu'));
  } finally {
    await host.stop();
    srv.stop();
  }
});

test('Selbst geteilter Bildschirm ohne Steuerung nimmt keine Eingaben an', async () => {
  const store = new PairingStore(null);
  const log = [];
  const srv = new FluxServer({ store, library: null, port: 0, host: '127.0.0.1', info: () => ({ name: 'PC', platform: 'windows', version: '1' }) });
  const host = new ScreenHost({ server: srv, name: () => 'PC', consent: async () => true, capture: fakeCapture(log), injector: () => new W.RecordingInjector() });
  await srv.start();
  try {
    const s = await host.start({ control: false });
    assert.equal(s.control, false);
    s.hub.onInput({ t: 'move', x: 0, y: 0 });
    assert.equal(host.state().events, 0);
    await host.stop();
    assert.equal(host.active, false);
  } finally { srv.stop(); }
});
