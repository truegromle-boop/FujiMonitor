"""Offline verification of :app:assembleRelease output. Does not build or install."""
from pathlib import Path
import hashlib
import os
import re
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
APK = ROOT / 'app/build/outputs/apk/release/app-release.apk'
PREVIOUS = ROOT / 'dist/FujiMonitor-v0.3.2.apk'
SOURCE = ROOT / 'app/src/main/java/com/fujimonitor/app/Native.java'
SDK = Path('D:/AndroidDev/sdk')
TOOLS = SDK / 'build-tools/35.0.0'
READELF = SDK / 'ndk/27.0.12077973/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-readelf.exe'
PACKAGE = 'com.fujimonitor.app'
LIB = 'lib/arm64-v8a/libfujimonitor.so'
PREFIX = 'Java_com_fujimonitor_app_Native_'


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def output(*args):
    return subprocess.check_output(args, env=dict(os.environ, JAVA_HOME='D:/AndroidDev/jdk17')).decode('utf-8', 'replace')


def signer(path):
    info = output(TOOLS / 'apksigner.bat', 'verify', '--print-certs', path)
    certs = re.findall(r'^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})\r?$', info, re.M)
    require(len(certs) == 1, f'Expected one signing certificate: {path.name}')
    return certs[0].lower()


def check_manifest():
    info = output(TOOLS / 'aapt2.exe', 'dump', 'badging', APK)
    expected = f"package: name='{PACKAGE}' versionCode='15' versionName='0.3.3'"
    require(info.startswith(expected), 'Wrong package/version: ' + info.splitlines()[0])
    require('application-debuggable' not in info, 'Debuggable APK')
    launchers = re.findall(r"^launchable-activity: name='([^']+)'", info, re.M)
    require(launchers == [PACKAGE + '.MainActivity'], f'Wrong launcher: {launchers}')
    allowed = {'INTERNET', 'ACCESS_NETWORK_STATE', 'ACCESS_WIFI_STATE', 'CHANGE_WIFI_STATE', 'ACCESS_FINE_LOCATION'}
    permissions = set(re.findall(r"^uses-permission[^:\r\n]*: name='([^']+)'", info, re.M))
    diff = permissions ^ {'android.permission.' + name for name in allowed}
    require(not diff, f'Permission mismatch: {sorted(diff)}')
    require("native-code: 'arm64-v8a'" in info.splitlines(), 'Wrong ABI')


def java_methods():
    # Native.java uses simple, non-overloaded declarations. Compare DEX descriptors too.
    types = {'void': 'V', 'boolean': 'Z', 'byte': 'B', 'int': 'I', 'long': 'J', 'String': 'Ljava/lang/String;'}

    def descriptor(name):
        return '[' * name.count('[]') + types[name.replace('[]', '')]

    source = re.sub(r'/\*.*?\*/|//[^\n]*', '', SOURCE.read_text(encoding='utf-8'), flags=re.S)
    methods = {}
    for result, name, args in re.findall(r'static\s+native\s+([\w\[\]]+)\s+(\w+)\s*\(([^)]*)\)\s*;', source):
        params = ''.join(descriptor(arg.split()[0]) for arg in args.split(',') if arg.strip())
        methods[name] = f'({params})' + descriptor(result)
    require(methods and len(methods) == len(re.findall(r'\bnative\b', source)), 'Unsupported or overloaded Native.java declaration')
    return methods


def check_dex(archive, tmp, methods):
    classes = set()
    native = []
    for entry in archive.namelist():
        if not re.fullmatch(r'classes\d*\.dex', entry):
            continue
        # Windows dexdump cannot mmap compressed DEX directly from an APK.
        path = tmp / entry
        path.write_bytes(archive.read(entry))
        dump = output(TOOLS / 'dexdump.exe', path)
        classes.update(re.findall(r"Class descriptor\s*:\s*'([^']+)'", dump))
        native.extend(re.findall(r"\(in Lcom/fujimonitor/app/Native;\)\s+name\s*:\s*'([^']+)'"
                                 r"\s+type\s*:\s*'([^']+)'\s+access\s*:\s*0x\w+ \(STATIC NATIVE\)", dump))
    required = {f'Lcom/fujimonitor/app/{n};' for n in ('MainActivity', 'CameraSettings', 'MonitorControls', 'Native')}
    require(required <= classes, f'Missing DEX classes: {sorted(required - classes)}')
    forbidden = {'AutoTestActivity', 'CameraChecks', 'CameraWifi', 'MovieSamples', 'ReportHistory', 'SuiteRunner'}
    for cls in classes:
        require('autotest' not in cls.lower() and cls.rsplit('/', 1)[-1].split('$')[0].rstrip(';') not in forbidden,
                f'AutoTest class: {cls}')
    require(sorted(native) == sorted(methods.items()), f'Native.java/DEX mismatch: {set(native) ^ set(methods.items())}')


def check_library(data, tmp, methods):
    require(data[:6] == b'\x7fELF\x02\x01' and data[16:20] == b'\x03\x00\xb7\x00', 'Not an AArch64 shared object')
    path = tmp / 'bridge.so'
    path.write_bytes(data)
    exports = set()
    for line in output(READELF, '--dyn-syms', '--wide', path).splitlines():
        fields = line.split()
        if len(fields) < 8 or fields[3] != 'FUNC' or fields[4] not in ('GLOBAL', 'WEAK'):
            continue
        if fields[5] not in ('DEFAULT', 'PROTECTED') or not fields[6].isdigit():
            continue
        # Only an unversioned symbol or the default @@VERSION resolves by bare name.
        name = fields[7].split('@@')[0]
        if name.startswith('Java_') and '@' not in name:
            exports.add(name)
    expected = {PREFIX + name.replace('_', '_1') for name in methods}
    # 0.2.4 native-lib.c also exports three obsolete getters not declared in Java.
    legacy = {PREFIX + n for n in ('getIso', 'getAperture', 'getShutterSpeed')}
    missing, extra = expected - exports, exports - expected - legacy
    require(not missing and not extra, f'JNI missing={sorted(missing)}, unexpected={sorted(extra)}')
    if (exports - expected) & legacy:
        print('Legacy JNI exports:', ', '.join(sorted(exports - expected)))


def main():
    check_manifest()
    require(signer(APK) == signer(PREVIOUS), 'Fuji Monitor update key mismatch')
    subprocess.run([TOOLS / 'zipalign.exe', '-c', '-P', '16', '4', APK], check=True)
    methods = java_methods()
    with tempfile.TemporaryDirectory() as tmp, zipfile.ZipFile(APK) as archive:
        require(archive.testzip() is None, 'APK CRC failure')
        entries = archive.namelist()
        require(len(entries) == len(set(entries)), 'Duplicate ZIP entry')
        require([n for n in entries if n.endswith('.so')] == [LIB], 'Unexpected native libraries')
        require(not any('autotest' in n.lower() for n in entries), 'AutoTest file in APK')
        check_dex(archive, Path(tmp), methods)
        check_library(archive.read(LIB), Path(tmp), methods)
    print(f'Fuji Monitor 0.3.3 (15): OK, {len(methods)} JNI methods, {APK.stat().st_size} bytes, '
          f'SHA256={hashlib.sha256(APK.read_bytes()).hexdigest()}')


if __name__ == '__main__':
    main()
