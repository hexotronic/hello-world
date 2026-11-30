# VidGrab – Windows-Helfer entfernen (Registry-Einträge und %LOCALAPPDATA%\VidGrab)

$ErrorActionPreference = 'Continue'
$HostName = 'vidgrab.player'
$keys = @(
  'HKCU:\Software\Google\Chrome\NativeMessagingHosts',
  'HKCU:\Software\Chromium\NativeMessagingHosts',
  'HKCU:\Software\Microsoft\Edge\NativeMessagingHosts',
  'HKCU:\Software\BraveSoftware\Brave-Browser\NativeMessagingHosts',
  'HKCU:\Software\Vivaldi\NativeMessagingHosts',
  'HKCU:\Software\Mozilla\NativeMessagingHosts'
)
foreach ($base in $keys) {
  $key = $base + '\' + $HostName
  if (Test-Path -LiteralPath $key) { Remove-Item -LiteralPath $key -Force }
}

$target = Join-Path $env:LOCALAPPDATA 'VidGrab'
if (Test-Path -LiteralPath $target) { Remove-Item -LiteralPath $target -Recurse -Force }

Write-Host ''
Write-Host 'VidGrab-Windows-Helfer wurde entfernt.' -ForegroundColor Green
