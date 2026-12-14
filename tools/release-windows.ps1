# Windows-only helper for a local, persistent Android signing identity.
# Use -Initialize only once for a brand new app. Back up the keystore and its password separately.
[CmdletBinding()]
param(
    [switch]$Initialize,
    [string[]]$GradleOptions = @()
)
$ErrorActionPreference = 'Stop'
if ($env:OS -ne 'Windows_NT') { throw 'Use the Gradle environment variables directly on macOS and Linux.' }
if (-not $env:JAVA_HOME) { throw 'Set JAVA_HOME to JDK 17 or 21.' }
$directory = Join-Path $env:USERPROFILE '.android\spillway'
$store = Join-Path $directory 'distribution.p12'
$passwordFile = Join-Path $directory 'password.dpapi'
$aliasName = 'spillway'
$tool = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
if ($Initialize) {
    if ((Test-Path -LiteralPath $store) -or (Test-Path -LiteralPath $passwordFile)) {
        throw 'A signing identity already exists. Refusing to replace it.'
    }
    [void](New-Item -ItemType Directory -Force -Path $directory)
    $bytes = New-Object byte[] 36
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    $secret = ConvertTo-SecureString ([Convert]::ToBase64String($bytes)) -AsPlainText -Force
    # Windows DPAPI binds the encrypted password to this user account on this computer.
    $secret | ConvertFrom-SecureString | Set-Content -LiteralPath $passwordFile -Encoding ascii -NoNewline
} else {
    if (-not (Test-Path -LiteralPath $store) -or -not (Test-Path -LiteralPath $passwordFile)) {
        throw 'Missing local identity. Restore the original signing key to keep existing installs updatable.'
    }
    $secret = Get-Content -Raw -LiteralPath $passwordFile | ConvertTo-SecureString
}

$previous = @{}
foreach ($name in @('SPILLWAY_KEYSTORE','SPILLWAY_KEY_ALIAS','SPILLWAY_STORE_PASSWORD','SPILLWAY_KEY_PASSWORD')) {
    $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}
Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    $env:SPILLWAY_KEYSTORE = $store
    $env:SPILLWAY_KEY_ALIAS = $aliasName
    $env:SPILLWAY_STORE_PASSWORD = [Net.NetworkCredential]::new('', $secret).Password
    $env:SPILLWAY_KEY_PASSWORD = $env:SPILLWAY_STORE_PASSWORD
    if ($Initialize) {
        & $tool -genkeypair -keystore $store -alias $aliasName -storetype PKCS12 -keyalg RSA -keysize 4096 -validity 12000 -dname 'CN=Spillway' -storepass:env SPILLWAY_STORE_PASSWORD
        if ($LASTEXITCODE -ne 0) { throw 'Could not create the keystore.' }
        Write-Output "Created $store. Back it up before publishing."
        return
    }
    & .\gradlew.bat --no-daemon --console=plain @GradleOptions :app:assembleRelease :app:bundleRelease
    if ($LASTEXITCODE -ne 0) { throw 'Release build failed.' }
} finally {
    Pop-Location
    foreach ($name in $previous.Keys) {
        [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process')
    }
    $secret.Dispose()
}
