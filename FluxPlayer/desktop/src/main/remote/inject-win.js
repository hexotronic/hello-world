'use strict';
// Eingaben (Maus, Tastatur, Text) unter Windows einspeisen: ein dauerhaft laufender PowerShell-Prozess mit
// einer kleinen C#-Klasse (SendInput). Befehle zeilenweise über stdin – schnell, ohne Zusatzprogramme.
const { spawn } = require('child_process');

/** Tastennamen (KeyboardEvent.key) -> Windows Virtual-Key-Codes. */
const VK = {
  Enter: 0x0d, Backspace: 0x08, Tab: 0x09, Escape: 0x1b, Delete: 0x2e, Insert: 0x2d, Home: 0x24, End: 0x23,
  PageUp: 0x21, PageDown: 0x22, ArrowUp: 0x26, ArrowDown: 0x28, ArrowLeft: 0x25, ArrowRight: 0x27,
  Shift: 0xa0, Control: 0xa2, Alt: 0xa4, AltGraph: 0xa5, Meta: 0x5b, CapsLock: 0x14, ContextMenu: 0x5d,
  PrintScreen: 0x2c, Pause: 0x13, NumLock: 0x90, ScrollLock: 0x91, ' ': 0x20,
  F1: 0x70, F2: 0x71, F3: 0x72, F4: 0x73, F5: 0x74, F6: 0x75, F7: 0x76, F8: 0x77, F9: 0x78, F10: 0x79, F11: 0x7a, F12: 0x7b,
  AudioVolumeUp: 0xaf, AudioVolumeDown: 0xae, AudioVolumeMute: 0xad, MediaPlayPause: 0xb3, MediaTrackNext: 0xb0, MediaTrackPrevious: 0xb1
};

function vkFor(key) {
  if (key in VK) return VK[key];
  if (/^[a-z]$/.test(key)) return key.toUpperCase().charCodeAt(0);
  if (/^[0-9]$/.test(key)) return key.charCodeAt(0);
  return null; // sonstige Zeichen: Taste je nach Tastaturlayout (Befehl C)
}

const b64 = (s) => Buffer.from(s, 'utf8').toString('base64');

/**
 * Ereignis -> Befehle für den Helfer. rect = geteilter Bildschirm in physischen Pixeln {x, y, width, height}.
 * M x y (absolut) · R dx dy (relativ) · D/U b (Maustaste) · W v h (Mausrad, 120 = eine Rastung)
 * K vk 1|0 (Taste) · C base64 1|0 (Zeichen-Taste nach Layout) · T base64 (Text als Unicode)
 */
function toCommands(ev, rect) {
  const px = (x) => Math.round(rect.x + x * Math.max(0, rect.width - 1));
  const py = (y) => Math.round(rect.y + y * Math.max(0, rect.height - 1));
  const at = ev.x !== undefined ? [`M ${px(ev.x)} ${py(ev.y)}`] : [];
  switch (ev.t) {
    case 'move': return at;
    case 'rel': return [`R ${Math.round(ev.dx * rect.width)} ${Math.round(ev.dy * rect.height)}`];
    case 'down': return [...at, `D ${ev.b}`];
    case 'up': return [...at, `U ${ev.b}`];
    case 'wheel': return [...at, `W ${Math.round(-ev.dy * 120)} ${Math.round(ev.dx * 120)}`];
    case 'key': {
      const vk = vkFor(ev.key);
      if (vk !== null) return [`K ${vk} ${ev.down ? 1 : 0}`];
      return [`C ${b64(ev.key)} ${ev.down ? 1 : 0}`];
    }
    case 'text': return [`T ${b64(ev.s)}`];
    default: return []; // 'nav' (Zurück/Home) gibt es nur auf Android
  }
}

