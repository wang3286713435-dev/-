[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [string] $ManifestPath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$providerName = 'Microsoft Software Key Storage Provider'
$storeLocation = [System.Security.Cryptography.X509Certificates.StoreLocation]::LocalMachine
$storeName = [System.Security.Cryptography.X509Certificates.StoreName]::My
$rootStoreName = [System.Security.Cryptography.X509Certificates.StoreName]::Root

function Assert-WindowsAdministrator {
    if ($PSVersionTable.PSEdition -eq 'Core' -and
        -not [System.Runtime.InteropServices.RuntimeInformation]::IsOSPlatform(
            [System.Runtime.InteropServices.OSPlatform]::Windows)) {
        throw 'Machine certificate removal requires Windows.'
    }
    $identity = [System.Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = [System.Security.Principal.WindowsPrincipal]::new($identity)
    if (-not $principal.IsInRole(
        [System.Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw 'Machine certificate removal requires an elevated administrator session.'
    }
}

function Assert-ManifestContainsNoSecrets {
    param([Parameter(Mandatory)][object] $Manifest)

    foreach ($property in $Manifest.PSObject.Properties) {
        if ($property.Name -match '(?i)(password|secret|token|credential|pfx|private.?key.?material)') {
            throw ('Certificate manifest contains a forbidden secret field: {0}' -f
                $property.Name)
        }
        if ($property.Value -is [byte[]]) {
            throw ('Certificate manifest must not contain binary material: {0}' -f
                $property.Name)
        }
    }
}

function Set-ProvisioningFileAcl {
    param([Parameter(Mandatory)][string] $Path)

    $systemIdentity = [System.Security.Principal.SecurityIdentifier]::new('S-1-5-18')
    $administratorsIdentity = [System.Security.Principal.SecurityIdentifier]::new('S-1-5-32-544')
    $acl = [System.Security.AccessControl.FileSecurity]::new()
    $acl.SetOwner($administratorsIdentity)
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($identity in @($systemIdentity, $administratorsIdentity)) {
        $acl.AddAccessRule([System.Security.AccessControl.FileSystemAccessRule]::new(
            $identity,
            [System.Security.AccessControl.FileSystemRights]::FullControl,
            [System.Security.AccessControl.AccessControlType]::Allow))
    }
    Set-Acl -LiteralPath $Path -AclObject $acl
}

function Write-JsonAtomically {
    param(
        [Parameter(Mandatory)][string] $Path,
        [Parameter(Mandatory)][object] $Value
    )

    $temporaryPath = '{0}.{1}.tmp' -f $Path, [Guid]::NewGuid().ToString('N')
    try {
        $json = $Value | ConvertTo-Json -Depth 8
        [System.IO.File]::WriteAllText(
            $temporaryPath,
            $json,
            [System.Text.UTF8Encoding]::new($false))
        Set-ProvisioningFileAcl $temporaryPath
        Move-Item -LiteralPath $temporaryPath -Destination $Path -Force
        Set-ProvisioningFileAcl $Path
    }
    finally {
        if (Test-Path -LiteralPath $temporaryPath) {
            Remove-Item -LiteralPath $temporaryPath -Force
        }
    }
}

function Read-RemovalManifest {
    if (-not [System.IO.Path]::IsPathRooted($ManifestPath) -or
        -not (Test-Path -LiteralPath $ManifestPath -PathType Leaf)) {
        throw 'An existing absolute certificate manifest path is required.'
    }
    $manifest = Get-Content -LiteralPath $ManifestPath -Raw |
        ConvertFrom-Json
    Assert-ManifestContainsNoSecrets $manifest

    $common = @(
        'SchemaVersion', 'State', 'NodeId', 'ServiceSid', 'Subject', 'Issuer',
        'StoreLocation', 'StoreName', 'KeyProvider', 'KeyAlgorithm', 'KeyLength',
        'Exportable', 'EnhancedKeyUsageOid', 'CertificateThumbprint',
        'CertificateSha256', 'IssuerCertificateSha256', 'SerialNumber',
        'IssuerCertificateThumbprint',
        'CngKeyUniqueName', 'NotBeforeUtc', 'NotAfterUtc', 'InstalledAtUtc')
    $expected = switch ($manifest.State) {
        'INSTALLED' { $common }
        'REMOVING' { $common + 'RemovalStartedAtUtc' }
        'REMOVED' { $common + @('RemovalStartedAtUtc', 'RemovedAtUtc') }
        default { throw 'Certificate manifest is not in a removable state.' }
    }
    $difference = @(Compare-Object -ReferenceObject (
        $expected | Sort-Object) -DifferenceObject @(
        $manifest.PSObject.Properties.Name | Sort-Object))
    if ($difference.Count -ne 0) {
        throw 'Certificate removal manifest has an unexpected shape.'
    }
    if ($manifest.SchemaVersion -ne 1 -or
        $manifest.NodeId -notmatch '^bimnode_[0-9a-f]{64}$' -or
        $manifest.ServiceSid -notmatch '^S-1-5-80-(\d+-){4}\d+$' -or
        $manifest.Subject -ne ('CN={0}' -f $manifest.NodeId) -or
        $manifest.StoreLocation -ne 'LocalMachine' -or
        $manifest.StoreName -ne 'My' -or
        $manifest.KeyProvider -ne $providerName -or
        $manifest.KeyAlgorithm -ne 'RSA' -or
        [int]$manifest.KeyLength -ne 3072 -or
        [bool]$manifest.Exportable -or
        $manifest.EnhancedKeyUsageOid -ne '1.3.6.1.5.5.7.3.2' -or
        $manifest.CertificateThumbprint -notmatch '^[0-9A-F]{40,64}$' -or
        $manifest.CertificateSha256 -notmatch '^[0-9a-f]{64}$' -or
        $manifest.IssuerCertificateThumbprint -notmatch '^[0-9A-F]{40,64}$' -or
        $manifest.IssuerCertificateSha256 -notmatch '^[0-9a-f]{64}$' -or
        $manifest.SerialNumber -notmatch '^[0-9A-F]+$') {
        throw 'Certificate removal manifest does not match machine certificate policy.'
    }
    if ([System.IO.Path]::GetFileName($manifest.CngKeyUniqueName) -ne
        $manifest.CngKeyUniqueName -or
        $manifest.CngKeyUniqueName.Length -gt 255) {
        throw 'Certificate removal manifest has an unsafe CNG key identifier.'
    }
    return $manifest
}

function Get-ExactIssuerCertificate {
    param(
        [Parameter(Mandatory)]
        [System.Security.Cryptography.X509Certificates.X509Store]
        $RootStore,

        [Parameter(Mandatory)][object] $Manifest,

        [Parameter(Mandatory)][bool] $AllowMissing
    )

    $matches = @($RootStore.Certificates.Find(
        [System.Security.Cryptography.X509Certificates.X509FindType]::FindByThumbprint,
        $Manifest.IssuerCertificateThumbprint,
        $false))
    if ($matches.Count -gt 1 -or (-not $AllowMissing -and $matches.Count -ne 1)) {
        throw 'Root store does not contain exactly the manifest-bound issuing CA.'
    }
    if ($matches.Count -eq 0) { return $null }
    if ((Get-CertificateSha256 $matches[0]) -ne
        $Manifest.IssuerCertificateSha256 -or
        $matches[0].Subject -ne $Manifest.Issuer) {
        throw 'Installed issuing CA does not match the exact removal manifest.'
    }
    return $matches[0]
}

function Assert-NoCandidateCertificateResidue {
    param([Parameter(Mandatory)][object] $Manifest)

    foreach ($location in @(
        [System.Security.Cryptography.X509Certificates.StoreLocation]::LocalMachine,
        [System.Security.Cryptography.X509Certificates.StoreLocation]::CurrentUser)) {
        foreach ($name in @($storeName, $rootStoreName)) {
            $candidateStore = [System.Security.Cryptography.X509Certificates.X509Store]::new(
                $name,
                $location)
            try {
                $candidateStore.Open([System.Security.Cryptography.X509Certificates.OpenFlags]::ReadOnly)
                foreach ($thumbprint in @(
                    $Manifest.CertificateThumbprint,
                    $Manifest.IssuerCertificateThumbprint)) {
                    $matches = @($candidateStore.Certificates.Find(
                        [System.Security.Cryptography.X509Certificates.X509FindType]::FindByThumbprint,
                        $thumbprint,
                        $false))
                    if ($matches.Count -ne 0) {
                        throw 'Candidate certificate residue remains in a Windows certificate store.'
                    }
                }
            }
            finally {
                $candidateStore.Dispose()
            }
        }
    }
    if (Test-Path -LiteralPath (Get-KeyPath $Manifest)) {
        throw 'Candidate CNG private-key residue remains after removal.'
    }
}

function Get-CertificateSha256 {
    param(
        [Parameter(Mandatory)]
        [System.Security.Cryptography.X509Certificates.X509Certificate2]
        $Certificate
    )

    $sha256 = [System.Security.Cryptography.SHA256]::Create()
    try {
        return ([BitConverter]::ToString(
            $sha256.ComputeHash($Certificate.RawData))).Replace(
                '-',
                '').ToLowerInvariant()
    }
    finally {
        $sha256.Dispose()
    }
}

function Get-KeyPath {
    param([Parameter(Mandatory)][object] $Manifest)

    return Join-Path $env:ProgramData (
        'Microsoft\Crypto\Keys\{0}' -f $Manifest.CngKeyUniqueName)
}

function Assert-CertificateMatchesManifest {
    param(
        [Parameter(Mandatory)]
        [System.Security.Cryptography.X509Certificates.X509Certificate2]
        $Certificate,

        [Parameter(Mandatory)][object] $Manifest
    )

    if ($Certificate.Thumbprint.ToUpperInvariant() -ne
        $Manifest.CertificateThumbprint -or
        (Get-CertificateSha256 $Certificate) -ne
        $Manifest.CertificateSha256 -or
        $Certificate.SerialNumber.ToUpperInvariant() -ne
        $Manifest.SerialNumber -or
        $Certificate.Subject -ne $Manifest.Subject -or
        $Certificate.Issuer -ne $Manifest.Issuer) {
        throw 'Installed certificate does not match the exact removal manifest.'
    }
}

function Assert-ServiceSidPrivateKeyAcl {
    param(
        [Parameter(Mandatory)][string] $KeyPath,
        [Parameter(Mandatory)][string] $ServiceSid
    )

    $acl = Get-Acl -LiteralPath $KeyPath
    if (-not $acl.AreAccessRulesProtected) {
        throw 'CNG private-key ACL unexpectedly inherits permissions.'
    }
    $rules = @($acl.GetAccessRules(
        $true,
        $false,
        [System.Security.Principal.SecurityIdentifier]))
    $approved = @('S-1-5-18', 'S-1-5-32-544', $ServiceSid)
    if ($rules.Count -ne 3 -or
        @($rules | Where-Object {
            $_.AccessControlType -ne [System.Security.AccessControl.AccessControlType]::Allow -or
                $_.IdentityReference.Value -notin $approved
        }).Count -ne 0) {
        throw 'CNG private-key ACL no longer matches the approved identities.'
    }
    $serviceRules = @($rules | Where-Object {
        $_.IdentityReference.Value -eq $ServiceSid
    })
    if ($serviceRules.Count -ne 1 -or
        (($serviceRules[0].FileSystemRights -band
            [System.Security.AccessControl.FileSystemRights]::Read) -ne
            [System.Security.AccessControl.FileSystemRights]::Read) -or
        (($serviceRules[0].FileSystemRights -band
            [System.Security.AccessControl.FileSystemRights]::Write) -ne 0)) {
        throw 'Dedicated service SID no longer has read-only private-key access.'
    }
}

function Get-ExactCertificate {
    param(
        [Parameter(Mandatory)]
        [System.Security.Cryptography.X509Certificates.X509Store]
        $Store,

        [Parameter(Mandatory)][object] $Manifest,

        [Parameter(Mandatory)][bool] $AllowMissing
    )

    $matches = @($Store.Certificates.Find(
        [System.Security.Cryptography.X509Certificates.X509FindType]::FindByThumbprint,
        $Manifest.CertificateThumbprint,
        $false))
    if ($matches.Count -gt 1 -or (-not $AllowMissing -and $matches.Count -ne 1)) {
        throw 'Certificate store does not contain exactly the manifest-bound certificate.'
    }
    if ($matches.Count -eq 0) { return $null }
    Assert-CertificateMatchesManifest -Certificate $matches[0] -Manifest $Manifest
    return $matches[0]
}

function New-RemovalManifest {
    param(
        [Parameter(Mandatory)][object] $Manifest,
        [Parameter(Mandatory)][string] $State
    )

    $copy = [ordered]@{}
    foreach ($property in $Manifest.PSObject.Properties) {
        if ($property.Name -notin @('State', 'RemovalStartedAtUtc', 'RemovedAtUtc')) {
            $copy[$property.Name] = $property.Value
        }
    }
    $copy['State'] = $State
    $copy['RemovalStartedAtUtc'] = if ($Manifest.PSObject.Properties.Name -contains
        'RemovalStartedAtUtc') {
        $Manifest.RemovalStartedAtUtc
    }
    else {
        [DateTimeOffset]::UtcNow.ToString('O')
    }
    if ($State -eq 'REMOVED') {
        $copy['RemovedAtUtc'] = [DateTimeOffset]::UtcNow.ToString('O')
    }
    Assert-ManifestContainsNoSecrets ([pscustomobject]$copy)
    return [pscustomobject]$copy
}

Assert-WindowsAdministrator
$manifest = Read-RemovalManifest
$keyPath = Get-KeyPath $manifest
$store = [System.Security.Cryptography.X509Certificates.X509Store]::new(
    $storeName,
    $storeLocation)
$rootStore = $null
try {
    $store.Open([System.Security.Cryptography.X509Certificates.OpenFlags]::ReadWrite)
    $rootStore = [System.Security.Cryptography.X509Certificates.X509Store]::new(
        $rootStoreName,
        $storeLocation)
    $rootStore.Open([System.Security.Cryptography.X509Certificates.OpenFlags]::ReadWrite)
    if ($manifest.State -eq 'REMOVED') {
        $certificate = Get-ExactCertificate -Store $store -Manifest $manifest -AllowMissing $true
        $issuerCertificate = Get-ExactIssuerCertificate -RootStore $rootStore -Manifest $manifest -AllowMissing $true
        if ($null -ne $certificate -or
            $null -ne $issuerCertificate -or
            (Test-Path -LiteralPath $keyPath)) {
            throw 'Removed certificate manifest conflicts with remaining machine key material.'
        }
        Assert-NoCandidateCertificateResidue $manifest
        Write-Output ('CERTIFICATE_ALREADY_REMOVED node={0}' -f $manifest.NodeId)
        return
    }

    $certificate = Get-ExactCertificate `
        -Store $store `
        -Manifest $manifest `
        -AllowMissing ($manifest.State -eq 'REMOVING')
    if ($null -ne $certificate) {
        if (-not $certificate.HasPrivateKey) {
            if ($manifest.State -ne 'REMOVING') {
                throw 'The manifest-bound certificate has no private key.'
            }
        }
        else {
            $privateRsa = [System.Security.Cryptography.X509Certificates.RSACertificateExtensions]::GetRSAPrivateKey($certificate)
            try {
                if ($privateRsa -isnot [System.Security.Cryptography.RSACng] -or
                    $privateRsa.Key.UniqueName -ne $manifest.CngKeyUniqueName) {
                    throw 'The installed CNG private key does not match the removal manifest.'
                }
            }
            finally {
                if ($null -ne $privateRsa) { $privateRsa.Dispose() }
            }
        }
    }
    if (Test-Path -LiteralPath $keyPath) {
        Assert-ServiceSidPrivateKeyAcl `
            -KeyPath $keyPath `
            -ServiceSid $manifest.ServiceSid
    }
    elseif ($manifest.State -ne 'REMOVING') {
        throw 'The manifest-bound CNG private-key file is missing.'
    }

    if ($manifest.State -eq 'INSTALLED') {
        $issuerCertificate = Get-ExactIssuerCertificate -RootStore $rootStore -Manifest $manifest -AllowMissing $false
        $manifest = New-RemovalManifest -Manifest $manifest -State 'REMOVING'
        Write-JsonAtomically -Path $ManifestPath -Value $manifest
    }
    else {
        $issuerCertificate = Get-ExactIssuerCertificate -RootStore $rootStore -Manifest $manifest -AllowMissing $true
    }

    if ($null -ne $certificate) {
        $store.Remove($certificate)
    }
    if ($null -ne $issuerCertificate) {
        $rootStore.Remove($issuerCertificate)
    }
    if (Test-Path -LiteralPath $keyPath) {
        $cngKey = [System.Security.Cryptography.CngKey]::Open(
            $manifest.CngKeyUniqueName,
            [System.Security.Cryptography.CngProvider]::MicrosoftSoftwareKeyStorageProvider,
            [System.Security.Cryptography.CngKeyOpenOptions]::MachineKey)
        try {
            $cngKey.Delete()
        }
        finally {
            $cngKey.Dispose()
        }
    }

    $remaining = Get-ExactCertificate -Store $store -Manifest $manifest -AllowMissing $true
    if ($null -ne $remaining -or (Test-Path -LiteralPath $keyPath)) {
        throw 'Certificate or CNG private key remains after exact removal.'
    }
    $remainingIssuer = Get-ExactIssuerCertificate -RootStore $rootStore -Manifest $manifest -AllowMissing $true
    if ($null -ne $remainingIssuer) {
        throw 'The manifest-bound issuing CA remains after exact removal.'
    }
    Assert-NoCandidateCertificateResidue $manifest
    $manifest = New-RemovalManifest -Manifest $manifest -State 'REMOVED'
    Write-JsonAtomically -Path $ManifestPath -Value $manifest
    Write-Output ('CERTIFICATE_REMOVED node={0}' -f $manifest.NodeId)
}
finally {
    if ($null -ne $rootStore) { $rootStore.Dispose() }
    $store.Dispose()
}
