'use strict';
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

/**
 * Speichert Geräte-ID, Kopplungscode, gekoppelte Clients (Tokens, die wir ausgegeben haben)
 * und gekoppelte Gegenstellen (Tokens, die wir bekommen haben).
 */
class PairingStore {
  constructor(file) {
    this.file = file;
    this.data = { deviceId: '', code: '', clients: {}, peers: {} };
    try {
      if (file && fs.existsSync(file)) Object.assign(this.data, JSON.parse(fs.readFileSync(file, 'utf8')));
    } catch (_) { /* beschädigt -> neu */ }
    let dirty = false;
    if (!this.data.deviceId) { this.data.deviceId = crypto.randomUUID(); dirty = true; }
    if (!/^\d{6}$/.test(this.data.code || '')) { this.data.code = PairingStore.newCode(); dirty = true; }
    if (dirty) this.save();
  }

  static newCode() {
    return String(crypto.randomInt(0, 1000000)).padStart(6, '0');
  }

  get deviceId() { return this.data.deviceId; }
  get code() { return this.data.code; }

  regenerateCode() {
    this.data.code = PairingStore.newCode();
    this.save();
    return this.data.code;
  }

  checkCode(code) {
    const a = Buffer.from(String(code || '').trim());
    const b = Buffer.from(this.data.code);
    return a.length === b.length && crypto.timingSafeEqual(a, b);
  }

  /** Neuer Client: altes Token desselben Geräts wird ersetzt. */
  addClient(id, name, platform) {
    for (const [t, c] of Object.entries(this.data.clients)) if (c.id === id) delete this.data.clients[t];
    const token = crypto.randomBytes(24).toString('hex');
    this.data.clients[token] = { id: String(id || ''), name: String(name || 'Gerät').slice(0, 80), platform: platform || '', since: Date.now() };
    this.save();
    return token;
  }

  clientForToken(token) {
    if (!token) return null;
    return Object.prototype.hasOwnProperty.call(this.data.clients, token) ? this.data.clients[token] : null;
  }

  clients() {
    return Object.values(this.data.clients);
  }

  removeClient(id) {
    for (const [t, c] of Object.entries(this.data.clients)) if (c.id === id) delete this.data.clients[t];
    this.save();
  }

  setPeer(id, peer) {
    this.data.peers[id] = { ...(this.data.peers[id] || {}), ...peer };
    this.save();
  }

  peer(id) { return this.data.peers[id] || null; }
  peers() { return Object.entries(this.data.peers).map(([id, p]) => ({ id, ...p })); }

  removePeer(id) {
    delete this.data.peers[id];
    this.save();
  }

  save() {
    if (!this.file) return;
    try {
      fs.mkdirSync(path.dirname(this.file), { recursive: true });
      const tmp = this.file + '.tmp';
      fs.writeFileSync(tmp, JSON.stringify(this.data, null, 1));
      fs.renameSync(tmp, this.file);
    } catch (_) { /* nicht kritisch */ }
  }
}

module.exports = { PairingStore };
