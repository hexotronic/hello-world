'use strict';
// Videos umwandeln & verkleinern (Stapel): Warteschlange, ein Auftrag nach dem anderen, mit FFmpeg.
// Vorgaben: kleiner (H.265), MP4 für alle Geräte (H.264), Handy & Messenger (720p), Zielgröße (zwei Durchgänge), nur Ton.
// Grafikkarten-Encoder (NVIDIA/Intel/AMD) werden genutzt, wenn vorhanden – sonst die CPU (x264/x265).
const { spawn, execFile } = require('child_process');
const { EventEmitter } = require('events');
const fs = require('fs');
const os = require('os');
const path = require('path');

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

function audioArgs(info, kbps, mapAll) {
  const tracks = (info && info.tracks && info.tracks.audio) || [];
  if (!info || !info.audio) return [];
  const all = mapAll && tracks.length > 1;
  const map = all ? ['-map', '0:a?'] : ['-map', '0:a:0?'];
  const allAac = (all ? tracks : tracks.slice(0, 1)).every((t) => t.codec === 'aac') && (tracks.length || info.audio.codec === 'aac');
  if (allAac && !kbps) return [...map, '-c:a', 'copy'];
  const ch = num(info.audio.channels, 2);
  const k = kbps || (ch > 2 ? 384 : 160);
  return [...map, '-c:a', 'aac', '-b:a', k + 'k', ...(kbps && ch > 2 ? ['-ac', '2'] : [])];
}

