<#
  Puts the programs AnantPlay runs next to it into desktop/app/resources/, where the installer picks them up:
    mpv/        the player (shinchiro's Windows build) + uosc's icon font + our config in mpv/portable_config
    ffmpeg/     ffmpeg.exe for downloads (BtbN's static build)
    warp/       warp.exe, the Cloudflare WARP helper built from ../warp with Go (skipped if Go is missing)
  Run from anywhere:  powershell -ExecutionPolicy Bypass -File desktop\scripts\fetch-tools.ps1
  Needs 7-Zip (7z.exe) on PATH or in Program Files to unpack mpv.
#>
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # Invoke-WebRequest is many times slower with the progress bar
$root = Split-Path -Parent $PSScriptRoot           # desktop/
$res = Join-Path $root 'app\resources'
$tmp = Join-Path $env:TEMP 'anantplay-tools'
New-Item -ItemType Directory -Force $res, $tmp | Out-Null
$headers = @{ 'User-Agent' = 'anantplay-build' }
if ($env:GITHUB_TOKEN) { $headers['Authorization'] = "Bearer $env:GITHUB_TOKEN" }

# The newest release that has the file: a release just published may still be waiting for its files, so older ones are tried next
function Latest-Asset($repo, $pattern) {
  $latest = Invoke-RestMethod -Headers $headers "https://api.github.com/repos/$repo/releases/latest"
  $a = $latest.assets | Where-Object { $_.name -match $pattern } | Select-Object -First 1
  $tag = $latest.tag_name
  if (-not $a) {
    $recent = Invoke-RestMethod -Headers $headers "https://api.github.com/repos/$repo/releases?per_page=20"
    foreach ($rel in $recent) {
      if ($rel.prerelease) { continue }
      $a = $rel.assets | Where-Object { $_.name -match $pattern } | Select-Object -First 1
      if ($a) { $tag = $rel.tag_name; break }
    }
  }
  if (-not $a) { throw "No asset like $pattern in the recent releases of $repo" }
  Write-Host "  $repo ${tag}: $($a.name)"
  return $a.browser_download_url
}
function Get-File($url, $name) {
  $out = Join-Path $tmp $name
  Invoke-WebRequest -Headers $headers $url -OutFile $out
  return $out
}
$7z = (Get-Command 7z -ErrorAction SilentlyContinue).Source
if (-not $7z) { $7z = @("$env:ProgramFiles\7-Zip\7z.exe", "${env:ProgramFiles(x86)}\7-Zip\7z.exe") | Where-Object { Test-Path $_ } | Select-Object -First 1 }
if (-not $7z) { throw '7-Zip is needed to unpack mpv: winget install 7zip.7zip' }

Write-Host 'mpv'
$mpvDir = Join-Path $res 'mpv'
Remove-Item -Recurse -Force $mpvDir -ErrorAction SilentlyContinue
$archive = Get-File (Latest-Asset 'shinchiro/mpv-winbuild-cmake' '^mpv-x86_64-\d{8}-git-[0-9a-f]+\.7z$') 'mpv.7z'
& $7z x -y "-o$mpvDir" $archive | Out-Null
Remove-Item -Recurse -Force (Join-Path $mpvDir 'installer'), (Join-Path $mpvDir 'doc') -ErrorAction SilentlyContinue

Write-Host 'uosc'
$conf = Join-Path $mpvDir 'portable_config'
New-Item -ItemType Directory -Force $conf, (Join-Path $conf 'script-opts') | Out-Null
$zip = Get-File (Latest-Asset 'tomasklaen/uosc' '^uosc\.zip$') 'uosc.zip'
Expand-Archive -Force $zip $conf            # scripts/uosc, fonts/
Remove-Item -Recurse -Force (Join-Path $conf 'scripts\uosc')   # only its icon font is used: the script kept a processor core busy
Copy-Item (Join-Path $root 'player\mpv.conf') $conf -Force
Copy-Item (Join-Path $root 'player\input.conf') $conf -Force
Copy-Item (Join-Path $root 'player\anantplayer.lua') (Join-Path $conf 'scripts') -Force

Write-Host 'ffmpeg'
$ffDir = Join-Path $res 'ffmpeg'
New-Item -ItemType Directory -Force $ffDir | Out-Null
$zip = Get-File (Latest-Asset 'BtbN/FFmpeg-Builds' '^ffmpeg-(master-latest|N-\d+-g[0-9a-f]+)-win64-gpl\.zip$') 'ffmpeg.zip'
Expand-Archive -Force $zip (Join-Path $tmp 'ffmpeg')
Copy-Item (Get-ChildItem -Recurse (Join-Path $tmp 'ffmpeg') -Filter ffmpeg.exe | Select-Object -First 1).FullName $ffDir -Force

Write-Host 'warp'
$go = Get-Command go -ErrorAction SilentlyContinue
if ($go) {
  $warpDir = Join-Path $res 'warp'
  New-Item -ItemType Directory -Force $warpDir | Out-Null
  Push-Location (Join-Path (Split-Path -Parent $root) 'warp')
  $env:CGO_ENABLED = '0'; $env:GOOS = 'windows'; $env:GOARCH = 'amd64'
  # needs Go 1.27 or later on Windows (see warp/goversion_windows.go)
  go build -trimpath -ldflags '-s -w -H windowsgui' -o (Join-Path $warpDir 'warp.exe') .
  $ok = $LASTEXITCODE -eq 0
  Pop-Location
  if (-not $ok) { throw 'Building warp.exe failed (Go 1.27 or later is needed: winget upgrade GoLang.Go)' }
} else {
  Write-Warning 'Go is not installed: WARP will be missing (winget install GoLang.Go)'
}
Write-Host "Done: $res"
