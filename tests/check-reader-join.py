"""Simulate the production cleanup join sequence with an advancing reader lifetime."""
from pathlib import Path
import tempfile, subprocess

root = Path(__file__).resolve().parents[1]
main = (root/'app/src/main/java/com/fujimonitor/app/MainActivity.java').read_text(encoding='utf8')
assert main.count('final boolean wasRecording = recording || movieInFlight;') == 2
assert main.count('Native.stopFrameReader();') == 2
start = main.index('boolean readerAlive = rt != null;')
end = main.index('if (readerAlive) {',start)
body = '''class JoinCheck {
    static int time, aborts;
    static class Native { static void nativeAbort(){aborts++;} }
    static class Reader {
        int end;
        Reader(int ms){end=ms;}
        boolean isAlive(){return time++ < end;}
    }
    static void joinQuietly(Reader r,int ms){time+=ms;}
    static boolean join(Reader rt){
        time=aborts=0;
''' + main[start:end] + '''
        return readerAlive;
    }
    public static void main(String[] args){
        assert !join(null) && aborts==0;
        for(int end : new int[]{0,250,401,901,1800,2005})assert !join(new Reader(end)) && aborts==0 : end;
        assert !join(new Reader(2150)) && aborts==1;
        assert join(new Reader(99999)) && aborts==1;
        System.out.println("Reader cleanup: 9 join scenarios OK");
    }
}'''
with tempfile.TemporaryDirectory() as td:
    file = Path(td)/'JoinCheck.java'
    file.write_text(body,encoding='utf8')
    subprocess.run(['D:/AndroidDev/jdk17/bin/java.exe','-ea',file],check=True)
