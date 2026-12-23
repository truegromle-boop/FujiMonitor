$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$src = Join-Path $root 'app\src\main\java\com\fujimonitor\app'
$settings = Join-Path $src 'CameraSettings.java'
$controls = Join-Path $src 'MonitorControls.java'
$test = Join-Path $PSScriptRoot 'MonitorControlsTest.java'
$bin = 'D:\AndroidDev\jdk17\bin'
$out = Join-Path $env:TEMP ('opencode\fuji-controls-' + [Guid]::NewGuid())
New-Item -ItemType Directory -Path $out | Out-Null
try {
    & "$bin\javac.exe" --release 17 -encoding UTF-8 -Xlint:all -Werror -d $out $settings $controls $test
    if ($LASTEXITCODE) { throw 'Controls compilation failed' }
    & "$bin\java.exe" -ea -cp $out com.fujimonitor.app.MonitorControlsTest
    if ($LASTEXITCODE) { throw 'Controls self-test failed' }
} finally {
    Remove-Item -LiteralPath $out -Recurse -Force
}
