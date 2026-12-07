// „Gemeinsam schauen“ – gemeinsame Regeln für Gastgeber und Gäste (siehe docs/FluxLink.md, Abschnitt „Gemeinsam schauen“).
// Läuft im Hauptprozess (Node) und in der Oberfläche; die Android-Version (party/Party.kt) folgt denselben Regeln
// (Kreuztest prüft Einladungen und Abgleich).
(function (root) {
  'use strict';

  const PROTO = 1;
  /** erlaubte Reaktionen (kleine feste Auswahl – nichts Beliebiges im Bild) */
  const REACTIONS = ['👍', '😂', '😮', '😢', '❤️', '🔥', '👏', '🎉'];
  const MAX_MEMBERS = 16;
  const MAX_CHAT = 500;
  const MAX_NAME = 40;
  const KEY_RE = /^[0-9a-f]{32}$/;

  const clamp = (v, a, b) => Math.max(a, Math.min(b, v));

  /** Adresse eines Gastgebers: IPv4, Name oder [IPv6] – keine Pfade, Zugangsdaten o. Ä. */
  function validHost(h) {
    const s = String(h || '');
    return /^[A-Za-z0-9.-]{1,253}$/.test(s) || /^\[[0-9A-Fa-f:.]{2,45}\]$/.test(s);
  }

  /** Tailscale und NordVPN-Meshnet nutzen 100.64.0.0/10 (CGNAT) */
  function isMeshAddress(h) {
    const m = /^100\.(\d+)\.\d+\.\d+$/.exec(String(h || ''));
    return !!m && Number(m[1]) >= 64 && Number(m[1]) <= 127;
  }

  /**
   * Einladung: http://<Adresse>:<Port>/party/<Schlüssel>#alt=<weitere Adressen>. Als Link klickbar (im Browser zeigt der
   * Gastgeber eine kurze Anleitung), in FluxPlayer einfügen. Meshnet/Tailscale-Adressen zuerst (Freunde sind meist woanders).
   */
  function makeInvite(hosts, port, key) {
    const list = [...new Set((hosts || []).filter(validHost))];
    list.sort((a, b) => isMeshAddress(b) - isMeshAddress(a));
    if (!list.length) throw new Error('Keine Netzwerk-Adresse für die Einladung');
    if (!KEY_RE.test(key)) throw new Error('Ungültiger Schlüssel');
    const p = Number(port);
    if (!(p > 0 && p < 65536)) throw new Error('Ungültiger Port');
    return `http://${list[0]}:${p}/party/${key}` + (list.length > 1 ? '#alt=' + list.slice(1, 6).join(',') : '');
  }

  /** Einladung (auch mitten in einem Text) → {hosts, port, key}; null, wenn keine darin steht */
  function parseInvite(text) {
    const m = /https?:\/\/(\[[0-9A-Fa-f:.]+\]|[A-Za-z0-9.-]+):(\d{1,5})\/party\/([0-9a-f]{32})(?:\/)?(#[^\s]*)?/.exec(String(text || ''));
    if (!m) return null;
    const port = Number(m[2]);
    if (!(port > 0 && port < 65536) || !validHost(m[1])) return null;
    const hosts = [m[1]];
    const alt = /[#&]alt=([^&\s]*)/.exec(m[4] || '');
    let altText = '';
    try { altText = alt ? decodeURIComponent(alt[1]) : ''; } catch (_) { altText = ''; } // kaputte %-Folge: nur die erste Adresse
    for (const h of altText.split(',')) if (validHost(h) && !hosts.includes(h)) hosts.push(h);
    return { hosts: hosts.slice(0, 6), port, key: m[3] };
  }

  /** Stand der Wiedergabe beim Gastgeber zur Zeit hostNow (ms): {pos (s), playing, rate, at (ms)} */
  function predict(state, hostNow) {
    if (!state) return 0;
    const pos = Number(state.pos) || 0;
    if (!state.playing) return pos;
    return pos + Math.max(0, hostNow - (Number(state.at) || hostNow)) / 1000 * (Number(state.rate) || 1);
  }

  /**
   * Abgleich eines Gastes: Soll (expected) und Ist (actual) in Sekunden. Kleine Abweichung → Tempo ganz leicht anpassen
   * (unhörbar), große → springen. Ergebnis: {seek: Sekunden|null, rate}.
   */
  function syncAdvice(expected, actual, playing, rate) {
    const base = Number(rate) || 1;
    const diff = expected - actual; // > 0: Gast hinkt hinterher
    if (!playing) return { seek: Math.abs(diff) > 0.25 ? expected : null, rate: base };
    if (Math.abs(diff) > 1.5) return { seek: expected, rate: base };
    if (Math.abs(diff) <= 0.08) return { seek: null, rate: base };
    return { seek: null, rate: Math.round(base * (1 + clamp(diff / 2, -0.08, 0.08)) * 1000) / 1000 };
  }

  /**
   * Uhrenabgleich (wie NTP): Proben [{t0, server, t1}] (ms, t0/t1 lokale Zeit) → Versatz server − lokal aus der Probe mit
   * der kürzesten Laufzeit.
   */
  function clockOffset(samples) {
    let best = null;
    for (const s of samples || []) {
      const rtt = s.t1 - s.t0;
      if (!(rtt >= 0)) continue;
      if (!best || rtt < best.rtt) best = { rtt, offset: s.server - (s.t0 + s.t1) / 2 };
    }
    return best;
  }

  /** Name säubern: keine Steuerzeichen, gekürzt */
  function cleanName(s, fallback) {
    const t = String(s || '').replace(/[\u0000-\u001f\u007f‪-‮⁦-⁩]/g, '').replace(/\s+/g, ' ').trim().slice(0, MAX_NAME);
    return t || fallback || 'Gast';
  }

  /** Chat-Text säubern (Zeilenumbrüche erlaubt, höchstens 500 Zeichen); leer → null */
  function cleanChat(s) {
    const t = String(s || '').replace(/[\u0000-\u0009\u000b-\u001f\u007f‪-‮⁦-⁩]/g, '').replace(/\n{3,}/g, '\n\n').trim().slice(0, MAX_CHAT);
    return t || null;
  }

  /** feste Farbe je Teilnehmer (Chat im Bild) */
  const COLORS = ['#ff7a3d', '#4fc3f7', '#aed581', '#f06292', '#ffd54f', '#9575cd', '#4db6ac', '#e57373'];
  function colorFor(id) {
    let h = 0;
    for (const c of String(id || '')) h = (h * 31 + c.charCodeAt(0)) >>> 0;
    return COLORS[h % COLORS.length];
  }

  const api = { PROTO, REACTIONS, MAX_MEMBERS, MAX_CHAT, MAX_NAME, KEY_RE, validHost, isMeshAddress, makeInvite, parseInvite, predict, syncAdvice, clockOffset, cleanName, cleanChat, colorFor };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.PartyProtocol = api;
})(typeof self !== 'undefined' ? self : this);
