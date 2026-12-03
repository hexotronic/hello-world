'use strict';
// Ausschnitt eines Videos speichern (FFmpeg): als MP4 (genau, neu kodiert), schnell ohne Neukodierung
// (schneidet an Schlüsselbildern), als GIF (eigene Farbpalette) oder nur den Ton (M4A).
const { spawn } = require('child_process');
const path = require('path');

const FORMATS = {
  mp4: { ext: 'mp4', label: 'MP4-Video' },
  copy: { ext: null, label: 'Original (schnell)' },
  gif: { ext: 'gif', label: 'GIF-Animation' },
  audio: { ext: 'm4a', label: 'Ton (M4A)' }
};

const COPY_OK = ['mp4', 'm4v', 'mov', 'mkv', 'webm', 'ts', 'm2ts', 'mts'];

/** Dateiendung der Ausgabe: „schnell“ behält den Container (MKV bleibt MKV), sonst je Format */
function outExt(format, file) {
  if (format === 'copy') {
    const e = path.extname(String(file)).slice(1).toLowerCase();
    return COPY_OK.includes(e) ? (e === 'm2ts' || e === 'mts' ? 'ts' : e) : 'mkv';
  }
  return (FORMATS[format] || FORMATS.mp4).ext;
}

/**
 * FFmpeg-Argumente. opts: {file, start, end, format, audio (Index der Tonspur), gifWidth, gifFps}
 * Zeiten in Sekunden; der Ausschnitt ist mindestens 0,1 s lang.
 */
function clipArgs(opts, out) {
  const start = Math.max(0, Number(opts.start) || 0);
  const end = Math.max(start + 0.1, Number(opts.end) || 0);
  const dur = end - start;
  const a = Number.isInteger(opts.audio) && opts.audio >= 0 ? opts.audio : 0;
  const head = ['-hide_banner', '-loglevel', 'error', '-nostdin', '-y', '-progress', 'pipe:1', '-nostats'];
  // Kapitel der Quelle passen nicht zum Ausschnitt (und würden in M4A/MP4 als eigene Datenspur landen)
  const time = ['-ss', start.toFixed(3), '-i', String(opts.file), '-t', dur.toFixed(3), '-map_chapters', '-1'];
  switch (opts.format) {
    case 'copy':
      return head.concat(time, ['-map', '0:v:0?', '-map', `0:a:${a}?`, '-c', 'copy', '-avoid_negative_ts', 'make_zero', out]);
    case 'gif': {
      const w = Math.max(120, Math.min(1280, Number(opts.gifWidth) || 480));
      const fps = Math.max(5, Math.min(30, Number(opts.gifFps) || 15));
      return head.concat(time, ['-filter_complex',
        `[0:v:0]fps=${fps},scale=${w}:-2:flags=lanczos,split[a][b];[a]palettegen=stats_mode=diff[p];[b][p]paletteuse=dither=bayer:bayer_scale=4`,
        '-loop', '0', '-an', out]);
    }
    case 'audio':
      return head.concat(time, ['-vn', '-map', `0:a:${a}`, '-c:a', 'aac', '-b:a', '192k', out]);
    default:
      return head.concat(time, ['-map', '0:v:0?', '-map', `0:a:${a}?`, '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '20', '-pix_fmt', 'yuv420p',
        '-c:a', 'aac', '-b:a', '160k', '-movflags', '+faststart', out]);
  }
}

/** Fortschritt aus „-progress pipe:1“ (out_time_us bzw. out_time_ms, beide in Mikrosekunden) */
function parseProgress(chunk, dur) {
  let frac = null;
  for (const line of String(chunk).split('\n')) {
    const m = /^out_time_(?:us|ms)=(\d+)/.exec(line.trim());
    if (m && dur > 0) frac = Math.max(0, Math.min(1, Number(m[1]) / 1e6 / dur));
    if (line.trim() === 'progress=end') frac = 1;
  }
  return frac;
}

class ClipExporter {
  constructor() { this.proc = null; }
  get busy() { return !!this.proc; }
  run(ffmpeg, opts, out, onProgress) {
    if (this.proc) return Promise.reject(new Error('Es wird schon ein Ausschnitt gespeichert'));
    const dur = Math.max(0.1, (Number(opts.end) || 0) - (Number(opts.start) || 0));
    return new Promise((resolve, reject) => {
      const p = spawn(ffmpeg, clipArgs(opts, out), { windowsHide: true });
      this.proc = p;
      let err = '';
      p.stdout.on('data', (d) => { const f = parseProgress(d, dur); if (f !== null && onProgress) onProgress(f); });
      p.stderr.on('data', (d) => { err = (err + d).slice(-4000); });
      p.on('error', (e) => { this.proc = null; reject(e); });
      p.on('close', (code, signal) => {
        const cancelled = p.cancelled;
        this.proc = null;
        if (cancelled) reject(new Error('Abgebrochen'));
        else if (code === 0) resolve(out);
        else {
          const last = err.trim().split('\n').pop() || 'FFmpeg-Fehler ' + (code ?? signal);
          reject(new Error(/libx264|Unknown encoder/i.test(err) ? 'Dieser FFmpeg kann kein H.264 kodieren – bitte „Original (schnell)“ wählen' : last));
        }
      });
    });
  }
  cancel() { if (this.proc) { this.proc.cancelled = true; this.proc.kill(); } }
}

module.exports = { FORMATS, outExt, clipArgs, parseProgress, ClipExporter };
