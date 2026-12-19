package local.n3duo.phone;

/** Bound pending work before the encoder. A blocked sender keeps one replaceable
 * texture. Encoded P-frames are never removed from their reference chain. */
final class FrameGate {
    private final long[] slots=new long[4];
    private long next,step;
    private int count,limit;
    void reset(int fps){
        count=0;next=0;
        step=1000000L/Math.max(1,fps);
        limit=fps>120?4:fps>60?3:2;
    }
    int pending(){return count;}
    long age(long now){return count>0?Math.max(0,now-slots[0]):0;}
    boolean full(){return count>=limit;}
    long waitUs(long now){return Math.max(0,next-now-Math.min(step/6,1300));}
    boolean reserve(long now){
        if(full() || waitUs(now)>0)return false;
        slots[count++]=now;
        next=Math.max(next+step,now+step-step/5);
        return true;
    }
    boolean acknowledge(long stamp){
        if(count==0 || stamp<slots[0] || stamp>slots[count-1])return false;
        int n=0;
        while(n<count && slots[n]<=stamp)n++;
        System.arraycopy(slots,n,slots,0,count-n);
        count-=n;
        return true;
    }
}
