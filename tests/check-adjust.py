"""Exercise the release JNI function, packet builders and bounded transport on synthetic sockets."""
from pathlib import Path
import subprocess, tempfile

root = Path(__file__).resolve().parents[1]
cpp = root / 'app/src/main/cpp'
lib = cpp / 'vendor/libpict/src'
native = cpp / 'native-lib.c'
bin_dir = Path('D:/AndroidDev/sdk/ndk/27.0.12077973/toolchains/llvm/prebuilt/windows-x86_64/bin')

def part(file, start, end=None):
    text = file.read_text(encoding='utf-8')
    i = text.index(start)
    return text[i:text.index(end, i) if end else len(text)] + '\n'

code = ''.join([
    part(root/'tests/video-native.c', '// Freestanding', '#include "extracted.h"'),
    part(lib/'libpict.h', 'struct PtpCommand {', '/// @brief Returns the return code'),
    part(lib/'libpict.h', 'inline static int ptp_write_u16', 'inline static int ptp_read_u64'),
    part(lib/'packet.c', 'int ptpusb_new_data_packet(', '// PTPIP: Get data start packet'),
    part(native, 'static int setting_session_precheck(', '// 0x902B GetPropertyDescriptors'),
    part(native, 'static atomic_int g_preview_token;', '// Vendor opcodes 0x9020'),
    part(native, 'JNIEXPORT void JNICALL\nJava_com_fujimonitor_app_Native_nativeAbort(', 'JNIEXPORT jboolean JNICALL'),
    part(native, 'enum {\n\tGAL_SESSION', 'static int gallery_set('),
    '''typedef int jsize;
    struct timespec {long tv_sec, tv_nsec;};
    #define clock_gettime(c,t) memset(t,0,sizeof(*(t)))
    static int cancel_lock;
    static int pthread_mutex_timedlock(int *m,struct timespec *t) {
        if(cancel_lock) JNI(newPreviewToken)(&env,NULL);
        return pthread_mutex_trylock(m);
    }
    ''',
    part(native,'// Called with g_op_lock and r->mutex held. No ptp_send retry'),
    (root/'tests/adjust-native.c').read_text(encoding='utf-8')])
with tempfile.TemporaryDirectory(prefix='preview-jni-') as directory:
    tmp = Path(directory)
    (tmp/'test.c').write_text(code, encoding='utf-8')
    subprocess.run([bin_dir/'clang.exe','--target=wasm32','-std=c11','-ffreestanding','-Werror','-O2',
                    '-c','test.c','-o','test.o'],cwd=tmp,check=True)
    subprocess.run([bin_dir/'wasm-ld.exe','--no-entry','--export=run','test.o','-o','test.wasm'],cwd=tmp,check=True)
    subprocess.run(['node','-e', '''const m=new WebAssembly.Module(require('fs').readFileSync('test.wasm'));
        for(let i=0;i<27;i++) { const line=new WebAssembly.Instance(m).exports.run(i);
        if(line)throw Error(`scenario ${i}, generated C line ${line}`); }
        console.log('Preview adjustments: 27 wire/guard scenarios OK');'''],cwd=tmp,timeout=10,check=True)
