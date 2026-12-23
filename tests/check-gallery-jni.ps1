# Verify the C definitions against the actual javac-generated JNI prototypes.
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$cpp = Join-Path $root 'app\src\main\cpp'
$java = Join-Path $root 'app\src\main\java\com\fujimonitor\app\Native.java'
$ndk = 'D:\AndroidDev\sdk\ndk\27.0.12077973\toolchains\llvm\prebuilt\windows-x86_64'
$out = Join-Path $env:TEMP ('opencode\fuji-jni-' + [Guid]::NewGuid())
New-Item -ItemType Directory -Path $out -Force | Out-Null
& 'D:\AndroidDev\jdk17\bin\javac.exe' -encoding UTF-8 -h $out -d $out $java
if ($LASTEXITCODE) { throw 'javac failed' }
$header = Join-Path $out 'com_fujimonitor_app_Native.h'
$src = Join-Path $cpp 'native-lib.c'
foreach ($method in 'galleryHandles','galleryInfo','galleryThumb','galleryDownload','galleryDelete','cachedSettingsPayload') {
    $pattern = "Java_com_fujimonitor_app_Native_$method\s*\("
    foreach ($file in $header,$src) {
        if ([IO.File]::ReadAllText($file) -cnotmatch $pattern) { throw "Missing $method in $file" }
    }
}
& "$ndk\bin\clang.exe" --target=aarch64-linux-android26 "--sysroot=$ndk\sysroot" -std=gnu11 -fsyntax-only -include $header "-I$cpp\vendor\libpict\src" "-I$cpp\vendor\libfuji" $src
if ($LASTEXITCODE) { throw 'JNI verification failed' }
Write-Host 'JNI prototypes OK (arm64, Android 26)'
