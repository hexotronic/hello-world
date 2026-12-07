'use strict';
// Kompatibilitätsmodus (AVI, WMV, FLV, TS, MPEG, AC3/DTS-Ton …): FFmpeg finden bzw. einmalig laden, Dateien prüfen
// (ffprobe) und als fragmentiertes MP4 streamen – ab beliebiger Stelle (Spulen = neuer Start mit -ss).
const { execFile, spawn } = require('child_process');
const crypto = require('crypto');
const fs = require('fs');
const http = require('http');
const https = require('https');
const os = require('os');
const path = require('path');
const zip = require('./zip');

const EXE = process.platform === 'win32' ? '.exe' : '';
/** Windows-Build (GPL, „shared“ ≈ 90 MB): ffmpeg/ffprobe mit H.264-Encoder und Hardware-Encodern. */
const DOWNLOAD_URL = 'https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl-shared.zip';
/** Falls der Dateiname sich ändert: aktuelle Liste der Builds (GitHub-API) und dort ein win64-gpl-shared-Archiv nehmen. */
const RELEASE_API = 'https://api.github.com/repos/BtbN/FFmpeg-Builds/releases/latest';
/** Aus der Liste der Builds: zuerst „master“, sonst die neueste Version (immer win64, GPL, shared, ZIP). */
function pickAsset(assets) {
  const ok = (assets || []).filter((a) => /win64-gpl-shared.*\.zip$/i.test(a.name || '') && a.browser_download_url);
  return (ok.find((a) => /master/i.test(a.name)) || ok.sort((a, b) => String(b.name).localeCompare(String(a.name), 'en', { numeric: true }))[0] || {}).browser_download_url || null;
}
/** Reihenfolge der H.264-Encoder: Grafikkarte (NVIDIA, Intel, AMD, Windows Media Foundation), dann CPU. */
const ENCODERS = ['h264_nvenc', 'h264_qsv', 'h264_amf', 'h264_mf', 'libx264'];

function run(file, args, timeout = 20000, wantErr = false) {
  return new Promise((resolve, reject) => {
    execFile(file, args, { timeout, maxBuffer: 16 * 1024 * 1024, windowsHide: true }, (err, stdout, stderr) => {
      if (err) { err.stderr = String(stderr || ''); reject(err); } else resolve(String(wantErr ? stderr : stdout));
    });
  });
}

/** Programm im PATH suchen. */
function which(name) {
  const dirs = String(process.env.PATH || '').split(path.delimiter).filter(Boolean);
  for (const d of dirs) {
    const p = path.join(d, name + EXE);
    try { if (fs.statSync(p).isFile()) return p; } catch (_) { /* weiter */ }
  }
  return null;
}

/** ffmpeg/ffprobe: Umgebungsvariable (Tests), selbst geladen (userData/ffmpeg), dann PATH. */
function locate(dataDir) {
  const own = dataDir && path.join(dataDir, 'ffmpeg');
  const mine = () => (own && fs.existsSync(path.join(own, 'ffmpeg' + EXE)) && fs.existsSync(path.join(own, 'ffprobe' + EXE))
    ? { ffmpeg: path.join(own, 'ffmpeg' + EXE), ffprobe: path.join(own, 'ffprobe' + EXE), source: 'download' } : null);
  if (process.env.FLUX_FFMPEG) {
    // Tests: fester Pfad; fehlt er, zählt nur ein selbst geladenes FFmpeg (nie das aus dem PATH)
    const ff = process.env.FLUX_FFMPEG;
    const fp = process.env.FLUX_FFPROBE || path.join(path.dirname(ff), 'ffprobe' + EXE);
    return fs.existsSync(ff) && fs.existsSync(fp) ? { ffmpeg: ff, ffprobe: fp, source: 'env' } : mine();
  }
  if (mine()) return mine();
  const ff = which('ffmpeg');
  const fp = which('ffprobe');
  return ff && fp ? { ffmpeg: ff, ffprobe: fp, source: 'path' } : null;
}

