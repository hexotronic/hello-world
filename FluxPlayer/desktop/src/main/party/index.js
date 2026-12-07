'use strict';
// „Gemeinsam schauen“: Der Gastgeber (dieses Gerät) führt die Runde in seinem FluxLink-Server; Gäste verbinden sich
// direkt (Heimnetz oder Meshnet/Tailscale – kein fremder Server). Wer die Einladung hat, sieht nur dieses eine Video.
// HTTP unter /party/<Schlüssel>/…: join, events (Server-Sent Events), act, time, media/<Name>, sub/<n>.
const http = require('http');
const crypto = require('crypto');
const { EventEmitter } = require('events');
const P = require('../../renderer/player/party-protocol');

const WAIT_MS = 2000; // so lange darf ein Gast puffern, bevor alle warten
const OVERRIDE_MS = 20000; // nach „trotzdem weiter“ nicht gleich wieder warten
const GONE_MS = 45000; // ohne Verbindung so lange → gilt als gegangen
const PING_MS = 15000;
const MAX_BODY = 16 * 1024;
const hex = (n) => crypto.randomBytes(n).toString('hex');

function readBody(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', (c) => { size += c.length; if (size > MAX_BODY) { reject(new Error('Anfrage zu groß')); req.destroy(); return; } chunks.push(c); });
    req.on('end', () => { try { resolve(chunks.length ? JSON.parse(Buffer.concat(chunks).toString('utf8')) : {}); } catch (_) { resolve({}); } });
    req.on('error', reject);
  });
}
function json(res, code, obj) {
  const s = JSON.stringify(obj);
  res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(s), 'Cache-Control': 'no-store' });
  res.end(s);
}
const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

/**
 * Gastgeber einer Runde.
 * o: { name(), platform, now(), isPaired(token) -> {id,name}|null }
 * Ereignisse: 'command' {type: play|pause|seek|rate, pos, rate, by:{id,name}, auto}, 'changed' (Mitglieder/Chat/Zustand für die
 * eigene Oberfläche), 'event' (jedes an Gäste verteilte Ereignis, auch für die eigene Oberfläche).
 */
class PartyHost extends EventEmitter {
  constructor(o = {}) {
    super();
    this.o = o;
    this.now = o.now || Date.now;
    this.key = null;
    this._timer = null;
  }

  get active() { return !!this.key; }

  /** Runde starten. media: {src, title, name, duration, url?, subs:[{label, lang, path}]}; state: {playing, pos, rate} */
  start(media, state = {}, opts = {}) {
    if (this.key) this.end('Neue Runde');
    this.key = hex(16);
    this.members = new Map(); // id -> Mitglied
    this.tokens = new Map(); // Mitglieds-Schlüssel -> id
    this.banned = new Set();
    this.chat = [];
    this.seq = 0;
    this.allControl = opts.allControl !== false;
    this.autoWait = opts.autoWait !== false;
    this.hostBuffering = false;
    this.hostSince = 0;
    this.autoPaused = false;
    this.waiting = new Set();
    this.mediaV = 0;
    this.state = { v: 0, playing: !!state.playing, pos: Number(state.pos) || 0, rate: Number(state.rate) || 1, at: this.now() };
    this._setMedia(media);
    this._timer = setInterval(() => this._tick(), 1000);
    if (this._timer.unref) this._timer.unref();
    this.emit('changed');
    return { key: this.key };
  }

  end(reason = 'Der Gastgeber hat die Runde beendet') {
    if (!this.key) return;
    this._broadcast({ type: 'end', reason });
    for (const m of this.members.values()) for (const s of m.streams) s.end();
    clearInterval(this._timer);
    this._timer = null;
    this.key = null;
    this.members = new Map();
    this.emit('changed');
  }

