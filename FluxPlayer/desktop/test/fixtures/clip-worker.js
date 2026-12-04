'use strict';
// Hilfsprozess für den Absturz-Test: speichert einen Ausschnitt mit Merkdatei; der Test beendet ihn hart (SIGKILL).
// Aufruf: node clip-worker.js <ffmpeg> <merkdatei> <quelle> <ziel> <format>
const { ClipExporter } = require('../../src/main/clip-export');
const [ff, state, file, out, format] = process.argv.slice(2);
const ex = new ClipExporter(state);
ex.run(ff, { file, start: 0, end: 8, format, gifWidth: 1280, gifFps: 30 }, out, (f) => process.stdout.write(JSON.stringify({ f }) + '\n'))
  .then(() => process.stdout.write('{"done":true}\n'), (e) => process.stdout.write(JSON.stringify({ error: e.message }) + '\n'));