const CS = String.raw`
using System;
using System.Runtime.InteropServices;
public static class FluxInput {
  [StructLayout(LayoutKind.Sequential)] public struct MOUSEINPUT { public int dx; public int dy; public uint mouseData; public uint dwFlags; public uint time; public IntPtr dwExtraInfo; }
  [StructLayout(LayoutKind.Sequential)] public struct KEYBDINPUT { public ushort wVk; public ushort wScan; public uint dwFlags; public uint time; public IntPtr dwExtraInfo; }
  [StructLayout(LayoutKind.Sequential)] public struct HARDWAREINPUT { public uint uMsg; public ushort wParamL; public ushort wParamH; }
  [StructLayout(LayoutKind.Explicit)] public struct InputUnion { [FieldOffset(0)] public MOUSEINPUT mi; [FieldOffset(0)] public KEYBDINPUT ki; [FieldOffset(0)] public HARDWAREINPUT hi; }
  [StructLayout(LayoutKind.Sequential)] public struct INPUT { public uint type; public InputUnion u; }
  [StructLayout(LayoutKind.Sequential)] public struct POINT { public int X; public int Y; }
  [DllImport("user32.dll", SetLastError = true)] static extern uint SendInput(uint n, INPUT[] inputs, int size);
  [DllImport("user32.dll")] static extern int GetSystemMetrics(int i);
  [DllImport("user32.dll")] static extern bool SetProcessDPIAware();
  [DllImport("user32.dll")] static extern bool SetProcessDpiAwarenessContext(IntPtr v);
  [DllImport("user32.dll")] static extern uint MapVirtualKey(uint code, uint type);
  [DllImport("user32.dll")] static extern short VkKeyScan(char c);
  [DllImport("user32.dll")] static extern bool GetCursorPos(out POINT p);
  static int Size = Marshal.SizeOf(typeof(INPUT));
  public static void Init() { try { if (!SetProcessDpiAwarenessContext(new IntPtr(-4))) SetProcessDPIAware(); } catch { SetProcessDPIAware(); } }
  static void Send(params INPUT[] i) { SendInput((uint)i.Length, i, Size); }
  static INPUT Mouse(int dx, int dy, uint data, uint flags) { var i = new INPUT(); i.type = 0; i.u.mi.dx = dx; i.u.mi.dy = dy; i.u.mi.mouseData = data; i.u.mi.dwFlags = flags; return i; }
  public static void MoveTo(int x, int y) {
    int vx = GetSystemMetrics(76), vy = GetSystemMetrics(77), vw = GetSystemMetrics(78), vh = GetSystemMetrics(79);
    int nx = (int)Math.Round((x - vx) * 65535.0 / Math.Max(1, vw - 1));
    int ny = (int)Math.Round((y - vy) * 65535.0 / Math.Max(1, vh - 1));
    Send(Mouse(nx, ny, 0, 0x0001 | 0x8000 | 0x4000));
  }
  public static void MoveBy(int dx, int dy) { POINT p; GetCursorPos(out p); MoveTo(p.X + dx, p.Y + dy); }
  public static void Button(int b, bool down) {
    uint f = b == 0 ? (down ? 0x0002u : 0x0004u) : b == 2 ? (down ? 0x0008u : 0x0010u) : (down ? 0x0020u : 0x0040u);
    Send(Mouse(0, 0, 0, f));
  }
  public static void Wheel(int v, int h) { if (v != 0) Send(Mouse(0, 0, unchecked((uint)v), 0x0800)); if (h != 0) Send(Mouse(0, 0, unchecked((uint)h), 0x1000)); }
  static bool Extended(int vk) {
    switch (vk) { case 0x21: case 0x22: case 0x23: case 0x24: case 0x25: case 0x26: case 0x27: case 0x28: case 0x2C: case 0x2D: case 0x2E:
      case 0x5B: case 0x5C: case 0x5D: case 0x6F: case 0x90: case 0xA3: case 0xA5: return true; }
    return false;
  }
  public static void Key(int vk, bool down) {
    var i = new INPUT(); i.type = 1; i.u.ki.wVk = (ushort)vk; i.u.ki.wScan = (ushort)MapVirtualKey((uint)vk, 0);
    i.u.ki.dwFlags = (down ? 0u : 2u) | (Extended(vk) ? 1u : 0u); Send(i);
  }
  public static void KeyChar(string s, bool down) {
    if (s.Length == 0) return; short r = VkKeyScan(s[0]); if (r == -1) { if (down) Text(s); return; }
    Key(r & 0xFF, down);
  }
  public static void Text(string s) {
    foreach (char c in s) {
      if (c == '\n') { Key(0x0D, true); Key(0x0D, false); continue; }
      var d = new INPUT(); d.type = 1; d.u.ki.wScan = c; d.u.ki.dwFlags = 4;
      var u = new INPUT(); u.type = 1; u.u.ki.wScan = c; u.u.ki.dwFlags = 4 | 2;
      Send(d, u);
    }
  }
}`;

