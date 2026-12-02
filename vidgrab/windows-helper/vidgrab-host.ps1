# VidGrab – Windows-Helfer (Native-Messaging-Host)
#
# Wird vom Browser gestartet, wenn VidGrab ein Video am PC abspielen soll, und startet dann
# VLC, mpv oder ein eigenes Programm mit der Video-Adresse. Sonst tut der Helfer nichts:
# kein Hintergrunddienst, keine Internetverbindung.
#
# Protokoll (Native Messaging): je Nachricht 4 Byte Länge (Little Endian) + UTF-8-JSON.
# Wichtig: Dieses Skript darf nichts anderes auf die Standardausgabe schreiben.

$ErrorActionPreference = 'Stop'
$HelperVersion = '1.1'

$stdin = [Console]::OpenStandardInput()
$stdout = [Console]::OpenStandardOutput()

function Read-Exact([int]$Count) {
  $buffer = New-Object byte[] $Count
  $offset = 0
  while ($offset -lt $Count) {
    $n = $stdin.Read($buffer, $offset, $Count - $offset)
    if ($n -le 0) { return $null }
    $offset += $n
  }
  return , $buffer
}

function Read-Message {
  $header = Read-Exact 4
  if ($null -eq $header) { return $null }
  $length = [BitConverter]::ToInt32($header, 0)
  if ($length -le 0 -or $length -gt 1048576) { return $null }
  $body = Read-Exact $length
  if ($null -eq $body) { return $null }
  return ([Text.Encoding]::UTF8.GetString($body) | ConvertFrom-Json)
}

function Send-Message($Data) {
  $json = ConvertTo-Json -InputObject $Data -Compress -Depth 5
  $bytes = [Text.Encoding]::UTF8.GetBytes($json)
  $header = [BitConverter]::GetBytes([int32]$bytes.Length)
  $stdout.Write($header, 0, 4)
  $stdout.Write($bytes, 0, $bytes.Length)
  $stdout.Flush()
}

function Get-CleanText($Value, [int]$Max) {
  $text = ([string]$Value -replace '[\x00-\x1f"]', ' ').Trim()
  if ($text.Length -gt $Max) { $text = $text.Substring(0, $Max) }
  return $text
}

function Test-WebUrl([string]$Url) {
  if ([string]::IsNullOrEmpty($Url) -or $Url.Length -gt 8192) { return $false }
  if ($Url -notmatch '^https?://') { return $false }
  if ($Url -match '[\x00-\x20"]') { return $false }
  $parsed = $null
  return [Uri]::TryCreate($Url, [UriKind]::Absolute, [ref]$parsed)
}

function Find-FirstFile([string[]]$Candidates) {
  foreach ($c in $Candidates) {
    if ($c -and (Test-Path -LiteralPath $c -PathType Leaf)) { return $c }
  }
  return $null
}

function Find-Vlc {
  $candidates = New-Object System.Collections.Generic.List[string]
  foreach ($key in @('HKLM:\SOFTWARE\VideoLAN\VLC', 'HKLM:\SOFTWARE\WOW6432Node\VideoLAN\VLC', 'HKCU:\SOFTWARE\VideoLAN\VLC')) {
    $item = Get-ItemProperty -Path $key -ErrorAction SilentlyContinue
    if ($item) {
      if ($item.'(default)') { $candidates.Add([string]$item.'(default)') }
      if ($item.InstallDir) { $candidates.Add((Join-Path ([string]$item.InstallDir) 'vlc.exe')) }
    }
  }
  if ($env:ProgramFiles) { $candidates.Add((Join-Path $env:ProgramFiles 'VideoLAN\VLC\vlc.exe')) }
  if (${env:ProgramFiles(x86)}) { $candidates.Add((Join-Path ${env:ProgramFiles(x86)} 'VideoLAN\VLC\vlc.exe')) }
  $cmd = Get-Command 'vlc.exe' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($cmd) { $candidates.Add($cmd.Path) }
  return Find-FirstFile $candidates.ToArray()
}

function Find-Mpv {
  $cmd = Get-Command 'mpv.exe' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($cmd) { return $cmd.Path }
  $candidates = @()
  if ($env:LOCALAPPDATA) { $candidates += (Join-Path $env:LOCALAPPDATA 'Programs\mpv\mpv.exe') }
  if ($env:USERPROFILE) { $candidates += (Join-Path $env:USERPROFILE 'scoop\apps\mpv\current\mpv.exe') }
  if ($env:ProgramFiles) { $candidates += (Join-Path $env:ProgramFiles 'mpv\mpv.exe') }
  $candidates += 'C:\mpv\mpv.exe'
  return Find-FirstFile $candidates
}

# Ein Argument für die Windows-Befehlszeile in Anführungszeichen setzen.
function ConvertTo-Argument([string]$Value) {
  $v = $Value -replace '[\x00-\x1f"]', ' '
  $v = $v -replace '(\\+)$', '$1$1'
  return '"' + $v + '"'
}

# Startet den Player losgelöst vom Browser. Über WMI gestartet gehört er nicht zum
# Job-Objekt des Browsers und bleibt offen, wenn der Browser den Helfer beendet.
# Stufen: WMI mit Fensteroption -> WMI ohne -> Start-Process (Notlösung).
function Start-Detached([string]$Exe, [string[]]$Arguments) {
  $argLine = ($Arguments | ForEach-Object { ConvertTo-Argument $_ }) -join ' '
  $commandLine = (ConvertTo-Argument $Exe) + ' ' + $argLine
  $attempts = New-Object System.Collections.Generic.List[hashtable]
  try {
    $startupClass = Get-CimClass -ClassName Win32_ProcessStartup
    $startup = New-CimInstance -CimClass $startupClass -ClientOnly -Property @{ ShowWindow = [uint16]1 }
    $attempts.Add(@{ CommandLine = $commandLine; CurrentDirectory = (Split-Path -Parent $Exe); ProcessStartupInformation = $startup })
  } catch { }
  $attempts.Add(@{ CommandLine = $commandLine; CurrentDirectory = (Split-Path -Parent $Exe) })
  foreach ($cimArgs in $attempts) {
    try {
      $result = Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments $cimArgs
      if ($result.ReturnValue -eq 0) { return }
    } catch { }
  }
  Start-Process -FilePath $Exe -ArgumentList $argLine
}