/** ffprobe-Ausgabe -> {duration, video, audio}. */
function parseProbe(json) {
  const j = typeof json === 'string' ? JSON.parse(json) : json;
  const streams = j.streams || [];
  const vs = streams.find((s) => s.codec_type === 'video' && !(s.disposition && s.disposition.attached_pic));
  const as = streams.find((s) => s.codec_type === 'audio');
  const num = (x) => (x === undefined || x === null || x === 'N/A' ? null : Number(x));
  const fps = (r) => { const m = /^(\d+)\/(\d+)$/.exec(r || ''); return m && Number(m[2]) ? Number(m[1]) / Number(m[2]) : null; };
  return {
    duration: num(j.format && j.format.duration) || num(vs && vs.duration) || num(as && as.duration) || 0,
    format: j.format ? j.format.format_name : '',
    title: (j.format && j.format.tags && (j.format.tags.title || j.format.tags.TITLE)) || '',
    video: vs ? { codec: vs.codec_name, profile: vs.profile || '', level: num(vs.level), pixFmt: vs.pix_fmt || '', width: vs.width, height: vs.height,
      fps: fps(vs.avg_frame_rate) || fps(vs.r_frame_rate), fieldOrder: vs.field_order || '',
      rate: fps(vs.avg_frame_rate) ? vs.avg_frame_rate : fps(vs.r_frame_rate) ? vs.r_frame_rate : '', sar: vs.sample_aspect_ratio || '' } : null,
    audio: as ? { codec: as.codec_name, channels: as.channels || 2 } : null,
    // alle Ton- und Untertitelspuren (Auswahl im Player) und Kapitel
    tracks: {
      audio: streams.filter((s) => s.codec_type === 'audio').map((s, n) => ({ index: s.index, n, codec: s.codec_name, channels: s.channels || 0,
        lang: tag(s, 'language'), title: tag(s, 'title'), default: !!(s.disposition && s.disposition.default) })),
      subs: streams.filter((s) => s.codec_type === 'subtitle').map((s, n) => ({ index: s.index, n, codec: s.codec_name,
        lang: tag(s, 'language'), title: tag(s, 'title'), forced: !!(s.disposition && s.disposition.forced), default: !!(s.disposition && s.disposition.default),
        text: TEXT_SUBS.includes(s.codec_name) }))
    },
    chapters: (j.chapters || []).map((c) => ({ start: num(c.start_time) || 0, end: num(c.end_time) || 0, title: tag(c, 'title') }))
      .filter((c) => c.end > c.start)
  };
}
const TEXT_SUBS = ['subrip', 'srt', 'ass', 'ssa', 'webvtt', 'mov_text', 'text', 'microdvd', 'subviewer', 'sami'];
function tag(s, k) { const t = s.tags || {}; return String(t[k] || t[k.toUpperCase()] || ''); }

/** Halbbild-Reihenfolge aus ffprobe: 'tff', 'bff', 'progressive' oder '' (unbekannt). */
function fieldParity(fieldOrder) {
  const f = String(fieldOrder || '').toLowerCase();
  if (f === 'tt' || f === 'tb') return 'tff';
  if (f === 'bb' || f === 'bt') return 'bff';
  return f === 'progressive' ? 'progressive' : '';
}

/** Zählung des idet-Filters (letzte „Multi frame detection“-Zeile). */
function parseIdet(text) {
  const lines = String(text || '').split('\n').filter((l) => /Multi frame detection/.test(l));
  const m = lines.length && /TFF:\s*(\d+)\s+BFF:\s*(\d+)\s+Progressive:\s*(\d+)\s+Undetermined:\s*(\d+)/.exec(lines[lines.length - 1]);
  return m ? { tff: Number(m[1]), bff: Number(m[2]), progressive: Number(m[3]), undetermined: Number(m[4]) } : null;
}