/** PowerShell-Skript des Helfers (liest Befehle von stdin). */
function helperScript() {
  return `$ErrorActionPreference = 'Stop'
Add-Type -TypeDefinition @'
${CS}
'@
[FluxInput]::Init()
[Console]::Out.WriteLine('ready')
[Console]::Out.Flush()
while ($true) {
  $line = [Console]::In.ReadLine()
  if ($line -eq $null -or $line -eq 'Q') { exit 0 }
  $p = $line.Split(' ')
  try {
    switch ($p[0]) {
      'M' { [FluxInput]::MoveTo([int]$p[1], [int]$p[2]) }
      'R' { [FluxInput]::MoveBy([int]$p[1], [int]$p[2]) }
      'D' { [FluxInput]::Button([int]$p[1], $true) }
      'U' { [FluxInput]::Button([int]$p[1], $false) }
      'W' { [FluxInput]::Wheel([int]$p[1], [int]$p[2]) }
      'K' { [FluxInput]::Key([int]$p[1], $p[2] -eq '1') }
      'C' { [FluxInput]::KeyChar([Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($p[1])), $p[2] -eq '1') }
      'T' { [FluxInput]::Text([Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($p[1]))) }
    }
  } catch { [Console]::Error.WriteLine($_.Exception.Message) }
}
`;
}

/**
 * Merkt sich gedrückte Tasten/Maustasten, damit beim Beenden nichts „hängen“ bleibt (z. B. Strg gedrückt).
 */
class PressedState {
  constructor() { this.keys = new Set(); this.buttons = new Set(); }
  track(cmd) {
    const [c, a, b] = cmd.split(' ');
    if (c === 'K' || c === 'C') { if (b === '1') this.keys.add(c + ' ' + a); else this.keys.delete(c + ' ' + a); }
    if (c === 'D') this.buttons.add(a);
    if (c === 'U') this.buttons.delete(a);
  }
  releaseAll() {
    const out = [...this.keys].map((k) => k + ' 0').concat([...this.buttons].map((b) => 'U ' + b));
    this.keys.clear();
    this.buttons.clear();
    return out;
  }
}

/** Echte Einspeisung (Windows). */
class WinInjector {
  constructor(spawnFn = spawn) {
    this.spawn = spawnFn;
    this.proc = null;
    this.ready = false;
    this.queue = [];
    this.pressed = new PressedState();
    this.errors = [];
    this.available = true;
  }
  start() {
    const script = Buffer.from(helperScript(), 'utf16le').toString('base64');
    this.proc = this.spawn('powershell.exe', ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-EncodedCommand', script], { windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'] });
    this.proc.stdout.on('data', (d) => {
      if (!this.ready && String(d).includes('ready')) {
        this.ready = true;
        for (const c of this.queue.splice(0)) this.proc.stdin.write(c + '\n');
      }
    });
    this.proc.stderr.on('data', (d) => { this.errors.push(String(d).trim()); if (this.errors.length > 20) this.errors.shift(); });
    this.proc.on('error', (e) => { this.available = false; this.errors.push(e.message); });
    this.proc.on('exit', () => { this.proc = null; this.ready = false; });
    this.proc.stdin.on('error', () => {});
    return this;
  }
  send(cmds) {
    for (const c of cmds) {
      this.pressed.track(c);
      if (this.proc && this.ready) this.proc.stdin.write(c + '\n');
      else if (this.proc && this.queue.length < 200) this.queue.push(c);
    }
  }
  stop() {
    if (!this.proc) return;
    this.send(this.pressed.releaseAll());
    try { this.proc.stdin.write('Q\n'); this.proc.stdin.end(); } catch (_) { /* schon zu */ }
    const p = this.proc;
    setTimeout(() => { try { p.kill(); } catch (_) { /* schon zu */ } }, 1500);
    this.proc = null;
  }
}

/** Ohne Windows (Tests, Linux): Befehle nur aufzeichnen. */
class RecordingInjector {
  constructor() { this.commands = []; this.pressed = new PressedState(); this.available = true; }
  start() { return this; }
  send(cmds) { for (const c of cmds) { this.pressed.track(c); this.commands.push(c); } if (this.commands.length > 5000) this.commands.splice(0, 1000); }
  stop() { this.send(this.pressed.releaseAll()); }
}

module.exports = { VK, vkFor, toCommands, helperScript, PressedState, WinInjector, RecordingInjector };
