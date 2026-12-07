[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$GameDirectory,
    [Parameter(Mandatory)][string]$RemixReleaseJar,
    [string]$MaterialsZip
)
$ErrorActionPreference = 'Stop'
$game = (Resolve-Path -LiteralPath $GameDirectory).ProviderPath
$archivePath = (Resolve-Path -LiteralPath $RemixReleaseJar).ProviderPath
$runtime = Join-Path $game 'remix-sdk'
$expectedHash = '13e1c2ea214b4156e91afb8d6034bf76f1a14a117cd59ec166e53c3840c5bd30'
if ((Get-FileHash -LiteralPath $archivePath -Algorithm SHA256).Hash -ne $expectedHash) {
    throw 'Use the official RTX Remix Minecraft v0.1.1 release JAR (7d2ba9f).'
}

$materialsDestination = Join-Path $game 'rtx-materials.zip'
if ($MaterialsZip) {
    $materials = (Resolve-Path -LiteralPath $MaterialsZip).ProviderPath
    $materialsHash = 'C9C854382DA604CC14148022765F7232D427651C10A82CE8E2049C499FB13255'
    if ((Get-FileHash -LiteralPath $materials).Hash -ne $materialsHash) {
        throw 'Use the official RTX-Remix-Materials-0.61.0.zip.'
    }
    if ((Test-Path -LiteralPath $materialsDestination) -and
            (Get-FileHash -LiteralPath $materialsDestination).Hash -ne $materialsHash) {
        throw "A different materials archive is installed at $materialsDestination."
    }
}

function Write-ArchiveEntry($entry, [string]$destination) {
    [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($destination)) | Out-Null
    [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $destination, $false)
}

Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead($archivePath)
$stage = Join-Path $game ("remix-sdk.stage-" + [Guid]::NewGuid().ToString('N'))
$existing = Test-Path -LiteralPath $runtime
try {
    foreach ($entry in $zip.Entries) {
        if (!$entry.Name) { continue }
        if ($entry.FullName.StartsWith('native/remix-sdk-win64/', [StringComparison]::Ordinal)) {
            $relative = $entry.FullName.Substring('native/remix-sdk-win64/'.Length)
        } elseif ($entry.FullName.StartsWith('packaging/licenses/remix-runtime/', [StringComparison]::Ordinal)) {
            $relative = 'licenses/' + $entry.FullName.Substring('packaging/licenses/remix-runtime/'.Length)
        } else {
            continue
        }
        if ($existing) {
            $path = Join-Path $runtime $relative
            if (!(Test-Path -LiteralPath $path -PathType Leaf)) { throw "Existing runtime is missing $relative" }
            $stream = $entry.Open()
            try { $expected = (Get-FileHash -InputStream $stream).Hash } finally { $stream.Dispose() }
            if ((Get-FileHash -LiteralPath $path).Hash -ne $expected) { throw "Existing runtime differs at $relative" }
        } else {
            $output = [IO.Path]::GetFullPath((Join-Path $stage $relative))
            if (!$output.StartsWith($stage + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
                throw "Unexpected runtime entry $relative"
            }
            Write-ArchiveEntry $entry $output
        }
    }
    if (!$existing) { [IO.Directory]::Move($stage, $runtime) }
    foreach ($name in @('rtx.conf', 'textures/overcast_thunderstorm_bc6u.dds', 'textures/water_normals_flipbook.dds')) {
        $output = Join-Path $game $name
        if (!(Test-Path -LiteralPath $output)) { Write-ArchiveEntry ($zip.GetEntry("native/$name")) $output }
    }
    $dxvkConf = Join-Path $game 'dxvk.conf'
    if (!(Test-Path -LiteralPath $dxvkConf)) {
        @(
            '# Managed by RTX Remix for GTNH to allow testing on older NVIDIA drivers.'
            '# Override with -Drtxremix.gtnh.minNvidiaDriver=<ver> (e.g. 535.00, 0.00, or default).'
            'dxvk.nvidiaMinDriver = 535.00'
        ) | Set-Content -LiteralPath $dxvkConf -Encoding UTF8
    }
    if ($MaterialsZip -and !(Test-Path -LiteralPath $materialsDestination)) {
        [IO.File]::Copy($materials, $materialsDestination, $false)
    }
} finally {
    $zip.Dispose()
    if (Test-Path -LiteralPath $stage) {
        $resolved = (Resolve-Path -LiteralPath $stage).ProviderPath
        if ([IO.Path]::GetDirectoryName($resolved) -eq $game -and
                [IO.Path]::GetFileName($resolved) -match '^remix-sdk\.stage-[a-f0-9]{32}$') {
            Remove-Item -LiteralPath $resolved -Recurse -Force
        }
    }
}
Write-Output "Verified RTX Remix v0.1.1 (Windows x64) in $runtime"
