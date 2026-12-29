# Runs the REAL models on this computer through the app's own native bridge. Slow, needs about 6 GB of RAM.
# Needs scripts\build-native-host.ps1 and model files laid out as described in scripts/test-ai.sh.
# Usage: scripts\test-ai.ps1 <models-dir>
param([Parameter(Mandatory = $true)][string]$Models)
. "$PSScriptRoot\common.ps1"
Need-Jdk
if (-not (Test-Path $Models)) { Fail "Models folder not found: $Models" }
$native = Join-Path $Root "build\native-host"
if (-not (Test-Path (Join-Path $native "deepranjan_llm.dll"))) { Fail "Native libraries not built. Run scripts\build-native-host.ps1 first." }
Gradle ":engine:test" "-PnativeDir=$native" "-PmodelsDir=$((Resolve-Path $Models).Path)" "--rerun-tasks"
