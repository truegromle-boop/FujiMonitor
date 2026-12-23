param([Parameter(Mandatory)][string]$Version, [Parameter(Mandatory)][int]$Code,
      [Parameter(Mandatory)][string]$PreviousApk)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$apk = Join-Path $root 'app\build\outputs\apk\release\app-release.apk'
$tools = 'D:\AndroidDev\sdk\build-tools\35.0.0'
$env:JAVA_HOME = 'D:\AndroidDev\jdk17'
function Signer([string]$path) {
    $result = & "$tools\apksigner.bat" verify --print-certs $path
    if ($LASTEXITCODE) { throw "Signature verification failed: $path" }
    $line = @($result | Where-Object { $_ -match '^Signer #1 certificate SHA-256 digest: [a-fA-F0-9]{64}$' })
    if ($line.Count -ne 1) { throw 'Unexpected signer output' }
    return $line[0]
}
$badging = & "$tools\aapt2.exe" dump badging $apk
if ($LASTEXITCODE -or !$badging[0].Contains("name='com.fujimonitor.app' versionCode='$Code' versionName='$Version'")) { throw 'Wrong package/version' }
if ((Signer $apk) -ne (Signer $PreviousApk)) { throw 'Signing key changed' }
@'
from sys import argv
from zipfile import ZipFile
with ZipFile(argv[1]) as apk:
    if apk.testzip(): raise ValueError('APK CRC')
    so = apk.read('lib/arm64-v8a/libfujimonitor.so')
    dex = apk.read('classes.dex')
    for name in ('galleryHandles','galleryInfo','galleryThumb','galleryDownload','galleryDelete','cachedSettingsPayload'):
        if ('Java_com_fujimonitor_app_Native_'+name).encode() not in so or name.encode() not in dex:
            raise ValueError(name)
    for marker in ('CameraGallery;', 'GalleryCopy;', 'logDiagnostics', 'settings 0x902B='):
        if marker.encode() not in dex: raise ValueError(marker)
'@ | python - $apk
if ($LASTEXITCODE) { throw 'APK contents verification failed' }
Write-Host "Release $Version ($Code) verified, bytes=$((Get-Item $apk).Length) SHA256=$((Get-FileHash $apk).Hash)"
