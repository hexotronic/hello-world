'use strict';
// Nachgebauter Google-Drive-Server für Tests (Windows und Android): OAuth (Code + PKCE, Erneuern, Widerruf),
// Drive v3 (files.list mit Seiten, files.get, alt=media mit Range, Ressourcenschlüssel, Verknüpfungen, geteilte
// Ablagen), öffentliche Ordneransicht (embeddedfolderview) und öffentlicher Download mit Bestätigungsseite.
// Eigenständig: node test/fixtures/gdrive-mock.js [port] -> gibt {"port":…} aus.
const http = require('http');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');

const FIXTURE = path.join(__dirname, 'pan.webm');
const FOLDER = 'application/vnd.google-apps.folder';
const b64url = (b) => Buffer.from(b).toString('base64').replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const esc = (s) => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

function seed() {
  // gleichbleibende „Zufallsdaten“ (3 MB) – so lässt sich jeder Bereich nachprüfen
  const bytes = Buffer.alloc(3 * 1024 * 1024 + 123);
  let x = 12345;
  for (let i = 0; i < bytes.length; i++) { x = (Math.imul(x, 1103515245) + 12345) >>> 0; bytes[i] = x >>> 24; }
  const n = (id, name, parent, o = {}) => ({ id, name, parent, mimeType: o.mime || (o.data ? 'video/webm' : FOLDER), modifiedTime: o.mtime || '2026-11-20T10:00:00.000Z', ...o });
  const pan = fs.readFileSync(FIXTURE);
  const srt = (t) => Buffer.from(`1\n00:00:00,500 --> 00:00:02,000\n${t}\n`);
  const items = [
    n('fFilme000000000000000000001', 'Filme', 'root'),
    n('fFilmA000000000000000000001', 'Film A.webm', 'fFilme000000000000000000001', { data: pan, thumb: true, duration: 2 }),
    n('fFilmAde00000000000000000001', 'Film A.de.srt', 'fFilme000000000000000000001', { data: srt('Grüße'), mime: 'application/x-subrip' }),
    n('fSubs000000000000000000001', 'Subs', 'fFilme000000000000000000001'),
    n('fFilmAen00000000000000000001', 'Film A.en.srt', 'fSubs000000000000000000001', { data: srt('Hi'), mime: 'application/x-subrip' }),
    n('fNotiz00000000000000000001', 'notizen.txt', 'fFilme000000000000000000001', { data: Buffer.from('egal'), mime: 'text/plain' }),
    n('fShort00000000000000000001', 'Verknüpfung zu Film A', 'fFilme000000000000000000001', { mime: 'application/vnd.google-apps.shortcut', target: 'fFilmA000000000000000000001' }),
    n('fNoExt00000000000000000001', 'Aufnahme ohne Endung', 'fFilme000000000000000000001', { data: pan, mime: 'video/webm' }),
    n('fSerie000000000000000000001', 'Serie', 'root'),
    n('fFolge1000000000000000000001', 'Folge 1.mkv', 'fSerie000000000000000000001', { data: bytes, mime: 'video/x-matroska' }),
    n('fFolge2000000000000000000001', 'Folge 2.mkv', 'fSerie000000000000000000001', { data: Buffer.from('x'.repeat(100)), mime: 'video/x-matroska' }),
    n('fViele000000000000000000001', 'Viele', 'root')
  ];
  for (let i = 1; i <= 7; i++) items.push(n(`fViele${i}00000000000000000000`, `Clip ${i}.mp4`, 'fViele000000000000000000001', { data: Buffer.from('clip' + i), mime: 'video/mp4' }));
  // für mich freigegeben (gehört jemand anderem)
  items.push(n('fUrlaub00000000000000000001', 'Urlaub.mp4', null, { data: pan, mime: 'video/mp4', sharedWithMe: true }));
  // geteilte Ablage
  items.push(n('dTeam00000000000000000001', 'Team', null, { drive: true }));
  items.push(n('fTeamV00000000000000000001', 'Team-Video.mp4', 'dTeam00000000000000000001', { data: pan, mime: 'video/mp4' }));
  // öffentlich („Jeder mit dem Link“, mit Ressourcenschlüssel) – gehört jemand anderem
  items.push(n('fPub000000000000000000001', 'Öffentlich & Co', null, { public: true, rk: '0-pubKey' }));
  items.push(n('fClip000000000000000000001', 'Clip.webm', 'fPub000000000000000000001', { data: pan, public: true, rk: '0-clipKey', thumb: true }));
  items.push(n('fClipde0000000000000000001', 'Clip.de.srt', 'fPub000000000000000000001', { data: srt('Hallo'), mime: 'application/x-subrip', public: true }));
  items.push(n('fMehr000000000000000000001', 'Mehr', 'fPub000000000000000000001', { public: true }));
  items.push(n('fClip2000000000000000000001', 'Clip 2.mp4', 'fMehr000000000000000000001', { data: Buffer.from('clip2'), mime: 'video/mp4', public: true }));
  items.push(n('fGross00000000000000000001', 'Groß.mkv', null, { data: bytes, mime: 'video/x-matroska', public: true, confirm: true }));
  items.push(n('fPrivat00000000000000000001', 'Privat.mp4', null, { data: pan, mime: 'video/mp4' , foreign: true }));
  return items;
}

