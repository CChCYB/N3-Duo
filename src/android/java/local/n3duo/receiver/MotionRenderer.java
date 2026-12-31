package local.n3duo.receiver;

import android.content.res.AssetManager;
import android.graphics.SurfaceTexture;
import android.os.*;
import android.util.Log;
import android.view.Surface;
import java.io.IOException;
import java.util.concurrent.*;

/** Decoder -> SurfaceTexture -> display. Never queue a second sequence of
 * intermediate frames. Keep the current original when the GPU is late. */
final class MotionRenderer {
    interface Client {
        float outputHz();
        void swapped(boolean intermediate,int goal,int lost,long inputNs,long doneNs);
    }
    private final Client client;
    private final MotionGl gl;
    private final MotionCadence clock=new MotionCadence();
    private final HandlerThread worker=new HandlerThread("N3 Motion",android.os.Process.THREAD_PRIORITY_DISPLAY);
    private final CountDownLatch ready=new CountDownLatch(1);
    private Handler handler;
    private SurfaceTexture source;
    private long previous,started;
    private int cursor,lost;
    private volatile boolean closed;
    private boolean firstShown;
    volatile boolean light;
    volatile boolean failed;
    final MotionHealth health=new MotionHealth();
    MotionRenderer(Client c,int w,int h,MotionWarmup bank){client=c;gl=new MotionGl(w,h,bank);}
    Surface open(AssetManager assets,Surface surface)throws IOException{
        worker.start();handler=new Handler(worker.getLooper());
        handler.post(()->{
            try{
                source=gl.init(assets,surface);
                if(!closed)source.setOnFrameAvailableListener(this::frame,handler);
            }catch(RuntimeException|LinkageError|IOException e){fail(e);}
            finally{ready.countDown();}
        });
        try{
            if(!ready.await(3500,TimeUnit.MILLISECONDS) || failed || gl.input==null)
                throw new IOException("Motion renderer unavailable");
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();throw new IOException("Motion startup interrupted",e);
        }
        return gl.input;
    }
    private void fail(Throwable e){
        if(!closed && !failed)Log.w("N3Motion","Using native decoder output",e);
        failed=true;
    }
    private void miss(int n){if(n>0){lost+=n;clock.missed(n);}}
    private void frame(SurfaceTexture st){
        if(closed || failed || st!=source)return;
        try{
            long now=System.nanoTime();
            long token=gl.acquire();
            if(token<=0)token=now/1000;
            if(token==previous)return;
            previous=token;
            handler.removeCallbacks(pump);
            if(cursor>0)miss(clock.slots()-cursor+1);
            clock.evaluate(now);
            float hz=client.outputHz();
            // Start with a direct external-texture draw, even if the filter
            // is already compiled. The first filtered image seeds the pair.
            boolean active=firstShown && hz>=24 && gl.activate();
            int count=clock.begin(token,now,active?hz:0);
            light=clock.light();
            cursor=1;started=now;
            gl.capture(count>1,light);
            if(count>1)clock.prepared(System.nanoTime());
            draw();
        }catch(RuntimeException|LinkageError e){fail(e);}
    }
    private long lead(){
        return gl.timed()?clock.lead(cursor):Math.min(2400000L,clock.period()/2);
    }
    private final Runnable pump=this::draw;
    private void draw(){
        if(closed || failed || cursor==0)return;
        try{
            long now=System.nanoTime();
            int due=clock.due(cursor,now);
            miss(due-cursor);cursor=due;
            long slot=clock.at(cursor);
            // Submit just ahead of the intended refresh. Android's compositor
            // still owns the actual display time. Never sleep on the decoder.
            long left=slot-now-lead();
            if(left>700000L){
                handler.postDelayed(pump,Math.max(1,left/1000000L));return;
            }
            boolean extra=cursor<clock.slots();
            long at=Math.max(slot,now);
            gl.present(cursor/(float)clock.slots(),at);
            long done=System.nanoTime();
            firstShown=true;health.swapped();
            clock.swapped(at,done-(cursor==1?started:now));
            client.swapped(extra,clock.target(),lost,started,done);lost=0;
            if(extra){
                cursor++;
                long wait=clock.at(cursor)-done-lead();
                handler.postDelayed(pump,Math.max(0,wait/1000000L));
            }else cursor=0;
        }catch(RuntimeException|LinkageError e){fail(e);}
    }
    void close(){
        if(closed)return;
        closed=true;
        if(handler==null)return;
        handler.removeCallbacksAndMessages(null);
        handler.postAtFrontOfQueue(()->{
            try{
                if(source!=null)source.setOnFrameAvailableListener(null);
                gl.release();
            }catch(RuntimeException|LinkageError ignored){}
            finally{worker.quit();}
        });
        if(Thread.currentThread()!=worker)try{worker.join(900);}
        catch(InterruptedException e){Thread.currentThread().interrupt();}
    }
}
