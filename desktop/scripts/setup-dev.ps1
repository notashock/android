<#
  One-time setup of a Windows PC to build and run AnantPlay for Windows.
  Installs (with winget, per user where possible): Git, Rust (rustup, MSVC toolchain), Visual Studio 2022 Build Tools
  (C++ workload, the linker Rust needs), WebView2 Runtime, Node.js LTS (for the Tauri CLI via npx), Go (WARP helper),
  7-Zip; then downloads mpv, uosc and ffmpeg into desktop/app/resources.
  Run in PowerShell:  powershell -ExecutionPolicy Bypass -File desktop\scripts\setup-dev.ps1
  Re-running is safe: winget skips what is already installed.
#>
$ErrorActionPreference = 'Continue'
function Install($id, $extra = @()) {
  Write-Host "== $id"
  winget install --id $id -e --accept-source-agreements --accept-package-agreements --silent @extra
}
Install 'Git.Git'
Install 'Rustlang.Rustup'
Install 'Microsoft.VisualStudio.2022.BuildTools' @('--override', '--quiet --wait --norestart --add Microsoft.VisualStudio.Workload.VCTools --includeRecommended')
Install 'Microsoft.EdgeWebView2Runtime'
Install 'OpenJS.NodeJS.LTS'
Install 'GoLang.Go'
Install '7zip.7zip'

# winget changes PATH for new shells only: pick the new entries up here
$env:Path = [Environment]::GetEnvironmentVariable('Path', 'Machine') + ';' + [Environment]::GetEnvironmentVariable('Path', 'User')
$env:Path += ";$env:USERPROFILE\.cargo\bin;$env:ProgramFiles\7-Zip;$env:ProgramFiles\Go\bin"

rustup default stable-msvc
rustup update stable
& (Join-Path $PSScriptRoot 'fetch-tools.ps1')

Write-Host ''
Write-Host 'Ready. Next:'
Write-Host '  cd desktop'
Write-Host '  cargo test -p anant-core          # unit tests'
Write-Host '  cd app; npx --yes @tauri-apps/cli@2 dev     # run the app'
Write-Host '  cd app; npx --yes @tauri-apps/cli@2 build   # installer in desktop\target\release\bundle'
