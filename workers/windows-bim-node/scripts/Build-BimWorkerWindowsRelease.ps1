[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [string] $OutputDirectory
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$releaseManifestName = 'release-manifest.json'
$serviceExecutable = 'Zhuoyu.Bim.WorkerNode.WindowsService.exe'

function Get-AbsoluteLocalPath {
    param([Parameter(Mandatory)][string] $Path)

    if (-not [System.IO.Path]::IsPathRooted($Path) -or
        $Path.StartsWith('\\', [StringComparison]::Ordinal) -or
        $Path.IndexOf([char]0) -ge 0) {
        throw 'OutputDirectory must be an absolute local path.'
    }
    $fullPath = [System.IO.Path]::GetFullPath($Path)
    $root = [System.IO.Path]::GetPathRoot($fullPath)
    $trimCharacters = [char[]]@(
        [System.IO.Path]::DirectorySeparatorChar,
        [System.IO.Path]::AltDirectorySeparatorChar)
    if ($fullPath.TrimEnd($trimCharacters) -eq $root.TrimEnd($trimCharacters)) {
        throw 'OutputDirectory must not be a volume root.'
    }
    return $fullPath.TrimEnd($trimCharacters)
}

function Get-Sha256 {
    param([Parameter(Mandatory)][string] $Path)

    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Write-JsonAtomically {
    param(
        [Parameter(Mandatory)][string] $Path,
        [Parameter(Mandatory)][object] $Value
    )

    $temporary = $Path + '.tmp-' + [Guid]::NewGuid().ToString('N')
    try {
        $json = $Value | ConvertTo-Json -Depth 6
        $utf8 = [System.Text.UTF8Encoding]::new($false)
        [System.IO.File]::WriteAllText($temporary, $json, $utf8)
        [System.IO.File]::Move($temporary, $Path)
    }
    finally {
        if (Test-Path -LiteralPath $temporary -PathType Leaf) {
            Remove-Item -LiteralPath $temporary -Force
        }
    }
}

$workerRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$project = Join-Path $workerRoot (
    'src\Zhuoyu.Bim.WorkerNode.WindowsService\' +
    'Zhuoyu.Bim.WorkerNode.WindowsService.csproj')
if (-not (Test-Path -LiteralPath $project -PathType Leaf)) {
    throw 'Windows Worker service project is missing.'
}

$output = Get-AbsoluteLocalPath $OutputDirectory
if (Test-Path -LiteralPath $output) {
    throw 'OutputDirectory must not already exist.'
}
$parent = Split-Path -Parent $output
[System.IO.Directory]::CreateDirectory($parent) | Out-Null

$dotnet = Get-Command dotnet.exe -ErrorAction Stop
$arguments = @(
    'publish',
    $project,
    '--configuration',
    'Release',
    '--runtime',
    'win-x64',
    '--self-contained',
    'false',
    '--output',
    $output,
    '-p:DebugType=None',
    '-p:DebugSymbols=false',
    '-p:ContinuousIntegrationBuild=true')

& $dotnet.Source @arguments
if ($LASTEXITCODE -ne 0) {
    throw ('dotnet publish failed with exit code {0}.' -f $LASTEXITCODE)
}

$executablePath = Join-Path $output $serviceExecutable
if (-not (Test-Path -LiteralPath $executablePath -PathType Leaf)) {
    throw 'Published release does not contain the expected service executable.'
}
if (@(Get-ChildItem -LiteralPath $output -File -Recurse -Filter '*.pdb').Count -ne 0) {
    throw 'Published release contains forbidden debug symbols.'
}

$rootPrefix = $output + [System.IO.Path]::DirectorySeparatorChar
$members = @(
    Get-ChildItem -LiteralPath $output -File -Recurse -Force |
        Where-Object { $_.Name -ne $releaseManifestName } |
        ForEach-Object {
            $relativePath = $_.FullName.Substring($rootPrefix.Length)
            [pscustomobject][ordered]@{
                RelativePath = $relativePath
                Sha256 = Get-Sha256 $_.FullName
                SizeBytes = [long]$_.Length
            }
        } |
        Sort-Object RelativePath)
if ($members.Count -eq 0) {
    throw 'Published release contains no files.'
}

$manifest = [ordered]@{
    SchemaVersion = 1
    ServiceExecutable = $serviceExecutable
    Files = $members
}
$manifestPath = Join-Path $output $releaseManifestName
Write-JsonAtomically -Path $manifestPath -Value $manifest

Write-Output ('RELEASE_BUILT directory={0}' -f $output)
Write-Output ('RELEASE_MANIFEST_SHA256={0}' -f (Get-Sha256 $manifestPath))
