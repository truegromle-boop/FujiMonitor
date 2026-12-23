"""Run the real diagnostic workflow with a fake clock, JPEG decoder and JNI bridge."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
src = Path('src/main/java/com/fujimonitor/app')
jdk = Path('D:/AndroidDev/jdk17/bin')
fixtures = {
    'Build': 'package android.os; public class Build {public static class VERSION { public static int SDK_INT=33; }}',
    'SystemClock': 'package android.os; public class SystemClock {public static volatile long now; public static long elapsedRealtime(){return now;}}',
    'Bitmap': '''package android.graphics; public class Bitmap {
        public int getWidth(){return 640;} public int getHeight(){return 480;} public void recycle(){}
        public void getPixels(int[] p,int o,int s,int x,int y,int w,int h){
            for(int i=0;i<p.length;i++)p[i]=(x<320 && (i&1)==1)?0xffffff:0;
        }
    }''',
    'BitmapFactory': '''package android.graphics;
public class BitmapFactory {
    public static class Options { public boolean inJustDecodeBounds; public int outWidth=640,outHeight=480; }
    static void check(byte[] a,int b,int c){
        assert b==0 && c==4 && a[0]==-1 && a[1]==-40 && a[2]==-1 && a[3]==-39 : c;
    }
    public static Bitmap decodeByteArray(byte[] a,int b,int c,Options o){check(a,b,c);return null;}
    public static Bitmap decodeByteArray(byte[] a,int b,int c){check(a,b,c);return new Bitmap();}
}''',
    'RunnerTest': '''package com.fujimonitor.app;
import java.util.*;
import android.os.SystemClock;
class Native {
    static int scenario, connections, closes, frames, live, listings, thumbs;
    static volatile boolean aborted;
    static int state;
    static int connect(String client,long h){connections++;state=scenario==7 ? -1 : 11;return scenario==1 ? -1 : 0;}
    static void disconnect(){closes++;}
    static void nativeAbort(){aborted=true;}
    static int getRemoteVersion(){return 0x20003;}
    static int getCameraState(){return state;}
    static int startLiveview(){live++;state=scenario==8 ? 11 : 6; if(scenario==9)SystemClock.now+=18001;return scenario==2 ? -3000 : 0;}
    static final int ORIGINAL=0x10090403, TARGET=0x10090A04;
    static int point, moves, afterMove, afterRestore;
    static boolean checkedRestore;
    static SuiteRunner runner;
    static int starts,stops,preview,ready;
    static long began,moved;
    static String movie;
    static void cancelMovieTest(){throw new AssertionError("unexpected REC cancellation");}
    static int prepareMovieTest(){
        assert point==ORIGINAL && checkedRestore && moves==2 && movie.isEmpty();
        movie="P";preview=0;return 0;
    }
    static int repeatSuite(){
        assert scenario==23 && movie.equals("PSRMRTBF") && ready==1;
        movie+="Q";point=TARGET;return 0;
    }
    static int testMovieStart(){
        assert movie.equals("P") && point==ORIGINAL && preview>=5;
        movie+="S";starts++;began=SystemClock.now;return 0;
    }
    static int testMovieFrame(byte[] jpeg){
        assert movie.equals("PS") || movie.equals("PSRM");
        SystemClock.now+=50;
        jpeg[0]=-1;jpeg[1]=-40;jpeg[2]=-1;jpeg[3]=-39;return 4;
    }
    static int testMovieRead(int[] data){
        long now=SystemClock.now;
        if(movie.equals("PS"))assert point==ORIGINAL && now-began>=2600 && now-began<=4800;
        else assert movie.equals("PSRM") && point==TARGET && now-moved>=3400 && now-moved<=4000;
        // Only the REC snapshot changes; the cached preview remains AF-S.
        int[] values={18,scenario==28 ? 0x8002 : scenario==29 ? -1 : 0x8001,point,2,0,-1,-1};
        System.arraycopy(values,0,data,0,7);movie+="R";return 0;
    }
    static int testMovieMove(){
        assert movie.equals("PSR") && point==ORIGINAL;
        movie+="M";point=TARGET;moved=SystemClock.now;return 0;
    }
    static int testMovieStop(){
        assert movie.equals(scenario==28 || scenario==29 ? "PSR" : "PSRMR");
        movie+="T";stops++;preview=0;return 0;
    }
    static int restoreAfterMovie(){
        assert movie.equals("PSRMRT") && preview>=5 && point==TARGET;
        movie+="B";point=ORIGINAL;preview=0;return 1;
    }
    static String getCameraName(){return scenario==11?"OTHER":"X-A5";}
    static int afReadPoint(){
        if(movie.equals("PSRMRTB")){
            assert preview>=5 && point==ORIGINAL;movie+="F";
        }else{
            assert movie.isEmpty() || movie.equals("PSRMRTBFQ");
            if(moves==2 && point==ORIGINAL)checkedRestore=true;
        }
        return scenario==13 ? -4102 : point;
    }
    static int afMovePoint(int expected,int target){
        assert point==expected;
        assert moves==0 ? target==TARGET : moves==1 && target==ORIGINAL;
        moves++;
        if(scenario==14 || (scenario==17 && moves==2))return -0x2019;
        if(scenario!=15)point=scenario==16 ? 0x10090505 : target;
        return 0;
    }
    static byte[] cachedSettingsPayload(int code){
        if(scenario<10 && code==0x902B)return null;
        java.nio.ByteBuffer b=java.nio.ByteBuffer.allocate(code==0x902B?34:32).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        if(code==0x902B)b.putInt(1).putInt(30).putShort((short)0xD17C).putShort((short)6)
            .put((byte)(scenario==12?0:1)).putInt(ORIGINAL).putInt(ORIGINAL).put((byte)1)
            .putInt(0).putInt(0x10090D07).putInt(1);
        else b.putShort((short)5).putShort((short)0xD17C).putInt(ORIGINAL).putShort((short)0x500A)
            .putInt(scenario==18?1:0x8001).putShort((short)0x500E).putInt(1)
            .putShort((short)0xD209).putInt(0).putShort((short)0xD245).putInt(2);
        return b.array();
    }
    static byte[] readFrame(int timeout){
        assert starts==stops;
        preview++;
        frames++;
        int delay=250;
        // The initial stream consumes exactly 40 x 250 ms before the AF samples.
        if(frames>40 && moves==0){
            if(scenario==24 || scenario==26)delay=frames==41 ? 850 : frames==42 ? 1302 : 100;
            if(scenario==25)delay=1302;
        }
        if(moves==1){
            afterMove++;
            if(scenario==22)delay=12000;
            // Two usable frames at 1000/1250 ms, a gap, then a fresh steady series.
            if(scenario==27 && afterMove>=6)delay=afterMove==6 ? 1302 : 100;
        }
        SystemClock.now+=delay;
        if(scenario==26 && frames==43)return null;
        if(scenario==19 && moves==1)return null;
        if(scenario==20 && moves==2 && ++afterRestore<=24)return new byte[0];
        if(scenario==21 && moves==1){runner.cancel();assert aborted;}
        if(scenario==6){
            SystemClock.now+=16000;
            for(int i=0;i<100 && !aborted;i++)try{Thread.sleep(10);}catch(Exception e){throw new AssertionError(e);}
            assert aborted;
        }
        return scenario==3 ? null : new byte[]{-1,-40,-1,-39};
    }
    static int getLastReadError(){return -5;}
    static int[] galleryHandles(){listings++;return scenario==4?new int[0]:new int[]{1,2};}
    static String[] galleryInfo(int h){assert h==2;return new String[]{"PRIVATE.JPG","1234","14337","PRIVATE_DATE","0","0"};}
    static byte[] galleryThumb(int h){thumbs++;assert h==2;return new byte[]{-1,-40,-1,-39};}
}
public class RunnerTest {
    static String run(int mode,boolean gallery){
        Native.scenario=mode; Native.aborted=false; Native.point=Native.ORIGINAL; Native.moves=0;
        List<String> lines=new ArrayList<>();
        Native.starts=Native.stops=Native.frames=Native.afterMove=Native.afterRestore=0;
        Native.checkedRestore=false;Native.movie="";Native.ready=Native.preview=0;
        SuiteRunner r=new SuiteRunner(123,lines::add,()->{
            assert Native.runner.ready() && Native.movie.equals("PSRMRTBF");
            Native.ready++;
            if(mode==23){assert Native.runner.repeat();assert !Native.runner.repeat();}
            else Native.runner.cancel();
        });
        Native.runner=r;
        if(mode==5)r.cancel();
        int old=Native.closes;
        r.run();
        assert Native.closes-old==(mode==5?0:1);
        assert Native.closes==Native.connections;
        String log=String.join("\\n",lines);
        boolean success=mode==10 || mode==20 || mode==23 || mode==24 || mode==27;
        boolean rejectedAF=mode==28 || mode==29;
        int count=success || rejectedAF ? 1 : 0;
        assert Native.starts==count && Native.stops==count && Native.ready==(success ? 1 : 0) : mode+":"+log;
        String expected=mode==23 ? "PSRMRTBFQ" : success ? "PSRMRTBF" : rejectedAF ? "PSRT" : "";
        assert Native.movie.equals(expected) : mode+":"+Native.movie;
        assert !r.ready() && !r.repeat();
        assert !log.contains("PRIVATE");
        return log;
    }
    public static void main(String[] args){
        assert run(1,false).contains("rc=-1") && Native.live==0;
        assert run(2,false).contains("rc=-3000") && Native.frames==0;
        assert run(3,false).contains("rc=-5") && Native.frames==1;
        assert run(0,false).contains("JPEG=40") && Native.listings==3;
        int live=Native.live, thumbs=Native.thumbs;
        assert run(4,true).contains("Карта пуста") && Native.thumbs==thumbs;
        assert run(0,true).contains("Миниатюра:") && Native.thumbs==thumbs+1 && Native.live==live+2;
        assert run(5,false).contains("Отключено пользователем");
        assert run(6,false).contains("Таймаут");
        int before=Native.listings;
        assert run(7,true).contains("Неожиданная модель") && Native.listings==before;
        assert run(8,false).contains("Не удалось открыть Live View") && Native.frames==0;
        assert run(9,false).contains("Таймаут") && Native.frames==0;
        String af=run(10,false);
        assert af.contains("Исходные координаты подтверждены") && af.contains("L=127.50 R=0.00") && Native.moves==2 : af;
        assert run(11,false).contains("Неожиданная модель") && Native.moves==0;
        for(int m:new int[]{12,18})assert run(m,false).contains("пропущен") && Native.moves==0;
        assert run(13,false).contains("D17C rc=-4102") && Native.moves==0;
        assert run(14,false).contains("rc=-8217") && Native.moves==1;
        assert run(15,false).contains("Смена точки не подтверждена") && Native.moves==1;
        assert run(16,false).contains("другая точка") && Native.moves==1;
        assert run(17,false).contains("Возврат точки не подтверждён") && Native.moves==2;
        assert run(19,false).contains("rc=-5") && Native.moves==1;
        String badJPEG=run(20,false);
        assert badJPEG.contains("Недостаточно кадров после возврата") && Native.moves==2 : badJPEG;
        assert run(21,false).contains("Отключено пользователем") && Native.moves==1;
        Native.aborted=false; Native.runner.cancel(); assert !Native.aborted;
        assert run(22,false).contains("Таймаут") && Native.moves==1;
        assert run(23,false).contains("Точка изменилась до теста") && Native.starts==1 && Native.moves==2;
        String recovered=run(24,false);
        assert recovered.contains("JPEG=40,") && Native.moves==2 && Native.point==Native.ORIGINAL : recovered;
        String sparse=run(25,false);
        assert sparse.contains("Нет стабильного Live View") && Native.frames>=44
                && Native.moves==0 && Native.starts==0 : sparse;
        String broken=run(26,false);
        assert broken.contains("До переноса") && broken.contains("rc=-5") && Native.frames==43
                && Native.moves==0 && Native.starts==0 : broken;
        String restored=run(27,false);
        assert Native.afterMove>=8 && restored.contains("сбросов серии=1,")
                && Native.moves==2 && Native.point==Native.ORIGINAL && Native.checkedRestore
                && restored.contains("Исходные координаты подтверждены")
                && !restored.contains("Недостаточно кадров для оценки резкости") : restored;
        for(int m:new int[]{28,29}){
            run(m,false);
            assert Native.moves==2 && Native.point==Native.ORIGINAL && Native.checkedRestore;
        }
        System.out.println("SuiteRunner + CameraChecks + MovieSamples: 31 scenarios OK");
    }
}'''
}

with tempfile.TemporaryDirectory() as folder:
    target = Path(folder)
    for name, source in fixtures.items():
        (target / (name + '.java')).write_text(source, encoding='utf-8')
    subprocess.run([jdk / 'javac.exe', '-encoding', 'UTF-8', '-d', target,
                    root / 'app' / src / 'CameraSettings.java',
                    root / 'autotest' / src / 'SuiteRunner.java', root / 'autotest' / src / 'CameraChecks.java',
                    root / 'autotest' / src / 'MovieSamples.java', root / 'autotest' / src / 'ReportHistory.java',
                    root / 'tests/ReportHistoryTest.java', *target.glob('*.java')], check=True)
    subprocess.run([jdk / 'java.exe','-ea','-cp',target,'com.fujimonitor.app.ReportHistoryTest',target],check=True,timeout=10)
    subprocess.run([jdk / 'java.exe', '-ea', '-cp', target, 'com.fujimonitor.app.RunnerTest'], check=True, timeout=10)
