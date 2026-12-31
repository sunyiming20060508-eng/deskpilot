<#
.SYNOPSIS
  C05 本地一键隔离 CI 验收脚本（严禁复用开发端口 15432/16379）。
#>
param(
    [int]$PgPort = 25432,
    [int]$RedisPort = 26379,
    [switch]$KeepContainers
)

$ErrorActionPreference = "Stop"
$RepoRoot = Resolve-Path (Join-Path $PSScriptRoot "..")

$runId = [guid]::NewGuid().ToString("N")
$pg = "deskpilot-ci-pg-$runId"
$redis = "deskpilot-ci-redis-$runId"
$artifacts = New-Item -ItemType Directory -Path (Join-Path ([IO.Path]::GetTempPath()) "deskpilot-ci-$runId")
$originalLocation = Get-Location
$started = @()
Write-Host "CI artifacts: $($artifacts.FullName)"
try {
    Write-Host "=== [1/7] Starting isolated PostgreSQL ($pg) & Redis ($redis) ==="
    docker run -d --name $pg -p "127.0.0.1:${PgPort}:5432" `
        -e POSTGRES_DB=deskpilot_test -e POSTGRES_USER=deskpilot -e POSTGRES_PASSWORD=deskpilot `
        pgvector/pgvector:pg16 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "PostgreSQL startup failed" }
    $started += $pg
    docker run -d --name $redis -p "127.0.0.1:${RedisPort}:6379" redis:7-alpine | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "Redis startup failed" }
    $started += $redis
    for ($i = 0; $i -lt 60; $i++) {
        docker exec $pg pg_isready -h 127.0.0.1 -U deskpilot -d deskpilot_test 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) { break }
        Start-Sleep -Milliseconds 500
    }
    if ($i -eq 60) { throw "PostgreSQL readiness timed out" }
    docker exec $pg psql -U deskpilot -d postgres -c "CREATE DATABASE deskpilot_empty_prod;" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "Flyway database creation failed" }

    $env:POSTGRES_HOST = "127.0.0.1"
    $env:POSTGRES_PORT = "$PgPort"
    $env:POSTGRES_DB = "deskpilot_test"
    $env:POSTGRES_USER = "deskpilot"
    $env:POSTGRES_PASSWORD = "deskpilot"
    $env:REDIS_HOST = "127.0.0.1"
    $env:REDIS_PORT = "$RedisPort"
    $env:LLM_MOCK_MODE = "true"
    $env:AI_ENGINE_BASE_URL = "http://127.0.0.1:28999"

    $env:REDIS_PASSWORD = ""
    $env:PYTHONUTF8 = "1"
    Write-Host "=== [2/7] Empty production schema, publish and first customer question ==="
    Set-Location (Join-Path $RepoRoot "server")
    mvn -B -DskipTests package
    if ($LASTEXITCODE -ne 0) { throw "Java packaging failed" }
    Set-Location (Join-Path $RepoRoot "ai-engine")
    uv run --frozen python ../scripts/check_first_question.py
    if ($LASTEXITCODE -ne 0) { throw "First customer question failed" }

    uv run --frozen python ../scripts/check_supervisor.py
    if ($LASTEXITCODE -ne 0) { throw "Supervisor approval and QA recovery failed" }

    Write-Host "=== [3/7] Java tests (clean empty-DB Flyway + historical upgrade + integration) ==="
    Set-Location (Join-Path $RepoRoot "server")
    mvn -B test
    if ($LASTEXITCODE -ne 0) { throw "Java tests failed with exit code $LASTEXITCODE" }

    Write-Host "=== [4/7] Python AI Engine tests ==="
    Set-Location (Join-Path $RepoRoot "ai-engine")
    uv run --frozen python -m pytest -q --tb=short
    if ($LASTEXITCODE -ne 0) { throw "Python tests failed with exit code $LASTEXITCODE" }

    Write-Host "=== [5/7] Offline evaluation on sample data ==="
    $metrics = Join-Path $artifacts.FullName "evaluation.json"
    uv run --frozen python ../eval/run_eval.py --mode compare --no-db --output-dir $artifacts.FullName > $metrics
    if ($LASTEXITCODE -ne 0) { throw "Offline evaluation failed" }
    $result = (Get-Content -Raw $metrics | ConvertFrom-Json).deskpilot
    $comparison = Get-Content -Raw (Join-Path $artifacts.FullName "latest_compare.json") | ConvertFrom-Json
    foreach ($arm in @($comparison.baseline, $comparison.deskpilot)) {
        foreach ($row in $arm.details | Where-Object category -Like "*_rag") {
            $hits = @($row.retrieved_doc_codes | Select-Object -First 5 | Where-Object { $_ -in $row.expected_doc_codes })
            if ($row.hit_at_5 -ne ($hits.Count -gt 0)) { throw "Hit@5 mismatch: $($row.id)" }
            if ($row.leaked_docs.Count -and $row.passed) { throw "Isolation mismatch: $($row.id)" }
        }
    }
    Write-Host "Offline cases: $($result.passed_cases)/$($result.total_cases)"
    if ($result.total_cases -ne 60 -or $result.passed_cases -ne 60) { throw "Offline evaluation regression" }

    Write-Host "=== [6/7] Web typecheck, unit tests & production build leak check ==="
    Set-Location (Join-Path $RepoRoot "web")
    Remove-Item Env:VITE_DEMO_MODE -ErrorAction SilentlyContinue
    npm run typecheck
    if ($LASTEXITCODE -ne 0) { throw "Web typecheck failed" }
    npm test
    if ($LASTEXITCODE -ne 0) { throw "Web tests failed" }
    npm run build
    if ($LASTEXITCODE -ne 0) { throw "Web build failed" }
    $leaks = Select-String -Path "dist\*.html","dist\assets\*.js" -Pattern "customer_lin|customer_song|DeskPilot@2026|demo-quick-accounts"
    if ($leaks.Count -gt 0) { throw "Production bundle leaked demo artifacts!" }

    Write-Host "=== [7/7] Compose config check ==="
    Set-Location $RepoRoot
    $compose = if (Get-Command docker-compose -ErrorAction SilentlyContinue) { "docker-compose" } else { "docker" }
    $prefix = @()
    if ($compose -eq "docker") { $prefix = @("compose") }
    & $compose @prefix config --quiet
    if ($LASTEXITCODE -ne 0) { throw "compose config failed" }

    $savedSecrets = @{}
    foreach ($name in @("JWT_SECRET", "INTERNAL_HMAC_SECRET", "POSTGRES_PASSWORD")) {
        $savedSecrets[$name] = [Environment]::GetEnvironmentVariable($name, "Process")
    }
    try {
        $env:JWT_SECRET = "ci-placeholder-jwt-secret-at-least-32-characters"
        $env:INTERNAL_HMAC_SECRET = "ci-placeholder-internal-hmac-secret-at-least-32-characters"
        $env:POSTGRES_PASSWORD = "ci-placeholder-postgres-password"
        & $compose @prefix -f docker-compose.yml -f docker-compose.prod.yml config --quiet
        if ($LASTEXITCODE -ne 0) { throw "Production compose config failed" }
    } finally {
        foreach ($name in $savedSecrets.Keys) {
            [Environment]::SetEnvironmentVariable($name, $savedSecrets[$name], "Process")
        }
    }
    Write-Host "ALL CI CHECKS PASSED."
} finally {
    Set-Location $originalLocation
    if (-not $KeepContainers -and $started.Count) {
        docker rm -f @started | Out-Null
    }
}
