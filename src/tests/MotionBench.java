package local.n3duo.receiver;

import java.util.Locale;
import java.util.Random;

/** Desktop-only event replay using the actual cadence policy. No decoder,
 * EGL driver or projector is emulated. Each ideal display interval can
 * accept at most one new buffer, even if many swaps were submitted. */
public final class MotionBench {
    private static final int PHASES=16;
    private static final long START=4000000000L;
    private final MotionCadence clock=new MotionCadence();
    private final long[] last=new long[PHASES],arrival,pts;
    private final Random timers;
    private final long tick,end;
    private final int bins,prep;
    private final float hz;
    private final boolean withStalls;
    private int originals,retained,submits,longest;
    private long unique,free,peak,lag,lastFrameEnd,agePeak,afterTotal,endpointMax,came,burstEvents;
    private final long maxFreshAge;
    private int lost,roughest;
    private final int[] bySecond;

    private MotionBench(int seconds,int seed,double fps,float refresh,int loadUs,int jitterUs,boolean stalls){
        hz=refresh;prep=loadUs;withStalls=stalls;
        // The model adds 12 ms baseline transit. Allow the receiver
        // another 18 ms (120 input) or 24 ms (60 input) to catch up.
        maxFreshAge=fps>90?30000000L:36000000L;
        tick=Math.round(1e9/hz);
        bins=(int)Math.round(seconds*hz);
        end=START+tick*bins;
        bySecond=new int[seconds];
        java.util.Arrays.fill(last,-1);
        int size=(int)Math.ceil((seconds+5)*fps);
        arrival=new long[size];pts=new long[size];
        Random packets=new Random(seed);timers=new Random(seed*17);
        for(int i=0;i<size;i++){
            long ideal=Math.round(1e6*i/fps);
            pts[i]=1000000L+ideal+packets.nextInt(2401)-1200;
            long jitter=packets.nextInt(jitterUs*2+1)-jitterUs;
            // One simulated 32 ms stall every ten seconds. Keep delivery
            // ordered and admit the backlog at realistic packet spacing.
            if(stalls && (ideal+5000000L)%10000000L<10000L)jitter+=32000;
            long ready=(pts[i]+12000+jitter)*1000;
            arrival[i]=i==0?ready:Math.max(ready,arrival[i-1]+650000L);
            if(inside(arrival[i]))originals++;
        }
    }
    private boolean inside(long timestamp){return timestamp>=START && timestamp<end;}
    private void record(long submitted,long ready){
        if(inside(submitted))submits++;
        for(int ph=0;ph<PHASES;ph++){
            long bucket=Math.floorDiv(ready-START+tick*ph/PHASES,tick);
            if(bucket>=0 && bucket<bins && bucket>last[ph]){
                longest=Math.max(longest,(int)(bucket-last[ph]-1));
                last[ph]=bucket;unique++;
                bySecond[(int)(bucket*bySecond.length/bins)]++;
            }
        }
    }
    private long wake(long deadline,long busy,boolean first){
        long left=deadline-busy;
        if(first && left<=700000L)return busy;
        if(left<=0)return busy+timers.nextInt(90001);
        // Bound timer noise; no assumption that a scheduled slot was met.
        return Math.max(busy,deadline+timers.nextInt(1250001)-500000);
    }
    private void run(){
        for(int i=0;i<arrival.length-2;i++){
            if(arrival[i]>end+100000000)break;
            // SurfaceTexture may have replaced the pending image while
            // the display thread was occupied.
            while(i+3<arrival.length && arrival[i+1]<=free)i++;
            if(withStalls && i>0 && arrival[i]-arrival[i-1]>28000000L && inside(arrival[i]))came=arrival[i];
            long now=Math.max(free,arrival[i]);clock.evaluate(now);
            int count=clock.begin(pts[i],now,hz);
            free=now+prep*1000L;clock.prepared(free);
            boolean first=true;
            for(int j=1;j<=count;j++){
                long deadline=clock.at(j)-clock.lead(j);
                long due=wake(deadline,free,first);
                long next=arrival[i+1];
                if(due>next && !(first && due==free)){
                    if(!clock.finish(j,Math.max(next,free)) || due>arrival[i+2]){
                        clock.missed(count-j+1);break;
                    }
                }
                int cursor=clock.due(j,due);
                clock.missed(cursor-j);j=cursor;
                long slot=Math.max(clock.at(j),due);
                long cost=350000L+timers.nextInt(200001);
                free=due+cost;
                clock.swapped(slot,cost+(first?prep*1000L:0));first=false;
                long available=Math.max(slot,free);
                record(due,available);
                if(j==count && inside(arrival[i])){
                    retained++;
                    long delay=available-arrival[i];
                    peak=Math.max(peak,delay);lag+=delay;
                    agePeak=Math.max(agePeak,available-pts[i]*1000);
                    if(lastFrameEnd>0)endpointMax=Math.max(endpointMax,available-lastFrameEnd);
                    lastFrameEnd=available;
                }
                if(j==count && came>0 && available-pts[i]*1000L<maxFreshAge){
                    afterTotal+=available-came;burstEvents++;came=0;
                }
            }
        }
        for(long slot:last)longest=Math.max(longest,(int)(bins-1-slot));
        int slotsPerSecond=(int)Math.round(hz);
        for(int n:bySecond)roughest=Math.max(roughest,PHASES*slotsPerSecond-n);
        lost=originals-retained;
    }
    private static void exercise(int seconds,int source,int cost,int jitter,boolean stall,boolean fractional,float rate){
        double input=fractional?source/1.001:source;
        MotionBench b=new MotionBench(seconds,87001+source,input,rate,cost,jitter,stall);
        b.run();
        double avg=b.unique/(double)PHASES/seconds;
        double minimum=Math.round(rate)-b.roughest/(double)PHASES;
        double wait=b.lag/1e6/Math.max(1,b.retained);
        double recovery=b.burstEvents==0?-1:b.afterTotal/(double)b.burstEvents/1e6;
        System.out.printf(Locale.US,"%.3f,%.2f,%d,%d,%s,%d,%d,%.3f,%.3f,%.3f,%d,%.3f,%.3f,%d,%d,%.3f,%.3f,%.3f%n",
            input,rate,cost,jitter,stall,b.originals,b.lost,b.submits/(double)seconds,
            avg,minimum,b.longest,wait,b.peak/1e6,b.clock.target(),
            b.burstEvents,recovery,b.agePeak/1e6,b.endpointMax/1e6);
        if(!stall && jitter<=3200 && seconds>=60 &&
           (b.lost>0 || avg<rate-.25 || b.longest>1 || wait>1000.0/input+4 ||
            b.peak/1e6>1000.0/input+9 || b.clock.target()!=240))
            throw new AssertionError("Cadence regression on a bounded replay");
        if(stall && seconds>=300 && (b.burstEvents<seconds/10 || recovery<0 || recovery>16 ||
           b.endpointMax>42000000 || avg<238))
            throw new AssertionError("Slow recovery after packet stalls");
    }
    public static void main(String[] args){
        int seconds=args.length==0?300:Integer.parseInt(args[0]);
        if(seconds<1 || seconds>3600)throw new IllegalArgumentException("duration");
        System.out.println("source,hz,prepareUs,jitterUs,stalls,received,lost,swapsPerSec,idealSlotsPerSec,worstSecond,longestHoleTicks,meanWaitMs,maxWaitMs,goal,bursts,meanCatchUpMs,maxImageAgeMs,longestOriginalGapMs");
        for(int fps:new int[]{120,60}){
            for(int jitter:new int[]{0,1600,3200,4300,5600}){
                exercise(seconds,fps,700,jitter,false,false,240);
                exercise(seconds,fps,2400,jitter,false,false,240);
            }
            exercise(seconds,fps,700,1600,false,true,239.76f);
            exercise(seconds,fps,700,1600,false,true,240);
            exercise(seconds,fps,700,1600,false,false,239.76f);
            exercise(seconds,fps,700,1600,true,false,240);
        }
    }
}
