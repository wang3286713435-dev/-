[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidatePattern('^bimnode_[0-9a-f]{64}$')]
    [string] $NodeId,

    [Parameter(Mandatory)]
    [string] $ReleaseDirectory,

    [Parameter(Mandatory)]
    [ValidatePattern('^[0-9a-f]{64}$')]
    [string] $ReleaseSha256,

    [Parameter(Mandatory)]
    [ValidatePattern('^[0-9A-Za-z][0-9A-Za-z._-]{0,95}$')]
    [string] $AgentVersion,

    [Parameter(Mandatory)]
    [uri] $GatewayBaseAddress,

    [ValidatePattern('^riskaccept_[0-9A-Za-z._-]{8,96}$')]
    [string] $UnencryptedWorkspaceRiskAcceptanceId,

    [Parameter(Mandatory)]
    [string] $CertificateManifestPath,

    [Parameter(Mandatory)]
    [string] $WorkspaceRoot,

    [Parameter(Mandatory)]
    [string] $QuarantineRoot,

    [Parameter(Mandatory)]
    [string] $StateRoot,

    [Parameter(Mandatory)]
    [string] $InstallManifestPath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$serviceName = 'ZhuoyuBimWorkerNode'
$displayName = 'Zhuoyu BIM Worker Node'
$serviceAccount = 'NT SERVICE\ZhuoyuBimWorkerNode'
$releaseManifestName = 'release-manifest.json'
$systemSid = 'S-1-5-18'
$administratorsSid = 'S-1-5-32-544'

