'use strict';
// Zusatzfunktionen des Players (Hauptprozess): Untertitel neben dem Video finden und lesen, eingebettete Untertitel
// herauslösen, Ordner als Wiedergabeliste, Vorschaubilder der Bibliothek, Schnappschüsse direkt speichern/kopieren,
// Mini-Player und „Immer im Vordergrund“, Fenstergröße merken.
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { execFile } = require('child_process');

const SUB_EXT = ['srt', 'vtt', 'ass', 'ssa'];
const SUB_DIRS = ['subs', 'sub', 'subtitles', 'untertitel'];
const TEXT_SUB_CODECS = ['subrip', 'srt', 'ass', 'ssa', 'webvtt', 'mov_text', 'text', 'microdvd', 'subviewer', 'sami'];
const LANG_NAMES = {
  de: 'Deutsch', ger: 'Deutsch', deu: 'Deutsch', en: 'Englisch', eng: 'Englisch', fr: 'Französisch', fre: 'Französisch', fra: 'Französisch',
  es: 'Spanisch', spa: 'Spanisch', it: 'Italienisch', ita: 'Italienisch', ja: 'Japanisch', jpn: 'Japanisch', nl: 'Niederländisch', dut: 'Niederländisch',
  pl: 'Polnisch', pol: 'Polnisch', pt: 'Portugiesisch', por: 'Portugiesisch', ru: 'Russisch', rus: 'Russisch', tr: 'Türkisch', tur: 'Türkisch',
  zh: 'Chinesisch', chi: 'Chinesisch', zho: 'Chinesisch', ko: 'Koreanisch', kor: 'Koreanisch', ar: 'Arabisch', ara: 'Arabisch', sv: 'Schwedisch', swe: 'Schwedisch'
};
const extOf = (f) => path.extname(f).slice(1).toLowerCase();
const norm = (s) => String(s).toLowerCase().replace(/[\s._\-[\]()]+/g, ' ').trim();

/** Sprache aus einem Untertitel-Dateinamen („Film.de.srt“, „Film.German.forced.srt“) -> {lang, label} */
function subtitleLabel(videoBase, file) {
  const base = path.basename(file, path.extname(file));
  let rest = base.length > videoBase.length && base.toLowerCase().startsWith(videoBase.toLowerCase()) ? base.slice(videoBase.length) : base;
  rest = rest.replace(/^[\s._-]+/, '');
  const parts = rest.split(/[\s._-]+/).filter(Boolean);
  let lang = '';
  for (const p of parts) {
    const k = p.toLowerCase();
    if (LANG_NAMES[k]) { lang = LANG_NAMES[k]; break; }
    const full = Object.values(LANG_NAMES).find((n) => n.toLowerCase() === k || (k === 'german' && n === 'Deutsch') || (k === 'english' && n === 'Englisch'));
    if (full) { lang = full; break; }
  }
  const forced = parts.some((p) => /^forced$/i.test(p));
  const label = [lang || (rest ? rest : 'Untertitel'), forced ? '(erzwungen)' : ''].filter(Boolean).join(' ');
  return { lang, forced, label: label + ' · ' + extOf(file).toUpperCase() };
}

