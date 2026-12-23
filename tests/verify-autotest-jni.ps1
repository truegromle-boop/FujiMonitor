$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$jdk = 'D:\AndroidDev\jdk17\bin'
$sdk = 'D:\AndroidDev\sdk'
$ndk = "$sdk\ndk\27.0.12077973\toolchains\llvm\prebuilt\windows-x86_64"
$out = Join-Path $env:TEMP ('opencode\fuji-autotest-jni-' + [Guid]::NewGuid())
$sources = Get-ChildItem "$root\autotest\src\main\java\com\fujimonitor\app" -Filter '*.java' -File
$cpp = "$root\app\src\main\cpp"
New-Item -Type Directory -Path $out | Out-Null
try {
    & "$jdk\javac.exe" -encoding UTF-8 -cp "$sdk\platforms\android-35\android.jar" -d $out -h $out $sources.FullName "$root\app\src\main\java\com\fujimonitor\app\CameraSettings.java"
    if ($LASTEXITCODE) { throw 'javac failed' }
    $header = "$out\com_fujimonitor_app_Native.h"
    $api = [regex]::Matches([IO.File]::ReadAllText($header),'Java_com_fujimonitor_app_Native_\w+') | ForEach-Object Value
    $exports = [regex]::Matches([IO.File]::ReadAllText("$root\autotest\readonly.map"),'Java_com_fujimonitor_app_Native_\w+') | ForEach-Object Value
    if (!$api -or !$exports -or (Compare-Object -CaseSensitive $api $exports)) { throw 'JNI export map does not match Java' }
    & "$ndk\bin\clang.exe" --target=aarch64-linux-android26 "--sysroot=$ndk\sysroot" -std=gnu11 -fsyntax-only -include $header "-I$cpp\vendor\libpict\src" "-I$cpp\vendor\libfuji" "$root\autotest\af_bridge.c"
    if ($LASTEXITCODE) { throw 'Clang verification failed' }
    Write-Host "AutoTest: $($api.Count) JNI signatures checked"
} finally {
    Remove-Item -LiteralPath $out -Recurse -Force
}
