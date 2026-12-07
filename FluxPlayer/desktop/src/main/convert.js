'use strict';
// Videos umwandeln & verkleinern (Stapel): Warteschlange, ein Auftrag nach dem anderen, mit FFmpeg.
// Vorgaben: kleiner (H.265), MP4 für alle Geräte (H.264), Handy & Messenger (720p), Zielgröße (zwei Durchgänge), nur Ton.
// Grafikkarten-Encoder (NVIDIA/Intel/AMD) werden genutzt, wenn vorhanden – sonst die CPU (x264/x265).
//
// Zwischenspeichern: Das Bild wird in Abschnitten zu je 30 s kodiert (ein FFmpeg-Lauf schreibt sie nacheinander als
// MPEG-TS, mit erzwungenem Schlüsselbild an jeder Grenze). Fertige Abschnitte und die Warteschlange liegen im
// Benutzerordner – nach einem Absturz, Beenden oder „Pausieren“ geht es am Ende des letzten fertigen Abschnitts weiter
// (bildgenau: gemeinsame Zeitachse, trim auf die Grenze; Sprung in die Quelle nur, wenn eine Probe das passende Bild
// liefert). Am Ende werden die Abschnitte mit Ton, Kapiteln und Metadaten der Quelle zu einer MP4 zusammengefügt.
const { spawn, execFile } = require('child_process');
const { EventEmitter } = require('events');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { readJson, writeJson, killOrphans } = require('./jobstore');

const PRESETS = {
  small: { label: 'Kleiner (H.265)', desc: 'Gleiche Auflösung, meist nur ein Drittel bis halb so groß – fürs Archiv und neuere Geräte', codec: 'hevc', height: 0, suffix: 'klein' },
  compat: { label: 'MP4 für alle Geräte', desc: 'H.264 + AAC – läuft auf Fernseher, Handy, im Browser und in jeder App', codec: 'h264', height: 0, suffix: 'MP4' },
  phone: { label: 'Handy & Messenger', desc: 'H.264 in 720p – klein genug zum Verschicken', codec: 'h264', height: 720, suffix: '720p' },
  size: { label: 'Zielgröße', desc: 'Passt unter eine Grenze, z. B. 25 MB für E-Mail oder Discord', codec: 'h264', height: 0, targetMB: 25 },
  audio: { label: 'Nur Ton', desc: 'Tonspur als M4A (AAC), z. B. für Musik, Hörbücher oder Mitschnitte', audioOnly: true, suffix: 'Ton' }
};
/** Qualitätsstufen: Abstand zur Grundeinstellung des Encoders (kleiner = besser/größer) */
const QUALITY = { best: -3, high: 0, small: 4 };
/** Grundwert (CRF) je Codec für „Hoch“ */
const BASE_CRF = { h264: 21, hevc: 25 };
const HW = { h264: ['h264_nvenc', 'h264_qsv', 'h264_amf'], hevc: ['hevc_nvenc', 'hevc_qsv', 'hevc_amf'] };
const SW = { h264: 'libx264', hevc: 'libx265' };

/** Länge eines Abschnitts in Sekunden (so viel geht bei einem Absturz höchstens verloren) */
const SEG = Math.max(1, Number(process.env.FLUX_CONVERT_SEG) || 30);
/** Gemeinsame Zeitachse der Abschnitte: Quelle − Startzeit + OFF (nie negative Zeitstempel, auch mit B-Bildern) */
const OFF = 10;
/** Beim Fortsetzen so weit vor der Stelle in die Quelle springen (Dekoder braucht ein Schlüsselbild davor) */
const SEEK_MARGIN = Math.max(1, Number(process.env.FLUX_CONVERT_SEEK_MARGIN) || 60);

const num = (x, d) => (Number.isFinite(Number(x)) ? Number(x) : d);

/** Höhe der kurzen Seite, die tatsächlich herauskommt (nie hochskalieren) */
function targetShortSide(info, height) {
  const v = info && info.video;
  if (!v || !height) return 0;
  const short = Math.min(v.width || 0, v.height || 0);
  return short > height ? height : 0;
}

/**
 * Videobitrate für eine Zielgröße. Liefert {videoK, audioK, height, warn} oder {error}.
 * Bei zu wenig Bitrate pro Bildpunkt wird die Auflösung gesenkt (720p, dann 480p).
 */
function sizePlan(info, targetMB, wantHeight = 0) {
  const dur = num(info && info.duration, 0);
  if (dur <= 0) return { error: 'Die Länge des Videos ist unbekannt – Zielgröße geht nur mit bekannter Länge.' };
  const totalK = (num(targetMB, 25) * 1024 * 1024 * 8) / 1000 / dur * 0.965; // Reserve für Container
  const hasAudio = !!(info.audio);
  const audioK = !hasAudio ? 0 : totalK > 2000 ? 160 : totalK > 900 ? 128 : totalK > 400 ? 96 : 64;
  const videoK = Math.floor(totalK - audioK);
  const minMB = Math.ceil(((200 + audioK) * 1000 / 8 * dur) / 1024 / 1024 / 0.965);
  if (!info.video) {
    if (totalK < 48) return { error: `Zielgröße zu klein für diese Länge (mindestens ${Math.ceil(48 * 1000 / 8 * dur / 1024 / 1024 / 0.965)} MB).` };
    return { videoK: 0, audioK: Math.min(192, Math.floor(totalK)), height: 0 };
  }
  if (videoK < 200) return { error: `Zielgröße zu klein für diese Länge – mindestens etwa ${minMB} MB.` };
  const v = info.video;
  const fps = num(v.fps, 25) || 25;
  let short = Math.min(v.width || 1920, v.height || 1080);
  if (wantHeight && short > wantHeight) short = wantHeight;
  const aspect = Math.max(v.width || 16, v.height || 9) / Math.max(1, Math.min(v.width || 16, v.height || 9));
  const bpp = (s) => (videoK * 1000) / (s * s * aspect * fps);
  let height = short < Math.min(v.width || 0, v.height || 0) ? short : 0;
  for (const step of [1080, 720, 480]) {
    if (bpp(short) >= 0.045 || short <= step) continue;
    short = step;
    height = step;
  }
  const warn = bpp(short) < 0.02 ? 'Sehr kleine Zielgröße für diese Länge – das Bild wird deutlich schlechter.' : '';
  return { videoK, audioK, height, warn };
}

