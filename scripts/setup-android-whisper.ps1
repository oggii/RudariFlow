# RudariFlow - whisper.cpp source and model for the Android app
#
# Run once after cloning the repo (and after changing the version or model),
# before the first Gradle build of android/:
#   powershell -ExecutionPolicy Bypass -File scripts/setup-android-whisper.ps1
#
# Fetches (both git-ignored, verified by SHA-256):
#   whisper.cpp v1.8.3 source -> android\app\src\main\cpp\whisper.cpp
#                                with patches\android-whisper\*.patch applied
#   ggml-small-q5_1.bin       -> android\app\src\main\assets\models
#
# 0001: language "de,en" = auto-detect limited to German and English, with
#       one encoder pass for detection and transcription.
#
# -DebugModels base-q5_1 additionally puts other models into the debug build
# only (android\app\src\debug\assets\models), for the benchmark activity.
# -Model base-q5_1 bundles another model in the app itself.

param(
    [string]$Model = "small-q5_1",
    [string[]]$DebugModels = @()
)

$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"

$WhisperVersion = "1.8.3"
$WhisperUrl = "https://github.com/ggml-org/whisper.cpp/archive/refs/tags/v$WhisperVersion.tar.gz"
$WhisperSha256 = "870ba21409cdf66697dc4db15ebdb13bc67037d76c7cc63756c81471d8f1731a"

# Size and SHA-256 (the LFS object id) as listed by
# https://huggingface.co/api/models/ggerganov/whisper.cpp/tree/main
$Models = @{
    "small-q5_1" = @{ Size = 190085487; Sha256 = "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb" }
    "small-q8_0" = @{ Size = 264464607; Sha256 = "49c8fb02b65e6049d5fa6c04f81f53b867b5ec9540406812c643f177317f779f" }
    "base-q5_1"  = @{ Size = 59707625;  Sha256 = "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898" }
    "base-q8_0"  = @{ Size = 81768585;  Sha256 = "c577b9a86e7e048a0b7eada054f4dd79a56bbfa911fbdacf900ac5b567cbb7d9" }
}
$ModelBaseUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main"

$RepoRoot = Split-Path -Parent $PSScriptRoot
$AppDir = Join-Path $RepoRoot "android\app\src"
$CppDir = Join-Path $AppDir "main\cpp\whisper.cpp"
$PatchDir = Join-Path $RepoRoot "patches\android-whisper"
$Work = Join-Path ([IO.Path]::GetTempPath()) "rudariflow-android-whisper"

function Get-Sha256($path) { (Get-FileHash -Path $path -Algorithm SHA256).Hash.ToLower() }

New-Item -ItemType Directory -Path $Work -Force | Out-Null

# --- whisper.cpp source --------------------------------------------------------
$patches = @(Get-ChildItem -Path $PatchDir -Filter "*.patch" | Sort-Object Name)
# The marker records the source and patch hashes: any change unpacks again.
$stamp = (@($WhisperSha256) + ($patches | ForEach-Object { "$($_.Name) $(Get-Sha256 $_.FullName)" })) -join "`n"
$marker = Join-Path $CppDir ".rudariflow-version"
if ((Test-Path $marker) -and ((Get-Content $marker -Raw).Trim() -eq $stamp)) {
    Write-Host "whisper.cpp $WhisperVersion already in place" -ForegroundColor Green
} else {
    $tarball = Join-Path $Work "whisper.cpp-$WhisperVersion.tar.gz"
    if (-not (Test-Path $tarball) -or (Get-Sha256 $tarball) -ne $WhisperSha256) {
        Write-Host "Downloading whisper.cpp $WhisperVersion ..."
        Invoke-WebRequest -Uri $WhisperUrl -OutFile $tarball -UseBasicParsing
    }
    $hash = Get-Sha256 $tarball
    if ($hash -ne $WhisperSha256) { throw "SHA-256 mismatch for whisper.cpp ${WhisperVersion}: got $hash" }

    $unpacked = Join-Path $Work "unpacked"
    if (Test-Path $unpacked) { Remove-Item -Recurse -Force $unpacked }
    New-Item -ItemType Directory -Path $unpacked -Force | Out-Null
    # Only what the library build needs: no bindings, examples or samples.
    # Windows' own tar (bsdtar): a GNU tar from Git Bash takes "C:" for a remote host.
    & "$env:SystemRoot\System32\tar.exe" -xzf $tarball -C $unpacked --exclude "*/bindings" --exclude "*/examples" --exclude "*/samples" --exclude "*/models" --exclude "*/tests"
    if ($LASTEXITCODE -ne 0) { throw "Could not unpack whisper.cpp" }

    if (Test-Path $CppDir) { Remove-Item -Recurse -Force $CppDir }
    New-Item -ItemType Directory -Path (Split-Path -Parent $CppDir) -Force | Out-Null
    Move-Item -Path (Join-Path $unpacked "whisper.cpp-$WhisperVersion") -Destination $CppDir
    $relative = "android/app/src/main/cpp/whisper.cpp"
    foreach ($patch in $patches) {
        git -C $RepoRoot apply --directory=$relative $patch.FullName
        if ($LASTEXITCODE -ne 0) { throw "Patch $($patch.Name) does not apply" }
        Write-Host "Applied $($patch.Name)"
    }
    Set-Content -Path $marker -Value $stamp -Encoding ascii
    Write-Host "whisper.cpp $WhisperVersion -> $CppDir" -ForegroundColor Green
}

# --- models ----------------------------------------------------------------------
function Install-Model($name, $destDir) {
    if (-not $Models.ContainsKey($name)) { throw "Unknown model '$name' (known: $($Models.Keys -join ', '))" }
    $info = $Models[$name]
    $file = "ggml-$name.bin"
    $dest = Join-Path $destDir $file
    if ((Test-Path $dest) -and (Get-Item $dest).Length -eq $info.Size -and (Get-Sha256 $dest) -eq $info.Sha256) {
        Write-Host "$file already in place ($destDir)" -ForegroundColor Green
        return
    }
    New-Item -ItemType Directory -Path $destDir -Force | Out-Null
    $tmp = Join-Path $Work $file
    if (-not (Test-Path $tmp) -or (Get-Item $tmp).Length -ne $info.Size -or (Get-Sha256 $tmp) -ne $info.Sha256) {
        Write-Host "Downloading $file ($([math]::Round($info.Size / 1MB)) MB) ..."
        Invoke-WebRequest -Uri "$ModelBaseUrl/$file" -OutFile $tmp -UseBasicParsing
    }
    $hash = Get-Sha256 $tmp
    if ((Get-Item $tmp).Length -ne $info.Size -or $hash -ne $info.Sha256) { throw "Size/SHA-256 mismatch for ${file}: got $hash" }
    Copy-Item -Path $tmp -Destination $dest -Force
    Write-Host "$file -> $destDir" -ForegroundColor Green
}

Install-Model $Model (Join-Path $AppDir "main\assets\models")
# (powershell -File passes "a,b" as one string)
foreach ($m in ($DebugModels -split ',' | Where-Object { $_ })) { Install-Model $m (Join-Path $AppDir "debug\assets\models") }
