# Installs the network apps on the watch or the phone over adb.
# Usage:  .\install.ps1                  (watch: picks the connected device that reports itself as a watch)
#         .\install.ps1 -Device phone    (phone: picks the connected device that isn't a watch)
#         .\install.ps1 -Device wear -Apps lanfinder,portprobe
#         .\install.ps1 -Serial 192.168.1.50:41234
# -g grants the runtime permissions (location for AirScan/LinkMeter) at install time.
param(
    [ValidateSet("wear", "phone")][string]$Device = "wear",
    [string]$Serial = "",
    [string[]]$Apps = @("airscan", "linkmeter", "lanfinder", "portprobe", "nethealth", "speedcheck")
)
$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
if (-not $Serial) {
    $devices = & $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\tdevice$" } | ForEach-Object { ($_ -split "\t")[0] }
    foreach ($d in $devices) {
        $chars = & $adb -s $d shell getprop ro.build.characteristics
        $isWatch = "$chars" -match "watch"
        if (($Device -eq "wear") -eq $isWatch) { $Serial = $d; break }
    }
    if (-not $Serial) {
        Write-Host "No $Device device found by adb. Connect it (USB, or 'adb connect <ip>:<port>' for the watch) and retry."
        exit 1
    }
}
Write-Host "Installing the $Device build on $Serial"
$wearOnly = @("speedcheck")
foreach ($a in $Apps) {
    if ($Device -eq "phone" -and $wearOnly -contains $a) { continue }
    $apk = Join-Path $PSScriptRoot "$a\build\outputs\apk\$Device\debug\$a-$Device-debug.apk"
    if (-not (Test-Path $apk)) { Write-Warning "Missing $apk (run .\build.ps1 first)"; continue }
    Write-Host "  $a"
    & $adb -s $Serial install -r -g $apk
}
