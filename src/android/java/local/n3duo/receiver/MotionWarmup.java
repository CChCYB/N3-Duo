package local.n3duo.receiver;

import android.content.res.AssetManager;
import android.opengl.EGL14;
import android.opengl.EGLContext;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.webrtc.EglBase;

/** The loader owns a small offscreen EGL context until the first draws
 * have finished. Some drivers compile again in a different context even
 * when program objects are shared. Transfer exclusive use of the warmed
 * context itself. Never wait for it on the receiver or display thread. */
final class MotionWarmup {
    static final class Ready {
        final EglBase egl;
        final EGLContext context;
        final MotionFilter filter;
        Ready(EglBase base,MotionFilter effects){
            egl=base;filter=effects;context=EGL14.eglGetCurrentContext();
        }
    }
    final EglBase.Context root;
    private Ready available;
    private volatile boolean closed;
    private final CountDownLatch visible=new CountDownLatch(1);
    private volatile boolean opening;
    volatile boolean failed;
    volatile long elapsed;
    MotionWarmup(EglBase.Context shared,AssetManager assets){
        root=shared;
        new Thread(()->prepare(assets),"N3 Motion prepare").start();
    }
    void opening(){opening=true;}
    void displayed(){visible.countDown();}
    private void prioritizeOriginal()throws InterruptedException{
        // A phone can connect while the worker is just starting. Yield
        // only the optional work at stage boundaries. A cancelled or
        // unsupported decoder must not strand the loader indefinitely.
        if(opening && !visible.await(2500,TimeUnit.MILLISECONDS))displayed();
    }
    private void prepare(AssetManager assets){
        long start=SystemClock.elapsedRealtime();
        EglBase scratch=null;
        try{
            // Below display and decode priority, without restricting the
            // loader to background-only CPU time during continuous play.
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT+2);
            prioritizeOriginal();if(closed)return;
            scratch=EglBase.create(root,EglBase.CONFIG_PIXEL_BUFFER);
            scratch.createPbufferSurface(96,64);scratch.makeCurrent();
            MotionGl.configure();
            prioritizeOriginal();if(closed)return;
            Ready prepared=new Ready(scratch,new MotionFilter(assets));
            prioritizeOriginal();if(closed)return;
            prepared.filter.preheat();
            EglTimes.preload();
            scratch.detachCurrent();scratch.releaseSurface();
            elapsed=Math.max(1,SystemClock.elapsedRealtime()-start);
            scratch=null;
            giveBack(prepared);
        }catch(InterruptedException e){
            failed=true;Thread.currentThread().interrupt();
        }catch(RuntimeException|LinkageError|IOException e){
            failed=true;Log.w("N3Motion","Cannot preheat optional effects",e);
        }finally{if(scratch!=null)dispose(scratch);}
    }
    synchronized Ready take(){
        Ready slot=available;available=null;
        return slot;
    }
    void giveBack(Ready slot){
        synchronized(this){
            if(!closed && !failed && available==null){available=slot;return;}
        }
        dispose(slot.egl);
    }
    void close(){
        displayed();Ready slot;
        synchronized(this){closed=true;slot=take();}
        if(slot!=null)dispose(slot.egl);
    }
    private static void dispose(EglBase egl){
        try{egl.release();}catch(RuntimeException|LinkageError ignored){}
    }
}