  _setMedia(media) {
    const m = media || {};
    this.media = {
      src: m.src || '', url: /^https?:\/\//i.test(m.url || '') ? m.url : '', title: String(m.title || 'Video').slice(0, 200),
      name: P.cleanName(m.name || m.title || 'video', 'video').replace(/[\\/]/g, '_').slice(0, 120), duration: Number(m.duration) || 0,
      subs: (m.subs || []).slice(0, 20).map((s) => ({ label: String(s.label || 'Untertitel').slice(0, 60), lang: String(s.lang || '').slice(0, 20), path: s.path, name: String(s.name || 'untertitel.srt') }))
    };
    this.mediaV++;
  }

  /** anderes Video (z. B. nächste Folge): alle laden neu */
  setMedia(media, state = {}) {
    if (!this.key) return;
    this._setMedia(media);
    this.autoPaused = false;
    this.waiting.clear();
    this.state = { v: this.state.v + 1, playing: !!state.playing, pos: Number(state.pos) || 0, rate: Number(state.rate) || 1, at: this.now() };
    this._broadcast({ type: 'media', media: this._mediaInfo(), state: this.state });
    this.emit('changed');
  }

  _mediaInfo() {
    const m = this.media;
    return { v: this.mediaV, title: m.title, name: m.name, duration: m.duration, url: m.url || null, subs: m.subs.map((s, i) => ({ i, label: s.label, lang: s.lang, name: s.name })) };
  }

  hostNow() { return this.now(); }
  predicted() { return P.predict(this.state, this.now()); }

  /**
   * Zustand vom eigenen Player (Wiedergabe, Pause, Spulen, Tempo). Kleine Abweichungen (Ruckler) werden nicht verteilt.
   * Gibt true zurück, wenn verteilt wurde.
   */
  update(st, by) {
    if (!this.key) return false;
    const playing = st.playing !== undefined ? !!st.playing : this.state.playing;
    const rate = Number(st.rate) > 0 ? Number(st.rate) : this.state.rate;
    const pos = Number.isFinite(Number(st.pos)) ? Math.max(0, Number(st.pos)) : this.predicted();
    const drift = Math.abs(pos - this.predicted());
    if (playing === this.state.playing && Math.abs(rate - this.state.rate) < 0.001 && drift < (st.force ? 0.05 : 0.5)) return false;
    const action = playing !== this.state.playing ? (playing ? 'play' : 'pause') : Math.abs(rate - this.state.rate) >= 0.001 ? 'rate' : 'seek';
    // Gastgeber drückt während des Wartens auf Abspielen: die Wartenden eine Weile nicht mehr abwarten
    if (action === 'play' && this.autoPaused) this._skipWaiting();
    if (action === 'play' || action === 'pause') { this.autoPaused = false; this.waiting.clear(); }
    this.state = { v: this.state.v + 1, playing, pos, rate, at: this.now() };
    this._broadcast({ type: 'state', state: this.state, action, by: by || { id: 'host', name: this._hostName() } });
    this.emit('changed');
    return true;
  }

  _hostName() { return P.cleanName(this.o.name ? this.o.name() : 'Gastgeber', 'Gastgeber'); }

  // ---------------------------------------------------------------- Mitglieder & Rechte

  _member(id) { return this.members.get(id) || null; }
  canControl(m) { return !m || m.id === 'host' || this.allControl || m.control; }

  memberList() {
    const out = [{ id: 'host', name: this._hostName(), platform: this.o.platform || '', host: true, own: true, control: true, online: true, buffering: this.hostBuffering }];
    for (const m of this.members.values()) {
      out.push({ id: m.id, name: m.name, platform: m.platform, host: false, own: m.own, control: this.canControl(m), allowed: m.control, online: m.streams.size > 0, buffering: m.buffering });
    }
    return out;
  }

  setAllControl(on) {
    if (!this.key) return;
    this.allControl = !!on;
    this._broadcast({ type: 'rights', allControl: this.allControl });
    this._sendMembers();
  }