/**
 * Zeilensprung (Halbbilder, z. B. alte Camcorder, DV, DVD, 1080i): 'tff'/'bff' oder null.
 * Gekennzeichnete Dateien gelten als Zeilensprung, außer die Bildanalyse findet klar Vollbilder;
 * ungekennzeichnete nur, wenn die Analyse eindeutig Kämme in fester Reihenfolge findet.
 */
function interlaceVerdict(flag, idet) {
  const parity = fieldParity(flag);
  if (parity === 'progressive') return null;
  if (!idet) return parity || null;
  const il = idet.tff + idet.bff;
  const fromIdet = idet.tff >= idet.bff ? 'tff' : 'bff';
  if (parity) {
    if (idet.progressive > 3 * il && idet.progressive >= 30) return null;
    // falsch gekennzeichnete Reihenfolge (kommt bei umgewandelten Aufnahmen vor): die Analyse gewinnt, wenn sie eindeutig ist
    if (il >= 20 && fromIdet !== parity && Math.max(idet.tff, idet.bff) > 3 * Math.min(idet.tff, idet.bff)) return fromIdet;
    return parity;
  }
  // echte Halbbilder haben eine feste Reihenfolge; gemischte Treffer kommen von feinen Mustern in Vollbildern
  const dominant = Math.max(idet.tff, idet.bff) >= 4 * Math.min(idet.tff, idet.bff);
  return il >= 10 && il > 2 * idet.progressive && dominant ? fromIdet : null;
}

/** Kann dieses Video überhaupt Halbbilder haben? (keine Web-Codecs, höchstens 1080 Zeilen, höchstens 30 Bilder/s) */
function mayBeInterlaced(v) {
  if (!v || fieldParity(v.fieldOrder) === 'progressive') return false;
  if (['vp8', 'vp9', 'av1', 'theora', 'gif', 'png', 'apng', 'webp', 'bmp'].includes(v.codec)) return false;
  return (!v.height || v.height <= 1100) && (!v.fps || v.fps <= 31);
}

/**
 * ffmpeg-Argumente für den Stream ab Sekunde t. Fragmentiertes MP4 beginnt immer bei Zeit 0 – der Server meldet
 * deshalb die echte Startzeit (Kopfzeile X-Start-Time), der Player verschiebt die Daten entsprechend.
 * Beim Umrechnen beginnt das Bild genau bei t; beim Umverpacken (Video unverändert) muss t ein Schlüsselbild sein.
 */
function streamArgs(file, plan, t, encoder) {
  const a = ['-hide_banner', '-loglevel', 'error', '-nostdin'];
  if (t > 0) a.push('-ss', t.toFixed(3));
  a.push('-i', file, '-map', '0:v:0?', '-map', `0:a:${Math.max(0, Math.floor(Number(plan.audioIndex) || 0))}?`, '-sn', '-dn');
  if (plan.mode === 'audio') a.push('-vn');
  else if (plan.videoCopy) a.push('-c:v', 'copy');
  else {
    // Zeilensprung: jedes Halbbild wird ein eigenes Vollbild (25i -> 50 Bilder/s), bewegungsadaptiv (bwdif)
    const deint = plan.deinterlace === 'tff' || plan.deinterlace === 'bff' ? `bwdif=mode=send_field:parity=${plan.deinterlace}:deint=all,` : '';
    a.push('-vf', deint + 'scale=trunc(iw/2)*2:trunc(ih/2)*2,format=yuv420p');
    switch (encoder) {
      case 'h264_nvenc': a.push('-c:v', 'h264_nvenc', '-preset', 'p4', '-rc', 'vbr', '-cq', '20', '-b:v', '0'); break;
      case 'h264_qsv': a.push('-c:v', 'h264_qsv', '-global_quality', '21'); break;
      case 'h264_amf': a.push('-c:v', 'h264_amf', '-quality', 'balanced', '-rc', 'cqp', '-qp_i', '20', '-qp_p', '22'); break;
      case 'h264_mf': a.push('-c:v', 'h264_mf', '-rate_control', 'quality', '-quality', '80', '-hw_encoding', '1'); break;
      default: a.push('-c:v', 'libx264', '-preset', 'veryfast', '-crf', '20', '-tune', 'zerolatency');
    }
    // alle 2 s ein Schlüsselbild: kleine Fragmente, schneller Start nach dem Spulen
    a.push('-profile:v', 'high', '-force_key_frames', 'expr:gte(t,n_forced*2)');
  }
  if (plan.audio) a.push('-c:a', 'aac', '-b:a', '192k', '-ac', '2', '-ar', '48000');
  else a.push('-an');
  a.push('-f', 'mp4', '-movflags', 'frag_keyframe+empty_moov+default_base_moof', '-frag_duration', '1000000', 'pipe:1');
  return a;
}

