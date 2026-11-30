'use strict';
// Windows-Firewall: prüfen, ob eingehende Verbindungen zu FluxPlayer erlaubt sind, und sie auf Wunsch freigeben.
// Häufigster Grund, warum das Handy den PC nicht erreicht: Das WLAN ist in Windows als „Öffentliches Netzwerk“
// eingestuft (Windows 11 macht das oft automatisch) oder die Firewall-Abfrage wurde beim ersten Start weggeklickt.
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFile } = require('child_process');

const RULE_NAME = 'FluxPlayer (FluxLink)';

const psQuote = (s) => "'" + String(s).replace(/'/g, "''") + "'";

/** PowerShell-Skript (ohne Admin-Rechte), das Regeln für das Programm und die aktuellen Netzwerkprofile als JSON liefert. */
function statusScript(exe) {
  return [
    '$ErrorActionPreference = "SilentlyContinue"',
    `$p = ${psQuote(exe)}`,
    '$rules = @(Get-NetFirewallApplicationFilter -Program $p | Get-NetFirewallRule | Where-Object { [string]$_.Direction -eq "Inbound" } |',
    '  ForEach-Object { @{ action = [string]$_.Action; enabled = [string]$_.Enabled; profile = [string]$_.Profile } })',
    '$cats = @(Get-NetConnectionProfile | ForEach-Object { [string]$_.NetworkCategory })',
    '$fw = @(Get-NetFirewallProfile | ForEach-Object { @{ name = [string]$_.Name; enabled = [string]$_.Enabled } })',
    '@{ rules = $rules; categories = $cats; profiles = $fw } | ConvertTo-Json -Compress -Depth 4'
  ].join('\r\n');
}

/**
 * Wertet die PowerShell-Ausgabe aus.
 * Ergebnis: {state: 'ok'|'blocked'|'unknown', category: 'Public'|'Private'|…, reason}
 */
function evaluate(data) {
  if (!data || typeof data !== 'object') return { state: 'unknown' };
  const arr = (x) => (Array.isArray(x) ? x : x ? [x] : []);
  const rules = arr(data.rules);
  const cats = arr(data.categories).map((c) => (c === 'DomainAuthenticated' ? 'Domain' : c));
  const profiles = arr(data.profiles);
  if (!cats.length) return { state: 'unknown', reason: 'Kein aktives Netzwerk gefunden.' };
  const covers = (profile, cat) => {
    const p = String(profile || 'Any');
    return p === 'Any' || p.split(/,\s*/).includes(cat);
  };
  const on = (r) => String(r.enabled) === 'True' || String(r.enabled) === '1';
  const isAllow = (r) => String(r.action) === 'Allow' || String(r.action) === '2';
  const isBlock = (r) => String(r.action) === 'Block' || String(r.action) === '4';
  for (const cat of cats) {
    const fwOn = profiles.find((p) => p.name === cat);
    if (fwOn && String(fwOn.enabled) !== 'True' && String(fwOn.enabled) !== '1') continue; // Firewall für dieses Profil aus
    if (rules.some((r) => on(r) && isBlock(r) && covers(r.profile, cat))) {
      return { state: 'blocked', category: cat, reason: `Die Windows-Firewall blockiert FluxPlayer im ${label(cat)}.` };
    }
    if (!rules.some((r) => on(r) && isAllow(r) && covers(r.profile, cat))) {
      return { state: 'blocked', category: cat, reason: `FluxPlayer ist im ${label(cat)} nicht freigegeben.` };
    }
  }
  return { state: 'ok', category: cats[0] };
}

function label(cat) {
  return cat === 'Public' ? 'öffentlichen Netzwerk' : cat === 'Private' ? 'privaten Netzwerk' : 'Domänen-Netzwerk';
}

/** Befehle (laufen mit Admin-Rechten): alte Regeln für das Programm entfernen, eine Erlauben-Regel für alle Profile anlegen. */
function allowScript(exe, marker) {
  return [
    '@echo off',
    'chcp 65001 >nul',
    `netsh advfirewall firewall delete rule name=all program="${exe}" >nul 2>&1`,
    `netsh advfirewall firewall add rule name="${RULE_NAME}" dir=in action=allow program="${exe}" enable=yes profile=any`,
    `if %errorlevel%==0 echo ok>"${marker}"`
  ].join('\r\n') + '\r\n';
}

function run(cmd, args, timeout = 20000) {
  return new Promise((resolve) => {
    execFile(cmd, args, { timeout, windowsHide: true, maxBuffer: 4 * 1024 * 1024 }, (err, stdout, stderr) => resolve({ err, stdout: String(stdout || ''), stderr: String(stderr || '') }));
  });
}

async function status(exe = process.execPath) {
  if (process.platform !== 'win32') return { state: 'unknown', reason: 'Nur unter Windows.' };
  const r = await run('powershell.exe', ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-Command', statusScript(exe)]);
  try {
    const json = JSON.parse(r.stdout.trim().split(/\r?\n/).pop());
    return evaluate(json);
  } catch (_) {
    return { state: 'unknown', reason: 'Firewall-Status nicht lesbar.' };
  }
}

/** Fragt per Windows-Abfrage (Benutzerkontensteuerung) nach Admin-Rechten und setzt die Regel. */
async function allow(exe = process.execPath) {
  if (process.platform !== 'win32') return { ok: false, reason: 'Nur unter Windows.' };
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'fluxplayer-fw-'));
  const cmdFile = path.join(dir, 'freigeben.cmd');
  const marker = path.join(dir, 'ok.txt');
  fs.writeFileSync(cmdFile, allowScript(exe, marker), 'utf8');
  const ps = `Start-Process -FilePath ${psQuote(cmdFile)} -Verb RunAs -WindowStyle Hidden -Wait`;
  const r = await run('powershell.exe', ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-Command', ps], 120000);
  const ok = fs.existsSync(marker);
  try { fs.rmSync(dir, { recursive: true, force: true }); } catch (_) { /* egal */ }
  if (ok) return { ok: true };
  return { ok: false, reason: r.err ? 'Abgebrochen – ohne Admin-Bestätigung kann Windows die Regel nicht setzen.' : 'Regel konnte nicht gesetzt werden.' };
}

module.exports = { status, allow, evaluate, statusScript, allowScript, RULE_NAME };