  setControl(id, on) {
    const m = this._member(id);
    if (!m) return;
    m.control = !!on;
    this._sendMembers();
  }

  setAutoWait(on) {
    if (!this.key) return;
    this.autoWait = !!on;
    if (!on && this.autoPaused) this._resume();
    this._broadcast({ type: 'rights', allControl: this.allControl, autoWait: this.autoWait });
    this.emit('changed');
  }

  kick(id) {
    const m = this._member(id);
    if (!m) return;
    if (m.ip) this.banned.add(m.ip);
    for (const s of m.streams) { this._write(s, { type: 'kicked', reason: 'Du wurdest aus der Runde entfernt.' }); s.end(); }
    this._remove(m, 'entfernt');
  }

  _remove(m, why) {
    this.members.delete(m.id);
    this.tokens.delete(m.token);
    this.waiting.delete(m.id);
    this._system(`${m.name} ${why === 'entfernt' ? 'wurde entfernt' : 'ist gegangen'}`);
    this._sendMembers();
    this._checkResume();
  }

  _sendMembers() {
    this._broadcast({ type: 'members', members: this.memberList(), allControl: this.allControl });
    this.emit('changed');
  }

  // ---------------------------------------------------------------- Chat & Reaktionen

  _system(text) { this._chat({ id: 'sys', name: '' }, text, true); }

  _chat(from, text, system) {
    const msg = { n: ++this.seq, from: from.id, name: from.name, text, at: this.now(), system: !!system };
    this.chat.push(msg);
    if (this.chat.length > 100) this.chat.shift();
    this._broadcast({ type: 'chat', msg });
    this.emit('changed');
    return msg;
  }

  /** Nachricht vom Gastgeber */
  say(text) {
    const t = P.cleanChat(text);
    if (!t || !this.key) return null;
    return this._chat({ id: 'host', name: this._hostName() }, t);
  }

  react(emoji) {
    if (!this.key || !P.REACTIONS.includes(emoji)) return false;
    this._broadcast({ type: 'react', from: 'host', name: this._hostName(), emoji, at: this.now() });
    return true;
  }

  // ---------------------------------------------------------------- Warten auf alle (Puffern)

  hostStatus(st) {
    if (!this.key) return;
    const b = !!st.buffering;
    if (b !== this.hostBuffering) { this.hostBuffering = b; this.hostSince = this.now(); }
    if (!b) this._checkResume();
  }

  _tick() {
    if (!this.key) return;
    const now = this.now();
    // Gäste ohne Verbindung entfernen
    for (const m of [...this.members.values()]) if (!m.streams.size && now - m.lastSeen > GONE_MS) this._remove(m, 'weg');
    if (!this.autoWait || !this.state.playing) return;
    const slow = [];
    for (const m of this.members.values()) if (m.buffering && m.streams.size && now - m.bufSince >= WAIT_MS && now > m.skipUntil) slow.push(m);
    const hostSlow = this.hostBuffering && now - this.hostSince >= WAIT_MS && now > (this.hostSkipUntil || 0);
    if (!slow.length && !hostSlow) return;
    const pos = this.predicted();
    this.autoPaused = true;
    this.waiting = new Set(slow.map((m) => m.id).concat(hostSlow ? ['host'] : []));
    const names = slow.map((m) => m.name).concat(hostSlow ? [this._hostName()] : []);
    this.state = { v: this.state.v + 1, playing: false, pos, rate: this.state.rate, at: now };
    this._broadcast({ type: 'state', state: this.state, action: 'wait', waiting: names, by: { id: 'host', name: this._hostName() } });
    this.emit('command', { type: 'pause', pos, auto: true, by: { id: 'host', name: this._hostName() }, waiting: names });
    this.emit('changed');
  }

  _skipWaiting() {
    for (const id of this.waiting) { const w = this._member(id); if (w) w.skipUntil = this.now() + OVERRIDE_MS; else if (id === 'host') this.hostSkipUntil = this.now() + OVERRIDE_MS; }
  }

