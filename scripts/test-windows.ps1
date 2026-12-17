param([string]$PackageDirectory = '.tools/releases/Tyfi-0.5.4-windows-x64/Tyfi')
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
$App = Join-Path (Resolve-Path $PackageDirectory).Path 'Tyfi.exe'
$Data = Join-Path $env:TEMP ('Tyfi-test-'+[guid]::NewGuid())
New-Item -ItemType Directory -Force (Join-Path $Data 'secrets') | Out-Null
[IO.File]::WriteAllText((Join-Path $Data 'secrets/household_password'),('isolated-windows-test-'+[guid]::NewGuid()))
# Native renderer + real bundled database, never the user's AppData directory.
$Process = Start-Process -FilePath $App -ArgumentList @('--smoke-test',"--data=`"$Data`"") -PassThru
$null = $Process.Handle
if(-not $Process.WaitForExit(180000)){$Process.Kill();throw 'Windows smoke test timed out'}
if($Process.ExitCode -ne 0 -or -not (Test-Path (Join-Path $Data 'smoke-result.txt'))){throw 'Windows WebView2 smoke test failed'}
Write-Output 'Native Windows WebView2 and standalone database smoke test passed.'
