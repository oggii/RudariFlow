# Fetches what the Android build needs and git does not hold: the sherpa-onnx AAR.
# Usage (from the repo root): powershell -ExecutionPolicy Bypass -File scripts/setup-android.ps1
$ErrorActionPreference = "Stop"

$version = "2.0.4"
$sha256 = "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc"
$url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$version/sherpa-onnx-$version.aar"

$libs = Join-Path $PSScriptRoot "..\android\app\libs"
New-Item -ItemType Directory -Force -Path $libs | Out-Null
$target = Join-Path $libs "sherpa-onnx-$version.aar"

if ((Test-Path $target) -and ((Get-FileHash $target -Algorithm SHA256).Hash.ToLower() -eq $sha256)) {
    Write-Host "sherpa-onnx $version is already there."
    exit 0
}

Write-Host "Downloading sherpa-onnx $version ..."
Invoke-WebRequest -Uri $url -OutFile "$target.part" -UseBasicParsing
$got = (Get-FileHash "$target.part" -Algorithm SHA256).Hash.ToLower()
if ($got -ne $sha256) {
    Remove-Item "$target.part"
    throw "sherpa-onnx-$version.aar: SHA-256 is $got, expected $sha256"
}
Move-Item -Force "$target.part" $target
Write-Host "Done: $target"
