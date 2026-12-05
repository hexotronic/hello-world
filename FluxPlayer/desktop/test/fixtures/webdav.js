'use strict';
// Echter WebDAV-Server (WsgiDAV) für die NAS-Tests – wie WebDAV auf UGOS (Port 5005/5006, Basic/Digest).
const { spawn, spawnSync, execFileSync } = require('child_process');
const fs = require('fs');
const os = require('os');
const path = require('path');
const net = require('net');

const USER = 'fluxnas';
const PASS = 'Fl0x-Test!';

const available = () => spawnSync('wsgidav', ['--version']).status === 0;

function freePort() {
  return new Promise((resolve) => { const s = net.createServer(); s.listen(0, '127.0.0.1', () => { const p = s.address().port; s.close(() => resolve(p)); }); });
}

function cert(dir, cn = 'UGREEN-NAS') {
  execFileSync('openssl', ['req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-keyout', path.join(dir, 'key.pem'), '-out', path.join(dir, 'cert.pem'), '-days', '30', '-subj', '/CN=' + cn], { stdio: 'ignore' });
}

/**
 * @param {{https?:boolean, digest?:boolean, basic?:boolean, root?:string, port?:number}} o
 */
async function start(o = {}) {
  const base = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-dav-'));
  const root = o.root || path.join(base, 'root');
  fs.mkdirSync(root, { recursive: true });
  const port = o.port || await freePort();
  if (o.https) cert(base);
  const conf = [
    'host: 127.0.0.1', `port: ${port}`, 'provider_mapping:', `  "/": "${root}"`,
    'http_authenticator:', `  accept_basic: ${o.basic !== false}`, `  accept_digest: ${o.digest !== false}`, `  default_to_digest: ${o.digest !== false}`,
    'simple_dc:', '  user_mapping:', '    "*":', `      "${USER}":`, `        password: "${PASS}"`,
    ...(o.https ? [`ssl_certificate: "${path.join(base, 'cert.pem')}"`, `ssl_private_key: "${path.join(base, 'key.pem')}"`] : []),
    'verbose: 1', 'logging:', '  enable_loggers: []'
  ].join('\n');
  fs.writeFileSync(path.join(base, 'conf.yaml'), conf);
  const proc = spawn('wsgidav', ['-c', path.join(base, 'conf.yaml')], { stdio: ['ignore', 'pipe', 'pipe'], detached: true });
  let out = '';
  proc.stdout.on('data', (d) => { out += d; }); proc.stderr.on('data', (d) => { out += d; });
  for (let i = 0; ; i++) {
    const ok = await new Promise((resolve) => { const s = net.connect(port, '127.0.0.1', () => { s.destroy(); resolve(true); }); s.on('error', () => resolve(false)); });
    if (ok) break;
    if (proc.exitCode !== null || i > 150) throw new Error('wsgidav startet nicht: ' + out);
    await new Promise((r) => setTimeout(r, 100));
  }
  return {
    port, root, user: USER, pass: PASS, url: `${o.https ? 'https' : 'http'}://127.0.0.1:${port}/`,
    /** neues Zertifikat (wie nach einem Zertifikatswechsel auf dem NAS) – Server neu starten nötig */
    base,
    stop: async () => {
      try { process.kill(-proc.pid, 'SIGTERM'); } catch (_) { /* weg */ }
      await new Promise((r) => { if (proc.exitCode !== null) r(); else { proc.once('exit', r); setTimeout(r, 3000); } });
      try { process.kill(-proc.pid, 'SIGKILL'); } catch (_) { /* weg */ }
      proc.stdout.destroy(); proc.stderr.destroy();
      if (!o.root) fs.rmSync(base, { recursive: true, force: true });
    }
  };
}

module.exports = { available, start, USER, PASS };

// Von Hand / aus den Android-Tests: node test/fixtures/webdav.js [--https] [--no-digest] [--no-basic] [--root=DIR]
if (require.main === module) {
  const a = process.argv.slice(2);
  const root = (a.find((x) => x.startsWith('--root=')) || '').slice(7) || undefined;
  start({ https: a.includes('--https'), digest: !a.includes('--no-digest'), basic: !a.includes('--no-basic'), root }).then((s) => {
    console.log(JSON.stringify({ port: s.port, root: s.root, user: s.user, pass: s.pass, url: s.url, base: s.base }));
    const end = () => s.stop().then(() => process.exit(0));
    process.on('SIGINT', end); process.on('SIGTERM', end);
  }).catch((e) => { console.error(e.message); process.exit(1); });
}
