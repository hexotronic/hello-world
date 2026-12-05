'use strict';
// Echter Samba-Server für die NAS-Tests (wie auf UGREEN/UGOS, Synology & Co.): eigener Port, eigenes Verzeichnis,
// Benutzer „fluxnas“. Braucht smbd + Root (Benutzer anlegen, Rechte wechseln); sonst werden die Tests übersprungen.
// Auch von Hand nutzbar: node test/fixtures/samba.js [--signing] [--encrypt] [--max=SMB2_10]  (läuft bis Strg+C)
const { spawn, spawnSync, execFileSync } = require('child_process');
const fs = require('fs');
const os = require('os');
const path = require('path');
const net = require('net');

const USER = 'fluxnas';
const PASS = 'Fl0x-Test!';

function available() {
  if (process.platform !== 'linux' || !process.getuid || process.getuid() !== 0) return false;
  return spawnSync('smbd', ['--version']).status === 0 && spawnSync('smbpasswd', ['-h']).error === undefined;
}

function freePort() {
  return new Promise((resolve, reject) => {
    const s = net.createServer();
    s.listen(0, '127.0.0.1', () => { const p = s.address().port; s.close(() => resolve(p)); });
    s.on('error', reject);
  });
}

function ensureUser() {
  if (spawnSync('id', [USER]).status !== 0) execFileSync('useradd', ['-M', '-s', '/usr/sbin/nologin', USER]);
}

/**
 * @param {{signing?:boolean, encrypt?:boolean, maxProtocol?:string, shares?:object, guest?:boolean}} o
 * @returns {Promise<{port:number, root:string, user:string, pass:string, stop:()=>Promise<void>, dir:(s:string)=>string}>}
 */
async function start(o = {}) {
  ensureUser();
  const base = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-samba-'));
  const root = path.join(base, 'shares');
  const shares = { Filme: 'filme', Serien: 'serien', 'Öffentlich': 'public', ...(o.shares || {}) };
  for (const d of Object.values(shares)) fs.mkdirSync(path.join(root, d), { recursive: true });
  fs.chmodSync(base, 0o755);
  execFileSync('chown', ['-R', USER, root]);
  const port = await freePort();
  for (const d of ['private', 'lock', 'state', 'cache', 'pid', 'log', 'ncalrpc']) fs.mkdirSync(path.join(base, d));
  const lines = [
    '[global]',
    'workgroup = WORKGROUP',
    'netbios name = UGREEN-TEST',
    'server string = UGREEN NASync Test',
    `smb ports = ${port}`,
    'interfaces = lo',
    'bind interfaces only = yes',
    'server role = standalone server',
    `passdb backend = tdbsam:${path.join(base, 'private', 'passdb.tdb')}`,
    `private dir = ${path.join(base, 'private')}`,
    `lock directory = ${path.join(base, 'lock')}`,
    `state directory = ${path.join(base, 'state')}`,
    `cache directory = ${path.join(base, 'cache')}`,
    `pid directory = ${path.join(base, 'pid')}`,
    `ncalrpc dir = ${path.join(base, 'ncalrpc')}`,
    `log file = ${path.join(base, 'log', 'smbd.log')}`,
    'log level = 1',
    'disable netbios = yes',
    'load printers = no',
    'printing = bsd',
    'printcap name = /dev/null',
    'disable spoolss = yes',
    'map to guest = Bad User',
    'server min protocol = SMB2_02',
    `server max protocol = ${o.maxProtocol || 'SMB3'}`,
    `server signing = ${o.signing ? 'mandatory' : 'default'}`,
    `server smb encrypt = ${o.encrypt ? 'required' : 'default'}`,
    ''
  ];
  for (const [name, d] of Object.entries(shares)) {
    lines.push(`[${name}]`, `path = ${path.join(root, d)}`, 'read only = yes', d === 'public' ? 'guest ok = yes' : `valid users = ${USER}`, 'comment = ' + name + ' auf dem NAS', '');
  }
  const conf = path.join(base, 'smb.conf');
  fs.writeFileSync(conf, lines.join('\n'));
  const pw = spawnSync('smbpasswd', ['-c', conf, '-a', '-s', USER], { input: `${PASS}\n${PASS}\n` });
  if (pw.status !== 0) throw new Error('smbpasswd: ' + pw.stderr);
  // eigene Prozessgruppe: smbd schickt beim Beenden SIGTERM an seine ganze Gruppe
  const proc = spawn('smbd', ['--foreground', '--no-process-group', '-s', conf], { stdio: ['ignore', 'pipe', 'pipe'], detached: true });
  let out = '';
  proc.stdout.on('data', (d) => { out += d; });
  proc.stderr.on('data', (d) => { out += d; });
  // warten, bis der Port offen ist
  for (let i = 0; ; i++) {
    const ok = await new Promise((resolve) => { const s = net.connect(port, '127.0.0.1', () => { s.destroy(); resolve(true); }); s.on('error', () => resolve(false)); });
    if (ok) break;
    if (proc.exitCode !== null || i > 100) throw new Error('smbd startet nicht: ' + out + (fs.existsSync(path.join(base, 'log', 'smbd.log')) ? fs.readFileSync(path.join(base, 'log', 'smbd.log'), 'utf8').slice(-2000) : ''));
    await new Promise((r) => setTimeout(r, 100));
  }
  return {
    port, root, user: USER, pass: PASS, conf,
    dir: (share) => path.join(root, shares[share]),
    log: () => { try { return fs.readFileSync(path.join(base, 'log', 'smbd.log'), 'utf8'); } catch (_) { return ''; } },
    stop: async () => {
      if (proc.exitCode === null) {
        try { process.kill(-proc.pid, 'SIGTERM'); } catch (_) { /* schon weg */ }
        await new Promise((r) => { proc.once('exit', r); setTimeout(r, 3000); });
      }
      try { process.kill(-proc.pid, 'SIGKILL'); } catch (_) { /* schon weg */ }
      proc.stdout.destroy(); proc.stderr.destroy();
      fs.rmSync(base, { recursive: true, force: true });
    }
  };
}

module.exports = { available, start, USER, PASS };

if (require.main === module) {
  const a = process.argv.slice(2);
  start({ signing: a.includes('--signing'), encrypt: a.includes('--encrypt'), maxProtocol: (a.find((x) => x.startsWith('--max=')) || '').slice(6) || undefined }).then((s) => {
    console.log(JSON.stringify({ port: s.port, root: s.root, user: s.user, pass: s.pass }));
    process.on('SIGINT', () => s.stop().then(() => process.exit(0)));
  }).catch((e) => { console.error(e.message); process.exit(1); });
}