/** Untertitel-Dateien zum Video: gleicher Name (auch mit Sprachkürzel) im Ordner oder in Subs/Untertitel. */
function findSubtitles(videoFile) {
  const dir = path.dirname(videoFile);
  const vbase = path.basename(videoFile, path.extname(videoFile));
  const want = norm(vbase);
  const out = [];
  const scan = (d, loose) => {
    let names;
    try { names = fs.readdirSync(d); } catch (_) { return; }
    for (const n of names) {
      if (!SUB_EXT.includes(extOf(n))) continue;
      const b = norm(path.basename(n, path.extname(n)));
      // Name muss mit dem Videonamen beginnen; im Unterordner Subs/<Videoname>/ reichen alle (typisch: 2_English.srt)
      if (!loose && !b.startsWith(want)) continue;
      const full = path.join(d, n);
      out.push({ path: full, name: n, ...subtitleLabel(vbase, full) });
    }
  };
  scan(dir, false);
  try {
    for (const n of fs.readdirSync(dir)) {
      if (!SUB_DIRS.includes(n.toLowerCase())) continue;
      const d = path.join(dir, n);
      // Subs/<Videoname>/*.srt (Serien-Releases) oder Subs/*.srt
      const nested = path.join(d, vbase);
      if (fs.existsSync(nested) && fs.statSync(nested).isDirectory()) scan(nested, true); else scan(d, false);
    }
  } catch (_) { /* Ordner nicht lesbar */ }
  // Deutsch zuerst, dann Englisch, dann der Rest; erzwungene ans Ende
  const rank = (s) => (s.forced ? 10 : 0) + (s.lang === 'Deutsch' ? 0 : s.lang === 'Englisch' ? 1 : s.lang ? 2 : 3);
  return out.sort((a, b) => rank(a) - rank(b) || a.name.localeCompare(b.name, 'de', { numeric: true }));
}

/** Text einer Untertiteldatei: UTF-8 (mit/ohne BOM), UTF-16 oder – bei kaputtem UTF-8 – Windows-1252 (alte deutsche .srt). */
function decodeText(buf) {
  if (buf.length >= 2 && buf[0] === 0xff && buf[1] === 0xfe) return new TextDecoder('utf-16le').decode(buf.subarray(2));
  if (buf.length >= 2 && buf[0] === 0xfe && buf[1] === 0xff) return new TextDecoder('utf-16be').decode(buf.subarray(2));
  const start = buf.length >= 3 && buf[0] === 0xef && buf[1] === 0xbb && buf[2] === 0xbf ? 3 : 0;
  try { return new TextDecoder('utf-8', { fatal: true }).decode(buf.subarray(start)); } catch (_) { return new TextDecoder('windows-1252').decode(buf); }
}

function readSubtitle(file) {
  if (!SUB_EXT.includes(extOf(file))) throw new Error('Keine Untertiteldatei');
  const st = fs.statSync(file);
  if (st.size > 20 << 20) throw new Error('Untertiteldatei zu groß');
  return { name: path.basename(file), path: file, format: extOf(file), text: decodeText(fs.readFileSync(file)) };
}

/** Videos eines Ordners in natürlicher Reihenfolge (Folge 2 vor Folge 10). */
function listVideos(dir, videoExt) {
  return fs.readdirSync(dir).filter((f) => videoExt.includes(extOf(f)))
    .sort((a, b) => a.localeCompare(b, 'de', { numeric: true, sensitivity: 'base' })).map((f) => path.join(dir, f));
}

/** Eingebetteten Text-Untertitel (MKV/MP4) mit FFmpeg als SRT herauslösen. */
function extractSubtitle(ffmpeg, file, streamIndex, codec) {
  return new Promise((resolve, reject) => {
    if (codec && !TEXT_SUB_CODECS.includes(codec)) { reject(new Error('Bild-Untertitel (z. B. PGS/DVD) werden nicht unterstützt – nur Text-Untertitel')); return; }
    const fmt = codec === 'ass' || codec === 'ssa' ? 'ass' : 'srt';
    execFile(ffmpeg, ['-hide_banner', '-loglevel', 'error', '-nostdin', '-i', file, '-map', '0:' + Number(streamIndex), '-f', fmt, 'pipe:1'],
      { windowsHide: true, maxBuffer: 64 << 20, encoding: 'buffer', timeout: 120000 }, (err, out, errOut) => {
        if (err) { reject(new Error(String(errOut || err.message).trim().split('\n').pop() || 'Untertitel konnte nicht gelesen werden')); return; }
        resolve({ format: fmt, text: decodeText(out) });
      });
  });
}

