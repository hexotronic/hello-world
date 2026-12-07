'use strict';
// Gegenstück für den Android-Kreuztest „Gemeinsam schauen“ (app/src/test/…/PartyTest.kt):
//   node test/fixtures/party-peer.js host            → Node (Windows-Code) leitet eine Runde
//   node test/fixtures/party-peer.js client <Einl.>  → Node schaut bei einer Runde des Handys mit
//   node test/fixtures/party-peer.js proto           → Protokoll-Funktionen für Fälle aus stdin (Abgleichstest)
// Befehle als JSON-Zeilen über stdin, Antworten und Ereignisse als JSON-Zeilen auf stdout.
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const crypto = require('crypto');
const readline = require('readline');
const P = require('../../src/renderer/player/party-protocol');

const mode = process.argv[2];
const out = (o) => process.stdout.write(JSON.stringify(o) + '\n');
const rl = readline.createInterface({ input: process.stdin });

function fetchBytes(url, range) {
  return new Promise((resolve, reject) => {
    const req = http.get(url, { headers: range ? { Range: range } : {} }, (res) => {
      const h = crypto.createHash('md5');
      let n = 0;
      res.on('data', (d) => { h.update(d); n += d.length; });
      res.on('end', () => resolve({ status: res.statusCode, length: n, md5: h.digest('hex'), type: res.headers['content-type'] || '' }));
    });
    req.on('error', reject);
  });
}

async function host() {
  const { FluxServer } = require('../../src/main/lan/server');
  const { PairingStore } = require('../../src/main/lan/pairing');
  const { PartyHost } = require('../../src/main/party');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-party-peer-'));
  const file = path.join(dir, 'Film (2024).mkv');
  const data = Buffer.alloc(300000);
  for (let i = 0; i < data.length; i++) data[i] = (i * 7) % 253;
  fs.writeFileSync(file, data);
  const srt = path.join(dir, 'Film (2024).de.srt');
  fs.writeFileSync(srt, '1\n00:00:01,000 --> 00:00:02,000\nHallo Grüße\n');
  const store = new PairingStore(path.join(dir, 'pairing.json'));
  const party = new PartyHost({ name: () => 'Node-PC', platform: 'windows', isPaired: (t) => store.clientForToken(t) });
  const server = new FluxServer({ store, library: null, info: () => ({ name: 'Node-PC', platform: 'windows', version: 't' }), port: 0, host: '127.0.0.1', party: () => party });
  await server.start();
  party.start({ src: file, title: 'Film (2024)', name: 'Film (2024).mkv', duration: 60, subs: [{ label: 'Deutsch', lang: 'de', path: srt, name: 'Film (2024).de.srt' }] },
    { playing: false, pos: 5, rate: 1 });
  party.on('command', (c) => out({ ev: 'command', c }));
  party.on('event', (e) => { if (e.type !== 'members') out({ ev: 'event', e }); });
  out({ ready: true, invite: P.makeInvite(['127.0.0.1'], server.port, party.key), port: server.port, key: party.key,
    size: data.length, md5: crypto.createHash('md5').update(data).digest('hex') });
  rl.on('line', (line) => {
    let c;
    try { c = JSON.parse(line); } catch (_) { return; }
    switch (c.cmd) {
      case 'update': out({ ok: 'update', r: party.update({ playing: c.playing, pos: c.pos, rate: c.rate, force: c.force }) }); break;
      case 'say': out({ ok: 'say', r: !!party.say(c.text) }); break;
      case 'react': party.react(c.emoji); out({ ok: 'react' }); break;
      case 'allControl': party.setAllControl(!!c.on); out({ ok: 'allControl' }); break;
      case 'control': party.setControl(c.id, !!c.on); out({ ok: 'control' }); break;
      case 'kick': party.kick(c.id); out({ ok: 'kick' }); break;
      case 'members': out({ ok: 'members', members: party.memberList() }); break;
      case 'state': out({ ok: 'state', state: party.state, now: party.now() }); break;
      case 'buffering': party.hostStatus({ buffering: !!c.on }); out({ ok: 'buffering' }); break;
      case 'end': party.end(c.reason); out({ ok: 'end' }); break;
      case 'quit': server.stop(); process.exit(0); break;
      default: out({ err: 'unbekannt: ' + c.cmd });
    }
  });
}

async function client(invite) {
  const { PartyClient } = require('../../src/main/party');
  const c = new PartyClient({ name: 'Node-Gast', platform: 'windows', device: 'node-dev-1' });
  let hello;
  try {
    hello = await c.join(invite);
  } catch (e) {
    out({ ready: false, error: e.message, code: e.code || '' });
    process.exit(0);
  }
  for (const t of ['state', 'chat', 'react', 'members', 'rights', 'media']) c.on(t, (e) => out({ ev: t, e }));
  c.on('end', (e) => out({ ev: 'end', e }));
  out({ ready: true, hello, id: c.id, member: c.member, mediaUrl: c.mediaUrl(), subUrl: c.subUrl(0), offset: c.offset, rtt: c.rtt });
  rl.on('line', async (line) => {
    let cmd;
    try { cmd = JSON.parse(line); } catch (_) { return; }
    try {
      switch (cmd.cmd) {
        case 'act': out({ ok: 'act', r: await c.act(cmd.type, cmd.payload || {}) }); break;
        case 'fetch': out({ ok: 'fetch', r: await fetchBytes(cmd.url || c.mediaUrl(), cmd.range) }); break;
        case 'snapshot': out({ ok: 'snapshot', hello: c.hello, hostNow: c.hostNow(), mediaUrl: c.mediaUrl() }); break;
        case 'leave': await c.leave(); out({ ok: 'leave' }); break;
        case 'quit': c.close(); process.exit(0); break;
        default: out({ err: 'unbekannt: ' + cmd.cmd });
      }
    } catch (e) {
      out({ ok: cmd.cmd, error: e.message, status: e.status || 0 });
    }
  });
}

/** Protokoll-Abgleich: jede stdin-Zeile ist ein Fall {fn, args}, Antwort {r} bzw. {error} */
function proto() {
  rl.on('line', (line) => {
    if (!line.trim()) return;
    const { fn, args } = JSON.parse(line);
    try {
      out({ r: P[fn](...args) });
    } catch (e) {
      out({ error: e.message });
    }
  });
}

if (mode === 'host') host().catch((e) => { out({ ready: false, error: e.message }); process.exit(1); });
else if (mode === 'client') client(process.argv[3]);
else if (mode === 'proto') proto();
else { out({ error: 'Modus fehlt' }); process.exit(2); }
