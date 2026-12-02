'use strict';
// Vorschau von „Video verbessern“: spielt die schon fertig berechneten Abschnitte, während der Rest noch rechnet.
// Video: fertige Abschnitte (fragmentiertes MP4) der Reihe nach, Ton: durchgehende AAC-Spur aus dem Original.
// Beides über MediaSource; vorne wird nachgeladen, hinten freigegeben. Spulen geht im schon berechneten Teil –
// ist der nächste Abschnitt noch nicht fertig, hält das Bild an und läuft weiter, sobald er da ist.

class EnhanceStream {
  /** api: flux.enhance (segment, audio), onError(text), onNote(text) */
  constructor(video, job, api, onError, onNote) {
    this.video = video;
    this.job = job;
    this.api = api;
    this.onError = onError || (() => {});
    this.onNote = onNote || (() => {});
    this.nextSeg = 0;
    this.audioEnd = 0;
    this.gen = 0;
    this.busy = false;
    this.started = false; // erst nachladen, wenn Video- und Tonspur angelegt sind (danach lässt MediaSource keine neue zu)
    this.timer = null;
    this.onSeeking = () => this.seeked();
    this.onWaiting = () => { if (!this.job.finished && this.video.currentTime >= this.job.ready - 0.5) this.onNote('Wird noch berechnet – geht gleich weiter'); };
  }

  get plan() { return this.job.plan; }
  get start0() { return this.plan.startAt || 0; }
  /** Zeit des Abschnitts i (alle Abschnitte gleich lang bis auf den letzten) */
  segTime(i) { return this.start0 + (this.plan.videoOffset || 0) + i * this.plan.chunk / this.plan.fps; }

  /** neuer Stand vom Hauptprozess */
  update(job) {
    this.job = job;
    this.pump();
  }

  async start(at) {
    this.ms = new MediaSource();
    this.objUrl = URL.createObjectURL(this.ms);
    this.video.src = this.objUrl;
    await new Promise((resolve) => this.ms.addEventListener('sourceopen', resolve, { once: true }));
    const p = this.plan;
    this.ms.duration = p.endAt > 0 ? p.endAt : p.duration > 0 ? p.duration : this.start0 + p.frames / p.fps;
    this.vsb = this.ms.addSourceBuffer('video/mp4; codecs="avc1.640033"');
    const t = Math.max(this.start0, Math.min(at || 0, this.job.ready - 0.5));
    const a = await this.api.audio(this.job.id, t, t + 10, true);
    if (a && !a.none && a.data && a.data.length) {
      this.asb = this.ms.addSourceBuffer('audio/mp4; codecs="mp4a.40.2"');
      await this.append(this.asb, a.data, 0);
      this.audioEnd = a.end;
    }
    this.nextSeg = Math.max(0, Math.floor((t - this.segTime(0)) * p.fps / p.chunk + 1e-6));
    this.video.addEventListener('seeking', this.onSeeking);
    this.video.addEventListener('waiting', this.onWaiting);
    this.started = true;
    this.timer = setInterval(() => this.pump(), 250);
    this.onPlay = () => { if (this.autoPaused) this.autoPaused = false; };
    this.video.addEventListener('play', this.onPlay);
    await this.pump();
    if (t > this.start0 + 0.05) this.video.currentTime = t;
  }

  idle(sb) {
    if (!sb || !sb.updating) return Promise.resolve();
    return new Promise((resolve) => sb.addEventListener('updateend', resolve, { once: true }));
  }

  async append(sb, data, offset) {
    await this.idle(sb);
    sb.timestampOffset = offset;
    for (let attempt = 0; attempt < 3; attempt++) {
      try {
        sb.appendBuffer(data);
        await this.idle(sb);
        return;
      } catch (e) {
        if (e.name !== 'QuotaExceededError') throw e;
        await this.evict(5); // Speicher voll: hinten mehr freigeben
      }
    }
  }

  ahead(sb, t) {
    if (!sb) return Infinity;
    const b = sb.buffered;
    for (let i = 0; i < b.length; i++) if (t >= b.start(i) - 0.3 && t <= b.end(i)) return b.end(i) - t;
    return 0;
  }

