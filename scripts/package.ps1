[CmdletBinding()]
param(
    [ValidateSet('debug', 'distribution')][string]$BuildType = 'debug',
    [string]$BuildOutput,
    [string]$LibVlcCompanion
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'public-source-files.ps1')
# Validate the entire explicit set before copying an APK or creating/overwriting a ZIP.
$sourceFiles = @(Get-CameoPublicSourceFiles -ProjectRoot $projectRoot)
if (-not $BuildOutput) {
    $BuildOutput = (Get-Content -LiteralPath (Join-Path $projectRoot '.tooling\build-output-path.txt') -Raw).Trim()
}
$variantOutput = Join-Path $BuildOutput "outputs\apk\$BuildType"
$metadata = Get-Content -LiteralPath (Join-Path $variantOutput 'output-metadata.json') -Raw | ConvertFrom-Json
if ($metadata.elements.Count -ne 1 -or $metadata.elements[0].outputFile -ne "app-$BuildType.apk") { throw 'Expected one unsplit APK for the requested build type.' }
$apkSource = Join-Path $variantOutput $metadata.elements[0].outputFile
if (-not (Test-Path -LiteralPath $apkSource)) { throw 'Build the app first.' }
$versionName = $metadata.elements[0].versionName
if ($versionName -notmatch '^\d+\.\d+\.\d+(?:-preview)?$') { throw 'Unexpected version.' }
$sourceVersion = $versionName -replace '-preview$', ''
$appGradle = Get-Content -LiteralPath (Join-Path $projectRoot 'app\build.gradle.kts') -Raw
if ($appGradle -notmatch ('(?m)^\s*versionName\s*=\s*"' + [regex]::Escape($versionName) + '"\s*$') -or
    $appGradle -notmatch ('(?m)^\s*versionCode\s*=\s*' + [regex]::Escape([string]$metadata.elements[0].versionCode) + '\s*$')) {
    throw 'The APK version does not match the source.'
}
$newestSource = ($sourceFiles | Where-Object { $_.RelativePath.StartsWith('app/src/main/') -or $_.RelativePath -in @('app/build.gradle.kts','build.gradle.kts','settings.gradle.kts') } | ForEach-Object { (Get-Item -LiteralPath $_.FullName).LastWriteTimeUtc } | Sort-Object -Descending | Select-Object -First 1)
if ((Get-Item -LiteralPath $apkSource).LastWriteTimeUtc -lt $newestSource) { throw 'The APK predates its source. Rebuild before packaging.' }
if ($metadata.applicationId -ne 'dev.pov.tv') { throw 'Unexpected Android package.' }
$companionName = 'Cameo-LibVLC-3.7.7-corresponding-sources.zip'
if ($BuildType -eq 'distribution' -and -not $LibVlcCompanion) { throw 'The distribution requires the matching LibVLC source companion.' }
if ($LibVlcCompanion) {
    $companion = Get-Item -LiteralPath $LibVlcCompanion
    if ($companion.PSIsContainer -or $companion.Name -ne $companionName -or
        (Get-FileHash -LiteralPath $companion.FullName -Algorithm SHA256).Hash -ne '14482948d028d4b5ee66ca2166321ad2cb8ab418825e51bf60463a1b857b4bfe') {
        throw 'The LibVLC companion differs from the reviewed 3.7.7 archive.'
    }
}
$outputRoot = Join-Path $projectRoot 'dist'
New-Item -ItemType Directory -Path $outputRoot -Force | Out-Null
$apkOutput = Join-Path $outputRoot "Cameo-Android-$versionName.apk"
Copy-Item -LiteralPath $apkSource -Destination $apkOutput -Force
Add-Type -AssemblyName System.IO.Compression.FileSystem
$sourceOutput = Join-Path $outputRoot "Cameo-Android-$sourceVersion-source.zip"
$fileStream = [System.IO.File]::Open($sourceOutput, [System.IO.FileMode]::Create)
$archive = [System.IO.Compression.ZipArchive]::new($fileStream, [System.IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($file in $sourceFiles) {
        $relative = $file.RelativePath
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $file.FullName, $relative, [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
} finally { $archive.Dispose(); $fileStream.Dispose() }
$outputs = @($apkOutput, $sourceOutput)
if ($LibVlcCompanion) {
    $companionOutput = Join-Path $outputRoot $companionName
    if ($companion.FullName -ne $companionOutput) { Copy-Item -LiteralPath $companion.FullName -Destination $companionOutput -Force }
    $outputs += $companionOutput
}
$checksums = $outputs | ForEach-Object { $hash = Get-FileHash -LiteralPath $_ -Algorithm SHA256; '{0}  {1}' -f $hash.Hash.ToLowerInvariant(), [System.IO.Path]::GetFileName($_) }
[System.IO.File]::WriteAllLines((Join-Path $outputRoot 'SHA256SUMS.txt'), $checksums)
Get-ChildItem -LiteralPath $outputRoot -File | Select-Object Name, Length
