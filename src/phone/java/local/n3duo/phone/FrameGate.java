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
    // Size the flight window from a low percentile of recent receipts.
    // Constant network transit is not decoder backlog. A burst of delayed
    // ACKs must not inflate the window, or the queue would feed on itself.
    private static final class Window {
        final long[] samples=new long[12],scratch=new long[12];
        int base,cap,current,count,shrinking;
        void reset(int low,int high){base=current=low;cap=high;count=shrinking=0;}
        void observe(long us,long step){
            if(us<=0)return;
            if(us>90000){current=base;count=shrinking=0;return;}
            samples[count%samples.length]=us;count++;
            if(count<8 || count%4!=0)return;
            int n=Math.min(count,samples.length);
            System.arraycopy(samples,0,scratch,0,n);
            java.util.Arrays.sort(scratch,0,n);
            // Cover ordinary jitter without following a growing decode
            // queue. One burst can add at most half a frame to the estimate.
            long stable=Math.min(scratch[n/3]+step/2,scratch[n*5/6]);
            int want=Math.min(cap,Math.max(base,(int)((stable+step-1+Math.min(1400,step/6))/step)));
            if(want>=current)shrinking=0;
            if(want>current)current++;
            else if(want<current && ++shrinking>=3){current--;shrinking=0;}
        }
    }
    private final Window receiveWindow=new Window(),outputWindow=new Window();
    private final Draw[] slots=new Draw[17];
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
        receiveWindow.reset(limit,Math.max(limit,Math.min(12,(fps*48+999)/1000)));
        outputWindow.reset(depth,Math.max(depth,Math.min(16,(fps*67+999)/1000)));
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
    boolean acknowledge(long stamp){return acknowledge(stamp,stamp);}
    boolean acknowledge(long stamp,long now){
        if(stamp<=received || stamp>now)return false;
        int i=index(stamp);
        if(i<0)return false;
        if(!slots[i].repeat){
            receiveWindow.observe(now-stamp,step);limit=receiveWindow.current;
        }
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
            if(!slots[i].repeat){
                outputWindow.observe(displayDelay,step);depth=outputWindow.current;
                // Some peers send only a cumulative display receipt.
                if(stamp>received){receiveWindow.observe(displayDelay,step);limit=receiveWindow.current;}
            }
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
    private long drainAt(){
        if(tails>0)return extra+90000L;
        // Some encoders do not emit the very first isolated screen until
        // another input arrives. Never accelerate copies during motion.
        boolean first=shown==0 && count==1;
        return latest+Math.max(first?24000L:42000L,step*2);
    }
    long pollMs(long now){
        if(count!=1 || tails>=2 || !hasOriginal() || transportAge(now)>0)return 35;
        long us=drainAt()-now;
        return us>0?Math.min(35,(us+999)/1000):35;
    }
    boolean drain(long now){
        if(!hasOriginal() || tails>=2 || sending()>=limit || count>depth)return false;
        if((received<latest && encoderAge(now)==0) || transportAge(now)>0)return false;
        return now>=drainAt();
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
