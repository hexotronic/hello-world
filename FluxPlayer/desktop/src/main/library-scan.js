'use strict';
// Mediathek (Hauptprozess): Ordner rekursiv nach Videos durchsuchen, Ordner beim Ablegen auflösen,
// Vorschaubilder für Formate, die Chromium nicht selbst öffnen kann, per FFmpeg erzeugen.
const fs = require('fs');
const path = require('path');
const { execFile } = require('child_process');

const SKIP_DIRS = new Set(['$recycle.bin', 'system volume information', 'node_modules', 'windows', 'program files', 'program files (x86)', 'programdata', 'appdata']);
const extOf = (f) => path.extname(f).slice(1).toLowerCase();

/**
 * Alle Videos unter den Ordnern: [{path, name, dir, root, size, mtime}].
 * Versteckte/Systemordner werden übersprungen; Grenzen schützen vor ganzen Laufwerken.
 */
async function scanFolders(folders, videoExt, opts = {}) {
  const maxFiles = opts.maxFiles || 10000;
  const maxDepth = opts.maxDepth == null ? 8 : opts.maxDepth;
  const out = [];
  const seen = new Set();
  const missing = [];
  for (const root of folders || []) {
    const r = path.resolve(String(root));
    try { if (!fs.statSync(r).isDirectory()) { missing.push(r); continue; } } catch (_) { missing.push(r); continue; }
    const stack = [[r, 0]];
    while (stack.length && out.length < maxFiles) {
      const [dir, depth] = stack.pop();
      let entries;
      try { entries = await fs.promises.readdir(dir, { withFileTypes: true }); } catch (_) { continue; }
      for (const e of entries) {
        if (e.name.startsWith('.')) continue;
        const full = path.join(dir, e.name);
        if (e.isDirectory()) {
          if (depth < maxDepth && !SKIP_DIRS.has(e.name.toLowerCase())) stack.push([full, depth + 1]);
        } else if (e.isFile() && videoExt.includes(extOf(e.name))) {
          const key = full.toLowerCase();
          if (seen.has(key)) continue; // Ordner doppelt bzw. verschachtelt hinzugefügt
          seen.add(key);
          let st;
          try { st = await fs.promises.stat(full); } catch (_) { continue; }
          if (st.size < 32 << 10) continue; // Reste/Platzhalter
          out.push({ path: full, name: e.name.replace(/\.[^.]+$/, ''), dir, root: r, size: st.size, mtime: Math.round(st.mtimeMs) });
          if (out.length >= maxFiles) break;
        }
      }
    }
  }
  return { items: out, missing, truncated: out.length >= maxFiles };
}

/** Abgelegte Pfade: Ordner -> ihre Videos (natürliche Reihenfolge), Dateien bleiben. */
function expandPaths(paths, videoExt) {
  const files = [];
  const dirs = [];
  for (const p of paths || []) {
    let st;
    try { st = fs.statSync(String(p)); } catch (_) { continue; }
    if (st.isDirectory()) {
      dirs.push(String(p));
      try {
        fs.readdirSync(p).filter((f) => videoExt.includes(extOf(f)))
          .sort((a, b) => a.localeCompare(b, 'de', { numeric: true, sensitivity: 'base' }))
          .forEach((f) => files.push(path.join(p, f)));
      } catch (_) { /* nicht lesbar */ }
    } else files.push(String(p));
  }
  return { files, dirs };
}

function run(bin, args, timeout, encoding) {
  return new Promise((resolve, reject) => {
    execFile(bin, args, { windowsHide: true, timeout, maxBuffer: 8 << 20, encoding: encoding || 'utf8' }, (err, out) => (err ? reject(err) : resolve(out)));
  });
}

/** Vorschaubild (JPEG, 320 px breit) bei ~10 % der Laufzeit + Dauer/Auflösung per FFmpeg. */
async function ffmpegThumb(loc, file) {
  let duration = 0;
  let width = 0;
  let height = 0;
  try {
    const j = JSON.parse(await run(loc.ffprobe, ['-v', 'error', '-select_streams', 'v:0', '-show_entries', 'format=duration:stream=width,height', '-of', 'json', file], 15000));
    duration = Number((j.format || {}).duration) || 0;
    const s = (j.streams || [])[0] || {};
    width = s.width || 0; height = s.height || 0;
  } catch (_) { /* ohne Angaben weiter */ }
  const at = duration > 0 ? Math.min(Math.max(duration * 0.1, 1), 120) : 5;
  const jpg = await run(loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-nostdin', '-ss', at.toFixed(2), '-i', file, '-frames:v', '1',
    '-vf', 'scale=320:-2', '-q:v', '5', '-f', 'image2pipe', '-vcodec', 'mjpeg', 'pipe:1'], 30000, 'buffer');
  if (!jpg || jpg.length < 500) throw new Error('Kein Bild');
  return { dataUrl: 'data:image/jpeg;base64,' + jpg.toString('base64'), duration, width, height };
}

module.exports = { scanFolders, expandPaths, ffmpegThumb, SKIP_DIRS };
