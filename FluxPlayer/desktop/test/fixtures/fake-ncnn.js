#!/usr/bin/env node
'use strict';
// Ersatz für realesrgan-/realcugan-ncnn-vulkan in Tests: gleiche Kommandozeile (Ordner rein, Ordner raus),
// rechnet mit FFmpeg (nächster Nachbar) hoch. Prüft die Argumente streng wie das echte Programm.
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');
const a = process.argv.slice(2);
const opt = {};
for (let i = 0; i < a.length; i += 2) {
  if (a[i] === '-x' || a[i] === '-v') { opt[a[i].slice(1)] = true; i--; continue; } // Schalter ohne Wert (TTA, ausführlich)
  if (!/^-[ionsmfgtjc]$/.test(a[i]) || a[i + 1] === undefined) { process.stderr.write('unbekannte Option ' + a[i] + '\n'); process.exit(2); }
  opt[a[i].slice(1)] = a[i + 1];
}
const log = process.env.FAKE_NCNN_LOG;
if (log) fs.appendFileSync(log, JSON.stringify({ args: a, cwd: process.cwd() }) + '\n');
if (process.env.FAKE_NCNN_FAIL) { process.stderr.write('vkCreateInstance failed -9\n'); process.exit(255); }
// ab dem n-ten Aufruf scheitern (z. B. Treiber-Reset der Grafikkarte); mit FAKE_NCNN_FAIL_ONCE nur ein einziges Mal
if (process.env.FAKE_NCNN_FAIL_FROM && log) {
  const calls = fs.readFileSync(log, 'utf8').trim().split('\n').length;
  const once = process.env.FAKE_NCNN_FAIL_ONCE;
  if (calls >= +process.env.FAKE_NCNN_FAIL_FROM && !(once && fs.existsSync(once))) {
    if (once) fs.writeFileSync(once, '1');
    process.stderr.write('vkQueueSubmit failed -4 (device lost)\n');
    process.exit(255);
  }
}
const scale = +opt.s;
if (![2, 3, 4].includes(scale) || opt.f !== 'png' || !opt.m || !fs.existsSync(opt.i) || !fs.existsSync(opt.o)) { process.stderr.write('falsche Argumente\n'); process.exit(3); }
const ffmpeg = process.env.FLUX_FFMPEG || 'ffmpeg';
const files = fs.readdirSync(opt.i).filter((f) => f.endsWith('.png')).sort();
const delay = +(process.env.FAKE_NCNN_DELAY_MS || 0);
for (const f of files) {
  execFileSync(ffmpeg, ['-hide_banner', '-loglevel', 'error', '-y', '-i', path.join(opt.i, f), '-vf', `scale=iw*${scale}:ih*${scale}:flags=neighbor`, path.join(opt.o, f.replace(/\.[^.]+$/, '.png'))]);
  if (delay) Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, delay);
}
