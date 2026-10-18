[CmdletBinding()]
param(
    [ValidateSet('Static', 'Request', 'InstallRemove')]
    [string] $Mode = 'Static',

    [string] $NodeId,

    [string] $ServiceSid,

    [string] $CsrPath,

    [string] $ManifestPath,

    [string] $SignedCertificatePath,

    [string] $IssuingCaCertificatePath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$workerRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$provisionScript = Join-Path $workerRoot 'scripts\Provision-BimWorkerMachineCertificate.ps1'
$removeScript = Join-Path $workerRoot 'scripts\Remove-BimWorkerMachineCertificate.ps1'

function Assert-True {
    param(
        [Parameter(Mandatory)]
        [bool] $Condition,

        [Parameter(Mandatory)]
        [string] $Message
    )

    if (-not $Condition) {
        throw $Message
    }
}

function Assert-ScriptParses {
    param([Parameter(Mandatory)][string] $Path)

    $tokens = $null
    $errors = $null
    [void][System.Management.Automation.Language.Parser]::ParseFile(
        $Path,
        [ref] $tokens,
        [ref] $errors)
    if ($null -eq $errors -or $errors.Count -eq 0) { return }
    $messages = @($errors | ForEach-Object { $_.Message })
    throw ("PowerShell parser rejected {0}: {1}" -f
        $Path,
        ($messages -join '; '))
}

function Assert-EvidenceAcl {
    param([Parameter(Mandatory)][string] $Path)

    $acl = Get-Acl -LiteralPath $Path
    $rules = @($acl.GetAccessRules(
        $true,
        $false,
        [System.Security.Principal.SecurityIdentifier]))
    $approved = @('S-1-5-18', 'S-1-5-32-544')
    Assert-True $acl.AreAccessRulesProtected (
        "Evidence ACL inherits permissions: {0}" -f $Path)
    Assert-True ($rules.Count -eq 2) (
        "Evidence ACL has an unexpected rule count: {0}" -f $Path)
    Assert-True (@($rules | Where-Object {
        $_.IdentityReference.Value -notin $approved -or
            $_.AccessControlType -ne [System.Security.AccessControl.AccessControlType]::Allow -or
            $_.FileSystemRights -ne [System.Security.AccessControl.FileSystemRights]::FullControl
    }).Count -eq 0) ("Evidence ACL grants an unexpected identity: {0}" -f $Path)
}

function Get-CertificateCount {
    param(
        [Parameter(Mandatory)]
        [System.Security.Cryptography.X509Certificates.StoreName] $Name,

        [Parameter(Mandatory)]
        [System.Security.Cryptography.X509Certificates.StoreLocation] $Location,

        [Parameter(Mandatory)][string] $Thumbprint
    )

    $store = [System.Security.Cryptography.X509Certificates.X509Store]::new(
        $Name,
        $Location)
    try {
        $store.Open([System.Security.Cryptography.X509Certificates.OpenFlags]::ReadOnly)
        return @($store.Certificates.Find(
            [System.Security.Cryptography.X509Certificates.X509FindType]::FindByThumbprint,
            $Thumbprint,
            $false)).Count
    }
    finally {
        $store.Dispose()
    }
}

Assert-True (Test-Path -LiteralPath $provisionScript -PathType Leaf) (
    "Missing certificate provisioning script: {0}" -f $provisionScript)
Assert-ScriptParses $provisionScript

$provisionSource = Get-Content -LiteralPath $provisionScript -Raw
Assert-True ($provisionSource -notmatch '(?m)^\s+-(and|or)\b') `
    'Provisioning script uses PS7-only leading boolean continuation.'
foreach ($contract in @(
    'Microsoft Software Key Storage Provider',
    'KeyAlgorithm = RSA',
    'KeyLength = 3072',
    'Exportable = FALSE',
    'MachineKeySet = TRUE',
    'RequestType = PKCS10',
    '2.5.29.19',
    'CA=FALSE',
    '1.3.6.1.5.5.7.3.2',
    'LocalMachine',
    'StoreName]::My')) {
    Assert-True ($provisionSource.Contains($contract)) (
        "Provisioning script is missing required request contract: {0}" -f
        $contract)
}

foreach ($contract in @(
    'CertificateRequestInstall',
    'AllowUnknownCertificateAuthority',
    'ChainElements',
    'HasPrivateKey',
    'RSACng',
    'UniqueName',
    'SetAccessRuleProtection($true, $false)',
    'S-1-5-18',
    'S-1-5-32-544',
    'StoreName]::Root',
    '$rootStore.Add($issuer)',
    'IssuerCertificateThumbprint',
    'Set-ProvisioningFileAcl',
    'FileSystemRights]::Read',
    'FileSystemRights]::FullControl',
    '-accept',
    '-machine',
    "State = 'INSTALLED'",
    'Assert-ManifestContainsNoSecrets')) {
    Assert-True ($provisionSource.Contains($contract)) (
        "Provisioning script is missing required install contract: {0}" -f
        $contract)
}

$rootInstallIndex = $provisionSource.IndexOf('$rootStore.Add($issuer)')
$leafAcceptIndex = $provisionSource.IndexOf('& $certReq -q -machine -accept')
Assert-True ($rootInstallIndex -ge 0 -and
    $leafAcceptIndex -ge 0 -and
    $rootInstallIndex -lt $leafAcceptIndex) `
    'The exact candidate CA must be trusted before certreq accepts the signed leaf.'

foreach ($forbidden in @(
    'PfxPassword',
    'PrivateKeyMaterial',
    'BearerToken',
    'ClientSecret')) {
    Assert-True (-not $provisionSource.Contains($forbidden)) (
        "Provisioning source contains a forbidden secret field: {0}" -f
        $forbidden)
}

Assert-True (Test-Path -LiteralPath $removeScript -PathType Leaf) (
    "Missing exact certificate removal script: {0}" -f $removeScript)
Assert-ScriptParses $removeScript
$removeSource = Get-Content -LiteralPath $removeScript -Raw
Assert-True ($removeSource -notmatch '(?m)^\s+-(and|or)\b') `
    'Removal script uses PS7-only leading boolean continuation.'
foreach ($contract in @(
    'CertificateSha256',
    'IssuerCertificateSha256',
    'SerialNumber',
    'CngKeyUniqueName',
    'IssuerCertificateThumbprint',
    'FindByThumbprint',
    'HasPrivateKey',
    'RSACng',
    '$store.Remove($certificate)',
    '$rootStore.Remove($issuerCertificate)',
    '$cngKey.Delete()',
    'CurrentUser',
    'Assert-NoCandidateCertificateResidue',
    "-State 'REMOVED'",
    'Assert-ManifestContainsNoSecrets')) {
    Assert-True ($removeSource.Contains($contract)) (
        "Removal script is missing required exact-removal contract: {0}" -f
        $contract)
}
Assert-True (-not $removeSource.Contains('Cert:\LocalMachine\My\*')) 'Removal script must never use a wildcard certificate-store delete.'

Write-Output 'STATIC_PASS=3 STATIC_FAIL=0'
if ($Mode -eq 'Static') { return }

if ($Mode -eq 'Request') {
    foreach ($required in @($NodeId, $ServiceSid, $CsrPath, $ManifestPath)) {
        Assert-True (-not [string]::IsNullOrWhiteSpace($required)) `
            'Request mode requires node, service SID, CSR, and manifest paths.'
    }
    & $provisionScript `
        -Action Request `
        -NodeId $NodeId `
        -ServiceSid $ServiceSid `
        -CsrPath $CsrPath `
        -ManifestPath $ManifestPath
    $requested = Get-Content -LiteralPath $ManifestPath -Raw | ConvertFrom-Json
    Assert-True ($requested.State -eq 'REQUESTED') `
        'Request mode did not persist the REQUESTED state.'
    Assert-EvidenceAcl $CsrPath
    Assert-EvidenceAcl $ManifestPath
    Write-Output 'LIVE_REQUEST_PASS=1 LIVE_REQUEST_FAIL=0'
    return
}