class MediaTool {
  constructor(dataDir) {
    this.dataDir = dataDir;
    this.loc = locate(dataDir);
    this.encoder = null;
    this.streams = new Map(); // key -> {file, plan}
    this.resolve = null; // optional: nas://… -> lesbare Adresse (HTTP-Brücke)
    this.server = null;
    this.port = 0;
    this.procs = new Set();
    this.downloading = null;
  }

  get available() { return !!this.loc; }
  status() { return { available: !!this.loc, source: this.loc ? this.loc.source : null, downloading: !!this.downloading, encoder: this.encoder, canDownload: process.platform === 'win32' || !!process.env.FLUX_FFMPEG_URL }; }
  refresh() { this.loc = locate(this.dataDir); return this.status(); }

  /** opts.deinterlace === false: Zeilensprung nicht prüfen (spart die Bildanalyse beim Öffnen). */
  async probe(file, opts = {}) {
    if (!this.loc) return null;
    if (this.resolve) file = await this.resolve(file);
    const out = await run(this.loc.ffprobe, ['-v', 'error', '-print_format', 'json', '-show_format', '-show_streams', '-show_chapters', file]);
    const info = parseProbe(out);
    if (opts.deinterlace !== false && mayBeInterlaced(info.video)) {
      info.video.interlaced = interlaceVerdict(info.video.fieldOrder, await this.idet(file, info.duration));
    }
    return info;
  }

  /** Bildanalyse auf Halbbild-Kämme: bis zu 90 Bilder ab ~15 % der Laufzeit (dauert meist unter einer Sekunde). */
  async idet(file, duration) {
    const ss = duration > 30 ? Math.min(duration * 0.15, 120) : 0;
    try {
      const err = await run(this.loc.ffmpeg, ['-hide_banner', '-nostdin', ...(ss > 0 ? ['-ss', ss.toFixed(2)] : []), '-i', file,
        '-map', '0:v:0', '-frames:v', '90', '-an', '-sn', '-dn', '-vf', 'idet', '-f', 'null', '-'], 15000, true);
      return parseIdet(err);
    } catch (_) { return null; }
  }

  /** Letztes Schlüsselbild bei oder vor t (Sekunden ab Dateianfang) – dort beginnt ein umverpackter Stream. */
  async keyframeBefore(file, t, startTime = 0) {
    if (t <= 0) return 0;
    try {
      const out = await run(this.loc.ffprobe, ['-v', 'error', '-select_streams', 'v:0', '-skip_frame', 'nokey',
        '-read_intervals', `${Math.max(0, startTime + t - 30).toFixed(3)}%${(startTime + t + 0.05).toFixed(3)}`,
        '-show_entries', 'frame=pts_time,pkt_dts_time,best_effort_timestamp_time', '-of', 'csv=p=0', file], 15000);
      let best = 0;
      for (const line of out.split('\n')) {
        const v = line.split(',').map(Number).find((x) => Number.isFinite(x));
        if (v === undefined) continue;
        const rel = v - startTime;
        if (rel <= t + 0.001 && rel > best) best = rel;
      }
      return best;
    } catch (_) { return t; }
  }

