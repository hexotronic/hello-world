'use strict';
// Hilfsprozess für den Absturz-Test: wandelt eine Datei mit Zwischenstand in <dataDir> um und meldet den Fortschritt
// zeilenweise (JSON). Der Test beendet diesen Prozess hart (SIGKILL) – wie ein abgestürzter FluxPlayer.
// Aufruf: node convert-worker.js <dataDir> <datei> <vorgabe> [encoder]
const C = require('../../src/main/convert');
const { MediaTool, locate } = require('../../src/main/media/ffmpeg');

const [dataDir, file, preset, enc] = process.argv.slice(2);
const loc = locate(null);
const tool = new MediaTool(null);
const conv = new C.Converter({
  ffmpeg: loc.ffmpeg,
  ffprobe: loc.ffprobe,
  probe: (f) => tool.probe(f, { deinterlace: false }),
  encoder: async (codec) => enc || C.SW[codec]
}, dataDir);
conv.on('update', (l) => process.stdout.write(JSON.stringify(l.map((j) => ({ id: j.id, state: j.state, progress: j.progress }))) + '\n'));
conv.add([file], { preset, quality: 'high', targetMB: 2 });