/** @param {{pageMax?:number, tokenTtl?:number, clientId?:string, clientSecret?:string, autoConsent?:boolean}} o */
function createMock(o = {}) {
  const st = {
    clientId: o.clientId || '1234-test.apps.googleusercontent.com', clientSecret: o.clientSecret ?? 'GOCSPX-test',
    pageMax: o.pageMax || 1000, tokenTtl: o.tokenTtl || 3600, deny: false,
    items: seed(), codes: new Map(), access: new Map(), refresh: new Map(),
    counts: { auth: 0, token: 0, refresh: 0, revoke: 0, list: 0, media: 0, ranges: [], publicMedia: 0, confirmPages: 0 },
    lastAuth: null
  };
  const byId = (id) => st.items.find((x) => x.id === id);
  const send = (res, code, obj, h = {}) => { const s = JSON.stringify(obj); res.writeHead(code, { 'Content-Type': 'application/json; charset=UTF-8', ...h }); res.end(s); };
  const gerr = (res, code, reason, msg) => send(res, code, { error: { code, message: msg || reason, errors: [{ reason, message: msg || reason }], status: reason } });
  const readBody = (req) => new Promise((r) => { const c = []; req.on('data', (d) => c.push(d)); req.on('end', () => r(Buffer.concat(c).toString('utf8'))); });

  function owned(it) {
    let x = it;
    for (let i = 0; x && i < 20; i++) { if (x.id === 'root' || x.parent === 'root') return true; x = byId(x.parent); }
    return false;
  }
  function inDrive(it) {
    let x = it;
    for (let i = 0; x && i < 20; i++) { if (x.drive) return true; x = byId(x.parent); }
    return false;
  }
  /** Darf das Konto (angemeldet) auf das Element zugreifen? Öffentliche Elemente mit Schlüssel nur mit Kopfzeile */
  function access(it, req) {
    if (!it) return 'notFound';
    if (owned(it) || inDrive(it) || it.sharedWithMe) return null;
    if (it.public) {
      if (it.rk) {
        const keys = String(req.headers['x-goog-drive-resource-keys'] || '').split(',').map((s) => s.trim());
        if (!keys.includes(`${it.id}/${it.rk}`)) return 'notFound';
      }
      return null;
    }
    return 'notFound';
  }
  function meta(it) {
    const f = { kind: 'drive#file', id: it.id, name: it.name, mimeType: it.mimeType, modifiedTime: it.modifiedTime };
    if (it.data) f.size = String(it.data.length);
    if (it.rk) f.resourceKey = it.rk;
    if (it.thumb) f.thumbnailLink = `${base()}/thumb/${it.id}=s220`;
    if (it.duration) f.videoMediaMetadata = { durationMillis: String(it.duration * 1000), width: 320, height: 180 };
    if (it.target) { const t = byId(it.target); f.shortcutDetails = { targetId: t.id, targetMimeType: t.mimeType, ...(t.rk ? { targetResourceKey: t.rk } : {}) }; }
    if (it.parent) f.parents = [it.parent];
    return f;
  }
  function pick(f, fields) {
    // vereinfachte Feldauswahl: nur Schlüssel der obersten Ebene (wie Google: fehlende Felder bleiben weg)
    const inner = /files\(([^()]*(?:\([^)]*\)[^()]*)*)\)/.exec(fields || '');
    const list = (inner ? inner[1] : fields || '').replace(/\([^)]*\)/g, '').split(',').map((s) => s.trim()).filter(Boolean);
    if (!list.length) return { id: f.id, name: f.name, mimeType: f.mimeType };
    const out = {};
    for (const k of list) if (f[k] !== undefined) out[k] = f[k];
    return out;
  }
  function sendData(req, res, it, extraHeaders = {}) {
    const data = it.data;
    const size = data.length;
    let start = 0; let end = size - 1; let partial = false;
    const r = /^bytes=(\d*)-(\d*)$/.exec(req.headers.range || '');
    if (r) {
      if (r[1] === '') start = Math.max(0, size - Number(r[2])); else { start = Number(r[1]); if (r[2] !== '') end = Math.min(size - 1, Number(r[2])); }
      partial = true;
      if (start >= size || start > end) { res.writeHead(416, { 'Content-Range': `bytes */${size}` }); res.end(); return; }
    }
    st.counts.ranges.push(partial ? `${start}-${end}` : 'all');
    const h = { 'Content-Type': it.mimeType, 'Content-Length': end - start + 1, 'Accept-Ranges': 'bytes', ...extraHeaders };
    if (partial) h['Content-Range'] = `bytes ${start}-${end}/${size}`;
    res.writeHead(partial ? 206 : 200, h);
    if (req.method === 'HEAD') { res.end(); return; }
    res.end(data.subarray(start, end + 1));
  }

  const server = http.createServer(async (req, res) => {
    const u = new URL(req.url, base());
    const p = u.pathname;
    try {
      // ---------------------------------------------------------------- OAuth
      if (p === '/o/oauth2/v2/auth') {
        st.counts.auth++;
        const q = Object.fromEntries(u.searchParams);
        st.lastAuth = q;
        if (q.client_id !== st.clientId) { res.writeHead(400); res.end('invalid_client'); return; }
        const back = new URL(q.redirect_uri);
        if (st.deny) back.searchParams.set('error', 'access_denied');
        else {
          const code = b64url(crypto.randomBytes(12));
          st.codes.set(code, { challenge: q.code_challenge, method: q.code_challenge_method, redirect: q.redirect_uri, scope: q.scope });
          back.searchParams.set('code', code);
        }
        back.searchParams.set('state', q.state || '');
        res.writeHead(302, { Location: back.toString() });
        res.end();
        return;
      }
      if (p === '/token' && req.method === 'POST') {
        st.counts.token++;
        const b = Object.fromEntries(new URLSearchParams(await readBody(req)));
        if (b.client_id !== st.clientId || (st.clientSecret && b.client_secret !== st.clientSecret)) return send(res, 401, { error: 'invalid_client', error_description: 'The OAuth client was not found.' });
        const issue = (acct) => { const t = 'ya29.' + b64url(crypto.randomBytes(16)); st.access.set(t, { acct, exp: Date.now() + st.tokenTtl * 1000 }); return t; };
        if (b.grant_type === 'authorization_code') {
          const c = st.codes.get(b.code);
          st.codes.delete(b.code);
          if (!c || c.redirect !== b.redirect_uri) return send(res, 400, { error: 'invalid_grant', error_description: 'Bad Request' });
          if (c.method !== 'S256' || b64url(crypto.createHash('sha256').update(b.code_verifier || '').digest()) !== c.challenge) return send(res, 400, { error: 'invalid_grant', error_description: 'Invalid code verifier.' });
          const rt = '1//' + b64url(crypto.randomBytes(20));
          st.refresh.set(rt, 'me');
          return send(res, 200, { access_token: issue('me'), expires_in: st.tokenTtl, refresh_token: rt, scope: c.scope, token_type: 'Bearer' });
        }
        if (b.grant_type === 'refresh_token') {
          st.counts.refresh++;
          if (!st.refresh.has(b.refresh_token)) return send(res, 400, { error: 'invalid_grant', error_description: 'Token has been expired or revoked.' });
          return send(res, 200, { access_token: issue('me'), expires_in: st.tokenTtl, token_type: 'Bearer' });
        }
        return send(res, 400, { error: 'unsupported_grant_type' });
      }
      if (p === '/revoke' && req.method === 'POST') {
        st.counts.revoke++;
        const b = Object.fromEntries(new URLSearchParams(await readBody(req)));
        st.refresh.delete(b.token); st.access.delete(b.token);
        return send(res, 200, {});
      }
      // ---------------------------------------------------------------- Vorschaubilder
      const th = /^\/thumb\/([\w-]+)=s(\d+)$/.exec(p);
      if (th) {
        const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==', 'base64');
        res.writeHead(200, { 'Content-Type': 'image/png', 'Content-Length': png.length }); res.end(png); return;
      }
      // ---------------------------------------------------------------- Drive v3
      if (p.startsWith('/drive/v3/')) {
        const auth = /^Bearer (.+)$/.exec(req.headers.authorization || '');
        const tok = auth && st.access.get(auth[1]);
        if (!tok || tok.exp < Date.now()) return gerr(res, 401, 'authError', 'Invalid Credentials');
        const q = Object.fromEntries(u.searchParams);
        if (p === '/drive/v3/about') return send(res, 200, { user: { displayName: 'Test Nutzer', emailAddress: 'test.nutzer@example.com' } });
        if (p === '/drive/v3/drives') return send(res, 200, { drives: st.items.filter((x) => x.drive).map((x) => ({ id: x.id, name: x.name })) });
        if (p === '/drive/v3/files') {
          st.counts.list++;
          let list;
          const m = /^'([\w-]+)' in parents and trashed = false$/.exec(q.q || '');
          if (m) {
            const folder = m[1] === 'root' ? { id: 'root', parent: 'root' } : byId(m[1]);
            if (m[1] !== 'root' && access(folder, req)) return gerr(res, 404, 'notFound', 'File not found: ' + m[1]);
            list = st.items.filter((x) => x.parent === m[1]);
          } else if (q.q === 'sharedWithMe = true and trashed = false') list = st.items.filter((x) => x.sharedWithMe);
          else return gerr(res, 400, 'invalid', 'Invalid Value');
          const start = Number(q.pageToken || 0) || 0;
          const size = Math.min(Number(q.pageSize) || 100, st.pageMax);
          const page = list.slice(start, start + size);
          const out = { files: page.map((x) => pick(meta(x), q.fields)) };
          if (start + size < list.length) out.nextPageToken = String(start + size);
          return send(res, 200, out);
        }
        const fm = /^\/drive\/v3\/files\/([\w-]+)$/.exec(p);
        if (fm) {
          const it = byId(fm[1]);
          const why = access(it, req);
          if (why) return gerr(res, 404, 'notFound', 'File not found: ' + fm[1]);
          if (q.alt === 'media') {
            st.counts.media++;
            if (!it.data) return gerr(res, 403, 'fileNotDownloadable', 'Only files with binary content can be downloaded.');
            return sendData(req, res, it);
          }
          return send(res, 200, pick(meta(it), q.fields));
        }
        return gerr(res, 404, 'notFound');
      }
      // ---------------------------------------------------------------- öffentlich
      if (p === '/embeddedfolderview') {
        const it = byId(u.searchParams.get('id'));
        const rkOk = it && (!it.rk || u.searchParams.get('resourcekey') === it.rk);
        if (!it || !it.public || it.mimeType !== FOLDER || !rkOk) {
          res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
          res.end('<!DOCTYPE html><html><head><title>Google Drive – Anmelden</title></head><body><div>Anmelden – Weiter zu Google Drive</div></body></html>');
          return;
        }
        const entries = st.items.filter((x) => x.parent === it.id).map((x) => {
          const dir = x.mimeType === FOLDER;
          const href = dir ? `https://drive.google.com/drive/folders/${x.id}${x.rk ? '?resourcekey=' + x.rk : ''}` : `https://drive.google.com/file/d/${x.id}/view?usp=drive_web${x.rk ? '&amp;resourcekey=' + x.rk : ''}`;
          const thumb = x.thumb ? `<div class="flip-entry-thumb"><img src="${base()}/thumb/${x.id}=s190" alt=""></div>` : `<div class="flip-entry-thumb"><img src="https://drive-thirdparty.googleusercontent.com/32/type/video/mp4" alt=""></div>`;
          return `<div class="flip-entry" id="entry-${x.id}" tabindex="0" role="link"><div class="flip-entry-info"><a href="${href}" target="_blank">${dir ? '' : thumb}<div class="flip-entry-title">${esc(x.name)}</div></a></div><div class="flip-entry-last-modified"><div>20.11.2026</div></div></div>`;
        }).join('');
        res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
        res.end(`<!DOCTYPE html><html><head><title>${esc(it.name)} – Google Drive</title></head><body><div class="flip-entries">${entries}</div></body></html>`);
        return;
      }
      if (p === '/download') {
        const it = byId(u.searchParams.get('id'));
        const rkOk = it && (!it.rk || u.searchParams.get('resourcekey') === it.rk);
        if (!it || !it.public || !it.data || !rkOk) {
          res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
          res.end('<!DOCTYPE html><html><head><title>Google Drive – Anmelden</title></head><body>Anmelden</body></html>');
          return;
        }
        if (it.confirm && u.searchParams.get('uuid') !== 'uuid-123') {
          st.counts.confirmPages++;
          res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
          res.end(`<!DOCTYPE html><html><head><title>Google Drive - Virenprüfungswarnung</title></head><body><p>Google Drive kann diese Datei nicht auf Viren prüfen.</p>` +
            `<form id="download-form" action="${base()}/download" method="get"><input type="submit" id="uc-download-link" value="Trotzdem herunterladen">` +
            `<input type="hidden" name="id" value="${it.id}"><input type="hidden" name="export" value="download"><input type="hidden" name="confirm" value="t"><input type="hidden" name="uuid" value="uuid-123"></form></body></html>`);
          return;
        }
        st.counts.publicMedia++;
        return sendData(req, res, it, { 'Content-Disposition': `attachment; filename="${it.name.replace(/[^\x20-\x7e]/g, '_')}"; filename*=UTF-8''${encodeURIComponent(it.name)}` });
      }
      res.writeHead(404); res.end();
    } catch (e) {
      res.writeHead(500); res.end(String(e && e.stack || e));
    }
  });
  function base() { const a = server.address(); return a ? `http://127.0.0.1:${a.port}` : 'http://127.0.0.1'; }
  return {
    server, state: st,
    async start(port = 0) { await new Promise((r) => server.listen(port, '127.0.0.1', r)); return base(); },
    get base() { return base(); },
    endpoints() { const b = base(); return { auth: b + '/o/oauth2/v2/auth', token: b + '/token', revoke: b + '/revoke', api: b + '/drive/v3', download: b + '/download', web: b }; },
    /** alle Zugriffsschlüssel ungültig machen (Ablauf simulieren) */
    expireAccess() { st.access.clear(); },
    /** Dauer-Schlüssel widerrufen (z. B. Testmodus nach 7 Tagen) */
    revokeAll() { st.refresh.clear(); st.access.clear(); },
    close() { server.closeAllConnections?.(); return new Promise((r) => server.close(r)); }
  };
}

