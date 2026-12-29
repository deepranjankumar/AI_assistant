# Downloads the AI models on this computer, verifies each against its SHA-256, and optionally
# copies them to the phone over USB, so the phone itself never needs to go online.
#
#   scripts\install-models.ps1                    download the recommended set (about 3.7 GB)
#   scripts\install-models.ps1 -All               download every model in the catalog
#   scripts\install-models.ps1 -Only id1,id2      download specific models (ids are in tools\models.json)
#   add -Push                                     also copy them to the connected phone
#
# After -Push, open the app: Settings > AI models > "Install copied files". The app verifies the
# checksums again before using anything.
param([switch]$All, [switch]$Push, [string[]]$Only = @())
. "$PSScriptRoot\common.ps1"

$dest = if ($env:MODELS_DIR) { $env:MODELS_DIR } else { Join-Path $Root "models" }
New-Item -ItemType Directory -Force $dest | Out-Null
$catalog = (Get-Content -Raw tools\models.json | ConvertFrom-Json).models
$selected = $catalog | Where-Object { $All -or ($Only.Count -gt 0 -and $Only -contains $_.id) -or ($Only.Count -eq 0 -and -not $All -and $_.recommended) }
if (-not $selected) { Fail "No models selected." }

$files = @()
foreach ($m in $selected) {
    foreach ($f in $m.files) {
        $out = Join-Path $dest $f.name
        if ((Test-Path $out) -and ((Sha256-Of $out) -eq $f.sha256)) { Write-Host "ok        $($f.name) (already downloaded and verified)"; $files += $out; continue }
        Write-Host ("download  {0} ({1:N0} MB)" -f $f.name, ($f.bytes / 1MB))
        # curl.exe ships with Windows 10 and later; it resumes interrupted downloads.
        & curl.exe -L --fail --retry 5 -C - -o "$out.part" $f.url
        if ($LASTEXITCODE -ne 0) { Fail "Download of $($f.name) failed. Run the script again to resume." }
        $got = Sha256-Of "$out.part"
        if ($got -ne $f.sha256) { Move-Item "$out.part" "$out.rejected" -Force; Fail "$($f.name) failed verification. Expected $($f.sha256), got $got. The file was set aside as $($f.name).rejected and must not be used." }
        Move-Item "$out.part" $out -Force
        Write-Host "verified  $($f.name)"
        $files += $out
    }
}

if ($Push) {
    Find-Sdk; Adb-One
    $target = "/sdcard/Android/data/$AppId/files/import"
    & adb shell "mkdir -p $target"
    if ($LASTEXITCODE -ne 0) { Fail "Could not create $target on the phone. Install and open the app once first." }
    foreach ($f in $files) { Write-Host "push      $(Split-Path -Leaf $f)"; & adb push $f "$target/"; if ($LASTEXITCODE -ne 0) { Fail "adb push failed." } }
    Write-Host ""
    Write-Host "Copied. On the phone: Settings > AI models > Install copied files."
} else {
    Write-Host ""
    Write-Host "Models are in $dest. Run again with -Push to copy them to the phone."
}
