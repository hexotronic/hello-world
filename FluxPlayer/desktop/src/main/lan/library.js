'use strict';
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { isMediaFile, mimeFor } = require('./protocol');

const MAX_ITEMS = 5000;
const MAX_DEPTH = 8;
const CACHE_MS = 30000;

function idFor(p) {
  return crypto.createHash('sha1').update(path.resolve(p)).digest('hex').slice(0, 20);
}

/** Bibliothek aus freigegebenen Ordnern (rekursiv, Videos und Musik). */
class FolderLibrary {
  constructor(getFolders) {
    this.getFolders = getFolders;
    this.cache = null;
    this.cacheAt = 0;
    this.byId = new Map();
  }

  invalidate() { this.cache = null; }

  async list() {
    if (this.cache && Date.now() - this.cacheAt < CACHE_MS) return this.cache;
    const items = [];
    const byId = new Map();
    for (const folder of this.getFolders() || []) {
      await this._scan(folder, 0, items, byId);
      if (items.length >= MAX_ITEMS) break;
    }
    items.sort((a, b) => (a.folder + '/' + a.title).localeCompare(b.folder + '/' + b.title, 'de', { numeric: true }));
    this.cache = items;
    this.cacheAt = Date.now();
    this.byId = byId;
    return items;
  }

  async _scan(dir, depth, items, byId) {
    if (depth > MAX_DEPTH || items.length >= MAX_ITEMS) return;
    let entries;
    try { entries = await fs.promises.readdir(dir, { withFileTypes: true }); } catch (_) { return; }
    for (const e of entries) {
      if (items.length >= MAX_ITEMS) return;
      if (e.name.startsWith('.') || e.name === 'node_modules' || e.name === '$RECYCLE.BIN') continue;
      const full = path.join(dir, e.name);
      if (e.isDirectory()) { await this._scan(full, depth + 1, items, byId); continue; }
      if (!e.isFile() || !isMediaFile(e.name)) continue;
      let st;
      try { st = await fs.promises.stat(full); } catch (_) { continue; }
      const id = idFor(full);
      const item = {
        id, title: e.name.replace(/\.[^.]+$/, ''), size: st.size, mime: mimeFor(e.name),
        folder: path.basename(dir), modified: Math.round(st.mtimeMs)
      };
      items.push(item);
      byId.set(id, full);
    }
  }

  async resolve(id) {
    if (!this.byId.has(id)) await this.list();
    const p = this.byId.get(id);
    if (!p) return null;
    return { path: p, title: path.basename(p), mime: mimeFor(p) };
  }
}

module.exports = { FolderLibrary, idFor };
