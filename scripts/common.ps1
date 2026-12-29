# Shared by the other scripts. Dot-source it; do not run it.
$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root
$AppId = "com.deepranjan.ai"

function Fail($msg) { Write-Host "ERROR: $msg" -ForegroundColor Red; exit 1 }

# A JDK 17 or newer is needed (the JRE alone has no compiler).
function Need-Jdk {
    if (-not (Get-Command javac -ErrorAction SilentlyContinue)) { Fail "No JDK found. Install JDK 17 or newer and make sure 'javac' is on PATH (or set JAVA_HOME)." }
    # Only the line that starts with "javac": the JVM may print other notices first.
    $line = (& javac -version 2>&1 | ForEach-Object { "$_" } | Where-Object { $_ -match '^javac ' } | Select-Object -First 1)
    $v = 0
    if ($line -match '^javac (\d+)') { $v = [int]$Matches[1] }
    if ($v -lt 17) { Fail "JDK $v found, JDK 17 or newer is required." }
}

# Android SDK location: ANDROID_HOME, else Android Studio's default.
function Find-Sdk {
    if (-not $env:ANDROID_HOME) {
        $d = Join-Path $env:LOCALAPPDATA "Android\Sdk"
        if (Test-Path $d) { $env:ANDROID_HOME = $d }
    }
    if (-not $env:ANDROID_HOME -or -not (Test-Path $env:ANDROID_HOME)) { Fail "Android SDK not found. Install Android Studio (or the command-line tools) and set ANDROID_HOME." }
    $env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
    $env:PATH = (Join-Path $env:ANDROID_HOME "platform-tools") + ";" + $env:PATH
}

function Sha256-Of($path) { (Get-FileHash -Algorithm SHA256 -Path $path).Hash.ToLower() }

# One device only: set ANDROID_SERIAL when more than one is connected.
function Adb-One {
    if (-not (Get-Command adb -ErrorAction SilentlyContinue)) { Fail "adb not found. It is in the Android SDK's platform-tools folder." }
    if (-not $env:ANDROID_SERIAL) {
        $n = @(& adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\sdevice$" }).Count
        if ($n -ne 1) { Fail "$n devices are connected and ready. Connect exactly one phone with USB debugging on, or set ANDROID_SERIAL to its serial (see 'adb devices')." }
    }
}

function Gradle { & (Join-Path $Root "gradlew.bat") @args; if ($LASTEXITCODE -ne 0) { Fail "Gradle failed." } }
