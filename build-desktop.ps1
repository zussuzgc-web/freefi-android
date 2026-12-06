# Build the FreeFi desktop client (Windows x64).
# Usage:  powershell -ExecutionPolicy Bypass -File .\build-desktop.ps1
$ErrorActionPreference = "Stop"

$root    = Split-Path -Parent $MyInvocation.MyCommand.Path
$go      = Join-Path $root "toolchain\go\bin\go.exe"
$module  = Join-Path $root "free-turn-proxy-src\free-turn-proxy-master"
$outDir  = Join-Path $root "dist-desktop"
$version = "1.1.1-win"

if (-not (Test-Path $go)) { throw "Go not found: $go" }
New-Item -ItemType Directory -Path $outDir -Force | Out-Null

$env:GOPATH      = Join-Path $root "gopath"
$env:GOCACHE     = Join-Path $root ".cache\go-build"
$env:GOTOOLCHAIN = "local"

$exe     = Join-Path $outDir "FreeFi.exe"
$ldflags = "-s -w -H=windowsgui -checklinkname=0 -X main.version=$version"
Write-Host "Building FreeFi.exe ($version)..." -ForegroundColor Cyan

Push-Location $module
try {
    & $go build -trimpath -ldflags $ldflags -o $exe ./cmd/desktop
    if ($LASTEXITCODE -ne 0) { throw "go build failed ($LASTEXITCODE)" }
} finally {
    Pop-Location
}

$wintun = Join-Path $root "wintun-test\wintun.dll"
if (Test-Path $wintun) { Copy-Item $wintun (Join-Path $outDir "wintun.dll") -Force }

Write-Host "Done:" -ForegroundColor Green
Get-ChildItem $outDir | Select-Object Name, Length