  _checkResume() {
    if (!this.autoPaused) return;
    for (const id of this.waiting) {
      if (id === 'host') { if (this.hostBuffering) return; continue; }
      const m = this._member(id);
      if (m && m.buffering && m.streams.size) return;
    }
    this._resume();
  }

  _resume() {
    this.autoPaused = false;
    this.waiting.clear();
    this.state = { v: this.state.v + 1, playing: true, pos: this.state.pos, rate: this.state.rate, at: this.now() };
    this._broadcast({ type: 'state', state: this.state, action: 'resume', by: { id: 'host', name: this._hostName() } });
    this.emit('command', { type: 'play', pos: this.state.pos, auto: true, by: { id: 'host', name: this._hostName() } });
    this.emit('changed');
  }

  // ---------------------------------------------------------------- Verteilen

  _write(res, ev) {
    try { res.write('data: ' + JSON.stringify(ev) + '\n\n'); } catch (_) { /* Verbindung weg */ }
  }

  _broadcast(ev) {
    if (!this.members) return;
    for (const m of this.members.values()) for (const s of m.streams) this._write(s, ev);
    this.emit('event', ev);
  }

  /** alles, was ein Gast beim (Wieder-)Verbinden braucht */
  snapshot(m) {
    return {
      type: 'hello', proto: P.PROTO, title: this.media.title, host: { name: this._hostName(), platform: this.o.platform || '' },
      you: m ? { id: m.id, name: m.name, own: m.own, control: this.canControl(m) } : { id: 'host', name: this._hostName(), own: true, control: true },
      allControl: this.allControl, autoWait: this.autoWait, members: this.memberList(), state: this.state, media: this._mediaInfo(),
      chat: this.chat.slice(-50), now: this.now()
    };
  }

  // ---------------------------------------------------------------- HTTP

  /**
   * Anfragen unter /party/… (vom FluxLink-Server). server: {_sendFile(req,res,src)}. Rückgabe false = nicht zuständig.
   */
  async handle(req, res, url, ip, server, pairedToken) {
    const m = /^\/party\/([0-9a-f]{32})(?:\/(join|events|act|time|media|sub)(?:\/([^/]*))?(?:\/[^/]*)?)?\/?$/.exec(url.pathname);
    if (!m) return false;
    if (!this.key || m[1] !== this.key) { json(res, 404, { error: 'Diese Runde gibt es nicht (mehr).' }); return true; }
    const what = m[2] || '';
    if (!what && req.method === 'GET') {
      if (/text\/html/.test(req.headers.accept || '')) { this._invitePage(res, url); return true; }
      json(res, 200, { flux: 1, party: P.PROTO, title: this.media.title, host: this._hostName(), members: this.members.size + 1 });
      return true;
    }
    if (what === 'time') { json(res, 200, { t: this.now() }); return true; }
    if (what === 'join' && req.method === 'POST') { await this._join(req, res, ip, pairedToken); return true; }
    const mem = this._member(this.tokens.get(url.searchParams.get('m') || '') || '');
    if (!mem) { json(res, 403, { error: 'Nicht in dieser Runde (Einladung erneut öffnen).' }); return true; }
    mem.lastSeen = this.now();
    if (what === 'events' && req.method === 'GET') { this._eventStream(req, res, mem); return true; }
    if (what === 'act' && req.method === 'POST') { await this._act(req, res, mem); return true; }
    if (what === 'media' && (req.method === 'GET' || req.method === 'HEAD')) {
      if (!this.media.src) { json(res, 409, { error: 'Das Video kommt direkt aus dem Internet.', url: this.media.url }); return true; }
      await server._sendFile(req, res, this.media.src);
      return true;
    }
    if (what === 'sub' && (req.method === 'GET' || req.method === 'HEAD')) {
      const s = this.media.subs[Number(m[3])];
      if (!s || !s.path) { json(res, 404, { error: 'Untertitel nicht gefunden.' }); return true; }
      await server._sendFile(req, res, s.path);
      return true;
    }
    json(res, 405, { error: 'Nicht erlaubt.' });
    return true;
  }