function scaleFilter(short) {
  // kurze Seite auf `short`, Seitenverhältnis bleibt, gerade Maße; Hochkant-Videos ebenso
  return `scale=w='if(gte(iw,ih),-2,${short})':h='if(gte(iw,ih),${short},-2)':flags=lanczos`;
}

function isInterlaced(v) { return !!v && /^(tt|bb|tb|bt)$/.test(String(v.fieldOrder || '')); }
function is10bit(v) { return !!v && /10|12/.test(String(v.pixFmt || '')); }

/** Qualitäts-Argumente je Encoder (konstante Qualität) */
function qualityArgs(encoder, crf) {
  if (/nvenc/.test(encoder)) return ['-preset', 'p5', '-rc', 'vbr', '-cq', String(crf), '-b:v', '0'];
  if (/qsv/.test(encoder)) return ['-preset', 'medium', '-global_quality', String(crf)];
  if (/amf/.test(encoder)) return ['-rc', 'cqp', '-qp_i', String(crf), '-qp_p', String(crf + 2), '-qp_b', String(crf + 4)];
  return ['-preset', 'medium', '-crf', String(crf)];
}

/** Ton-Argumente; input = Nummer der Eingabe mit dem Originalton */
function audioArgs(info, kbps, mapAll, input = 0) {
  const tracks = (info && info.tracks && info.tracks.audio) || [];
  if (!info || !info.audio) return [];
  const all = mapAll && tracks.length > 1;
  const map = all ? ['-map', `${input}:a?`] : ['-map', `${input}:a:0?`];
  const allAac = (all ? tracks : tracks.slice(0, 1)).every((t) => t.codec === 'aac') && (tracks.length || info.audio.codec === 'aac');
  if (allAac && !kbps) return [...map, '-c:a', 'copy'];
  const ch = num(info.audio.channels, 2);
  const k = kbps || (ch > 2 ? 384 : 160);
  return [...map, '-c:a', 'aac', '-b:a', k + 'k', ...(kbps && ch > 2 ? ['-ac', '2'] : [])];
}

/**
 * Bausteine für das Bild: Filter (Deinterlacing zuerst, dann Skalierung/Format), Encoder, Rate, Ton.
 * Liefert {error} oder {codec, deint, rest, common, rate, twoPass, tag, audioK, audioAll, warn, x265}.
 */
function videoParts(info, opts, encoder) {
  const p = PRESETS[opts.preset] || PRESETS.compat;
  if (!info || !info.video) return { error: 'Die Datei enthält kein Video.' };
  const codec = opts.codec === 'hevc' || opts.codec === 'h264' ? opts.codec : p.codec;
  const v = info.video;
  const deint = isInterlaced(v) ? ['bwdif=mode=send_frame:deint=interlaced'] : [];
  const rest = [];
  let warn = '';
  let short = targetShortSide(info, num(opts.height, 0) || p.height || 0);
  let sp = null;
  if (opts.preset === 'size') {
    sp = sizePlan(info, num(opts.targetMB, p.targetMB), num(opts.height, 0));
    if (sp.error) return { error: sp.error };
    short = sp.height || short;
    warn = sp.warn || '';
  }
  if (short) rest.push(scaleFilter(short));
  const tenBit = codec === 'hevc' && is10bit(v);
  const pix = codec === 'h264' ? 'yuv420p' : tenBit ? (/libx265/.test(encoder) ? 'yuv420p10le' : 'p010le') : (/libx265/.test(encoder) ? 'yuv420p' : 'nv12');
  if (/qsv|amf/.test(encoder)) rest.push(`format=${pix}`);
  const common = ['-c:v', encoder, ...(/qsv|amf/.test(encoder) ? [] : ['-pix_fmt', pix])];
  const tag = codec === 'hevc' ? ['-tag:v', 'hvc1'] : [];
  if (sp) {
    const vk = sp.videoK;
    if (/^lib/.test(encoder)) return { codec, deint, rest, common, tag, warn, twoPass: true, rate: ['-preset', 'medium', '-b:v', vk + 'k'], audioK: sp.audioK, audioAll: false, x265: /libx265/.test(encoder) };
    const rate = [...(/nvenc/.test(encoder) ? ['-preset', 'p5', '-rc', 'vbr'] : []), '-b:v', vk + 'k', '-maxrate', Math.round(vk * 1.5) + 'k', '-bufsize', vk * 2 + 'k'];
    return { codec, deint, rest, common, tag, warn, twoPass: false, rate, audioK: sp.audioK, audioAll: false };
  }
  const crf = (BASE_CRF[codec] || 21) + (QUALITY[opts.quality] || 0);
  return { codec, deint, rest, common, tag, warn, twoPass: false, rate: qualityArgs(encoder, crf), audioK: 0, audioAll: true, x265: /libx265/.test(encoder) };
}

/** Durchgangs-Argumente für zwei Durchgänge (x264: Protokolldatei, x265: Statistik in den x265-Parametern) */
function passArgs(parts, n, passlog) {
  return parts.x265 ? ['-x265-params', `pass=${n}:stats=${passlog}.log`] : ['-pass', String(n), '-passlogfile', passlog];
}

