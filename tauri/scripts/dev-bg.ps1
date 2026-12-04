# Starts the dev loop detached so it keeps running after this call returns.
$ErrorActionPreference = "Continue"
$root = Join-Path $env:LOCALAPPDATA "oulu-tauri"
$tc   = Join-Path $env:USERPROFILE ".rustup\toolchains\stable-x86_64-pc-windows-msvc"
$env:PATH = (Join-Path $tc "bin") + ";" + $env:USERPROFILE + "\.cargo\bin;" + $env:PATH
$env:HTTPS_PROXY = "http://127.0.0.1:17779"
$env:RUST_LOG = "info"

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
    Write-Output "server ok"
} catch {
    Write-Output "server failed"; exit 1
}

# Detached: the process must outlive this script, because the app is the thing the
# user interacts with. Its output goes to a file instead of a console.
Start-Process -FilePath (Join-Path $env:USERPROFILE ".cargo\bin\cargo-tauri.exe") `
    -ArgumentList @("dev","--no-watch") `
    -WorkingDirectory "$root\src-tauri" `
    -RedirectStandardOutput "$root\dev-out.txt" `
    -RedirectStandardError "$root\dev-err.txt" | Out-Null
Write-Output "tauri dev launched"
