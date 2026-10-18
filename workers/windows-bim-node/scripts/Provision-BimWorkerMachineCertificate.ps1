[CmdletBinding(DefaultParameterSetName = 'Request')]
param(
    [Parameter(Mandatory)]
    [ValidateSet('Request', 'Install')]
    [string] $Action,

    [Parameter(Mandatory, ParameterSetName = 'Request')]
    [ValidatePattern('^bimnode_[0-9a-f]{64}$')]
    [string] $NodeId,

    [Parameter(Mandatory, ParameterSetName = 'Request')]
    [ValidatePattern('^S-1-5-80-(\d+-){4}\d+$')]
    [string] $ServiceSid,

    [Parameter(Mandatory, ParameterSetName = 'Request')]
    [string] $CsrPath,

    [Parameter(Mandatory, ParameterSetName = 'Install')]
    [string] $SignedCertificatePath,

    [Parameter(Mandatory, ParameterSetName = 'Install')]
    [string] $IssuingCaCertificatePath,

    [Parameter(Mandatory)]
    [string] $ManifestPath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$clientAuthenticationOid = '1.3.6.1.5.5.7.3.2'
$providerName = 'Microsoft Software Key Storage Provider'
$storeLocation = [System.Security.Cryptography.X509Certificates.StoreLocation]::LocalMachine
$storeName = [System.Security.Cryptography.X509Certificates.StoreName]::My
$rootStoreName = [System.Security.Cryptography.X509Certificates.StoreName]::Root

function Assert-WindowsAdministrator {
    if ($PSVersionTable.PSEdition -eq 'Core' -and
        -not [System.Runtime.InteropServices.RuntimeInformation]::IsOSPlatform(
            [System.Runtime.InteropServices.OSPlatform]::Windows)) {
        throw 'Machine certificate provisioning requires Windows.'
    }

    $identity = [System.Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = [System.Security.Principal.WindowsPrincipal]::new($identity)
    if (-not $principal.IsInRole(
        [System.Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw 'Machine certificate provisioning requires an elevated administrator session.'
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

function Read-RequestedManifest {
    if (-not (Test-Path -LiteralPath $ManifestPath -PathType Leaf)) {
        throw 'The requested certificate manifest does not exist.'
    }
    $manifest = Get-Content -LiteralPath $ManifestPath -Raw |
        ConvertFrom-Json
    Assert-ManifestContainsNoSecrets $manifest

    $expectedProperties = @(
        'SchemaVersion',
        'State',
        'NodeId',
        'ServiceSid',
        'Subject',
        'StoreLocation',
        'StoreName',
        'KeyProvider',
        'KeyAlgorithm',
        'KeyLength',
        'Exportable',
        'EnhancedKeyUsageOid',
        'CsrFileName',
        'CsrSha256',
        'CreatedAtUtc')
    $actualProperties = @($manifest.PSObject.Properties.Name | Sort-Object)
    $difference = @(Compare-Object -ReferenceObject (
        $expectedProperties | Sort-Object) -DifferenceObject $actualProperties)
    if ($difference.Count -ne 0) {
        throw 'The requested certificate manifest has an unexpected shape.'
    }
    if ($manifest.SchemaVersion -ne 1 -or
        $manifest.State -ne 'REQUESTED' -or
        $manifest.NodeId -notmatch '^bimnode_[0-9a-f]{64}$' -or
        $manifest.ServiceSid -notmatch '^S-1-5-80-(\d+-){4}\d+$' -or
        $manifest.Subject -ne ('CN={0}' -f $manifest.NodeId) -or
        $manifest.StoreLocation -ne 'LocalMachine' -or
        $manifest.StoreName -ne 'My' -or
        $manifest.KeyProvider -ne $providerName -or
        $manifest.KeyAlgorithm -ne 'RSA' -or
        [int]$manifest.KeyLength -ne 3072 -or
        [bool]$manifest.Exportable -or
        $manifest.EnhancedKeyUsageOid -ne $clientAuthenticationOid -or
        $manifest.CsrSha256 -notmatch '^[0-9a-f]{64}$') {
        throw 'The requested certificate manifest does not match the machine certificate policy.'
    }
    return $manifest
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

function Assert-CertificateRequestInstall {
    param(
        [Parameter(Mandatory)]
        [System.Security.Cryptography.X509Certificates.X509Certificate2]
        $Leaf,

        [Parameter(Mandatory)]
        [System.Security.Cryptography.X509Certificates.X509Certificate2]
        $Issuer,

        [Parameter(Mandatory)]
        [object]
        $Manifest
    )

    if ($Leaf.Subject -ne $Manifest.Subject) {
        throw 'The signed certificate subject does not match the requested node.'
    }
    if ($Issuer.HasPrivateKey -or
        [Convert]::ToBase64String($Issuer.SubjectName.RawData) -ne
            [Convert]::ToBase64String($Issuer.IssuerName.RawData)) {
        throw 'The issuing CA input must be a public self-signed root certificate.'
    }
    $caConstraints = @($Issuer.Extensions | Where-Object {
        $_ -is [System.Security.Cryptography.X509Certificates.X509BasicConstraintsExtension]
    })
    if ($caConstraints.Count -ne 1 -or -not $caConstraints[0].CertificateAuthority) {
        throw 'The approved issuer is not a CA certificate.'
    }
    if ([Convert]::ToBase64String($Leaf.IssuerName.RawData) -ne
        [Convert]::ToBase64String($Issuer.SubjectName.RawData)) {
        throw 'The signed certificate issuer does not match the approved CA.'
    }
    $now = [DateTimeOffset]::UtcNow
    if ($now -lt $Leaf.NotBefore.ToUniversalTime() -or
        $now -ge $Leaf.NotAfter.ToUniversalTime()) {
        throw 'The signed certificate is outside its validity period.'
    }

    $ekuExtensions = @($Leaf.Extensions | Where-Object {
        $_ -is [System.Security.Cryptography.X509Certificates.X509EnhancedKeyUsageExtension]
    })
    if ($ekuExtensions.Count -ne 1) {
        throw 'The signed certificate must contain exactly one EKU extension.'
    }
    $ekuOids = @($ekuExtensions[0].EnhancedKeyUsages | ForEach-Object Value)
    if ($ekuOids -notcontains $clientAuthenticationOid) {
        throw 'The signed certificate is missing the client authentication EKU.'
    }

    $publicRsa = [System.Security.Cryptography.X509Certificates.RSACertificateExtensions]::GetRSAPublicKey($Leaf)
    try {
        if ($null -eq $publicRsa -or $publicRsa.KeySize -ne 3072) {
            throw 'The signed certificate must carry an RSA3072 public key.'
        }
    }
    finally {
        if ($null -ne $publicRsa) { $publicRsa.Dispose() }
    }

    $chain = [System.Security.Cryptography.X509Certificates.X509Chain]::new()
    try {
        $chain.ChainPolicy.RevocationMode = [System.Security.Cryptography.X509Certificates.X509RevocationMode]::NoCheck
        $chain.ChainPolicy.VerificationFlags = [System.Security.Cryptography.X509Certificates.X509VerificationFlags]::AllowUnknownCertificateAuthority
        [void]$chain.ChainPolicy.ExtraStore.Add($Issuer)
        if (-not $chain.Build($Leaf)) {
            throw 'The signed certificate chain could not be validated against the approved CA.'
        }
        $chainIssuer = $chain.ChainElements[
            $chain.ChainElements.Count - 1].Certificate
        if ((Get-CertificateSha256 $chainIssuer) -ne
            (Get-CertificateSha256 $Issuer)) {
            throw 'The signed certificate chain terminates at an unexpected issuer.'
        }
    }
    finally {
        $chain.Dispose()
    }
}

function Assert-IssuerNotInstalled {
    param(
        [Parameter(Mandatory)]
        [System.Security.Cryptography.X509Certificates.X509Certificate2]
        $Issuer
    )

    foreach ($location in @(
        [System.Security.Cryptography.X509Certificates.StoreLocation]::LocalMachine,
        [System.Security.Cryptography.X509Certificates.StoreLocation]::CurrentUser)) {
        foreach ($name in @($rootStoreName, $storeName)) {
            $candidateStore = [System.Security.Cryptography.X509Certificates.X509Store]::new(
                $name,
                $location)
            try {
                $candidateStore.Open([System.Security.Cryptography.X509Certificates.OpenFlags]::ReadOnly)
                $matches = @($candidateStore.Certificates.Find(
                    [System.Security.Cryptography.X509Certificates.X509FindType]::FindByThumbprint,
                    $Issuer.Thumbprint,
                    $false))
                if ($matches.Count -ne 0) {
                    throw 'The candidate issuing CA already exists in a Windows certificate store.'
                }
            }
            finally {
                $candidateStore.Dispose()
            }
        }
    }
}

function Get-CngPrivateKeyPath {
    param([Parameter(Mandatory)][string] $UniqueName)

    if ([System.IO.Path]::GetFileName($UniqueName) -ne $UniqueName -or
        $UniqueName.Length -gt 255 -or
        @($UniqueName.ToCharArray() | Where-Object {
            [char]::IsControl($_)
        }).Count -ne 0) {
        throw 'The CNG private-key identifier is invalid.'
    }
    return Join-Path $env:ProgramData ('Microsoft\Crypto\Keys\{0}' -f $UniqueName)
}

function Set-ServiceSidPrivateKeyAcl {
    param(
        [Parameter(Mandatory)][string] $KeyPath,
        [Parameter(Mandatory)][string] $ServiceSid
    )

    if (-not (Test-Path -LiteralPath $KeyPath -PathType Leaf)) {
        throw 'The CNG private-key file could not be located.'
    }
    $serviceIdentity = [System.Security.Principal.SecurityIdentifier]::new($ServiceSid)
    $systemIdentity = [System.Security.Principal.SecurityIdentifier]::new('S-1-5-18')
    $administratorsIdentity = [System.Security.Principal.SecurityIdentifier]::new('S-1-5-32-544')
    $acl = [System.Security.AccessControl.FileSecurity]::new()
    $acl.SetOwner($administratorsIdentity)
    $acl.SetAccessRuleProtection($true, $false)
    $acl.AddAccessRule([System.Security.AccessControl.FileSystemAccessRule]::new(
        $systemIdentity,
        [System.Security.AccessControl.FileSystemRights]::FullControl,
        [System.Security.AccessControl.AccessControlType]::Allow))
    $acl.AddAccessRule([System.Security.AccessControl.FileSystemAccessRule]::new(
        $administratorsIdentity,
        [System.Security.AccessControl.FileSystemRights]::FullControl,
        [System.Security.AccessControl.AccessControlType]::Allow))
    $acl.AddAccessRule([System.Security.AccessControl.FileSystemAccessRule]::new(
        $serviceIdentity,
        [System.Security.AccessControl.FileSystemRights]::Read,
        [System.Security.AccessControl.AccessControlType]::Allow))
    Set-Acl -LiteralPath $KeyPath -AclObject $acl

    $verified = Get-Acl -LiteralPath $KeyPath
    if (-not $verified.AreAccessRulesProtected) {
        throw 'The CNG private-key ACL still inherits permissions.'
    }
    $rules = @($verified.GetAccessRules(
        $true,
        $false,
        [System.Security.Principal.SecurityIdentifier]))
    $expectedSids = @($systemIdentity.Value, $administratorsIdentity.Value, $serviceIdentity.Value)
    if ($rules.Count -ne 3 -or
        @($rules | Where-Object {
            $_.AccessControlType -ne [System.Security.AccessControl.AccessControlType]::Allow -or
                $_.IdentityReference.Value -notin $expectedSids
        }).Count -ne 0) {
        throw 'The CNG private-key ACL grants access outside the approved identities.'
    }
    $serviceRules = @($rules | Where-Object {
        $_.IdentityReference.Value -eq $serviceIdentity.Value
    })
    if ($serviceRules.Count -ne 1 -or
        (($serviceRules[0].FileSystemRights -band
            [System.Security.AccessControl.FileSystemRights]::Read) -ne
            [System.Security.AccessControl.FileSystemRights]::Read) -or
        (($serviceRules[0].FileSystemRights -band
            [System.Security.AccessControl.FileSystemRights]::Write) -ne 0) -or
        (($serviceRules[0].FileSystemRights -band
            [System.Security.AccessControl.FileSystemRights]::FullControl) -eq
            [System.Security.AccessControl.FileSystemRights]::FullControl)) {
        throw 'The dedicated service SID must have read-only private-key access.'
    }
}

function Complete-CertificateRequestInstall {
    $manifest = Read-RequestedManifest
    foreach ($path in @($SignedCertificatePath, $IssuingCaCertificatePath)) {
        if (-not [System.IO.Path]::IsPathRooted($path) -or
            -not (Test-Path -LiteralPath $path -PathType Leaf)) {
            throw 'Signed and issuing CA certificate paths must be existing absolute files.'
        }
    }

    $leaf = [System.Security.Cryptography.X509Certificates.X509Certificate2]::new(
        $SignedCertificatePath)
    $issuer = [System.Security.Cryptography.X509Certificates.X509Certificate2]::new(
        $IssuingCaCertificatePath)
    try {
        Assert-CertificateRequestInstall -Leaf $leaf -Issuer $issuer -Manifest $manifest
        Assert-IssuerNotInstalled $issuer
        $leafThumbprint = $leaf.Thumbprint.ToUpperInvariant()
        $store = [System.Security.Cryptography.X509Certificates.X509Store]::new(
            $storeName,
            $storeLocation)
        try {
            $store.Open([System.Security.Cryptography.X509Certificates.OpenFlags]::ReadWrite)
            $existing = @($store.Certificates.Find(
                [System.Security.Cryptography.X509Certificates.X509FindType]::FindByThumbprint,
                $leafThumbprint,
                $false))
            if ($existing.Count -ne 0) {
                throw 'Refusing to install a duplicate machine certificate.'
            }
        }
        finally {
            $store.Dispose()
        }

        $issuerInstalledForRequest = $false
        $rootStore = [System.Security.Cryptography.X509Certificates.X509Store]::new(
            $rootStoreName,
            $storeLocation)
        try {
            $rootStore.Open([System.Security.Cryptography.X509Certificates.OpenFlags]::ReadWrite)
            $rootStore.Add($issuer)
            $trustedRoots = @($rootStore.Certificates.Find(
                [System.Security.Cryptography.X509Certificates.X509FindType]::FindByThumbprint,
                $issuer.Thumbprint,
                $false))
            if ($trustedRoots.Count -ne 1 -or
                (Get-CertificateSha256 $trustedRoots[0]) -ne
                    (Get-CertificateSha256 $issuer)) {
                throw 'The approved CA was not installed exactly once in LocalMachine Root.'
            }
            $issuerInstalledForRequest = $true
        }
        finally {
            $rootStore.Dispose()
        }

        try {
            $certReq = Join-Path $env:SystemRoot 'System32\certreq.exe'
            & $certReq -q -machine -accept $SignedCertificatePath | Out-Null
            if ($LASTEXITCODE -ne 0) {
                throw ('certreq failed to accept the signed machine certificate (exit {0}).' -f
                    $LASTEXITCODE)
            }
        }
        catch {
            if ($issuerInstalledForRequest) {
                $rootStore = [System.Security.Cryptography.X509Certificates.X509Store]::new(
                    $rootStoreName,
                    $storeLocation)
                try {
                    $rootStore.Open([System.Security.Cryptography.X509Certificates.OpenFlags]::ReadWrite)
                    $trustedRoots = @($rootStore.Certificates.Find(
                        [System.Security.Cryptography.X509Certificates.X509FindType]::FindByThumbprint,
                        $issuer.Thumbprint,
                        $false))
                    foreach ($trustedRoot in $trustedRoots) {
                        if ((Get-CertificateSha256 $trustedRoot) -eq
                            (Get-CertificateSha256 $issuer)) {
                            $rootStore.Remove($trustedRoot)
                        }
                    }
                }
                finally {
                    $rootStore.Dispose()
                }
            }
            throw
        }

        $store = [System.Security.Cryptography.X509Certificates.X509Store]::new(
            $storeName,
            $storeLocation)
        try {
            $store.Open([System.Security.Cryptography.X509Certificates.OpenFlags]::ReadOnly)
            $matches = @($store.Certificates.Find(
                [System.Security.Cryptography.X509Certificates.X509FindType]::FindByThumbprint,
                $leafThumbprint,
                $false))
            if ($matches.Count -ne 1) {
                throw 'Exactly one installed LocalMachine device certificate is required.'
            }
            $installed = $matches[0]
            Assert-CertificateRequestInstall -Leaf $installed -Issuer $issuer -Manifest $manifest
            if (-not $installed.HasPrivateKey) {
                throw 'The installed machine certificate has no private key.'
            }
            $privateRsa = [System.Security.Cryptography.X509Certificates.RSACertificateExtensions]::GetRSAPrivateKey($installed)
            try {
                if ($privateRsa -isnot [System.Security.Cryptography.RSACng] -or
                    $privateRsa.KeySize -ne 3072 -or
                    $privateRsa.Key.Provider.Provider -ne $providerName) {
                    throw 'The installed private key is not the approved CNG RSA3072 key.'
                }
                if ($privateRsa.Key.ExportPolicy -ne
                    [System.Security.Cryptography.CngExportPolicies]::None) {
                    throw 'The installed CNG private key is exportable.'
                }
                $keyUniqueName = $privateRsa.Key.UniqueName
                $keyPath = Get-CngPrivateKeyPath $keyUniqueName
                Set-ServiceSidPrivateKeyAcl `
                    -KeyPath $keyPath `
                    -ServiceSid $manifest.ServiceSid
            }
            finally {
                if ($null -ne $privateRsa) { $privateRsa.Dispose() }
            }

            $installedManifest = [ordered]@{
                SchemaVersion = 1
                State = 'INSTALLED'
                NodeId = $manifest.NodeId
                ServiceSid = $manifest.ServiceSid
                Subject = $installed.Subject
                Issuer = $installed.Issuer
                StoreLocation = 'LocalMachine'
                StoreName = 'My'
                KeyProvider = $providerName
                KeyAlgorithm = 'RSA'
                KeyLength = 3072
                Exportable = $false
                EnhancedKeyUsageOid = $clientAuthenticationOid
                CertificateThumbprint = $installed.Thumbprint.ToUpperInvariant()
                CertificateSha256 = Get-CertificateSha256 $installed
                IssuerCertificateThumbprint = $issuer.Thumbprint.ToUpperInvariant()
                IssuerCertificateSha256 = Get-CertificateSha256 $issuer
                SerialNumber = $installed.SerialNumber.ToUpperInvariant()
                CngKeyUniqueName = $keyUniqueName
                NotBeforeUtc = ([DateTimeOffset]$installed.NotBefore.ToUniversalTime()).ToString('O')
                NotAfterUtc = ([DateTimeOffset]$installed.NotAfter.ToUniversalTime()).ToString('O')
                InstalledAtUtc = [DateTimeOffset]::UtcNow.ToString('O')
            }
            Assert-ManifestContainsNoSecrets ([pscustomobject]$installedManifest)
            Write-JsonAtomically -Path $ManifestPath -Value $installedManifest
        }
        finally {
            $store.Dispose()
        }
    }
    finally {
        $leaf.Dispose()
        $issuer.Dispose()
    }
}

function Assert-SafeOutputPath {
    param([Parameter(Mandatory)][string] $Path)

    if (-not [System.IO.Path]::IsPathRooted($Path)) {
        throw 'Certificate provisioning paths must be absolute.'
    }

    $parent = Split-Path -Parent $Path
    if ([string]::IsNullOrWhiteSpace($parent)) {
        throw 'Certificate provisioning path must have a parent directory.'
    }
    [System.IO.Directory]::CreateDirectory($parent) | Out-Null
}

function Set-ProvisioningFileAcl {
    param([Parameter(Mandatory)][string] $Path)

    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw 'Provisioning evidence file does not exist.'
    }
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

    $verified = Get-Acl -LiteralPath $Path
    $rules = @($verified.GetAccessRules(
        $true,
        $false,
        [System.Security.Principal.SecurityIdentifier]))
    $approved = @($systemIdentity.Value, $administratorsIdentity.Value)
    if (-not $verified.AreAccessRulesProtected -or
        $rules.Count -ne 2 -or
        @($rules | Where-Object {
            $_.AccessControlType -ne [System.Security.AccessControl.AccessControlType]::Allow -or
                $_.IdentityReference.Value -notin $approved -or
                $_.FileSystemRights -ne [System.Security.AccessControl.FileSystemRights]::FullControl
        }).Count -ne 0) {
        throw 'Provisioning evidence ACL grants access outside SYSTEM and Administrators.'
    }
}

function Write-JsonAtomically {
    param(
        [Parameter(Mandatory)][string] $Path,
        [Parameter(Mandatory)][object] $Value
    )

    Assert-SafeOutputPath $Path
    $temporaryPath = '{0}.{1}.tmp' -f $Path, [Guid]::NewGuid().ToString('N')
    try {
        $json = $Value | ConvertTo-Json -Depth 8
        $utf8WithoutBom = [System.Text.UTF8Encoding]::new($false)
        [System.IO.File]::WriteAllText($temporaryPath, $json, $utf8WithoutBom)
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

function New-MachineCertificateRequest {
    if (Test-Path -LiteralPath $ManifestPath -PathType Leaf) {
        throw 'Refusing to overwrite an existing certificate manifest.'
    }
    if (Test-Path -LiteralPath $CsrPath -PathType Leaf) {
        throw 'Refusing to overwrite an existing certificate signing request.'
    }

    Assert-SafeOutputPath $ManifestPath
    Assert-SafeOutputPath $CsrPath
    $subject = 'CN={0}' -f $NodeId
    $infPath = Join-Path (
        Split-Path -Parent $ManifestPath) (
        '.bim-worker-{0}.inf' -f [Guid]::NewGuid().ToString('N'))
    $inf = @"
[Version]
Signature=`"`$Windows NT`$`"

[NewRequest]
Subject = `"$subject`"
KeyAlgorithm = RSA
KeyLength = 3072
HashAlgorithm = SHA256
KeySpec = 0
Exportable = FALSE
MachineKeySet = TRUE
ProviderName = `"Microsoft Software Key Storage Provider`"
RequestType = PKCS10
KeyUsage = 0xa0
Silent = TRUE

[Extensions]
2.5.29.19 = `"{critical}{text}`"
_continue_ = `"CA=FALSE`"
2.5.29.37 = `"{text}`"
_continue_ = `"1.3.6.1.5.5.7.3.2`"
"@

    try {
        [System.IO.File]::WriteAllText(
            $infPath,
            $inf,
            [System.Text.Encoding]::Unicode)
        Set-ProvisioningFileAcl $infPath
        $certReq = Join-Path $env:SystemRoot 'System32\certreq.exe'
        if (-not (Test-Path -LiteralPath $certReq -PathType Leaf)) {
            throw 'Windows certreq.exe is unavailable.'
        }

        & $certReq -q -machine -new $infPath $CsrPath | Out-Null
        if ($LASTEXITCODE -ne 0) {
            throw ('certreq failed to create the machine CSR (exit {0}).' -f
                $LASTEXITCODE)
        }
        if (-not (Test-Path -LiteralPath $CsrPath -PathType Leaf) -or
            (Get-Item -LiteralPath $CsrPath).Length -le 0) {
            throw 'certreq did not create a non-empty CSR.'
        }
        Set-ProvisioningFileAcl $CsrPath

        $manifest = [ordered]@{
            SchemaVersion = 1
            State = 'REQUESTED'
            NodeId = $NodeId
            ServiceSid = $ServiceSid
            Subject = $subject
            StoreLocation = 'LocalMachine'
            StoreName = 'My'
            KeyProvider = $providerName
            KeyAlgorithm = 'RSA'
            KeyLength = 3072
            Exportable = $false
            EnhancedKeyUsageOid = $clientAuthenticationOid
            CsrFileName = [System.IO.Path]::GetFileName($CsrPath)
            CsrSha256 = (Get-FileHash -LiteralPath $CsrPath -Algorithm SHA256).Hash.ToLowerInvariant()
            CreatedAtUtc = [DateTimeOffset]::UtcNow.ToString('O')
        }
        Write-JsonAtomically -Path $ManifestPath -Value $manifest
    }
    finally {
        if (Test-Path -LiteralPath $infPath) {
            Remove-Item -LiteralPath $infPath -Force
        }
    }
}

Assert-WindowsAdministrator
if ($Action -eq 'Request') {
    New-MachineCertificateRequest
    Write-Output ('CSR_CREATED node={0} manifest={1}' -f
        $NodeId,
        [System.IO.Path]::GetFileName($ManifestPath))
    return
}

Complete-CertificateRequestInstall
Write-Output ('CERTIFICATE_INSTALLED manifest={0}' -f
    [System.IO.Path]::GetFileName($ManifestPath))
