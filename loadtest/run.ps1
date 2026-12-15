<#
Runs Tollgate's load tests against the Docker Compose stack with a fake AI provider, and writes
the results to loadtest/results. Needs Docker. For the semantic cache scenario, Ollama must be
running with nomic-embed-text.

  .\loadtest\run.ps1                                   # every scenario (about 20 minutes)
  .\loadtest\run.ps1 -Scenarios overhead,keycache      # only some
  .\loadtest\run.ps1 -Scenarios report                 # only rebuild results/summary.md

Scenarios: overhead, cache, semantic, keycache, hang, throughput, report.
#>
param([string[]]$Scenarios = @('overhead', 'cache', 'semantic', 'keycache', 'hang', 'throughput'))

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
Set-Location $root
$composeFiles = @('-f', 'docker-compose.yml', '-f', 'loadtest/docker-compose.loadtest.yml')
$results = Join-Path $PSScriptRoot 'results'
New-Item -ItemType Directory -Force $results | Out-Null
$k6Image = 'grafana/k6:1.3.0'
$gatewayUrl = 'http://gateway:8080/v1/chat/completions'
$directUrl = 'http://fake-llm:8080/groq/chat/completions'
# A fresh admin secret for this run only. It overrides any ADMIN_SECRET in .env.
$env:ADMIN_SECRET = 'loadtest-' + [guid]::NewGuid().ToString('N')

function Invoke-Compose([string[]]$Arguments) {
    # docker writes progress to stderr; that is not an error.
    $ErrorActionPreference = 'Continue'
    & docker compose @composeFiles @Arguments 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "docker compose $Arguments failed" }
}

