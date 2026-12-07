'use strict';
const http = require('http');

/** Kleine FluxLink-Gegenstelle: Anfragen an ein anderes Gerät (host, port, token). */
function request(method, host, port, path, { token, body, timeout = 6000 } = {}) {
  return new Promise((resolve, reject) => {
    const data = body !== undefined ? Buffer.from(JSON.stringify(body)) : null;
    const headers = { Accept: 'application/json' };
    if (token) headers.Authorization = 'Bearer ' + token;
    if (data) { headers['Content-Type'] = 'application/json'; headers['Content-Length'] = data.length; }
    const req = http.request({ method, host, port, path, headers, timeout }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => {
        const text = Buffer.concat(chunks).toString('utf8');
        let json = null;
        try { json = text ? JSON.parse(text) : {}; } catch (_) { json = null; }
        resolve({ status: res.statusCode, json, text });
      });
    });
    req.on('timeout', () => req.destroy(new Error('Zeitüberschreitung')));
    req.on('error', (e) => reject(new Error(friendly(e))));
    if (data) req.write(data);
    req.end();
  });
}

function friendly(e) {
  if (!e) return 'Fehler';
  if (e.code === 'ECONNREFUSED') return 'Gerät nicht erreichbar (FluxPlayer dort geöffnet?)';
  if (e.code === 'EHOSTUNREACH' || e.code === 'ENETUNREACH') return 'Gerät nicht im selben Netzwerk';
  return e.message || String(e);
}

function expectOk(r) {
  if (r.status >= 200 && r.status < 300 && r.json) return r.json;
  const msg = (r.json && r.json.error) || `Fehler ${r.status}`;
  const err = new Error(msg);
  err.status = r.status;
  throw err;
}

const client = {
  async info(host, port) { return expectOk(await request('GET', host, port, '/api/info', { timeout: 3000 })); },
  /** back = {token, port}: Token, mit dem die Gegenstelle uns erreicht (gegenseitiges Koppeln). */
  async pair(peer, code, me, back) {
    return expectOk(await request('POST', peer.host, peer.port, '/api/pair', { body: { code, id: me.id, name: me.name, platform: me.platform, ...(back ? { back } : {}) } }));
  },
  /** Bittet die Gegenstelle, url (unser /api/info) abzurufen: {ok, error}; null = Gegenstelle kennt das nicht (ältere Version). */
  async probe(peer, url) {
    const r = await request('POST', peer.host, peer.port, '/api/probe', { token: peer.token, body: { url }, timeout: 6000 });
    if (r.status === 404) return null;
    return expectOk(r);
  },
  async library(peer) { return expectOk(await request('GET', peer.host, peer.port, '/api/library', { token: peer.token, timeout: 15000 })).items || []; },
  /** Angefangene Videos der Gegenstelle („Weiterschauen“); [] bei älteren Versionen ohne /api/continue */
  async continueList(peer, timeout = 2500) {
    const r = await request('GET', peer.host, peer.port, '/api/continue', { token: peer.token, timeout });
    if (r.status === 404) return [];
    const items = expectOk(r).items;
    return Array.isArray(items) ? items : [];
  },
  async status(peer) { return expectOk(await request('GET', peer.host, peer.port, '/api/status', { token: peer.token, timeout: 3000 })); },
  async cast(peer, payload) { return expectOk(await request('POST', peer.host, peer.port, '/api/cast', { token: peer.token, body: payload })); },
  async mirror(peer, payload) { return expectOk(await request('POST', peer.host, peer.port, '/api/mirror', { token: peer.token, body: payload })); },
  /** Bittet die Gegenstelle um Fernsteuerung; wartet, bis dort jemand zustimmt (bis 75 s). */
  async remote(peer) { return expectOk(await request('POST', peer.host, peer.port, '/api/remote', { token: peer.token, body: {}, timeout: 75000 })); },
  /**
   * Eingabekanal zu einer Fernsteuer-Sitzung: eine lang laufende POST-Anfrage, je Zeile ein Ereignis-Array (NDJSON).
   * Bricht die Verbindung ab, wird beim nächsten Senden neu verbunden.
   */
  openInput(url) {
    const u = new URL(url);
    let req = null;
    let closed = false;
    const open = () => {
      const r = http.request({ method: 'POST', host: u.hostname.replace(/^\[|\]$/g, ''), port: u.port, path: u.pathname, agent: false, headers: { 'Content-Type': 'application/x-ndjson', 'Transfer-Encoding': 'chunked' } });
      req = r;
      // Gegenstelle beendet den Kanal (z. B. nach 2 min ohne Eingabe am Handy): beim nächsten Senden neu verbinden
      const drop = () => { if (req === r) req = null; };
      r.on('socket', (s) => s.setNoDelay(true));
      r.on('response', (res) => { drop(); res.resume(); });
      r.on('error', drop);
      r.on('close', drop);
      r.flushHeaders();
    };
    return {
      send(events) {
        if (closed || !events || !events.length) return;
        if (!req || req.destroyed || req.writableEnded) open();
        try { req.write(JSON.stringify(events) + '\n'); } catch (_) { req = null; }
      },
      close() { closed = true; if (req) { try { req.end(); } catch (_) { /* schon zu */ } } req = null; }
    };
  },
  async control(peer, payload) { return expectOk(await request('POST', peer.host, peer.port, '/api/control', { token: peer.token, body: payload })); },
  mediaUrl(peer, id) { return `http://${peer.host}:${peer.port}/media/${encodeURIComponent(id)}?t=${encodeURIComponent(peer.token)}`; }
};

module.exports = { request, client };
