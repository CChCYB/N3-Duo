package local.n3duo.receiver;

/** Interpolate only between two known images. Sender timestamps give a
 * difference, never an absolute projector deadline. No free-running clock
 * invents work while the sender is idle. All deadlines are in local ns. */
public final class MotionCadence {
    public static final int MAX_SLOTS=10;
    private long stamp,arrival,lastSwap,first,period,window;
    private int ceiling,target,divisor=1,rendered,missed,slow,stress,good,slots;
    private double fraction;
    public int target(){return target;}
    public int slots(){return slots;}
    public long period(){return period;}
    public long at(int i){return first+(i-1)*period;}
    public int begin(long stampUs,long now,float hz){
        long gap=stampUs-stamp,since=now-arrival;
        boolean continuous=arrival!=0 && stamp>0 && since>=0 && since<110000000L;
        stamp=stampUs;arrival=now;
        int active=hz>=24 && hz<=1000?Math.min(240,Math.round(hz)):0;
        if(ceiling!=active){
            ceiling=active;divisor=1;good=stress=0;continuous=false;
            window=0;rendered=missed=slow=0;
        }
        int next=ceiling==0?0:Math.min(ceiling,Math.max(60,ceiling/divisor));
        if(next!=target){target=next;fraction=0;lastSwap=0;}
        period=target>0?Math.round(1e9/Math.min(hz,(float)target)):0;
        first=now;
        if(!continuous || target==0 || gap<3000 || gap>50000 || stampUs<=0){
            fraction=0;return slots=1;
        }
        // The extra presentation time cannot exceed a single incoming
        // frame interval. A late arrival never queues a second sequence.
        double duration=gap*1000.0/period;
        if(duration<=1.12){fraction=0;return slots=1;}
        double wanted=duration+fraction;
        int count=(int)Math.round(wanted);
        fraction=count<1 || count>MAX_SLOTS?0:wanted-count;
        slots=Math.max(1,Math.min(MAX_SLOTS,count));
        if(slots>1 && lastSwap>0)first=Math.max(now,Math.min(now+period,lastSwap+period));
        return slots;
    }
    public int due(int planned,long now){
        if(period==0 || planned>=slots)return slots;
        long late=now-at(planned);
        if(late<period)return planned;
        return Math.min(slots,planned+(int)Math.min(MAX_SLOTS,late/period));
    }
    public void swapped(long when,long duration){
        lastSwap=when;rendered++;
        if(period>0 && duration>period*3/2)slow++;
    }
    public void missed(int n){missed+=Math.max(0,n);}
    public void evaluate(long now){
        if(window==0 || now<window){window=now;return;}
        if(now-window<1000000000L)return;
        int total=missed+rendered;
        // Throw away interpolation work first. Source frames are never
        // withheld to satisfy a synthesis quota.
        if(total>=24 && (missed*5>total || slow*4>rendered)){
            good=0;
            if(++stress>=2 && target>60){divisor=Math.min(4,divisor*2);stress=0;}
        }else if(total>=24 && missed*12<=total && slow*10<=rendered){
            stress=0;
            if(++good>=5){divisor=Math.max(1,divisor/2);good=0;}
        }else good=stress=0;
        rendered=missed=slow=0;window=now;
    }
}
