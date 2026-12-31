package local.n3duo.receiver;

import java.util.concurrent.atomic.AtomicLong;

/** One observer per renderer. Decoder, EGL and stats run on separate threads.
 * A static screen requires no fresh swaps. An unconsumed image does. */
public final class MotionHealth {
    private final AtomicLong pending=new AtomicLong();
    private int poor,mode,composition,mismatch,pressure,clear,retry;
    private volatile int limit;
    private volatile boolean light;
    public int limit(){return limit;}
    public boolean light(){return light;}
    // Called by the stats thread. An estimate or a sparse stream alone
    // can never cap output. Require three complete, consistent intervals.
    // The window keeps requesting its fastest mode during a temporary cap.
    public void observe(double hz,double swaps,double extra,double compositor,
                        double presented,int discarded,int unknown){
        int display=(int)Math.round(hz),rate=(int)Math.round(compositor);
        if(mode!=display){
            mode=display;composition=mismatch=pressure=clear=retry=limit=0;light=false;
        }
        boolean measured=presented>=0 && unknown==0;
        if(limit>0){
            if(!measured || rate!=limit || presented>limit*1.08 || ++retry>=8){
                limit=0;retry=mismatch=0;
            }
            return;
        }
        if(display<=120 || !measured || swaps<90 || extra<10){
            mismatch=pressure=clear=0;return;
        }
        if(discarded>=swaps*.025 && presented<swaps*.985){
            clear=0;
            if(++pressure>=2){light=true;pressure=2;}
        }else{
            pressure=0;
            if(light && ++clear>=10){light=false;clear=0;}
        }
        if(rate!=composition){composition=rate;mismatch=0;}
        if(rate>=60 && 1.25*rate<=Math.min(display,swaps) && presented>=.92*rate &&
           presented<=1.08*rate && discarded>=(swaps-rate)*.65){
            if(++mismatch>=3){retry=mismatch=0;limit=rate;}
        }else mismatch=0;
    }
    public void queued(long nowMs){pending.compareAndSet(0,nowMs);}
    public void swapped(){pending.set(0);}
    public boolean stalled(long nowMs){
        long first=pending.get();
        return first>0 && nowMs-first>=1800;
    }
    public boolean starved(double source,double presented,double synthesized,double hz){
        // Generated frames must never conceal loss of most real endpoints.
        double expected=hz>=24?Math.min(source,hz):source;
        boolean slow=expected>=12 && presented-synthesized<expected*.70;
        poor=slow?Math.min(3,poor+1):0;
        return poor>=3;
    }
}
