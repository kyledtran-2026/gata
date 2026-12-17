#Requires -Version 5.1
# Builds GATA-CHAT on-prem and its Docker image. Run from the repository root.
#   $env:BUILD = '1.4.0'; .\build-chat.ps1          # version 1.4.0, image <name>:1.4.0
#   .\build-chat.ps1 -U                             # extra arguments go to Maven
$ErrorActionPreference = 'Stop'

$BuildNumber = if ($env:BUILD) { $env:BUILD } else { 'latest' }
$MavenExtraArgs = $args
$Module = 'gata-chat-onprem'
$Image = '738332019414.dkr.ecr.us-gov-west-1.amazonaws.com/gata/gata-chat-onprem'

# -pl builds the application, -am builds what it depends on (gata-core, gata-chat-core) first, from this checkout.
Write-Host "Building $Module with revision $BuildNumber..."
& mvn @MavenExtraArgs clean package -pl $Module -am "-Drevision=$BuildNumber" -DskipTests
if ($LASTEXITCODE -ne 0) {
    throw "Maven build failed with exit code $LASTEXITCODE"
}

# The Spring Boot jar; repackaging leaves the plain jar as *.jar.original, which this filter skips.
$JarFile = Get-ChildItem -Path "$Module/target" -Filter '*.jar' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch '(sources|javadoc)\.jar$' } |
        Select-Object -First 1

if (-not $JarFile) {
    Write-Error "Error: No JAR file found in $Module/target/!"
    exit 1
}

# Relative to the Docker build context (the repository root), with forward slashes for the Dockerfile.
$JarPath = "$Module/target/$($JarFile.Name)"
Write-Host "Found JAR: $($JarFile.FullName)"

Write-Host "Building Docker image..."
& docker build `
    --build-arg "JAR_FILE=$JarPath" `
    -t "${Image}:$BuildNumber" `
    -f "$Module/Dockerfile" .
if ($LASTEXITCODE -ne 0) {
    throw "Docker build failed with exit code $LASTEXITCODE"
}

Write-Host "Build successful! Image tagged as ${Image}:$BuildNumber"