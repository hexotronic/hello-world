'use strict';
// Hilfsprozess für den Absturz-Test: verbessert eine Datei mit Zwischenstand in <dataDir> und meldet den Fortschritt
// zeilenweise (JSON). Der Test beendet diesen Prozess hart (SIGKILL) – wie ein abgestürzter FluxPlayer.
// Aufruf: node enhance-worker.js <dataDir> <datei> <ausgabeordner> <blockgröße>
const { Enhancer } = require('../../src/main/media/enhance');
const { MediaTool } = require('../../src/main/media/ffmpeg');

const [dataDir, file, outDir, chunk] = process.argv.slice(2);
const en = new Enhancer(new MediaTool(dataDir), dataDir, outDir);
en.on('progress', (v) => process.stdout.write(JSON.stringify({ id: v.id, segments: v.segments, done: v.done, finished: v.finished, error: v.error }) + '\n'));
en.start(file, { preset: 'fast', targetHeight: 240, chunk: +chunk }).catch((e) => { process.stdout.write(JSON.stringify({ error: e.message }) + '\n'); });
