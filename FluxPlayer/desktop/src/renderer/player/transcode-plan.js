// FluxPlayer für Windows – Kompatibilitätsmodus: entscheidet, ob eine Datei direkt (Chromium), umverpackt
// (Video bleibt, Ton -> AAC, Container -> fragmentiertes MP4) oder umgerechnet (Video -> H.264) abgespielt wird.
// Rein rechnerisch (ohne Electron) – auch in Node testbar.
(function (root) {
  'use strict';

  /** Container, die Chromium selbst öffnet (wenn die Codecs passen). */
  const NATIVE_EXT = ['mp4', 'm4v', 'mov', 'webm', 'mkv', 'ogv', 'ogg', 'mp3', 'm4a', 'aac', 'flac', 'opus', 'wav'];
  /** Dateiendungen, die erst mit FFmpeg spielbar werden (für Dateiauswahl und Ordner-Playlists). */
  const FFMPEG_EXT = ['avi', 'divx', 'xvid', 'wmv', 'asf', 'flv', 'f4v', 'ts', 'm2ts', 'mts', 'tp', 'trp', 'mpg', 'mpeg', 'mpe',
    'm1v', 'm2v', 'vob', 'evo', 'rm', 'rmvb', 'ogm', '3gp', '3g2', 'dv', 'mxf', 'nut', 'amv', 'wtv', 'dvr-ms', 'mjpeg', 'y4m',
    'wma', 'ac3', 'dts', 'mka', 'ape', 'mpc', 'tta', 'wv', 'aiff', 'aif', 'au', 'amr'];
  const VIDEO_EXT = ['mp4', 'm4v', 'mov', 'webm', 'mkv', 'ogv'].concat(FFMPEG_EXT.filter((e) => !['wma', 'ac3', 'dts', 'mka', 'ape', 'mpc', 'tta', 'wv', 'aiff', 'aif', 'au', 'amr'].includes(e)));
  const NATIVE_VIDEO = ['h264', 'vp8', 'vp9', 'av1'];
  const NATIVE_AUDIO = ['aac', 'mp3', 'opus', 'vorbis', 'flac', 'pcm_s16le', 'pcm_s24le', 'pcm_s32le', 'pcm_f32le', 'pcm_u8'];
  const HEVC_MIME = 'video/mp4; codecs="hvc1.1.6.L120.90"';

  const extOf = (file) => { const m = /\.([a-z0-9-]+)$/i.exec(String(file || '')); return m ? m[1].toLowerCase() : ''; };

  /** H.264-Profil, das Chromium sicher dekodiert (8 Bit, 4:2:0). */
  function h264Ok(v) {
    return v.codec === 'h264' && /^(Constrained Baseline|Baseline|Main|High)$/i.test(v.profile || 'High') &&
      (!v.pixFmt || /^(yuv420p|yuvj420p|nv12)$/.test(v.pixFmt));
  }

  /** Codec-Kennung für MediaSource (avc1.PPCCLL). */
  function avcCodec(v) {
    const prof = String((v && v.profile) || 'High').toLowerCase();
    const pc = prof.includes('baseline') ? '42E0' : prof === 'main' ? '4D40' : '6400';
    const lvl = Math.max(10, Math.min(62, Number(v && v.level) > 0 ? Number(v.level) : 41));
    return 'avc1.' + pc + lvl.toString(16).toUpperCase().padStart(2, '0');
  }

  /**
   * info: Ergebnis von ffprobe ({duration, video:{codec, profile, level, pixFmt, width, height, interlaced}, audio:{codec}}) oder null,
   * canPlay(mime): z. B. MediaSource.isTypeSupported, opts.deinterlace: false = Halbbilder nie trennen.
   * Ergebnis: {mode: 'native'|'remux'|'transcode'|'needs-ffmpeg', mime, videoCopy, audio, deinterlace}
   * Zeilensprung-Videos (alte Camcorder, DV, DVD, 1080i) werden immer umgerechnet: FFmpeg trennt die Halbbilder (25i -> 50p).
   */
  function plan(info, file, canPlay = () => false, opts = {}) {
    const e = extOf(file);
    if (!info) return { mode: NATIVE_EXT.includes(e) || !e ? 'native' : 'needs-ffmpeg' };
    const v = info.video;
    const a = info.audio;
    const deinterlace = opts.deinterlace !== false && v && (v.interlaced === 'tff' || v.interlaced === 'bff') ? v.interlaced : null;
    const hevcOk = !!v && v.codec === 'hevc' && /^main$/i.test(v.profile || 'Main') && canPlay(HEVC_MIME);
    const videoNative = !v || NATIVE_VIDEO.includes(v.codec) && (v.codec !== 'h264' || h264Ok(v)) || hevcOk;
    const audioNative = !a || NATIVE_AUDIO.includes(a.codec);
    if (NATIVE_EXT.includes(e) && videoNative && audioNative && !deinterlace) return { mode: 'native' };
    const videoCopy = !!v && !deinterlace && (h264Ok(v) || hevcOk);
    // doppelte Bildrate nach dem Trennen: Level 4.2 (1080p50/60)
    const vc = !v ? null : hevcOk && videoCopy ? 'hvc1.1.6.L120.90' : videoCopy ? avcCodec(v) : deinterlace ? 'avc1.64002A' : 'avc1.640029';
    const codecs = [vc, a ? 'mp4a.40.2' : null].filter(Boolean).join(', ');
    return {
      mode: !v ? 'audio' : videoCopy ? 'remux' : 'transcode',
      videoCopy,
      audio: !!a,
      deinterlace,
      mime: (v ? 'video/mp4' : 'audio/mp4') + '; codecs="' + codecs + '"'
    };
  }

  const api = { plan, avcCodec, extOf, NATIVE_EXT, FFMPEG_EXT, VIDEO_EXT, HEVC_MIME };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.TranscodePlan = api;
})(typeof self !== 'undefined' ? self : this);