function Assert-WindowsAdministrator {
    if ($PSVersionTable.PSEdition -eq 'Core' -and
        -not [System.Runtime.InteropServices.RuntimeInformation]::IsOSPlatform(
            [System.Runtime.InteropServices.OSPlatform]::Windows)) {
        throw 'Windows Service installation requires Windows.'
    }
    $identity = [System.Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = [System.Security.Principal.WindowsPrincipal]::new($identity)
    if (-not $principal.IsInRole(
        [System.Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw 'Windows Service installation requires an elevated administrator session.'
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

function Get-AbsoluteLocalPath {
    param(
        [Parameter(Mandatory)][string] $Path,
        [Parameter(Mandatory)][string] $Name
    )

    if (-not [System.IO.Path]::IsPathRooted($Path) -or
        $Path.StartsWith('\\', [StringComparison]::Ordinal) -or
        $Path.IndexOf([char]0) -ge 0) {
        throw ('{0} must be an absolute local path.' -f $Name)
    }
    $fullPath = [System.IO.Path]::GetFullPath($Path)
    $pathRoot = [System.IO.Path]::GetPathRoot($fullPath)
    $trimCharacters = [char[]]@(
        [System.IO.Path]::DirectorySeparatorChar,
        [System.IO.Path]::AltDirectorySeparatorChar)
    if ($fullPath.TrimEnd($trimCharacters) -eq
        $pathRoot.TrimEnd($trimCharacters)) {
        throw ('{0} must not be a volume root.' -f $Name)
    }
    return $fullPath.TrimEnd($trimCharacters)
}

function Assert-NoReparsePoint {
    param(
        [Parameter(Mandatory)][string] $Path,
        [Parameter(Mandatory)][string] $Name
    )

    $item = Get-Item -LiteralPath $Path -Force
    if (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
        throw ('{0} must not be a reparse point.' -f $Name)
    }
}

function Assert-ExactProperties {
    param(
        [Parameter(Mandatory)][object] $Value,
        [Parameter(Mandatory)][string[]] $Names,
        [Parameter(Mandatory)][string] $Description
    )

    $difference = @(Compare-Object -ReferenceObject ($Names | Sort-Object) `
        -DifferenceObject @($Value.PSObject.Properties.Name | Sort-Object))
    if ($difference.Count -ne 0) {
        throw ('{0} has an unexpected shape.' -f $Description)
    }
}

function Assert-ManifestContainsNoSecrets {
    param([Parameter(Mandatory)][object] $Manifest)

    foreach ($property in $Manifest.PSObject.Properties) {
        if ($property.Name -match '(?i)(password|secret|token|credential|pfx|private.?key.?material)') {
            throw ('Manifest contains a forbidden secret field: {0}' -f $property.Name)
        }
    }
}

function Get-DirectoryReleaseManifest {
    param(
        [Parameter(Mandatory)][string] $Directory,
        [Parameter(Mandatory)][string] $ExpectedSha256
    )

    $root = Get-AbsoluteLocalPath $Directory 'ReleaseDirectory'
    if (-not (Test-Path -LiteralPath $root -PathType Container)) {
        throw 'ReleaseDirectory does not exist.'
    }
    Assert-NoReparsePoint $root 'ReleaseDirectory'
    $manifestPath = Join-Path $root $releaseManifestName
    if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
        throw 'The exact release manifest is missing.'
    }
    if ((Get-Sha256 $manifestPath) -ne $ExpectedSha256.ToLowerInvariant()) {
        throw 'ReleaseSha256 does not match the exact release manifest.'
    }
    $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
    Assert-ManifestContainsNoSecrets $manifest
    Assert-ExactProperties $manifest @(
        'SchemaVersion', 'ServiceExecutable', 'Files') 'Release manifest'
    if ([int]$manifest.SchemaVersion -ne 1 -or
        $manifest.ServiceExecutable -notmatch '^[^\\/:*?"<>|]+\.exe$') {
        throw 'Release manifest does not match the Windows Service release policy.'
    }
    $members = @($manifest.Files)
    if ($members.Count -eq 0) { throw 'Release manifest contains no files.' }

    $expectedPaths = [System.Collections.Generic.HashSet[string]]::new(
        [StringComparer]::OrdinalIgnoreCase)
    foreach ($member in $members) {
        Assert-ExactProperties $member @('RelativePath', 'Sha256', 'SizeBytes') `
            'Release member'
        $relative = [string]$member.RelativePath
        if ([System.IO.Path]::IsPathRooted($relative) -or
            $relative -match '(^|[\\/])\.\.([\\/]|$)' -or
            $relative -eq $releaseManifestName -or
            $member.Sha256 -notmatch '^[0-9a-f]{64}$' -or
            [long]$member.SizeBytes -lt 0) {
            throw 'Release manifest contains an unsafe member.'
        }
        $normalizedRelative = $relative.Replace(
            [System.IO.Path]::AltDirectorySeparatorChar,
            [System.IO.Path]::DirectorySeparatorChar)
        $fullPath = [System.IO.Path]::GetFullPath(
            (Join-Path $root $normalizedRelative))
        $rootPrefix = $root + [System.IO.Path]::DirectorySeparatorChar
        if (-not $fullPath.StartsWith($rootPrefix, [StringComparison]::OrdinalIgnoreCase) -or
            -not (Test-Path -LiteralPath $fullPath -PathType Leaf) -or
            -not $expectedPaths.Add($normalizedRelative)) {
            throw 'Release manifest member is missing, duplicated, or outside the release.'
        }
        Assert-NoReparsePoint $fullPath 'Release member'
        $file = Get-Item -LiteralPath $fullPath -Force
        if ($file.Length -ne [long]$member.SizeBytes -or
            (Get-Sha256 $fullPath) -ne ([string]$member.Sha256).ToLowerInvariant()) {
            throw 'Release member size or SHA-256 does not match.'
        }
    }

    $rootPrefix = $root + [System.IO.Path]::DirectorySeparatorChar
    Get-ChildItem -LiteralPath $root -Directory -Recurse -Force |
        ForEach-Object {
            Assert-NoReparsePoint $_.FullName 'Release directory member'
        }
    $actualPaths = @(
        Get-ChildItem -LiteralPath $root -File -Recurse -Force |
            Where-Object { $_.FullName -ne $manifestPath } |
            ForEach-Object {
                Assert-NoReparsePoint $_.FullName 'Release member'
                $_.FullName.Substring($rootPrefix.Length)
            })
    if ($actualPaths.Count -ne $expectedPaths.Count -or
        @($actualPaths | Where-Object { -not $expectedPaths.Contains($_) }).Count -ne 0) {
        throw 'Release directory contains an unlisted or missing file.'
    }

    $executablePath = [System.IO.Path]::GetFullPath(
        (Join-Path $root ([string]$manifest.ServiceExecutable)))
    if (-not $expectedPaths.Contains([string]$manifest.ServiceExecutable)) {
        throw 'Service executable is not pinned by the release manifest.'
    }
    return [pscustomobject]@{
        Directory = $root
        ManifestPath = $manifestPath
        ExecutablePath = $executablePath
        ExecutableSha256 = Get-Sha256 $executablePath
    }
}

function Assert-ExactReleaseDirectory {
    param(
        [Parameter(Mandatory)][string] $Directory,
        [Parameter(Mandatory)][string] $ExpectedSha256
    )

    return (Get-DirectoryReleaseManifest `
        -Directory $Directory `
        -ExpectedSha256 $ExpectedSha256)
}

function Read-CertificateManifest {
    param([Parameter(Mandatory)][string] $Path)

    $absolute = Get-AbsoluteLocalPath $Path 'CertificateManifestPath'
    if (-not (Test-Path -LiteralPath $absolute -PathType Leaf)) {
        throw 'Certificate manifest does not exist.'
    }
    Assert-NoReparsePoint $absolute 'CertificateManifestPath'
    $manifest = Get-Content -LiteralPath $absolute -Raw | ConvertFrom-Json
    Assert-ManifestContainsNoSecrets $manifest
    foreach ($required in @(
        'State', 'NodeId', 'ServiceSid', 'StoreLocation', 'StoreName',
        'CertificateThumbprint')) {
        if ($manifest.PSObject.Properties.Name -notcontains $required) {
            throw ('Certificate manifest is missing {0}.' -f $required)
        }
    }
    if ($manifest.State -ne 'INSTALLED' -or
        $manifest.NodeId -ne $NodeId -or
        $manifest.ServiceSid -notmatch '^S-1-5-80-(\d+-){4}\d+$' -or
        $manifest.StoreLocation -ne 'LocalMachine' -or
        $manifest.StoreName -ne 'My' -or
        $manifest.CertificateThumbprint -notmatch '^[0-9A-F]{40,64}$') {
        throw 'Certificate manifest does not match the dedicated service policy.'
    }
    $store = [System.Security.Cryptography.X509Certificates.X509Store]::new(
        [System.Security.Cryptography.X509Certificates.StoreName]::My,
        [System.Security.Cryptography.X509Certificates.StoreLocation]::LocalMachine)
    try {
        $store.Open([System.Security.Cryptography.X509Certificates.OpenFlags]::ReadOnly)
        $matches = @($store.Certificates.Find(
            [System.Security.Cryptography.X509Certificates.X509FindType]::FindByThumbprint,
            $manifest.CertificateThumbprint,
            $false))
        if ($matches.Count -ne 1 -or -not $matches[0].HasPrivateKey) {
            throw 'Exactly one usable LocalMachine client certificate is required.'
        }
    }
    finally { $store.Dispose() }
    return [pscustomobject]@{
        Manifest = $manifest
        Path = $absolute
        Sha256 = Get-Sha256 $absolute
    }
}

function Get-ReleaseAclSnapshot {
    param([Parameter(Mandatory)][string] $ReleaseRoot)

    $items = @(
        Get-Item -LiteralPath $ReleaseRoot -Force
        Get-ChildItem -LiteralPath $ReleaseRoot -Recurse -Force
    ) | Sort-Object { $_.FullName.Length }
    return @($items | ForEach-Object {
        [pscustomobject]@{
            Path = $_.FullName
            IsDirectory = $_.PSIsContainer
            Sddl = (Get-Acl -LiteralPath $_.FullName).Sddl
        }
    })
}

function Restore-ReleaseAclSnapshot {
    param([Parameter(Mandatory)][object[]] $Snapshot)

    foreach ($entry in @($Snapshot | Sort-Object { $_.Path.Length })) {
        if (-not (Test-Path -LiteralPath $entry.Path)) {
            throw 'Cannot restore a release ACL because an exact member is missing.'
        }
        $security = if ([bool]$entry.IsDirectory) {
            [System.Security.AccessControl.DirectorySecurity]::new()
        }
        else {
            [System.Security.AccessControl.FileSecurity]::new()
        }
        $security.SetSecurityDescriptorSddlForm([string]$entry.Sddl)
        Set-Acl -LiteralPath $entry.Path -AclObject $security
        if ((Get-Acl -LiteralPath $entry.Path).Sddl -ne [string]$entry.Sddl) {
            throw 'Release ACL rollback verification failed.'
        }
    }
}

function Set-ExactReleaseAcl {
    param(
        [Parameter(Mandatory)][string] $ReleaseRoot,
        [Parameter(Mandatory)][string] $ServiceSid
    )

    $systemIdentity = [System.Security.Principal.SecurityIdentifier]::new(
        $systemSid)
    $administratorsIdentity =
        [System.Security.Principal.SecurityIdentifier]::new($administratorsSid)
    $serviceIdentity = [System.Security.Principal.SecurityIdentifier]::new(
        $ServiceSid)
    $allow = [System.Security.AccessControl.AccessControlType]::Allow
    $fullControl = [System.Security.AccessControl.FileSystemRights]::FullControl
    $readAndExecute =
        [System.Security.AccessControl.FileSystemRights]::ReadAndExecute
    $inheritance = [System.Security.AccessControl.InheritanceFlags]::ContainerInherit -bor
        [System.Security.AccessControl.InheritanceFlags]::ObjectInherit
    $noInheritance = [System.Security.AccessControl.InheritanceFlags]::None
    $propagation = [System.Security.AccessControl.PropagationFlags]::None
    $items = @(
        Get-Item -LiteralPath $ReleaseRoot -Force
        Get-ChildItem -LiteralPath $ReleaseRoot -Recurse -Force
    )

    foreach ($item in $items) {
        Assert-NoReparsePoint $item.FullName 'Release ACL member'
        if ($item.PSIsContainer) {
            $acl = [System.Security.AccessControl.DirectorySecurity]::new()
            $entryInheritance = $inheritance
        }
        else {
            $acl = [System.Security.AccessControl.FileSecurity]::new()
            $entryInheritance = $noInheritance
        }
        $acl.SetOwner($administratorsIdentity)
        $acl.SetAccessRuleProtection($true, $false)
        $acl.AddAccessRule([System.Security.AccessControl.FileSystemAccessRule]::new(
            $systemIdentity, $fullControl, $entryInheritance, $propagation, $allow))
        $acl.AddAccessRule([System.Security.AccessControl.FileSystemAccessRule]::new(
            $administratorsIdentity, $fullControl, $entryInheritance, $propagation, $allow))
        $acl.AddAccessRule([System.Security.AccessControl.FileSystemAccessRule]::new(
            $serviceIdentity, $readAndExecute, $entryInheritance, $propagation, $allow))
        Set-Acl -LiteralPath $item.FullName -AclObject $acl

        $verified = Get-Acl -LiteralPath $item.FullName
        $rules = @($verified.GetAccessRules(
            $true, $false, [System.Security.Principal.SecurityIdentifier]))
        $approved = @(
            $systemIdentity.Value,
            $administratorsIdentity.Value,
            $serviceIdentity.Value)
        $serviceRules = @($rules | Where-Object {
            $_.IdentityReference.Value -eq $serviceIdentity.Value
        })
        $systemRules = @($rules | Where-Object {
            $_.IdentityReference.Value -eq $systemIdentity.Value
        })
        $administratorRules = @($rules | Where-Object {
            $_.IdentityReference.Value -eq $administratorsIdentity.Value
        })
        if (-not $verified.AreAccessRulesProtected -or
            $verified.GetOwner(
                [System.Security.Principal.SecurityIdentifier]).Value -ne
                $administratorsIdentity.Value -or
            $rules.Count -ne 3 -or
            @($rules | Where-Object {
                $_.AccessControlType -ne $allow -or
                $_.IdentityReference.Value -notin $approved
            }).Count -ne 0 -or
            $serviceRules.Count -ne 1 -or
            (($serviceRules[0].FileSystemRights -band $readAndExecute) -ne
                $readAndExecute) -or
            $systemRules.Count -ne 1 -or
            (($systemRules[0].FileSystemRights -band $fullControl) -ne
                $fullControl) -or
            $administratorRules.Count -ne 1 -or
            (($administratorRules[0].FileSystemRights -band $fullControl) -ne
                $fullControl)) {
            throw 'Release ACL is not exclusive or executable by the service SID.'
        }
    }
}

function Set-ExclusiveDirectoryAcl {
    param(
        [Parameter(Mandatory)][string] $Path,
        [Parameter(Mandatory)][string] $ServiceSid
    )

    if (Test-Path -LiteralPath $Path) {
        throw 'Worker data directory must not exist before installation.'
    }
    [void][System.IO.Directory]::CreateDirectory($Path)
    Assert-NoReparsePoint $Path 'Worker data directory'
    $inheritance = [System.Security.AccessControl.InheritanceFlags]::ContainerInherit -bor
        [System.Security.AccessControl.InheritanceFlags]::ObjectInherit
    $propagation = [System.Security.AccessControl.PropagationFlags]::None
    $allow = [System.Security.AccessControl.AccessControlType]::Allow
    $acl = [System.Security.AccessControl.DirectorySecurity]::new()
    $acl.SetOwner([System.Security.Principal.SecurityIdentifier]::new($administratorsSid))
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($sid in @($systemSid, $administratorsSid, $ServiceSid)) {
        $acl.AddAccessRule([System.Security.AccessControl.FileSystemAccessRule]::new(
            [System.Security.Principal.SecurityIdentifier]::new($sid),
            [System.Security.AccessControl.FileSystemRights]::FullControl,
            $inheritance,
            $propagation,
            $allow))
    }
    Set-Acl -LiteralPath $Path -AclObject $acl

    $verified = Get-Acl -LiteralPath $Path
    $rules = @($verified.GetAccessRules(
        $true, $false, [System.Security.Principal.SecurityIdentifier]))
    $approved = @($systemSid, $administratorsSid, $ServiceSid)
    $fullControl = [System.Security.AccessControl.FileSystemRights]::FullControl
    if (-not $verified.AreAccessRulesProtected -or $rules.Count -ne 3 -or
        @($rules | Where-Object {
            $_.AccessControlType -ne $allow -or
            $_.IdentityReference.Value -notin $approved -or
            (($_.FileSystemRights -band $fullControl) -ne $fullControl)
        }).Count -ne 0) {
        throw 'Worker data directory ACL is not exclusive.'
    }
}

function Set-ExclusiveServiceStateDirectoryAcl {
    param(
        [Parameter(Mandatory)][string] $Path,
        [Parameter(Mandatory)][string] $ServiceSid
    )

    if (Test-Path -LiteralPath $Path) {
        throw 'Worker service state directory must not exist before installation.'
    }
    [void][System.IO.Directory]::CreateDirectory($Path)
    Assert-NoReparsePoint $Path 'Worker service state directory'
    $serviceIdentity = [System.Security.Principal.SecurityIdentifier]::new(
        $ServiceSid)
    $inheritance = [System.Security.AccessControl.InheritanceFlags]::ContainerInherit -bor
        [System.Security.AccessControl.InheritanceFlags]::ObjectInherit
    $allow = [System.Security.AccessControl.AccessControlType]::Allow
    $fullControl = [System.Security.AccessControl.FileSystemRights]::FullControl
    $acl = [System.Security.AccessControl.DirectorySecurity]::new()
    $acl.SetOwner($serviceIdentity)
    $acl.SetAccessRuleProtection($true, $false)
    $acl.AddAccessRule([System.Security.AccessControl.FileSystemAccessRule]::new(
        $serviceIdentity,
        $fullControl,
        $inheritance,
        [System.Security.AccessControl.PropagationFlags]::None,
        $allow))
    Set-Acl -LiteralPath $Path -AclObject $acl

    $verified = Get-Acl -LiteralPath $Path
    $rules = @($verified.GetAccessRules(
        $true, $true, [System.Security.Principal.SecurityIdentifier]))
    if (-not $verified.AreAccessRulesProtected -or
        $verified.GetOwner(
            [System.Security.Principal.SecurityIdentifier]).Value -ne
            $serviceIdentity.Value -or
        $rules.Count -ne 1 -or
        $rules[0].IsInherited -or
        $rules[0].IdentityReference.Value -ne $serviceIdentity.Value -or
        $rules[0].AccessControlType -ne $allow -or
        (($rules[0].FileSystemRights -band $fullControl) -ne $fullControl)) {
        throw 'Worker service state directory ACL is not exclusive.'
    }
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
        Move-Item -LiteralPath $temporary -Destination $Path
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
        $detail = (($output | Out-String).Trim() -replace '\s+', ' ')
        throw ('Windows Service control failed ({0}): {1}' -f
            $Arguments[0], $detail)
    }
    return $output
}

function Assert-ServiceMatchesInstall {
    param(
        [Parameter(Mandatory)][string] $BinaryPathName,
        [Parameter(Mandatory)][string] $ServiceSid
    )

    $keyPath = 'HKLM:\SYSTEM\CurrentControlSet\Services\{0}' -f $serviceName
    $service = Get-ItemProperty -LiteralPath $keyPath
    if ($service.ImagePath -ne $BinaryPathName -or
        $service.DisplayName -ne $displayName -or
        $service.ObjectName -ne $serviceAccount -or
        [int]$service.Start -ne 3 -or
        [int]$service.ServiceSidType -ne 1 -or
        [int]$service.FailureActionsOnNonCrashFailures -ne 1 -or
        $service.FailureActions -isnot [byte[]] -or
        $service.FailureActions.Length -eq 0) {
        $format = 'Installed service does not match the fail-closed manifest: ' +
            'image={0}; display={1}; account={2}; start={3}; sidType={4}; ' +
            'failureFlag={5}; failureType={6}; failureLength={7}.'
        throw ($format -f
            $service.ImagePath,
            $service.DisplayName,
            $service.ObjectName,
            $service.Start,
            $service.ServiceSidType,
            $service.FailureActionsOnNonCrashFailures,
            $(if ($null -eq $service.FailureActions) {
                'null'
            } else {
                $service.FailureActions.GetType().FullName
            }),
            $(if ($null -eq $service.FailureActions) {
                0
            } else {
                $service.FailureActions.Length
            }))
    }
    $sidOutput = (Invoke-ServiceControl @('showsid', $serviceName)) -join "`n"
    if ($sidOutput -notmatch [regex]::Escape($ServiceSid)) {
        throw 'Installed service SID does not match the certificate manifest.'
    }
    $status = Get-Service -Name $serviceName
    if ($status.Status -ne [System.ServiceProcess.ServiceControllerStatus]::Stopped) {
        throw 'New worker service must remain stopped.'
    }
    return (Get-ByteArraySha256 -Value ([byte[]]$service.FailureActions))
}

Assert-WindowsAdministrator
if ($GatewayBaseAddress.Scheme -ne 'https' -or
    $GatewayBaseAddress.Port -ne 18443 -or
    -not [string]::IsNullOrEmpty($GatewayBaseAddress.UserInfo) -or
    -not [string]::IsNullOrEmpty($GatewayBaseAddress.Query) -or
    -not [string]::IsNullOrEmpty($GatewayBaseAddress.Fragment)) {
    throw 'GatewayBaseAddress must be the dedicated HTTPS gateway on port 18443.'
}
if ($null -ne (Get-Service -Name $serviceName -ErrorAction SilentlyContinue)) {
    throw 'Refusing to overwrite an existing BIM Worker service.'
}

$release = Assert-ExactReleaseDirectory $ReleaseDirectory $ReleaseSha256
$certificate = Read-CertificateManifest $CertificateManifestPath
$workspace = Get-AbsoluteLocalPath $WorkspaceRoot 'WorkspaceRoot'
$quarantine = Get-AbsoluteLocalPath $QuarantineRoot 'QuarantineRoot'
$state = Get-AbsoluteLocalPath $StateRoot 'StateRoot'
$manifestPath = Get-AbsoluteLocalPath $InstallManifestPath 'InstallManifestPath'
$roots = @($workspace, $quarantine, $state)
if (($roots | Select-Object -Unique).Count -ne 3) {
    throw 'Workspace, quarantine and state roots must be distinct.'
}
for ($left = 0; $left -lt $roots.Count; $left++) {
    for ($right = $left + 1; $right -lt $roots.Count; $right++) {
        $leftPrefix = $roots[$left] + [System.IO.Path]::DirectorySeparatorChar
        $rightPrefix = $roots[$right] + [System.IO.Path]::DirectorySeparatorChar
        if ($roots[$left].StartsWith(
                $rightPrefix, [StringComparison]::OrdinalIgnoreCase) -or
            $roots[$right].StartsWith(
                $leftPrefix, [StringComparison]::OrdinalIgnoreCase)) {
            throw 'Workspace, quarantine and state roots must not be nested.'
        }
    }
}
if (-not $manifestPath.StartsWith(
    $state + [System.IO.Path]::DirectorySeparatorChar,
    [StringComparison]::OrdinalIgnoreCase)) {
    throw 'InstallManifestPath must be beneath StateRoot.'
}
if ((Split-Path -Parent $manifestPath) -ne $state) {
    throw 'InstallManifestPath must be directly beneath StateRoot.'
}
if (Test-Path -LiteralPath $manifestPath) {
    throw 'Refusing to overwrite an existing service install manifest.'
}

$serviceSid = [string]$certificate.Manifest.ServiceSid
$configDirectory = Join-Path $state 'config'
$configPath = Join-Path $configDirectory 'appsettings.json'
$hostAttemptStateRoot = Join-Path $state 'host-attempts'
$attemptSnapshotRoot = Join-Path $state 'attempts'
$claimJournalRoot = Join-Path $state 'claims'
foreach ($root in $roots) {
    if (Test-Path -LiteralPath $root) {
        throw 'Worker data directory must not exist before installation.'
    }
}
$releaseAclSnapshot = Get-ReleaseAclSnapshot $release.Directory
$releaseAclMutationStarted = $false
$createdRoots = [System.Collections.Generic.List[string]]::new()
$created = $false

$configuration = [ordered]@{
    BimWorker = [ordered]@{
        NodeId = $NodeId
        WorkspaceRoot = $workspace
        QuarantineRoot = $quarantine
        WindowsServiceSid = $serviceSid
        MaxConcurrentAttempts = 1
        StateRoot = $state
        AgentVersion = $AgentVersion
        AgentBuildDigest = $ReleaseSha256.ToLowerInvariant()
        GatewayBaseAddress = $GatewayBaseAddress.AbsoluteUri
        CertificateThumbprint = ([string]$certificate.Manifest.CertificateThumbprint).ToUpperInvariant()
        CertificateStoreLocation = 'LocalMachine'
        UnencryptedWorkspaceRiskAcceptanceId = $UnencryptedWorkspaceRiskAcceptanceId
        Enabled = $false
        MaxIfcSlots = 0
        MaxRvtSlots = 0
        MaxDownloadSlots = 1
        MaxUploadSlots = 1
    }
}
$binaryPathName = '"{0}" --contentRoot "{1}"' -f
    $release.ExecutablePath, $configDirectory
$expectedStoredBinaryPath = $binaryPathName
if ($release.ExecutablePath -notmatch '\s' -and
    $configDirectory -notmatch '\s') {
    $expectedStoredBinaryPath = '{0} --contentRoot {1}' -f
        $release.ExecutablePath, $configDirectory
}
try {
    $releaseAclMutationStarted = $true
    Set-ExactReleaseAcl $release.Directory $serviceSid
    foreach ($root in $roots) {
        [void]$createdRoots.Add($root)
        Set-ExclusiveDirectoryAcl $root $serviceSid
    }
    [void]$createdRoots.Add($hostAttemptStateRoot)
    Set-ExclusiveServiceStateDirectoryAcl $hostAttemptStateRoot $serviceSid
    [void]$createdRoots.Add($attemptSnapshotRoot)
    Set-ExclusiveServiceStateDirectoryAcl $attemptSnapshotRoot $serviceSid
    [void]$createdRoots.Add($claimJournalRoot)
    Set-ExclusiveServiceStateDirectoryAcl $claimJournalRoot $serviceSid
    [void][System.IO.Directory]::CreateDirectory($configDirectory)
    Write-JsonAtomically $configPath $configuration

    [void](Invoke-ServiceControl @(
        'create', $serviceName,
        'binPath=', $binaryPathName,
        'start=', 'demand',
        'obj=', $serviceAccount,
        'DisplayName=', $displayName))
    $created = $true
    [void](Invoke-ServiceControl @('sidtype', $serviceName, 'unrestricted'))
    [void](Invoke-ServiceControl @(
        'failure', $serviceName,
        'reset=', '86400',
        'actions=', 'restart/60000/restart/300000/none/0'))
    [void](Invoke-ServiceControl @('failureflag', $serviceName, '1'))
    [void](Invoke-ServiceControl @(
        'description', $serviceName,
        'Controlled DataHub BIM conversion worker; installed disabled.'))
    $failureActionsSha256 = Assert-ServiceMatchesInstall `
        $expectedStoredBinaryPath $serviceSid

    $installManifest = [ordered]@{
        SchemaVersion = 1
        State = 'INSTALLED'
        ServiceName = $serviceName
        DisplayName = $displayName
        ServiceAccount = $serviceAccount
        ServiceSidType = 'UNRESTRICTED'
        NodeId = $NodeId
        ServiceSid = $serviceSid
        StartMode = 'Manual'
        Enabled = $false
        MaxIfcSlots = 0
        MaxRvtSlots = 0
        FailureResetPeriodSeconds = 86400
        FailureFirstRestartDelayMilliseconds = 60000
        FailureSecondRestartDelayMilliseconds = 300000
        FailureActionsOnNonCrashFailures = $true
        FailureActionsSha256 = $failureActionsSha256
        GatewayBaseAddress = $GatewayBaseAddress.AbsoluteUri
        UnencryptedWorkspaceRiskAcceptanceId = $UnencryptedWorkspaceRiskAcceptanceId
        CertificateStoreLocation = 'LocalMachine'
        CertificateThumbprint = ([string]$certificate.Manifest.CertificateThumbprint).ToUpperInvariant()
        CertificateManifestPath = $certificate.Path
        CertificateManifestSha256 = $certificate.Sha256
        ReleaseDirectory = $release.Directory
        ReleaseManifestPath = $release.ManifestPath
        ReleaseSha256 = $ReleaseSha256.ToLowerInvariant()
        ExecutablePath = $release.ExecutablePath
        ExecutableSha256 = $release.ExecutableSha256
        BinaryPathName = $expectedStoredBinaryPath
        WorkspaceRoot = $workspace
        QuarantineRoot = $quarantine
        StateRoot = $state
        HostAttemptStateRoot = $hostAttemptStateRoot
        AttemptSnapshotRoot = $attemptSnapshotRoot
        ClaimJournalRoot = $claimJournalRoot
        ConfigPath = $configPath
        ConfigSha256 = Get-Sha256 $configPath
        InstalledAtUtc = [DateTimeOffset]::UtcNow.ToString('O')
    }
    Assert-ManifestContainsNoSecrets $installManifest
    Write-JsonAtomically $manifestPath $installManifest
}
catch {
    $installFailure = $_
    $rollbackFailures = [System.Collections.Generic.List[string]]::new()
    if ($created) {
        try {
            [void](Invoke-ServiceControl @('delete', $serviceName))
            $serviceKey = 'HKLM:\SYSTEM\CurrentControlSet\Services\{0}' -f
                $serviceName
            for ($index = 0; $index -lt 60 -and
                (Test-Path -LiteralPath $serviceKey); $index++) {
                Start-Sleep -Milliseconds 250
            }
            if (Test-Path -LiteralPath $serviceKey) {
                throw 'Created service did not delete during rollback.'
            }
        }
        catch { [void]$rollbackFailures.Add($_.Exception.Message) }
    }
    foreach ($exactFile in @($manifestPath, $configPath)) {
        try {
            if (Test-Path -LiteralPath $exactFile -PathType Leaf) {
                Remove-Item -LiteralPath $exactFile -Force
            }
        }
        catch { [void]$rollbackFailures.Add($_.Exception.Message) }
    }
    try {
        if (Test-Path -LiteralPath $configDirectory -PathType Container) {
            [System.IO.Directory]::Delete($configDirectory, $false)
        }
    }
    catch { [void]$rollbackFailures.Add($_.Exception.Message) }
    foreach ($root in @($createdRoots | Sort-Object Length -Descending)) {
        try {
            if (Test-Path -LiteralPath $root -PathType Container) {
                [System.IO.Directory]::Delete($root, $false)
            }
        }
        catch { [void]$rollbackFailures.Add($_.Exception.Message) }
    }
    if ($releaseAclMutationStarted) {
        try { Restore-ReleaseAclSnapshot $releaseAclSnapshot }
        catch { [void]$rollbackFailures.Add($_.Exception.Message) }
    }
    if ($rollbackFailures.Count -ne 0) {
        throw ('Installation failed and exact rollback was incomplete: {0}' -f
            ($rollbackFailures -join '; '))
    }
    throw $installFailure
}

Write-Output ('INSTALLED service={0} state=STOPPED enabled=false slots=0/0' -f
    $serviceName)
