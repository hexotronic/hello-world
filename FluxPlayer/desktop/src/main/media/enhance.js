'use strict';
// „Video verbessern“: KI-Hochrechnung vorab statt in Echtzeit – mit Real-ESRGAN bzw. Real-CUGAN (ncnn + Vulkan,
// läuft auf jeder Vulkan-Grafikkarte, z. B. RTX 2070 Super). Ablauf:
//   FFmpeg dekodiert (ggf. mit Deinterlacing) und liefert PNG-Bilder über eine Pipe -> Blöcke zu je N Bildern
//   -> der Upscaler rechnet einen Block hoch, während FFmpeg den vorigen Block zu einem Segment kodiert
//   -> am Ende werden die Segmente mit Originalton, Untertiteln und Kapiteln zu einer MKV-Datei zusammengefügt.
// Nur wenige Blöcke liegen gleichzeitig auf der Platte; die Pipe bremst FFmpeg, wenn der Upscaler nicht nachkommt.
const { spawn, execFile } = require('child_process');
const crypto = require('crypto');
const EventEmitter = require('events');
const fs = require('fs');
const os = require('os');
const path = require('path');
const zip = require('./zip');
const { fetchFile } = require('./ffmpeg');
const { readJson, writeJson, killOrphans } = require('../jobstore');

const EXE = process.platform === 'win32' ? '.exe' : '';

/** Upscaler-Programme (portable Windows-Builds mit Modellen, ≈ 45 MB je Paket). */
const TOOLS = {
  realesrgan: {
    name: 'Real-ESRGAN',
    exe: 'realesrgan-ncnn-vulkan',
    url: 'https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/realesrgan-ncnn-vulkan-20220424-windows.zip',
    env: 'FLUX_REALESRGAN',
    license: 'BSD-3-Clause (Real-ESRGAN, Tencent ncnn)'
  },
  ytdlp: {
    name: 'yt-dlp',
    exe: 'yt-dlp',
    // eine einzelne Datei; immer die neueste Version (Videoseiten ändern sich oft)
    url: 'https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe',
    single: true,
    env: 'FLUX_YTDLP',
    license: 'Unlicense (yt-dlp)'
  },
  realcugan: {
    name: 'Real-CUGAN',
    exe: 'realcugan-ncnn-vulkan',
    url: 'https://github.com/nihui/realcugan-ncnn-vulkan/releases/download/20220728/realcugan-ncnn-vulkan-20220728-windows.zip',
    env: 'FLUX_REALCUGAN',
    license: 'MIT (realcugan-ncnn-vulkan, Real-CUGAN von bilibili)'
  }
};

/**
 * Voreinstellungen. scales = Faktoren, die das Modell kann; speed = Bilder/s auf einer RTX 2070 Super bei 720×576
 * (x4plus gemessen, die anderen geschätzt) – nur bis FluxPlayer auf dem eigenen PC gemessen hat (speeds.json).
 */
/** Maximale Qualität: jedes Bild 8× (gedreht/gespiegelt) rechnen und mitteln – weniger Artefakte, 8× langsamer. */
const TTA_FACTOR = 8;
const PRESETS = {
  real: {
    label: 'Realfilm & Spiele (Real-ESRGAN x4plus)',
    description: 'Stärkstes Modell für echte Aufnahmen: entrauscht, entfernt Kompressionsblöcke, schärft deutlich. Langsam.',
    tool: 'realesrgan', scales: [4], speed: 0.6
  },
  fast: {
    label: 'Schnell (Real-ESRGAN AnimeVideo v3)',
    description: 'Kleines, schnelles Netz – für Anime gebaut, bei Realfilm glatter und etwas „gemalt“.',
    tool: 'realesrgan', scales: [2, 3, 4], speed: 12
  },
  anime: {
    label: 'Anime & Zeichentrick (Real-CUGAN)',
    description: 'Sehr saubere Linien und Flächen, zurückhaltendes Entrauschen.',
    tool: 'realcugan', scales: [2, 3, 4], speed: 3
  }
};

const even = (x) => Math.max(2, Math.round(x / 2) * 2);
const ratio = (s) => { const m = /^(\d+)[:/](\d+)$/.exec(String(s || '')); return m && +m[1] > 0 && +m[2] > 0 ? +m[1] / +m[2] : 1; };

/**
 * Was genau gerechnet wird (rein rechnerisch, testbar).
 * info: ffprobe-Ergebnis (parseProbe), opts: {preset, targetHeight, fps, allFields, chunk, startAt, endAt, maxQuality}
 * fps: gewünschte Bilder/s des Ergebnisses (1 … Videobildrate, bei Halbbildern bis zur doppelten); 0 = wie das Video
 */
function enhancePlan(info, opts = {}, speeds = {}) {
  const v = info && info.video;
  if (!v || !v.width || !v.height) throw new Error('Kein Videobild in der Datei');
  const preset = PRESETS[opts.preset] ? opts.preset : 'fast';
  const p = PRESETS[preset];
  const target = Math.max(240, Math.min(4320, Math.round(opts.targetHeight || 1440)));
  const need = target / v.height;
  const scale = p.scales.find((s) => s >= need - 0.02) || p.scales[p.scales.length - 1];
  const upW = v.width * scale;
  const upH = v.height * scale;
  const dar = (v.width * ratio(v.sar)) / v.height;
  const outH = even(Math.min(target, upH));
  const outW = even(outH * dar);
  const deinterlace = v.interlaced === 'tff' || v.interlaced === 'bff' ? v.interlaced : null;
  const baseFps = v.fps > 0 && v.fps < 400 ? v.fps : 25;
  const maxFps = deinterlace ? baseFps * 2 : baseFps;
  // gewünschte Bildrate (weniger Bilder = entsprechend schneller; die Frame-Generierung ergänzt beim Abspielen)
  let want = opts.fps > 0 ? Number(opts.fps) : deinterlace && opts.allFields ? maxFps : baseFps;
  want = Math.max(1, Math.min(maxFps, want));
  const near = (a, b) => Math.abs(a - b) < 0.01;
  if (near(want, baseFps)) want = baseFps;
  if (near(want, maxFps)) want = maxFps;
  // mehr Bilder als Vollbilder gibt es nur aus den einzelnen Halbbildern
  const allFields = !!deinterlace && want > baseFps;
  const fps = want;
  const m = /^(\d+)\/(\d+)$/.exec(v.rate || '');
  const rate = m && fps === baseFps ? `${m[1]}/${m[2]}` : m && fps === maxFps ? `${+m[1] * 2}/${m[2]}` : String(Math.round(fps * 1000) / 1000);
  const duration = info.duration || 0;
  // ab einer Stelle (z. B. der aktuellen Wiedergabeposition) – das Ergebnis beginnt dann dort
  const startAt = opts.startAt > 0 && opts.startAt < duration - 1 ? Math.round(opts.startAt * 1000) / 1000 : 0;
  // bis zu einer Stelle (Ausschnitt); 0 = bis zum Ende
  const endAt = opts.endAt > startAt + 0.2 && opts.endAt < duration - 0.05 ? Math.round(opts.endAt * 1000) / 1000 : 0;
  const frames = Math.max(1, Math.round(((endAt || duration) - startAt) * fps));
  const tta = !!opts.maxQuality;
  // so viele Bilder je Block, dass hochgerechnete PNGs grob 1 GB belegen (mindestens 6, höchstens 240)
  const chunk = opts.chunk > 0 ? Math.round(opts.chunk) : Math.max(6, Math.min(240, Math.floor(1e9 / (upW * upH * 3 * 0.7))));
  // Real-CUGAN „pro“ (bessere Details) gibt es für 2× und 3×
  const cuganDir = tta && scale <= 3 ? 'models-pro' : 'models-se';
  const model = p.tool === 'realcugan' ? `${cuganDir}/up${scale}x-conservative` : preset === 'real' ? 'realesrgan-x4plus' : `realesr-animevideov3-x${scale}`;
  // Geschwindigkeit in Pixel/s der Quelle: auf diesem PC gemessen, sonst Vorgabe
  const measured = speeds && speeds[preset] > 0 ? speeds[preset] : 0;
  const pxRate = (measured || p.speed * 720 * 576) / (tta ? TTA_FACTOR : 1);
  const estimate = frames * (v.width * v.height) / pxRate;
  return {
    preset, tool: p.tool, model, scale, srcW: v.width, srcH: v.height, upW, upH, outW, outH, tta, cuganDir,
    deinterlace, allFields, fps, baseFps, maxFps, rate, frames, chunk, startAt, endAt, duration, estimateSeconds: Math.round(estimate),
    estimateMeasured: !!measured, framesPerSecond: +(pxRate / (v.width * v.height)).toFixed(3)
  };
}

