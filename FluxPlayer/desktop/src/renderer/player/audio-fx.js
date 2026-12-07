'use strict';
// Ton-Bausteine: „Dialog verstärken“ (WebAudio) und Ton-Versatz je Ausgabegerät (z. B. Bluetooth-Kopfhörer).
(function (root) {
  /**
   * Stufen für „Dialog verstärken“. Die Mitte (was links und rechts gleich ist – dort liegen fast immer die Stimmen)
   * wird im Sprachbereich angehoben, die Seiten (Musik, Effekte, Raumhall) abgesenkt. 5.1-Ton wird dafür auf Stereo
   * heruntergemischt (Center-Kanal -> Mitte).
   */
  const DIALOG = {
    off: { label: 'Aus' },
    light: { label: 'Leicht', low: 4, high: 2.5, side: 0.8, makeup: 0.86 },
    strong: { label: 'Stark', low: 8, high: 4, side: 0.55, makeup: 0.72 }
  };
  const DIALOG_IDS = Object.keys(DIALOG);
  const dialogLevel = (id) => (DIALOG[id] && id !== 'off' ? DIALOG[id] : null);

  /**
   * Dialog-Stufe als WebAudio-Knoten: input -> output. set(id) schaltet weich um; „off“ ist durchlässig (alle Kanäle,
   * auch 5.1, unverändert).
   */
  function createDialogStage(ctx) {
    const input = ctx.createGain();
    const output = ctx.createGain();
    const dry = ctx.createGain();
    const wet = ctx.createGain();
    input.connect(dry).connect(output);
    // Nass-Zweig: auf Stereo heruntermischen, in Mitte/Seite zerlegen
    const down = ctx.createGain();
    down.channelCount = 2; down.channelCountMode = 'explicit'; down.channelInterpretation = 'speakers';
    const splitter = ctx.createChannelSplitter(2);
    input.connect(down).connect(splitter);
    const mid = ctx.createGain(); mid.gain.value = 0.5;
    splitter.connect(mid, 0); splitter.connect(mid, 1);
    const sideL = ctx.createGain(); sideL.gain.value = 0.5;
    const sideR = ctx.createGain(); sideR.gain.value = -0.5;
    const side = ctx.createGain();
    splitter.connect(sideL, 0); splitter.connect(sideR, 1);
    sideL.connect(side); sideR.connect(side);
    // Sprachbereich der Mitte anheben (Grundton/Verständlichkeit + Konsonanten)
    const pLow = ctx.createBiquadFilter(); pLow.type = 'peaking'; pLow.frequency.value = 1500; pLow.Q.value = 0.7; pLow.gain.value = 0;
    const pHigh = ctx.createBiquadFilter(); pHigh.type = 'peaking'; pHigh.frequency.value = 3500; pHigh.Q.value = 1.2; pHigh.gain.value = 0;
    mid.connect(pLow).connect(pHigh);
    const inv = ctx.createGain(); inv.gain.value = -1;
    const merge = ctx.createChannelMerger(2);
    pHigh.connect(merge, 0, 0); pHigh.connect(merge, 0, 1); // L = M + S, R = M − S
    side.connect(merge, 0, 0); side.connect(inv).connect(merge, 0, 1);
    merge.connect(wet).connect(output);
    wet.gain.value = 0;
    let current = 'off';
    function set(id, smooth = 0.04) {
      const lv = dialogLevel(id);
      current = lv ? id : 'off';
      const t = ctx.currentTime;
      const to = (param, v) => { if (smooth > 0) param.setTargetAtTime(v, t, smooth); else param.value = v; };
      to(dry.gain, lv ? 0 : 1);
      to(wet.gain, lv ? lv.makeup : 0);
      to(pLow.gain, lv ? lv.low : 0);
      to(pHigh.gain, lv ? lv.high : 0);
      to(side.gain, lv ? lv.side : 1);
    }
    return { input, output, set, get level() { return current; } };
  }

  // ------------------------------------------------------------------ Ton-Versatz je Ausgabegerät
  /** Gerätename ohne „Standard - “/„Kommunikation - “ (so meldet Chromium das Standardgerät) */
  function deviceKey(label) {
    const s = String(label || '').replace(/^(standard|default|kommunikation|communications)\s*-\s*/i, '').trim();
    return s.slice(0, 120);
  }
  /** Sieht nach Bluetooth aus? (für den Hinweis „Bild verzögern“) */
  function isBluetooth(label) {
    return /bluetooth|airpods|buds|wh-1000|wf-1000|headset|hands-?free|a2dp|le audio|jbl|bose|beats|sony wh|freebuds|galaxy buds/i.test(String(label || ''));
  }
  /** Versatz (ms) für dieses Gerät: eigener Wert, sonst der allgemeine */
  function delayFor(map, key, fallback) {
    if (key && map && Object.prototype.hasOwnProperty.call(map, key)) return clampDelay(map[key]);
    return clampDelay(fallback);
  }
  const DELAY_MIN = -1000; const DELAY_MAX = 1000;
  function clampDelay(v) {
    const n = Math.round(Number(v) || 0);
    return Math.max(DELAY_MIN, Math.min(DELAY_MAX, n));
  }
  /**
   * Versatz auf Ton und Bild verteilen: positiv = Ton später (Ton verzögern), negativ = Ton früher – geht nur, indem
   * das Bild um denselben Betrag verzögert wird (Bluetooth-Kopfhörer). Sekunden.
   */
  function split(ms) {
    const v = clampDelay(ms);
    return { audio: Math.max(0, v) / 1000, video: Math.max(0, -v) / 1000 };
  }
  /** Gerätewerte bearbeiten: setzen oder (null) entfernen; höchstens 30 Geräte */
  function withDelay(map, key, ms) {
    const out = { ...(map || {}) };
    if (!key) return out;
    delete out[key];
    if (ms !== null && ms !== undefined) out[key] = clampDelay(ms);
    const keys = Object.keys(out);
    while (keys.length > 30) delete out[keys.shift()];
    return out;
  }

  const api = { DIALOG, DIALOG_IDS, dialogLevel, createDialogStage, deviceKey, isBluetooth, delayFor, clampDelay, split, withDelay, DELAY_MIN, DELAY_MAX };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.AudioFx = api;
})(typeof self !== 'undefined' ? self : this);
