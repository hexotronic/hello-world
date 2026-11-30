'use strict';
const { EventEmitter } = require('events');
const P = require('../../renderer/player/mirror-protocol');

/** Höchstens so viele ungesendete Bytes pro Empfänger, sonst Bilder bis zum nächsten Schlüsselbild verwerfen. */
const MAX_BACKLOG = 3 * 1024 * 1024;

/**
 * Verteilt einen Live-Spiegelstrom an beliebig viele HTTP-Empfänger.
 * Ereignis 'need-key': der Sender soll bald ein Schlüsselbild liefern (neuer oder zurückgefallener Empfänger).
 */
class MirrorHub extends EventEmitter {
  constructor() {
    super();
    this.clients = new Set();
    this.config = null;
    this.ended = false;
  }

  get count() { return this.clients.size; }

  /** Größter ungesendeter Rückstand eines Empfängers in Bytes (für die Bitraten-Anpassung). */
  backlog() {
    let m = 0;
    for (const c of this.clients) m = Math.max(m, c.res.writableLength || 0);
    return m;
  }

  /** Ein Empfänger bittet um ein Schlüsselbild (z. B. nach verworfenen Bildern); höchstens alle 300 ms. */
  requestKey(now = Date.now()) {
    if (this.ended || now - (this._lastKeyReq || 0) < 300) return false;
    this._lastKeyReq = now;
    this.emit('need-key');
    return true;
  }

  attach(req, res) {
    res.writeHead(200, { 'Content-Type': 'application/x-fluxmirror', 'Cache-Control': 'no-store', 'Access-Control-Allow-Origin': '*', 'X-Accel-Buffering': 'no' });
    if (res.socket) res.socket.setNoDelay(true);
    if (this.ended) { res.end(Buffer.from(P.packet('E', 0))); return; }
    const c = { res, waitKey: true };
    res.write(Buffer.from(P.header()));
    if (this.config) res.write(Buffer.from(P.configPacket(this.config, 0)));
    this.clients.add(c);
    const drop = () => { if (this.clients.delete(c)) this.emit('clients', this.clients.size); };
    req.on('close', drop);
    res.on('close', drop);
    res.on('error', drop);
    this.emit('clients', this.clients.size);
    this.emit('need-key');
  }

  setConfig(cfg) {
    this.config = cfg;
    const buf = Buffer.from(P.configPacket(cfg, 0));
    for (const c of this.clients) { c.res.write(buf); c.waitKey = true; }
    this.emit('need-key');
  }

  video(ts, key, frame) {
    let buf = null;
    for (const c of this.clients) {
      if (c.waitKey && !key) continue;
      if (c.res.writableLength > MAX_BACKLOG) {
        // Empfänger kommt nicht hinterher: lieber kurz springen als immer weiter zurückfallen
        if (!c.waitKey) { c.waitKey = true; this.emit('need-key'); }
        continue;
      }
      c.waitKey = false;
      if (!buf) buf = Buffer.from(P.videoPacket(ts, key, frame));
      c.res.write(buf);
    }
  }

  audio(ts, pcm) {
    let buf = null;
    for (const c of this.clients) {
      if (c.waitKey || c.res.writableLength > MAX_BACKLOG) continue;
      if (!buf) buf = Buffer.from(P.packet('A', ts, pcm));
      c.res.write(buf);
    }
  }

  end() {
    if (this.ended) return;
    this.ended = true;
    const buf = Buffer.from(P.packet('E', 0));
    for (const c of this.clients) { try { c.res.end(buf); } catch (_) { /* schon zu */ } }
    this.clients.clear();
    this.emit('clients', 0);
  }
}

module.exports = { MirrorHub, MAX_BACKLOG };
