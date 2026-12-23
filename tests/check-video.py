"""Exercise the real REC loop and sampler on the host, without Android or a camera."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
jdk = Path('D:/AndroidDev/jdk17/bin')
src = root / 'autotest/src/main/java/com/fujimonitor/app'
bridge = r'''package com.fujimonitor.app;
import java.util.*;
import android.graphics.Bitmap;
import android.os.SystemClock;
import static com.fujimonitor.app.Case.*;

enum Case {
    OK, CONNECT_FAIL, MODEL, AF_FAIL, PREPARE_FAIL, WARMUP_FAIL, CANCEL_PREVIEW,
    CANCEL_ARM, STALE_ARM, START_TIMEOUT, START_TID, CANCEL_START,
    FRAME_ERROR, CANCEL_FRAME, FRAME_TIMEOUT, STUCK, POLLS_ONLY, CANCEL_POLL,
    INITIAL_SILENCE, INITIAL_BURST, LATE_START, LATE_GAP, TOO_FEW_SAMPLES, MAX_JPEG,
    DELAYED_JPEG, DELAYED_ERROR, CANCEL_WAIT,
    SHORT_LENGTH, EXCESS_LENGTH, EXCESS_AFTER_MOVE, FRESH_LIMIT,
    EMPTY, AF_C, MISSING_AF, UNKNOWN_AF, WRONG_POINT, BAD_D245, BUSY, READ_REJECTED, READ_TIMEOUT,
    READ_TID, CANCEL_READ, STALE_READ, MOVE_REJECTED, MOVE_TIMEOUT, MOVE_TID,
    CANCEL_MOVE, POST_ERROR, POST_STALL, CANCEL_POST, POST_TID, CANCEL_SECOND_READ,
    WRONG_TARGET, STOP_FAIL, STOP_TIMEOUT, CANCEL_STOP, CANCEL_AFTER_STOP,
    LOST_PREVIEW, ALREADY_ORIGINAL, RESTORE_FAIL, LOST_AFTER_RESTORE, WRONG_RETURN,
    RETURN_ERROR, LONG_IDLE, REPEAT, POST_REJECTED, POST_EMPTY, AFTER_MOVE_BUSY
}

class CameraChecks {
    static class Stop extends RuntimeException {}
    int warnings,originalPoint;
    CameraChecks(java.util.function.Consumer<String> l, Runnable g, java.util.function.IntConsumer b){}
    void inspectGallery(){assert Native.state==11;Native.galleries++;}
    void inspectMonitor(){
        assert Native.state==6;Native.ops+="A";
        if(Native.mode==AF_FAIL)throw new Stop();
        originalPoint=Native.ORIGINAL;
    }
    static Bitmap decodeBounded(byte[] data,int length){
        assert Native.rec && length==(Native.mode==MAX_JPEG ? 1048576 : 4);
        assert data.length>=length && data[0]==-1 && data[1]==-40;
        assert data[length-2]==-1 && data[length-1]==-39;
        if(!Native.moved && Native.mode==TOO_FEW_SAMPLES && Native.before>=2)return null;
        if(Native.moved)Native.after++;else Native.before++;
        return new Bitmap();
    }
    static double contrast(Bitmap b,int cx,int[] p){return cx==160 ? 127.5 : 0;}
}

class Native {
    static final int ORIGINAL=0x10090503,TARGET=0x10090A04;
    static String ops;
    static Case mode;
    static SuiteRunner owner;
    static int state,galleries,passes,preview,before,after,reads,frameCalls;
    static long idleStart,recStart,steadySince,lastFrame,readAt,moveAt;
    static boolean inhibited,moved,restored;
    static volatile boolean abortSeen,rec;
    static int connect(String c,long h){ops+="C";state=11;return mode==CONNECT_FAIL?-1:0;}
    static int startLiveview(){state=6;ops+="V";return 0;}
    static String getCameraName(){return mode==MODEL?"other":"X-A5";}
    static int getRemoteVersion(){return 0x20003;}
    static int getCameraState(){return state;}
    static byte[] cachedSettingsPayload(int c){return null;}
    static void nativeAbort(){assert !rec || mode==STUCK || mode==FRAME_TIMEOUT;abortSeen=true;}
    static void cancelMovieTest(){inhibited=true;}
    static void disconnect(){assert !rec;ops+="D";}
    static int repeatSuite(){
        assert mode==REPEAT && passes==1 && !rec && restored;
        ops+="Q";return 0;
    }
    static int prepareMovieTest(){
        assert !rec && ops.endsWith("A");ops+="P";
        preview=before=after=reads=0;moved=restored=false;
        return mode==PREPARE_FAIL?-4200:0;
    }
    static byte[] readFrame(int t){
        assert !rec;SystemClock.now+=100;
        if(mode==LONG_IDLE && owner.ready() && SystemClock.now-idleStart>121000)owner.cancel();
        if(mode==CANCEL_PREVIEW || (mode==CANCEL_AFTER_STOP && ops.endsWith("T")))owner.cancel();
        if(mode==WARMUP_FAIL || (mode==LOST_PREVIEW && ops.endsWith("T"))
                || (mode==LOST_AFTER_RESTORE && restored))return null;
        preview++;return new byte[]{-1,-40,-1,-39};
    }
    static int getLastReadError(){return 0;}
    static int testMovieStart(){
        assert !rec && !inhibited && ops.endsWith("P") && preview>=5;
        ops+="S";
        if(mode==START_TIMEOUT)return -4106;
        if(mode==START_TID)return -4102;
        rec=true;recStart=SystemClock.now;steadySince=lastFrame=-1;frameCalls=0;
        if(mode==CANCEL_START)owner.cancel();
        return 0;
    }
    static int testMovieFrame(byte[] jpeg){
        assert rec && !inhibited && (reads==0 || (reads==1 && moved));
        frameCalls++;
        if((mode==DELAYED_JPEG || mode==DELAYED_ERROR || mode==CANCEL_WAIT) && frameCalls<=4){
            // Three buffered JPEGs at 3, 6, 10 ms, then one blocking call (no empty polls).
            if(frameCalls<=3)SystemClock.now+=frameCalls==3 ? 4 : 3;
            else if(mode==DELAYED_ERROR){SystemClock.now+=2300;return -4106;}
            else {
                SystemClock.now+=900;
                if(mode==CANCEL_WAIT)owner.cancel();
                SystemClock.now+=950; // Even a complete JPEG arriving after cancel must not admit work.
            }
        }else SystemClock.now+=50;
        long elapsed=SystemClock.now-recStart;
        if(mode==INITIAL_SILENCE && elapsed<=1500)return 0;
        if(mode==INITIAL_BURST && elapsed>200 && elapsed<=1600)return 0;
        if(mode==LATE_START && elapsed<=3150)return 0;
        if(mode==LATE_GAP && elapsed>1500 && elapsed<=2350)return 0;
        if(mode==FRAME_ERROR)return -5;
        if(mode==SHORT_LENGTH)return 3;
        if(mode==EXCESS_LENGTH || (mode==EXCESS_AFTER_MOVE && moved))return jpeg.length+1;
        if(mode==CANCEL_FRAME)owner.cancel();
        if(mode==FRAME_TIMEOUT || mode==STUCK)SystemClock.now+=60000;
        if(mode==STUCK){
            for(int i=0;i<100 && !abortSeen;i++)try{Thread.sleep(10);}catch(InterruptedException e){throw new AssertionError(e);}
            assert abortSeen;return -5;
        }
        if(mode==POLLS_ONLY)return 0;
        if(mode==CANCEL_POLL){if(elapsed==500)owner.cancel();return 0;}
        if(moved && SystemClock.now-moveAt>=500){
            if(mode==POST_ERROR)return -5;
            if(mode==POST_STALL)return 0;
            if(mode==CANCEL_POST)owner.cancel();
        }
        if(lastFrame<0 || elapsed-lastFrame>750)steadySince=elapsed;
        lastFrame=elapsed;
        int n=mode==MAX_JPEG ? 1048576 : 4;
        assert jpeg.length>=n;
        jpeg[0]=-1;jpeg[1]=-40;jpeg[n-2]=-1;jpeg[n-1]=-39;
        return n;
    }
    static int testMovieRead(int[] out){
        assert rec && !inhibited && out.length>=7;
        long elapsed=SystemClock.now-recStart;
        assert elapsed-lastFrame<=400;
        ops+="R";
        if(++reads==1){
            assert !moved && elapsed>=2600 && elapsed<=4800 : mode+": REC ms="+elapsed;
            assert steadySince>=0 && lastFrame-steadySince>=1500 && before>=3 : mode;
            if(mode==DELAYED_JPEG)assert steadySince==1860 && elapsed>=3360 : elapsed;
            if(mode==EMPTY){Arrays.fill(out,-1);return 0;}
            if(mode==READ_REJECTED)return 0x2019;
            if(mode==READ_TID)return -4102;
            if(mode==READ_TIMEOUT)return -4106;
            if(mode==CANCEL_READ)owner.cancel();
            readAt=SystemClock.now;
            // The full command round trip counts against the 400 ms freshness budget.
            if(mode==STALE_READ)SystemClock.now+=401;
            if(mode==FRESH_LIMIT)SystemClock.now+=400;
        }else{
            assert reads==2 && moved && after>=3;
            long duration=SystemClock.now-moveAt;
            assert duration>=3400 && duration<=4000 : mode+": after SET ms="+duration;
            if(mode==POST_TID)return -4102;
            if(mode==POST_REJECTED)return 0x2019;
            if(mode==POST_EMPTY){Arrays.fill(out,-1);return 0;}
            if(mode==CANCEL_SECOND_READ)owner.cancel();
        }
        int[] values={18,0x8001,moved?TARGET:ORIGINAL,2,0,-1,-1};
        if(mode==AF_C)values[1]=0x8002;
        if(mode==MISSING_AF)values[1]=-1;
        if(mode==UNKNOWN_AF)values[1]=0x18001;
        if(mode==WRONG_POINT)values[2]=0x10090403;
        if(mode==BAD_D245)values[3]=1;
        if(mode==BUSY)values[4]=1;
        if(mode==AFTER_MOVE_BUSY && moved)values[4]=1;
        if(mode==WRONG_TARGET && moved)values[2]=ORIGINAL;
        System.arraycopy(values,0,out,0,7);return 0;
    }
    static int testMovieMove(){
        assert rec && !inhibited && reads==1 && !moved;
        assert SystemClock.now-readAt<=400 : "stale REC response";
        ops+="M";
        if(mode==MOVE_REJECTED)return -0x2019;
        if(mode==MOVE_TIMEOUT)return -4106;
        if(mode==MOVE_TID)return -4102;
        moved=true;moveAt=SystemClock.now;
        if(mode==CANCEL_MOVE)owner.cancel();
        return 0;
    }
    static int testMovieStop(){
        assert rec || mode==START_TIMEOUT || mode==START_TID;
        if(mode==CANCEL_POLL)assert inhibited && SystemClock.now-recStart==500;
        if(mode==DELAYED_ERROR || mode==CANCEL_WAIT){
            assert frameCalls==4 && reads==0 && !moved;
            assert SystemClock.now-recStart==(mode==DELAYED_ERROR ? 2310 : 1860);
            if(mode==CANCEL_WAIT)assert inhibited;
        }
        if(mode==LATE_START || mode==LATE_GAP){
            long duration=SystemClock.now-recStart;
            assert duration>=(mode==LATE_START?3000:2250) && duration<=4800 : duration;
        }
        if(mode==CANCEL_STOP)owner.cancel();
        rec=false;ops+="T";preview=0;
        if(mode==STOP_TIMEOUT)return -4106;
        if(mode==STOP_FAIL)return 0x2019;
        // A poisoned transport allows the Java STOP attempt but no further commands.
        return switch(mode){
            case START_TID, START_TIMEOUT, READ_TID, READ_TIMEOUT, MOVE_TID, MOVE_TIMEOUT, POST_TID, STUCK -> -4100;
            default -> 0;
        };
    }
    static int restoreAfterMovie(){
        assert !rec && !inhibited && moved && !restored && ops.endsWith("T") && preview>=5;
        ops+="B";preview=0;
        if(mode==RESTORE_FAIL)return -4102;
        restored=true;return mode==ALREADY_ORIGINAL || mode==WRONG_TARGET ? 0 : 1;
    }
    static int afReadPoint(){
        assert !rec && restored && ops.endsWith("B") && preview>=5;ops+="F";
        return mode==RETURN_ERROR ? -4106 : mode==WRONG_RETURN ? TARGET : ORIGINAL;
    }
}

public class VideoTest {
    // A: monitor/AF verified; P: prepare; S/R/M/T: start/read/move/stop;
    // B/F: restore and verify; Y: ready; Q: repeat. Each path ends in disconnect.
    static final String FULL="CVAPSRMRTBFY";
    static EnumSet<Case> exercised=EnumSet.noneOf(Case.class);
    static void run(String expected,Case... cases){
        for(Case mode:cases){
            assert exercised.add(mode);
            Native.mode=mode;Native.ops="";Native.rec=Native.abortSeen=Native.inhibited=false;
            Native.galleries=Native.passes=0;SystemClock.now=0;
            List<String> lines=new ArrayList<>();
            Native.owner=new SuiteRunner(12,line->{
                lines.add(line);
                if(mode==CANCEL_ARM && ReportHistory.checkpoint(line))Native.owner.cancel();
                if(mode==STALE_ARM && ReportHistory.checkpoint(line))SystemClock.now+=600;
            },()->{
                SuiteRunner v=Native.owner;
                assert v.ready() && Native.ops.endsWith("F");Native.ops+="Y";Native.passes++;
                if(mode==LONG_IDLE){Native.idleStart=SystemClock.now;return;}
                if(mode==REPEAT && Native.passes==1){assert v.repeat();assert !v.repeat();return;}
                v.cancel();
            });
            assert !Native.owner.repeat();Native.owner.run();
            String report=String.join("\n",lines);
            assert Native.ops.equals(expected+"D") : mode+":"+Native.ops+" expected "+expected+"D\n"+report;
            assert !Native.owner.ready() && !Native.owner.repeat();
            assert Native.galleries==(mode==CONNECT_FAIL || mode==MODEL ? 0 : 1);
            if(mode==LONG_IDLE)assert SystemClock.now-Native.idleStart>121000;
            if(mode==CANCEL_ARM || mode==STALE_ARM)assert report.contains(ReportHistory.SKIP);
            if(mode==DELAYED_JPEG){
                assert report.contains("пауза max=1850 мс, чтение max=1850 мс, пустых=0") : report;
                assert report.contains("сбросов=1, до паузы=3,") : report;
                // The baseline must drop the burst's 0 ms bucket and retain the delayed JPEG.
                String baseline=lines.stream().filter(s->s.startsWith("До SET от START:")).findFirst().orElseThrow();
                assert baseline.contains("интервалы по 500 мс: 1500:") : baseline;
            }
            if(mode==DELAYED_ERROR)assert report.contains("чтение max=2300 мс, пустых=0, последнее чтение=-4106") : report;
            if(mode==STOP_FAIL || mode==STOP_TIMEOUT || mode==STUCK || mode==START_TID)
                assert ReportHistory.danger(report,false) : report;
            if(Native.passes>0)assert !ReportHistory.danger(report,false) : report;
        }
    }
    public static void main(String[] args){
        run(FULL,OK,INITIAL_SILENCE,INITIAL_BURST,MAX_JPEG,FRESH_LIMIT,ALREADY_ORIGINAL,LONG_IDLE,AFTER_MOVE_BUSY);
        run(FULL,DELAYED_JPEG);
        run("CVAPST",DELAYED_ERROR,CANCEL_WAIT);
        run(FULL+"QAPSRMRTBFY",REPEAT);
        run("C",CONNECT_FAIL,MODEL);
        run("CVA",AF_FAIL);
        run("CVAP",PREPARE_FAIL,WARMUP_FAIL,CANCEL_PREVIEW,CANCEL_ARM,STALE_ARM);
        run("CVAPST",START_TIMEOUT,START_TID,CANCEL_START,FRAME_ERROR,CANCEL_FRAME,FRAME_TIMEOUT,
            STUCK,POLLS_ONLY,CANCEL_POLL,LATE_START,LATE_GAP,TOO_FEW_SAMPLES,SHORT_LENGTH,EXCESS_LENGTH);
        run("CVAPSRT",EMPTY,AF_C,MISSING_AF,UNKNOWN_AF,WRONG_POINT,BAD_D245,BUSY,READ_REJECTED,READ_TIMEOUT,
            READ_TID,CANCEL_READ,STALE_READ);
        run("CVAPSRMT",MOVE_REJECTED,MOVE_TIMEOUT,MOVE_TID,CANCEL_MOVE,POST_ERROR,CANCEL_POST,EXCESS_AFTER_MOVE);
        run("CVAPSRMTBF",POST_STALL);
        run("CVAPSRMRT",POST_TID,CANCEL_SECOND_READ,STOP_FAIL,STOP_TIMEOUT,CANCEL_STOP,CANCEL_AFTER_STOP,LOST_PREVIEW);
        run("CVAPSRMRTB",RESTORE_FAIL,LOST_AFTER_RESTORE);
        run("CVAPSRMRTBF",WRONG_TARGET,WRONG_RETURN,RETURN_ERROR,POST_REJECTED,POST_EMPTY);
        assert exercised.size()==Case.values().length;
        System.out.println("SuiteRunner REC + MovieSamples: "+exercised.size()+" scenarios OK");
    }
}'''
clock = '''package android.os;
public class SystemClock {
    public static volatile long now;
    public static long elapsedRealtime(){return now;}
}'''
bitmap = '''package android.graphics; public class Bitmap {
    public int getWidth(){return 640;} public int getHeight(){return 480;} public void recycle(){}
}'''
with tempfile.TemporaryDirectory() as folder:
    dst = Path(folder)
    for name, text in [('VideoTest', bridge), ('SystemClock', clock), ('Bitmap', bitmap)]:
        (dst / (name + '.java')).write_text(text, encoding='utf-8')
    subprocess.run([jdk/'javac.exe', '-encoding', 'UTF-8', '-d', dst, src/'SuiteRunner.java',
                    src/'ReportHistory.java', src/'MovieSamples.java', *dst.glob('*.java')], check=True)
    subprocess.run([jdk/'java.exe', '-ea', '-cp', dst, 'com.fujimonitor.app.VideoTest'], check=True, timeout=12)
