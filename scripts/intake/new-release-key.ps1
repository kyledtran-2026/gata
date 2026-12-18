<#
.SYNOPSIS
    Creates the Ed25519 key pair GATA-IN signs release manifests with.

.DESCRIPTION
    Writes <Name>.key (unencrypted PKCS#8 private key) and <Name>.pub (X.509 public key) to
    deploy/keys/ and prints the key id that signatures carry. Point gata.release.signing-key and
    gata.release.signing-public-key at the two files; give the .pub file to every GATA-CHAT install
    that should trust releases signed with it.

    The private key is not encrypted: GATA reads it at startup without a passphrase. Keep it out
    of git (deploy/keys/ is ignored) and readable only by the account that runs GATA-IN.

    Needs openssl 1.1.1 or later on the PATH; Git for Windows ships one in usr\bin.

.EXAMPLE
    ./scripts/new-release-key.ps1
    ./scripts/new-release-key.ps1 -Name release-signing-2027
#>
param(
    [string] $Name = "release-signing",
    [string] $Dir = "deploy/keys"
)

$ErrorActionPreference = "Stop"

if (-not (Get-Command openssl -ErrorAction SilentlyContinue)) {
    throw "openssl is not on the PATH (Git for Windows has one in 'C:\Program Files\Git\usr\bin')"
}

New-Item -ItemType Directory -Force -Path $Dir | Out-Null
$key = Join-Path $Dir "$Name.key"
$pub = Join-Path $Dir "$Name.pub"
if ((Test-Path $key) -or (Test-Path $pub)) {
    # A replaced key would invalidate every install's trust list without anyone noticing.
    throw "$key or $pub already exists; choose another -Name to rotate keys"
}

& openssl genpkey -algorithm ed25519 -out $key
if ($LASTEXITCODE -ne 0) { throw "openssl genpkey failed" }
& openssl pkey -in $key -pubout -out $pub
if ($LASTEXITCODE -ne 0) { throw "openssl pkey -pubout failed" }

# The key id is the first 16 hex characters of the SHA-256 of the DER public key (SigningKeys.keyId).
# DER goes through a file: PowerShell pipes re-encode binary output.
$der = Join-Path $Dir "$Name.pub.der"
& openssl pkey -pubin -in $pub -outform DER -out $der
if ($LASTEXITCODE -ne 0) { throw "openssl pkey -outform DER failed" }
$keyId = (Get-FileHash -Algorithm SHA256 $der).Hash.ToLowerInvariant().Substring(0, 16)
Remove-Item $der

if ($IsWindows -or $env:OS -eq "Windows_NT") {
    # Only the current user may read the private key.
    & icacls $key /inheritance:r /grant:r "$($env:USERNAME):(R,W)" | Out-Null
} else {
    & chmod 600 $key
}

Write-Host "Private key: $key"
Write-Host "Public key:  $pub"
Write-Host "Key id:      $keyId"
Write-Host ""
Write-Host "deploy/.env:"
Write-Host "  RELEASE_SIGNING_KEY=$key"
Write-Host "  RELEASE_SIGNING_PUBLIC_KEY=$pub"
