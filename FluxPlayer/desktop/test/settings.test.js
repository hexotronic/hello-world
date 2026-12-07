'use strict';
// Einstellungsdatei: Standardwerte und einmalige Umstellungen alter Dateien
const { test } = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { Settings, DEFAULTS } = require('../src/main/settings');

test('Mausrad zoomt: neu und nach Umstellung alter Einstellungen', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-settings-'));
  try {
    assert.equal(DEFAULTS.wheelAction, 'zoom');
    // neue Installation
    assert.equal(new Settings(path.join(dir, 'neu.json')).get('wheelAction'), 'zoom');
    // alte Datei mit dem früheren Standard „Lautstärke“ -> einmal auf Zoom
    const old = path.join(dir, 'alt.json');
    fs.writeFileSync(old, JSON.stringify({ wheelAction: 'volume', volume: 0.7 }));
    const s = new Settings(old);
    assert.equal(s.get('wheelAction'), 'zoom');
    assert.equal(s.get('volume'), 0.7);
    assert.deepStrictEqual(s.get('migrations'), ['wheel-zoom']);
    // wer danach bewusst „Lautstärke“ wählt, behält es
    s.set({ wheelAction: 'volume' });
    s.flush();
    assert.equal(new Settings(old).get('wheelAction'), 'volume');
    // „Spulen“ bleibt unangetastet
    const seek = path.join(dir, 'spulen.json');
    fs.writeFileSync(seek, JSON.stringify({ wheelAction: 'seek' }));
    assert.equal(new Settings(seek).get('wheelAction'), 'seek');
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
