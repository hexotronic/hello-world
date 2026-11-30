// Audio-Worklet: greift den fertigen Ton (nach Lautstärke und Lippensynchron-Verzögerung) für die Spiegelung ab.
class MirrorTap extends AudioWorkletProcessor {
  constructor() {
    super();
    this.frames = 1024;
    this.buf = new Float32Array(this.frames * 2);
    this.n = 0;
  }

  process(inputs, outputs) {
    const inp = inputs[0];
    if (inp && inp.length) {
      const l = inp[0];
      const r = inp[1] || inp[0];
      for (let i = 0; i < l.length; i++) {
        this.buf[this.n * 2] = l[i];
        this.buf[this.n * 2 + 1] = r[i];
        if (++this.n === this.frames) {
          this.port.postMessage(this.buf.slice(0));
          this.n = 0;
        }
      }
    }
    // stumm weitergeben, damit der Knoten im Graphen aktiv bleibt
    for (const ch of outputs[0] || []) ch.fill(0);
    return true;
  }
}

registerProcessor('mirror-tap', MirrorTap);
