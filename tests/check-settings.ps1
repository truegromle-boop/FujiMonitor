$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$java = Join-Path $root 'app\src\main\java\com\fujimonitor\app\CameraSettings.java'
$test = Join-Path $PSScriptRoot 'CameraSettingsSelfTest.java'
$bin = 'D:\AndroidDev\jdk17\bin'
$out = Join-Path $env:TEMP ('opencode\fuji-settings-' + [Guid]::NewGuid())
New-Item -ItemType Directory -Path $out | Out-Null
try {
    & "$bin\javac.exe" --release 17 -encoding UTF-8 -Xlint:all -Werror -d $out $java $test
    if ($LASTEXITCODE) { throw 'Settings compilation failed' }
    & "$bin\java.exe" -ea -cp $out com.fujimonitor.app.CameraSettingsSelfTest
    if ($LASTEXITCODE) { throw 'Settings self-test failed' }
} finally {
    Remove-Item -LiteralPath $out -Recurse -Force
}