  async _join(req, res, ip, pairedToken) {
    if (this.banned.has(ip)) return json(res, 403, { error: 'Du wurdest aus dieser Runde entfernt.' });
    if (this.members.size + 1 >= P.MAX_MEMBERS) return json(res, 403, { error: 'Die Runde ist voll.' });
    const body = await readBody(req);
    const paired = pairedToken && this.o.isPaired ? this.o.isPaired(pairedToken) : null;
    // dasselbe Gerät kommt wieder (z. B. nach Neustart der App): alten Platz übernehmen
    const device = typeof body.device === 'string' && /^[\w-]{8,64}$/.test(body.device) ? body.device : '';
    let mem = device ? [...this.members.values()].find((x) => x.device === device) : null;
    if (mem) { this.tokens.delete(mem.token); for (const s of mem.streams) s.end(); mem.streams.clear(); }
    else {
      mem = { id: hex(6), device, streams: new Set(), buffering: false, bufSince: 0, skipUntil: 0, control: !!paired, chatTimes: [], reactTimes: [] };
      this.members.set(mem.id, mem);
    }
    mem.token = hex(16);
    mem.name = P.cleanName(body.name, paired ? paired.name : 'Gast');
    mem.platform = String(body.platform || '').slice(0, 20);
    mem.own = !!paired;
    mem.ip = ip;
    mem.lastSeen = this.now();
    this.tokens.set(mem.token, mem.id);
    this._system(`${mem.name} ist dabei`);
    this._sendMembers();
    json(res, 200, { member: mem.token, id: mem.id, hello: this.snapshot(mem) });
  }

  _eventStream(req, res, mem) {
    if (req.socket) { req.socket.setNoDelay(true); req.socket.setTimeout(0); }
    res.writeHead(200, { 'Content-Type': 'text/event-stream; charset=utf-8', 'Cache-Control': 'no-store', Connection: 'keep-alive', 'X-Accel-Buffering': 'no' });
    res.write(': FluxPlayer\n\n');
    this._write(res, this.snapshot(mem));
    mem.streams.add(res);
    const ping = setInterval(() => { try { res.write(': ping\n\n'); } catch (_) { /* weg */ } }, PING_MS);
    const done = () => {
      clearInterval(ping);
      mem.streams.delete(res);
      mem.lastSeen = this.now();
      if (!mem.streams.size && this.members.has(mem.id)) { this._sendMembers(); this._checkResume(); }
    };
    res.on('close', done);
    if (mem.streams.size === 1) this._sendMembers();
  }

  _rate(list, n, ms) {
    const now = this.now();
    while (list.length && now - list[0] > ms) list.shift();
    if (list.length >= n) return false;
    list.push(now);
    return true;
  }

