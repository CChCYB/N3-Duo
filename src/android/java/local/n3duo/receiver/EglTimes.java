package local.n3duo.receiver;

import android.os.Build;
import org.json.JSONException;
import org.json.JSONObject;

/** Optional present fences. All native entry points execute with the
 * receiver's EGL window current, only on the display thread. */
final class EglTimes {
    private static native boolean enable();
    private static native long nextFrame();
    private static native long presentTime(long id);
    private static native long interval();
    private static native void stop();
    private static final class Library {
        static final boolean loaded=load();
    }
    private static boolean load(){
        if(Build.VERSION.SDK_INT<26)return false;
        try{System.loadLibrary("n3time");return true;}
        catch(RuntimeException|LinkageError ignored){return false;}
    }
    static void preload(){boolean ignored=Library.loaded;}
    private volatile PresentTrace trace;
    private volatile long intervalNs;
    private long checked,spent;
    private int rate=60;
    void target(int hz){rate=hz;}
    private boolean tracking,broken;

    void attach(){
        if(!Library.loaded)return;
        try{
            boolean available=enable();
            intervalNs=interval();checked=System.nanoTime();
            if(available){
                tracking=true;
                trace=new PresentTrace(EglTimes::presentTime);
            }
        }catch(RuntimeException|LinkageError ignored){disable();}
    }
    long beforeSwap(){
        if(!tracking)return PresentTrace.UNKNOWN;
        try{
            long start=System.nanoTime(),id=nextFrame();
            spent=System.nanoTime()-start;
            return id;
        }catch(RuntimeException|LinkageError ignored){disable();return PresentTrace.UNKNOWN;}
    }
    void afterSwap(long id,boolean extra,long input){
        if(!Library.loaded || broken)return;
        try{
            long now=System.nanoTime();
            if(now-checked>=1000000000L){intervalNs=interval();checked=now;}
            if(!tracking)return;
            trace.swapped(id,extra,input);
            // A driver query that regularly consumes a large part of
            // the 4.17 ms budget must not slow the projection itself.
            trace.charge(spent+System.nanoTime()-now,rate);
            if(!trace.active())disable();
        }catch(RuntimeException|LinkageError ignored){disable();}
    }
    private void disable(){
        if(tracking)try{stop();}catch(RuntimeException|LinkageError ignored){}
        if(trace!=null)trace.disable();
        tracking=false;broken=true;intervalNs=0;
    }
    void report(JSONObject s,long elapsed)throws JSONException{
        long interval=intervalNs;
        if(interval>0)s.put("compositorHz",Math.round(1e10/interval)/10.0);
        PresentTrace source=trace;
        PresentTrace.Sample data=source==null?null:source.sample(elapsed);
        boolean available=data!=null && data.available;
        s.put("presentSupport",available);
        if(available)s.put("presentFps",data.fps).put("presentExtra",data.extras)
            .put("presentCount",data.count).put("presentGenerated",data.generated)
            .put("presentIntervals",data.intervals).put("presentLate",data.late)
            .put("presentGapMs",data.gapMs).put("presentDrops",data.dropped)
            .put("presentUnknown",data.unknown);
        if(available && data.latency>=0)s.put("presentDelayMs",data.latency).put("presentPeakMs",data.peak);
    }
}
