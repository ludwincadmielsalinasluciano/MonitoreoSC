param(
    [switch]$RunTests,
    [switch]$BuildTools,
    [string]$OutResourceDir = ""
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
$nativeDir = Join-Path $repoRoot "native"
$buildDir = Join-Path $nativeDir "build-windows"

function Resolve-ToolPath([string]$commandName, [string]$wingetPattern) {
    $cmd = Get-Command $commandName -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $pkgRoot = Join-Path $env:LOCALAPPDATA "Microsoft\WinGet\Packages"
    if (Test-Path $pkgRoot) {
        $found = Get-ChildItem $pkgRoot -Recurse -Filter $wingetPattern -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($found) { return $found.FullName }
    }
    throw "No se encontro '$commandName'. Instalalo con winget (CMake, Ninja, LLVM-MinGW)."
}

if (-not $env:JAVA_HOME -and (Test-Path "C:\Program Files\Java\jdk-25.0.2")) {
    $env:JAVA_HOME = "C:\Program Files\Java\jdk-25.0.2"
}

$cmakeExe = Resolve-ToolPath "cmake" "cmake.exe"
$ninjaExe = Resolve-ToolPath "ninja" "ninja.exe"
$clangxxExe = Resolve-ToolPath "clang++" "clang++.exe"
$clangExe = Join-Path (Split-Path $clangxxExe) "clang.exe"

$env:PATH = "$(Split-Path $clangxxExe);$(Split-Path $cmakeExe);$(Split-Path $ninjaExe);$env:JAVA_HOME\bin;$env:PATH"

$toolsFlag = if ($RunTests -or $BuildTools) { "ON" } else { "OFF" }

& $cmakeExe -S $nativeDir -B $buildDir -G Ninja `
    -DCMAKE_BUILD_TYPE=Release `
    -DCMAKE_C_COMPILER="$clangExe" `
    -DCMAKE_CXX_COMPILER="$clangxxExe" `
    -DCMAKE_MAKE_PROGRAM="$ninjaExe" `
    -DMONITOREO_BUILD_TOOLS=$toolsFlag
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

& $cmakeExe --build $buildDir --target monitoreo_engine
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$dllPath = Join-Path $buildDir "monitoreo_engine.dll"
if (-not (Test-Path $dllPath)) {
    throw "No se genero monitoreo_engine.dll en $buildDir"
}

if ($OutResourceDir -ne "") {
    New-Item -ItemType Directory -Force -Path $OutResourceDir | Out-Null
    Copy-Item -Force $dllPath (Join-Path $OutResourceDir "monitoreo_engine.dll")
}

if ($RunTests -or $BuildTools) {
    & $cmakeExe --build $buildDir
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

if ($RunTests) {
    Write-Output "`n=== Ejecutando engine_tests.exe ==="
    & (Join-Path $buildDir "engine_tests.exe")
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    Write-Output "`n=== Ejecutando server_tests.exe ==="
    & (Join-Path $buildDir "server_tests.exe")
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    Write-Output "`n=== Ejecutando phase0_wifi_probe.exe --selftest ==="
    & (Join-Path $buildDir "phase0_wifi_probe.exe") --selftest
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    Write-Output "`n=== Ejecutando phase0_loopback_meter.exe --list ==="
    & (Join-Path $buildDir "phase0_loopback_meter.exe") --list
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    Write-Output "`n=== Ejecutando phase0_cpu_bench.exe --quick ==="
    & (Join-Path $buildDir "phase0_cpu_bench.exe") --quick
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
