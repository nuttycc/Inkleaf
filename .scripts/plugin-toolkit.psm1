#Requires -Version 7.0
<#
.SYNOPSIS
    Shared discovery and packaging helpers for the plugin scripts.
.DESCRIPTION
    Imported by install-plugins.ps1 and publish-plugins.ps1. Not meant to run on its own.

    Plugin source lives at plugin-sources/<name>/src/main.js. Optional
    plugin.build.json data affects only the build; every ZIP exposes the same
    root-level manifest.json and main.js contract to the Android host. ZIPs
    are built from captured inputs; dist/build is no longer refreshed.
#>

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$ScriptDirectory = $PSScriptRoot
$RepositoryRoot = [IO.Path]::GetFullPath((Join-Path $ScriptDirectory '..'))
$FixturesRoot = Join-Path $RepositoryRoot 'plugin-sources'
$DistRoot = Join-Path $FixturesRoot 'dist'
$Utf8NoBom = [Text.UTF8Encoding]::new($false)

$PluginNamePattern = '^[A-Za-z0-9][A-Za-z0-9._-]*$'
$PackageVersionPattern = '^[A-Za-z0-9][A-Za-z0-9._+-]*$'
$CalendarVersionPattern = '^(?<date>[0-9]{4}\.[0-9]{2}\.[0-9]{2})\.(?<release>[1-9][0-9]*)\z'
# Match the host's legacy SemVer parser, including the ban on zero-padded numeric prereleases.
$PrereleaseIdentifier = '(?:0|[1-9][0-9]*|[0-9]*[A-Za-z-][0-9A-Za-z-]*)'
$LegacyVersionPattern = '^(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}' +
    "(?:-$PrereleaseIdentifier(?:\.$PrereleaseIdentifier)*)?" +
    '(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?\z'

# --- paths ---------------------------------------------------------------

function Test-IsLink([string]$Path) {
    $item = Get-Item -LiteralPath $Path -Force -ErrorAction SilentlyContinue
    if ($null -eq $item) { return $false }
    return [bool]($item.Attributes -band [IO.FileAttributes]::ReparsePoint)
}

