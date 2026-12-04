# Development loop for the Tauri app.
#
# The frontend is served from a local static server and the webview is pointed at
# it, so editing HTML/CSS/JS needs only a refresh. Rebuilding Rust for every style
# tweak took 10-20 minutes; this brings it to about a second.
#
# Usage:  dev.ps1           start the dev server and launch the app
#         dev.ps1 -Sync     copy workspace sources to the build tree first
param([switch]$Sync)

$ErrorActionPreference = "Continue"
$root = Join-Path $env:LOCALAPPDATA "oulu-tauri"
$tc   = Join-Path $env:USERPROFILE ".rustup\toolchains\stable-x86_64-pc-windows-msvc"
$env:PATH = (Join-Path $tc "bin") + ";" + $env:USERPROFILE + "\.cargo\bin;" + $env:PATH
$env:HTTPS_PROXY = "http://127.0.0.1:17779"
$env:RUST_LOG = "info"

if ($Sync) {
    $src = "\\wsl.localhost\Ubuntu\home\weichongyong\codespace\oulu-client\tauri"
    Copy-Item "$src\src\*" "$root\src\" -Force
    Copy-Item "$src\src-tauri\src\*.rs" "$root\src-tauri\src\" -Force
    Copy-Item "$src\src-tauri\tauri.conf.json" "$root\src-tauri\" -Force
    Write-Output "sources synced"
}

# Free the port so a stale server cannot make listen fail.
Get-Process node -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Get-Process oulu -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Seconds 1

$port = 5291
Start-Process -FilePath "C:\nvm4w\nodejs\node.exe" `
    -ArgumentList @((Join-Path $root "dev-serve.js"), (Join-Path $root "src"), "$port") `
    -WorkingDirectory $root `
    -RedirectStandardOutput "$root\dev-srv-out.txt" `
    -RedirectStandardError "$root\dev-srv-err.txt" | Out-Null
Start-Sleep -Seconds 2

try {
    $null = Invoke-WebRequest -Uri "http://127.0.0.1:$port/index.html" -TimeoutSec 5 -UseBasicParsing
    Write-Output "dev server ready on http://127.0.0.1:$port"
} catch {
    Write-Output ("dev server failed: " + $_.Exception.Message)
    Get-Content "$root\dev-srv-err.txt" -ErrorAction SilentlyContinue | Select-Object -First 5
    exit 1
}

# `--no-watch` avoids a Rust rebuild on every keystroke; the frontend is served
# live, which is the part being edited most.
Set-Location "$root\src-tauri"
& cargo-tauri dev --no-watch