/** Argumente für den Upscaler (Ordner rein, Ordner raus, PNG). */
function toolArgs(plan, toolDir, inDir, outDir) {
  if (plan.tool === 'realcugan') {
    return ['-i', inDir, '-o', outDir, '-n', '0', '-s', String(plan.scale), '-m', path.join(toolDir, plan.cuganDir || 'models-se'), '-f', 'png', ...(plan.tta ? ['-x'] : [])];
  }
  const name = plan.preset === 'real' ? 'realesrgan-x4plus' : 'realesr-animevideov3';
  return ['-i', inDir, '-o', outDir, '-n', name, '-s', String(plan.scale), '-m', path.join(toolDir, 'models'), '-f', 'png', ...(plan.tta ? ['-x'] : [])];
}

/**
 * FFmpeg: dekodieren (Deinterlacing, feste Bildrate) und als PNG-Folge auf stdout. fromFrame: erst ab diesem Bild
 * ausgeben (Fortsetzen) – gezählt hinter dem fps-Filter, also bildgenau dieselbe Folge wie beim ersten Mal.
 */
function decodeArgs(file, plan, fromFrame = 0) {
  const vf = [];
  if (plan.deinterlace) vf.push(`bwdif=mode=${plan.allFields ? 'send_field' : 'send_frame'}:parity=${plan.deinterlace}:deint=all`);
  vf.push(`fps=${plan.rate}`);
  if (fromFrame > 0) vf.push(`trim=start_frame=${Math.round(fromFrame)}`);
  vf.push('format=rgb24');
  const seek = plan.startAt > 0 ? ['-ss', plan.startAt.toFixed(3)] : [];
  if (plan.endAt > 0) seek.push('-t', (plan.endAt - plan.startAt).toFixed(3));
  return ['-hide_banner', '-loglevel', 'error', '-nostdin', ...seek, '-i', file, '-map', '0:v:0', '-an', '-sn', '-dn',
    // passthrough: die Bildrate ist schon durch den fps-Filter fest – sonst füllt FFmpeg Zeitlücken mit Kopien
    '-vf', vf.join(','), '-fps_mode', 'passthrough', '-c:v', 'png', '-compression_level', '1', '-f', 'image2pipe', 'pipe:1'];
}

/** Hohe Qualität für das Ergebnis (wird ja nur einmal gerechnet). */
function encoderArgs(encoder) {
  switch (encoder) {
    case 'h264_nvenc': return ['-c:v', 'h264_nvenc', '-preset', 'p6', '-tune', 'hq', '-rc', 'vbr', '-cq', '18', '-b:v', '0', '-profile:v', 'high'];
    case 'h264_qsv': return ['-c:v', 'h264_qsv', '-global_quality', '18', '-profile:v', 'high'];
    case 'h264_amf': return ['-c:v', 'h264_amf', '-quality', 'quality', '-rc', 'cqp', '-qp_i', '17', '-qp_p', '19', '-profile:v', 'high'];
    case 'h264_mf': return ['-c:v', 'h264_mf', '-rate_control', 'quality', '-quality', '95'];
    default: return ['-c:v', 'libx264', '-preset', 'medium', '-crf', '17', '-profile:v', 'high'];
  }
}

/** FFmpeg: hochgerechneten Block auf Zielgröße (Lanczos, quadratische Pixel, BT.709) kodieren. */
function segmentArgs(plan, upDir, out, encoder) {
  const hd = plan.outH >= 720;
  const scale = `scale=${plan.outW}:${plan.outH}:flags=lanczos` + (hd ? ':out_color_matrix=bt709' : '');
  const color = hd ? ['-colorspace', 'bt709', '-color_primaries', 'bt709', '-color_trc', 'bt709'] : [];
  return ['-hide_banner', '-loglevel', 'error', '-nostdin', '-y', '-framerate', plan.rate, '-start_number', '1', '-i', path.join(upDir, '%08d.png'),
    '-vf', `${scale},setsar=1,format=yuv420p`, ...encoderArgs(encoder), '-g', String(Math.max(12, Math.round(plan.fps * 2))), ...color,
    '-an', '-f', 'mp4', '-movflags', 'frag_keyframe+empty_moov+default_base_moof', out];
}

const isUrl = (s) => /^(https?|nas):\/\//i.test(String(s || ''));
/** Dateiendungen, bei denen ein Link direkt auf ein Video/einen Stream zeigt (sonst: Webseite -> yt-dlp). */
const DIRECT_EXT = ['mp4', 'm4v', 'mov', 'mkv', 'webm', 'avi', 'wmv', 'flv', 'ts', 'm2ts', 'mts', 'mpg', 'mpeg', 'vob', 'ogv', '3gp', 'm3u8', 'mpd'];
function looksDirect(url) {
  try {
    const u = new URL(url);
    const m = /\.([a-z0-9]+)$/i.exec(u.pathname);
    return !!(m && DIRECT_EXT.includes(m[1].toLowerCase())) || /\/media\/[0-9a-f]{8,}/i.test(u.pathname);
  } catch (_) { return false; }
}

