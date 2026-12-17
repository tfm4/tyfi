param([switch]$RequireInstaller)
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
$Assets = Join-Path (Get-Location) '.tools/windows-assets'
New-Item -ItemType Directory -Force $Assets | Out-Null
$Lock = Get-Content 'scripts/runtime-lock.json' -Raw | ConvertFrom-Json
function Get-LockedRuntime($Entry, $Destination) {
    if (-not (Test-Path -LiteralPath $Destination)) {
        Write-Output "Downloading $(Split-Path -Leaf $Destination)"
        $Staged = "$Destination.download"
        try {
            curl.exe --fail --location --retry 2 --connect-timeout 30 --silent --show-error --output $Staged $Entry.url
            if ($LASTEXITCODE -ne 0) { throw 'Runtime download failed' }
            if ((Get-FileHash -LiteralPath $Staged -Algorithm SHA256).Hash -ne $Entry.sha256) { throw 'Runtime checksum mismatch' }
            Move-Item -LiteralPath $Staged -Destination $Destination
        } finally {
            if (Test-Path -LiteralPath $Staged) { Remove-Item -LiteralPath $Staged }
        }
    } elseif ((Get-FileHash -LiteralPath $Destination -Algorithm SHA256).Hash -ne $Entry.sha256) {
        throw 'Cached runtime checksum mismatch'
    }
}
$JavaZip = Join-Path $Assets 'java.zip'
$PgZip = Join-Path $Assets 'postgres.zip'
Get-LockedRuntime $Lock.javaWindows $JavaZip
Get-LockedRuntime $Lock.postgresWindows $PgZip
Get-LockedRuntime $Lock.webviewWindows (Join-Path $Assets 'MicrosoftEdgeWebView2RuntimeInstallerX64.exe')
Add-Type -AssemblyName System.IO.Compression.FileSystem
function Expand-LockedRuntime($Archive, $Destination) {
    if (Test-Path -LiteralPath $Destination) { return }
    $Staged = "$Destination-$([guid]::NewGuid())"
    try {
        [IO.Compression.ZipFile]::ExtractToDirectory($Archive, $Staged)
        Move-Item -LiteralPath $Staged -Destination $Destination
    } finally {
        if (Test-Path -LiteralPath $Staged) { Remove-Item -LiteralPath $Staged -Recurse }
    }
}
Expand-LockedRuntime $JavaZip (Join-Path $Assets 'java')
Expand-LockedRuntime $PgZip (Join-Path $Assets 'postgres')
$Signature = Get-AuthenticodeSignature (Join-Path $Assets 'MicrosoftEdgeWebView2RuntimeInstallerX64.exe')
if($Signature.Status -ne 'Valid' -or $Signature.SignerCertificate.Subject -notmatch 'Microsoft Corporation') { throw 'Invalid Microsoft WebView2 signature' }
$env:TYFI_DOTNET = (Get-Command dotnet).Source
$env:TYFI_WINDOWS_ASSETS = $Assets
python scripts/package-windows.py
if($LASTEXITCODE -ne 0){throw 'Windows package build failed'}
$Compiler = (Get-Command ISCC.exe -ErrorAction SilentlyContinue).Source
if (!$Compiler) { $Compiler = Join-Path ${env:ProgramFiles(x86)} 'Inno Setup 6/ISCC.exe' }
if (Test-Path -LiteralPath $Compiler) {
    $Version = ([xml](Get-Content 'desktop/windows/Tyfi.csproj' -Raw)).Project.PropertyGroup.Version
    & $Compiler "/DAppVersion=$Version" 'desktop/windows/Tyfi.iss'
    if ($LASTEXITCODE -ne 0) { throw 'Installer build failed' }
} elseif ($RequireInstaller) {
    throw 'Install Inno Setup 6 to build the Windows installer'
}
