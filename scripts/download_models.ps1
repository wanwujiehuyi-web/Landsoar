<#
.SYNOPSIS
    Downloads Landsoar's required native AAR and on-device offline ASR / VAD models.

.DESCRIPTION
    Fetches:
      1. sherpa-onnx-1.10.42.aar -> app/libs/sherpa-onnx-1.10.42.aar (~34.7 MB)
      2. Alibaba FunAudioLLM SenseVoice-Small int8 (model.int8.onnx + tokens.txt)
         -> app/src/main/assets/sherpa-sense-voice/ (~228.5 MB)
      3. Silero Neural VAD (silero_vad_v5.onnx)
         -> app/src/main/assets/silero-vad/silero_vad_v5.onnx (~2.21 MB)

    Supports direct int8 download (Hugging Face / hf-mirror) with automatic fallback
    to the official k2-fsa/sherpa-onnx GitHub Release archive.

.EXAMPLE
    .\scripts\download_models.ps1
    .\scripts\download_models.ps1 -Force
    .\scripts\download_models.ps1 -UseChinaMirror
#>
param(
    [switch]$Force,
    [switch]$UseChinaMirror
)

$ErrorActionPreference = "Stop"

$RepoRoot = Resolve-Path (Join-Path $PSScriptRoot "..")
$LibsDir = Join-Path $RepoRoot "app\libs"
$SenseVoiceDir = Join-Path $RepoRoot "app\src\main\assets\sherpa-sense-voice"
$SileroDir = Join-Path $RepoRoot "app\src\main\assets\silero-vad"

New-Item -ItemType Directory -Force -Path $LibsDir, $SenseVoiceDir, $SileroDir | Out-Null

$AarPath = Join-Path $LibsDir "sherpa-onnx-1.10.42.aar"
$SenseModelPath = Join-Path $SenseVoiceDir "model.int8.onnx"
$SenseTokensPath = Join-Path $SenseVoiceDir "tokens.txt"
$SileroModelPath = Join-Path $SileroDir "silero_vad_v5.onnx"

$AarUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.10.42/sherpa-onnx-1.10.42.aar"
$SileroUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad_v5.onnx"
$SenseTarballUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17.tar.bz2"

$HfBasePrimary = if ($UseChinaMirror -or $env:HF_ENDPOINT) {
    if ($env:HF_ENDPOINT) { $env:HF_ENDPOINT.TrimEnd("/") } else { "https://hf-mirror.com" }
} else {
    "https://huggingface.co"
}
$HfBaseFallback = if ($HfBasePrimary -like "*hf-mirror.com*") {
    "https://huggingface.co"
} else {
    "https://hf-mirror.com"
}
$HfRepo = "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main"

function Download-File {
    param(
        [string]$Url,
        [string]$Destination,
        [long]$MinBytes = 1024
    )
    $tmp = "$Destination.download"
    if (Test-Path $tmp) { Remove-Item -Force $tmp }

    $curlCmd = Get-Command "curl.exe" -ErrorAction SilentlyContinue
    if ($curlCmd) {
        Write-Host "  -> curl: $Url"
        & $curlCmd.Source -fL --retry 3 --retry-delay 2 --connect-timeout 15 -o $tmp $Url
        if ($LASTEXITCODE -ne 0) {
            if (Test-Path $tmp) { Remove-Item -Force $tmp }
            throw "curl failed with exit code $LASTEXITCODE for $Url"
        }
    } else {
        Write-Host "  -> Invoke-WebRequest: $Url"
        Invoke-WebRequest -Uri $Url -OutFile $tmp -UseBasicParsing
    }

    $size = (Get-Item $tmp).Length
    if ($size -lt $MinBytes) {
        Remove-Item -Force $tmp
        throw "Downloaded file too small ($size bytes) from $Url"
    }
    Move-Item -Force $tmp $Destination
}

function Ensure-FileFromUrls {
    param(
        [string]$Label,
        [string]$Destination,
        [string[]]$Urls,
        [long]$MinBytes = 1024
    )
    if (-not $Force -and (Test-Path $Destination) -and ((Get-Item $Destination).Length -ge $MinBytes)) {
        $mb = [math]::Round((Get-Item $Destination).Length / 1MB, 2)
        Write-Host "[SKIP] $Label already present ($mb MB): $Destination" -ForegroundColor Green
        return $true
    }
    Write-Host "[GET ] $Label" -ForegroundColor Cyan
    foreach ($url in $Urls) {
        try {
            Download-File -Url $url -Destination $Destination -MinBytes $MinBytes
            $mb = [math]::Round((Get-Item $Destination).Length / 1MB, 2)
            Write-Host "[OK  ] $Label ($mb MB)" -ForegroundColor Green
            return $true
        } catch {
            Write-Warning "Mirror failed ($url): $($_.Exception.Message)"
        }
    }
    return $false
}

