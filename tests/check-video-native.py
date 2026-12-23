"""Run the autotest C bridge against fake sockets. Requires Python, NDK LLVM and Node.

python tests/check-video-native.py [path/to/llvm/bin]
No Android runtime, WebAssembly imports, network or camera. Builds in a temporary dir.
"""
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

root = Path(__file__).resolve().parents[1]
cpp = root / 'app/src/main/cpp'
lib = cpp / 'vendor/libpict/src'
llvm = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(
    'D:/AndroidDev/sdk/ndk/27.0.12077973/toolchains/llvm/prebuilt/windows-x86_64/bin')


def tool(name):
    path = shutil.which(str(llvm / name)) or shutil.which(name)
    if not path:
        raise SystemExit(f'Missing {name}: pass LLVM bin directory as argument')
    return path


def section(path, start, end=None):
    text = path.read_text(encoding='utf-8')
    begin = text.index(start)
    finish = text.index(end, begin) if end else len(text)
    line = text.count('\n', 0, begin) + 1
    return f'#line {line} "{path.name}"\n{text[begin:finish]}\n'


# Check the actual test-only export list, not just the entry points called by
# the shim. No generic setter, movie control or capture API is needed here.
exports = (root / 'autotest/readonly.map').read_text(encoding='utf-8')
allowed = set('''connect getCameraState getCameraName afReadPoint afMovePoint getRemoteVersion
                 startLiveview cachedSettingsPayload readFrame getLastReadError galleryHandles
                 galleryInfo galleryThumb nativeAbort disconnect testMovieStart testMovieStop
                 testMovieRead testMovieFrame testMovieMove restoreAfterMovie cancelMovieTest
                 prepareMovieTest repeatSuite'''.split())
symbols = exports.split('global:')[1].split('local:')[0].split()
if sorted(symbols) != sorted(f'Java_com_fujimonitor_app_Native_{name};' for name in allowed):
    raise ValueError('Unexpected AutoTest JNI export list')

# Leave real protocol, teardown and all test admission decisions intact. The
# shim replaces the OS, JNI table, connect/libfuji setup and unused hardware operations.
native = cpp / 'native-lib.c'
sources = [
    section(lib / 'libpict.h', 'struct PtpCommand {', '/// @brief Returns the return code'),
    section(lib / 'libpict.h', 'inline static int ptp_write_u16', 'inline static int ptp_read_u64'),
    section(lib / 'packet.c', 'int ptpusb_new_data_packet(', '// PTPIP: Get data start packet'),
    section(native, 'static void shutdown_rt(', 'static void reset_rt_state('),
    '#define Java_com_fujimonitor_app_Native_startLiveview monitor_start_liveview\n',
    section(native, 'JNIEXPORT jint JNICALL\nJava_com_fujimonitor_app_Native_startLiveview(', 'static jbyteArray read_pinned_frame('),
    '#undef Java_com_fujimonitor_app_Native_startLiveview\n',
    section(native, 'JNIEXPORT void JNICALL\nJava_com_fujimonitor_app_Native_nativeAbort(', 'JNIEXPORT jboolean JNICALL'),
    '#define Java_com_fujimonitor_app_Native_disconnect monitor_disconnect\n',
    section(native, 'JNIEXPORT void JNICALL\nJava_com_fujimonitor_app_Native_disconnect(', '// X-A5 wireless gallery.'),
    '#undef Java_com_fujimonitor_app_Native_disconnect\n',
    section(native, 'enum {\n\tGAL_SESSION', 'static void gallery_shutdown('),
    section(native, 'static int gallery_begin(', '// Like fuji_get_events'),
    section(root / 'autotest/af_bridge.c', 'static pthread_mutex_t lifecycle'),
]

test = root / 'tests/video-native.c'
scenario_enum = section(test, 'enum Scenario {', 'TOTAL').split('{', 1)[1]
names = re.findall(r'\b[A-Z][A-Z_0-9]*\b', scenario_enum)
runner = r'''
const fs = require('node:fs');
const mod = new WebAssembly.Module(fs.readFileSync(process.argv[1]));
if (WebAssembly.Module.imports(mod).length) throw Error('Unexpected host imports');
const count = new WebAssembly.Instance(mod).exports.scenarios();
const names = process.argv.slice(2);
if (count !== names.length) throw Error('Scenario names out of sync');
let failures = [];
for (let i = 0; i < count; ++i) {
    const test = new WebAssembly.Instance(mod).exports;
    const line = test.run(i);
    if (line) failures.push(`${names[i]}, video-native.c:${line}, commands=${test.sent()}`);
}
if (failures.length) throw Error(failures.join('\n'));
console.log(`Native suite: ${count} scenarios OK (real bridge, gallery I/O, startLiveview and shutdown_rt)`);
'''

with tempfile.TemporaryDirectory(prefix='video-native-') as folder:
    tmp = Path(folder)
    (tmp / 'extracted.h').write_text(''.join(sources), encoding='utf-8')
    obj, wasm = tmp / 'test.o', tmp / 'test.wasm'
    subprocess.run([tool('clang'), '--target=wasm32', '-std=c11', '-ffreestanding',
                    '-O2', '-Werror', '-I', tmp, '-c', test,
                    '-o', obj], check=True, timeout=30)
    subprocess.run([tool('wasm-ld'), '--no-entry', '--export=run', '--export=sent',
                    '--export=scenarios', obj, '-o', wasm], check=True, timeout=15)
    subprocess.run(['node', '-e', runner, wasm, *names], check=True, timeout=10)
