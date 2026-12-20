<#
.SYNOPSIS
  Serves the verifier backend (:8011) and the merchant console (:3000) on the LAN. Re-run it on any network.

.DESCRIPTION
  1. Detects this laptop's Wi-Fi IPv4 (override with -Ip).
  2. Stops only the processes already listening on the backend / console ports.
  3. Rebuilds the console with NEXT_PUBLIC_API_URL=http://<ip>:8011 (the URL is baked in at build time).
  4. Starts the backend (demo mode, CORS for http://localhost:3000 and http://<ip>:3000) and the console, both
     bound to 0.0.0.0 and left running in the background. Logs go to $env:TEMP\vixion_*.log.
  5. Creates a demo reviewer account (random password in backend-verifier\.demo-account.txt, gitignored; the backend shows it
     on the sign-in page in demo mode), and the first admin (random password, saved to backend-verifier\.demo-login.txt, gitignored) when no user exists.
  6. Prints the URLs and the command that builds the phone app with the same verifier default. The app's verifier
     URL can also be edited at runtime in the app; that value persists on the phone.

  Windows Firewall: a "Public" Wi-Fi profile blocks inbound connections from the phone. If the phone cannot reach the
  laptop, run once from an elevated shell:  .\scripts\serve-lan.ps1 -OpenFirewall
#>
param(
    [string]$Ip,
    [int]$ApiPort = 8011,
    [int]$ConsolePort = 3000,
    [switch]$SkipBuild,
    [switch]$OpenFirewall
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot

if (-not $Ip) {
    $candidates = Get-NetIPAddress -AddressFamily IPv4 |
        Where-Object { $_.InterfaceAlias -match 'Wi-?Fi|Wireless|WLAN' -and $_.IPAddress -notlike '169.254.*' }
    $Ip = ($candidates | Select-Object -First 1).IPAddress
}
if (-not $Ip) { throw 'No Wi-Fi IPv4 address found. Connect to Wi-Fi or pass -Ip <address>.' }
Write-Host "Using laptop IPv4 $Ip"

# Stop only what is listening on our two ports, by PID.
foreach ($port in $ApiPort, $ConsolePort) {
    Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue |
        Select-Object -ExpandProperty OwningProcess -Unique | ForEach-Object {
            Write-Host "Stopping PID $_ on port $port"
            Stop-Process -Id $_ -Force
        }
}

if ($OpenFirewall) {
    foreach ($port in $ApiPort, $ConsolePort) {
        $name = "VIXION dev $port"
        if (-not (Get-NetFirewallRule -DisplayName $name -ErrorAction SilentlyContinue)) {
            New-NetFirewallRule -DisplayName $name -Direction Inbound -Action Allow -Protocol TCP -LocalPort $port -Profile Any | Out-Null
            Write-Host "Opened inbound TCP $port"
        }
    }
}

$apiUrl = "http://${Ip}:$ApiPort"
$consoleDir = Join-Path $root 'merchant-console'
if (-not $SkipBuild) {
    Push-Location $consoleDir
    try {
        $env:NEXT_PUBLIC_API_URL = $apiUrl
        npm run build
        if ($LASTEXITCODE -ne 0) { throw 'console build failed' }
    } finally { Pop-Location }
}

# Backend: demo mode, throw-away SQLite file under TEMP.
$env:VIXION_DEMO = '1'
$env:VIXION_DB_PATH = Join-Path $env:TEMP 'vixion_dev.db'
$env:VIXION_CORS_ORIGINS = "[`"http://localhost:$ConsolePort`",`"http://${Ip}:$ConsolePort`"]"
$roots = Join-Path $root 'backend-verifier\certs\google_attestation_roots.pem'
if (Test-Path $roots) { $env:VIXION_ATTESTATION_ROOTS_PATH = $roots }
$python = (Get-Command python).Source

# First run: when the user table is empty, create an admin with a random password. It goes into a gitignored file
# and is never printed or committed.
$loginFile = Join-Path $root 'backend-verifier\.demo-login.txt'
Push-Location (Join-Path $root 'backend-verifier')
try {
    & $python -m app.users bootstrap --out $loginFile
    if ($LASTEXITCODE -ne 0) { throw 'could not create the first sign-in' }
} finally { Pop-Location }
# Demo account for judges and the mentor: a separate reviewer (never an admin). The random password is generated once, kept
# in a second gitignored file, and handed to the backend by environment variable; the backend creates or refreshes the
# account at startup and the console sign-in page shows it. Delete the file to rotate the password.
$demoFile = Join-Path $root 'backend-verifier\.demo-account.txt'
if (-not (Test-Path $demoFile)) {
    $bytes = New-Object byte[] 15
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $demoPassword = [Convert]::ToBase64String($bytes).Replace('+', 'x').Replace('/', 'y')
    Set-Content -Path $demoFile -Value "email: demo@vixion.local`npassword: $demoPassword" -Encoding ascii
    Write-Host "Generated the demo account password."
}
$demoLines = Get-Content $demoFile
$env:VIXION_DEMO_LOGIN_EMAIL = ($demoLines | Where-Object { $_ -like 'email: *' } | Select-Object -First 1).Substring(7).Trim()
$env:VIXION_DEMO_LOGIN_PASSWORD = ($demoLines | Where-Object { $_ -like 'password: *' } | Select-Object -First 1).Substring(10).Trim()

Start-Process -FilePath $python -WorkingDirectory (Join-Path $root 'backend-verifier') -WindowStyle Hidden `
    -ArgumentList '-m', 'uvicorn', 'app.main:create_app', '--factory', '--host', '0.0.0.0', '--port', $ApiPort `
    -RedirectStandardOutput (Join-Path $env:TEMP 'vixion_backend.log') -RedirectStandardError (Join-Path $env:TEMP 'vixion_backend.err.log')

$node = (Get-Command node).Source
Start-Process -FilePath $node -WorkingDirectory $consoleDir -WindowStyle Hidden `
    -ArgumentList 'node_modules/next/dist/bin/next', 'start', '-H', '0.0.0.0', '-p', $ConsolePort `
    -RedirectStandardOutput (Join-Path $env:TEMP 'vixion_console.log') -RedirectStandardError (Join-Path $env:TEMP 'vixion_console.err.log')

Start-Sleep -Seconds 4
foreach ($check in @("$apiUrl/openapi.json", "http://${Ip}:$ConsolePort/")) {
    try {
        $r = Invoke-WebRequest -Uri $check -UseBasicParsing -TimeoutSec 5
        Write-Host "OK   $check -> HTTP $($r.StatusCode)"
    } catch {
        Write-Warning "FAIL $check -> $($_.Exception.Message)"
    }
}

Write-Host ''
Write-Host "Backend (phone verifier URL): $apiUrl"
Write-Host "Merchant console:             http://${Ip}:$ConsolePort"
Write-Host "Console sign-in (admin email and password): $loginFile"
Write-Host "Demo reviewer sign-in (shown on the sign-in page; local file, never committed): $demoFile"
Write-Host "Build the app with this default: android-app\gradlew.bat assembleDebug -PvixionVerifierUrl=$apiUrl"
Write-Host 'Or type the backend URL into the app''s "Verifier base URL" field (persisted on the phone).'