  async _act(req, res, mem) {
    const b = await readBody(req);
    const by = { id: mem.id, name: mem.name };
    switch (b.type) {
      case 'play': case 'pause': case 'seek': case 'rate': {
        if (!this.canControl(mem)) return json(res, 403, { error: 'Nur der Gastgeber steuert gerade.' });
        const pred = this.predicted();
        let pos = Number(b.pos);
        if (b.type === 'seek') {
          if (!Number.isFinite(pos) || pos < 0) return json(res, 400, { error: 'Ungültige Stelle.' });
          if (this.media.duration) pos = Math.min(pos, this.media.duration);
        } else if (!Number.isFinite(pos) || Math.abs(pos - pred) > 3) pos = pred;
        let rate = this.state.rate;
        if (b.type === 'rate') {
          rate = Number(b.rate);
          if (!(rate >= 0.25 && rate <= 4)) return json(res, 400, { error: 'Ungültiges Tempo.' });
        }
        const playing = b.type === 'play' ? true : b.type === 'pause' ? false : this.state.playing;
        // „trotzdem weiter“, während auf jemanden gewartet wird: diese Gäste eine Weile nicht mehr abwarten
        if (b.type === 'play' && this.autoPaused) this._skipWaiting();
        this.autoPaused = false;
        this.waiting.clear();
        this.state = { v: this.state.v + 1, playing, pos, rate, at: this.now() };
        this._broadcast({ type: 'state', state: this.state, action: b.type, by });
        this.emit('command', { type: b.type, pos, rate, by });
        this.emit('changed');
        return json(res, 200, { ok: true, state: this.state });
      }
      case 'chat': {
        const t = P.cleanChat(b.text);
        if (!t) return json(res, 400, { error: 'Leere Nachricht.' });
        if (!this._rate(mem.chatTimes, 8, 10000)) return json(res, 429, { error: 'Bitte etwas langsamer schreiben.' });
        const msg = this._chat(by, t);
        return json(res, 200, { ok: true, n: msg.n });
      }
      case 'react': {
        if (!P.REACTIONS.includes(b.emoji)) return json(res, 400, { error: 'Unbekannte Reaktion.' });
        if (!this._rate(mem.reactTimes, 12, 5000)) return json(res, 429, { error: 'Zu viele Reaktionen.' });
        this._broadcast({ type: 'react', from: mem.id, name: mem.name, emoji: b.emoji, at: this.now() });
        return json(res, 200, { ok: true });
      }
      case 'status': {
        const buf = !!b.buffering;
        if (buf !== mem.buffering) {
          mem.buffering = buf;
          mem.bufSince = this.now();
          this._sendMembers();
          if (!buf) this._checkResume();
        }
        return json(res, 200, { ok: true });
      }
      case 'leave':
        this._remove(mem, 'weg');
        for (const s of mem.streams) s.end();
        return json(res, 200, { ok: true });
      default:
        return json(res, 400, { error: 'Unbekannte Aktion.' });
    }
  }

  _invitePage(res, url) {
    const link = `http://${url.host}${url.pathname}`;
    const html = `<!doctype html><html lang="de"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Gemeinsam schauen – FluxPlayer</title>
<body style="font:16px system-ui,sans-serif;background:#111;color:#eee;max-width:560px;margin:40px auto;padding:0 16px;line-height:1.5">
<h2>🎬 Einladung zu „${esc(this.media.title)}“</h2><p>${esc(this._hostName())} lädt dich zum gemeinsamen Schauen ein.</p>
<ol><li>FluxPlayer öffnen (Windows oder Android).</li><li>„Gemeinsam schauen → Einladung einfügen“ wählen.</li><li>Diesen Link einfügen:</li></ol>
<p><input readonly value="${esc(link)}" style="width:100%;padding:10px;border-radius:8px;border:1px solid #444;background:#222;color:#eee" onclick="this.select()"></p>
<p style="color:#aaa;font-size:14px">Die Verbindung läuft direkt zu ${esc(this._hostName())} (Heimnetz oder Meshnet/Tailscale), ohne fremden Server.</p></body></html>`;
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
    res.end(html);
  }
}

// ====================================================================== Gast

function request(method, url, { body, headers = {}, timeout = 8000, signal } = {}) {
  return new Promise((resolve, reject) => {
    const data = body !== undefined ? Buffer.from(JSON.stringify(body)) : null;
    const req = http.request(url, { method, headers: { ...headers, ...(data ? { 'Content-Type': 'application/json', 'Content-Length': data.length } : {}) }, timeout, signal }, (r) => {
      const chunks = [];
      r.on('data', (c) => chunks.push(c));
      r.on('end', () => {
        let j = {};
        try { j = JSON.parse(Buffer.concat(chunks).toString('utf8')); } catch (_) { /* leer */ }
        if (r.statusCode >= 200 && r.statusCode < 300) resolve(j);
        else { const e = new Error(j.error || 'HTTP ' + r.statusCode); e.status = r.statusCode; reject(e); }
      });
      r.on('error', reject);
    });
    req.on('timeout', () => req.destroy(Object.assign(new Error('Gastgeber antwortet nicht'), { code: 'ETIMEDOUT' })));
    req.on('error', reject);
    if (data) req.write(data);
    req.end();
  });
}

