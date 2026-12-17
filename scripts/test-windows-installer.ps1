param([string]$PreviousBackendJar)
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)

if ([Runtime.InteropServices.RuntimeInformation]::OSArchitecture -ne 'X64') {
    throw 'The installer validation requires native Windows x64'
}
$Version = ([xml](Get-Content 'desktop/windows/Tyfi.csproj' -Raw)).Project.PropertyGroup.Version
$Release = (Resolve-Path '.tools/releases').Path
$Payload = Join-Path $Release "Tyfi-$Version-windows-x64/Tyfi"
$Installer = Join-Path $Release "Tyfi-$Version-windows-x64-setup.exe"
$Compiler = (Get-Command ISCC.exe -ErrorAction SilentlyContinue).Source
if (!$Compiler) { $Compiler = Join-Path ${env:ProgramFiles(x86)} 'Inno Setup 6/ISCC.exe' }

$Fixture = Join-Path $env:TEMP ('Tyfi installer ' + [guid]::NewGuid())
$Installed = Join-Path $Fixture 'Installed Tyfi'
$Data = Join-Path $Fixture ('Household ' + [char]0x00FC)
$Secrets = Join-Path $Data 'secrets'
$Registry = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\{BFCC5327-55AC-42CC-9F31-3570178C95AB}_is1'
if (Test-Path -LiteralPath $Registry) { throw 'Use a disposable Windows user with no existing Tyfi installation' }
New-Item -ItemType Directory -Path $Secrets -Force | Out-Null
$Password = 'synthetic-installer-' + [guid]::NewGuid()
[IO.File]::WriteAllText((Join-Path $Secrets 'household_password'), $Password)
$Resources = Join-Path $Installed 'resources'
$Finance = Join-Path $Resources 'finance.jar'
$Address = Join-Path $Data 'runtime/address'

function Invoke-Installer($Path, $Arguments, [int]$ExpectedExit = 0) {
    $Process = Start-Process -FilePath $Path -ArgumentList $Arguments -PassThru
    $null = $Process.Handle
    if (!$Process.WaitForExit(300000)) { $Process.Kill(); throw 'Installer operation timed out' }
    if ($Process.ExitCode -ne $ExpectedExit) { throw "Installer operation exited $($Process.ExitCode), expected $ExpectedExit" }
}

function Check-Household([bool]$Seed, [bool]$PriorBackend) {
    $Java = Join-Path $Resources 'java/bin/java.exe'
    $Supervisor = Join-Path $Resources 'standalone.jar'
    $Classpath = "$Supervisor;$Classes"
    $Arguments = @('--add-modules', 'jdk.httpserver', '-cp', "`"$Classpath`"", 'local.household.desktop.RuntimeTest', "`"$Resources`"", "`"$Data`"", '--installer-fixture')
    $OutLog = Join-Path $Fixture 'runtime.stdout.log'
    $ErrLog = Join-Path $Fixture 'runtime.stderr.log'
    $Process = Start-Process -FilePath $Java -ArgumentList $Arguments -PassThru -NoNewWindow `
        -RedirectStandardOutput $OutLog -RedirectStandardError $ErrLog
    $null = $Process.Handle
    $Ready = $false
    try {
        $Deadline = (Get-Date).AddSeconds(120)
        while (!(Test-Path -LiteralPath $Address)) {
            if ($Process.HasExited -or (Get-Date) -ge $Deadline) { throw 'Installed backend did not become ready' }
            Start-Sleep -Milliseconds 500
        }
        $Ready = $true
        $Base = (Get-Content -LiteralPath $Address)[0]
        $Csrf = Invoke-RestMethod "$Base/api/csrf" -SessionVariable Session
        $Header = @{ $Csrf.headerName = $Csrf.token }
        Invoke-RestMethod "$Base/api/login" -Method Post -WebSession $Session -Headers $Header -Body @{
            username = 'household'; password = $Password
        } | Out-Null
        if ($Seed) {
            $Csrf = Invoke-RestMethod "$Base/api/csrf" -WebSession $Session
            $Body = @{
                name = 'Installer synthetic account'; institution = 'Installer synthetic institution'
                type = 'CHECKING'; currency = 'USD'; balance = '42.17'; included = $true
            }
            Invoke-RestMethod "$Base/api/accounts" -Method Post -WebSession $Session -Headers @{ $Csrf.headerName = $Csrf.token } `
                -ContentType 'application/json' -Body ($Body | ConvertTo-Json -Compress) | Out-Null
        }
        $Accounts = Invoke-RestMethod "$Base/api/accounts" -WebSession $Session
        if (@($Accounts).Count -ne 1 -or $Accounts[0].name -ne 'Installer synthetic account' -or [decimal]$Accounts[0].balance -ne 42.17) {
            throw 'The installed application did not preserve the synthetic account'
        }
        $HasCreditField = $null -ne $Accounts[0].PSObject.Properties['credit_balance']
        if ($HasCreditField -eq $PriorBackend) { throw 'Unexpected account schema for the installed payload' }
    } catch {
        foreach ($Log in @($OutLog, $ErrLog, (Join-Path $Data 'logs/initdb.log'), (Join-Path $Data 'logs/postgres.log'), (Join-Path $Data 'logs/backend.log'))) {
            if (Test-Path -LiteralPath $Log) { Get-Content -LiteralPath $Log -Tail 16 | Write-Output }
        }
        throw
    } finally {
        if (!$Process.HasExited -and (Test-Path -LiteralPath $Address)) {
            $Control = (Get-Content -LiteralPath $Address)[1]
            $Token = (Get-Content -LiteralPath (Join-Path $Secrets 'control_token') -Raw).Trim()
            Invoke-RestMethod "$Control/shutdown" -Method Post -Headers @{ 'X-Tyfi-Control' = $Token } | Out-Null
        }
        if (!$Process.WaitForExit(60000)) { $Process.Kill(); throw 'Installed runtime did not shut down' }
        if ($Ready -and ($Process.ExitCode -ne 0 -or (Test-Path (Join-Path $Data 'database/postmaster.pid')))) {
            throw 'Installed runtime left an unexpected shutdown state'
        }
    }
}