  /** Ersten funktionierenden H.264-Encoder ermitteln (Grafikkarte bevorzugt), einmal pro Programmstart. */
  async pickEncoder() {
    if (this.encoder) return this.encoder;
    let list = '';
    try { list = await run(this.loc.ffmpeg, ['-hide_banner', '-encoders']); } catch (_) { /* egal */ }
    for (const enc of ENCODERS) {
      if (list && !new RegExp('\\s' + enc + '\\s').test(list)) continue;
      try {
        await run(this.loc.ffmpeg, ['-hide_banner', '-loglevel', 'error', '-f', 'lavfi', '-i', 'color=c=black:s=320x240:r=25:d=0.4',
          '-vf', 'format=yuv420p', '-c:v', enc, '-f', 'null', '-'], 15000);
        this.encoder = enc;
        return enc;
      } catch (_) { /* nächster */ }
    }
    this.encoder = 'libx264';
    return this.encoder;
  }

  async startServer() {
    if (this.server) return;
    this.server = http.createServer((req, res) => this.handle(req, res));
    await new Promise((resolve) => this.server.listen(0, '127.0.0.1', resolve));
    this.port = this.server.address().port;
  }

  /** Datei freigeben -> Basisadresse; GET <url>?t=Sekunden liefert fragmentiertes MP4 ab t. */
  async open(file, plan) {
    if (!this.loc) throw new Error('FFmpeg fehlt');
    if (this.resolve) file = await this.resolve(file);
    if (!plan.videoCopy && plan.mode === 'transcode') await this.pickEncoder();
    await this.startServer();
    const key = crypto.randomBytes(16).toString('hex');
    let startTime = 0;
    try { const j = JSON.parse(await run(this.loc.ffprobe, ['-v', 'error', '-show_entries', 'format=start_time', '-of', 'json', file])); startTime = Number(j.format && j.format.start_time) || 0; } catch (_) { /* 0 */ }
    this.streams.set(key, { file, plan, startTime });
    return `http://127.0.0.1:${this.port}/media/${key}`;
  }

  close(url) {
    const m = /\/media\/([0-9a-f]{32})/.exec(url || '');
    if (m) this.streams.delete(m[1]);
  }

  handle(req, res) {
    const u = new URL(req.url, 'http://127.0.0.1');
    const m = /^\/media\/([0-9a-f]{32})$/.exec(u.pathname);
    const s = m && this.streams.get(m[1]);
    if (!s || req.method !== 'GET') { res.writeHead(404); res.end(); return; }
    const want = Math.max(0, Number(u.searchParams.get('t')) || 0);
    // umverpackt: am Schlüsselbild davor beginnen (sonst stimmt die Startzeit nicht), umgerechnet: genau bei t
    (s.plan.videoCopy && want > 0 ? this.keyframeBefore(s.file, want, s.startTime) : Promise.resolve(want))
      .then((t) => { if (!res.destroyed) this.pipe(s, t, res); });
  }

