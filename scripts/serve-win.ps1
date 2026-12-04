# Starts the dev static server on a free port and verifies it answers.
$root = Join-Path $env:LOCALAPPDATA "oulu-tauri"
$port = 5291

# Anything still holding a previous port must go, or listen fails with EADDRINUSE
# and the connection test reports a false "unreachable".
Get-Process node -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Seconds 1

$serve = Join-Path $root "dev-serve.js"
Start-Process -FilePath "C:\nvm4w\nodejs\node.exe" `
    -ArgumentList @($serve, (Join-Path $root "src"), "$port") `
    -WorkingDirectory $root `
    -RedirectStandardOutput "$root\srv-out.txt" `
    -RedirectStandardError "$root\srv-err.txt"

Start-Sleep -Seconds 3
Write-Output "--- stdout ---"
Get-Content "$root\srv-out.txt" -ErrorAction SilentlyContinue | Select-Object -First 2
Write-Output "--- stderr ---"
Get-Content "$root\srv-err.txt" -ErrorAction SilentlyContinue | Select-Object -First 3

try {
    $r = Invoke-WebRequest -Uri "http://127.0.0.1:$port/index.html" -TimeoutSec 5 -UseBasicParsing
    Write-Output ("REACHABLE HTTP " + $r.StatusCode + " (" + $r.Content.Length + " bytes)")
} catch {
    Write-Output ("UNREACHABLE " + $_.Exception.Message)
}