function Test-PathBelow([string]$Path, [string]$Root) {
    $relative = [IO.Path]::GetRelativePath($Root, $Path)
    if ([IO.Path]::IsPathRooted($relative)) { return $false }
    $normalized = $relative.Replace('\', '/')
    return $normalized -ne '..' -and -not $normalized.StartsWith('../')
}

function Get-PathSegments([string]$Path, [string]$Root) {
    $relative = [IO.Path]::GetRelativePath($Root, $Path)
    if ($relative -eq '.') { return @() }
    return @($relative.Split([char[]]@('\', '/'), [StringSplitOptions]::RemoveEmptyEntries))
}

function Assert-PlainDirectory([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path -PathType Container) -or (Test-IsLink $Path)) {
        throw "Directory must exist and must not be a link: $Path"
    }
}

function Assert-SafeInput([string]$Path, [string]$Root, [switch]$Directory) {
    $rootAbsolute = [IO.Path]::GetFullPath($Root)
    $pathAbsolute = [IO.Path]::GetFullPath($Path)
    if (-not (Test-PathBelow $pathAbsolute $rootAbsolute)) {
        throw "Input path must remain below ${rootAbsolute}: $Path"
    }
    $current = $rootAbsolute
    foreach ($segment in (Get-PathSegments $pathAbsolute $rootAbsolute)) {
        $current = Join-Path $current $segment
        if (Test-IsLink $current) {
            throw "Plugin input path must not contain a link: $current"
        }
    }
    if ($Directory) {
        if (-not (Test-Path -LiteralPath $pathAbsolute -PathType Container)) {
            throw "Plugin input directory does not exist: $Path"
        }
    } elseif (-not (Test-Path -LiteralPath $pathAbsolute -PathType Leaf)) {
        throw "Plugin input file does not exist: $Path"
    }
}

function Ensure-SafeDirectory([string]$Path, [string]$Root) {
    $null = [IO.Directory]::CreateDirectory($Root)
    if (-not (Test-Path -LiteralPath $Root -PathType Container) -or (Test-IsLink $Root)) {
        throw "Output root must be a plain directory: $Root"
    }
    $rootAbsolute = [IO.Path]::GetFullPath($Root)
    $pathAbsolute = [IO.Path]::GetFullPath($Path)
    if (-not (Test-PathBelow $pathAbsolute $rootAbsolute)) {
        throw "Path must remain below ${rootAbsolute}: $Path"
    }
    $current = $rootAbsolute
    foreach ($segment in (Get-PathSegments $pathAbsolute $rootAbsolute)) {
        $current = Join-Path $current $segment
        if (Test-Path -LiteralPath $current) {
            if (-not (Test-Path -LiteralPath $current -PathType Container) -or (Test-IsLink $current)) {
                throw "Output directory must not contain a link: $current"
            }
        } else {
            $null = [IO.Directory]::CreateDirectory($current)
        }
    }
}

function ConvertTo-TextBytes([string]$Text) {
    $normalized = $Text.Replace("`r`n", "`n").Replace("`r", "`n")
    return ,$Utf8NoBom.GetBytes($normalized)
}

function Write-TextFile([string]$Path, [string]$Text) {
    [IO.File]::WriteAllBytes($Path, (ConvertTo-TextBytes $Text))
}

function Read-InputText([byte[]]$Bytes) {
    # Match ReadAllText's BOM detection without reopening the working file.
    $reader = [IO.StreamReader]::new([IO.MemoryStream]::new($Bytes, $false), $Utf8NoBom, $true)
    try {
        return $reader.ReadToEnd()
    } finally {
        $reader.Dispose()
    }
}

function Read-JsonObject([byte[]]$Bytes, [string]$Path, [string]$Label) {
    try {
        $raw = Read-InputText $Bytes
        if ([string]::IsNullOrWhiteSpace($raw)) { throw 'file is empty' }
        $value = $raw | ConvertFrom-Json -AsHashtable
    } catch {
        throw "Invalid ${Label} at ${Path}: $($_.Exception.Message)"
    }
    if ($value -isnot [System.Collections.IDictionary]) {
        throw "${Label} must contain a JSON object: $Path"
    }
    return $value
}

# --- release versions -----------------------------------------------------

function Get-ShanghaiDate {
    $timeZoneId = if ($IsWindows) { 'China Standard Time' } else { 'Asia/Shanghai' }
    $timeZone = [TimeZoneInfo]::FindSystemTimeZoneById($timeZoneId)
    return [TimeZoneInfo]::ConvertTimeFromUtc([DateTime]::UtcNow, $timeZone).Date
}

function Resolve-ReleaseDate([string]$Value) {
    if ([string]::IsNullOrWhiteSpace($Value)) { return Get-ShanghaiDate }
    try {
        return [DateTime]::ParseExact(
            $Value,
            [string[]]@('yyyy-MM-dd', 'yyyy.MM.dd'),
            [Globalization.CultureInfo]::InvariantCulture,
            [Globalization.DateTimeStyles]::None
        ).Date
    } catch {
        throw "Release date must use yyyy-MM-dd or yyyy.MM.dd: $Value"
    }
}

function Get-CalendarVersion([DateTime]$Date, [bigint]$Sequence) {
    if ($Sequence -lt 1) { throw "Release sequence must be positive: $Sequence" }
    return $Date.ToString('yyyy.MM.dd', [Globalization.CultureInfo]::InvariantCulture) + ".$Sequence"
}

function Get-CalendarVersionParts([string]$Version) {
    $match = [regex]::Match($Version, $CalendarVersionPattern)
    if (-not $match.Success) { return $null }
    try {
        $date = Resolve-ReleaseDate $match.Groups['date'].Value
    } catch {
        return $null
    }
    return [pscustomobject]@{
        Date = $date
        Sequence = [bigint]::Parse($match.Groups['release'].Value)
    }
}

function Get-NextPluginVersion($Entries, [string]$PluginId, [DateTime]$Date) {
    $lastSequence = [bigint]::Zero
    foreach ($entry in $Entries) {
        if ([string]$entry['id'] -ne $PluginId) { continue }
        $version = [string]$entry['version']
        if ($version -match $LegacyVersionPattern) { continue }
        $parts = Get-CalendarVersionParts $version
        if ($null -eq $parts) { throw "Invalid existing version for ${PluginId}: $version" }
        if ($parts.Date -gt $Date.Date) { throw "${PluginId}: existing version $version is newer than the selected date" }
        if ($parts.Date -eq $Date.Date) {
            $lastSequence = [bigint]::Max($lastSequence, $parts.Sequence)
        }
    }
    return Get-CalendarVersion $Date.Date ($lastSequence + 1)
}

# --- plugin discovery ----------------------------------------------------

function Get-BuildStrategy($Plugin) {
    if ($Plugin.Runtime) { return 'shared runtime + source' }
    return 'standalone source'
}

function Get-VersionedPackageName($Plugin) {
    return "$($Plugin.Name)-plugin-v$($Plugin.Version).zip"
}

# Keep optional paths even when absent: Git must also detect a deleted build
# declaration or a missing asset. Files holds the bytes used by the ZIP writer.
function Add-PluginInput($Inputs, [string]$Path, [switch]$Optional, [switch]$Directory) {
    $Inputs.Paths.Add($Path)
    if ($Optional -and -not (Test-Path -LiteralPath $Path)) { return }
    Assert-SafeInput $Path $FixturesRoot -Directory:$Directory
    $files = if ($Directory) {
        foreach ($item in (Get-ChildItem -LiteralPath $Path -Recurse -Force)) {
            if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) {
                throw "Plugin assets must not contain links: $($item.FullName)"
            }
            if (-not $item.PSIsContainer) { $item.FullName }
        }
    } else {
        $Path
    }
    foreach ($file in $files) {
        if (-not $Inputs.Files.ContainsKey($file)) {
            $Inputs.Files.Add($file, [IO.File]::ReadAllBytes($file))
        }
    }
}

# Discovery needs only the two JSON files. Read scripts and assets only for
# selected plugins, before release validation or when building a local install.
function Get-PluginInputs($Plugin) {
    if ($Plugin.Inputs.Complete) { return $Plugin.Inputs }
    $inputs = [pscustomobject]@{
        Paths = [Collections.Generic.List[string]]::new($Plugin.Inputs.Paths)
        Files = [Collections.Generic.Dictionary[string, byte[]]]::new($Plugin.Inputs.Files, [StringComparer]::Ordinal)
        Complete = $true
    }
    Add-PluginInput $inputs $Plugin.Source
    if ($Plugin.Runtime) { Add-PluginInput $inputs $Plugin.Runtime }
    Add-PluginInput $inputs $Plugin.Assets -Directory -Optional
    return $inputs
}

function Get-Plugin([string]$Directory) {
    $name = Split-Path -Leaf $Directory
    if ($name -notmatch $PluginNamePattern) {
        throw "Plugin directory has an unsupported name: $name"
    }
    Assert-PlainDirectory $Directory

    $inputs = [pscustomobject]@{
        Paths = [Collections.Generic.List[string]]::new()
        Files = [Collections.Generic.Dictionary[string, byte[]]]::new([StringComparer]::Ordinal)
        Complete = $false
    }
    $manifestPath = Join-Path $Directory 'manifest.json'
    $source = Join-Path $Directory 'src' 'main.js'
    Add-PluginInput $inputs $manifestPath
    Assert-SafeInput $source $FixturesRoot
    $manifest = Read-JsonObject $inputs.Files[$manifestPath] $manifestPath 'plugin manifest'
    foreach ($field in @('id', 'version')) {
        $value = $manifest[$field]
        if (-not ($value -is [string]) -or [string]::IsNullOrWhiteSpace($value)) {
            throw "Manifest must declare a non-empty string '${field}': $manifestPath"
        }
    }
    if ($manifest['version'] -notmatch $PackageVersionPattern) {
        throw "Manifest version contains characters that are unsafe in a package filename: $manifestPath"
    }

    $buildPath = Join-Path $Directory 'plugin.build.json'
    $runtime = $null
    Add-PluginInput $inputs $buildPath -Optional
    if ($inputs.Files.ContainsKey($buildPath)) {
        $build = Read-JsonObject $inputs.Files[$buildPath] $buildPath 'plugin build configuration'
        $unknown = @($build.Keys | Where-Object { $_ -ne 'runtime' })
        if ($unknown.Count -gt 0) {
            $fields = ($unknown | Sort-Object) -join ', '
            throw "Unsupported plugin.build.json fields for ${name}: $fields"
        }
        $runtimeValue = $build['runtime']
        if (-not ($runtimeValue -is [string]) -or [string]::IsNullOrWhiteSpace($runtimeValue)) {
            throw "plugin.build.json must declare a non-empty 'runtime': $buildPath"
        }
        $runtimeValue = $runtimeValue.Replace('\', '/')
        if ([IO.Path]::IsPathRooted($runtimeValue) -or $runtimeValue -match '^[A-Za-z]:') {
            throw "Runtime must be relative to the plugin directory: $buildPath"
        }
        $runtime = [IO.Path]::GetFullPath($runtimeValue, $Directory)
        Assert-SafeInput $runtime $FixturesRoot
    }

    return [pscustomobject]@{
        Name             = $name
        Root             = $Directory
        Inputs           = $inputs
        Assets           = Join-Path $Directory 'assets'
        Source           = $source
        ManifestPath     = $manifestPath
        Manifest         = $manifest
        Runtime          = $runtime
        Id               = [string]$manifest['id']
        Version          = [string]$manifest['version']
        ManifestOverride = $false
    }
}

function Set-PluginVersion($Plugin, [string]$Version, [switch]$DebugVersion) {
    if ($null -eq (Get-CalendarVersionParts $Version)) { throw "Invalid calendar version: $Version" }
    if ($DebugVersion) { $Version += '-debug' }
    $manifest = [ordered]@{}
    foreach ($field in $Plugin.Manifest.Keys) {
        $manifest[$field] = $Plugin.Manifest[$field]
    }
    $manifest['version'] = $Version
    $versioned = $Plugin.PSObject.Copy()
    $versioned.Manifest = $manifest
    $versioned.Version = $Version
    $versioned.ManifestOverride = $true
    return $versioned
}

function Get-Plugins([string[]]$Names) {
    Assert-PlainDirectory $FixturesRoot
    $plugins = [System.Collections.Generic.List[object]]::new()
    $failures = [System.Collections.Generic.List[string]]::new()
    $directories = Get-ChildItem -LiteralPath $FixturesRoot -Directory -Force |
        Sort-Object { $_.Name.ToLowerInvariant() }
    foreach ($directory in $directories) {
        if ($Names -and $directory.Name -notin $Names) { continue }
        if (-not (Test-Path -LiteralPath (Join-Path $directory.FullName 'manifest.json'))) {
            continue
        }
        try {
            $plugins.Add((Get-Plugin $directory.FullName))
        } catch {
            $failures.Add($_.Exception.Message)
        }
    }
    if ($failures.Count -gt 0) {
        throw "Invalid plugin directories:`n  - " + ($failures -join "`n  - ")
    }
    if ($plugins.Count -eq 0) {
        if ($Names) { throw "No matching plugins below ${FixturesRoot}: $($Names -join ', ')" }
        throw "No plugins found below $FixturesRoot"
    }
    return $plugins.ToArray()
}

function Find-Plugin([string]$Name, [object[]]$Plugins = $null) {
    if ($Name -notmatch $PluginNamePattern) {
        throw "Plugin must be a simple directory name: $Name"
    }
    $available = if ($null -ne $Plugins) { $Plugins } else { Get-Plugins }
    foreach ($plugin in $available) {
        if ($plugin.Name -eq $Name) { return $plugin }
    }
    $names = ($available | ForEach-Object { $_.Name }) -join ', '
    throw "Unknown plugin '${Name}'. Available plugins: $names"
}

function Select-Plugins([string[]]$Names, [object[]]$Available, [switch]$Snapshot) {
    $selected = [System.Collections.Generic.List[object]]::new()
    $seen = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($name in $Names) {
        if ($seen.Add($name)) {
            $plugin = Find-Plugin $name $Available
            if ($Snapshot) { $plugin.Inputs = Get-PluginInputs $plugin }
            $selected.Add($plugin)
        }
    }
    return $selected.ToArray()
}

# --- packaging -----------------------------------------------------------

function Resolve-OutputPath($Plugin, [string]$Value) {
    $candidate = if ([string]::IsNullOrEmpty($Value)) {
        Join-Path 'plugin-sources/dist' (Get-VersionedPackageName $Plugin)
    } else {
        $Value
    }
    if (-not [IO.Path]::IsPathRooted($candidate)) {
        $candidate = Join-Path $RepositoryRoot $candidate
    }
    $candidate = [IO.Path]::GetFullPath($candidate)
    if (-not $candidate.EndsWith('.zip', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Output path must use the .zip extension'
    }
    if (-not (Test-PathBelow $candidate $DistRoot)) {
        throw "Output path must remain below $DistRoot"
    }
    $buildRoot = [IO.Path]::GetFullPath((Join-Path $DistRoot 'build'))
    if ($candidate -eq $buildRoot -or (Test-PathBelow $candidate $buildRoot)) {
        throw "Output path must not be inside the reserved build directory: $buildRoot"
    }
    Ensure-SafeDirectory (Split-Path -Parent $candidate) $DistRoot
    if ((Test-Path -LiteralPath $candidate -PathType Container) -or (Test-IsLink $candidate)) {
        throw "Output file must not be a directory or link: $candidate"
    }
    return $candidate
}

function Get-PackageEntries($Plugin) {
    $files = (Get-PluginInputs $Plugin).Files
    $entries = [Collections.Generic.SortedDictionary[string, byte[]]]::new([StringComparer]::Ordinal)
    if ($Plugin.ManifestOverride) {
        $json = ConvertTo-Json -Depth 20 -InputObject $Plugin.Manifest
        $entries.Add('manifest.json', (ConvertTo-TextBytes $json))
    } else {
        $entries.Add('manifest.json', $files[$Plugin.ManifestPath])
    }
    if ($Plugin.Runtime) {
        $sourceText = Read-InputText $files[$Plugin.Source]
        $runtimeText = Read-InputText $files[$Plugin.Runtime]
        $generated = "// GENERATED FILE -- do not edit.`n" +
            "// Built from plugin-sources/$($Plugin.Name)/src/main.js.`n" +
            "(function () {`n" +
            "  `"use strict`";`n" +
            "$runtimeText`n$sourceText`n" +
            "})();`n"
        $entries.Add('main.js', (ConvertTo-TextBytes $generated))
    } else {
        $entries.Add('main.js', $files[$Plugin.Source])
    }

    foreach ($path in $files.Keys) {
        if (Test-PathBelow $path $Plugin.Assets) {
            $name = [IO.Path]::GetRelativePath($Plugin.Root, $path).Replace([IO.Path]::DirectorySeparatorChar, [char]'/')
            if ($name.Contains('\') -or $name.Contains(':')) { throw "Invalid asset path: $path" }
            $entries.Add($name, $files[$path])
        }
    }
    return ,$entries
}

function New-PluginPackage($Plugin, [string]$OutputValue, [switch]$IncludeBytes) {
    Write-Host "[info] Packaging $($Plugin.Name) v$($Plugin.Version) ($(Get-BuildStrategy $Plugin))"
    $output = Resolve-OutputPath $Plugin $OutputValue
    $entries = Get-PackageEntries $Plugin
    $buffer = [IO.MemoryStream]::new()
    try {
        $archive = [IO.Compression.ZipArchive]::new($buffer, [IO.Compression.ZipArchiveMode]::Create, $true)
        try {
            foreach ($name in $entries.Keys) {
                $entry = $archive.CreateEntry($name, [IO.Compression.CompressionLevel]::Optimal)
                # Fixed timestamps keep a rebuild of the same source byte-identical, which is
                # what lets an index sha256 assert something about plugin content at all.
                $entry.LastWriteTime = [DateTimeOffset]::new(1980, 1, 1, 0, 0, 0, [TimeSpan]::Zero)
                $entry.ExternalAttributes = 0x1A40000
                $stream = $entry.Open()
                try {
                    $bytes = $entries[$name]
                    $stream.Write($bytes, 0, $bytes.Length)
                } finally {
                    $stream.Dispose()
                }
            }
        } finally {
            $archive.Dispose()
        }
        $packageBytes = $buffer.ToArray()
    } finally {
        $buffer.Dispose()
    }
    $temporary = Join-Path (Split-Path -Parent $output) ('.' + (Split-Path -Leaf $output) + '.' + [guid]::NewGuid().ToString('N') + '.tmp')
    $file = [IO.File]::Open($temporary, [IO.FileMode]::CreateNew)
    try {
        try {
            $file.Write($packageBytes, 0, $packageBytes.Length)
        } finally {
            $file.Dispose()
        }
        Move-Item -LiteralPath $temporary -Destination $output -Force
    } finally {
        if (Test-Path -LiteralPath $temporary) {
            Remove-Item -LiteralPath $temporary -Force -ErrorAction SilentlyContinue
        }
    }
    Write-Host "[ok] Created $output"
    if ($IncludeBytes) { return [pscustomobject]@{ Path = $output; Bytes = $packageBytes } }
    return $output
}

function Get-Sha256Hex([byte[]]$Data) {
    # PowerShell 7.0 runs on .NET Core 3.1, before HashData and ToHexString.
    $hash = [Security.Cryptography.SHA256]::Create()
    try {
        return [BitConverter]::ToString($hash.ComputeHash($Data)).Replace('-', '').ToLowerInvariant()
    } finally {
        $hash.Dispose()
    }
}

Export-ModuleMember -Function Get-Plugins, Find-Plugin, Select-Plugins, New-PluginPackage,
    Get-Sha256Hex, Write-TextFile, Assert-PlainDirectory, Resolve-ReleaseDate,
    Get-CalendarVersion, Get-CalendarVersionParts, Get-NextPluginVersion, Set-PluginVersion