/**
 * FFmpeg-Aufrufe für einen Auftrag in einem Stück (ein oder zwei Durchgänge) – für „Nur Ton“ und als Referenz.
 * opts: {preset, quality ('best'|'high'|'small'), height, targetMB}; encoder: z. B. 'libx264' oder 'hevc_nvenc'.
 * Liefert {passes: [args…], out, warn} oder {error}.
 */
function convertArgs(file, info, opts, out, encoder, passlog) {
  const p = PRESETS[opts.preset] || PRESETS.compat;
  const head = ['-hide_banner', '-loglevel', 'error', '-nostdin', '-y', '-progress', 'pipe:1', '-nostats'];
  const input = ['-i', String(file)];
  if (p.audioOnly) {
    if (!info || !info.audio) return { error: 'Die Datei hat keinen Ton.' };
    return { passes: [head.concat(input, ['-vn', '-sn', '-dn', '-map_metadata', '0', ...audioArgs(info, info.audio.codec === 'aac' ? 0 : 192, false), '-f', 'mp4', '-movflags', '+faststart', out])] };
  }
  const parts = videoParts(info, opts, encoder);
  if (parts.error) return { error: parts.error };
  const filters = [...parts.deint, ...parts.rest];
  const vf = filters.length ? ['-vf', filters.join(',')] : [];
  const common = ['-map', '0:v:0', ...vf, ...parts.common, ...parts.tag];
  const tail = ['-map_metadata', '0', '-map_chapters', '0', '-movflags', '+faststart', '-f', 'mp4', out];
  const aud = audioArgs(info, parts.audioK, parts.audioAll);
  if (parts.twoPass) {
    const nul = ['-an', '-sn', '-f', 'null', '-'];
    return {
      warn: parts.warn,
      passes: [head.concat(input, common, parts.rate, passArgs(parts, 1, passlog), nul), head.concat(input, common, parts.rate, passArgs(parts, 2, passlog), aud, tail)]
    };
  }
  return { warn: parts.warn, passes: [head.concat(input, common, parts.rate, aud, tail)] };
}

/** Encoder, die bei erzwungenen Schlüsselbildern IDR-Bilder liefern sollen (geschlossene Abschnitte) */
function idrArgs(encoder) { return /^(libx264|libx265)$|nvenc/.test(encoder) ? ['-forced-idr', '1'] : []; }

/**
 * Ein Lauf ab `from` (Zeitachse: Quelle − t0 + OFF): Bild in TS-Abschnitte (bzw. Durchgang 1 ohne Ausgabe).
 * r: {t0, from, seek, pass (0 = einer, 1/2), passlog, run, startNo}; Pfade relativ zum Arbeitsordner.
 */
function runArgs(file, parts, encoder, r) {
  const resume = r.from > OFF + 0.0005;
  const seg = r.seg || SEG;
  const margin = r.margin || SEEK_MARGIN;
  const seek = resume && r.seek && r.from - OFF > margin ? ['-ss', (r.from - OFF - margin).toFixed(6), '-noaccurate_seek'] : [];
  const vf = [...parts.deint, ...(resume ? [`trim=start=${(r.t0 + r.from - OFF - 0.0005).toFixed(6)}`] : []), `setpts=PTS-(${(r.t0 - OFF).toFixed(6)})/TB`, ...parts.rest];
  const out = r.pass === 1 ? ['-f', 'null', '-']
    : ['-f', 'segment', '-segment_format', 'mpegts', '-segment_time', String(seg), '-segment_start_number', String(r.startNo || 0),
      '-segment_list', `run${r.run}.csv`, '-segment_list_type', 'csv', `r${r.run}-%05d.ts`];
  return ['-hide_banner', '-loglevel', 'error', '-nostdin', '-y', '-progress', 'pipe:1', '-nostats', '-copyts', ...seek, '-i', String(file),
    '-map', '0:v:0', '-an', '-sn', '-dn', '-vf', vf.join(','), '-fps_mode', 'vfr', '-enc_time_base', 'demux', ...parts.common, ...parts.rate,
    ...(r.pass ? passArgs(parts, r.pass, r.passlog) : []), ...idrArgs(encoder), '-force_key_frames', `expr:gte(t,n_forced*${seg})`, ...out];
}

/** Probe: liefert der Sprung in die Quelle das Bild an der Stelle `from`? (Ausgabe: framemd5 mit Zeitstempel) */
function seekProbeArgs(file, parts, t0, from, margin = SEEK_MARGIN) {
  const vf = [...parts.deint, `trim=start=${(t0 + from - OFF - 0.0005).toFixed(6)}`, `setpts=PTS-(${(t0 - OFF).toFixed(6)})/TB`];
  return ['-hide_banner', '-loglevel', 'error', '-nostdin', '-copyts', '-ss', Math.max(0, from - OFF - margin).toFixed(6), '-noaccurate_seek', '-i', String(file),
    '-map', '0:v:0', '-an', '-sn', '-dn', '-vf', vf.join(','), '-fps_mode', 'passthrough', '-enc_time_base', 'demux', '-frames:v', '1', '-f', 'framemd5', '-'];
}

/** Zeit (Sekunden) des ersten Bildes aus einer framemd5-Ausgabe, oder null */
function parseFrameMd5(text) {
  const tb = /#tb 0: (\d+)\/(\d+)/.exec(String(text));
  const line = String(text).split('\n').find((l) => /^0,\s*-?\d+,\s*-?\d+,/.test(l));
  if (!tb || !line) return null;
  const pts = Number(line.split(',')[2]);
  return Number.isFinite(pts) ? (pts * Number(tb[1])) / Number(tb[2]) : null;
}

