# Builds the netscan-toolkit project with the JDK 17 Gradle provisioned.
# Usage:  .\build.ps1                      (assembleDebug for every module)
#         .\build.ps1 :netcore:test        (any Gradle task(s))
#         $env:NETAPPS_LAN=1; .\build.ps1 :netcore:testDebugUnitTest   (also run live LAN tests)
$ErrorActionPreference = "Continue"
$env:JAVA_HOME = Join-Path $env:USERPROFILE ".gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
# The JDK needs a short temp folder for its internal Unix-domain sockets on Windows,
# otherwise Gradle fails with "Unable to establish loopback connection".
$uds = Join-Path $env:USERPROFILE ".gradle\uds"
New-Item -ItemType Directory -Force $uds | Out-Null
$env:JAVA_TOOL_OPTIONS = "-Djdk.net.unixdomain.tmpdir=$uds"
$env:TMP = $uds
$env:TEMP = $uds
$tasks = if ($args.Count -gt 0) { $args } else { @("assembleDebug") }
Push-Location $PSScriptRoot
try {
    cmd /c ".\gradlew.bat $($tasks -join ' ') 2>&1"
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