foreach ($required in @(
    $ManifestPath,
    $SignedCertificatePath,
    $IssuingCaCertificatePath)) {
    Assert-True (-not [string]::IsNullOrWhiteSpace($required)) `
        'InstallRemove mode requires manifest, signed leaf, and issuing CA paths.'
}
& $provisionScript `
    -Action Install `
    -ManifestPath $ManifestPath `
    -SignedCertificatePath $SignedCertificatePath `
    -IssuingCaCertificatePath $IssuingCaCertificatePath
$installed = Get-Content -LiteralPath $ManifestPath -Raw | ConvertFrom-Json
Assert-True ($installed.State -eq 'INSTALLED') `
    'Install mode did not persist the INSTALLED state.'
Assert-True ((Get-CertificateCount `
    -Name ([System.Security.Cryptography.X509Certificates.StoreName]::My) `
    -Location ([System.Security.Cryptography.X509Certificates.StoreLocation]::LocalMachine) `
    -Thumbprint $installed.CertificateThumbprint) -eq 1) `
    'Installed leaf is not unique in LocalMachine My.'
Assert-True ((Get-CertificateCount `
    -Name ([System.Security.Cryptography.X509Certificates.StoreName]::Root) `
    -Location ([System.Security.Cryptography.X509Certificates.StoreLocation]::LocalMachine) `
    -Thumbprint $installed.IssuerCertificateThumbprint) -eq 1) `
    'Installed CA is not unique in LocalMachine Root.'
Assert-EvidenceAcl $ManifestPath

& $removeScript -ManifestPath $ManifestPath
$removed = Get-Content -LiteralPath $ManifestPath -Raw | ConvertFrom-Json
Assert-True ($removed.State -eq 'REMOVED') `
    'Removal did not persist the REMOVED state.'
foreach ($location in @(
    [System.Security.Cryptography.X509Certificates.StoreLocation]::LocalMachine,
    [System.Security.Cryptography.X509Certificates.StoreLocation]::CurrentUser)) {
    foreach ($name in @(
        [System.Security.Cryptography.X509Certificates.StoreName]::My,
        [System.Security.Cryptography.X509Certificates.StoreName]::Root)) {
        foreach ($thumbprint in @(
            $removed.CertificateThumbprint,
            $removed.IssuerCertificateThumbprint)) {
            Assert-True ((Get-CertificateCount `
                -Name $name `
                -Location $location `
                -Thumbprint $thumbprint) -eq 0) `
                'Candidate certificate residue remains after removal.'
        }
    }
}
$keyPath = Join-Path $env:ProgramData (
    'Microsoft\Crypto\Keys\{0}' -f $removed.CngKeyUniqueName)
Assert-True (-not (Test-Path -LiteralPath $keyPath)) `
    'Candidate CNG key residue remains after removal.'
Assert-EvidenceAcl $ManifestPath
Write-Output 'LIVE_INSTALL_REMOVE_PASS=1 LIVE_INSTALL_REMOVE_FAIL=0'
