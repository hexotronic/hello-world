'use strict';
// Minimaler ZIP-Entpacker (ohne Fremdpakete): liest das zentrale Verzeichnis und entpackt ausgewählte Einträge
// (Methode 0 = gespeichert, 8 = Deflate). Für den einmaligen FFmpeg-Download unter Windows.
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

function readEntries(buf) {
  // Ende des zentralen Verzeichnisses suchen (Signatur 0x06054b50, max. 64 KB Kommentar)
  let eocd = -1;
  for (let i = buf.length - 22; i >= Math.max(0, buf.length - 65557); i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break; }
  }
  if (eocd < 0) throw new Error('Keine ZIP-Datei');
  const count = buf.readUInt16LE(eocd + 10);
  let off = buf.readUInt32LE(eocd + 16);
  const entries = [];
  for (let n = 0; n < count; n++) {
    if (buf.readUInt32LE(off) !== 0x02014b50) throw new Error('ZIP-Verzeichnis beschädigt');
    const method = buf.readUInt16LE(off + 10);
    const compSize = buf.readUInt32LE(off + 20);
    const size = buf.readUInt32LE(off + 24);
    const nameLen = buf.readUInt16LE(off + 28);
    const extraLen = buf.readUInt16LE(off + 30);
    const commentLen = buf.readUInt16LE(off + 32);
    const localOff = buf.readUInt32LE(off + 42);
    const name = buf.toString('utf8', off + 46, off + 46 + nameLen);
    entries.push({ name, method, compSize, size, localOff });
    off += 46 + nameLen + extraLen + commentLen;
  }
  return entries;
}

function entryData(buf, e) {
  const lo = e.localOff;
  if (buf.readUInt32LE(lo) !== 0x04034b50) throw new Error('ZIP-Eintrag beschädigt: ' + e.name);
  const start = lo + 30 + buf.readUInt16LE(lo + 26) + buf.readUInt16LE(lo + 28);
  const raw = buf.subarray(start, start + e.compSize);
  if (e.method === 0) return raw;
  if (e.method === 8) return zlib.inflateRawSync(raw);
  throw new Error('ZIP-Methode ' + e.method + ' wird nicht unterstützt');
}

/**
 * Entpackt alle Einträge, für die pick(name) einen Zielnamen liefert (null = überspringen), nach dir.
 * Liefert die Liste der geschriebenen Dateien.
 */
function extract(zipFile, dir, pick) {
  const buf = fs.readFileSync(zipFile);
  const out = [];
  fs.mkdirSync(dir, { recursive: true });
  for (const e of readEntries(buf)) {
    if (e.name.endsWith('/')) continue;
    const target = pick(e.name);
    if (!target) continue;
    const safe = path.basename(target); // nie aus dem Zielordner heraus
    const data = entryData(buf, e);
    if (data.length !== e.size) throw new Error('ZIP-Eintrag unvollständig: ' + e.name);
    const p = path.join(dir, safe);
    fs.writeFileSync(p, data);
    out.push(p);
  }
  return out;
}

module.exports = { readEntries, extract };
