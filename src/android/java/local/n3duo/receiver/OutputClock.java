package local.n3duo.receiver;

/** Schedule a small decoder burst across distinct high-refresh display slots.
 * Never sleep on the decoder thread and never pace against the sender's clock. */
public final class OutputClock {
    private long last;
    public static long interval(int fps,float hz) {
        return fps>=90 && hz>=89 && hz<=1000 ?
            Math.round(1000000000.0/Math.min(hz,240f)) : 0;
    }
    public boolean merge(long now,long period,int pending) {
        // Keep at most one refresh interval plus a quarter for timing jitter.
        // A decoder that has accumulated substantial input should catch up now.
        return period<=0 || pending>=8 || last+period-now>period+period/4;
    }
    public long release(long now,long period) {
        if(period<=0)return last=now;
        long next=Math.max(now,last+period);
        last=Math.min(next,now+period+period/4);
        return last;
    }
}