/** Abschnitte + Originalton/Kapitel/Metadaten -> MP4 (Bild unverändert kopiert) */
function assembleArgs(file, info, parts, input, vOff, out) {
  return ['-hide_banner', '-loglevel', 'error', '-nostdin', '-y', '-progress', 'pipe:1', '-nostats',
    ...(vOff > 0.0005 ? ['-itsoffset', vOff.toFixed(6)] : []), '-f', 'mpegts', '-i', input, '-i', String(file),
    '-map', '0:v:0', ...audioArgs(info, parts.audioK, parts.audioAll, 1), '-c:v', 'copy', ...parts.tag,
    '-map_metadata', '1', '-map_chapters', '1', '-movflags', '+faststart', '-f', 'mp4', out];
}

/** Segmentliste (CSV: Datei,Start,Ende) lesen */
function readCsv(file) {
  try {
    return fs.readFileSync(file, 'utf8').split(/\r?\n/).filter(Boolean).map((l) => {
      const p = l.split(',');
      return { f: p[0], e: Number(p[2]) };
    }).filter((s) => s.f && Number.isFinite(s.e));
  } catch (_) { return []; }
}

const isRemote = (f) => /^(nas|gdrive):\/\//i.test(String(f || ''));

/** Name der Ausgabedatei neben dem Original (oder im gewählten Ordner), ohne etwas zu überschreiben */
function outName(file, opts, exists = fs.existsSync) {
  const p = PRESETS[opts.preset] || PRESETS.compat;
  const dir = opts.outDir || path.dirname(String(file));
  let base = path.basename(String(file), path.extname(String(file)));
  if (isRemote(file)) { try { base = decodeURIComponent(base); } catch (_) { /* wie es ist */ } } // NAS: „%23“ -> „#“
  base = base.replace(/[\\/:*?"<>|]+/g, '_');
  const ext = p.audioOnly ? '.m4a' : '.mp4';
  const suffix = opts.preset === 'size' ? `${num(opts.targetMB, 25)} MB` : (opts.preset === 'phone' && opts.height && opts.height !== 720 ? `${opts.height}p` : p.suffix);
  const src = path.resolve(String(file));
  let cand = path.join(dir, `${base} (${suffix})${ext}`);
  for (let i = 2; (exists(cand) || path.resolve(cand) === src) && i < 1000; i++) cand = path.join(dir, `${base} (${suffix} ${i})${ext}`);
  return cand;
}

/** Fortschritt und Tempo aus „-progress pipe:1“ */
function parseProgress(chunk) {
  const r = {};
  for (const raw of String(chunk).split('\n')) {
    const line = raw.trim();
    let m = /^out_time_(?:us|ms)=(\d+)/.exec(line);
    if (m) r.t = Number(m[1]) / 1e6;
    m = /^speed=\s*([\d.]+)x/.exec(line);
    if (m) r.speed = Number(m[1]);
    if (line === 'progress=end') r.end = true;
  }
  return r;
}

let seq = 0;
const SAVED = ['id', 'file', 'opts', 'state', 'out', 'sizeIn', 'sizeOut', 'error', 'warn', 'encoder', 'progress', 'passes', 'resumable', 'interrupted'];

/**
 * Warteschlange. tool: {ffmpeg, ffprobe?, probe(file) → Info, encoder(codec, hw) → Promise<Encodername>}
 * dataDir: Ordner für den Zwischenstand (Warteschlange + Abschnitte); ohne: Temp-Ordner, nichts bleibt über einen
 * Neustart erhalten. Ereignis 'update' mit der Liste (gedrosselt).
 */
class Converter extends EventEmitter {
  constructor(tool, dataDir) {
    super();
    this.tool = tool;
    this.dir = dataDir ? path.join(dataDir, 'convert') : null;
    this.jobs = [];
    this.running = null;
    this.paused = false;
    this.timer = null;
    this.saveTimer = null;
    this.seg = Math.max(1, Number(process.env.FLUX_CONVERT_SEG) || SEG);
    this.margin = Math.max(1, Number(process.env.FLUX_CONVERT_SEEK_MARGIN) || SEEK_MARGIN);
    if (this.dir) this.restore();
  }

  get ffprobe() { return this.tool.ffprobe || this.tool.ffmpeg.replace(/ffmpeg(\.exe)?$/i, 'ffprobe$1'); }

  jobDir(j) { return this.dir ? path.join(this.dir, 'jobs', j.id) : path.join(os.tmpdir(), `flux-conv-${process.pid}-${j.id}`); }

  /** Warteschlange nach einem Absturz/Beenden wiederherstellen: Laufender wird „unterbrochen“, alles bleibt angehalten */
  restore() {
    const saved = readJson(path.join(this.dir, 'queue.json'));
    if (!saved || !Array.isArray(saved.jobs)) return;
    for (const s of saved.jobs) {
      if (!s || !s.id || !s.file) continue;
      const j = { progress: 0, speed: 0, eta: 0, error: '', warn: '', sizeIn: 0, sizeOut: 0, out: '', encoder: '', pass: 0, passes: 1, ...s, opts: { ...(s.opts || {}) } };
      if (j.state === 'run') { j.state = 'paused'; j.interrupted = true; }
      if (j.state === 'paused' || j.state === 'wait') this.paused = true;
      if (j.interrupted) j.progress = Math.max(Number(j.progress) || 0, this.doneFraction(j));
      this.jobs.push(j);
    }
    // Ordner von Aufträgen, die es nicht mehr gibt, aufräumen
    try {
      const keep = new Set(this.jobs.filter((j) => ['wait', 'paused', 'error'].includes(j.state)).map((j) => j.id));
      for (const d of fs.readdirSync(path.join(this.dir, 'jobs'))) if (!keep.has(d)) fs.rmSync(path.join(this.dir, 'jobs', d), { recursive: true, force: true });
    } catch (_) { /* noch keiner */ }
  }

  save(now) {
    if (!this.dir) return;
    const write = () => { this.saveTimer = null; writeJson(path.join(this.dir, 'queue.json'), { v: 1, jobs: this.jobs.map((j) => Object.fromEntries(SAVED.map((k) => [k, j[k]]))) }); };
    if (now) { clearTimeout(this.saveTimer); write(); return; }
    if (!this.saveTimer) this.saveTimer = setTimeout(write, 400);
  }

  list() {
    return this.jobs.map((j) => ({
      id: j.id, file: j.file, name: path.basename(j.file), out: j.out, preset: j.opts.preset, label: (PRESETS[j.opts.preset] || {}).label || '',
      state: j.state, progress: j.progress, speed: j.speed, eta: j.eta, error: j.error, warn: j.warn, sizeIn: j.sizeIn, sizeOut: j.sizeOut,
      encoder: j.encoder, pass: j.pass, passes: j.passes, stage: j.stage || '', resumable: !!j.resumable, interrupted: !!j.interrupted,
      held: this.paused && j.state === 'wait'
    }));
  }

  changed(now) {
    this.save(now);
    if (now) { clearTimeout(this.timer); this.timer = null; this.emit('update', this.list()); return; }
    if (this.timer) return;
    this.timer = setTimeout(() => { this.timer = null; this.emit('update', this.list()); }, 250);
  }

  add(files, opts = {}) {
    const ids = [];
    for (const f of (Array.isArray(files) ? files : [files]).map(String).filter(Boolean)) {
      const id = 'c' + Date.now().toString(36) + (++seq);
      let sizeIn = 0;
      try { sizeIn = fs.statSync(f).size; } catch (_) { /* fehlt */ }
      const o = { ...opts };
      // Quelle auf dem NAS: Ergebnis landet lokal (Videos\FluxPlayer), solange kein Ordner gewählt ist
      if (isRemote(f) && !o.outDir && this.tool.remoteOutDir) o.outDir = this.tool.remoteOutDir;
      this.jobs.push({ id, file: f, opts: o, state: 'wait', progress: 0, speed: 0, eta: 0, error: '', warn: '', sizeIn, sizeOut: 0, out: '', encoder: '', pass: 0, passes: 1 });
      ids.push(id);
    }
    this.changed(true);
    this.pump();
    return ids;
  }

  dropFiles(j) {
    fs.rm(this.jobDir(j), { recursive: true, force: true }, () => {});
    if (j.out) fs.rm(j.out + '.part', { force: true }, () => {});
    j.resumable = false;
  }

  cancel(id) {
    const j = this.jobs.find((x) => x.id === id);
    if (!j) return false;
    if (j.state === 'wait' || j.state === 'paused' || (j.state === 'error' && j.resumable)) { j.state = 'cancelled'; j.error = ''; this.dropFiles(j); this.changed(true); return true; }
    if (j.state === 'run') { j.cancelled = true; if (j.proc) try { j.proc.kill('SIGKILL'); } catch (_) { /* weg */ } return true; }
    return false;
  }

  cancelAll() { for (const j of this.jobs) this.cancel(j.id); }

  /** Anhalten: laufender Auftrag behält seine fertigen Abschnitte, die Warteschlange startet nichts Neues */
  pause() {
    this.paused = true;
    const j = this.running;
    if (j) { j.pausing = true; if (j.proc) try { j.proc.kill('SIGKILL'); } catch (_) { /* weg */ } }
    this.changed(true);
    return true;
  }

  /** Weitermachen: angehaltene/unterbrochene Aufträge (oder einen bestimmten, auch nach Fehler) wieder einreihen */
  resume(id) {
    for (const j of this.jobs) {
      if (id ? j.id !== id : !(j.state === 'paused')) continue;
      if (j.state === 'paused' || (j.state === 'error' && j.resumable)) { j.state = 'wait'; j.error = ''; j.interrupted = false; }
    }
    this.paused = false;
    this.changed(true);
    this.pump();
    return true;
  }

  /** Beim Beenden: laufenden Auftrag anhalten (Zwischenstand bleibt) und sofort speichern */
  shutdown() {
    this.paused = true;
    const j = this.running;
    if (j) {
      j.pausing = true;
      j.state = 'paused';
      j.interrupted = true;
      if (j.proc) try { j.proc.kill('SIGKILL'); } catch (_) { /* weg */ }
      j.progress = Math.max(j.progress || 0, this.doneFraction(j));
    }
    this.save(true);
  }

  /** erledigte/abgebrochene/fehlerhafte Einträge entfernen (oder einen bestimmten) */
  remove(id) {
    const keep = (j) => (id ? j.id !== id || j.state === 'run' : j.state === 'wait' || j.state === 'run' || j.state === 'paused');
    for (const j of this.jobs) if (!keep(j)) this.dropFiles(j);
    this.jobs = this.jobs.filter(keep);
    this.changed(true);
  }

  get busy() { return !!this.running; }

  async pump() {
    if (this.running || this.paused) return;
    const j = this.jobs.find((x) => x.state === 'wait');
    if (!j) return;
    this.running = j;
    j.state = 'run';
    j.cancelled = false;
    j.pausing = false;
    j.stage = '';
    this.changed(true);
    try {
      await this.runJob(j);
      j.state = 'done';
      j.progress = 1;
      j.resumable = false;
    } catch (e) {
      if (j.pausing && !j.cancelled) {
        j.state = 'paused';
        j.progress = Math.max(j.progress || 0, this.doneFraction(j)); // schneller als die Fortschrittsmeldung von FFmpeg
      } else {
        j.state = j.cancelled ? 'cancelled' : 'error';
        j.error = j.cancelled ? '' : String((e && e.message) || e);
        // mit fertigen Abschnitten lässt sich nach einem Fehler (z. B. Platte voll) dort weitermachen
        j.resumable = !j.cancelled && !(e && e.final) && this.hasProgress(j);
        if (!j.resumable) this.dropFiles(j);
      }
    }
    j.proc = null;
    j.stage = '';
    j.speed = 0;
    j.eta = 0;
    this.running = null;
    this.changed(true);
    setImmediate(() => this.pump());
  }

  hasProgress(j) {
    const st = readJson(path.join(this.jobDir(j), 'job.json'));
    return !!(st && (st.videoDone || (st.done && st.done.length) || (st.runs && st.runs.length && readCsv(path.join(this.jobDir(j), `run${st.runs[st.runs.length - 1].run}.csv`)).length)));
  }

  /** Größe + Änderungszeit der Quelle (lokal oder über den NAS-Haken) */
  async sigOf(file) {
    try {
      const s = isRemote(file) && this.tool.stat ? await this.tool.stat(file) : fs.statSync(file);
      return { size: s.size, mtime: Math.round(s.mtimeMs !== undefined ? s.mtimeMs : s.mtime) };
    } catch (_) { return null; }
  }

  async runJob(j) {
    // nas://… -> Adresse der HTTP-Brücke (ändert sich je Programmstart, deshalb jedes Mal neu)
    j.input = isRemote(j.file) && this.tool.resolve ? await this.tool.resolve(j.file) : j.file;
    const info = await this.tool.probe(j.file);
    if (j.cancelled || j.pausing) throw new Error('Abgebrochen');
    const p = PRESETS[j.opts.preset] || PRESETS.compat;
    const codec = j.opts.codec || p.codec;
    // Zielname: beim Fortsetzen derselbe (solange er frei ist)
    if (!j.out || fs.existsSync(j.out)) j.out = outName(j.file, j.opts);
    try { fs.mkdirSync(path.dirname(j.out), { recursive: true }); } catch (_) { /* unten Fehler */ }
    if (p.audioOnly) return this.runAudio(j, info);
    if (!info || !info.video) { const e = new Error('Die Datei enthält kein Video.'); e.final = true; throw e; }
    const dir = this.jobDir(j);
    let st = readJson(path.join(dir, 'job.json'));
    const sig = await this.sigOf(j.file);
    // Quelle geändert oder andere Einstellungen -> von vorn
    if (st && (!sig || !st.sig || st.sig.size !== sig.size || Math.abs(st.sig.mtime - sig.mtime) > 2000 || JSON.stringify(st.opts) !== JSON.stringify(j.opts))) {
      fs.rmSync(dir, { recursive: true, force: true });
      st = null;
    }
    if (st) killOrphans(st.pids, dir);
    if (!st) {
      const meta = await this.streams(j.input || j.file);
      const vs = meta.streams.find((x) => x.codec_type === 'video' && !(x.disposition && x.disposition.attached_pic)) || {};
      const t0 = Number.isFinite(Number(meta.format.start_time)) ? Number(meta.format.start_time) : 0;
      const vOff = Number.isFinite(Number(vs.start_time)) ? Math.max(0, Math.min(60, Number(vs.start_time) - t0)) : 0;
      const encoder = await this.tool.encoder(codec, j.opts.hw !== false);
      st = { v: 1, sig, opts: j.opts, encoder, t0, vOff, dur: num(info.duration, 0), runs: [], done: [], videoDone: false, pids: [] };
    }
    fs.mkdirSync(dir, { recursive: true });
    j.st = st;
    j.dir = dir;
    this.saveState(j);
    for (;;) {
      try {
        await this.encodeVideo(j, info, codec);
        break;
      } catch (e) {
        // Grafikkarten-Encoder kann trotz Test scheitern (Treiber, Format) -> mit der CPU von vorn
        if (e.final || j.cancelled || j.pausing || /^lib/.test(st.encoder)) throw e;
        for (const f of fs.readdirSync(dir)) if (f !== 'job.json') fs.rmSync(path.join(dir, f), { force: true });
        Object.assign(st, { encoder: SW[codec], runs: [], done: [], videoDone: false });
        j.progress = 0;
        this.saveState(j);
      }
    }
    // Zusammenfügen
    const parts = videoParts(info, { ...j.opts, codec: this.realCodec(st.encoder, codec) }, st.encoder);
    const segs = this.segments(j);
    if (!segs.length) { const e = new Error('Es wurde kein Bild umgewandelt.'); e.final = true; throw e; }
    j.stage = 'mux';
    this.changed(true);
    let input = 'concat:' + segs.map((s) => s.f).join('|');
    if (input.length > 16000) { // sehr lange Videos: Kommandozeile zu lang -> Abschnitte erst aneinanderhängen
      await this.joinFiles(segs.map((s) => path.join(dir, s.f)), path.join(dir, 'video.ts'));
      input = 'video.ts';
    }
    const tmp = j.out + '.part';
    try {
      await this.spawnPass(j, assembleArgs(j.input || j.file, info, parts, input, st.vOff, tmp), { cwd: dir });
      if (fs.existsSync(j.out)) j.out = outName(j.file, j.opts);
      fs.renameSync(tmp, j.out);
    } catch (e) {
      fs.rmSync(tmp, { force: true });
      throw e;
    }
    try { j.sizeOut = fs.statSync(j.out).size; } catch (_) { /* egal */ }
    this.finishNote(j);
    fs.rmSync(dir, { recursive: true, force: true });
  }

  realCodec(encoder, codec) { return /264/.test(encoder) ? 'h264' : /265|hevc/.test(encoder) ? 'hevc' : codec; }

  saveState(j) { if (j.st && j.dir) writeJson(path.join(j.dir, 'job.json'), j.st); }

  /** Anteil der fertigen Abschnitte laut Platte – die Warteschlange wird nur gedrosselt gespeichert und kann nach einem Absturz zurückliegen */
  doneFraction(j) {
    try {
      const dir = this.jobDir(j);
      const st = readJson(path.join(dir, 'job.json'));
      if (!st || !(st.dur > 0) || !Array.isArray(st.runs) || !Array.isArray(st.done)) return 0;
      if (st.videoDone) return 0.99;
      const segs = this.segments({ st, dir });
      return segs.length ? Math.min(0.99, Math.max(0, (segs[segs.length - 1].e - OFF) / st.dur)) : 0;
    } catch (_) { return 0; }
  }

  /** Fertige Abschnitte in Reihenfolge: aus früheren Läufen (gemerkt) + gültige des letzten Laufs */
  segments(j) {
    const st = j.st;
    const last = st.runs[st.runs.length - 1];
    const ok = (s) => { try { return fs.statSync(path.join(j.dir, s.f)).size > 0; } catch (_) { return false; } };
    const out = [...st.done];
    let end = out.length ? out[out.length - 1].e : 0;
    for (const s of last ? readCsv(path.join(j.dir, `run${last.run}.csv`)) : []) {
      if (!ok(s) || s.e <= end) continue;
      out.push(s);
      end = s.e;
    }
    return out;
  }

  /** Lässt sich der letzte Abschnitt lesen? (nach einem Stromausfall kann er unvollständig auf der Platte stehen) */
  segmentReadable(file) {
    return new Promise((resolve) => {
      execFile(this.ffprobe, ['-v', 'error', '-select_streams', 'v:0', '-count_packets', '-show_entries', 'stream=nb_read_packets', '-of', 'csv=p=0', file],
        { windowsHide: true, timeout: 30000 }, (err, out, errOut) => resolve(!err && Number((/\d+/.exec(String(out)) || [0])[0]) > 0 && !String(errOut).trim()));
    });
  }

  /** Bild abschnittsweise kodieren, ab dem Ende des letzten fertigen Abschnitts */
  async encodeVideo(j, info, codec) {
    const st = j.st;
    const parts = videoParts(info, { ...j.opts, codec: this.realCodec(st.encoder, codec) }, st.encoder);
    if (parts.error) { const e = new Error(parts.error); e.final = true; throw e; }
    j.encoder = st.encoder;
    j.warn = parts.warn || '';
    j.passes = parts.twoPass ? 2 : 1;
    if (st.videoDone) return;
    let segs = this.segments(j);
    const fromLastRun = segs.length - st.done.length;
    if (fromLastRun > 0 && !(await this.segmentReadable(path.join(j.dir, segs[segs.length - 1].f)))) segs = segs.slice(0, -1);
    const from = segs.length ? segs[segs.length - 1].e : OFF;
    const dur = st.dur;
    if (dur > 0 && from >= OFF + st.vOff + dur - 0.02) { st.done = segs; st.videoDone = true; this.saveState(j); return; }
    // Probe: findet ein Sprung in die Quelle das richtige Bild? Sonst von vorn dekodieren (langsamer, aber genau)
    let seek = false;
    if (from - OFF > this.margin) {
      j.stage = 'seek';
      this.changed(true);
      const t = await this.seekProbe(j, parts, st.t0, from);
      const fps = num(info.video && info.video.fps, 25) || 25;
      seek = t !== null && Math.abs(t - from) < 0.4 / fps;
    }
    // neuer Lauf: bisher fertige Abschnitte festhalten, angefangene Reste weg
    const run = (st.runs.length ? st.runs[st.runs.length - 1].run : 0) + 1;
    st.done = segs;
    st.runs.push({ run, from, seek });
    const keep = new Set(['job.json', ...segs.map((s) => s.f), ...st.runs.map((r) => `run${r.run}.csv`)]);
    for (const f of fs.readdirSync(j.dir)) if (!keep.has(f)) fs.rmSync(path.join(j.dir, f), { force: true });
    this.saveState(j);
    j.stage = '';
    const passes = parts.twoPass ? [1, 2] : [0];
    const base = from - OFF;
    const rem = Math.max(0.001, dur - base);
    for (let i = 0; i < passes.length; i++) {
      j.pass = i + 1;
      const args = runArgs(j.input || j.file, parts, st.encoder, { t0: st.t0, from, seek, pass: passes[i], passlog: `pass${run}`, run, startNo: segs.length, seg: this.seg, margin: this.margin });
      const started = Date.now();
      await this.spawnPass(j, args, {
        cwd: j.dir,
        onTime: (t) => {
          if (!(dur > 0)) return;
          const f = Math.max(0, Math.min(1, t / rem)); // out_time zählt ab dem ersten Bild dieses Laufs
          j.progress = Math.min(0.995, (base + (rem * (i + f)) / passes.length) / dur);
          const el = (Date.now() - started) / 1000;
          j.eta = f > 0.02 ? Math.round((el / f) * (1 - f) + (passes.length - i - 1) * (el / f)) : 0;
        }
      });
    }
    st.videoDone = true;
    st.done = this.segments(j);
    this.saveState(j);
  }

  seekProbe(j, parts, t0, from) {
    return new Promise((resolve) => {
      const proc = execFile(this.tool.ffmpeg, seekProbeArgs(j.input || j.file, parts, t0, from, this.margin), { windowsHide: true, timeout: 120000, maxBuffer: 1 << 20 }, (err, out) => {
        j.proc = null;
        resolve(err ? null : parseFrameMd5(out));
      });
      j.proc = proc;
    });
  }

  joinFiles(files, out) {
    return new Promise((resolve, reject) => {
      const ws = fs.createWriteStream(out);
      ws.on('error', reject);
      const next = (i) => {
        if (i >= files.length) { ws.end(resolve); return; }
        const rs = fs.createReadStream(files[i]);
        rs.on('error', reject);
        rs.on('end', () => next(i + 1));
        rs.pipe(ws, { end: false });
      };
      next(0);
    });
  }

  /** „Nur Ton“ in einem Stück (geht schnell; nach einem Absturz einfach neu) */
  async runAudio(j, info) {
    j.encoder = 'aac';
    const plan = convertArgs(j.input || j.file, info, j.opts, j.out + '.part', '', '');
    if (plan.error) { const e = new Error(plan.error); e.final = true; throw e; }
    j.passes = 1;
    j.pass = 1;
    const dur = num(info && info.duration, 0);
    const tmp = j.out + '.part';
    try {
      const started = Date.now();
      await this.spawnPass(j, plan.passes[0], {
        onTime: (t) => {
          if (!(dur > 0)) return;
          const f = Math.max(0, Math.min(1, t / dur));
          j.progress = f;
          const el = (Date.now() - started) / 1000;
          j.eta = f > 0.02 ? Math.round((el / f) * (1 - f)) : 0;
        }
      });
      if (fs.existsSync(j.out)) j.out = outName(j.file, j.opts);
      fs.renameSync(tmp, j.out);
      try { j.sizeOut = fs.statSync(j.out).size; } catch (_) { /* egal */ }
    } catch (e) {
      fs.rmSync(tmp, { force: true });
      throw e;
    }
  }

  finishNote(j) {
    if (j.sizeIn && j.sizeOut >= j.sizeIn && (j.opts.preset === 'small' || j.opts.preset === 'phone')) {
      j.warn = 'Das Ergebnis ist nicht kleiner als das Original – die Datei war schon gut komprimiert.';
    }
  }

  /** Alle Streams der Quelle mit Startzeiten (für die gemeinsame Zeitachse) */
  streams(file) {
    return new Promise((resolve) => {
      execFile(this.ffprobe, ['-v', 'error', '-print_format', 'json', '-show_streams', '-show_format', file], { windowsHide: true, maxBuffer: 8 << 20, timeout: 60000 }, (err, out) => {
        try { const r = err ? {} : JSON.parse(out); resolve({ streams: r.streams || [], format: r.format || {} }); } catch (_) { resolve({ streams: [], format: {} }); }
      });
    });
  }

  spawnPass(j, args, opts = {}) {
    if (j.cancelled || j.pausing) return Promise.reject(new Error('Abgebrochen'));
    return new Promise((resolve, reject) => {
      const proc = spawn(this.tool.ffmpeg, args, { windowsHide: true, cwd: opts.cwd });
      j.proc = proc;
      if (j.st) { j.st.pids = [proc.pid]; this.saveState(j); }
      let err = '';
      let buf = '';
      proc.stdout.on('data', (d) => {
        buf += d;
        const cut = buf.lastIndexOf('\n');
        if (cut < 0) return;
        const r = parseProgress(buf.slice(0, cut));
        buf = buf.slice(cut + 1);
        if (r.speed) j.speed = r.speed;
        if (r.t !== undefined && opts.onTime) { opts.onTime(r.t); this.changed(); }
      });
      proc.stderr.on('data', (d) => { err = (err + d).slice(-4000); });
      proc.on('error', (e) => reject(e));
      proc.on('close', (code, signal) => {
        if (j.proc === proc) j.proc = null;
        if (j.cancelled || j.pausing) return reject(new Error('Abgebrochen'));
        if (code === 0) return resolve();
        const last = err.trim().split('\n').filter(Boolean).pop() || 'FFmpeg-Fehler ' + (code ?? signal);
        reject(new Error(/No space left/i.test(err) ? 'Kein Platz mehr auf dem Laufwerk' : /Permission denied/i.test(err) ? 'Keine Schreibrechte im Zielordner' : last));
      });
    });
  }
}

/** Funktionierenden Encoder für einen Codec finden (Grafikkarte bevorzugt), Ergebnis wird gemerkt */
function encoderPicker(ffmpeg) {
  const cache = new Map();
  let listP = null;
  const run = (args) => new Promise((resolve, reject) => {
    execFile(ffmpeg, args, { timeout: 15000, windowsHide: true, maxBuffer: 8 * 1024 * 1024 }, (e, out) => (e ? reject(e) : resolve(String(out))));
  });
  return async (codec, hw = true) => {
    const key = codec + (hw ? ':hw' : ':sw');
    if (cache.has(key)) return cache.get(key);
    if (!listP) listP = run(['-hide_banner', '-encoders']).catch(() => '');
    const list = await listP;
    const cands = [...(hw ? HW[codec] || [] : []), SW[codec]];
    for (const enc of cands) {
      if (list && !new RegExp('\\s' + enc + '\\s').test(list)) continue;
      try {
        await run(['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'color=c=black:s=320x240:r=25:d=0.3', '-vf', 'format=yuv420p', '-c:v', enc, '-f', 'null', '-']);
        cache.set(key, enc);
        return enc;
      } catch (_) { /* nächster */ }
    }
    // Ohne passenden Encoder bleibt nur H.264 über die CPU
    const fb = codec === 'hevc' && list.includes(' libx264 ') ? 'libx264' : SW[codec];
    cache.set(key, fb);
    return fb;
  };
}

module.exports = {
  PRESETS, QUALITY, HW, SW, SEG, OFF, sizePlan, convertArgs, videoParts, runArgs, seekProbeArgs, parseFrameMd5, assembleArgs, readCsv,
  outName, parseProgress, scaleFilter, Converter, encoderPicker
};
