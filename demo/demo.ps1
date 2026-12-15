<#
.SYNOPSIS
    A 2-3 minute walk-through of Tollgate, made for recording a demo video.

.DESCRIPTION
    Runs six scenes against a running Tollgate: a cache miss, an exact hit, a semantic hit, the
    safety guard refusing a near-match, a rate limit, and fallback from Groq to Gemini. Each run
    uses a new team, so nothing cached by an earlier run is reused.

    Before you start:
      1. docker compose up -d --build   (from the repository root)
      2. Ollama running with nomic-embed-text pulled
      3. .env with ADMIN_SECRET, GROQ_API_KEY and GEMINI_API_KEY
      4. http://localhost:3000 (Grafana) open beside this window

    Uses about 3 Groq requests a run (the free tier allows 100 a day).

.EXAMPLE
    .\demo\demo.ps1
    .\demo\demo.ps1 -SkipFallback     # no gateway restarts
    .\demo\demo.ps1 -NoPause          # run straight through, e.g. to check it works
#>
param(
    [switch]$NoPause,
    [switch]$SkipFallback,
    [string]$Url = 'http://localhost:8080',
    [string]$OllamaUrl = 'http://localhost:11434'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent

# ---------------------------------------------------------------- recording

# With TOLLGATE_DEMO_RECORD set to a file, every line shown is also written there with its time
# and colour, one JSON object per line, so demo/render.py can turn the run into a video.
$recordFile = $env:TOLLGATE_DEMO_RECORD
$script:recordStart = $null

function Write-Event([string]$kind, [string]$text = '', [string]$color = '') {
    if (-not $recordFile -or -not $script:recordStart) { return }
    $t = ([DateTime]::UtcNow - $script:recordStart).TotalSeconds
    $json = @{ t = [math]::Round($t, 3); kind = $kind; text = $text; color = $color } | ConvertTo-Json -Compress
    [IO.File]::AppendAllText($recordFile, $json + "`n", (New-Object Text.UTF8Encoding $false))
}

if ($recordFile) {
    if (Test-Path $recordFile) { Remove-Item $recordFile }
    function Write-Host {
        param([Parameter(Position = 0)][object]$Object = '', [ConsoleColor]$ForegroundColor = [ConsoleColor]::Gray)
        Microsoft.PowerShell.Utility\Write-Host $Object -ForegroundColor $ForegroundColor
        Write-Event 'line' "$Object" "$ForegroundColor"
    }
}

# ---------------------------------------------------------------- helpers

function Write-Scene([int]$n, [string]$title, [string[]]$caption) {
    Write-Event 'scene'
    Write-Host ''
    Write-Host ('=' * 78) -ForegroundColor DarkCyan
    Write-Host " $n. $title" -ForegroundColor Cyan
    Write-Host ('=' * 78) -ForegroundColor DarkCyan
    foreach ($line in $caption) { Write-Host "   $line" -ForegroundColor Gray }
    Write-Host ''
}

function Wait-Enter([string]$what = 'continue') {
    Write-Event 'pause'
    if ($NoPause) { return }
    Write-Host ''
    Read-Host "   [Enter] to $what" | Out-Null
}

function Write-Note([string]$text) { Write-Host "   $text" -ForegroundColor DarkGray }

function Read-EnvValue([string]$name) {
    $file = Join-Path $root '.env'
    if (-not (Test-Path $file)) { return $null }
    $line = Get-Content $file | Where-Object { $_ -match "^\s*$name\s*=" } | Select-Object -First 1
    if (-not $line) { return $null }
    return ($line -split '=', 2)[1].Trim().Trim('"').Trim("'")
}

function Invoke-Admin([string]$method, [string]$path, $body) {
    $params = @{ Uri = "$Url$path"; Method = $method; Headers = @{ Authorization = "Bearer $script:adminSecret" } }
    if ($body) { $params.ContentType = 'application/json'; $params.Body = ($body | ConvertTo-Json) }
    return Invoke-RestMethod @params
}

# One chat request. Returns status, headers, time and answer, also for 4xx/5xx answers.
function Send-Chat([string]$key, [string]$question) {
    $body = @{
        model       = 'fast'
        temperature = 0
        messages    = @(
            @{ role = 'system'; content = 'You are a support assistant for an online shop. Answer in one short sentence.' },
            @{ role = 'user'; content = $question }
        )
    } | ConvertTo-Json -Depth 5
    $watch = [Diagnostics.Stopwatch]::StartNew()
    try {
        $r = Invoke-WebRequest "$Url/v1/chat/completions" -Method Post -UseBasicParsing -TimeoutSec 120 `
            -Headers @{ Authorization = "Bearer $key" } -ContentType 'application/json; charset=utf-8' `
            -Body ([Text.Encoding]::UTF8.GetBytes($body))
        $ms = $watch.ElapsedMilliseconds
        $json = [Text.Encoding]::UTF8.GetString($r.RawContentStream.ToArray()) | ConvertFrom-Json
        return [pscustomobject]@{
            Status   = [int]$r.StatusCode
            Cache    = $r.Headers['X-Tollgate-Cache']
            Provider = $r.Headers['X-Tollgate-Provider']
            Cost     = $r.Headers['X-Tollgate-Cost-Usd']
            Ms       = $ms
            Text     = $json.choices[0].message.content
        }
    } catch [System.Net.WebException] {
        $ms = $watch.ElapsedMilliseconds
        $response = $_.Exception.Response
        if (-not $response) { throw }
        $reader = New-Object IO.StreamReader($response.GetResponseStream())
        $message = try { ($reader.ReadToEnd() | ConvertFrom-Json).error.message } catch { '' }
        return [pscustomobject]@{
            Status = [int]$response.StatusCode; Cache = $null; Provider = $null; Cost = $null
            Ms = $ms; Text = $message; RetryAfter = $response.Headers['Retry-After']
        }
    }
}

# Shows the question first, so the wait for the answer is visible.
function Ask([string]$key, [string]$question) {
    Write-Host "   Q: $question" -ForegroundColor White
    Write-Result (Send-Chat $key $question)
}

function Write-Result($r) {
    $color = switch ($r.Cache) { 'exact' { 'Green' } 'semantic' { 'Green' } 'guard' { 'Yellow' } default { 'Magenta' } }
    if ($r.Status -ge 400) { $color = 'Red' }
    $source = if ($r.Status -ge 400) { "HTTP $($r.Status)" }
              elseif ($r.Cache -in 'exact', 'semantic') { 'Tollgate cache' }
              else { "$($r.Provider)" }
    $cost = if ($r.Cost) { '$' + ([decimal]$r.Cost).ToString('0.000000') } else { '$0' }
    $line = '   {0,-9} {1,-15} {2,7:N0} ms   {3}' -f ($(if ($r.Cache) { $r.Cache } else { '-' }), $source, $r.Ms, $cost)
    Write-Host $line -ForegroundColor $color
    # Plain quotes and dashes: older PowerShell windows print curly ones as garbage.
    $text = ("$($r.Text)" -replace '\s+', ' ' -replace '[\u2018\u2019]', "'" -replace '[\u201C\u201D]', '"' -replace '[\u2013\u2014]', '-').Trim()
    if ($text.Length -gt 110) { $text = $text.Substring(0, 107) + '...' }
    if ($text) { Write-Host "   A: $text" -ForegroundColor DarkGray }
    Write-Host ''
}

function Wait-Gateway {
    for ($i = 0; $i -lt 90; $i++) {
        try { Invoke-WebRequest "$Url/v1/chat/completions" -Method Post -UseBasicParsing -TimeoutSec 2 -Body '{}' -ContentType 'application/json' | Out-Null; return }
        catch { if ($_.Exception.Response) { return } }
        Start-Sleep -Seconds 2
    }
    throw "Tollgate did not answer at $Url"
}

function Restart-Gateway([string]$groqKey) {
    Push-Location $root
    try {
        if ($groqKey) { $env:GROQ_API_KEY = $groqKey } else { Remove-Item Env:GROQ_API_KEY -ErrorAction SilentlyContinue }
        # The shell variable, when set, wins over .env; removing it brings the real key back.
        $prev = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
        docker compose up -d gateway *> $null
        $ErrorActionPreference = $prev
    } finally { Pop-Location }
    Start-Sleep -Seconds 3
    Wait-Gateway
}

# ---------------------------------------------------------------- setup (not for the video)

$script:adminSecret = Read-EnvValue 'ADMIN_SECRET'
if (-not $adminSecret) { throw 'ADMIN_SECRET is missing from .env' }
Write-Note 'Checking Tollgate...'
Wait-Gateway

# Load the embedding model and keep it loaded, so the first lookup isn't slowed by a cold start.
Write-Note 'Warming up the embedding model...'
try {
    Invoke-RestMethod "$OllamaUrl/api/embed" -Method Post -ContentType 'application/json' -TimeoutSec 60 `
        -Body (@{ model = 'nomic-embed-text'; input = 'warm up'; keep_alive = '30m' } | ConvertTo-Json) | Out-Null
} catch { Write-Note "Ollama did not answer at ${OllamaUrl}: the semantic scene will show 'miss'." }

$team = 'demo-' + (Get-Date -Format 'HHmmss')
$key = (Invoke-Admin Post '/admin/keys' @{ team = $team }).key
$limitedKey = (Invoke-Admin Post '/admin/keys' @{ team = "$team-limited"; rateLimitPerMinute = 5 }).key
Write-Note "Created two keys for team '$team'."

Clear-Host
$script:recordStart = [DateTime]::UtcNow
Write-Host ''
Write-Host '   TOLLGATE' -ForegroundColor Cyan
Write-Host '   An LLM gateway in Java: one API in front of Groq, Gemini and local models,' -ForegroundColor Gray
Write-Host '   with caching, a safety guard, rate limits, budgets and fallback.' -ForegroundColor Gray
Wait-Enter 'start'

# ---------------------------------------------------------------- 1. miss

$q1 = 'How do I get a refund for order 4812?'
Write-Scene 1 'A new question goes to the model' @(
    'The app calls Tollgate exactly as it would call OpenAI. Tollgate picks a provider,',
    'records tokens and cost, and caches the answer.')
Ask $key $q1
Wait-Enter

# ---------------------------------------------------------------- 2. exact

Write-Scene 2 'The same question again' @('Answered from Redis, without calling any model. Cost: nothing.')
Ask $key $q1
Wait-Enter

# ---------------------------------------------------------------- 3. semantic

$q3 = 'How do I get my money back for order 4812?'
Write-Scene 3 'Same meaning, different words' @(
    'Tollgate embeds the question and searches earlier ones in PostgreSQL (pgvector).',
    'Close enough in meaning, so the cached answer is reused.')
Ask $key $q3
Wait-Enter

# ---------------------------------------------------------------- 4. guard

$q4 = 'How do I get a refund for order 4813?'
Write-Scene 4 'One digit different: the safety guard' @(
    'To the embedding model this looks even closer than the reworded question.',
    'But the order number differs, so reusing the answer would be wrong.',
    'The safety guard compares numbers, names, quotes and negation, and refuses the match.')
Ask $key $q4
Wait-Enter

# ---------------------------------------------------------------- 5. rate limit

Write-Scene 5 'Rate limits per team' @('This team may send 5 requests a minute. It sends 8.')
for ($i = 1; $i -le 8; $i++) {
    $r = Send-Chat $limitedKey $q1
    $what = if ($r.Status -eq 429) { "429 Too Many Requests (retry after $($r.RetryAfter) s)" }
            else { "$($r.Status) OK  ($($r.Cache), $($r.Ms) ms)" }
    Write-Host ('   request {0}: {1}' -f $i, $what) -ForegroundColor $(if ($r.Status -eq 429) { 'Red' } else { 'Green' })
}
Wait-Enter

# ---------------------------------------------------------------- 6. fallback

if (-not $SkipFallback) {
    Write-Scene 6 'Groq goes down' @(
        'Tollgate tries the next provider in the route: Groq, then Gemini, then a local model.',
        'The app sees no error.')
    if ($recordFile) { Write-Host '   [Groq key replaced with a broken one; gateway restarted]' -ForegroundColor DarkGray }
    else { Write-Note '(Restarting the gateway with a broken Groq key: cut this wait from the video.)' }
    Write-Event 'cut-start'
    Restart-Gateway 'gsk_this_key_is_broken_for_the_demo'
    Write-Event 'cut-end'
    Write-Host ''
    try {
        $q6 = 'What payment methods do you accept?'
        Ask $key $q6
    } finally {
        if (-not $recordFile) { Write-Note '(Putting the real Groq key back: cut this wait too.)' }
        Write-Event 'cut-start'
        Restart-Gateway $null
        Write-Event 'cut-end'
    }
    Wait-Enter
}

# ---------------------------------------------------------------- usage

Write-Scene 7 'What it cost' @('Every request is recorded through Kafka into PostgreSQL.', 'The Grafana dashboard reads the same numbers.')
$report = Invoke-Admin Get '/admin/usage'
$report.teams | Where-Object { $_.team -like "$team*" } |
    Select-Object team, requests, cacheHits, errors, @{ n = 'costUsd'; e = { '{0:0.000000}' -f [decimal]$_.costUsd } } |
    Format-Table -AutoSize | Out-String | ForEach-Object { Write-Host $_ }
Write-Host '   github.com/shresthbhargava/tollgate' -ForegroundColor Cyan
Write-Host ''