# VLC-Version aus der Datei lesen (z. B. 3.0.21); $null, wenn unbekannt.
function Get-VlcVersion([string]$Exe) {
  try {
    $info = (Get-Item -LiteralPath $Exe).VersionInfo
    $text = [string]$info.ProductVersion + ' ' + [string]$info.FileVersion
    $m = [regex]::Match($text, '(\d+)[.,](\d+)[.,](\d+)')
    if ($m.Success) { return [version]('{0}.{1}.{2}' -f $m.Groups[1].Value, $m.Groups[2].Value, $m.Groups[3].Value) }
  } catch { }
  return $null
}

function Invoke-Play($Msg) {
  $url = [string]$Msg.url
  if (-not (Test-WebUrl $url)) { return @{ ok = $false; error = 'Ungültige Video-Adresse.' } }
  $title = Get-CleanText $Msg.title 200
  $referer = [string]$Msg.referer
  if ($referer -and -not (Test-WebUrl $referer)) { $referer = '' }
  $userAgent = Get-CleanText $Msg.userAgent 500
  $arguments = @()
  $note = ''
  # Bildverbesserung (NVIDIA RTX) – nur feste Schalter, keine freien Optionen aus dem Browser
  $enhance = $Msg.enhance
  $superResolution = [bool]($enhance -and $enhance.superResolution)
  $rtxHdr = [bool]($enhance -and $enhance.hdr)
  $smoothMotion = [bool]($enhance -and $enhance.smoothMotion)

  switch ([string]$Msg.player) {
    'mpv' {
      $exe = Find-Mpv
      if (-not $exe) { return @{ ok = $false; error = 'mpv wurde nicht gefunden. mpv installieren (für YouTube zusätzlich yt-dlp) oder in den Einstellungen VLC wählen.' } }
      if ($title) { $arguments += "--force-media-title=$title" }
      if ($referer) { $arguments += "--referrer=$referer" }
      if ($userAgent) { $arguments += "--user-agent=$userAgent" }
      if ($superResolution -or $rtxHdr) {
        # RTX Video über den D3D11-Videoprozessor (mpv ab 0.38)
        $vpp = @()
        if ($superResolution) { $vpp += 'format=nv12', 'scale=2', 'scaling-mode=nvidia' }
        if ($rtxHdr) { $vpp += 'nvidia-true-hdr' }
        $arguments += '--hwdec=d3d11va', '--vo=gpu-next', '--gpu-api=d3d11', ('--vf=d3d11vpp=' + ($vpp -join ':'))
      }
      if ($smoothMotion) {
        $arguments += '--video-sync=display-resample', '--interpolation', '--tscale=oversample'
      }
      $name = 'mpv'
    }
    'custom' {
      $exe = [string]$Msg.playerPath
      if (-not $exe -or $exe -notmatch '\.exe$' -or -not (Test-Path -LiteralPath $exe -PathType Leaf)) {
        return @{ ok = $false; error = 'Das eingestellte Programm wurde nicht gefunden: ' + $exe }
      }
      $name = [IO.Path]::GetFileNameWithoutExtension($exe)
    }
    default {
      $exe = Find-Vlc
      if (-not $exe) { return @{ ok = $false; error = 'VLC wurde nicht gefunden. Bitte VLC von videolan.org installieren.' } }
      if ($title) { $arguments += "--meta-title=$title" }
      if ($referer) { $arguments += "--http-referrer=$referer" }
      if ($userAgent) { $arguments += "--http-user-agent=$userAgent" }
      if ($superResolution -or $rtxHdr) {
        # Ältere VLC-Versionen brechen bei unbekannten Optionen ab -> erst ab 3.0.21 setzen
        $vlcVersion = Get-VlcVersion $exe
        if ($null -eq $vlcVersion -or $vlcVersion -ge [version]'3.0.21') {
          $arguments += '--vout=direct3d11'
          if ($superResolution) { $arguments += '--d3d11-upscale-mode=super' }
          if ($rtxHdr) { $arguments += '--d3d11-hdr-mode=generate' }
        } else {
          $note = "VLC $vlcVersion ist zu alt für RTX Video (ab 3.0.21) – startet ohne Bildverbesserung."
        }
      }
      if ($smoothMotion) {
        if ($note) { $note += ' ' }
        $note += 'Bewegungsglättung gibt es nur mit mpv.'
      }
      $name = 'VLC'
    }
  }

  $arguments += $url
  Start-Detached $exe $arguments
  $result = @{ ok = $true; player = $name }
  if ($note) { $result.note = $note }
  return $result
}

try {
  $msg = Read-Message
  if ($null -eq $msg) { exit 0 }
  switch ([string]$msg.action) {
    'ping' {
      Send-Message @{ ok = $true; version = $HelperVersion; players = @{ vlc = [bool](Find-Vlc); mpv = [bool](Find-Mpv) } }
    }
    'play' {
      Send-Message (Invoke-Play $msg)
    }
    default {
      Send-Message @{ ok = $false; error = 'Unbekannte Aktion.' }
    }
  }
} catch {
  try { Send-Message @{ ok = $false; error = 'Fehler im Windows-Helfer: ' + $_.Exception.Message } } catch { }
}
