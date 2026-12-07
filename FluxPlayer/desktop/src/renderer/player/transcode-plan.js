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
  const HEVC10_MIME = 'video/mp4; codecs="hvc1.2.4.L120.90"';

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
    if (!info) {
      // ohne FFmpeg: Codecs aus dem Dateikopf (sniff) – sonst schwarzes Bild oder stummer Ton ohne jeden Hinweis
      const bad = blocking(opts.sniff, canPlay);
      if (bad.length) return { mode: 'needs-ffmpeg', reason: describe(bad), codecs: bad.map((x) => x.codec) };
      return { mode: NATIVE_EXT.includes(e) || !e ? 'native' : 'needs-ffmpeg' };
    }
    const v = info.video;
    const a = info.audio;
    const deinterlace = opts.deinterlace !== false && v && (v.interlaced === 'tff' || v.interlaced === 'bff') ? v.interlaced : null;
    // HEVC direkt, wenn die Grafikkarte es dekodiert (Main; Main 10 nur, wenn ausdrücklich gemeldet) – sonst H.264
    const hevc10 = !!v && v.codec === 'hevc' && /^main ?10$/i.test(v.profile || '') && /^(yuv420p10le|p010le)?$/.test(v.pixFmt || '');
    const hevcOk = !!v && v.codec === 'hevc' && (/^main$/i.test(v.profile || 'Main') && canPlay(HEVC_MIME) || hevc10 && canPlay(HEVC10_MIME));
    const videoNative = !v || NATIVE_VIDEO.includes(v.codec) && (v.codec !== 'h264' || h264Ok(v)) || hevcOk;
    const audioNative = !a || NATIVE_AUDIO.includes(a.codec);
    if (NATIVE_EXT.includes(e) && videoNative && audioNative && !deinterlace && !opts.force) return { mode: 'native' };
    const videoCopy = !!v && !deinterlace && (h264Ok(v) || hevcOk);
    // doppelte Bildrate nach dem Trennen: Level 4.2 (1080p50/60)
    const vc = !v ? null : hevcOk && videoCopy ? (hevc10 ? 'hvc1.2.4.L120.90' : 'hvc1.1.6.L120.90') : videoCopy ? avcCodec(v) : deinterlace ? 'avc1.64002A' : 'avc1.640029';
    const codecs = [vc, a ? 'mp4a.40.2' : null].filter(Boolean).join(', ');
    return {
      mode: !v ? 'audio' : videoCopy ? 'remux' : 'transcode',
      videoCopy,
      audio: !!a,
      deinterlace,
      mime: (v ? 'video/mp4' : 'audio/mp4') + '; codecs="' + codecs + '"'
    };
  }


  // ---------------------------------------------------------------- Codecs aus dem Dateikopf (ohne FFmpeg)
  // Chromium spielt MP4/MOV/MKV/OGG auch dann „erfolgreich“, wenn es eine Spur nicht dekodieren kann: dann bleibt das Bild
  // schwarz (z. B. DivX im MP4, ProRes, HEVC ohne Grafikkarten-Unterstützung) oder der Ton stumm (AC3, E-AC3, ALAC).
  // Darum werden die Codec-Kennungen direkt aus den ersten/letzten Bytes gelesen.

  /** Was Chromium nicht dekodiert: Kennung -> [Spur, Codec, Bezeichnung] */
  const MP4_CODECS = {
    'hvc1': ['video', 'hevc', 'HEVC (H.265)'], 'hev1': ['video', 'hevc', 'HEVC (H.265)'], 'dvh1': ['video', 'hevc', 'HEVC (H.265)'], 'dvhe': ['video', 'hevc', 'HEVC (H.265)'],
    'mp4v': ['video', 'mpeg4', 'MPEG-4 Part 2 (DivX/Xvid)'], 's263': ['video', 'h263', 'H.263'], 'h263': ['video', 'h263', 'H.263'],
    'apch': ['video', 'prores', 'ProRes'], 'apcn': ['video', 'prores', 'ProRes'], 'apcs': ['video', 'prores', 'ProRes'], 'apco': ['video', 'prores', 'ProRes'],
    'ap4h': ['video', 'prores', 'ProRes'], 'ap4x': ['video', 'prores', 'ProRes'], 'AVdn': ['video', 'dnxhd', 'DNxHD'], 'AVdh': ['video', 'dnxhd', 'DNxHR'],
    'jpeg': ['video', 'mjpeg', 'Motion-JPEG'], 'mjpa': ['video', 'mjpeg', 'Motion-JPEG'], 'mjpb': ['video', 'mjpeg', 'Motion-JPEG'],
    'dvc ': ['video', 'dvvideo', 'DV'], 'dvcp': ['video', 'dvvideo', 'DV'], 'dvpp': ['video', 'dvvideo', 'DV'], 'dv5n': ['video', 'dvvideo', 'DV'], 'dv5p': ['video', 'dvvideo', 'DV'],
    'dvh5': ['video', 'dvvideo', 'DVCPRO HD'], 'dvh6': ['video', 'dvvideo', 'DVCPRO HD'], 'xdvc': ['video', 'mpeg2video', 'MPEG-2 (XDCAM)'], 'xd5c': ['video', 'mpeg2video', 'MPEG-2 (XDCAM)'],
    'mx5p': ['video', 'mpeg2video', 'MPEG-2'], 'm2v1': ['video', 'mpeg2video', 'MPEG-2'], 'cvid': ['video', 'cinepak', 'Cinepak'], 'SVQ3': ['video', 'svq3', 'Sorenson Video 3'],
    'ac-3': ['audio', 'ac3', 'Dolby Digital (AC3)'], 'ec-3': ['audio', 'eac3', 'Dolby Digital Plus (E-AC3)'], 'ac-4': ['audio', 'ac4', 'Dolby AC-4'],
    'dtsc': ['audio', 'dts', 'DTS'], 'dtsh': ['audio', 'dts', 'DTS'], 'dtsl': ['audio', 'dts', 'DTS'], 'dtse': ['audio', 'dts', 'DTS'], 'dtsx': ['audio', 'dts', 'DTS:X'],
    'mlpa': ['audio', 'truehd', 'Dolby TrueHD'], 'alac': ['audio', 'alac', 'Apple Lossless (ALAC)'], 'samr': ['audio', 'amr_nb', 'AMR'], 'sawb': ['audio', 'amr_wb', 'AMR-WB'],
    'ima4': ['audio', 'adpcm', 'IMA-ADPCM'], 'MAC3': ['audio', 'mace', 'MACE'], 'QDM2': ['audio', 'qdm2', 'QDesign']
  };
  const MKV_CODECS = [
    [/^V_MPEGH\/ISO\/HEVC/, 'video', 'hevc', 'HEVC (H.265)'], [/^V_MPEG4\/ISO\/(ASP|SP|AP)/, 'video', 'mpeg4', 'MPEG-4 Part 2 (DivX/Xvid)'],
    [/^V_MPEG4\/MS/, 'video', 'msmpeg4', 'Microsoft MPEG-4 (DivX 3)'], [/^V_MS\/VFW\/FOURCC/, 'video', 'vfw', 'Video-for-Windows-Codec (z. B. DivX/Xvid/WMV)'],
    [/^V_MPEG[12]/, 'video', 'mpeg2video', 'MPEG-1/2'], [/^V_REAL\//, 'video', 'rv', 'RealVideo'], [/^V_THEORA/, 'video', 'theora', 'Theora'],
    [/^V_PRORES/, 'video', 'prores', 'ProRes'], [/^V_MJPEG/, 'video', 'mjpeg', 'Motion-JPEG'], [/^V_FFV1/, 'video', 'ffv1', 'FFV1'],
    [/^V_QUICKTIME/, 'video', 'qt', 'QuickTime-Video'], [/^V_UNCOMPRESSED/, 'video', 'raw', 'unkomprimiertes Video'], [/^V_DIRAC/, 'video', 'dirac', 'Dirac'],
    [/^A_AC3/, 'audio', 'ac3', 'Dolby Digital (AC3)'], [/^A_EAC3/, 'audio', 'eac3', 'Dolby Digital Plus (E-AC3)'], [/^A_DTS/, 'audio', 'dts', 'DTS'],
    [/^A_TRUEHD|^A_MLP/, 'audio', 'truehd', 'Dolby TrueHD'], [/^A_ALAC/, 'audio', 'alac', 'Apple Lossless (ALAC)'], [/^A_MPEG\/L[12]/, 'audio', 'mp2', 'MPEG-Audio Layer 2'],
    [/^A_REAL\//, 'audio', 'ra', 'RealAudio'], [/^A_MS\/ACM/, 'audio', 'acm', 'Windows-Audio-Codec (ACM)'], [/^A_TTA/, 'audio', 'tta', 'TTA'],
    [/^A_WAVPACK/, 'audio', 'wavpack', 'WavPack'], [/^A_PCM\/INT\/BIG/, 'audio', 'pcm_s16be', 'PCM (Big Endian)']
  ];
  const VFW = {
    XVID: ['mpeg4', 'MPEG-4 Part 2 (DivX/Xvid)'], DIVX: ['mpeg4', 'MPEG-4 Part 2 (DivX/Xvid)'], DX50: ['mpeg4', 'MPEG-4 Part 2 (DivX/Xvid)'], FMP4: ['mpeg4', 'MPEG-4 Part 2 (DivX/Xvid)'],
    MP4V: ['mpeg4', 'MPEG-4 Part 2 (DivX/Xvid)'], DIV3: ['msmpeg4', 'Microsoft MPEG-4 (DivX 3)'], MP43: ['msmpeg4', 'Microsoft MPEG-4 (DivX 3)'],
    WMV1: ['wmv1', 'Windows Media Video'], WMV2: ['wmv2', 'Windows Media Video'], WMV3: ['wmv3', 'Windows Media Video 9'], WVC1: ['vc1', 'VC-1'],
    MJPG: ['mjpeg', 'Motion-JPEG'], FFV1: ['ffv1', 'FFV1'], CVID: ['cinepak', 'Cinepak'], DVSD: ['dvvideo', 'DV'], H263: ['h263', 'H.263'], HFYU: ['huffyuv', 'HuffYUV']
  };
  const ascii = (b, i, n) => { let s = ''; for (let k = 0; k < n; k++) s += String.fromCharCode(b[i + k]); return s; };

  /**
   * Codec-Kennungen aus Kopf (und Ende) einer Datei: MP4/MOV-Probenbeschreibungen (stsd), Matroska-CodecID, Ogg-Theora.
   * Liefert [{track, codec, label, profile?}] – nur Spuren, die erkannt wurden (leere Liste = nichts Bekanntes gefunden).
   */
  function sniff(...bufs) {
    const found = [];
    const add = (x) => { if (!found.some((f) => f.codec === x.codec && f.track === x.track)) found.push(x); };
    for (const b of bufs) {
      if (!b || !b.length) continue;
      const n = b.length;
      for (let i = 4; i + 16 <= n; i++) {
        // MP4/MOV: [Größe][Kennung][6 × 0][Datenreferenz 0001]
        if (b[i + 4] === 0 && b[i + 5] === 0 && b[i + 6] === 0 && b[i + 7] === 0 && b[i + 8] === 0 && b[i + 9] === 0 && b[i + 10] === 0 && b[i + 11] === 1) {
          const cc = ascii(b, i, 4);
          const size = ((b[i - 4] << 24) >>> 0) + (b[i - 3] << 16) + (b[i - 2] << 8) + b[i - 1];
          if (size >= 16 && size < 1 << 24) {
            const m = MP4_CODECS[cc];
            if (m) {
              const x = { track: m[0], codec: m[1], label: m[2] };
              if (x.codec === 'hevc') {
                // hvcC: Version 1, dann Profil (1 = Main, 2 = Main 10)
                for (let k = i + 12; k + 6 < Math.min(n, i + size); k++) {
                  if (b[k] === 0x68 && b[k + 1] === 0x76 && b[k + 2] === 0x63 && b[k + 3] === 0x43 && b[k + 4] === 1) { x.profile = b[k + 5] & 0x1f; break; }
                }
              }
              add(x);
            }
          }
        }
        // Matroska: CodecID (0x86), Länge als 1-Byte-Zahl, Text
        if (b[i] === 0x86 && b[i + 1] > 0x82 && b[i + 1] < 0xA0 && (b[i + 2] === 0x56 || b[i + 2] === 0x41) && b[i + 3] === 0x5F) {
          const len = b[i + 1] & 0x7f;
          if (i + 2 + len > n) continue;
          const id = ascii(b, i + 2, len).replace(/\0+$/, '');
          for (const [re, track, codec, label] of MKV_CODECS) {
            if (!re.test(id)) continue;
            const x = { track, codec, label };
            if (codec === 'vfw') {
              // BITMAPINFOHEADER in CodecPrivate (0x63A2): Kompressions-Kennung ab Byte 16
              for (let k = i + 2 + len; k + 24 < Math.min(n, i + 400); k++) {
                if (b[k] !== 0x63 || b[k + 1] !== 0xA2) continue;
                const sz = b[k + 2] & 0x80 ? 1 : b[k + 2] & 0x40 ? 2 : 0;
                if (!sz) break;
                const cc = ascii(b, k + 2 + sz + 16, 4).toUpperCase();
                const v = VFW[cc] || (/^[\x20-\x7e]{4}$/.test(cc) ? [cc.trim().toLowerCase(), 'Video-Codec „' + cc.trim() + '“'] : null);
                if (v) { x.codec = v[0]; x.label = v[1]; }
                break;
              }
            }
            if (codec === 'hevc') {
              // CodecPrivate (0x63A2) mit hvcC-Datensatz
              for (let k = i + 2 + len; k + 6 < Math.min(n, i + 400); k++) {
                if (b[k] === 0x63 && b[k + 1] === 0xA2) { const sz = b[k + 2] & 0x80 ? 1 : b[k + 2] & 0x40 ? 2 : 0; if (sz && b[k + 2 + sz] === 1) x.profile = b[k + 3 + sz] & 0x1f; break; }
              }
            }
            add(x);
            break;
          }
        }
        // Ogg: Theora-Kopf
        if (b[i] === 0x80 && b[i + 1] === 0x74 && b[i + 2] === 0x68 && b[i + 3] === 0x65 && b[i + 4] === 0x6f && b[i + 5] === 0x72 && b[i + 6] === 0x61) {
          add({ track: 'video', codec: 'theora', label: 'Theora' });
        }
      }
    }
    return found;
  }

  /** „Video im Format HEVC (H.265) und Ton im Format DTS“ */
  function describe(list) { return (list || []).map((x) => (x.track === 'audio' ? 'Ton' : 'Video') + ' im Format ' + x.label).join(' und '); }

  /** Erkannte Spuren, die Chromium nicht dekodiert (HEVC nur, wenn die Grafikkarte es nicht meldet). */
  function blocking(found, canPlay = () => false) {
    return (found || []).filter((x) => {
      if (x.codec !== 'hevc') return true;
      if (x.profile === 2) return !canPlay(HEVC10_MIME);
      return !canPlay(HEVC_MIME);
    });
  }

  const api = { plan, sniff, blocking, describe, avcCodec, extOf, NATIVE_EXT, FFMPEG_EXT, VIDEO_EXT, HEVC_MIME, HEVC10_MIME };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.TranscodePlan = api;
})(typeof self !== 'undefined' ? self : this);
