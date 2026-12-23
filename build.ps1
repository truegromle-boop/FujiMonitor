# Builds the debug APK and copies it to dist\.
# Requires JDK 17 + Android SDK at D:\AndroidDev (see README.md).
$ErrorActionPreference = 'Stop'
$env:JAVA_HOME = 'D:\AndroidDev\jdk17'
$env:ANDROID_HOME = 'D:\AndroidDev\sdk'
$env:ANDROID_SDK_ROOT = 'D:\AndroidDev\sdk'
$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $proj
& 'D:\AndroidDev\gradle-8.9\bin\gradle.bat' --no-daemon :app:assembleDebug
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
New-Item -ItemType Directory -Force -Path "$proj\dist" | Out-Null
$version = (Get-Content "$proj\app\build\outputs\apk\debug\output-metadata.json" -Raw | ConvertFrom-Json).elements[0].versionName
if ($version -notmatch '^\d+\.\d+\.\d+$') { throw 'Unexpected APK version' }
$dest = "$proj\dist\FujiMonitor-v$version-debug.apk"
Copy-Item "$proj\app\build\outputs\apk\debug\app-debug.apk" $dest -Force
Write-Host "APK: $dest"
