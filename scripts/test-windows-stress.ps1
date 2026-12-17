param([string]$PackageDirectory = '.tools/releases/Tyfi-0.5.4-windows-x64/Tyfi')
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
$Package = (Resolve-Path $PackageDirectory).Path
$Resources = Join-Path $Package 'resources'
$Fixture = Join-Path $env:TEMP ('Tyfi isolated München '+[guid]::NewGuid())
$Classes = Join-Path $Fixture 'test-classes'
New-Item -ItemType Directory -Force $Classes | Out-Null
# A portable testing kit includes precompiled checks; source checkouts can compile them.
$Precompiled = Join-Path (Get-Location) 'test-tools/desktop-tests.jar'
if(Test-Path $Precompiled) {
    $Tests = $Precompiled
} else {
    javac --add-modules jdk.httpserver -cp (Join-Path $Resources 'standalone.jar') -d $Classes desktop/standalone/RuntimeTest.java desktop/standalone/StressTest.java
    if($LASTEXITCODE -ne 0) { throw 'Desktop test compilation failed' }
    $Tests = $Classes
}
$Classpath = (Join-Path $Resources 'standalone.jar')+';'+$Tests
foreach($Test in @('RuntimeTest','StressTest')) {
    & (Join-Path $Resources 'java/bin/java.exe') --add-modules jdk.httpserver -cp $Classpath ('local.household.desktop.'+$Test) $Resources (Join-Path $Fixture $Test)
    if($LASTEXITCODE -ne 0) { throw ($Test+' failed; synthetic fixture retained for inspection: '+$Fixture) }
}
Write-Output 'Windows bundled-runtime recovery and 50,000-record stress checks passed.'