Write-Host "=== Landsoar On-Device ASR & VAD Model Downloader ===" -ForegroundColor Cyan
Write-Host "Repository root: $RepoRoot"

# 1. sherpa-onnx Android AAR (~34.7 MB)
if (-not (Ensure-FileFromUrls -Label "sherpa-onnx-1.10.42.aar" -Destination $AarPath -Urls @($AarUrl) -MinBytes 10000000)) {
    throw "Failed to download sherpa-onnx-1.10.42.aar"
}

# 2. Silero Neural VAD v5 (~2.21 MB, SHA-256 verified)
$SileroExpectedSha256 = "6b99cbfd39246b6706f98ec13c7c50c6b299181f2474fa05cbc8046acc274396"
if (-not (Ensure-FileFromUrls -Label "silero_vad_v5.onnx" -Destination $SileroModelPath -Urls @($SileroUrl) -MinBytes 1000000)) {
    throw "Failed to download silero_vad_v5.onnx"
}
$actualSileroSha = (Get-FileHash -Path $SileroModelPath -Algorithm SHA256).Hash.ToLowerInvariant()
if ($actualSileroSha -ne $SileroExpectedSha256) {
    throw "silero_vad_v5.onnx SHA-256 mismatch: expected $SileroExpectedSha256, got $actualSileroSha"
}
Write-Host "[SHA ] silero_vad_v5.onnx SHA-256 verified ($actualSileroSha)" -ForegroundColor Green

# 3. SenseVoice-Small int8 model (~228 MB) & tokens.txt (~0.30 MB)
$gotModel = Ensure-FileFromUrls -Label "SenseVoice-Small model.int8.onnx" -Destination $SenseModelPath -Urls @(
    "$HfBasePrimary/$HfRepo/model.int8.onnx",
    "$HfBaseFallback/$HfRepo/model.int8.onnx"
) -MinBytes 100000000

$gotTokens = Ensure-FileFromUrls -Label "SenseVoice-Small tokens.txt" -Destination $SenseTokensPath -Urls @(
    "$HfBasePrimary/$HfRepo/tokens.txt",
    "$HfBaseFallback/$HfRepo/tokens.txt"
) -MinBytes 10000

if (-not ($gotModel -and $gotTokens)) {
    Write-Host "[FALLBACK] Downloading official k2-fsa/sherpa-onnx release archive..." -ForegroundColor Yellow
    $tarPath = Join-Path $env:TEMP "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17.tar.bz2"
    $extractDir = Join-Path $env:TEMP "landsoar_sensevoice_extract"
    if (Test-Path $extractDir) { Remove-Item -Recurse -Force $extractDir }
    New-Item -ItemType Directory -Force -Path $extractDir | Out-Null

    Download-File -Url $SenseTarballUrl -Destination $tarPath -MinBytes 500000000
    & tar -xjf $tarPath -C $extractDir `
        "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/model.int8.onnx" `
        "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/tokens.txt"
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to extract SenseVoice archive with tar."
    }
    Copy-Item -Force (Join-Path $extractDir "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17\model.int8.onnx") $SenseModelPath
    Copy-Item -Force (Join-Path $extractDir "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17\tokens.txt") $SenseTokensPath
    Remove-Item -Force $tarPath -ErrorAction SilentlyContinue
    Remove-Item -Recurse -Force $extractDir -ErrorAction SilentlyContinue
}

Write-Host ""
Write-Host "All Landsoar native libraries & offline ONNX models are ready:" -ForegroundColor Green
Get-Item $AarPath, $SenseModelPath, $SenseTokensPath, $SileroModelPath | ForEach-Object {
    $mb = [math]::Round($_.Length / 1MB, 2)
    Write-Host ("  - {0,-28} {1,7} MB  ({2})" -f $_.Name, $mb, $_.FullName)
}
Write-Host ""
Write-Host "Next step: .\gradlew.bat assembleDebug" -ForegroundColor Cyan
