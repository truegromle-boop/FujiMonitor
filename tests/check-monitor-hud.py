"""Run production geometry, touch routing and stop admission on a host JVM."""
from pathlib import Path
import subprocess, tempfile

src = Path(__file__).resolve().parents[1] / 'app/src/main/java/com/fujimonitor/app'
jdk = Path('D:/AndroidDev/jdk17/bin')
hud = (src/'HudView.java').read_text(encoding='utf-8')
main = (src/'MainActivity.java').read_text(encoding='utf-8')

def take(text, start, end):
    a = text.index(start)
    return text[a:text.index(end,a)]

assert 'monitorContainer.setMotionEventSplittingEnabled(false)' in main
body = '''package com.fujimonitor.app;
class GestureCheck {
    boolean frozen, clean, countdownActive, monitorActive=true, busy, movieInFlight, focusInFlight, phoneFinishing, recording;
    int tab=1, adjustments, action, direction, stops, starts;
    boolean locked;
    void invalidate(){}
    void tap(int id){
        onTouchEvent(new MotionEvent(0,slotX[id],slotY[id]));
        onTouchEvent(new MotionEvent(1,slotX[id],slotY[id]));
    }
    void requestMovie(boolean start){if(start)starts++;else stops++;}
    void toast(String s){}
    float dp(float d){return d;}
    void performClick(){}
    record MotionEvent(int getActionMasked, float getX, float getY){
        static final int ACTION_DOWN=0, ACTION_UP=1, ACTION_MOVE=2, ACTION_POINTER_DOWN=5,ACTION_CANCEL=3;
        int getPointerCount(){return getActionMasked==5?2:1;}
    }
    Callback callback=new Callback(){
        public void onHudAction(int id){action=id; if(id==ACT_PRIMARY) onCamRecClick();}
        public void onAdjust(int i,int dir){adjustments++;direction=dir;}
    };
''' + take(hud,'interface Callback','private static final int WHITE') + take(hud,'private static final int[] LEFT_LAND','private static final float[] HALO_DX') + take(hud,'// ---- geometry (px)', '// ---- paints') + take(hud,'void cancelGesture()', '/** Copies the snapshot') + take(hud,'private void rebuildGeometry()', '// Touch\n') + take(hud,'public boolean onTouchEvent(MotionEvent e)', '// Bitmap / drawable caches') + take(main,'private void onCamRecClick()', 'private void requestMovie(') + '''
    void test(int width,int height){
        w=width;h=height;cutL=w>h?32:0;touchSlop=8;
        controls=new MonitorControls(null,null,false); rebuildGeometry();
        for(int i=0;i<6;i++){
            int id=ADJUST+i; float x=slotX[id], y=slotY[id];
            assert findHit(x,y)==id : width+":"+id;
            assert x>0 && y>0 && x<w && y<h;
            onTouchEvent(new MotionEvent(0,x,y));onTouchEvent(new MotionEvent(5,x+12,y));
            onTouchEvent(new MotionEvent(1,x,y-36));assert adjustments==0;
            onTouchEvent(new MotionEvent(0,x,y));cancelGesture();onTouchEvent(new MotionEvent(1,x,y-36));
            assert adjustments==0;
            onTouchEvent(new MotionEvent(0,x,y));onTouchEvent(new MotionEvent(1,x,y-36));
            assert adjustments==1 && direction==1; adjustments=0;
        }
        controls=MonitorControlsTest.sampleControls();
        assert findHit(slotX[PLUS],slotY[PLUS])==0;
        tap(ADJUST);assert adjustments==1 && direction==0;adjustments=0;
        selectAdjustment(0); assert selected==0;
        for(int id=MINUS;id<=DISMISS;id++)assert findHit(slotX[id],slotY[id])==id;
        tap(MINUS);assert adjustments==1 && direction==-1;
        tap(PLUS);assert adjustments==2 && direction==1;
        changing=0;tap(PLUS);assert adjustments==2;changing=-1;
        tap(DISMISS);assert selected==-1 && adjustments==2;
        selectAdjustment(5);tap(MINUS);assert adjustments==2;
        tap(PLUS);assert adjustments==3 && direction==1;
        assert onTouchEvent(new MotionEvent(0,cx,cyMid+20));assert selected==-1;
        onTouchEvent(new MotionEvent(1,cx,cyMid+20));
        selectAdjustment(3);assert selected==-1;
        controls=null; recording=true; frozen=phoneFinishing=true;
        assert findHit(slotX[ADJUST],slotY[ADJUST])==0;
        onTouchEvent(new MotionEvent(0,primaryX,primaryY));onTouchEvent(new MotionEvent(1,primaryX,primaryY));
        assert stops==1 && starts==0;
        recording=false;onCamRecClick();assert starts==0;
    }
    public static void main(String[] argv){
        for(int[] sz:new int[][]{{360,800},{800,360},{393,873},{873,393},{640,360},{320,640},{600,960},{960,600}})
            new GestureCheck().test(sz[0],sz[1]);
        System.out.println("HUD: 8 geometries, multitouch, pause, swipe and STOP during save OK");
    }
}'''
with tempfile.TemporaryDirectory() as t:
    tmp=Path(t)
    (tmp/'GestureCheck.java').write_text(body, encoding='utf-8')
    subprocess.run([jdk/'javac.exe','-encoding','UTF-8','-d',tmp,src/'CameraSettings.java',src/'MonitorControls.java',Path(__file__).with_name('MonitorControlsTest.java'),tmp/'GestureCheck.java'],check=True)
    subprocess.run([jdk/'java.exe','-ea','-cp',tmp,'com.fujimonitor.app.GestureCheck'],check=True)
