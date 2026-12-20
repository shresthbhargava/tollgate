<#
.SYNOPSIS
    Gives this computer's Tollgate a temporary public link, free and without an account.

.DESCRIPTION
    Starts a second gateway in demo mode and a Cloudflare quick tunnel to it. Visitors can ask
    questions, within the demo's limits. Nobody can sign in through the link.

    The link works while this computer is awake and Docker is running. It is different every time.

.EXAMPLE
    .\share.ps1          # start, or show the link again
    .\share.ps1 -Stop    # take it offline
#>
param([switch]$Stop)

$ErrorActionPreference = 'Stop'
$compose = @('compose', '--project-directory', $PSScriptRoot,
    '-f', "$PSScriptRoot\docker-compose.yml", '-f', "$PSScriptRoot\docker-compose.share.yml")

if ($Stop) {
    docker @compose rm --stop --force tunnel shared
    if ($LASTEXITCODE -ne 0) { throw 'Docker could not stop it. Is Docker Desktop running?' }
    Write-Host 'The public link is offline. Your own Tollgate was not touched.'
    return
}

# Removes a tunnel that has stopped, and nothing that runs. Its old log holds a link that is dead.
docker @compose rm --force tunnel
docker @compose up -d --build tunnel
if ($LASTEXITCODE -ne 0) { throw 'Docker could not start it. Is Docker Desktop running?' }

Write-Host 'Waiting for Cloudflare...'
$url = $null
$connected = $false
for ($i = 0; $i -lt 60 -and -not ($url -and $connected); $i++) {
    Start-Sleep -Seconds 2
    $log = (docker @compose logs --no-log-prefix tunnel) -join "`n"
    # The random names have dashes. "api.trycloudflare.com" in an error message doesn't.
    $found = [regex]::Matches($log, 'https://[a-z0-9]+(?:-[a-z0-9]+)+\.trycloudflare\.com')
    if ($found.Count -gt 0) { $url = $found[$found.Count - 1].Value }
    $connected = $log -match 'Registered tunnel connection'
}
if (-not ($url -and $connected)) {
    docker @compose logs --tail 15 tunnel
    & $PSCommandPath -Stop
    throw 'Cloudflare gave no link. Some college and office networks block tunnels: try a phone hotspot.'
}

Write-Host ''
Write-Host "  $url" -ForegroundColor Green
Write-Host ''
Write-Host 'Anyone with this link can try the demo. If it does not open yet, wait a minute and refresh.'
Write-Host 'Keep this computer awake. To take it offline: .\share.ps1 -Stop'