/**
 * Gast einer Runde. o: {name, platform, device, pairedToken(host,port)?}
 * Ereignisse: 'hello', 'state', 'members', 'chat', 'react', 'media', 'rights', 'end' {reason}, 'offline', 'online'.
 */
class PartyClient extends EventEmitter {
  constructor(o = {}) {
    super();
    this.o = o;
    this.offset = 0;
    this.rtt = 0;
    this.closed = false;
    this.hello = null;
  }

  /** Einladung annehmen: Adressen gleichzeitig probieren, beitreten, Uhr abgleichen, Ereignisse empfangen */
  async join(invite) {
    const inv = typeof invite === 'string' ? P.parseInvite(invite) : invite;
    if (!inv) throw Object.assign(new Error('Das ist keine FluxPlayer-Einladung.'), { code: 'EBADINVITE' });
    this.key = inv.key;
    const errors = [];
    const base = await new Promise((resolve) => {
      let left = inv.hosts.length;
      for (const h of inv.hosts) {
        const b = `http://${h}:${inv.port}`;
        request('GET', `${b}/party/${inv.key}`, { timeout: 4000 }).then(() => resolve(b)).catch((e) => {
          errors.push(e);
          if (--left === 0) resolve(null);
        });
      }
    });
    if (!base) {
      const gone = errors.find((e) => e.status === 404);
      throw Object.assign(new Error(gone ? 'Diese Runde gibt es nicht mehr.' : 'Gastgeber nicht erreichbar – gleiches WLAN oder Meshnet/Tailscale an?'), { code: gone ? 'ENOPARTY' : 'EUNREACH' });
    }
    this.base = base;
    const host = new URL(base);
    const pt = this.o.pairedToken ? this.o.pairedToken(host.hostname, Number(host.port)) : null;
    const r = await request('POST', `${base}/party/${inv.key}/join`, { body: { name: this.o.name, platform: this.o.platform, device: this.o.device }, headers: pt ? { Authorization: 'Bearer ' + pt } : {} });
    this.member = r.member;
    this.id = r.id;
    this.hello = r.hello;
    await this.syncClock();
    this._clockTimer = setInterval(() => this.syncClock().catch(() => {}), 60000);
    if (this._clockTimer.unref) this._clockTimer.unref();
    this._connect();
    return this.hello;
  }

  /** Versatz Gastgeber-Uhr − eigene Uhr (5 Proben, kürzeste Laufzeit zählt) */
  async syncClock() {
    const samples = [];
    for (let i = 0; i < 5; i++) {
      const t0 = Date.now();
      const r = await request('GET', `${this.base}/party/${this.key}/time`, { timeout: 4000 });
      samples.push({ t0, server: r.t, t1: Date.now() });
    }
    const best = P.clockOffset(samples);
    if (best) { this.offset = best.offset; this.rtt = best.rtt; }
    return best;
  }

  hostNow() { return Date.now() + this.offset; }

  /** Adresse des Videos (nur dieses eine) */
  mediaUrl() {
    const m = this.hello && this.hello.media;
    if (!m) return null;
    if (m.url) return m.url;
    return `${this.base}/party/${this.key}/media/${encodeURIComponent(m.name || 'video')}?m=${this.member}&v=${m.v}`;
  }