  async evict(keep = 15) {
    const t = this.video.currentTime;
    for (const sb of [this.vsb, this.asb]) {
      if (!sb || !sb.buffered.length || t - sb.buffered.start(0) < keep + 5) continue;
      await this.idle(sb);
      try { sb.remove(0, t - keep); await this.idle(sb); } catch (_) { /* egal */ }
    }
  }

  async pump() {
    if (!this.started || this.busy || !this.vsb || this.ms.readyState !== 'open') return;
    this.busy = true;
    const gen = this.gen;
    try {
      const t = this.video.currentTime;
      // Video: bis 20 s voraus, soweit schon berechnet
      while (gen === this.gen && this.ahead(this.vsb, t) < 20 && this.nextSeg < this.job.segments) {
        const sg = await this.api.segment(this.job.id, this.nextSeg);
        if (!sg || gen !== this.gen) break;
        await this.append(this.vsb, sg.data, sg.start);
        this.nextSeg++;
      }
      // Ton: bis 30 s voraus
      if (gen === this.gen && this.asb && this.audioEnd < this.ms.duration - 0.05 && this.ahead(this.asb, t) < 30) {
        const r = await this.api.audio(this.job.id, this.audioEnd, this.audioEnd + 10, false);
        if (gen === this.gen && r && r.data && r.data.length) { await this.append(this.asb, r.data, 0); this.audioEnd = r.end; }
      }
      if (gen === this.gen) await this.evict();
      if (gen === this.gen) this.hold();
    } catch (e) {
      if (gen === this.gen) this.onError('Vorschau: ' + e.message);
    } finally {
      this.busy = false;
    }
  }

  /**
   * Bild am Ende des Berechneten: selbst anhalten (Chromium spielt sonst bis zu 3 s mit dem Ton weiter und
   * überspringt die Bilder), weiter, sobald genug da ist.
   */
  hold() {
    const v = this.video;
    const ahead = this.ahead(this.vsb, v.currentTime);
    const waiting = !this.job.finished && this.nextSeg >= this.job.segments;
    if (!v.paused && ahead < 0.3 && waiting) {
      this.autoPaused = true;
      v.pause();
      this.onNote('Wird noch berechnet – geht gleich weiter');
    } else if (this.autoPaused && (ahead >= 1.5 || !waiting)) {
      this.autoPaused = false;
      v.play().catch(() => {});
    }
  }

  buffered(t) {
    const b = this.vsb ? this.vsb.buffered : null;
    if (!b) return false;
    for (let i = 0; i < b.length; i++) if (t >= b.start(i) - 0.05 && t < b.end(i) - 0.1) return true;
    return false;
  }

  /** Spulen: nur in den schon berechneten Teil; dort ggf. ab dem passenden Abschnitt neu laden. */
  async seeked() {
    const t = this.video.currentTime;
    const ready = this.job.ready;
    if (t < this.start0 - 0.01) { this.video.currentTime = this.start0; return; }
    if (t > ready - 0.3 && !this.job.finished) {
      const to = Math.max(this.start0, ready - 1);
      this.onNote(`Noch nicht berechnet – fertig bis ${Math.floor(ready / 60)}:${String(Math.floor(ready % 60)).padStart(2, '0')}`);
      if (Math.abs(t - to) > 0.3) this.video.currentTime = to;
      return;
    }
    if (this.buffered(t)) return;
    const gen = ++this.gen;
    while (this.busy) await new Promise((r) => setTimeout(r, 50));
    if (gen !== this.gen) return;
    for (const sb of [this.vsb, this.asb]) {
      if (!sb) continue;
      await this.idle(sb);
      try { sb.abort(); sb.remove(0, Infinity); await this.idle(sb); } catch (_) { /* egal */ }
    }
    this.nextSeg = Math.max(0, Math.floor((t - this.segTime(0)) * this.plan.fps / this.plan.chunk + 1e-6));
    this.audioEnd = Math.max(0, t - 0.5);
    this.pump();
  }

  destroy() {
    this.gen++;
    clearInterval(this.timer);
    this.video.removeEventListener('seeking', this.onSeeking);
    this.video.removeEventListener('waiting', this.onWaiting);
    if (this.onPlay) this.video.removeEventListener('play', this.onPlay);
    if (this.objUrl) URL.revokeObjectURL(this.objUrl);
    this.vsb = null;
    this.asb = null;
  }
}

if (typeof module !== 'undefined' && module.exports) module.exports = { EnhanceStream };
