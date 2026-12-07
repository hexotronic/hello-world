'use strict';
// Windows-Client gegen den Kotlin-Server (Kreuztest). Aufruf: node peer-client.js <port> <code>
// Ausgabe: JSON mit den Ergebnissen; Exitcode 0 = alles ok.
const http = require('http');
const { client } = require('../src/main/lan/client');

function get(port, p, headers = {}) {
  return new Promise((resolve, reject) => {
    http.get({ host: '127.0.0.1', port, path: p, headers }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(chunks) }));
    }).on('error', reject);
  });
}

(async () => {
  const port = Number(process.argv[2]);
  const code = process.argv[3];
  const out = {};
  const info = await client.info('127.0.0.1', port);
  out.info = info;
  try { await client.pair({ host: '127.0.0.1', port }, '000000', { id: 'pc', name: 'Node-PC' }); out.wrongCode = 'accepted'; } catch (e) { out.wrongCode = e.message; }
  const paired = await client.pair({ host: '127.0.0.1', port }, code, { id: 'pc-1', name: 'Node-PC', platform: 'windows' }, { token: 'abcdef0123456789abcdef0123456789', port: 47999 });
  const peer = { host: '127.0.0.1', port, token: paired.token };
  out.pairedName = paired.name;
  out.items = await client.library(peer);
  const u = new URL(client.mediaUrl(peer, out.items[0].id));
  const part = await get(port, u.pathname + u.search, { Range: 'bytes=100-199' });
  out.rangeStatus = part.status;
  out.contentRange = part.headers['content-range'];
  out.rangeOk = part.body.length === 100 && part.body.every((b, i) => b === (100 + i) % 251);
  const full = await get(port, u.pathname + u.search);
  out.fullLength = full.body.length;
  out.cors = full.headers['access-control-allow-origin'];
  out.unauthorized = (await get(port, `/media/${out.items[0].id}?t=falsch`)).status;
  await client.cast(peer, { url: 'http://10.0.0.2:47821/cast/abc', title: 'Vom PC', position: 1234 });
  await client.control(peer, { action: 'pause' });
  out.status = await client.status(peer);
  out.continue = await client.continueList(peer);
  out.probeOk = await client.probe(peer, `http://127.0.0.1:${port}/api/info`);
  out.probeDead = await client.probe(peer, 'http://127.0.0.1:9/api/info');
  // Fernsteuerung des Handys: Anfrage + Eingabekanal (chunked)
  out.remote = await client.remote(peer);
  const inp = client.openInput(out.remote.input);
  inp.send([{ t: 'move', x: 0.5, y: 0.25 }, { t: 'down', b: 0 }, { t: 'up', b: 0 }]);
  inp.send([{ t: 'text', s: 'Grüße' }, { t: 'nav', a: 'home' }, { t: 'böse' }]);
  await new Promise((r) => setTimeout(r, 300));
  inp.close();
  await new Promise((r) => setTimeout(r, 200));
  console.log(JSON.stringify(out));
})().catch((e) => { console.log(JSON.stringify({ error: e.message })); process.exit(1); });