  pipe(s, t, res) {
    const proc = spawn(this.loc.ffmpeg, streamArgs(s.file, s.plan, t, this.encoder), { windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] });
    this.procs.add(proc);
    let err = '';
    let started = false;
    proc.stderr.on('data', (d) => { if (err.length < 4000) err += d; });
    // erst ab dem ersten Datenblock antworten – sonst schickt das Weiterleiten bei Fehlern ein leeres „200 OK“
    proc.stdout.once('data', (chunk) => {
      started = true;
      res.writeHead(200, { 'Content-Type': 'video/mp4', 'Cache-Control': 'no-store', 'Access-Control-Allow-Origin': '*',
        'Access-Control-Expose-Headers': 'X-Start-Time', 'X-Start-Time': t.toFixed(6) });
      res.write(chunk);
      proc.stdout.pipe(res);
    });
    const stop = () => { try { proc.kill('SIGKILL'); } catch (_) { /* schon beendet */ } };
    res.on('close', stop);
    proc.on('error', (e) => { if (!started) { res.writeHead(500, { 'Content-Type': 'text/plain; charset=utf-8' }); res.end(String(e.message)); } });
    proc.on('exit', (code) => {
      this.procs.delete(proc);
      if (!started && !res.headersSent) {
        res.writeHead(500, { 'Content-Type': 'text/plain; charset=utf-8', 'Access-Control-Allow-Origin': '*' });
        res.end(err.trim() || 'FFmpeg beendet (' + code + ')');
      }
    });
  }

  /** Windows: FFmpeg einmalig laden und nach userData/ffmpeg entpacken. progress(0..1). */
  async download(progress = () => {}) {
    if (this.downloading) return this.downloading;
    this.downloading = (async () => {
      const dir = path.join(this.dataDir, 'ffmpeg');
      const tmp = path.join(os.tmpdir(), 'fluxplayer-ffmpeg-' + process.pid + '.zip');
      try {
        const url = process.env.FLUX_FFMPEG_URL || DOWNLOAD_URL;
        try {
          await fetchFile(url, tmp, progress);
        } catch (e) {
          // Archiv umbenannt/entfernt: in der aktuellen Liste der Builds nachsehen
          if (!/HTTP 404/.test(e.message)) throw e;
          const alt = pickAsset((await fetchJson(process.env.FLUX_FFMPEG_API || RELEASE_API)).assets);
          if (!alt || alt === url) throw e;
          await fetchFile(alt, tmp, progress);
        }
        // nur bin/ (ffmpeg.exe, ffprobe.exe und ihre DLLs; unter Linux/macOS nur für Tests: ffmpeg, ffprobe)
        const wanted = EXE ? /\/bin\/[^/]+\.(exe|dll)$/i : /\/bin\/(ffmpeg|ffprobe)$/;
        const files = zip.extract(tmp, dir, (name) => (wanted.test(name) && !/ffplay/i.test(name) ? path.basename(name) : null));
        if (!EXE) for (const f of files) fs.chmodSync(f, 0o755);
        if (!files.some((f) => /ffmpeg(\.exe)?$/i.test(f))) throw new Error('ffmpeg.exe nicht im Archiv');
        this.loc = locate(this.dataDir);
        if (!this.loc) throw new Error('FFmpeg nach dem Entpacken nicht gefunden');
        await run(this.loc.ffmpeg, ['-hide_banner', '-version']);
        return this.status();
      } finally {
        try { fs.unlinkSync(tmp); } catch (_) { /* egal */ }
        this.downloading = null;
      }
    })();
    return this.downloading;
  }

  stopAll() {
    for (const p of this.procs) { try { p.kill('SIGKILL'); } catch (_) { /* egal */ } }
    this.procs.clear();
    if (this.server) { this.server.close(); this.server = null; }
  }
}

/**
 * Anfang und Ende einer Datei (je bis zu 512 KB) für die Codec-Erkennung ohne FFmpeg (TranscodePlan.sniff):
 * lokale Pfade direkt, http(s) (NAS-Brücke, Medienserver im Heimnetz) über Range-Anfragen.
 */