function Start-Gateway([string]$KeyCacheTtl = '30s', [string]$BreakerMinimumCalls = '5') {
    $env:TG_KEY_CACHE_TTL = $KeyCacheTtl
    $env:TG_BREAKER_MINIMUM_CALLS = $BreakerMinimumCalls
    Write-Host "Starting the stack (key cache $KeyCacheTtl, breaker minimum calls $BreakerMinimumCalls)..."
    Invoke-Compose @('up', '-d', '--wait', 'postgres', 'redis', 'kafka', 'fake-llm', 'prometheus', 'grafana')
    Invoke-Compose @('up', '-d', 'gateway')
    for ($i = 0; $i -lt 90; $i++) {
        try { Invoke-WebRequest -UseBasicParsing 'http://127.0.0.1:8080/admin/keys' -Method Post -TimeoutSec 2 | Out-Null }
        catch { if ($_.Exception.Response) { break } }
        Start-Sleep 2
    }
    $admin = @{ Authorization = "Bearer $env:ADMIN_SECRET" }
    # Limits high enough that the load test measures the gateway, not its own rate limit or budget.
    $key = (Invoke-RestMethod 'http://127.0.0.1:8080/admin/keys' -Method Post -Headers $admin `
            -ContentType 'application/json' -Body '{"team":"loadtest","rateLimitPerMinute":1000000000}').key
    Invoke-RestMethod 'http://127.0.0.1:8080/admin/teams/loadtest/budget' -Method Put -Headers $admin `
        -ContentType 'application/json' -Body '{"monthlyUsd":1000000}' | Out-Null
    $script:network = docker inspect (docker compose @composeFiles ps -q gateway) `
        --format '{{range $name, $v := .NetworkSettings.Networks}}{{$name}}{{end}}'
    return $key
}

function Set-FakeProvider([string]$Mode) {
    Invoke-RestMethod 'http://127.0.0.1:8089/__admin/mappings/reset' -Method Post | Out-Null
    if ($Mode -eq 'primary-hangs') {
        # The primary (groq) stops answering; the second (gemini) still answers in 300 ms.
        $hang = @{ priority = 1; request = @{ method = 'POST'; url = '/groq/chat/completions' }
                   response = @{ status = 200; fixedDelayMilliseconds = 30000; body = '{}' } } | ConvertTo-Json -Depth 5
        Invoke-RestMethod 'http://127.0.0.1:8089/__admin/mappings' -Method Post -ContentType 'application/json' -Body $hang | Out-Null
    }
}

function Invoke-K6([string]$Name, [string]$Target, [int]$Rate, [string]$Key, [string]$Cache = 'off',
                   [string]$Prompt = 'unique', [int]$Seconds = 30, [int]$Warmup = 15, [double]$MaxSecondsPerRequest = 3) {
    $ErrorActionPreference = 'Continue'
    & docker run --rm --network $script:network -v "${results}:/results" -v "${PSScriptRoot}:/scripts:ro" $k6Image `
        run --quiet --no-color -e "TARGET=$Target" -e "KEY=$Key" -e "RATE=$Rate" -e "SECONDS=$Seconds" `
        -e "WARMUP=$Warmup" -e "CACHE=$Cache" -e "PROMPT=$Prompt" -e "NAME=$Name" `
        -e "MAX_SECONDS_PER_REQUEST=$MaxSecondsPerRequest" /scripts/chat.js 2>&1 |
        Where-Object { $_ -match "^${Name}:" } | ForEach-Object { Write-Host "  $_" }
}

function Write-Report {
    $cpu = Get-CimInstance Win32_Processor | Select-Object -First 1
    $ram = [math]::Round((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory / 1GB)
    $lines = @(
        '# Load test results', '',
        "Machine: $($cpu.Name.Trim()), $($cpu.NumberOfCores) cores, $ram GB RAM. Everything (gateway, PostgreSQL, Redis, Kafka, the fake provider and k6) runs on this one laptop in Docker, so these numbers are a floor, not a server benchmark.", '',
        'The fake provider answers in a fixed 300 ms. Latencies are k6''s, measured after a warm-up. "Left out": timings longer than the 30 s client timeout, which can''t be real; on this laptop the Docker VM''s clock steps while k6 runs (a direct call to the fake provider shows the same). They are counted, not hidden.', '',
        '| Run | Target rate | Achieved | p50 | p95 | p99 | Failed | Dropped | Left out |',
        '|---|---|---|---|---|---|---|---|---|')
    Get-ChildItem $results -Filter '*.json' | Sort-Object LastWriteTime | ForEach-Object {
        $r = Get-Content $_.FullName -Raw | ConvertFrom-Json
        $lines += '| {0} | {1}/s | {2:N1}/s | {3:N1} ms | {4:N1} ms | {5:N1} ms | {6:P2} | {7} | {8} |' -f `
            $r.name, $r.targetRate, $r.achievedRate, $r.ms.p50, $r.ms.p95, $r.ms.p99, $r.failedRate, $r.droppedIterations, $r.impossibleTimings
    }
    $lines | Set-Content (Join-Path $results 'summary.md') -Encoding utf8
    Write-Host "Wrote loadtest/results/summary.md"
}

if (-not ($Scenarios | Where-Object { $_ -ne 'report' })) {
    Write-Report
    return
}

Write-Host 'Building the gateway image...'
Invoke-Compose @('build', 'gateway')
$key = Start-Gateway
Set-FakeProvider 'normal'

if ($Scenarios -contains 'overhead') {
    Write-Host 'Overhead: the fake provider directly, then through the gateway (cache off)'
    Invoke-K6 'direct-200' $directUrl 200 $key
    Invoke-K6 'gateway-200' $gatewayUrl 200 $key
}
if ($Scenarios -contains 'cache') {
    Write-Host 'Exact cache: the same question again and again'
    Invoke-K6 'exact-hits-200' $gatewayUrl 200 $key -Cache 'on' -Prompt 'same'
}
if ($Scenarios -contains 'semantic') {
    Write-Host 'Semantic cache cost: new questions, each needing an embedding from Ollama'
    Invoke-K6 'gateway-20' $gatewayUrl 20 $key
    foreach ($rate in 20, 40, 80) {
        Invoke-K6 "semantic-misses-$rate" $gatewayUrl $rate $key -Cache 'on' -MaxSecondsPerRequest 8
    }
}
if ($Scenarios -contains 'keycache') {
    Write-Host 'Key cache off: every request reads its key from PostgreSQL'
    $key = Start-Gateway -KeyCacheTtl '0s'
    Invoke-K6 'gateway-200-no-key-cache' $gatewayUrl 200 $key
    $key = Start-Gateway
}
if ($Scenarios -contains 'hang') {
    Write-Host 'Primary provider stops answering (read timeout 2 s)'
    Set-FakeProvider 'primary-hangs'
    $key = Start-Gateway -BreakerMinimumCalls '100000'
    Invoke-K6 'hang-no-breaker-20' $gatewayUrl 20 $key -MaxSecondsPerRequest 5
    $key = Start-Gateway
    Invoke-K6 'hang-with-breaker-20' $gatewayUrl 20 $key -MaxSecondsPerRequest 5
    Set-FakeProvider 'normal'
}
if ($Scenarios -contains 'throughput') {
    Write-Host 'Throughput: rising request rates through the gateway (cache off)'
    foreach ($rate in 300, 600, 900, 1200) {
        Invoke-K6 "throughput-$rate" $gatewayUrl $rate $key -Seconds 20 -Warmup 10 -MaxSecondsPerRequest 1
    }
    Invoke-K6 'direct-1200' $directUrl 1200 $key -Seconds 20 -Warmup 10 -MaxSecondsPerRequest 1
}
Write-Report
