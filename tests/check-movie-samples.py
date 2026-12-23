"""Host check of the REC time bins and contrast regions using synthetic pixels."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
src = root / 'autotest/src/main/java/com/fujimonitor/app'
jdk = Path('D:/AndroidDev/jdk17/bin')
fixtures = {
    'SystemClock': 'package android.os; public class SystemClock {public static long elapsedRealtime(){return 0;}}',
    'Bitmap': '''package android.graphics;
public class Bitmap {
    public static int alive;
    private final boolean right;
    public Bitmap(boolean right){this.right=right;alive++;}
    public int getWidth(){return 640;}
    public int getHeight(){return 480;}
    public void recycle(){alive--;}
    public void getPixels(int[] data,int offset,int stride,int x,int y,int w,int h){
        assert w==64 && h==64 && y==208 && (x==128 || x==448);
        for(int i=0;i<data.length;i++)data[i]=(right==(x==448) && (i&1)==1)?0xffffff:0;
    }
}''',
    'BitmapFactory': '''package android.graphics;
public class BitmapFactory {
    public static class Options {public boolean inJustDecodeBounds; public int outWidth,outHeight;}
    public static Bitmap decodeByteArray(byte[] data,int off,int length,Options opts){
        assert length==5 && off==0;
        opts.outWidth=640;opts.outHeight=480;return null;
    }
    public static Bitmap decodeByteArray(byte[] data,int off,int length){
        assert length==5 && off==0;return new Bitmap(data[2]==1);
    }
}''',
    'SamplesTest': '''package com.fujimonitor.app;
import android.graphics.Bitmap;
public class SamplesTest {
    public static void main(String[] args){
        MovieSamples s = new MovieSamples();
        byte[] jpeg = {-1,-40,0,-1,-39,99,99};
        s.add(jpeg,5,0);s.add(jpeg,5,50);s.add(jpeg,5,100);
        jpeg[2]=1;s.add(jpeg,5,500);s.add(jpeg,5,600);s.add(jpeg,5,3500);
        assert s.count()==5;
        String summary=s.summary("test");
        assert summary.contains("0:127.50/0.00(2)") && summary.contains("500:0.00/127.50(2)") : summary;
        assert summary.contains("3500:0.00/127.50(1)");
        s.clear();assert s.count()==0 && !s.summary("test").contains("127.50");
        s.add(jpeg,8,0);s.add(jpeg,3,500);s.add(jpeg,5,5000);assert s.count()==0;
        s.add(jpeg,5,1000);assert s.count()==1 && Bitmap.alive==0;
        System.out.println("REC contrast regions, sampling, bins, reset and JPEG lengths OK");
    }
}'''
}
with tempfile.TemporaryDirectory() as folder:
    tmp = Path(folder)
    for name, body in fixtures.items():
        (tmp / (name + '.java')).write_text(body, encoding='utf-8')
    subprocess.run([jdk/'javac.exe','-encoding','UTF-8','-d',tmp,src/'MovieSamples.java',src/'CameraChecks.java',
                    src/'Native.java',root/'app/src/main/java/com/fujimonitor/app/CameraSettings.java',*tmp.glob('*.java')],check=True)
    subprocess.run([jdk/'java.exe','-ea','-cp',tmp,'com.fujimonitor.app.SamplesTest'],check=True,timeout=10)
