#!/usr/bin/env node
'use strict';
// Ersatz für yt-dlp in Tests: gleiche Kommandozeile wie FluxPlayer sie nutzt, „lädt“ die Datei aus FAKE_YTDLP_SOURCE
// (mit FFmpeg nach MKV kopiert), meldet Titel, Fortschritt und Zielpfad wie yt-dlp mit --print/--progress-template.
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');
const a = process.argv.slice(2);
const val = (k) => { const i = a.indexOf(k); return i >= 0 ? a[i + 1] : null; };
const all = (k) => a.map((x, i) => (x === k ? a[i + 1] : null)).filter((x) => x !== null);
const log = process.env.FAKE_YTDLP_LOG;
if (log) fs.appendFileSync(log, JSON.stringify(a) + '\n');
if (process.env.FAKE_YTDLP_FAIL) { process.stderr.write('ERROR: [youtube] abc: Video unavailable\n'); process.exit(1); }
const out = val('-o');
const url = a[a.length - 1];
const ff = val('--ffmpeg-location');
if (!out || !/%\(ext\)s/.test(out) || !ff || !/^https?:/.test(url) || !a.includes('--no-playlist') || val('--merge-output-format') !== 'mkv') { process.stderr.write('falsche Argumente\n'); process.exit(2); }
const prints = all('--print');
const title = process.env.FAKE_YTDLP_TITLE || 'Testvideo';
const say = (when, fields) => { for (const p of prints) if (p.startsWith(when + ':')) process.stdout.write(p.slice(when.length + 1).replace(/%\((\w+)\)s/g, (_, k) => fields[k]) + '\n'); };
say('before_dl', { title });
const tpl = val('--progress-template').replace(/^download:/, '');
for (const [d, t] of [[0, 1000], [500, 1000], [1000, 1000], [0, 400], [400, 400]]) process.stdout.write(tpl.replace(/%\(progress\.downloaded_bytes\)s/, d).replace(/%\([^)]*total_bytes[^)]*\)s/, t) + '\n');
const file = out.replace('%(ext)s', 'mkv');
execFileSync(path.join(ff, 'ffmpeg'), ['-hide_banner', '-loglevel', 'error', '-y', '-i', process.env.FAKE_YTDLP_SOURCE, '-c', 'copy', file]);
say('after_move', { filepath: file });