module.exports = { createMock };

if (require.main === module) {
  // Eigenständig (z. B. für die Android-Kreuztests): erste Zeile {"port","base"}; Befehle zeilenweise über stdin
  // (expire | revoke | deny on|off | counts) → je eine JSON-Zeile; Ende von stdin beendet den Server.
  const m = createMock({ pageMax: Number(process.env.GD_PAGE_MAX) || 1000 });
  m.start(Number(process.argv[2]) || 0).then((base) => {
    process.stdout.write(JSON.stringify({ port: m.server.address().port, base }) + '\n');
    let buf = '';
    process.stdin.setEncoding('utf8');
    process.stdin.on('data', (d) => {
      buf += d;
      let i;
      while ((i = buf.indexOf('\n')) >= 0) {
        const [cmd, arg] = buf.slice(0, i).trim().split(/\s+/);
        buf = buf.slice(i + 1);
        if (cmd === 'expire') m.expireAccess();
        else if (cmd === 'revoke') m.revokeAll();
        else if (cmd === 'deny') m.state.deny = arg === 'on';
        process.stdout.write(JSON.stringify({ ok: true, cmd, counts: m.state.counts }) + '\n');
      }
    });
    process.stdin.on('end', () => { m.close().finally(() => process.exit(0)); });
  });
}
