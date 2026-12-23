"""Run the release monitor reader on simulated video input, without Android or sockets.

python tests/check-monitor-reader.py [path/to/llvm/bin]
"""
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

root = Path(__file__).resolve().parents[1]
cpp = root / 'app/src/main/cpp'
test = root / 'tests/monitor-reader.c'
llvm = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(
    'D:/AndroidDev/sdk/ndk/27.0.12077973/toolchains/llvm/prebuilt/windows-x86_64/bin')


def tool(name):
    path = shutil.which(str(llvm / name)) or shutil.which(name)
    if not path:
        raise SystemExit(f'Missing {name}: pass LLVM bin directory as argument')
    return path


def section(path, start, end):
    text = path.read_text(encoding='utf-8')
    begin = text.find(start)
    finish = text.find(end, begin)
    if begin < 0 or finish < 0:
        raise SystemExit(f'{path.name}: missing section {start} ... {end}')
    line = text.count('\n', 0, begin) + 1
    return f'#line {line} "{path.name}"\n{text[begin:finish]}\n'


header = section(cpp / 'vendor/libpict/src/libpict.h', 'inline static int ptp_read_u32',
                 'inline static int ptp_read_u64')
reader = section(cpp / 'native-lib.c', '// Monitor-only video reader',
                 '// End monitor-only video reader')
names = re.findall(r'\b[A-Z][A-Z_0-9]*\b', section(test, 'enum Scenario {', 'TOTAL').split('{')[1])
runner = r'''
const mod = new WebAssembly.Module(require('node:fs').readFileSync(process.argv[1]));
if (WebAssembly.Module.imports(mod).length) throw Error('Unexpected host imports');
const names = process.argv.slice(2);
if (new WebAssembly.Instance(mod).exports.scenarios() !== names.length) throw Error('Scenario count');
const failures = [];
for (const [i, name] of names.entries()) {
    const test = new WebAssembly.Instance(mod).exports;
    const line = test.run(i);
    if (line) failures.push(`${name}: monitor-reader.c:${line}`);
}
if (failures.length) throw Error(failures.join('\n'));
console.log(`Monitor reader: ${names.length} scenarios OK`);
'''

with tempfile.TemporaryDirectory(prefix='monitor-reader-') as folder:
    tmp = Path(folder)
    (tmp / 'extracted.h').write_text(header + reader, encoding='utf-8')
    obj, wasm = tmp / 'test.o', tmp / 'test.wasm'
    subprocess.run([tool('clang'), '--target=wasm32', '-std=c11', '-ffreestanding', '-O2',
                    '-Werror', '-I', tmp, '-c', test, '-o', obj], check=True, timeout=30)
    subprocess.run([tool('wasm-ld'), '--no-entry', '--export=run', '--export=scenarios',
                    '-z', 'stack-size=1048576', obj, '-o', wasm], check=True, timeout=15)
    subprocess.run(['node', '-e', runner, wasm, *names], check=True, timeout=10)
