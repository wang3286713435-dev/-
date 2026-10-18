[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [string] $ManifestPath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$serviceName = 'ZhuoyuBimWorkerNode'
$displayName = 'Zhuoyu BIM Worker Node'
$serviceAccount = 'NT SERVICE\ZhuoyuBimWorkerNode'
$administratorsSid = 'S-1-5-32-544'

function Assert-WindowsAdministrator {
    if ($PSVersionTable.PSEdition -eq 'Core' -and
        -not [System.Runtime.InteropServices.RuntimeInformation]::IsOSPlatform(
            [System.Runtime.InteropServices.OSPlatform]::Windows)) {
        throw 'Windows Service removal requires Windows.'
    }
    $identity = [System.Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = [System.Security.Principal.WindowsPrincipal]::new($identity)
    if (-not $principal.IsInRole(
        [System.Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw 'Windows Service removal requires an elevated administrator session.'
    }
}

function Get-Sha256 {
    param([Parameter(Mandatory)][string] $Path)

    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Get-ByteArraySha256 {
    param([Parameter(Mandatory)][byte[]] $Value)

    $sha256 = [System.Security.Cryptography.SHA256]::Create()
    try {
        return ([BitConverter]::ToString(
            $sha256.ComputeHash($Value))).Replace('-', '').ToLowerInvariant()
    }
    finally { $sha256.Dispose() }
}

function Assert-ManifestContainsNoSecrets {
    param([Parameter(Mandatory)][object] $Manifest)

    foreach ($property in $Manifest.PSObject.Properties) {
        if ($property.Name -match '(?i)(password|secret|token|credential|pfx|private.?key.?material)') {
            throw ('Manifest contains a forbidden secret field: {0}' -f $property.Name)
        }
    }
}

function Assert-ExactProperties {
    param(
        [Parameter(Mandatory)][object] $Value,
        [Parameter(Mandatory)][string[]] $Names
    )

    $difference = @(Compare-Object -ReferenceObject ($Names | Sort-Object) `
        -DifferenceObject @($Value.PSObject.Properties.Name | Sort-Object))
    if ($difference.Count -ne 0) {
        throw 'Service install manifest has an unexpected shape.'
    }
}

function Read-ExactInstallManifest {
    param([Parameter(Mandatory)][string] $Path)

    if (-not [System.IO.Path]::IsPathRooted($Path) -or
        -not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw 'An existing absolute service install manifest is required.'
    }
    $manifest = Get-Content -LiteralPath $Path -Raw | ConvertFrom-Json
    Assert-ManifestContainsNoSecrets $manifest
    $common = @(
        'SchemaVersion', 'State', 'ServiceName', 'DisplayName',
        'ServiceAccount', 'ServiceSidType', 'NodeId', 'ServiceSid',
        'StartMode', 'Enabled', 'MaxIfcSlots', 'MaxRvtSlots',
        'FailureResetPeriodSeconds', 'FailureFirstRestartDelayMilliseconds',
        'FailureSecondRestartDelayMilliseconds',
        'FailureActionsOnNonCrashFailures', 'FailureActionsSha256',
        'GatewayBaseAddress', 'UnencryptedWorkspaceRiskAcceptanceId',
        'CertificateStoreLocation',
        'CertificateThumbprint', 'CertificateManifestPath',
        'CertificateManifestSha256', 'ReleaseDirectory',
        'ReleaseManifestPath', 'ReleaseSha256', 'ExecutablePath',
        'ExecutableSha256', 'BinaryPathName', 'WorkspaceRoot',
        'QuarantineRoot', 'StateRoot', 'HostAttemptStateRoot',
        'ConfigPath', 'ConfigSha256',
        'InstalledAtUtc')
    $propertyNames = @($manifest.PSObject.Properties.Name)
    $hasAttemptSnapshotRoot = $propertyNames -contains 'AttemptSnapshotRoot'
    $hasClaimJournalRoot = $propertyNames -contains 'ClaimJournalRoot'
    if ($hasAttemptSnapshotRoot -ne $hasClaimJournalRoot) {
        throw 'Service install manifest has an incomplete service-state shape.'
    }
    if ($hasAttemptSnapshotRoot) {
        $common += @('AttemptSnapshotRoot', 'ClaimJournalRoot')
    }
    $expected = switch ($manifest.State) {
        'INSTALLED' { $common }
        'REMOVING' { $common + 'RemovalStartedAtUtc' }
        'REMOVED' { $common + @('RemovalStartedAtUtc', 'RemovedAtUtc') }
        default { throw 'Service install manifest is not removable.' }
    }
    Assert-ExactProperties $manifest $expected
    if ([int]$manifest.SchemaVersion -ne 1 -or
        $manifest.ServiceName -ne $serviceName -or
        $manifest.DisplayName -ne $displayName -or
        $manifest.ServiceAccount -ne $serviceAccount -or
        $manifest.ServiceSidType -ne 'UNRESTRICTED' -or
        $manifest.NodeId -notmatch '^bimnode_[0-9a-f]{64}$' -or
        $manifest.ServiceSid -notmatch '^S-1-5-80-(\d+-){4}\d+$' -or
        $manifest.StartMode -ne 'Manual' -or
        [bool]$manifest.Enabled -or
        [int]$manifest.MaxIfcSlots -ne 0 -or
        [int]$manifest.MaxRvtSlots -ne 0 -or
        [int]$manifest.FailureResetPeriodSeconds -ne 86400 -or
        [int]$manifest.FailureFirstRestartDelayMilliseconds -ne 60000 -or
        [int]$manifest.FailureSecondRestartDelayMilliseconds -ne 300000 -or
        -not [bool]$manifest.FailureActionsOnNonCrashFailures -or
        $manifest.FailureActionsSha256 -notmatch '^[0-9a-f]{64}$' -or
        ([uri]$manifest.GatewayBaseAddress).Scheme -ne 'https' -or
        ([uri]$manifest.GatewayBaseAddress).Port -ne 18443 -or
        ($null -ne $manifest.UnencryptedWorkspaceRiskAcceptanceId -and
            [string]$manifest.UnencryptedWorkspaceRiskAcceptanceId -notmatch
                '^riskaccept_[0-9A-Za-z._-]{8,96}$') -or
        $manifest.CertificateStoreLocation -ne 'LocalMachine' -or
        $manifest.CertificateThumbprint -notmatch '^[0-9A-F]{40,64}$' -or
        $manifest.CertificateManifestSha256 -notmatch '^[0-9a-f]{64}$' -or
        $manifest.ReleaseSha256 -notmatch '^[0-9a-f]{64}$' -or
        $manifest.ExecutableSha256 -notmatch '^[0-9a-f]{64}$' -or
        $manifest.ConfigSha256 -notmatch '^[0-9a-f]{64}$') {
        throw 'Service install manifest does not match the fail-closed policy.'
    }
    $serviceStateRootNames = @('HostAttemptStateRoot')
    if ($hasAttemptSnapshotRoot) {
        $serviceStateRootNames += @('AttemptSnapshotRoot', 'ClaimJournalRoot')
    }
    foreach ($name in @(
        'CertificateManifestPath', 'ReleaseDirectory', 'ReleaseManifestPath',
        'ExecutablePath', 'WorkspaceRoot', 'QuarantineRoot', 'StateRoot',
        'ConfigPath') + $serviceStateRootNames) {
        if (-not [System.IO.Path]::IsPathRooted([string]$manifest.$name)) {
            throw ('Service install manifest contains a non-absolute {0}.' -f $name)
        }
    }
    $expectedManifestPath = [System.IO.Path]::GetFullPath($Path)
    $statePrefix = [System.IO.Path]::GetFullPath([string]$manifest.StateRoot) +
        [System.IO.Path]::DirectorySeparatorChar
    if (-not $expectedManifestPath.StartsWith(
        $statePrefix, [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Service install manifest is outside its exact StateRoot.'
    }
    $expectedHostAttemptStateRoot = Join-Path `
        ([System.IO.Path]::GetFullPath([string]$manifest.StateRoot)) `
        'host-attempts'
    if (-not [StringComparer]::OrdinalIgnoreCase.Equals(
            [System.IO.Path]::GetFullPath(
                [string]$manifest.HostAttemptStateRoot),
            $expectedHostAttemptStateRoot)) {
        throw 'HostAttemptStateRoot is outside the exact StateRoot.'
    }
    if ($hasAttemptSnapshotRoot) {
        foreach ($binding in @(
            @('AttemptSnapshotRoot', 'attempts'),
            @('ClaimJournalRoot', 'claims'))) {
            $expected = Join-Path `
                ([System.IO.Path]::GetFullPath([string]$manifest.StateRoot)) `
                $binding[1]
            if (-not [StringComparer]::OrdinalIgnoreCase.Equals(
                    [System.IO.Path]::GetFullPath(
                        [string]$manifest.($binding[0])),
                    $expected)) {
                throw ('{0} is outside the exact StateRoot.' -f $binding[0])
            }
        }
    }
    return $manifest
}

function Write-JsonAtomically {
    param(
        [Parameter(Mandatory)][string] $Path,
        [Parameter(Mandatory)][object] $Value
    )

    $temporary = '{0}.{1}.tmp' -f $Path, [Guid]::NewGuid().ToString('N')
    try {
        [System.IO.File]::WriteAllText(
            $temporary,
            ($Value | ConvertTo-Json -Depth 12),
            [System.Text.UTF8Encoding]::new($false))
        Move-Item -LiteralPath $temporary -Destination $Path -Force
    }
    finally {
        if (Test-Path -LiteralPath $temporary) {
            Remove-Item -LiteralPath $temporary -Force
        }
    }
}

function Invoke-ServiceControl {
    param([Parameter(Mandatory)][string[]] $Arguments)

    $sc = Join-Path $env:SystemRoot 'System32\sc.exe'
    $output = @(& $sc @Arguments 2>&1)
    if ($LASTEXITCODE -ne 0) {
        throw ('Windows Service control failed ({0}).' -f $Arguments[0])
    }
    return $output
}

function Assert-ServiceMatchesManifest {
    param([Parameter(Mandatory)][object] $Manifest)

    $keyPath = 'HKLM:\SYSTEM\CurrentControlSet\Services\{0}' -f $serviceName
    if (-not (Test-Path -LiteralPath $keyPath)) {
        throw 'The exact manifest-bound service does not exist.'
    }
    $service = Get-ItemProperty -LiteralPath $keyPath
    if ($service.ImagePath -ne $Manifest.BinaryPathName -or
        $service.DisplayName -ne $displayName -or
        $service.ObjectName -ne $serviceAccount -or
        [int]$service.Start -ne 3 -or
        [int]$service.ServiceSidType -ne 1 -or
        [int]$service.FailureActionsOnNonCrashFailures -ne 1 -or
        $service.FailureActions -isnot [byte[]] -or
        $service.FailureActions.Length -eq 0 -or
        (Get-ByteArraySha256 ([byte[]]$service.FailureActions)) -ne
            $Manifest.FailureActionsSha256) {
        throw 'Refusing to remove a service that differs from the exact manifest.'
    }
    $serviceStateRoots = @($Manifest.HostAttemptStateRoot)
    if ($Manifest.PSObject.Properties.Name -contains 'AttemptSnapshotRoot') {
        $serviceStateRoots += @(
            $Manifest.AttemptSnapshotRoot,
            $Manifest.ClaimJournalRoot)
    }
    $missingServiceStateRoot = @($serviceStateRoots | Where-Object {
        -not (Test-Path -LiteralPath $_ -PathType Container)
    }).Count -ne 0
    if (-not (Test-Path -LiteralPath $Manifest.ReleaseManifestPath -PathType Leaf) -or
        (Get-Sha256 $Manifest.ReleaseManifestPath) -ne $Manifest.ReleaseSha256 -or
        -not (Test-Path -LiteralPath $Manifest.ExecutablePath -PathType Leaf) -or
        (Get-Sha256 $Manifest.ExecutablePath) -ne $Manifest.ExecutableSha256 -or
        -not (Test-Path -LiteralPath $Manifest.CertificateManifestPath -PathType Leaf) -or
        (Get-Sha256 $Manifest.CertificateManifestPath) -ne
            $Manifest.CertificateManifestSha256 -or
        $missingServiceStateRoot -or
        -not (Test-Path -LiteralPath $Manifest.ConfigPath -PathType Leaf) -or
        (Get-Sha256 $Manifest.ConfigPath) -ne $Manifest.ConfigSha256) {
        throw 'Manifest-bound release, certificate, or configuration has drifted.'
    }
    $sidOutput = (Invoke-ServiceControl @('showsid', $serviceName)) -join "`n"
    if ($sidOutput -notmatch [regex]::Escape([string]$Manifest.ServiceSid)) {
        throw 'Manifest-bound service SID has drifted.'
    }
}

function Wait-ServiceStopped {
    $service = Get-Service -Name $serviceName
    if ($service.Status -ne [System.ServiceProcess.ServiceControllerStatus]::Stopped) {
        [void](Invoke-ServiceControl @('stop', $serviceName))
        $service.WaitForStatus(
            [System.ServiceProcess.ServiceControllerStatus]::Stopped,
            [TimeSpan]::FromSeconds(30))
        $service.Refresh()
        if ($service.Status -ne [System.ServiceProcess.ServiceControllerStatus]::Stopped) {
            throw 'Manifest-bound service did not stop within 30 seconds.'
        }
    }
}

function Reclaim-ExclusiveServiceStateDirectory {
    param(
        [Parameter(Mandatory)][string] $Path,
        [Parameter(Mandatory)][string] $ServiceSid
    )

    if (-not (Test-Path -LiteralPath $Path -PathType Container)) {
        throw 'Host attempt state root is unavailable.'
    }
    $serviceIdentity = [System.Security.Principal.SecurityIdentifier]::new(
        $ServiceSid)
    $security = (Get-Item -LiteralPath $Path -Force).GetAccessControl()
    $rules = @($security.GetAccessRules(
        $true, $true, [System.Security.Principal.SecurityIdentifier]))
    $allow = [System.Security.AccessControl.AccessControlType]::Allow
    $fullControl = [System.Security.AccessControl.FileSystemRights]::FullControl
    if (-not $security.AreAccessRulesProtected -or
        $security.GetOwner(
            [System.Security.Principal.SecurityIdentifier]).Value -ne
            $serviceIdentity.Value -or
        $rules.Count -ne 1 -or
        $rules[0].IsInherited -or
        $rules[0].IdentityReference.Value -ne $serviceIdentity.Value -or
        $rules[0].AccessControlType -ne $allow -or
        (($rules[0].FileSystemRights -band $fullControl) -ne $fullControl)) {
        throw 'Host attempt state root ACL differs from the exact service policy.'
    }

    $administratorIdentity = `
        [System.Security.Principal.SecurityIdentifier]::new($administratorsSid)
    $replacement = [System.Security.AccessControl.DirectorySecurity]::new()
    $replacement.SetOwner($administratorIdentity)
    $replacement.SetAccessRuleProtection($true, $false)
    $replacement.AddAccessRule(
        [System.Security.AccessControl.FileSystemAccessRule]::new(
            $administratorIdentity,
            $fullControl,
            [System.Security.AccessControl.InheritanceFlags]::ContainerInherit -bor
                [System.Security.AccessControl.InheritanceFlags]::ObjectInherit,
            [System.Security.AccessControl.PropagationFlags]::None,
            $allow))
    (Get-Item -LiteralPath $Path -Force).SetAccessControl($replacement)
}

Assert-WindowsAdministrator
$manifestFile = [System.IO.Path]::GetFullPath($ManifestPath)
$manifest = Read-ExactInstallManifest $manifestFile
$serviceKey = 'HKLM:\SYSTEM\CurrentControlSet\Services\{0}' -f $serviceName

if ($manifest.State -eq 'REMOVED') {
    if ((Test-Path -LiteralPath $serviceKey) -or
        (Test-Path -LiteralPath $manifest.ConfigPath)) {
        throw 'Removed manifest conflicts with remaining service state.'
    }
    Write-Output ('REMOVED service={0} state=REMOVED' -f $serviceName)
    exit 0
}

if ($manifest.State -eq 'INSTALLED') {
    Assert-ServiceMatchesManifest $manifest
    $manifest | Add-Member -NotePropertyName RemovalStartedAtUtc `
        -NotePropertyValue ([DateTimeOffset]::UtcNow.ToString('O'))
    $manifest.State = 'REMOVING'
    Write-JsonAtomically $manifestFile $manifest
}

if (Test-Path -LiteralPath $serviceKey) {
    Assert-ServiceMatchesManifest $manifest
    Wait-ServiceStopped
    [void](Invoke-ServiceControl @('delete', $serviceName))
    for ($index = 0; $index -lt 60 -and
        (Test-Path -LiteralPath $serviceKey); $index++) {
        Start-Sleep -Milliseconds 250
    }
    if (Test-Path -LiteralPath $serviceKey) {
        throw 'Manifest-bound service deletion did not complete.'
    }
}
elseif ($manifest.State -ne 'REMOVING') {
    throw 'Refusing fuzzy removal without the exact service.'
}

$serviceStateRoots = @($manifest.HostAttemptStateRoot)
if ($manifest.PSObject.Properties.Name -contains 'AttemptSnapshotRoot') {
    $serviceStateRoots += @(
        $manifest.AttemptSnapshotRoot,
        $manifest.ClaimJournalRoot)
}
foreach ($serviceStateRoot in $serviceStateRoots) {
    if (Test-Path -LiteralPath $serviceStateRoot -PathType Container) {
        Reclaim-ExclusiveServiceStateDirectory `
            $serviceStateRoot $manifest.ServiceSid
        $hostAttemptEntries = @(Get-ChildItem `
            -LiteralPath $serviceStateRoot `
            -Force | Select-Object -First 1)
        if ($hostAttemptEntries.Count -ne 0) {
            throw 'Host attempt state root is not empty.'
        }
        Remove-Item -LiteralPath $serviceStateRoot -Force
    }
}

if (Test-Path -LiteralPath $manifest.ConfigPath -PathType Leaf) {
    if ((Get-Sha256 $manifest.ConfigPath) -ne $manifest.ConfigSha256) {
        throw 'Refusing to remove a configuration whose SHA-256 has drifted.'
    }
    Remove-Item -LiteralPath $manifest.ConfigPath -Force
}
$manifest | Add-Member -NotePropertyName RemovedAtUtc `
    -NotePropertyValue ([DateTimeOffset]::UtcNow.ToString('O'))
$manifest.State = 'REMOVED'
Write-JsonAtomically $manifestFile $manifest

Write-Output ('REMOVED service={0} state=REMOVED' -f $serviceName)
