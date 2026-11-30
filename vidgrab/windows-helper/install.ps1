# VidGrab – Windows-Helfer installieren
# Nur für den aktuellen Benutzer, keine Administratorrechte nötig.
# Kopiert den Helfer nach %LOCALAPPDATA%\VidGrab und meldet ihn bei Firefox,
# Chrome, Edge, Brave, Vivaldi und Chromium an (Registry unter HKCU).

$ErrorActionPreference = 'Stop'
$HostName = 'vidgrab.player'
$ChromiumExtensionId = 'dcmdgkmamigfepfiffghbapkjijldakh'
$FirefoxExtensionId = 'vidgrab@hexotronic.github.io'

$ChromiumRegistry = @(
  'HKCU:\Software\Google\Chrome\NativeMessagingHosts',
  'HKCU:\Software\Chromium\NativeMessagingHosts',
  'HKCU:\Software\Microsoft\Edge\NativeMessagingHosts',
  'HKCU:\Software\BraveSoftware\Brave-Browser\NativeMessagingHosts',
  'HKCU:\Software\Vivaldi\NativeMessagingHosts'
)
$FirefoxRegistry = 'HKCU:\Software\Mozilla\NativeMessagingHosts'

function New-RegistryKey([string]$Path) {
  $parts = $Path -split '\\'
  $current = $parts[0]
  for ($i = 1; $i -lt $parts.Length; $i++) {
    $current = $current + '\' + $parts[$i]
    if (-not (Test-Path -LiteralPath $current)) { New-Item -Path $current | Out-Null }
  }
}

function Set-HostRegistration([string]$Base, [string]$ManifestPath) {
  $key = $Base + '\' + $HostName
  New-RegistryKey $key
  Set-Item -LiteralPath $key -Value $ManifestPath
}

Write-Host ''
Write-Host 'VidGrab – Windows-Helfer wird installiert ...' -ForegroundColor Cyan

$target = Join-Path $env:LOCALAPPDATA 'VidGrab'
New-Item -ItemType Directory -Force -Path $target | Out-Null
foreach ($file in @('vidgrab-host.ps1', 'vidgrab-host.bat')) {
  $source = Join-Path $PSScriptRoot $file
  if (-not (Test-Path -LiteralPath $source)) { throw "Datei fehlt: $file (bitte das ZIP vollständig entpacken)" }
  Copy-Item -LiteralPath $source -Destination $target -Force
  Unblock-File -LiteralPath (Join-Path $target $file) -ErrorAction SilentlyContinue
}

$hostBat = Join-Path $target 'vidgrab-host.bat'
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)

$chromiumManifest = Join-Path $target 'vidgrab.player.chromium.json'
$chromiumData = [ordered]@{
  name            = $HostName
  description     = 'VidGrab: Videos in VLC oder mpv abspielen'
  path            = $hostBat
  type            = 'stdio'
  allowed_origins = @("chrome-extension://$ChromiumExtensionId/")
}
[IO.File]::WriteAllText($chromiumManifest, (ConvertTo-Json -InputObject $chromiumData -Depth 3), $utf8NoBom)

$firefoxManifest = Join-Path $target 'vidgrab.player.firefox.json'
$firefoxData = [ordered]@{
  name               = $HostName
  description        = 'VidGrab: Videos in VLC oder mpv abspielen'
  path               = $hostBat
  type               = 'stdio'
  allowed_extensions = @($FirefoxExtensionId)
}
[IO.File]::WriteAllText($firefoxManifest, (ConvertTo-Json -InputObject $firefoxData -Depth 3), $utf8NoBom)

foreach ($base in $ChromiumRegistry) { Set-HostRegistration $base $chromiumManifest }
Set-HostRegistration $FirefoxRegistry $firefoxManifest

Write-Host ''
Write-Host 'Fertig! Der Helfer ist installiert in:' -ForegroundColor Green
Write-Host "  $target"
Write-Host ''

# Gefundene Player anzeigen
. {
  $vlc = $null
  foreach ($c in @(
      (Join-Path $env:ProgramFiles 'VideoLAN\VLC\vlc.exe'),
      $(if (${env:ProgramFiles(x86)}) { Join-Path ${env:ProgramFiles(x86)} 'VideoLAN\VLC\vlc.exe' })
    )) {
    if ($c -and (Test-Path -LiteralPath $c)) { $vlc = $c; break }
  }
  if ($vlc) { Write-Host "VLC gefunden: $vlc" -ForegroundColor Green }
  else { Write-Host 'VLC nicht gefunden – bitte von https://www.videolan.org installieren (oder mpv nutzen).' -ForegroundColor Yellow }
  $mpv = Get-Command 'mpv.exe' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($mpv) { Write-Host "mpv gefunden: $($mpv.Path)" -ForegroundColor Green }
}

Write-Host ''
Write-Host 'Bitte den Browser einmal neu starten. Danach steht in VidGrab „In VLC öffnen“.'
