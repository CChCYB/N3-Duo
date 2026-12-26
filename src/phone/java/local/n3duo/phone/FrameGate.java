package local.n3duo.phone;

/** Single capture-thread ledger. A receive receipt frees network capacity only.
 * A display receipt retires all older draws, including skipped decoder output.
 * Never discard an encoded reference frame in order to catch up. */
final class FrameGate {
    static final class Draw {
        final long stamp;
        final boolean repeat;
        long encoded;
        Draw(long time,boolean extra){stamp=time;repeat=extra;}
    }
    private final Draw[] slots=new Draw[8];
    private long next,step,received,shown,latest,extra,lastOutput,suspectAt;
    private int count,limit,depth,tails;
    private long deliveryUs;
    long missing,displayDelay=-1;
    void reset(int fps){
        remove(count);
        received=shown=latest=extra=lastOutput=suspectAt=deliveryUs=0;tails=0;displayDelay=-1;
        rate(fps);
    }
    void rate(int fps){
        step=1000000L/Math.max(1,fps);next=0;
        limit=fps>120?4:fps>60?3:2;
        depth=fps>120?6:fps>60?4:3;
    }
    int pending(){return count;}
    int sending(){
        int n=count;
        while(n>0 && slots[count-n].stamp<=received)n--;
        return n;
    }
    long age(long now){
        for(int i=0;i<count;i++)if(!slots[i].repeat)return Math.max(0,now-slots[i].stamp);
        return 0;
    }
    int originals(){
        int n=0;
        for(int i=0;i<count;i++)if(!slots[i].repeat)n++;
        return n;
    }
    boolean queued(boolean newer){
        int n=originals();
        // A single UI update can sit alone during codec warm-up. Delayed
        // copies of that same frame must not look like a queue of new input.
        return n>=2 || (newer && n>0);
    }
    long encoderAge(long now){
        for(int i=0;i<count;i++)if(slots[i].encoded==0)return Math.max(0,now-slots[i].stamp);
        return 0;
    }
    long transportAge(long now){
        for(int i=0;i<count;i++)if(slots[i].encoded>0 && slots[i].stamp>received)return Math.max(0,now-slots[i].encoded);
        return 0;
    }
    boolean full(){return sending()>=limit || count>=depth;}
    long waitUs(long now){return Math.max(0,next-now-Math.min(step/6,1300));}
    boolean reserve(long now){return reserve(now,false);}
    boolean reserve(long now,boolean repeat){
        if(now<=0 || waitUs(now)>0 || sending()>=limit || count>=depth+(repeat?1:0) ||
           (count>0 && now<=slots[count-1].stamp))return false;
        slots[count++]=new Draw(now,repeat);
        if(repeat){extra=now;tails++;}
        else{latest=now;tails=0;}
        next=Math.max(next+step,now+step-step/5);
        return true;
    }
    private void remove(int n){
        if(n==0)return;
        System.arraycopy(slots,n,slots,0,count-n);
        for(int i=count-n;i<count;i++)slots[i]=null;
        count-=n;
    }
    // Most encoders mirror EGL timestamps. Keep using our own monotonic
    // tokens when a device rewrites the PTS. A newer exact match also
    // retires draws that the encoder chose not to emit.
    Draw encoded(long pts,long now){
        int first=0;
        while(first<count && slots[first].encoded>0)first++;
        if(first==count)return null;
        int j=first;
        for(int i=first;i<count;i++){
            long offset=pts-slots[i].stamp;
            if(offset>=-1000 && offset<=1000){j=i;break;}
        }
        if(j>first){
            int n=j-first;
            System.arraycopy(slots,j,slots,first,count-j);
            for(int i=count-n;i<count;i++)slots[i]=null;
            count-=n;missing+=n;
        }
        Draw f=slots[first];f.encoded=now;suspectAt=0;return f;
    }
    private int index(long stamp){
        for(int i=0;i<count;i++)if(slots[i].stamp==stamp && slots[i].encoded>0)return i;
        return -1;
    }
    boolean acknowledge(long stamp){
        if(stamp<=received || index(stamp)<0)return false;
        received=stamp;suspectAt=0;return true;
    }
    boolean presented(long stamp,long now){
        if(stamp<=shown || stamp>now)return false;
        int i=index(stamp);
        if(i<0)return false;
        // A decoder can submit the copy together with its original. Count
        // the original once, and ignore late receipts for standalone copies.
        displayDelay=-1;
        for(int j=i;j>=0;j--)if(!slots[j].repeat){displayDelay=now-slots[j].stamp;break;}
        if(displayDelay>=0){
            long sample=Math.min(600000L,displayDelay);
            deliveryUs=deliveryUs==0?sample:(deliveryUs*3+sample)/4;
        }
        remove(i+1);shown=stamp;lastOutput=now;suspectAt=0;
        received=Math.max(received,stamp);
        return true;
    }
    // Some encoder/decoder pairs withhold one or two frames until their
    // next input. Only drain an idle original, and never a congested wire.
    boolean hasOriginal(){return latest>shown;}
    boolean drain(long now){
        if(!hasOriginal() || tails>=2 || sending()>=limit || count>depth)return false;
        if((received<latest && encoderAge(now)==0) || transportAge(now)>0)return false;
        return tails==0? now-latest>=Math.max(42000L,step*2) : now-extra>=90000L;
    }
    // If the decoder has accepted everything but has not shown any
    // progress, one fresh key frame is cheaper than replacing the encoder.
    boolean needsKey(long now){
        if(!hasOriginal() || sending()!=0 || count==0)return false;
        long grace=Math.max(originals()>=2?320000L:760000L,deliveryUs*3);
        return age(now)>grace && now-lastOutput>grace;
    }
    void retireDelivered(){
        if(sending()!=0)return;
        remove(count);latest=shown;next=extra=suspectAt=0;tails=0;
    }
    // A delayed watchdog tick can run before queued codec callbacks after
    // a UI transition. Require another observation with no intervening
    // encoder output, receive receipt or display progress before restarting.
    boolean confirmStall(long now){
        boolean stuck=transportAge(now)==0 && ((encoderAge(now)>780000L && age(now)>780000L) || decoderStuck(now));
        if(!stuck){suspectAt=0;return false;}
        if(suspectAt==0 || now<suspectAt){suspectAt=now;return false;}
        return now-suspectAt>=Math.max(450000L,deliveryUs*2);
    }
    boolean decoderStuck(long now){
        return count>0 && latest>shown && received>=slots[0].stamp &&
            age(now)>Math.max(originals()>=2?650000L:1500000L,deliveryUs*3) &&
            now-lastOutput>600000L && sending()==0;
    }
}
