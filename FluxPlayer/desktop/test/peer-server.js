'use strict';
// Windows-Gegenstelle für die Kotlin-Kreuztests (app/src/test/.../LanInteropTest.kt).
// Ausgabe: eine JSON-Zeile {port, code, id, fileSize, itemId}; Befehle auf stdin: "dump" -> {casts, controls, peers}.
const fs = require('fs');
const os = require('os');
const path = require('path');
const readline = require('readline');
const { FluxServer } = require('../src/main/lan/server');
const { PairingStore } = require('../src/main/lan/pairing');
const { FolderLibrary, idFor } = require('../src/main/lan/library');
const { Discovery } = require('../src/main/lan/discovery');

(async () => {
  const args = Object.fromEntries(process.argv.slice(2).map((a) => a.replace(/^--/, '').split('=')));
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-peer-'));
  const data = Buffer.alloc(50000);
  for (let i = 0; i < data.length; i++) data[i] = i % 251;
  const file = path.join(dir, 'Testfilm.mp4');
  fs.writeFileSync(file, data);
  const store = new PairingStore(path.join(dir, 'pairing.json'));
  const casts = [];
  const controls = [];
  const inputs = [];
  const server = new FluxServer({
    store, port: 0, host: '127.0.0.1', library: new FolderLibrary(() => [dir]),
    info: () => ({ name: 'Node-PC', platform: 'windows', version: '1.7.0' }),
    onCast: async (p) => { casts.push(p); return true; },
    onControl: async (p) => { controls.push(p); },
    getStatus: async () => ({ state: 'paused', title: 'Testfilm', position: 4200, duration: 60000, speed: 1 }),
    // „Weiterschauen“ wie am PC: eigene Datei aus der Bibliothek + fertig gesehene Folge
    continueList: async () => [
      { key: 'testfilm', title: 'Testfilm', position: 42000, duration: 60000, updated: 1765000000000, media: idFor(file) },
      { key: 'serie s01e01', title: 'Serie S01E01', position: 0, duration: 1500000, updated: 1765000100000, done: true }
    ]
  });
  // Fernsteuerung: sofort zustimmen, Eingaben sammeln
  server.o.onRemote = async () => {
    const { key, hub } = server.createMirror();
    hub.onInput = (ev) => inputs.push(ev);
    return { key, control: true, title: 'Bildschirm von Node-PC' };
  };
  await server.start();
  let disc = null;
  if (args['disc-listen']) {
    disc = new Discovery({
      id: store.deviceId, hello: () => ({ name: 'Node-PC', platform: 'windows', version: '1.7.0', port: server.port }),
      listenPort: Number(args['disc-listen']), sendPort: Number(args['disc-send']), targets: () => ['127.0.0.1'], interval: 300
    });
    await disc.start();
  }
  const shareKey = server.shareFile(file);
  console.log(JSON.stringify({ port: server.port, code: store.code, id: store.deviceId, fileSize: data.length, itemId: idFor(file), shareKey }));
  const rl = readline.createInterface({ input: process.stdin });
  rl.on('line', (l) => {
    if (l.trim() === 'dump') console.log(JSON.stringify({ casts, controls, peers: disc ? disc.list() : [], paired: store.peers(), inputs }));
  });
  rl.on('close', () => { server.stop(); if (disc) disc.stop(); fs.rmSync(dir, { recursive: true, force: true }); process.exit(0); });
})();