async function readHeadTail(src, n = 512 * 1024) {
  if (/^https?:/i.test(src)) {
    const get = (range) => new Promise((resolve) => {
      const lib = src.startsWith('https:') ? https : http;
      const req = lib.get(src, { headers: { Range: range, 'User-Agent': 'FluxPlayer' } }, (res) => {
        if (res.statusCode !== 206 && res.statusCode !== 200) { res.resume(); resolve(null); return; }
        const parts = [];
        let got = 0;
        res.on('data', (d) => { parts.push(d); got += d.length; if (got >= n) { req.destroy(); resolve(Buffer.concat(parts).subarray(0, n)); } });
        res.on('end', () => resolve(Buffer.concat(parts).subarray(0, n)));
        res.on('error', () => resolve(parts.length ? Buffer.concat(parts) : null));
        // ohne Range-Unterstützung nur den Anfang (für das Ende müsste alles geladen werden)
        if (res.statusCode === 200 && range.startsWith('bytes=-')) { req.destroy(); resolve(null); }
      });
      req.on('error', () => resolve(null));
      req.setTimeout(8000, () => { req.destroy(); resolve(null); });
    });
    const head = await get('bytes=0-' + (n - 1));
    const tail = head && head.length >= n ? await get('bytes=-' + n) : null;
    return [head, tail].filter(Boolean);
  }
  const fd = await fs.promises.open(src, 'r');
  try {
    const { size } = await fd.stat();
    const head = Buffer.alloc(Math.min(n, size));
    await fd.read(head, 0, head.length, 0);
    if (size <= n) return [head];
    const tail = Buffer.alloc(Math.min(n, size - n));
    await fd.read(tail, 0, tail.length, size - tail.length);
    return [head, tail];
  } finally { await fd.close(); }
}

/** Kleine JSON-Antwort laden (Liste der Builds). */
function fetchJson(url, depth = 0) {
  return new Promise((resolve, reject) => {
    if (depth > 4) { reject(new Error('Zu viele Weiterleitungen')); return; }
    const lib = url.startsWith('https:') ? https : http;
    const req = lib.get(url, { headers: { 'User-Agent': 'FluxPlayer', Accept: 'application/vnd.github+json' } }, (res) => {
      if ([301, 302, 303, 307, 308].includes(res.statusCode) && res.headers.location) { res.resume(); resolve(fetchJson(new URL(res.headers.location, url).toString(), depth + 1)); return; }
      if (res.statusCode !== 200) { res.resume(); reject(new Error('HTTP ' + res.statusCode)); return; }
      let body = '';
      res.setEncoding('utf8');
      res.on('data', (d) => { if (body.length < 4 << 20) body += d; });
      res.on('end', () => { try { resolve(JSON.parse(body)); } catch (e) { reject(e); } });
      res.on('error', reject);
    });
    req.on('error', reject);
    req.setTimeout(20000, () => req.destroy(new Error('Zeitüberschreitung')));
  });
}

/** HTTPS-Download mit Weiterleitungen und Fortschritt. */
function fetchFile(url, dest, progress, depth = 0) {
  return new Promise((resolve, reject) => {
    if (depth > 6) { reject(new Error('Zu viele Weiterleitungen')); return; }
    const lib = url.startsWith('https:') ? https : http;
    const req = lib.get(url, { headers: { 'User-Agent': 'FluxPlayer' } }, (res) => {
      if ([301, 302, 303, 307, 308].includes(res.statusCode) && res.headers.location) {
        res.resume();
        resolve(fetchFile(new URL(res.headers.location, url).toString(), dest, progress, depth + 1));
        return;
      }
      if (res.statusCode !== 200) { res.resume(); reject(new Error('Download fehlgeschlagen (HTTP ' + res.statusCode + ')')); return; }
      const total = Number(res.headers['content-length']) || 0;
      let got = 0;
      const out = fs.createWriteStream(dest);
      res.on('data', (d) => { got += d.length; if (total) progress(got / total); });
      res.pipe(out);
      out.on('finish', () => out.close(() => resolve(dest)));
      out.on('error', reject);
      res.on('error', reject);
    });
    req.on('error', reject);
    req.setTimeout(60000, () => req.destroy(new Error('Zeitüberschreitung beim Download')));
  });
}

module.exports = { MediaTool, locate, pickAsset, parseProbe, streamArgs, fetchFile, readHeadTail, run, fieldParity, parseIdet, interlaceVerdict, mayBeInterlaced, ENCODERS, DOWNLOAD_URL };