class Thumbs {
  constructor(dir) { this.dir = dir; }
  file(key) { return path.join(this.dir, crypto.createHash('sha1').update(String(key)).digest('hex').slice(0, 24) + '.jpg'); }
  save(key, dataUrl) {
    const m = /^data:image\/jpeg;base64,(.+)$/.exec(String(dataUrl || ''));
    if (!m) return false;
    const buf = Buffer.from(m[1], 'base64');
    if (buf.length > 400 << 10) return false;
    fs.mkdirSync(this.dir, { recursive: true });
    fs.writeFileSync(this.file(key), buf);
    return true;
  }
  get(keys) {
    const out = {};
    for (const k of (keys || []).slice(0, 60)) {
      try { out[k] = 'data:image/jpeg;base64,' + fs.readFileSync(this.file(k)).toString('base64'); } catch (_) { /* keins */ }
    }
    return out;
  }
  remove(key) { try { fs.unlinkSync(this.file(key)); } catch (_) { /* weg */ } }
}

/** Fenster: Mini-Player (klein, rechts unten, immer im Vordergrund) und zurück; „Immer im Vordergrund“. */
class WindowModes {
  constructor(screen) { this.screen = screen; this.mini = null; }
  setMini(win, on, aspect) {
    if (!win || win.isDestroyed()) return false;
    if (on && !this.mini) {
      this.mini = { bounds: win.getNormalBounds ? win.getNormalBounds() : win.getBounds(), max: win.isMaximized(), full: win.isFullScreen(), top: win.isAlwaysOnTop(), min: win.getMinimumSize() };
      if (this.mini.full) win.setFullScreen(false);
      if (this.mini.max) win.unmaximize();
      const wa = this.screen.getDisplayMatching(win.getBounds()).workArea;
      const a = aspect > 0.3 && aspect < 4 ? aspect : 16 / 9;
      const w = a >= 1 ? 480 : Math.round(300 * a);
      const h = Math.round(w / a);
      win.setMinimumSize(200, 120);
      win.setContentBounds({ x: wa.x + wa.width - w - 18, y: wa.y + wa.height - h - 48, width: w, height: h });
      win.setAlwaysOnTop(true, 'floating');
    } else if (!on && this.mini) {
      const m = this.mini;
      this.mini = null;
      win.setAlwaysOnTop(m.top, m.top ? 'floating' : undefined);
      win.setMinimumSize(m.min[0], m.min[1]);
      win.setBounds(m.bounds);
      if (m.max) win.maximize();
    }
    return !!this.mini;
  }
  /** Fenstergröße zum Merken (im Mini-Player die normale Größe) */
  boundsToSave(win) {
    if (this.mini) return { ...this.mini.bounds, max: this.mini.max };
    return { ...(win.getNormalBounds ? win.getNormalBounds() : win.getBounds()), max: win.isMaximized() };
  }
}

/** Gemerkte Fenstergröße nur übernehmen, wenn sie noch auf einem Bildschirm liegt. */
function restoreBounds(saved, screen) {
  if (!saved || !(saved.width >= 400) || !(saved.height >= 300)) return null;
  const visible = screen.getAllDisplays().some((d) => {
    const a = d.workArea;
    const ix = Math.min(a.x + a.width, saved.x + saved.width) - Math.max(a.x, saved.x);
    const iy = Math.min(a.y + a.height, saved.y + saved.height) - Math.max(a.y, saved.y);
    return ix > 120 && iy > 80;
  });
  return visible ? { x: saved.x, y: saved.y, width: saved.width, height: saved.height, max: !!saved.max } : { width: saved.width, height: saved.height, max: !!saved.max };
}

module.exports = { findSubtitles, readSubtitle, decodeText, subtitleLabel, listVideos, extractSubtitle, Thumbs, WindowModes, restoreBounds, TEXT_SUB_CODECS, SUB_EXT };
