package local.n3duo.receiver;

/** A small EGL history. Frame IDs, not callback frequency or scheduled
 * presentation dates, identify the buffers that reached display scanout.
 * The renderer never waits for a pending timestamp. */
public final class PresentTrace {
    public static final long INVALID=-1,PENDING=-2,UNKNOWN=-3;
    public interface Query { long time(long id); }
    private static final int DELAY=4,CAPACITY=8;
    private final Query source;
    private final long[] ids=new long[CAPACITY],arrivals=new long[CAPACITY];
    private final boolean[] extras=new boolean[CAPACITY];
    private int head,size,queries,pressure;
    private int presented,interpolated,discarded,unresolved,errors;
    private long last,longest,totalWait,peakWait;
    private int timed,intervals,late;
    private volatile boolean disabled;
    public PresentTrace(Query query){source=query;disabled=query==null;}
    public boolean active(){return !disabled;}
    public void disable(){disabled=true;}
    public void charge(long workNs,int hz){
        if(disabled || queries<8){if(!disabled)queries++;return;}
        // Ignore cold JIT cost and occasional thread preemption. At most
        // one fifth of a display period is allowed for sustained queries.
        long budget=200000000L/Math.max(60,Math.min(240,hz));
        pressure=workNs>budget?pressure+1:Math.max(0,pressure-1);
        if(pressure>=8)disabled=true;
    }
    public void swapped(long id,boolean extra){swapped(id,extra,0);}
    public void swapped(long id,boolean extra,long input){
        if(disabled)return;
        int tail=(head+size)%CAPACITY;
        ids[tail]=id;extras[tail]=extra;arrivals[tail]=input;size++;
        // Query after several dequeue cycles, while the frame ID is
        // still in history. Limit work if a driver remains behind.
        for(int i=0;size>DELAY && i<3 && !disabled;i++){
            long ts=ids[head]<0?UNKNOWN:source.time(ids[head]);
            if(ts==PENDING && size<CAPACITY)break;
            record(ts,extras[head],arrivals[head]);
            head=(head+1)%CAPACITY;size--;
        }
    }
    private synchronized void record(long timestamp,boolean extra,long input){
        if(timestamp==INVALID || (timestamp>0 && timestamp==last)){
            discarded++;return;
        }
        if(timestamp<=0 || timestamp<last){
            unresolved++;
            if(++errors>=24)disabled=true;
            return;
        }
        errors=0;
        if(last!=0){
            long gap=timestamp-last;
            longest=Math.max(longest,gap);intervals++;
            // One and a half 240 Hz periods. Only interpreted for a
            // continuous 240 Hz run, including inter-window intervals.
            if(gap>6250000L)late++;
        }
        last=timestamp;presented++;
        if(extra)interpolated++;
        else if(input>0 && timestamp>=input && timestamp-input<30000000000L){
            long wait=timestamp-input;
            totalWait+=wait;peakWait=Math.max(peakWait,wait);timed++;
        }
    }
    public static final class Sample {
        public final boolean available;
        public final double fps,extras,gapMs,latency,peak;
        public final int count,generated,dropped,unknown,intervals,late;
        private Sample(PresentTrace ring,long ms){
            available=ring.last>0 && !ring.disabled;
            double scale=10000.0/Math.max(1,ms);
            fps=Math.round(ring.presented*scale)/10.0;
            extras=Math.round(ring.interpolated*scale)/10.0;
            gapMs=Math.round(ring.longest/100000.0)/10.0;
            latency=ring.timed==0?-1:Math.round(ring.totalWait/(100000.0*ring.timed))/10.0;
            peak=ring.timed==0?-1:Math.round(ring.peakWait/100000.0)/10.0;
            intervals=ring.intervals;late=ring.late;
            count=ring.presented;generated=ring.interpolated;
            dropped=ring.discarded;unknown=ring.unresolved;
        }
    }
    public synchronized Sample sample(long elapsed){
        Sample result=new Sample(this,elapsed);
        presented=interpolated=discarded=unresolved=0;
        longest=totalWait=peakWait=0;timed=intervals=late=0;
        return result;
    }
}