$PriorPayload = Join-Path $Fixture 'previous payload'
Copy-Item -LiteralPath $Payload -Destination $PriorPayload -Recurse
if ($PreviousBackendJar) {
    Copy-Item -LiteralPath (Resolve-Path $PreviousBackendJar) -Destination (Join-Path $PriorPayload 'resources/finance.jar') -Force
}
& $Compiler '/Qp' '/DAppVersion=0.4.0' '/DCompressionMethod=zip' "/DPayloadDirectory=$PriorPayload" "/O$Fixture" 'desktop/windows/Tyfi.iss'
if ($LASTEXITCODE -ne 0) { throw 'Previous installer fixture failed to build' }
$PreviousInstaller = Join-Path $Fixture 'Tyfi-0.4.0-windows-x64-setup.exe'
$Classes = Join-Path $Fixture 'test-classes'
New-Item -ItemType Directory -Path $Classes | Out-Null
javac --add-modules jdk.httpserver -cp (Join-Path $Payload 'resources/standalone.jar') `
    -d $Classes 'desktop/standalone/RuntimeTest.java'
if ($LASTEXITCODE -ne 0) { throw 'Installer fixture driver failed to compile' }
$Options = @('/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', '/SP-')
$UnsupportedDirectory = Join-Path $Fixture ('Program ' + [char]0x00FC)
Invoke-Installer $Installer ($Options + "/DIR=`"$UnsupportedDirectory`"") 7
if ((Test-Path -LiteralPath $Registry) -or (Test-Path -LiteralPath (Join-Path $UnsupportedDirectory 'Tyfi.exe'))) {
    throw 'The installer wrote program files or registration to an unsupported directory'
}
Write-Output 'Current installer rejected a non-ASCII program folder before writing the installation.'
Invoke-Installer $PreviousInstaller ($Options + "/DIR=`"$Installed`"")
if ((Get-ItemPropertyValue -LiteralPath $Registry -Name DisplayVersion) -ne '0.4.0') { throw 'Baseline installer did not register' }
Write-Output 'Previous per-user installer registered. Checking its first start.'
Check-Household $true ([bool]$PreviousBackendJar)
$ObsoleteLauncher = Join-Path $Installed 'Hearth.exe'
Copy-Item -LiteralPath (Join-Path $Installed 'Tyfi.exe') -Destination $ObsoleteLauncher
$RootKeyHash = (Get-FileHash -LiteralPath (Join-Path $Secrets 'token_key')).Hash
Write-Output 'Previous per-user installer created a working synthetic household.'

Invoke-Installer $Installer $Options
if ((Get-ItemPropertyValue -LiteralPath $Registry -Name DisplayVersion) -ne $Version) { throw 'Upgrade did not update the existing installation' }
if ((Get-FileHash -LiteralPath $Finance).Hash -ne (Get-FileHash -LiteralPath (Join-Path $Payload 'resources/finance.jar')).Hash) {
    throw 'Upgrade did not install the new backend payload'
}
if (Test-Path -LiteralPath $ObsoleteLauncher) { throw 'Upgrade left the previous preview launcher' }
Check-Household $false $false
& (Join-Path $PSScriptRoot 'test-windows.ps1') -PackageDirectory $Installed
Write-Output 'Upgraded installer preserved login and account data, and passed native WebView2 smoke.'

Invoke-Installer (Join-Path $Installed 'unins000.exe') $Options
if ((Test-Path -LiteralPath (Join-Path $Installed 'Tyfi.exe')) -or (Test-Path -LiteralPath $Registry)) {
    throw 'Uninstall left the installed program or its registration'
}
if ((Get-FileHash -LiteralPath (Join-Path $Secrets 'token_key')).Hash -ne $RootKeyHash -or !(Test-Path (Join-Path $Data 'database/PG_VERSION'))) {
    throw 'Uninstall modified or removed the household database or its token root key'
}
Write-Output 'Uninstall removed the program and preserved the household database and key.'
