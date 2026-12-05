[CmdletBinding()]
param(
    [ValidateSet('debug', 'distribution')][string]$BuildType = 'debug',
    [string]$BuildOutput
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'public-source-files.ps1')
$sourceFiles = @(Get-CameoPublicSourceFiles -ProjectRoot $projectRoot)
if (-not $BuildOutput) {
    $BuildOutput = (Get-Content -LiteralPath (Join-Path $projectRoot '.tooling\build-output-path.txt') -Raw).Trim()
}
$metadata = Get-Content -LiteralPath (Join-Path $BuildOutput "outputs\apk\$BuildType\output-metadata.json") -Raw | ConvertFrom-Json
$versionName = $metadata.elements[0].versionName
if ($versionName -notmatch '^\d+\.\d+\.\d+(?:-preview)?$') { throw 'Unexpected version.' }
$version = $versionName -replace '-preview$', ''
$distRoot = Join-Path $projectRoot 'dist'
$checksumsPath = Join-Path $distRoot 'SHA256SUMS.txt'
$apkName = "Cameo-Android-$versionName.apk"
$sourceName = "Cameo-Android-$version-source.zip"
$companionName = 'Cameo-LibVLC-3.7.7-corresponding-sources.zip'
$requiredAssets = @($apkName, $sourceName)
if ($BuildType -eq 'distribution') { $requiredAssets += $companionName }
$assetNames = @()
foreach ($line in Get-Content -LiteralPath $checksumsPath) {
    if ($line -notmatch '^([a-fA-F0-9]{64})  ([A-Za-z0-9.-]+)$') { throw 'Invalid release checksum entry.' }
    $digest = $Matches[1]
    $name = $Matches[2]
    if ($name -notin @($apkName, $sourceName, $companionName) -or $name -in $assetNames) { throw 'Unexpected or duplicate release asset.' }
    if ((Get-FileHash -LiteralPath (Join-Path $distRoot $name) -Algorithm SHA256).Hash -ne $digest) { throw "Checksum mismatch for $name." }
    $assetNames += $name
}
foreach ($name in $requiredAssets) {
    if ($name -notin $assetNames) { throw "Missing checksum for $name." }
}

Add-Type -AssemblyName System.IO.Compression.FileSystem
$sourceArchive = [IO.Compression.ZipFile]::OpenRead((Join-Path $distRoot $sourceName))
try {
    if ($sourceArchive.Entries.Count -ne $sourceFiles.Count) { throw 'Repackage the source ZIP. The source inventory changed.' }
    foreach ($file in $sourceFiles) {
        $entry = $sourceArchive.GetEntry($file.RelativePath)
        if (-not $entry -or $entry.Length -ne $file.Length) { throw 'Repackage the source ZIP. The source inventory changed.' }
        $stream = $entry.Open()
        try { $digest = (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash } finally { $stream.Dispose() }
        if ($digest -ne (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash) { throw 'Repackage the source ZIP. The source contents changed.' }
    }
} finally { $sourceArchive.Dispose() }

$destination = Join-Path $projectRoot "dist\github-ready-$version"
if (Test-Path -LiteralPath $destination) { throw "A prepared bundle already exists at $destination. Review it before preparing another bundle." }
$sourceRoot = Join-Path $destination 'source'
$releaseRoot = Join-Path $destination 'release'
New-Item -ItemType Directory -Path $sourceRoot, $releaseRoot -Force | Out-Null

# Both exporters consume the same fully validated, explicit source set.
foreach ($file in $sourceFiles) {
    $target = Join-Path $sourceRoot $file.RelativePath
    New-Item -ItemType Directory -Path (Split-Path -Parent $target) -Force | Out-Null
    Copy-Item -LiteralPath $file.FullName -Destination $target
}
foreach ($name in ($assetNames + 'SHA256SUMS.txt')) {
    Copy-Item -LiteralPath (Join-Path $distRoot $name) -Destination (Join-Path $releaseRoot $name)
}
$manifest = Get-ChildItem -LiteralPath $sourceRoot -Recurse -File | ForEach-Object {
    [pscustomobject]@{ path = [System.IO.Path]::GetRelativePath($sourceRoot, $_.FullName).Replace('\', '/'); bytes = $_.Length; sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant() }
}
$manifest | Sort-Object path | ConvertTo-Json -Depth 3 | Set-Content -LiteralPath (Join-Path $destination 'source-manifest.json') -Encoding utf8
Copy-Item -LiteralPath (Join-Path $projectRoot "docs\RELEASE_NOTES_$version.md") -Destination (Join-Path $releaseRoot 'RELEASE_NOTES.md')
Write-Output "GitHub source and release bundle prepared: $destination"
Write-Output 'No repository has been created and nothing has been uploaded. Owner approval is required before publication.'