/** Dateiname aus einem Titel (Windows-tauglich). */
function safeName(title) {
  const t = String(title || '').replace(/[<>:"/\\|?*\u0000-\u001f]+/g, ' ').replace(/\s+/g, ' ').trim().replace(/[. ]+$/, '');
  return (t || 'Internetvideo').slice(0, 120);
}

/** Titel aus einer Video-Adresse (letzter Pfadteil ohne Endung). */
function titleFromUrl(url) {
  try {
    const u = new URL(url);
    const parts = u.pathname.split('/').filter(Boolean).map((x) => decodeURIComponent(x));
    const generic = (x) => !x || /^(index|master|playlist|media|video|stream|manifest)$/i.test(x) || /^[0-9a-f]{16,}$/i.test(x);
    const last = (parts.pop() || '').replace(/\.[a-z0-9]+$/i, '');
    if (!generic(last)) return last;
    const prev = parts.pop();
    return prev && !generic(prev) ? prev : u.hostname;
  } catch (_) { return 'Internetvideo'; }
}

/** FFmpeg: Video-Link (Datei oder Stream) unverändert in eine lokale MKV-Datei kopieren, Fortschritt über stdout. */
function fetchArgs(url, out) {
  return ['-hide_banner', '-loglevel', 'error', '-nostdin', '-y', '-reconnect', '1', '-reconnect_streamed', '1', '-reconnect_delay_max', '10',
    '-i', url, '-map', '0:v:0', '-map', '0:a?', '-sn', '-dn', '-c', 'copy', '-f', 'matroska', '-progress', 'pipe:1', '-nostats', out];
}

/** yt-dlp: Video einer Webseite (YouTube & Co.) laden – höchstens maxHeight, Video + Ton als MKV. */
function ytdlpArgs(url, outTemplate, ffmpegDir, maxHeight) {
  const h = Math.max(240, Math.round(maxHeight || 1080));
  return ['--no-playlist', '--no-warnings', '--newline', '--ffmpeg-location', ffmpegDir,
    '-f', `bv*[height<=${h}]+ba/b[height<=${h}]/bv*+ba/b`, '--merge-output-format', 'mkv', '-o', outTemplate,
    '--print', 'before_dl:FLUXTITLE %(title)s', '--print', 'after_move:FLUXFILE %(filepath)s',
    '--progress', '--progress-template', 'download:FLUXPROG %(progress.downloaded_bytes)s %(progress.total_bytes,progress.total_bytes_estimate)s', url];
}

/** Untertitel, die Matroska ohne Umwandlung aufnimmt. */
const MKV_SUBS = ['subrip', 'ass', 'ssa', 'webvtt', 'hdmv_pgs_subtitle', 'dvd_subtitle', 'dvb_subtitle', 'text'];

/** FFmpeg: Segmente + Originalton/Untertitel/Kapitel -> MKV. */
function muxArgs(listFile, file, out, streams, audioCopy = true, startAt = 0, videoOffset = 0, endAt = 0) {
  const a = ['-hide_banner', '-loglevel', 'error', '-nostdin', '-y'];
  if (videoOffset > 0.0005) a.push('-itsoffset', videoOffset.toFixed(3));
  a.push('-f', 'concat', '-safe', '0', '-i', listFile);
  if (startAt > 0) a.push('-ss', startAt.toFixed(3));
  if (endAt > 0) a.push('-t', (endAt - startAt).toFixed(3));
  a.push('-i', file, '-map', '0:v:0', '-map', '1:a?');
  const convert = [];
  let si = 0;
  for (const s of streams.filter((x) => x.codec_type === 'subtitle')) {
    if (MKV_SUBS.includes(s.codec_name)) a.push('-map', `1:${s.index}`);
    else if (s.codec_name === 'mov_text') { a.push('-map', `1:${s.index}`); convert.push(`-c:s:${si}`, 'srt'); } // MP4-Untertitel -> SRT
    else continue;
    si++;
  }
  // allgemeine Angaben zuerst, die genauere (einzelner Untertitel) danach – bei FFmpeg gewinnt die spätere
  a.push('-map', '1:t?', '-map_metadata', '1', '-map_chapters', startAt > 0 || endAt > 0 ? '-1' : '1', '-c:v', 'copy', '-c:s', 'copy', ...convert, '-c:t', 'copy');
  // ab einer Startstelle Ton neu kodieren: beim Kopieren mit -ss verschiebt FFmpeg sonst das Video um die Startzeit
  if (audioCopy && !(startAt > 0)) a.push('-c:a', 'copy'); else a.push('-c:a', 'aac', '-b:a', '256k');
  a.push('-f', 'matroska', out);
  return a;
}

/** Oberste MP4-Boxen [{type, start, end}] */
function mp4Boxes(buf, from = 0, to = buf.length) {
  const out = [];
  let pos = from;
  while (pos + 8 <= to) {
    let size = buf.readUInt32BE(pos);
    const type = buf.toString('latin1', pos + 4, pos + 8);
    if (size === 1) size = Number(buf.readBigUInt64BE(pos + 8));
    else if (size === 0) size = to - pos;
    if (size < 8 || pos + size > to) break;
    out.push({ type, start: pos, end: pos + size });
    pos += size;
  }
  return out;
}

/**
 * Index eines fragmentierten MP4 (eine Spur): Init-Teil (ftyp+moov) und Fragmente (moof+mdat) mit Startzeit in
 * Sekunden (aus tfdt / mdhd-Zeitbasis). Für die Ton-Spur der Vorschau.
 */
function fmp4Index(buf) {
  const boxes = mp4Boxes(buf);
  const moov = boxes.find((b) => b.type === 'moov');
  const firstMoof = boxes.find((b) => b.type === 'moof');
  if (!moov || !firstMoof) throw new Error('Kein fragmentiertes MP4');
  const md = buf.indexOf('mdhd', moov.start, 'latin1');
  const v1 = buf[md + 4] === 1;
  const timescale = buf.readUInt32BE(md + 4 + 4 + (v1 ? 16 : 8));
  const frags = [];
  for (let i = 0; i < boxes.length; i++) {
    if (boxes[i].type !== 'moof') continue;
    const moof = boxes[i];
    const mdat = boxes[i + 1] && boxes[i + 1].type === 'mdat' ? boxes[i + 1] : null;
    const t = buf.indexOf('tfdt', moof.start, 'latin1');
    if (t < 0 || t > moof.end || !mdat) continue;
    const base = buf[t + 4] === 1 ? Number(buf.readBigUInt64BE(t + 8)) : buf.readUInt32BE(t + 8);
    frags.push({ time: base / timescale, start: moof.start, end: mdat.end });
  }
  // letztes Fragment: so lang wie das vorige (genauer bräuchte es die Sample-Tabelle; für die Vorschau reicht das)
  for (let i = 0; i < frags.length; i++) frags[i].dur = i + 1 < frags.length ? frags[i + 1].time - frags[i].time : i > 0 ? frags[i - 1].dur : 1;
  return { init: buf.subarray(0, firstMoof.start), frags, timescale };
}

/** PNG-Bilder aus einem Byte-Strom herauslösen (Signatur … IEND). */
class PngSplitter {
  constructor(onImage) { this.onImage = onImage; this.parts = []; this.len = 0; }
  push(chunk) {
    this.parts.push(chunk);
    this.len += chunk.length;
    for (;;) {
      if (this.len < 8) return;
      const buf = this.parts.length === 1 ? this.parts[0] : Buffer.concat(this.parts, this.len);
      this.parts = [buf];
      if (buf.readUInt32BE(0) !== 0x89504e47) throw new Error('PNG-Strom beschädigt');
      let pos = 8;
      let end = -1;
      while (pos + 8 <= buf.length) {
        const n = buf.readUInt32BE(pos);
        const type = buf.toString('latin1', pos + 4, pos + 8);
        const next = pos + 12 + n;
        if (next > buf.length) break;
        pos = next;
        if (type === 'IEND') { end = pos; break; }
      }
      if (end < 0) return;
      const img = buf.subarray(0, end);
      const rest = buf.subarray(end);
      this.parts = rest.length ? [rest] : [];
      this.len = rest.length;
      this.onImage(img);
    }
  }
}

/** Kleine Warteschlange für die Fließband-Stufen. */
class Queue {
  constructor() { this.items = []; this.waiters = []; this.closed = false; }
  push(x) { const w = this.waiters.shift(); if (w) w(x); else this.items.push(x); }
  close() { this.closed = true; for (const w of this.waiters.splice(0)) w(null); }
  get size() { return this.items.length; }
  next() { return this.items.length ? Promise.resolve(this.items.shift()) : this.closed ? Promise.resolve(null) : new Promise((r) => this.waiters.push(r)); }
}

function countPng(dir) {
  try { return fs.readdirSync(dir).filter((f) => f.endsWith('.png')).length; } catch (_) { return 0; }
}

function lowPriority(proc) {
  try { os.setPriority(proc.pid, os.constants.priority.PRIORITY_BELOW_NORMAL); } catch (_) { /* egal */ }
}

/** Zielname neben dem Original: „Name (verbessert 1440p).mkv“, bei Bedarf mit Nummer. */
/** 754 s -> „12.34“, 3725 s -> „1.02.05“ (für Dateinamen, ohne Doppelpunkt) */
function clock(t) {
  const s = Math.max(0, Math.floor(t));
  const h = Math.floor(s / 3600); const m = Math.floor((s % 3600) / 60); const sec = String(s % 60).padStart(2, '0');
  return h ? `${h}.${String(m).padStart(2, '0')}.${sec}` : `${m}.${sec}`;
}

function outputPath(file, plan, fallbackDir, title) {
  const base = title ? safeName(title) : path.basename(file).replace(/\.[^.]+$/, '');
  const range = plan.startAt > 0 || plan.endAt > 0 ? `, ${clock(plan.startAt)}–${clock(plan.endAt || plan.duration)}` : '';
  const name = (n) => `${base} (verbessert ${plan.outH}p${range}${n > 1 ? ' ' + n : ''}).mkv`;
  // Internetvideos: in den Ausweichordner (Videos\FluxPlayer), Dateien: neben das Original
  let dir = title ? fallbackDir || os.tmpdir() : path.dirname(file);
  try { fs.accessSync(dir, fs.constants.W_OK); } catch (_) { dir = fallbackDir || os.tmpdir(); }
  fs.mkdirSync(dir, { recursive: true });
  let n = 1;
  while (fs.existsSync(path.join(dir, name(n)))) n++;
  return path.join(dir, name(n));
}

class Enhancer extends EventEmitter {
  /** media: MediaTool (FFmpeg + Encoder-Wahl), dataDir: userData, outDir: Ausweichordner für Ergebnisse */
  constructor(media, dataDir, outDir) {
    super();
    this.media = media;
    this.dir = path.join(dataDir, 'enhance');
    this.outDir = outDir;
    this.job = null;
    this.downloading = null;
    this.infoCache = new Map();
    try { this.speeds = JSON.parse(fs.readFileSync(path.join(this.dir, 'speeds.json'), 'utf8')) || {}; } catch (_) { this.speeds = {}; }
    // Zwischenstände unterbrochener/angehaltener Aufträge (userData/enhance/jobs/<id>/job.json)
    this.jobsDir = path.join(this.dir, 'jobs');
    this.saved = new Map();
    this.restore();
  }

  /** Beim Start: Zwischenstände einlesen; Helfer eines abgestürzten FluxPlayer (z. B. der Upscaler) beenden */
  restore() {
    let ids = [];
    try { ids = fs.readdirSync(this.jobsDir); } catch (_) { return; }
    for (const id of ids) {
      const d = path.join(this.jobsDir, id);
      const data = readJson(path.join(d, 'job.json'));
      if (!data || data.id !== id || !data.opts || !['run', 'paused', 'error'].includes(data.state)) {
        try { fs.rmSync(d, { recursive: true, force: true }); } catch (_) { /* egal */ }
        continue;
      }
      killOrphans(data.pids, d);
      data.pids = [];
      if (data.state === 'run') { data.state = 'paused'; data.reason = 'crash'; writeJson(path.join(d, 'job.json'), data); }
      this.saved.set(id, data);
    }
  }

  /** ein Auftrag ist zu Ende: Zwischenstand behalten (Pause, Fehler mit Fortschritt) oder vergessen */
  settled(job) {
    if (job.kept) this.saved.set(job.id, job.data()); else this.saved.delete(job.id);
  }

  /** unterbrochene/angehaltene Aufträge für die Anzeige (der gerade laufende nicht) */
  interrupted() {
    const running = this.job && !this.job.finished ? this.job.id : null;
    // inzwischen gelöscht (z. B. von Hand)? dann vergessen
    for (const id of [...this.saved.keys()]) if (id !== running && !fs.existsSync(path.join(this.jobsDir, id, 'job.json'))) this.saved.delete(id);
    return [...this.saved.values()].filter((d) => d.id !== running).map((d) => {
      const p = d.plan;
      const segs = Array.isArray(d.segs) ? d.segs : [];
      const last = segs[segs.length - 1];
      const enc = last ? last.first + last.count : 0;
      const total = d.frameTotal || (p && p.frames) || 0;
      return {
        id: d.id, name: d.title || path.basename(d.url || d.file || ''), source: d.url || d.file, url: d.url || null, output: d.output || null,
        reason: d.state === 'error' ? 'error' : d.reason || 'paused', error: d.error || null, fraction: total ? Math.min(0.999, enc / total) : 0,
        out: p ? `${p.outW}×${p.outH}` : '', preset: d.opts && d.opts.preset, label: (PRESETS[(d.opts && d.opts.preset) || ''] || {}).label || '',
        startAt: p ? p.startAt : 0, endAt: p ? p.endAt : 0, updated: d.updated || 0, bytes: dirSize(path.join(this.jobsDir, d.id))
      };
    }).sort((a, b) => b.updated - a.updated);
  }

  /** Anhalten: laufender Auftrag behält seinen Zwischenstand und lässt sich später fortsetzen (auch nach Neustart) */
  pause() {
    if (this.job && !this.job.finished) this.job.pause('paused');
    return this.status();
  }

  /** Beim Beenden von FluxPlayer: laufenden Auftrag sofort anhalten und den Zwischenstand sichern */
  shutdown() {
    const j = this.job;
    if (!j || j.finished) return;
    j.pause('quit');
    j.save('paused');
  }

  /** angehaltenen/unterbrochenen Auftrag fortsetzen – ab dem letzten fertigen Abschnitt */
  async resume(id) {
    if (this.job && !this.job.finished) throw new Error('Es läuft schon eine Verbesserung');
    const data = this.saved.get(id);
    if (!data) throw new Error('Dieser Zwischenstand ist nicht mehr da');
    if (!this.media || !this.media.available) throw new Error('FFmpeg fehlt');
    const tool = data.plan ? data.plan.tool : PRESETS[data.opts.preset] ? PRESETS[data.opts.preset].tool : 'realesrgan';
    const exe = this.locate(tool);
    if (!exe) throw new Error(TOOLS[tool].name + ' ist noch nicht geladen');
    if (!data.url || data.fetched) {
      if (!data.file || !fs.existsSync(data.file)) throw new Error('Die Quelldatei ist nicht mehr da: ' + (data.file || ''));
      if (data.sig && fileSig(data.file) !== data.sig) throw new Error('Die Quelldatei wurde seit dem Zwischenstand verändert – bitte verwerfen und neu beginnen');
    } else if (data.viaYtdlp && !this.locate('ytdlp')) throw new Error('yt-dlp ist noch nicht geladen');
    if (!data.encoder) { await this.media.pickEncoder(); data.encoder = this.media.encoder; }
    killOrphans(data.pids, path.join(this.jobsDir, id));
    const job = new Job(this, data.file, data.plan || null, exe, data.output || null, data);
    this.job = job;
    job.run().catch(() => {});
    return job.view();
  }

  /** Zwischenstand löschen */
  discard(id) {
    if (this.job && this.job.id === id && !this.job.finished) { this.job.cancel(); return this.status(); }
    const data = this.saved.get(id);
    this.saved.delete(id);
    if (data && data.output) { try { fs.rmSync(data.output + '.part', { force: true }); } catch (_) { /* egal */ } }
    try { fs.rmSync(path.join(this.jobsDir, String(id).replace(/[^0-9a-z]/gi, '')), { recursive: true, force: true }); } catch (_) { /* egal */ }
    if (this.job && this.job.id === id) this.job.kept = false;
    return this.status();
  }

  /** gemessene Geschwindigkeit (Pixel/s der Quelle, ohne Maximal-Modus) merken – für realistische Dauer-Schätzungen */
  recordSpeed(preset, pxPerSec) {
    if (!(pxPerSec > 0)) return;
    const old = this.speeds[preset];
    this.speeds[preset] = old > 0 ? old * 0.5 + pxPerSec * 0.5 : pxPerSec;
    try { fs.mkdirSync(this.dir, { recursive: true }); fs.writeFileSync(path.join(this.dir, 'speeds.json'), JSON.stringify(this.speeds)); } catch (_) { /* egal */ }
  }

  /** ffprobe-Ergebnis zwischenspeichern (die Zeilensprung-Prüfung dauert etwas) */
  async probeCached(source, opts) {
    let key = source;
    if (!isUrl(source)) { try { const st = fs.statSync(source); key += '|' + st.size + '|' + st.mtimeMs; } catch (_) { /* egal */ } }
    if (this.infoCache.has(key)) return this.infoCache.get(key);
    const info = await this.media.probe(source, opts);
    if (info && info.video) { this.infoCache.set(key, info); if (this.infoCache.size > 20) this.infoCache.delete(this.infoCache.keys().next().value); }
    return info;
  }

  locate(tool) {
    const t = TOOLS[tool];
    if (!t) return null;
    if (process.env[t.env]) return fs.existsSync(process.env[t.env]) ? process.env[t.env] : null;
    const p = path.join(this.dir, tool, t.exe + EXE);
    if (fs.existsSync(p)) return p;
    if (tool === 'ytdlp') { // auch ein installiertes yt-dlp nutzen
      for (const d of String(process.env.PATH || '').split(path.delimiter).filter(Boolean)) {
        const q = path.join(d, t.exe + EXE);
        try { if (fs.statSync(q).isFile()) return q; } catch (_) { /* weiter */ }
      }
    }
    return null;
  }

  status() {
    const tools = {};
    for (const k of Object.keys(TOOLS)) tools[k] = !!this.locate(k);
    return {
      tools, downloading: this.downloading ? this.downloading.tool : null, ffmpeg: !!(this.media && this.media.available),
      canDownload: process.platform === 'win32' || !!process.env.FLUX_ENHANCE_URL, job: this.job ? this.job.view() : null, interrupted: this.interrupted(),
      presets: Object.entries(PRESETS).map(([id, p]) => ({ id, label: p.label, description: p.description, tool: p.tool, toolName: TOOLS[p.tool].name, license: TOOLS[p.tool].license }))
    };
  }

  /** Upscaler-Paket laden und nach userData/enhance/<tool> entpacken (Unterordner wie models/ bleiben). */
  async download(tool, progress = () => {}) {
    const t = TOOLS[tool];
    if (!t) throw new Error('Unbekanntes Werkzeug');
    if (this.downloading) return this.downloading.promise;
    const run = (async () => {
      const dest = path.join(this.dir, tool);
      const tmp = path.join(os.tmpdir(), `fluxplayer-${tool}-${process.pid}.zip`);
      try {
        await fetchFile(process.env.FLUX_ENHANCE_URL || t.url, tmp, progress);
        if (t.single) {
          fs.mkdirSync(dest, { recursive: true });
          fs.copyFileSync(tmp, path.join(dest, t.exe + EXE));
          if (process.platform !== 'win32') fs.chmodSync(path.join(dest, t.exe + EXE), 0o755);
          if (!this.locate(tool)) throw new Error(t.name + ' nach dem Laden nicht gefunden');
          return this.status();
        }
        const entries = zip.readEntries(fs.readFileSync(tmp)).map((e) => e.name);
        const exe = entries.find((n) => new RegExp('(^|/)' + t.exe + '(\\.exe)?$', 'i').test(n));
        if (!exe) throw new Error(t.exe + ' nicht im Archiv');
        const prefix = exe.slice(0, exe.length - path.posix.basename(exe).length); // Ordner im Archiv
        fs.rmSync(dest, { recursive: true, force: true });
        zip.extract(tmp, dest, (n) => (n.startsWith(prefix) && !/\.(mp4|jpg)$/i.test(n) ? n.slice(prefix.length) : null), { keepDirs: true });
        if (process.platform !== 'win32') { try { fs.chmodSync(path.join(dest, t.exe), 0o755); } catch (_) { /* egal */ } }
        if (!this.locate(tool)) throw new Error(t.name + ' nach dem Entpacken nicht gefunden');
        return this.status();
      } finally {
        try { fs.unlinkSync(tmp); } catch (_) { /* egal */ }
        this.downloading = null;
      }
    })();
    this.downloading = { tool, promise: run };
    return run;
  }

  /**
   * Vorschau der Planung: Datei oder Video-Link -> {info, plan}; Webseite (YouTube & Co.) -> {web: true}
   * (Auflösung erst nach dem Laden bekannt).
   */
  async preview(source, opts = {}) {
    if (!this.media || !this.media.available) return null;
    if (isUrl(source)) {
      const info = await Promise.race([this.probeCached(source, { deinterlace: false }).catch(() => null), new Promise((r) => setTimeout(() => r(null), 15000))]);
      if (!info || !info.video) return { web: !looksDirect(source), direct: looksDirect(source), title: titleFromUrl(source), error: looksDirect(source) ? 'Video-Adresse nicht erreichbar' : null, speeds: this.speeds };
      return { info, plan: enhancePlan(info, opts, this.speeds), title: (info.title || titleFromUrl(source)) };
    }
    const info = await this.probeCached(source);
    return { info, plan: enhancePlan(info, opts, this.speeds) };
  }

  /** Auftrag starten (nur einer gleichzeitig). source: Datei oder Link; opts: {preset, targetHeight, allFields, chunk, startAt} */
  async start(file, opts = {}) {
    if (this.job && !this.job.finished) throw new Error('Es läuft schon eine Verbesserung');
    if (!this.media || !this.media.available) throw new Error('FFmpeg fehlt');
    if (isUrl(file)) {
      // Link: erst laden (Datei/Stream per FFmpeg, Webseite per yt-dlp), dann wie eine Datei verbessern
      const preset = PRESETS[opts.preset] ? opts.preset : 'fast';
      const exe = this.locate(PRESETS[preset].tool);
      if (!exe) throw new Error(TOOLS[PRESETS[preset].tool].name + ' ist noch nicht geladen');
      const viaYtdlp = !looksDirect(file) && !(await this.media.probe(file, { deinterlace: false }).then((i) => !!(i && i.video)).catch(() => false));
      if (viaYtdlp && !this.locate('ytdlp')) throw new Error('yt-dlp ist noch nicht geladen');
      await this.media.pickEncoder();
      const job = new Job(this, file, null, exe, null);
      job.url = file;
      job.sig = '';
      job.viaYtdlp = viaYtdlp;
      job.opts = { ...opts, preset, chunk: opts.chunk || +process.env.FLUX_ENHANCE_CHUNK || 0 };
      this.job = job;
      job.run().catch(() => {});
      return job.view();
    }
    const info = await this.probeCached(file);
    const plan = enhancePlan(info, { ...opts, chunk: opts.chunk || +process.env.FLUX_ENHANCE_CHUNK || 0 }, this.speeds);
    const exe = this.locate(plan.tool);
    if (!exe) throw new Error(TOOLS[plan.tool].name + ' ist noch nicht geladen');
    await this.media.pickEncoder();
    const job = new Job(this, file, plan, exe, outputPath(file, plan, this.outDir));
    job.opts = { ...opts };
    this.job = job;
    job.run().catch(() => {});
    return job.view();
  }

  /** Vorschau: fertig kodierter Abschnitt i (fragmentiertes MP4) samt Startzeit, oder null. */
  segment(id, i) {
    const j = this.job;
    if (!j || j.id !== id || !j.segments[i]) return null;
    const sg = j.segments[i];
    try { return { start: sg.time, duration: sg.frames / j.plan.fps, data: fs.readFileSync(sg.file) }; } catch (_) { return null; }
  }

  /** Vorschau: Ton als fragmentiertes AAC (einmal erzeugt); Ausschnitt [from, to) in Sekunden, auf Wunsch mit Init-Teil. */
  async audio(id, from, to, withInit) {
    const j = this.job;
    if (!j || j.id !== id) return null;
    const a = await j.previewAudio();
    if (!a) return { none: true };
    const parts = a.index.frags.filter((f) => f.time + f.dur > from && f.time < to);
    const chunks = parts.map((f) => a.buf.subarray(f.start, f.end));
    if (withInit) chunks.unshift(a.index.init);
    const end = j.plan.endAt > 0 ? j.plan.endAt : j.plan.duration;
    const total = end > 0 ? Math.min(a.duration, end) : a.duration;
    return { data: Buffer.concat(chunks), end: parts.length ? Math.min(total, parts[parts.length - 1].time + parts[parts.length - 1].dur) : from, total };
  }

  cancel() { if (this.job && !this.job.finished) this.job.cancel(); return this.status(); }
  stopAll() { this.cancel(); }
}

const segName = (k) => `seg-${String(k).padStart(5, '0')}.mp4`;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
/** Größe + Änderungszeit: erkennt, ob die Quelle seit dem Zwischenstand verändert wurde */
function fileSig(f) {
  try { const st = fs.statSync(f); return `${st.size}|${Math.round(st.mtimeMs)}`; } catch (_) { return ''; }
}
function dirSize(d) {
  let n = 0;
  try {
    for (const e of fs.readdirSync(d, { withFileTypes: true })) {
      const f = path.join(d, e.name);
      if (e.isDirectory()) n += dirSize(f); else { try { n += fs.statSync(f).size; } catch (_) { /* weg */ } }
    }
  } catch (_) { /* weg */ }
  return n;
}
/** so oft rechnet ein Auftrag nach einem Fehler von selbst weiter (nur wenn der letzte Versuch etwas geschafft hat) */
const MAX_RETRIES = 3;

class Job {
  /** saved: Zwischenstand aus job.json (Fortsetzen nach Absturz, Beenden oder Pause) */
  constructor(owner, file, plan, exe, output, saved = null) {
    this.owner = owner;
    this.id = saved ? saved.id : crypto.randomBytes(6).toString('hex');
    this.file = file;
    this.plan = plan;
    this.exe = exe;
    this.output = output;
    // Arbeitsordner mit dem Zwischenstand (fertige Abschnitte, hochgerechnete Blöcke, geladene Quelle)
    this.dir = path.join(owner.jobsDir, this.id);
    this.tmp = this.dir;
    this.stage = 'Vorbereitung';
    this.done = 0;
    this.decoded = 0;
    this.procs = new Set();
    this.cancelled = false;
    this.finished = false;
    this.error = null;
    this.started = Date.now();
    this.firstAt = 0;
    this.firstDone = 0;
    this.lastEmit = 0;
    /** fertig kodierte Abschnitte [{file, time, frames}] in Reihenfolge (für die Vorschau) */
    this.segments = [];
    this.encodedFrames = 0;
    this.videoOffset = 0;
    this.offsetKnown = false;
    this.audioPromise = null;
    /** Zwischenstand: kodierte Abschnitte [{k, first, count}] (seg-k.mp4, lückenlos ab Bild 0) */
    this.segs = [];
    /** hochgerechnete, noch nicht kodierte Blöcke [{k, first, count}] (Ordner up-k) */
    this.ups = [];
    /** Bilder insgesamt – bekannt, sobald einmal bis zum Ende dekodiert wurde */
    this.frameTotal = 0;
    this.fetched = false;
    this.retries = 0;
    this.attemptSegs = 0;
    this.writing = 0;
    this.pausing = false;
    this.paused = false;
    this.kept = false;
    this.reason = '';
    this.resumedFrom = 0;
    this.encoder = owner.media.encoder;
    this.sig = file && !isUrl(file) ? fileSig(file) : '';
    this.created = Date.now();
    if (saved) {
      for (const k of ['url', 'viaYtdlp', 'title', 'opts', 'segs', 'ups', 'frameTotal', 'videoOffset', 'offsetKnown', 'fetched', 'retries', 'encoder', 'sig', 'created']) {
        if (saved[k] !== undefined && saved[k] !== null) this[k] = saved[k];
      }
      this.segs = Array.isArray(this.segs) ? this.segs : [];
      this.ups = Array.isArray(this.ups) ? this.ups : [];
      this.encodedFrames = this.encodedEnd();
      this.done = this.decoded = this.encodedFrames;
      if (this.plan) this.resumedFrom = Math.min(0.999, this.encodedFrames / Math.max(1, this.frameTotal || this.plan.frames));
      this.rebuildPreview();
    }
  }

  /** Bild hinter dem letzten fertig kodierten Abschnitt */
  encodedEnd() { const l = this.segs[this.segs.length - 1]; return l ? l.first + l.count : 0; }

  rebuildPreview() {
    const p = this.plan;
    if (!p) return;
    this.segments = this.segs.map((s) => ({ file: path.join(this.dir, segName(s.k)), time: p.startAt + this.videoOffset + s.first / p.fps, frames: s.count }));
  }

  /** alles, was zum Fortsetzen nötig ist (job.json) */
  data() {
    return {
      v: 1, id: this.id, state: this.state || 'run', reason: this.reason || '', error: this.error || null, file: this.file, url: this.url || null, viaYtdlp: !!this.viaYtdlp,
      title: this.title || null, opts: this.opts || {}, plan: this.plan, output: this.output, encoder: this.encoder || '', sig: this.sig, segs: this.segs, ups: this.ups,
      frameTotal: this.frameTotal, videoOffset: this.videoOffset, offsetKnown: this.offsetKnown, fetched: this.fetched, retries: this.retries,
      pids: [...this.procs].map((p) => p.pid).filter(Boolean), created: this.created, updated: Date.now()
    };
  }

  save(state) {
    if (state) this.state = state;
    if (this.dropped) return false;
    return writeJson(path.join(this.dir, 'job.json'), this.data());
  }

  /** Arbeitsordner löschen (fertig oder abgebrochen) */
  dropDir() {
    this.dropped = true;
    try { fs.rmSync(this.dir, { recursive: true, force: true }); } catch (_) { /* egal */ }
  }

  /** Lohnt sich ein Fortsetzen? (schon Abschnitte/Blöcke fertig oder das Internetvideo geladen) */
  resumable() { return this.segs.length > 0 || this.ups.length > 0 || (!!this.url && this.fetched); }

  /**
   * Zwischenstand prüfen und aufräumen: nur vollständige Abschnitte und lückenlos anschließende, vollständig
   * hochgerechnete Blöcke bleiben; halbe Dateien eines Absturzes (Blöcke, *.tmp) werden gelöscht.
   */
  tidy() {
    const ok = [];
    for (const s of this.segs) {
      let size = 0;
      try { size = fs.statSync(path.join(this.dir, segName(s.k))).size; } catch (_) { /* fehlt */ }
      const expect = ok.length ? ok[ok.length - 1].first + ok[ok.length - 1].count : 0;
      if (!size || s.first !== expect) break;
      ok.push(s);
    }
    if (ok.length !== this.segs.length) { this.segs = ok; this.ups = []; }
    let next = this.encodedEnd();
    const keep = [];
    for (const u of [...this.ups].sort((a, b) => a.first - b.first)) {
      if (u.first !== next || countPng(path.join(this.dir, `up-${u.k}`)) !== u.count) break;
      keep.push(u);
      next += u.count;
    }
    this.ups = keep;
    const segFiles = new Set(this.segs.map((s) => segName(s.k)));
    const upDirs = new Set(keep.map((u) => `up-${u.k}`));
    let names = [];
    try { names = fs.readdirSync(this.dir); } catch (_) { return; }
    for (const f of names) {
      if (f === 'job.json' || f === 'preview-audio.mp4' || /^quelle/.test(f) || segFiles.has(f) || upDirs.has(f)) continue;
      try { fs.rmSync(path.join(this.dir, f), { recursive: true, force: true }); } catch (_) { /* egal */ }
    }
  }

  /** Sekunden, bis die Vorschau ohne Pausen bis zum Ende läuft (0 = sofort), null = noch nicht gemessen. */
  headStart(fps) {
    const p = this.plan;
    if (!(fps > 0)) return null;
    const total = p.frames;
    const ready = this.encodedFrames;
    const ratio = fps / p.fps;
    // Bild n wird ab jetzt nach (n - fertig)/fps gebraucht erst nach n/Bildrate abgespielt -> engste Stelle am Ende
    const need = ratio >= 1.02 ? Math.min(total, p.chunk * 2) : total * (1 - ratio) * 1.1 + p.chunk;
    return Math.max(0, Math.round((need - ready) / fps));
  }

  /** Ton der Quelle als fragmentiertes AAC (für die Vorschau), einmal erzeugt. */
  previewAudio() {
    if (this.audioPromise) return this.audioPromise;
    this.audioPromise = (async () => {
      const streams = await this.streams();
      if (!streams.streams.some((x) => x.codec_type === 'audio')) return null;
      const out = path.join(this.tmp, 'preview-audio.mp4');
      await this.spawn(this.owner.media.loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-nostdin', '-y', '-i', this.file, '-map', '0:a:0', '-vn', '-sn', '-dn',
        '-c:a', 'aac', '-b:a', '192k', '-ac', '2', '-ar', '48000', '-f', 'mp4', '-movflags', 'frag_keyframe+empty_moov+default_base_moof', '-frag_duration', '1000000', out],
      { label: 'FFmpeg (Vorschau-Ton)', keep: true, cwd: this.dir }).done;
      const buf = fs.readFileSync(out);
      const index = fmp4Index(buf);
      return { buf, index, duration: index.frags.length ? index.frags[index.frags.length - 1].time + index.frags[index.frags.length - 1].dur : 0 };
    })();
    this.audioPromise.catch(() => { this.audioFailed = true; });
    return this.audioPromise;
  }

  view() {
    const keep = {
      paused: this.paused, reason: this.reason || null, resumable: this.finished && !!this.error && this.kept, retries: this.retries,
      resumedFrom: this.resumedFrom, kept: this.kept
    };
    if (!this.plan) {
      return {
        id: this.id, file: this.url || this.file, url: this.url || null, output: this.output, stage: this.stage, done: 0, total: 0, fraction: 0, fps: 0, eta: null,
        segments: 0, ready: 0, headStart: null, finished: this.finished, error: this.error, cancelled: this.cancelled, plan: null,
        download: this.download || null, title: this.title || null, ...keep
      };
    }
    const p = this.plan;
    const total = Math.max(this.frameTotal || p.frames, this.decoded, this.done);
    const elapsed = (Date.now() - (this.firstAt || this.started)) / 1000;
    const fps = this.firstAt && elapsed > 0.5 ? (this.done - this.firstDone) / elapsed : 0;
    return {
      id: this.id, file: this.url || this.file, output: this.output, stage: this.stage, done: this.done, total,
      fraction: this.finished && !this.error && !this.cancelled && !this.paused ? 1 : Math.min(0.999, this.done / total),
      fps: +fps.toFixed(2), eta: fps > 0 ? Math.round((total - this.done) / fps) : Math.round(p.estimateSeconds * Math.max(0, 1 - this.done / total)),
      segments: this.segments.length, ready: +(p.startAt + this.videoOffset + this.encodedFrames / p.fps).toFixed(3),
      headStart: this.finished ? null : this.headStart(fps),
      finished: this.finished, error: this.error, cancelled: this.cancelled, url: this.url || null, title: this.title || null, ...keep,
      plan: { preset: p.preset, scale: p.scale, src: `${p.srcW}×${p.srcH}`, out: `${p.outW}×${p.outH}`, deinterlace: p.deinterlace, allFields: p.allFields,
        fps: p.fps, baseFps: p.baseFps, maxFps: p.maxFps, frames: p.frames, chunk: p.chunk, startAt: p.startAt, endAt: p.endAt, duration: p.duration, videoOffset: this.videoOffset, tta: p.tta }
    };
  }

  emit(force = false) {
    const now = Date.now();
    if (!force && now - this.lastEmit < 400) return;
    this.lastEmit = now;
    this.owner.emit('progress', this.view());
  }

  spawn(file, args, opts = {}) {
    if (this.cancelled) throw new Error('Abgebrochen');
    if (this.pausing) throw new Error('Angehalten');
    if (this.error) throw new Error(this.error);
    const proc = spawn(file, args, { windowsHide: true, stdio: ['ignore', opts.stdout ? 'pipe' : 'ignore', 'pipe'], cwd: opts.cwd });
    this.procs.add(proc);
    lowPriority(proc);
    // Prozessnummern merken: nach einem Absturz werden noch laufende Helfer beim nächsten Start beendet
    if (!opts.keep) this.save();
    let err = '';
    proc.stderr.on('data', (d) => { err = (err + d).slice(-3000); });
    proc.done = new Promise((resolve, reject) => {
      proc.on('error', (e) => { this.procs.delete(proc); reject(e); });
      proc.on('close', (code) => {
        this.procs.delete(proc);
        if (this.cancelled) reject(new Error('Abgebrochen'));
        else if (this.pausing) reject(new Error('Angehalten'));
        else if (code === 0) resolve();
        else reject(new Error((opts.label || path.basename(file)) + ' fehlgeschlagen (' + code + '): ' + (err.trim().split('\n').slice(-3).join(' ') || 'keine Meldung')));
      });
    });
    return proc;
  }

  /** Link laden: Datei/Stream per FFmpeg (unverändert kopiert), Webseite per yt-dlp; danach planen. */
  async fetchSource() {
    const ff = this.owner.media.loc.ffmpeg;
    this.stage = 'Video wird geladen';
    this.download = { fraction: 0 };
    this.emit(true);
    if (this.viaYtdlp) {
      // yt-dlp setzt einen abgebrochenen Download (quelle.*.part) beim nächsten Mal fort
      const proc = this.spawn(this.owner.locate('ytdlp'), ytdlpArgs(this.url, path.join(this.tmp, 'quelle.%(ext)s'), path.dirname(ff), Math.min(1080, this.opts.targetHeight || 1080)),
        { stdout: true, label: 'yt-dlp', cwd: this.dir });
      let buf = '';
      let file = null;
      let part = 0;
      let lastDone = 0;
      proc.stdout.on('data', (d) => {
        buf += d;
        const lines = buf.split(/\r?\n/);
        buf = lines.pop();
        for (const l of lines) {
          let m;
          if ((m = /^FLUXTITLE (.*)$/.exec(l))) this.title = m[1].trim();
          else if ((m = /^FLUXFILE (.*)$/.exec(l))) file = m[1].trim();
          else if ((m = /^FLUXPROG (\d+) (\d+)/.exec(l))) {
            const done = +m[1];
            if (done < lastDone) part++; // Video, dann Ton
            lastDone = done;
            this.download = { fraction: Math.min(1, done / Math.max(1, +m[2])), part: part ? 'Ton' : 'Video' };
            this.emit();
          }
        }
      });
      await proc.done;
      if (!file) file = fs.readdirSync(this.tmp).map((f) => path.join(this.tmp, f)).find((f) => /^quelle\./.test(path.basename(f)) && !/\.part$/.test(f));
      if (!file || !fs.existsSync(file)) throw new Error('yt-dlp hat kein Video geliefert');
      this.file = file;
    } else {
      const info = await this.owner.media.probe(this.url, { deinterlace: false }).catch(() => null);
      if (!info || !info.video) throw new Error('Unter dieser Adresse ist kein Video erreichbar');
      this.title = info.title || titleFromUrl(this.url);
      const out = path.join(this.tmp, 'quelle.mkv');
      const src = this.owner.media.resolve ? await this.owner.media.resolve(this.url) : this.url; // nas://… -> HTTP-Brücke
      const proc = this.spawn(ff, fetchArgs(src, out), { stdout: true, label: 'FFmpeg (Laden)', cwd: this.dir });
      let buf = '';
      proc.stdout.on('data', (d) => {
        buf += d;
        const lines = buf.split(/\r?\n/);
        buf = lines.pop();
        for (const l of lines) {
          const m = /^out_time_(?:us|ms)=(\d+)/.exec(l);
          if (m && info.duration > 0) { this.download = { fraction: Math.min(1, +m[1] / 1e6 / info.duration) }; this.emit(); }
        }
      });
      await proc.done;
      this.file = out;
    }
    if (!this.title) this.title = titleFromUrl(this.url);
    this.download = { fraction: 1 };
    // jetzt wie eine Datei: prüfen, planen, Ziel festlegen
    const info = await this.owner.media.probe(this.file);
    this.plan = enhancePlan(info, this.opts, this.owner.speeds);
    this.output = outputPath(this.file, this.plan, this.owner.outDir, this.title);
    this.sig = fileSig(this.file);
    this.emit(true);
  }

  /**
   * Auftrag ausführen: Versuche, bis er fertig, angehalten oder abgebrochen ist. Nach einem Fehler geht es von
   * selbst weiter (höchstens MAX_RETRIES-mal und nur, wenn der Versuch mindestens einen Abschnitt geschafft hat –
   * z. B. nach einem Treiber-Reset der Grafikkarte). Der Zwischenstand bleibt bei Pause, Beenden und Fehlern.
   */
  async run() {
    fs.mkdirSync(this.dir, { recursive: true });
    let ok = false;
    for (;;) {
      try {
        await this.attempt();
        ok = true;
        break;
      } catch (e) {
        if (!this.error && !this.cancelled && !this.pausing) this.error = String(e.message || e);
        this.killAll();
        // erst weiter, wenn alle Helfer beendet und alle Bilder geschrieben sind – sonst schreibt ein gerade
        // beendeter Upscaler/Decoder noch in den Arbeitsordner
        await this.quiesce(() => this.writing === 0, 5000);
        this.rememberSpeed();
        if (this.cancelled || this.pausing) break;
        if (this.attemptSegs > 0 && this.retries < MAX_RETRIES) {
          this.retries++;
          this.lastError = this.error;
          this.error = null;
          this.stage = `Fehler – neuer Versuch ${this.retries} von ${MAX_RETRIES} …`;
          this.save('run');
          this.emit(true);
          await sleep(+process.env.FLUX_ENHANCE_RETRY_MS || 3000);
          if (this.cancelled || this.pausing) break;
          continue;
        }
        break;
      }
    }
    if (ok) {
      this.rememberSpeed();
      await this.quiesce(() => this.writing === 0, 5000);
      this.stage = 'Fertig';
      this.done = Math.max(this.done, this.decoded);
      this.dropDir();
    } else {
      if (this.output) { try { fs.rmSync(this.output + '.part', { force: true }); } catch (_) { /* egal */ } }
      if (this.pausing) {
        this.paused = true;
        this.error = null;
        this.stage = this.reason === 'quit' ? 'Unterbrochen' : 'Angehalten';
        this.tidy();
        this.kept = true;
        this.save('paused');
      } else if (this.cancelled) {
        this.stage = 'Abgebrochen';
        this.dropDir();
      } else {
        this.stage = 'Fehler';
        if (this.resumable()) { this.tidy(); this.kept = true; this.save('error'); } else this.dropDir();
      }
    }
    this.finished = true;
    this.owner.settled(this);
    this.emit(true);
  }

  /** ein Versuch: dekodieren -> hochrechnen -> kodieren, ab dem Zwischenstand; dann zusammenfügen */
  async attempt() {
    const ff = this.owner.media.loc.ffmpeg;
    const dir = this.dir;
    this.attemptSegs = 0;
    this.firstAt = 0;
    if (this.audioFailed) { this.audioPromise = null; this.audioFailed = false; }
    if (this.url && !this.fetched) {
      await this.fetchSource();
      this.fetched = true;
      this.save();
    }
    const p = this.plan;
    if (!this.offsetKnown) {
      // Versatz des Videos gegenüber dem Dateianfang (z. B. Ton beginnt früher) – nur ohne Startstelle
      const meta = await this.streams();
      const vs = meta.streams.find((x) => x.codec_type === 'video' && !(x.disposition && x.disposition.attached_pic));
      const starts = meta.streams.map((x) => Number(x.start_time)).filter((x) => Number.isFinite(x));
      if (!p.startAt && vs && Number.isFinite(Number(vs.start_time)) && starts.length) this.videoOffset = Math.max(0, Math.min(5, Number(vs.start_time) - Math.min(...starts)));
      this.offsetKnown = true;
    }
    // Zwischenstand übernehmen: fertige Abschnitte bleiben, fertig hochgerechnete Blöcke werden nur noch kodiert
    this.tidy();
    this.encodedFrames = this.encodedEnd();
    this.rebuildPreview();
    const toUpscale = new Queue();
    const toEncode = new Queue();
    const toolDir = path.dirname(this.exe);
    let k = Math.max(0, ...this.segs.map((s) => s.k), ...this.ups.map((u) => u.k));
    let from = this.encodedFrames;
    for (const u of this.ups) { toEncode.push({ k: u.k, upDir: path.join(dir, `up-${u.k}`), count: u.count, first: u.first }); from = u.first + u.count; }
    this.decoded = from;
    this.done = from;
    this.stage = 'Hochrechnen';
    this.save('run');
    this.emit(true);
    let piped = true;
    let chunk = null;
    let dec = null;

    // 1) Dekodieren (ab dem ersten noch fehlenden Bild) -> Blöcke aus PNG-Dateien (gebremst, wenn schon zwei warten)
    const maybePause = () => {
      if (!dec) return;
      const full = toUpscale.size >= 2 || this.writing > 8;
      if (full && piped) { piped = false; dec.stdout.pause(); } else if (!full && !piped) { piped = true; dec.stdout.resume(); }
    };
    const closeChunk = () => {
      if (!chunk || !chunk.count) return;
      const c = chunk;
      chunk = null;
      c.ready = new Promise((r) => { c.flush = r; });
      const check = () => { if (c.pending === 0) c.flush(); };
      c.check = check;
      check();
      toUpscale.push(c);
    };
    let decoding;
    if (this.frameTotal > 0 && from >= this.frameTotal) {
      toUpscale.close();
      decoding = Promise.resolve();
    } else {
      dec = this.spawn(ff, decodeArgs(this.file, p, from), { stdout: true, label: 'FFmpeg (Dekodieren)', cwd: dir });
      const splitter = new PngSplitter((img) => {
        if (!chunk) {
          k++;
          chunk = { k, inDir: path.join(dir, `in-${k}`), upDir: path.join(dir, `up-${k}`), count: 0, pending: 0, first: this.decoded };
          fs.mkdirSync(chunk.inDir, { recursive: true });
        }
        const c = chunk;
        c.count++;
        c.pending++;
        this.writing++;
        this.decoded++;
        fs.writeFile(path.join(c.inDir, String(c.count).padStart(8, '0') + '.png'), img, (e) => {
          this.writing--;
          c.pending--;
          if (e && !this.error) this.fail(e);
          if (c.check) c.check();
          maybePause();
        });
        if (c.count >= p.chunk) closeChunk();
        maybePause();
      });
      dec.stdout.on('data', (d) => { try { splitter.push(d); } catch (e) { this.fail(e); } });
      decoding = dec.done.then(() => { closeChunk(); this.frameTotal = this.decoded; toUpscale.close(); });
      decoding.catch((e) => { this.fail(e); toUpscale.close(); });
    }

    // 2) Hochrechnen (Grafikkarte), Block für Block
    const upscaling = (async () => {
      for (;;) {
        const c = await toUpscale.next();
        maybePause();
        if (!c) break;
        await c.ready;
        if (this.cancelled || this.error || this.pausing) break;
        fs.rmSync(c.upDir, { recursive: true, force: true });
        fs.mkdirSync(c.upDir);
        const before = this.done;
        const poll = setInterval(() => {
          const n = countPng(c.upDir);
          if (n > 0 && !this.firstAt) { this.firstAt = Date.now(); this.firstDone = before; }
          this.done = before + Math.min(n, c.count);
          this.emit();
        }, 500);
        try {
          await this.spawn(this.exe, toolArgs(p, toolDir, c.inDir, c.upDir), { cwd: toolDir, label: TOOLS[p.tool].name }).done;
        } finally { clearInterval(poll); }
        const n = countPng(c.upDir);
        if (n !== c.count) throw new Error(`${TOOLS[p.tool].name}: nur ${n} von ${c.count} Bildern hochgerechnet`);
        if (!this.firstAt) { this.firstAt = Date.now(); this.firstDone = before; }
        this.done = before + n;
        this.ups.push({ k: c.k, first: c.first, count: c.count });
        this.save();
        fs.rmSync(c.inDir, { recursive: true, force: true });
        this.emit();
        toEncode.push(c);
      }
      toEncode.close();
    })();
    upscaling.catch((e) => { this.fail(e); toEncode.close(); });

    // 3) Kodieren (CPU oder Hardware-Encoder), parallel zum nächsten Block; erst als *.tmp, dann umbenennen
    const encoding = (async () => {
      for (;;) {
        const c = await toEncode.next();
        if (!c) break;
        if (this.cancelled || this.error || this.pausing) break;
        const seg = path.join(dir, segName(c.k));
        const part = seg.replace(/\.mp4$/, '.tmp');
        await this.spawn(ff, segmentArgs(p, c.upDir, part, this.encoder), { label: 'FFmpeg (Kodieren)', cwd: dir }).done;
        fs.renameSync(part, seg);
        this.segs.push({ k: c.k, first: c.first, count: c.count });
        this.ups = this.ups.filter((u) => u.k !== c.k);
        this.save();
        fs.rmSync(c.upDir, { recursive: true, force: true });
        this.attemptSegs++;
        this.segments.push({ file: seg, time: p.startAt + this.videoOffset + c.first / p.fps, frames: c.count });
        this.encodedFrames = c.first + c.count;
        this.emit();
      }
    })();
    encoding.catch((e) => this.fail(e));

    const results = await Promise.allSettled([decoding, upscaling, encoding]);
    if (this.cancelled) throw new Error('Abgebrochen');
    if (this.pausing) throw new Error('Angehalten');
    if (this.error) throw new Error(this.error);
    const bad = results.find((r) => r.status === 'rejected');
    if (bad) throw bad.reason;
    if (!this.segs.length) throw new Error('Keine Bilder dekodiert');

    // 4) Zusammenfügen mit Originalton, Untertiteln und Kapiteln – erst in eine *.part-Datei, dann umbenennen
    this.stage = 'Zusammenfügen';
    this.emit(true);
    const list = path.join(dir, 'segments.txt');
    fs.writeFileSync(list, this.segs.map((s) => `file '${segName(s.k)}'`).join('\n') + '\n');
    if (!this.output || fs.existsSync(this.output)) this.output = outputPath(this.file, p, this.owner.outDir, this.title);
    const part = this.output + '.part';
    const streams = (await this.streams()).streams;
    try {
      await this.spawn(ff, muxArgs(list, this.file, part, streams, true, p.startAt, this.videoOffset, p.endAt), { label: 'FFmpeg (Zusammenfügen)', cwd: dir }).done;
    } catch (e) {
      if (this.cancelled || this.pausing) throw e;
      // Ton lässt sich nicht unverändert übernehmen -> AAC, Untertitel weglassen
      await this.spawn(ff, muxArgs(list, this.file, part, [], false, p.startAt, this.videoOffset, p.endAt), { label: 'FFmpeg (Zusammenfügen)', cwd: dir }).done;
    }
    fs.renameSync(part, this.output);
  }

  /** wartet (höchstens [ms]), bis kein Hilfsprogramm mehr läuft und [idle] true ist */
  async quiesce(idle, ms) {
    const until = Date.now() + ms;
    while (Date.now() < until && (this.procs.size > 0 || !idle())) {
      this.killAll();
      await new Promise((r) => setTimeout(r, 25));
    }
  }

  killAll() {
    for (const pr of this.procs) { try { pr.kill('SIGKILL'); } catch (_) { /* egal */ } }
  }

  /** gemessene Geschwindigkeit fürs nächste Mal merken (auch bei Abbruch, wenn lange genug gemessen) */
  rememberSpeed() {
    const p = this.plan;
    if (!p || !this.firstAt) return;
    const secs = (Date.now() - this.firstAt) / 1000;
    const frames = this.done - this.firstDone;
    this.firstAt = 0;
    if (secs < 5 || frames < 5) return;
    this.owner.recordSpeed(p.preset, (frames / secs) * p.srcW * p.srcH * (p.tta ? TTA_FACTOR : 1));
  }

  fail(e) {
    if (this.error || this.cancelled || this.pausing) return;
    this.error = String(e && e.message ? e.message : e);
    this.killAll();
  }

  cancel() {
    this.cancelled = true;
    this.killAll();
  }

  /** Anhalten (Pause oder Beenden): Helfer beenden, der Zwischenstand bleibt zum Fortsetzen */
  pause(reason = 'paused') {
    if (this.finished || this.cancelled) return;
    this.pausing = true;
    this.reason = reason;
    this.killAll();
  }

  /** Alle Streams der Quelle (Untertitel, Ton, Startzeiten), einmal abgefragt. */
  streams() {
    if (!this.streamInfo) {
      this.streamInfo = new Promise((resolve) => {
        execFile(this.owner.media.loc.ffprobe, ['-v', 'error', '-print_format', 'json', '-show_streams', '-show_format', this.file], { windowsHide: true, maxBuffer: 8 << 20 }, (err, out) => {
          try { const j = err ? {} : JSON.parse(out); resolve({ streams: j.streams || [], format: j.format || {} }); } catch (_) { resolve({ streams: [], format: {} }); }
        });
      });
    }
    return this.streamInfo;
  }
}

module.exports = { Enhancer, enhancePlan, toolArgs, decodeArgs, segmentArgs, muxArgs, fetchArgs, ytdlpArgs, looksDirect, safeName, titleFromUrl, isUrl, PngSplitter, mp4Boxes, fmp4Index, PRESETS, TOOLS };
