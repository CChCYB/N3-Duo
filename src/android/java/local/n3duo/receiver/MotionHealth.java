package local.n3duo.receiver;

import java.util.concurrent.atomic.AtomicLong;

/** One observer per renderer. Decoder, EGL and stats run on separate threads.
 * A static screen requires no fresh swaps. An unconsumed image does. */
public final class MotionHealth {
    private final AtomicLong pending=new AtomicLong();
    private int poor;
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
