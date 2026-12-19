#requires -Version 7.0
# Use only the recorded actions and the local assets selected for this run.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Instance,
    [string]$Recording,
    [string]$Save,
    [string]$Config,
    [int]$Width,
    [int]$Height,
    [switch]$KeepWorld,
    [switch]$ColdTerrain,
    [switch]$Screenshots
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$Instance = (Get-Item -LiteralPath $Instance).FullName
if (!$Recording) {
    $location = Join-Path $Instance 'config/kavora-replay.json'
    $folder = if (Test-Path -LiteralPath $location) {
        [IO.Path]::GetFullPath((Get-Content -LiteralPath $location -Raw | ConvertFrom-Json).directory, $Instance)
    } else { Join-Path $Instance 'kavora-replays' }
    $Recording = (Get-ChildItem -LiteralPath $folder -File -Filter 'route-*.json' |
        Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1).FullName
}
if (!$Recording) { throw 'No recording found.' }
$route = Get-Content -LiteralPath $Recording -Raw -Encoding utf8 | ConvertFrom-Json
if ($route.version -ne 1 -or !$route.steps.Count) { throw 'Invalid or empty recording.' }
if (!$Save) {
    $name = $route.world.save
    if (!$name -or $name -in '.', '..' -or $name.IndexOfAny([IO.Path]::GetInvalidFileNameChars()) -ge 0) {
        throw 'Invalid world folder name.'
    }
    $Save = Join-Path $Instance "saves/$name"
}
$source = Get-Item -LiteralPath $Save
if (!$source.PSIsContainer -or !(Test-Path -LiteralPath "$Save/level.dat" -PathType Leaf)) { throw 'Missing world data.' }
if (!$Config) { $Config = Join-Path $Instance 'config' }
$cfg = $route.settings
if (!$Width) { $Width = $cfg.width }
if (!$Height) { $Height = $cfg.height }
$relative = '.dev/replays/' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff')
$job = Join-Path $root $relative
$copy = Join-Path $job 'saves/ReplayCopy'
$marker = '.kavora-replay-copy'
function Assert-PlainDirectory([string]$Directory) {
    if ((Get-Item -LiteralPath $Directory -Force).LinkType -or
        (Get-ChildItem -LiteralPath $Directory -Recurse -Force -Attributes ReparsePoint | Select-Object -First 1)) {
        throw "Expected a directory without links: $Directory"
    }
}
# DistantStore identifies a local save by its normalized absolute path and biome seed.
# Copying only the save would start every measurement with an empty far field.
function Get-TerrainKey([string]$Path) {
    $identity = 'save:' + [IO.Path]::GetFullPath($Path) + [char]0 + $route.world.seedId
    $bytes = [Text.Encoding]::UTF8.GetBytes($identity)
    return [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).Substring(0,32).ToLowerInvariant()
}
# The game may have flushed level.dat without flushing the corresponding region files.
# Hold a shared read handle while copying to prevent a concurrent writer.
$lock = $null
if (Test-Path -LiteralPath "$Save/session.lock") {
    try {
        $lock = [IO.File]::Open("$Save/session.lock", 'Open', 'Read', 'Read')
        [void]$lock.ReadByte()
    } catch {
        if ($lock) { $lock.Dispose() }
        throw 'World is in use. Close it or pass a consistent offline snapshot with -Save.'
    }
}
try {
    Assert-PlainDirectory $source.FullName
    if ([IO.Path]::GetFullPath($job).StartsWith($source.FullName + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
        throw 'The test directory must be outside the save.'
    }
    New-Item -Path $job -ItemType Directory | Out-Null
    foreach ($sub in 'mods','config','resourcepacks','saves','saves/ReplayCopy') {
        New-Item -Path "$job/$sub" -ItemType Directory | Out-Null
    }
    # Do not import mod scripts, player identities, stats, backups or maps.
    foreach ($part in 'level.dat','dimensions','data','datapacks','region','entities','poi','DIM-1','DIM1') {
        if (Test-Path -LiteralPath "$Save/$part") { Copy-Item -LiteralPath "$Save/$part" -Destination $copy -Recurse }
    }
    $cache = Join-Path $Instance ('kavora-voxel/sections-v1/' + (Get-TerrainKey $source.FullName))
    if (!$ColdTerrain -and (Test-Path -LiteralPath $cache -PathType Container)) {
        Assert-PlainDirectory $cache
        $target = New-Item -ItemType Directory -Path "$job/kavora-voxel/sections-v1" -Force
        Copy-Item -LiteralPath $cache -Destination (Join-Path $target.FullName (Get-TerrainKey $copy)) -Recurse
        Write-Host 'Staged distant terrain cache.'
    } else {
        Write-Host 'Starting with an empty distant terrain cache.'
    }
    New-Item -ItemType File -Path "$copy/$marker" | Out-Null
} finally {
    if ($lock) { $lock.Dispose() }
}
Write-Host "Recording: $Recording"
Write-Host "Result directory: $job"
Copy-Item -LiteralPath $Recording -Destination "$job/route.json"
foreach ($file in 'sodium-options.json','continuity.json','kavora-voxel.json','kavora-voxel/quality.json') {
    if (Test-Path -LiteralPath "$Config/$file") {
        $target = Join-Path $job "config/$file"
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $target) | Out-Null
        Copy-Item -LiteralPath "$Config/$file" -Destination $target
    }
}
# The game, Fabric API, Sodium and the current renderer are supplied by Loom.
Get-ChildItem -LiteralPath "$Instance/mods" -File -Filter '*.jar' |
    Where-Object Name -Match '^(continuity-|kavora-(dlss|fsr|xess)-)' |
    Copy-Item -Destination "$job/mods"
