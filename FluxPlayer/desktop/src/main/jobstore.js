'use strict';
// Zwischenstand langer Aufträge (Umwandeln, Video verbessern) auf der Platte: JSON sicher schreiben (erst eine
// Hilfsdatei, dann umbenennen – nach einem Absturz liegt immer eine vollständige Fassung da) und Helfer-Programme
// eines abgestürzten FluxPlayer beenden, die noch weiterlaufen (unter Windows sterben Kindprozesse nicht mit).
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

function readJson(file) {
  try { return JSON.parse(fs.readFileSync(file, 'utf8')); } catch (_) { return null; }
}

function writeJson(file, data) {
  try {
    fs.mkdirSync(path.dirname(file), { recursive: true });
    const tmp = file + '.tmp';
    fs.writeFileSync(tmp, JSON.stringify(data));
    fs.renameSync(tmp, file);
    return true;
  } catch (_) { return false; }
}

/** Programme, die FluxPlayer für lange Aufträge startet (Windows: nur diese werden beendet) */
const HELPERS = ['ffmpeg.exe', 'ffprobe.exe', 'realesrgan-ncnn-vulkan.exe', 'realcugan-ncnn-vulkan.exe', 'yt-dlp.exe'];

function alive(pid) {
  try { process.kill(pid, 0); return true; } catch (e) { return e.code === 'EPERM'; }
}

/** Gehört der Prozess zu uns? Windows: Programmname; sonst: Kommandozeile enthält den Arbeitsordner */
function belongs(pid, marker) {
  try {
    if (process.platform === 'win32') {
      const out = execFileSync('tasklist', ['/FI', `PID eq ${pid}`, '/FO', 'CSV', '/NH'], { windowsHide: true, timeout: 5000 }).toString();
      const m = /^"([^"]+)"/.exec(out.trim());
      return !!m && HELPERS.includes(m[1].toLowerCase());
    }
    if (!marker) return false;
    let cmd = '';
    try {
      cmd = fs.readFileSync(`/proc/${pid}/cmdline`, 'utf8').replace(/\0/g, ' ');
      // läuft im Arbeitsordner (FFmpeg bekommt relative Pfade)?
      try { if (path.resolve(fs.readlinkSync(`/proc/${pid}/cwd`)) === path.resolve(marker)) return true; } catch (_) { /* egal */ }
    } catch (_) {
      cmd = execFileSync('ps', ['-o', 'command=', '-p', String(pid)], { timeout: 5000 }).toString();
    }
    return cmd.includes(marker);
  } catch (_) { return false; }
}

/** Noch laufende Helfer eines früheren Laufs beenden (pids aus dem Zwischenstand); liefert die Anzahl */
function killOrphans(pids, marker) {
  let n = 0;
  for (const pid of Array.isArray(pids) ? pids : []) {
    if (!(pid > 0) || pid === process.pid || !alive(pid) || !belongs(pid, marker)) continue;
    try { process.kill(pid, 'SIGKILL'); n++; } catch (_) { /* schon weg */ }
  }
  return n;
}

module.exports = { readJson, writeJson, killOrphans, alive };
