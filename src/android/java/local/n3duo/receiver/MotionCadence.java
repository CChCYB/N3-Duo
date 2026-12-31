package local.n3duo.receiver;

/** Interpolate only between two known images. Sender timestamps give a
 * difference, never an absolute projector deadline. No free-running clock
 * invents work while the sender is idle. All deadlines are in local ns. */
public final class MotionCadence {
    public static final int MAX_SLOTS=10;
    private long stamp,arrival,lastSwap,first,period,window,recoveryUntil;
    private int ceiling,target,divisor=1,rendered,missed,slow,stress,good,slots,pressure;
    private double fraction,meanSlots;
    private boolean light,timed,singleCorrection;
    public boolean light(){return light;}
    public int target(){return target;}
    public int slots(){return slots;}
    public long period(){return period;}
    public long at(int i){return first+(i-1)*period;}
    public int begin(long stampUs,long now,float hz){
        return begin(stampUs,now,hz,true);
    }
    public int begin(long stampUs,long now,float hz,boolean scheduled){
        timed=scheduled;singleCorrection=false;
        long gap=stampUs-stamp,since=now-arrival;
        boolean continuous=arrival!=0 && stamp>0 && since>=0 && since<110000000L;
        stamp=stampUs;arrival=now;
        int active=hz>=24 && hz<=1000?Math.min(240,Math.round(hz)):0;
        if(ceiling!=active){
            ceiling=active;divisor=1;good=stress=pressure=0;continuous=false;light=false;
            window=0;rendered=missed=slow=0;
        }
        int next=ceiling==0?0:Math.min(ceiling,Math.max(60,ceiling/divisor));
        if(next!=target){target=next;meanSlots=fraction=0;recoveryUntil=lastSwap=0;}
        period=target>0?Math.round(1e9/Math.min(hz,(float)target)):0;
        first=now;
        if(!continuous || target==0 || gap<3000 || gap>50000 || stampUs<=0){
            recoveryUntil=0;meanSlots=0;fraction=0;return slots=1;
        }
        // Wall-time advanced much faster than the sender's timestamps.
        // Show the first available original immediately. In a short burst
        // after that gap, skip synthesis only on compressed arrivals.
        if(timed && target>=200){
            if(since-gap*1000L>18000000L){
                recoveryUntil=now+35000000L;
                fraction=0;return slots=1;
            }
            if(now<recoveryUntil && since<6200000L){
                fraction=0;return slots=1;
            }
        }
        // The two known pictures determine the interpolation count.
        // Never create a new group of frames during silence.
        double duration=gap*1000.0/period;
        if(duration<=1.12){meanSlots=fraction=0;return slots=1;}
        double wanted=duration+fraction;
        // A late capture followed by an early capture can otherwise
        // alternate 3 and 1 slots for an ordinary 120 -> 240 stream.
        // Keep the residual, so a real rate change still takes effect.
        if(meanSlots==0 || Math.abs(meanSlots-duration)>1.5)meanSlots=duration;
        else meanSlots+=(duration-meanSlots)*0.13;
        int held=(int)Math.round(meanSlots);
        boolean regular=timed && target>=200 && held>1 && Math.abs(meanSlots-held)<=0.15;
        // Near an integer ratio the previous group may have contained
        // a single phase correction (e.g. 120 -> 239.76). Do not let
        // that correction bias all subsequent rounding decisions.
        int anchor=regular?held:slots;
        double margin=regular?.93:.72;
        int count=anchor>0 && Math.abs(wanted-anchor)<margin?anchor:(int)Math.round(wanted);
        fraction=count<1 || count>MAX_SLOTS?0:wanted-count;
        slots=Math.max(1,Math.min(MAX_SLOTS,count));
        // Keep the next slot on the previous presentation grid. Resetting
        // it to each early packet can bunch two submissions into one scan.
        // Bound the extra delay even on a slow projector.
        singleCorrection=regular && slots==1;
        if((slots>1 || regular) && lastSwap>0){
            long room=timed && target>=200?Math.min(2*period,7800000L):Math.min(period,4200000L);
            first=Math.max(now,Math.min(now+room,lastSwap+period));
        }
        return slots;
    }
    // A single early callback can wait for the original and, at most,
    // its last intermediate. Never hold back a second incoming picture.
    public boolean finish(int cursor,long incoming){
        if(!timed || target<200 || (slots<2 && !singleCorrection) ||
           cursor<Math.max(1,slots-1) || cursor>slots)return false;
        long ahead=at(slots)-incoming;
        return ahead>-period && ahead-lead(slots)<=5500000L;
    }
    // Make room for preparation and a short swap, without moving the
    // whole group along when the GPU is already a refresh behind.
    public void prepared(long ready){
        if(timed && target>=200 && slots>1 && ready>=arrival && ready-arrival<period)
            first=Math.max(first,Math.min(ready+450000L,arrival+Math.min(3100000L,period*3/4)));
    }
    // The endpoint is a simple texture blit. At high refresh submit it
    // a little earlier, with the original presentation timestamp intact,
    // so a slightly early packet cannot cancel the last real image.
    public long lead(int index){
        return target>120 && (singleCorrection || slots>1) && index==slots ?
            Math.min(3500000L,period*5/6):Math.min(2400000L,period/2);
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
        boolean strain=target>=200 && total>=90 && (missed*40>=total || slow*16>=rendered);
        if(!strain)pressure=0;
        if(total>=24 && (missed*5>total || slow*4>rendered)){
            good=0;
            // Reduce only the motion grid before surrendering refreshes.
            if(!light){light=true;stress=0;}
            else if(target>60 && ++stress>=2){divisor=Math.min(4,divisor*2);stress=0;}
        }else if(strain){
            // A few missed slots every second are already visible at 240 Hz.
            // Keep the target, use a cheaper motion estimate after two
            // consecutive windows and restore it after sustained headroom.
            good=stress=0;
            if(++pressure>=2){light=true;pressure=2;}
        }else if(total>=24 && missed*12<=total && slow*10<=rendered){
            stress=0;
            if(++good>=5 && divisor>1){divisor/=2;good=0;}
            else if(good>=12){light=false;good=0;}
        }else good=stress=0;
        rendered=missed=slow=0;window=now;
    }
}
