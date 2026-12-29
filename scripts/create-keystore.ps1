# Creates your own signing key for release builds, once. Keep release.jks and keystore.properties
# safe and backed up, and never commit them: without the same key Android will refuse to install
# an update over the existing app.
. "$PSScriptRoot\common.ps1"
Need-Jdk
if (Test-Path keystore.properties) { Fail "keystore.properties already exists. Delete it only if you really want a new key." }
$chars = [char[]]"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$bytes = New-Object byte[] 32; $rng.GetBytes($bytes)
$pass = -join ($bytes | ForEach-Object { $chars[$_ % $chars.Length] })
& keytool -genkeypair -keystore release.jks -storepass $pass -keypass $pass -alias deepranjan-ai -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Deepranjan AI, O=Personal" | Out-Null
if ($LASTEXITCODE -ne 0) { Fail "keytool failed." }
@("storeFile=release.jks", "storePassword=$pass", "keyAlias=deepranjan-ai", "keyPassword=$pass") | Set-Content -Encoding ASCII keystore.properties
Write-Host "Created release.jks and keystore.properties (both are ignored by git). Back them up somewhere safe."
