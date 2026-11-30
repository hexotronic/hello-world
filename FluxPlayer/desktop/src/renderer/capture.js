'use strict';
/* global MirrorProtocol, cap */
// Unsichtbares Aufnahmefenster: ganzer Bildschirm (auch außerhalb von FluxPlayer) -> WebCodecs -> FluxLink-Stream.
const MP = MirrorProtocol;
const q = new URLSearchParams(location.search);
const st = MP.streamSettings(JSON.parse(q.get('st') || '{}'));
const title = q.get('title') || 'Bildschirm';

(async () => {
  try {
    const stream = await navigator.mediaDevices.getDisplayMedia({
      video: { frameRate: { ideal: st.fps, max: st.fps } },
      audio: q.get('audio') === '1' && st.sendAudio
    });
    const track = stream.getVideoTracks()[0];
    try { track.contentHint = 'detail'; } catch (_) { /* egal */ }
    const reader = new MediaStreamTrackProcessor({ track }).readable.getReader();
    const first = (await reader.read()).value;
    const srcW = first.displayWidth;
    const srcH = first.displayHeight;
    let cfg = await MP.pickEncoderConfig(srcW, srcH, st);
    const off = new OffscreenCanvas(cfg.width, cfg.height);
    const ctx = off.getContext('2d', { alpha: false });
    const stats = { enc: new MP.RateMeter(), bytes: new MP.RateMeter(), keyframes: 0, skipped: 0 };
    const enc = new VideoEncoder({
      output: (chunk) => {
        const data = new Uint8Array(chunk.byteLength);
        chunk.copyTo(data);
        const now = performance.now();
        stats.enc.add(now);
        stats.bytes.add(now, data.length);
        if (chunk.type === 'key') stats.keyframes++;
        cap.video(chunk.timestamp, chunk.type === 'key', data);
      },
      error: (e) => cap.error('Encoder: ' + e.message)
    });
    enc.configure(cfg);
    const gov = new MP.BitrateGovernor(cfg.bitrate, Math.min(2_000_000, cfg.bitrate));

    // Ton des PCs (Windows: alles, was gerade zu hören ist)
    let audio = null;
    const at = stream.getAudioTracks()[0];
    if (at) {
      try {
        const ac = new AudioContext({ sampleRate: 48000 });
        await ac.audioWorklet.addModule('player/mirror-tap.js');
        const src = ac.createMediaStreamSource(new MediaStream([at]));
        const tap = new AudioWorkletNode(ac, 'mirror-tap', { numberOfInputs: 1, numberOfOutputs: 1, outputChannelCount: [2] });
        const mute = ac.createGain();
        mute.gain.value = 0; // nicht noch einmal abspielen (Echo)
        src.connect(tap).connect(mute).connect(ac.destination);
        tap.port.onmessage = (e) => {
          const f = e.data.pcm;
          const pcm = new Int16Array(f.length);
          for (let i = 0; i < f.length; i++) pcm[i] = Math.max(-32768, Math.min(32767, Math.round(f[i] * 32767)));
          const dur = (f.length / 2 / ac.sampleRate) * 1000;
          cap.audio(Math.round((performance.now() - dur) * 1000), new Uint8Array(pcm.buffer));
        };
        audio = { rate: ac.sampleRate, channels: 2, format: 's16le' };
      } catch (e) { console.warn('Ton-Aufnahme nicht möglich', e); }
    }

    const sendConfig = () => cap.config({ video: { codec: cfg.codec.startsWith('avc') ? 'avc' : 'vp8', width: cfg.width, height: cfg.height, fps: st.fps, bitrate: cfg.bitrate }, audio, title });
    sendConfig();
    cap.ready({ width: cfg.width, height: cfg.height, srcW, srcH, codec: cfg.codec });

    let needKey = true;
    let lastKey = 0;
    let lastEnc = 0;
    let lastDraw = 0;
    const minGap = 1000 / st.fps - 2;
    const encodeCanvas = (now) => {
      if (enc.state !== 'configured') return;
      if (enc.encodeQueueSize > 2) { stats.skipped++; return; } // Encoder überlastet -> Bild auslassen
      const vf = new VideoFrame(off, { timestamp: Math.round(now * 1000) });
      const key = needKey || now - lastKey > st.keyframeSec * 1000;
      if (key) { lastKey = now; needKey = false; }
      enc.encode(vf, { keyFrame: key });
      vf.close();
      lastEnc = now;
    };
    const draw = (frame) => {
      const now = performance.now();
      if (now - lastDraw >= minGap || needKey) {
        lastDraw = now;
        ctx.drawImage(frame, 0, 0, cfg.width, cfg.height);
        frame.close();
        encodeCanvas(now);
      } else {
        frame.close();
      }
    };
    draw(first);
    // Standbild (nichts bewegt sich): trotzdem regelmäßig senden; Schlüsselbild-Anfragen sofort bedienen
    let tick = 0;
    setInterval(() => {
      const now = performance.now();
      if ((needKey && now - lastEnc > 80) || now - lastEnc > 1000) encodeCanvas(now);
      if (++tick % 5 === 0) cap.stats({ fps: stats.enc.rate(now), bitrate: stats.bytes.rate(now) * 8, target: cfg.bitrate, keyframes: stats.keyframes, skipped: stats.skipped, width: cfg.width, height: cfg.height, codec: cfg.codec });
    }, 100);
    cap.on('capture:need-key', () => { needKey = true; });
    cap.on('capture:backlog', (bytes) => {
      if (!st.adaptive || enc.state !== 'configured') return;
      const rate = gov.update(bytes, performance.now());
      if (rate) {
        cfg = { ...cfg, bitrate: rate };
        try { enc.configure(cfg); needKey = true; } catch (_) { /* nächstes Mal */ }
      }
    });
    track.addEventListener('ended', () => cap.error('Die Bildschirm-Aufnahme wurde beendet.'));
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      draw(value);
    }
  } catch (e) {
    cap.error(e && e.message ? e.message : String(e));
  }
})();
