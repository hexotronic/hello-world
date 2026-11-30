'use strict';
// Windows-Gegenstelle für die Kotlin-Kreuztests der Spiegelung (LanTest.kt).
//   node mirror-peer.js serve       -> {"port","key"}; meldet {"clients":n}; stdin "go" sendet Testpakete und beendet
//   node mirror-peer.js read <url>  -> liest einen Spiegelstrom und gibt eine Zusammenfassung aus
const http = require('http');
const readline = require('readline');
const { FluxServer } = require('../src/main/lan/server');
const { PairingStore } = require('../src/main/lan/pairing');
const P = require('../src/renderer/player/mirror-protocol');

const mode = process.argv[2];
if (mode === 'serve') {
  (async () => {
    const srv = new FluxServer({ store: new PairingStore(null), library: null, port: 0, host: '127.0.0.1', info: () => ({ name: 'Node-PC', platform: 'windows', version: '1.8.0' }) });
    await srv.start();
    const { key, hub } = srv.createMirror();
    hub.on('clients', (n) => console.log(JSON.stringify({ clients: n })));
    console.log(JSON.stringify({ port: srv.port, key }));
    readline.createInterface({ input: process.stdin }).on('line', (l) => {
      if (l.trim() !== 'go') return;
      hub.setConfig({ video: { codec: 'avc', width: 1280, height: 720, fps: 60 }, audio: { rate: 48000, channels: 2, format: 's16le' }, title: 'Vom PC' });
      hub.video(1_000_000, true, new Uint8Array([0, 0, 0, 1, 0x67, 0x42, 0xe0, 0x1f, 0, 0, 0, 1, 0x65, 0x88]));
      hub.video(1_016_666, false, new Uint8Array([0, 0, 0, 1, 0x41, 0x9a]));
      hub.audio(1_000_000, new Uint8Array([1, 0, 2, 0, 3, 0, 4, 0]));
      setTimeout(() => { srv.endMirror(key); setTimeout(() => { srv.stop(); process.exit(0); }, 200); }, 100);
    });
  })();
} else if (mode === 'read') {
  const parser = new P.MirrorParser();
  const packets = [];
  http.get(process.argv[3], (res) => {
    res.on('data', (c) => packets.push(...parser.push(c)));
    res.on('end', () => {
      console.log(JSON.stringify({
        status: res.statusCode, type: res.headers['content-type'],
        packets: packets.map((p) => ({ type: p.type, ts: p.ts, key: p.key, len: (p.frame || p.data).length, config: p.config, first: (p.frame || p.data)[0] }))
      }));
    });
  });
}
