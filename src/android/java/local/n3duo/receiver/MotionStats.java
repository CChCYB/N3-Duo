package local.n3duo.receiver;

/** In-process EGL submissions, not screen scan-outs. The renderer records
 * each successful swap. A single snapshot prevents split counter reads. */
public final class MotionStats {
    private long opened,firstMs=-1,missed,totalNs;
    private boolean started;
    private int originals,extras;
    public synchronized void config(long now){
        if(!started){opened=now;started=true;}
    }
    public synchronized void submit(boolean extra,int lost,long input,long done){
        missed+=Math.max(0,lost);
        if(extra){extras++;return;}
        if(firstMs<0 && started)firstMs=Math.max(0,(done-opened+500000)/1000000);
        totalNs+=Math.max(0,done-input);
        originals++;
    }
    public static final class Sample {
        public final double endpoints,extras,total,renderMs;
        public final long firstMs,missed;
        private Sample(MotionStats values,long elapsed){
            double scale=10000.0/Math.max(1,elapsed);
            endpoints=Math.round(values.originals*scale)/10.0;
            extras=Math.round(values.extras*scale)/10.0;
            total=Math.round((values.originals+values.extras)*scale)/10.0;
            firstMs=values.firstMs;missed=values.missed;
            renderMs=values.originals==0?-1:Math.round(values.totalNs/100000.0/values.originals)/10.0;
        }
    }
    public synchronized Sample sample(long elapsedMs){
        Sample s=new Sample(this,elapsedMs);
        originals=extras=0;totalNs=0;return s;
    }
}
