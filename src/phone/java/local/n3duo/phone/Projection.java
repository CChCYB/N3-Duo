package local.n3duo.phone;

import android.content.Context;
import android.graphics.Point;
import android.hardware.display.*;
import android.media.projection.MediaProjection;
import android.os.*;
import android.view.*;
import org.webrtc.*;

/** Keep a single virtual display throughout the session on modern Android. */
final class Projection implements DisplayManager.DisplayListener {
    private final Context context;
    private final Quality quality;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final DisplayManager manager;
    private final MediaProjection projection;
    private final Runnable onStop;
    private final VideoSource source;
    private SurfaceTextureHelper helper;
    private Surface surface;
    private VirtualDisplay virtual;
    private boolean closed,started;
    private final java.util.concurrent.atomic.AtomicLong samples=new java.util.concurrent.atomic.AtomicLong();
    long frames(){return samples.get();}
    private int width,height,dpi;
    private final MediaProjection.Callback callback=new MediaProjection.Callback(){
        @Override public void onStop(){if(!closed)onStop.run();}
        @Override public void onCapturedContentResize(int w,int h){
            if(!closed && w>0 && h>0)resize(w,h);
        }
    };
    Projection(Context c,Quality q,MediaProjection p,VideoSource src,Runnable stop) {
        context=c;quality=q;projection=p;source=src;onStop=stop;
        manager=(DisplayManager)c.getSystemService(Context.DISPLAY_SERVICE);
    }
    private Point size(){
        Display d=manager.getDisplay(Display.DEFAULT_DISPLAY);
        Point p=new Point();d.getRealSize(p);
        return p;
    }
    void start(EglBase.Context egl) {
        helper=SurfaceTextureHelper.create("N3 Screen",egl);
        if(helper==null)throw new IllegalStateException("No EGL surface");
        projection.registerCallback(callback,main);
        Point p=size();
        dpi=context.getResources().getConfiguration().densityDpi;
        update(p.x,p.y);
        attach();
        source.getCapturerObserver().onCapturerStarted(true);started=true;
        helper.startListening(frame->{samples.incrementAndGet();source.getCapturerObserver().onFrameCaptured(frame);});
        if(Build.VERSION.SDK_INT<34)manager.registerDisplayListener(this,main);
    }
    private void attach(){
        surface=new Surface(helper.getSurfaceTexture());
        virtual=projection.createVirtualDisplay("N3 Duo",width,height,dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,surface,null,main);
        if(virtual==null)throw new IllegalStateException("No virtual display");
    }
    private boolean update(int w,int h){
        int[] d=quality.size(w,h);
        if(width==d[0] && height==d[1])return false;
        width=d[0];height=d[1];
        helper.setTextureSize(width,height);
        source.adaptOutputFormat(width,height,quality.fps);
        return true;
    }
    private void resize(int w,int h) {
        if(virtual==null || closed || w<16 || h<16)return;
        try{
            if(update(w,h)){
                // Android 11 and earlier retain the original buffer geometry if
                // the same producer is used after a portrait/landscape swap.
                if(Build.VERSION.SDK_INT<31){
                    virtual.release();virtual=null;
                    surface.release();surface=null;
                    attach();
                }else{
                    Surface old=surface;
                    surface=new Surface(helper.getSurfaceTexture());
                    try{
                        virtual.resize(width,height,dpi);
                        virtual.setSurface(surface);
                    }finally{old.release();}
                }
            }
        }catch(RuntimeException e){onStop.run();}
    }
    @Override public void onDisplayChanged(int id) {
        if(id!=Display.DEFAULT_DISPLAY || closed)return;
        main.removeCallbacks(refresh);
        main.postDelayed(refresh,130);
    }
    private final Runnable refresh=()->{
        if(!closed){Point p=size();resize(p.x,p.y);}
    };
    public void onDisplayAdded(int id) {}
    public void onDisplayRemoved(int id) {}
    void close(){
        if(closed)return;
        closed=true; main.removeCallbacksAndMessages(null);
        try{projection.unregisterCallback(callback);}catch(RuntimeException ignored){}
        if(Build.VERSION.SDK_INT<34)try{manager.unregisterDisplayListener(this);}catch(RuntimeException ignored){}
        if(helper!=null && started)helper.stopListening();
        if(virtual!=null)virtual.release();
        if(surface!=null)surface.release();
        if(started)source.getCapturerObserver().onCapturerStopped();
        if(helper!=null)helper.dispose();
    }
}
