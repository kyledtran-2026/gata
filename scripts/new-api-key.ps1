<#
.SYNOPSIS
    Creates a new GATA platform key and prints it with the line to put in deploy/.env.

.DESCRIPTION
    A platform key reaches everything in its deployment. Configure its hash, not the key:

        GATA_API_KEYS=sha256:<hex>

    Give the key itself only to the operators and scripts that need it, through a password manager
    or secrets store. Platform keys start with gpk_, stored customer and project keys with gak_ and
    sync keys with gsk_, so a leaked key says what kind it is.

    To rotate: add the new sha256: entry next to the old one (comma-separated), deploy, move the
    operators to the new key, remove the old entry, deploy again.

.EXAMPLE
    .\scripts\new-api-key.ps1
#>
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'

# 32 random bytes from the OS generator, base64url without padding: the same strength as stored keys.
# Create() rather than the static Fill/HashData, which need PowerShell 7; Windows ships 5.1.
$bytes = New-Object byte[] 32
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
$key = 'gpk_' + [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')

# SHA-256 of the key's UTF-8 bytes, lowercase hex: what ApiKeyProperties compares against.
$sha256 = [System.Security.Cryptography.SHA256]::Create()
try { $digest = $sha256.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($key)) } finally { $sha256.Dispose() }
$hex = -join ($digest | ForEach-Object { $_.ToString('x2') })

Write-Host ''
Write-Host 'Platform key (give to operators; shown only now):'
Write-Host "  $key"
Write-Host ''
Write-Host 'deploy/.env entry (add to GATA_API_KEYS, comma-separated):'
Write-Host "  sha256:$hex"
Write-Host ''