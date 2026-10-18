[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$workerRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$buildScript = Join-Path $workerRoot 'scripts\Build-BimWorkerWindowsRelease.ps1'
$installScript = Join-Path $workerRoot 'scripts\Install-BimWorkerWindowsService.ps1'
$removeScript = Join-Path $workerRoot 'scripts\Remove-BimWorkerWindowsService.ps1'

function Assert-True {
    param(
        [Parameter(Mandatory)][bool] $Condition,
        [Parameter(Mandatory)][string] $Message
    )

    if (-not $Condition) { throw $Message }
}

function Assert-ScriptParses {
    param([Parameter(Mandatory)][string] $Path)

    $tokens = $null
    $errors = $null
    [void][System.Management.Automation.Language.Parser]::ParseFile(
        $Path,
        [ref] $tokens,
        [ref] $errors)
    if ($errors.Count -ne 0) {
        $messages = @($errors | ForEach-Object { $_.Message }) -join '; '
        throw ('PowerShell parser rejected {0}: {1}' -f $Path, $messages)
    }
}

Assert-True (Test-Path -LiteralPath $buildScript -PathType Leaf) (
    'Missing Windows Worker release builder: {0}' -f $buildScript)
Assert-ScriptParses $buildScript
$buildSource = Get-Content -LiteralPath $buildScript -Raw
foreach ($contract in @(
    'dotnet',
    'publish',
    '--configuration',
    'Release',
    '--runtime',
    'win-x64',
    '--self-contained',
    'false',
    'DebugType=None',
    'DebugSymbols=false',
    'release-manifest.json',
    'ServiceExecutable',
    'RelativePath',
    'Sha256',
    'SizeBytes',
    'Write-JsonAtomically')) {
    Assert-True ($buildSource.Contains($contract)) (
        'Release builder is missing contract: {0}' -f $contract)
}
foreach ($forbidden in @(
    'PfxPassword',
    'ClientSecret',
    'BearerToken',
    'Remove-Item -Recurse',
    'DebugType=portable')) {
    Assert-True (-not $buildSource.Contains($forbidden)) (
        'Release builder contains forbidden behavior: {0}' -f $forbidden)
}

Assert-True (Test-Path -LiteralPath $installScript -PathType Leaf) (
    'Missing Windows Service installer: {0}' -f $installScript)
Assert-ScriptParses $installScript
$installSource = Get-Content -LiteralPath $installScript -Raw

foreach ($contract in @(
    "`$serviceName = 'ZhuoyuBimWorkerNode'",
    "`$displayName = 'Zhuoyu BIM Worker Node'",
    "`$serviceAccount = 'NT SERVICE\ZhuoyuBimWorkerNode'",
    "'sidtype'",
    "'unrestricted'",
    'SetAccessRuleProtection($true, $false)',
    "'S-1-5-18'",
    "'S-1-5-32-544'",
    'Set-ExactReleaseAcl',
    'ReadAndExecute',
    'Release ACL is not exclusive',
    'ReleaseSha256',
    'Get-DirectoryReleaseManifest',
    'Assert-ExactReleaseDirectory',
    'must not be a volume root',
    'must not be nested',
    'must not exist before installation',
    "StartMode = 'Manual'",
    'Enabled = $false',
    'MaxIfcSlots = 0',
    'MaxRvtSlots = 0',
    "CertificateStoreLocation = 'LocalMachine'",
    'CertificateThumbprint',
    "GatewayBaseAddress = `$GatewayBaseAddress.AbsoluteUri",
    'GatewayBaseAddress.Port -ne 18443',
    'UnencryptedWorkspaceRiskAcceptanceId',
    '^riskaccept_[0-9A-Za-z._-]{8,96}$',
    "'failure'",
    "'failureflag'",
    "'host-attempts'",
    "'attempts'",
    "'claims'",
    'HostAttemptStateRoot',
    'AttemptSnapshotRoot',
    'ClaimJournalRoot',
    'Set-ExclusiveServiceStateDirectoryAcl $hostAttemptStateRoot $serviceSid',
    'FailureActionsSha256',
    '$expectedStoredBinaryPath',
    '$release.ExecutablePath -notmatch ''\s''',
    '$configDirectory -notmatch ''\s''',
    'Restore-ReleaseAclSnapshot',
    'Release ACL rollback verification failed',
    'Write-JsonAtomically',
    "State = 'INSTALLED'")) {
    Assert-True ($installSource.Contains($contract)) (
        'Installer is missing contract: {0}' -f $contract)
}

foreach ($forbidden in @(
    'Start-Service',
    "start= 'auto'",
    '[System.IO.Path]::GetRelativePath',
    'ForEach-Object -Parallel',
    'ConvertFrom-Json -AsHashtable',
    'MaxIfcSlots = 1',
    'MaxRvtSlots = 1',
    'PfxPassword',
    "'password='",
    'ClientSecret',
    'BearerToken')) {
    Assert-True (-not $installSource.Contains($forbidden)) (
        'Installer contains forbidden behavior: {0}' -f $forbidden)
}

foreach ($forbiddenIdentity in @(
    'S-1-5-32-545',
    'BUILTIN\Users')) {
    Assert-True (-not $installSource.Contains($forbiddenIdentity)) (
        'Installer must not grant release access to Users: {0}' -f
        $forbiddenIdentity)
}

Assert-True (Test-Path -LiteralPath $removeScript -PathType Leaf) (
    'Missing Windows Service removal script: {0}' -f $removeScript)
Assert-ScriptParses $removeScript
$removeSource = Get-Content -LiteralPath $removeScript -Raw

foreach ($contract in @(
    "`$serviceName = 'ZhuoyuBimWorkerNode'",
    'Read-ExactInstallManifest',
    'Assert-ServiceMatchesManifest',
    "'delete'",
    "State = 'REMOVING'",
    "State = 'REMOVED'",
    'ConfigSha256',
    'HostAttemptStateRoot',
    'AttemptSnapshotRoot',
    'ClaimJournalRoot',
    '$hasAttemptSnapshotRoot',
    'Service install manifest has an incomplete service-state shape.',
    "'host-attempts'",
    'Reclaim-ExclusiveServiceStateDirectory',
    'Host attempt state root is not empty.',
    'FailureActionsSha256',
    'UnencryptedWorkspaceRiskAcceptanceId',
    'Write-JsonAtomically')) {
    Assert-True ($removeSource.Contains($contract)) (
        'Removal script is missing exact-removal contract: {0}' -f $contract)
}

foreach ($forbidden in @(
    'Get-Service *',
    'Remove-Item -Recurse',
    'Remove-Item -Path',
    'sc.exe delete *',
    'Cert:\LocalMachine\My\*')) {
    Assert-True (-not $removeSource.Contains($forbidden)) (
        'Removal script contains a fuzzy delete: {0}' -f $forbidden)
}

Write-Output 'PASS=3 FAIL=0'