/**
 * FFmpeg-Aufrufe für einen Auftrag (ein oder zwei Durchgänge).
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
  if (!info || !info.video) return { error: 'Die Datei enthält kein Video.' };
  const codec = opts.codec === 'hevc' || opts.codec === 'h264' ? opts.codec : p.codec;
  const v = info.video;
  const filters = [];
  if (isInterlaced(v)) filters.push('bwdif=mode=send_frame:deint=interlaced');
  let warn = '';
  let vArgs;
  let short = targetShortSide(info, num(opts.height, 0) || p.height || 0);
  let sp = null;
  if (opts.preset === 'size') {
    sp = sizePlan(info, num(opts.targetMB, p.targetMB), num(opts.height, 0));
    if (sp.error) return { error: sp.error };
    short = sp.height || short;
    warn = sp.warn || '';
  }
  if (short) filters.push(scaleFilter(short));
  const tenBit = codec === 'hevc' && is10bit(v);
  const pix = codec === 'h264' ? 'yuv420p' : tenBit ? (/libx265/.test(encoder) ? 'yuv420p10le' : 'p010le') : (/libx265/.test(encoder) ? 'yuv420p' : 'nv12');
  if (/qsv|amf/.test(encoder)) filters.push(`format=${pix}`);
  const vf = filters.length ? ['-vf', filters.join(',')] : [];
  const common = ['-map', '0:v:0', ...vf, '-c:v', encoder, ...(/qsv|amf/.test(encoder) ? [] : ['-pix_fmt', pix]), ...(codec === 'hevc' ? ['-tag:v', 'hvc1'] : [])];
  const tail = ['-map_metadata', '0', '-map_chapters', '0', '-movflags', '+faststart', '-f', 'mp4', out];
  if (sp) {
    const vk = sp.videoK;
    const rate = ['-b:v', vk + 'k', '-maxrate', Math.round(vk * 1.5) + 'k', '-bufsize', vk * 2 + 'k'];
    const aud = audioArgs(info, sp.audioK, false);
    if (/^lib/.test(encoder)) {
      // zwei Durchgänge: genaue Größe
      const x265 = /libx265/.test(encoder);
      const passArg = (n) => (x265 ? ['-x265-params', `pass=${n}:stats=${passlog}.log`] : ['-pass', String(n), '-passlogfile', passlog]);
      const nul = ['-an', '-sn', '-f', 'null', '-'];
      return {
        warn,
        passes: [
          head.concat(input, common, ['-preset', 'medium', '-b:v', vk + 'k'], passArg(1), nul),
          head.concat(input, common, ['-preset', 'medium', '-b:v', vk + 'k'], passArg(2), aud, tail)
        ]
      };
    }
    vArgs = [...(/nvenc/.test(encoder) ? ['-preset', 'p5', '-rc', 'vbr'] : []), ...rate];
    return { warn, passes: [head.concat(input, common, vArgs, aud, tail)] };
  }
  const crf = (BASE_CRF[codec] || 21) + (QUALITY[opts.quality] || 0);
  vArgs = qualityArgs(encoder, crf);
  return { warn, passes: [head.concat(input, common, vArgs, audioArgs(info, 0, true), tail)] };
}

/** Name der Ausgabedatei neben dem Original (oder im gewählten Ordner), ohne etwas zu überschreiben */
function outName(file, opts, exists = fs.existsSync) {
  const p = PRESETS[opts.preset] || PRESETS.compat;
  const dir = opts.outDir || path.dirname(String(file));
  const base = path.basename(String(file), path.extname(String(file)));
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

/**
 * Warteschlange. tool: {ffmpeg, probe(file) → Info, encoder(codec, hw) → Promise<Encodername>}
 * Ereignis 'update' mit der Liste (gedrosselt).
 */
class Converter extends EventEmitter {
  constructor(tool) {
    super();
    this.tool = tool;
    this.jobs = [];
    this.running = null;
    this.timer = null;
  }

  list() {
    return this.jobs.map((j) => ({
      id: j.id, file: j.file, name: path.basename(j.file), out: j.out, preset: j.opts.preset, label: (PRESETS[j.opts.preset] || {}).label || '',
      state: j.state, progress: j.progress, speed: j.speed, eta: j.eta, error: j.error, warn: j.warn, sizeIn: j.sizeIn, sizeOut: j.sizeOut,
      encoder: j.encoder, pass: j.pass, passes: j.passes
    }));
  }

  changed(now) {
    if (now) { clearTimeout(this.timer); this.timer = null; this.emit('update', this.list()); return; }
    if (this.timer) return;
    this.timer = setTimeout(() => { this.timer = null; this.emit('update', this.list()); }, 250);
  }

  add(files, opts = {}) {
    const ids = [];
    for (const f of (Array.isArray(files) ? files : [files]).map(String).filter(Boolean)) {
      const id = 'c' + (++seq);
      let sizeIn = 0;
      try { sizeIn = fs.statSync(f).size; } catch (_) { /* fehlt */ }
      this.jobs.push({ id, file: f, opts: { ...opts }, state: 'wait', progress: 0, speed: 0, eta: 0, error: '', warn: '', sizeIn, sizeOut: 0, out: '', encoder: '', pass: 0, passes: 1 });
      ids.push(id);
    }
    this.changed(true);
    this.pump();
    return ids;
  }

  cancel(id) {
    const j = this.jobs.find((x) => x.id === id);
    if (!j) return false;
    if (j.state === 'wait') { j.state = 'cancelled'; this.changed(true); return true; }
    if (j.state === 'run') { j.cancelled = true; if (j.proc) try { j.proc.kill('SIGKILL'); } catch (_) { /* weg */ } return true; }
    return false;
  }

  cancelAll() { for (const j of this.jobs) this.cancel(j.id); }

  /** erledigte/abgebrochene/fehlerhafte Einträge entfernen (oder einen bestimmten) */
  remove(id) {
    this.jobs = this.jobs.filter((j) => (id ? j.id !== id || j.state === 'run' : j.state === 'wait' || j.state === 'run'));
    this.changed(true);
  }

  get busy() { return !!this.running; }

  async pump() {
    if (this.running) return;
    const j = this.jobs.find((x) => x.state === 'wait');
    if (!j) return;
    this.running = j;
    j.state = 'run';
    this.changed(true);
    try {
      await this.runJob(j);
      j.state = 'done';
      j.progress = 1;
    } catch (e) {
      j.state = j.cancelled ? 'cancelled' : 'error';
      j.error = j.cancelled ? '' : String((e && e.message) || e);
    }
    j.proc = null;
    this.running = null;
    this.changed(true);
    setImmediate(() => this.pump());
  }

  async runJob(j) {
    const info = await this.tool.probe(j.file);
    if (j.cancelled) throw new Error('Abgebrochen');
    const p = PRESETS[j.opts.preset] || PRESETS.compat;
    const codec = j.opts.codec || p.codec;
    j.out = outName(j.file, j.opts);
    try { fs.mkdirSync(path.dirname(j.out), { recursive: true }); } catch (_) { /* unten Fehler */ }
    const tmp = j.out + '.part';
    const passlog = path.join(os.tmpdir(), `flux-conv-${process.pid}-${j.id}`);
    const cleanLogs = () => {
      try { for (const f of fs.readdirSync(os.tmpdir())) if (f.startsWith(path.basename(passlog))) fs.rmSync(path.join(os.tmpdir(), f), { force: true }); } catch (_) { /* egal */ }
    };
    const attempt = async (encoder) => {
      j.encoder = p.audioOnly ? 'aac' : encoder;
      // Encoder bestimmt den Codec (ohne H.265-Encoder bleibt nur H.264)
      const real = /264/.test(encoder) ? 'h264' : /265|hevc/.test(encoder) ? 'hevc' : codec;
      const plan = convertArgs(j.file, info, { ...j.opts, codec: real }, tmp, encoder, passlog);
      if (plan.error) { const e = new Error(plan.error); e.final = true; throw e; }
      j.warn = plan.warn || '';
      j.passes = plan.passes.length;
      for (let i = 0; i < plan.passes.length; i++) {
        j.pass = i + 1;
        await this.spawnPass(j, plan.passes[i], num(info && info.duration, 0), i, plan.passes.length);
      }
    };
    try {
      const enc = p.audioOnly ? '' : await this.tool.encoder(codec, j.opts.hw !== false);
      try {
        await attempt(enc);
      } catch (e) {
        // Grafikkarten-Encoder kann trotz Test scheitern (Treiber, Format) → einmal mit der CPU
        if (e.final || j.cancelled || p.audioOnly || /^lib/.test(enc)) throw e;
        j.progress = 0;
        await attempt(SW[codec]);
      }
      fs.renameSync(tmp, j.out);
      try { j.sizeOut = fs.statSync(j.out).size; } catch (_) { /* egal */ }
      if (j.sizeIn && j.sizeOut >= j.sizeIn && (j.opts.preset === 'small' || j.opts.preset === 'phone')) {
        j.warn = 'Das Ergebnis ist nicht kleiner als das Original – die Datei war schon gut komprimiert.';
      }
    } catch (e) {
      fs.rmSync(tmp, { force: true });
      throw e;
    } finally {
      cleanLogs();
    }
  }

  spawnPass(j, args, dur, i, n) {
    return new Promise((resolve, reject) => {
      const proc = spawn(this.tool.ffmpeg, args, { windowsHide: true });
      j.proc = proc;
      let err = '';
      const started = Date.now();
      proc.stdout.on('data', (d) => {
        const r = parseProgress(d);
        if (r.speed) j.speed = r.speed;
        if (r.t !== undefined && dur > 0) {
          const f = Math.max(0, Math.min(1, r.t / dur));
          j.progress = (i + f) / n;
          const el = (Date.now() - started) / 1000;
          j.eta = f > 0.02 ? Math.round((el / f) * (1 - f) + (n - i - 1) * (el / f)) : 0;
          this.changed();
        }
      });
      proc.stderr.on('data', (d) => { err = (err + d).slice(-4000); });
      proc.on('error', (e) => reject(e));
      proc.on('close', (code, signal) => {
        if (j.cancelled) return reject(new Error('Abgebrochen'));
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

module.exports = { PRESETS, QUALITY, HW, SW, sizePlan, convertArgs, outName, parseProgress, scaleFilter, Converter, encoderPicker };
