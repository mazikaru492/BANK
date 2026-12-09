$ErrorActionPreference = 'Stop'
$workspace = Split-Path -Parent $PSScriptRoot
$config = Join-Path $workspace '.env.gateway.local'
if (-not (Test-Path -LiteralPath $config)) { throw 'Gateway configuration is missing. Do not generate a different token without updating Vercel.' }
$settings = @{}
foreach ($line in Get-Content -LiteralPath $config) {
    if ($line -match '^([A-Z_]+)=(.*)$') { $settings[$Matches[1]] = $Matches[2] }
}
if ($settings['BANK_JAVA_SERVICE_TOKEN'] -notmatch '^[A-Za-z0-9_-]{43,128}$') {
    throw 'BANK_JAVA_SERVICE_TOKEN is missing or invalid in .env.gateway.local. Configure the same Java service token on PC A and PC B. See BANK-起動セット/backend/README.md.'
}
if ($settings['BANK_JAVA_SERVICE_TOKEN'] -eq $settings['BANK_GATEWAY_TOKEN']) {
    throw 'BANK_JAVA_SERVICE_TOKEN must differ from BANK_GATEWAY_TOKEN.'
}
$backend = [uri]$settings['BANK_BACKEND_URL']
if (-not $backend.IsAbsoluteUri -or
    ($backend.Scheme -ne 'https' -and -not ($backend.Scheme -eq 'http' -and $backend.IsLoopback))) {
    throw 'BANK_BACKEND_URL must use HTTPS for PC A on another computer. Configure Java TLS and the trusted CA before starting the gateway. See BANK-起動セット/backend/README.md.'
}
$gatewayPort = if ($settings['BANK_GATEWAY_PORT']) { [int]$settings['BANK_GATEWAY_PORT'] } else { 18090 }
$headers = @{ 'x-bank-gateway-token' = $settings['BANK_GATEWAY_TOKEN'] }
$gatewayAddress = 'http://127.0.0.1:' + $gatewayPort
$logs = Join-Path $workspace '.artifacts'
New-Item -ItemType Directory -Path $logs -Force | Out-Null
function Test-Gateway {
    try { $response = Invoke-WebRequest -UseBasicParsing -Uri ($gatewayAddress + '/api/bank?action=session') -Headers $headers -TimeoutSec 5; return $response.StatusCode -eq 200 }
    catch { return $false }
}
if (-not (Get-NetTCPConnection -LocalPort $gatewayPort -State Listen -ErrorAction SilentlyContinue)) {
    $nodeExecutable = (Get-Command node -CommandType Application).Source
    $gatewayProcess = Start-Process -FilePath $nodeExecutable -ArgumentList '--env-file=.env.gateway.local','scripts/gateway.mjs' -WorkingDirectory $workspace -WindowStyle Hidden -RedirectStandardOutput (Join-Path $logs 'gateway.stdout.log') -RedirectStandardError (Join-Path $logs 'gateway.stderr.log') -PassThru
}
if (-not (Test-Gateway)) {
    Start-Sleep -Milliseconds 500
    if (-not (Test-Gateway)) {
        if ($gatewayProcess -and $gatewayProcess.HasExited) {
            throw 'The gateway process exited during startup. Check .artifacts/gateway.stderr.log and the Java service token, HTTPS URL and trusted CA settings.'
        }
        throw 'PC A or the gateway is unavailable. Start the Java server on PC A and verify its HTTPS address, certificate and service token.'
    }
}
function Get-BankTunnel {
    try {
        $tunnels = (Invoke-RestMethod -Uri 'http://127.0.0.1:4040/api/tunnels' -TimeoutSec 2).tunnels
        return $tunnels | Where-Object { $_.config.addr -match (':'+$gatewayPort+'/?$') -and $_.public_url -like 'https://*' } | Select-Object -First 1
    } catch { return $null }
}
$tunnel = Get-BankTunnel
if (-not $tunnel) {
    if (Get-NetTCPConnection -LocalPort 4040 -State Listen -ErrorAction SilentlyContinue) { throw 'Another ngrok session is using port 4040. It was not stopped.' }
    $ngrokExecutable = (Get-Command ngrok -CommandType Application).Source
    Start-Process -FilePath $ngrokExecutable -ArgumentList 'http',$gatewayAddress,'--log=stdout','--log-format=json' -WorkingDirectory $workspace -WindowStyle Hidden -RedirectStandardOutput (Join-Path $logs 'ngrok.stdout.log') -RedirectStandardError (Join-Path $logs 'ngrok.stderr.log') | Out-Null
    for ($attempt=0; $attempt -lt 20 -and -not $tunnel; $attempt++) { Start-Sleep -Milliseconds 500; $tunnel=Get-BankTunnel }
}
if (-not $tunnel) { throw 'ngrok did not connect. Check .artifacts/ngrok.stderr.log and the ngrok account sign-in.' }
if ($settings['BANK_TUNNEL_URL'] -and $settings['BANK_TUNNEL_URL'] -ne $tunnel.public_url) { throw 'The tunnel URL changed. Update BANK_BACKEND_URL on Vercel before using the published site.' }
Write-Host 'BANK Vercel gateway is running. Keep PC A and this PC online.'
Write-Host 'Open https://bank-nu-eight.vercel.app'
