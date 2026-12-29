# Builds the native AI engine for THIS computer (not for Android), so the real models can be run
# through the same code in tests. Needs CMake and a C++ compiler (Visual Studio Build Tools).
# Output: build\native-host\ (deepranjan_llm.dll, deepranjan_stt.dll)
. "$PSScriptRoot\common.ps1"
Need-Jdk
if (-not (Get-Command cmake -ErrorAction SilentlyContinue)) { Fail "cmake not found. Install CMake 3.22 or newer." }
if (-not (Test-Path "third_party\llama.cpp\CMakeLists.txt")) { Fail "Native sources are missing. Run scripts\setup-dev.ps1 first." }
$out = Join-Path $Root "build\native-host"
& cmake -S engine\src\main\cpp -B $out -DCMAKE_BUILD_TYPE=Release -DCMAKE_RUNTIME_OUTPUT_DIRECTORY_RELEASE="$out" -DCMAKE_LIBRARY_OUTPUT_DIRECTORY_RELEASE="$out"
if ($LASTEXITCODE -ne 0) { Fail "CMake configuration failed." }
& cmake --build $out --config Release --target deepranjan_llm deepranjan_stt --parallel
if ($LASTEXITCODE -ne 0) { Fail "Native build failed." }
Write-Host "Built native libraries in $out"