foreach ($pack in $cfg.packs) {
    if (!$pack.StartsWith('file/')) { continue }
    $file = $pack.Substring(5)
    if (!$file -or $file -in '.', '..' -or $file.IndexOfAny([IO.Path]::GetInvalidFileNameChars()) -ge 0) {
        throw "Invalid resource pack name: $file"
    }
    $asset = Get-Item -LiteralPath "$Instance/resourcepacks/$file"
    if ($asset.PSIsContainer) { Assert-PlainDirectory $asset.FullName }
    Copy-Item -LiteralPath $asset.FullName -Destination "$job/resourcepacks" -Recurse
}
$options = [ordered]@{}
foreach ($line in Get-Content -LiteralPath "$Instance/options.txt") {
    if ($line -match '^(version|ao|autoJump|biomeBlendRadius|chunkSectionFadeInTime|cutoutLeaves|entityDistanceScaling|entityShadows|fovEffectScale|gamma|graphicsPreset|guiScale|maxAnisotropyBit|textureFiltering|mipmapLevels|particles|prioritizeChunkUpdates|vignette|incompatibleResourcePacks):(.+)$') {
        $options[$Matches[1]] = $Matches[2]
    }
}
$options['fov'] = (($cfg.fov - 70) / 40.0).ToString([cultureinfo]::InvariantCulture)
$options['bobView'] = $cfg.bob.ToString().ToLowerInvariant()
$options['resourcePacks'] = ConvertTo-Json -InputObject @($cfg.packs) -Compress
$options['simulationDistance'] = $cfg.simulation
$options['renderDistance'] = $cfg.distance
$options.GetEnumerator() | ForEach-Object { "$($_.Key):$($_.Value)" } |
    Set-Content -LiteralPath "$job/options.txt" -Encoding utf8NoBOM
@'
fullscreen:false
pauseOnLostFocus:false
onboardAccessibility:false
tutorialStep:none
enableVsync:false
maxFps:260
improvedTransparency:false
soundCategory_master:0.0
'@ | Add-Content -LiteralPath "$job/options.txt" -Encoding utf8NoBOM
$extra = @()
if ($Screenshots) {
    Write-Host 'Screenshots enabled. Use a separate run for frame timings.'
    $extra += '-PreplayScreenshots'
}
& "$root/dev.ps1" --offline --console=plain "-PreplayDir=$relative" "-Pwidth=$Width" "-Pheight=$Height" @extra runReplay *> "$job/game.log"
if ($LASTEXITCODE -ne 0 -or !(Test-Path -LiteralPath "$job/movement.csv")) {
    Get-Content -LiteralPath "$job/game.log" -Tail 25
    throw "Replay incomplete. See $job/game.log"
}
$movement = @(Import-Csv -LiteralPath "$job/movement.csv")
$frames = @(Import-Csv -LiteralPath "$job/frames.csv")
if ($movement.Count -ne $route.steps.Count -or !$frames.Count) { throw 'Incomplete replay samples.' }
$maxError = ($movement | Measure-Object error_blocks -Maximum).Maximum
Write-Host "$($movement.Count) ticks, $($frames.Count) rendered frames, max per-tick deviation $maxError blocks"
$changed = @($movement | Where-Object hands_match -eq 'false')
if ($changed.Count) { Write-Warning "Hand state differed on $($changed.Count) ticks. See movement.csv." }
if (Test-Path -LiteralPath "$job/voxel-gpu.csv") {
    $gpu = @(Import-Csv -LiteralPath "$job/voxel-gpu.csv" | Where-Object scene -Like 'route*')
    if ($gpu.Count) {
        & python -B "$root/tools/profile.py" "$job/voxel-gpu.csv" |
            ConvertFrom-Csv | Where-Object scene -Like 'route*' |
            Export-Csv -LiteralPath "$job/summary.csv"
        Import-Csv -LiteralPath "$job/summary.csv" | Format-Table scene,samples,p50_gpu_frame_ms,p95_gpu_frame_ms,p50_cpu_interval_ms,p50_vma_local_allocated_mib
    }
}
if (!$KeepWorld) {
    foreach ($part in 'saves/ReplayCopy','resourcepacks','mods','kavora-voxel') {
        $path = [IO.Path]::GetFullPath((Join-Path $job $part))
        if (!(Test-Path -LiteralPath $path)) { continue }
        if (!$path.StartsWith([IO.Path]::GetFullPath($job) + [IO.Path]::DirectorySeparatorChar) -or
            $path -eq $source.FullName -or ($part -eq 'saves/ReplayCopy' -and !(Test-Path -LiteralPath "$path/$marker"))) {
            throw "Unexpected temporary path: $path"
        }
        Assert-PlainDirectory $path
        Remove-Item -LiteralPath $path -Recurse -Force
    }
}
