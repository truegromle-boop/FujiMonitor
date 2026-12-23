"""Offline checks of the packaged APK, not just the CMake intermediate."""
from pathlib import Path
import os, re, subprocess, tempfile, zipfile

root = Path(__file__).resolve().parents[1]
sdk = Path('D:/AndroidDev/sdk')
tools = sdk / 'build-tools/35.0.0'
apk = root / 'autotest/build/outputs/apk/release/autotest-release.apk'
nm = sdk / 'ndk/27.0.12077973/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-nm.exe'
os.environ['JAVA_HOME'] = 'D:/AndroidDev/jdk17'

def require(condition, reason):
    if not condition:
        raise ValueError(reason)

def signer(path):
    info = subprocess.check_output([tools / 'apksigner.bat', 'verify', '--print-certs', path])
    result = re.findall(rb'certificate SHA-256 digest: ([0-9a-fA-F]{64})', info)
    require(len(result) == 1, 'Expected one signing certificate')
    return result[0]

require(signer(apk) == signer(root / 'dist/FujiAutoTest-v0.5.1.apk'), 'AutoTest update key mismatch')
badging = subprocess.check_output([tools / 'aapt2.exe', 'dump', 'badging', apk]).decode('utf-8')
require("name='com.fujimonitor.autotest' versionCode='9' versionName='0.5.2'" in badging, 'wrong package/version')
require("launchable-activity: name='com.fujimonitor.app.AutoTestActivity'" in badging, 'wrong launcher')
allowed = {'INTERNET', 'ACCESS_NETWORK_STATE'}
permissions = set(re.findall(r"uses-permission[^:]*: name='([^']+)'", badging))
require(permissions == {'android.permission.' + p for p in allowed}, 'unexpected permission')
with tempfile.TemporaryDirectory() as tmp, zipfile.ZipFile(apk) as archive:
    require(archive.testzip() is None, 'CRC failure')
    dex = archive.read('classes.dex')
    for marker in [b'AutoTestActivity;', b'CameraChecks;', b'CameraWifi;', b'CameraSettings;', b'SuiteRunner;', b'MovieSamples;', b'Fuji AutoTest 0.5.2', b'REC SET D17C', 'только AF-S'.encode('utf-8')]:
        require(marker in dex, str(marker))
    for forbidden in [b'galleryDelete', b'galleryDownload', b'PhoneRecorder;', b'MainActivity;', b'stepSetting', b'setSetting', b'focusPoint']:
        require(forbidden not in dex, str(forbidden))
    so = Path(tmp) / 'bridge.so'
    so.write_bytes(archive.read('lib/arm64-v8a/libfujimonitor.so'))
    symbols = subprocess.check_output([nm, '-D', '--defined-only', so]).decode().splitlines()
    methods = 'connect getCameraState getCameraName afReadPoint afMovePoint getRemoteVersion startLiveview cachedSettingsPayload readFrame getLastReadError galleryHandles galleryInfo galleryThumb nativeAbort disconnect testMovieStart testMovieStop testMovieRead testMovieFrame'
    methods += ' cancelMovieTest prepareMovieTest repeatSuite testMovieMove restoreAfterMovie'
    require(all(m.encode() in dex for m in methods.split()), 'missing Java bridge method')
    require({s.split()[-1] for s in symbols if s.strip()} == {'Java_com_fujimonitor_app_Native_'+m for m in methods.split()}, 'JNI export mismatch')
print('Fuji AutoTest: signature, package, launcher, permissions, DEX and 24 JNI exports OK')