  subUrl(i) {
    const s = this.hello && this.hello.media && this.hello.media.subs[i];
    return s ? `${this.base}/party/${this.key}/sub/${i}/${encodeURIComponent(s.name)}?m=${this.member}` : null;
  }

  _connect() {
    if (this.closed) return;
    const req = http.get(`${this.base}/party/${this.key}/events?m=${this.member}`, { headers: { Accept: 'text/event-stream' } }, (res) => {
      if (res.statusCode !== 200) {
        res.resume();
        if (res.statusCode === 403 || res.statusCode === 404) return this._finish(res.statusCode === 404 ? 'Die Runde ist beendet.' : 'Nicht mehr in der Runde.');
        return this._retry();
      }
      if (this._offline) { this._offline = false; this.emit('online'); }
      this._retries = 0;
      res.setEncoding('utf8');
      let buf = '';
      res.on('data', (d) => {
        buf += d;
        let i;
        while ((i = buf.indexOf('\n\n')) >= 0) {
          const block = buf.slice(0, i);
          buf = buf.slice(i + 2);
          const data = block.split('\n').filter((l) => l.startsWith('data:')).map((l) => l.slice(5).trimStart()).join('\n');
          if (data) { try { this._on(JSON.parse(data)); } catch (_) { /* kaputte Zeile */ } }
        }
      });
      res.on('end', () => this._retry());
      res.on('error', () => this._retry());
    });
    req.on('error', () => this._retry());
    this._req = req;
  }

  _retry() {
    if (this.closed || this._retryTimer) return;
    if (!this._offline) { this._offline = true; this.emit('offline'); }
    this._retries = (this._retries || 0) + 1;
    if (this._retries > 30) return this._finish('Verbindung zum Gastgeber verloren.');
    this._retryTimer = setTimeout(() => { this._retryTimer = null; this._connect(); }, Math.min(5000, 500 * this._retries));
  }

  _on(ev) {
    switch (ev.type) {
      case 'hello': this.hello = ev; this.emit('hello', ev); break;
      case 'state': if (this.hello) this.hello.state = ev.state; this.emit('state', ev); break;
      case 'members': if (this.hello) { this.hello.members = ev.members; this.hello.allControl = ev.allControl; const me = ev.members.find((x) => x.id === this.id); if (me) this.hello.you.control = me.control; } this.emit('members', ev); break;
      case 'rights': if (this.hello) { this.hello.allControl = ev.allControl; if (ev.autoWait !== undefined) this.hello.autoWait = ev.autoWait; } this.emit('rights', ev); break;
      case 'chat': if (this.hello) { this.hello.chat.push(ev.msg); if (this.hello.chat.length > 100) this.hello.chat.shift(); } this.emit('chat', ev); break;
      case 'react': this.emit('react', ev); break;
      case 'media': if (this.hello) { this.hello.media = ev.media; this.hello.state = ev.state; this.hello.title = ev.media.title; } this.emit('media', ev); break;
      case 'kicked': this._finish(ev.reason || 'Du wurdest aus der Runde entfernt.', true); break;
      case 'end': this._finish(ev.reason || 'Die Runde ist beendet.'); break;
      default:
    }
  }

  _finish(reason, kicked) {
    if (this.closed) return;
    this.closed = true;
    clearInterval(this._clockTimer);
    clearTimeout(this._retryTimer);
    if (this._req) this._req.destroy();
    this.emit('end', { reason, kicked: !!kicked });
  }

  /** Aktion: play/pause/seek/rate (mit Rechten), chat, react, status, leave */
  act(type, payload = {}) {
    return request('POST', `${this.base}/party/${this.key}/act?m=${this.member}`, { body: { type, ...payload } });
  }

  async leave() {
    if (this.closed) return;
    try { await this.act('leave'); } catch (_) { /* egal */ }
    this._finish('Du hast die Runde verlassen.');
  }

  close() { this._finish('Beendet.'); }
}

module.exports = { PartyHost, PartyClient, request, WAIT_MS };
