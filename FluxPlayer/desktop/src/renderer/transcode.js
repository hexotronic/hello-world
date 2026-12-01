'use strict';
// Kompatibilitätsmodus (AVI, WMV, FLV, TS, MPEG, AC3/DTS …): FFmpeg liefert fragmentiertes MP4 ab einer Stelle,
// hier wird es über MediaSource ins <video> gespeist. Dauer und Position stimmen (Spulen startet FFmpeg neu ab der
// Zielstelle), Frame-Generierung, Upscaler und Zoom arbeiten wie bei jeder anderen Datei.

class TranscodeStream {
  constructor(video, url, info, plan, onError) {
    this.video = video;
    this.url = url;
    this.info = info;
    this.plan = plan;
    this.onError = onError || (() => {});
    this.gen = 0;
    this.ctl = null;
    this.ms = null;
    this.sb = null;
    this.ended = false;
    this.onSeeking = () => { const t = this.video.currentTime; if (!this.isBuffered(t)) this.load(t); };
  }

  async start(at = 0) {
    this.ms = new MediaSource();
    this.objUrl = URL.createObjectURL(this.ms);
    this.video.src = this.objUrl;
    await new Promise((resolve) => this.ms.addEventListener('sourceopen', resolve, { once: true }));
    if (this.info.duration > 0) this.ms.duration = this.info.duration;
    this.sb = this.ms.addSourceBuffer(this.plan.mime);
    this.video.addEventListener('seeking', this.onSeeking);
    this.load(at);
  }

  isBuffered(t) {
    const b = this.sb ? this.sb.buffered : null;
    if (!b) return false;
    for (let i = 0; i < b.length; i++) if (t >= b.start(i) - 0.05 && t < b.end(i) - 0.3) return true;
    return this.ended && b.length && t >= b.end(b.length - 1) - 0.3 && t <= b.end(b.length - 1) + 0.5;
  }

  /** Vorrat ab der aktuellen Position in Sekunden. */
  ahead() {
    const b = this.sb.buffered;
    const t = this.video.currentTime;
    for (let i = 0; i < b.length; i++) if (t >= b.start(i) - 0.5 && t <= b.end(i)) return b.end(i) - t;
    return 0;
  }

  idle() {
    if (!this.sb || !this.sb.updating) return Promise.resolve();
    return new Promise((resolve) => this.sb.addEventListener('updateend', resolve, { once: true }));
  }

  async remove(a, b) {
    if (!this.sb || b <= a || this.ms.readyState === 'closed') return;
    await this.idle();
    try { this.sb.remove(a, b); await this.idle(); } catch (_) { /* egal */ }
  }

  async append(chunk) {
    for (let attempt = 0; attempt < 3; attempt++) {
      await this.idle();
      try {
        this.sb.appendBuffer(chunk);
        await this.idle();
        return true;
      } catch (e) {
        if (e.name !== 'QuotaExceededError') throw e;
        // Speicher voll: alles weit hinter der Position verwerfen
        await this.remove(0, Math.max(0, this.video.currentTime - 5));
      }
    }
    return false;
  }

  /** Ab Sekunde t neu laden (Start oder Spulen in einen noch nicht geladenen Bereich). */
  async load(t) {
    const gen = ++this.gen;
    if (this.ctl) this.ctl.abort();
    const ctl = this.ctl = new AbortController();
    this.ended = false;
    await this.idle();
    if (gen !== this.gen || !this.sb) return;
    if (this.ms.readyState === 'open') { try { this.sb.abort(); } catch (_) { /* egal */ } }
    await this.remove(0, Infinity);
    if (gen !== this.gen) return;
    let res;
    try {
      res = await fetch(this.url + '?t=' + Math.max(0, t).toFixed(3), { signal: ctl.signal });
    } catch (e) {
      if (gen === this.gen && e.name !== 'AbortError') this.onError('Umwandlung nicht erreichbar: ' + e.message);
      return;
    }
    if (!res.ok) {
      const msg = await res.text().catch(() => '');
      if (gen === this.gen) this.onError('FFmpeg kann die Datei nicht umwandeln: ' + (msg.split('\n').pop() || res.status));
      return;
    }
    const start = Number(res.headers.get('X-Start-Time'));
    this.sb.timestampOffset = Number.isFinite(start) ? start : t;
    const reader = res.body.getReader();
    let done = false;
    try {
      while (gen === this.gen) {
        // Rückstau: höchstens ~45 s vorauslesen (FFmpeg wartet dann von selbst)
        while (gen === this.gen && this.ahead() > 45 && !this.video.paused) await new Promise((r) => setTimeout(r, 300));
        while (gen === this.gen && this.ahead() > 90) await new Promise((r) => setTimeout(r, 500));
        const r = await reader.read();
        if (r.done) { done = true; break; }
        if (gen !== this.gen) break;
        await this.append(r.value);
        // Gesehenes freigeben
        const ct = this.video.currentTime;
        const b = this.sb.buffered;
        if (b.length && ct - b.start(0) > 60) await this.remove(0, ct - 20);
      }
    } catch (e) {
      if (gen === this.gen && e.name !== 'AbortError') this.onError('Wiedergabe der umgewandelten Datei fehlgeschlagen: ' + e.message);
      return;
    }
    if (done && gen === this.gen) {
      this.ended = true;
      await this.idle();
      if (this.ms.readyState === 'open') { try { this.ms.endOfStream(); } catch (_) { /* egal */ } }
    }
  }

  destroy() {
    this.gen++;
    if (this.ctl) this.ctl.abort();
    this.video.removeEventListener('seeking', this.onSeeking);
    if (this.objUrl) URL.revokeObjectURL(this.objUrl);
    this.sb = null;
  }
}

if (typeof module !== 'undefined' && module.exports) module.exports = { TranscodeStream };
