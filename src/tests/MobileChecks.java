package local.n3duo.phone;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import local.n3duo.shared.Wire;
import local.n3duo.receiver.OutputClock;
import local.n3duo.receiver.DisplayFit;
import local.n3duo.receiver.MotionCadence;
import local.n3duo.receiver.MotionHealth;
import local.n3duo.receiver.MotionStats;
import local.n3duo.receiver.PresentTrace;

/** Deterministic host checks. No Android device or network is contacted. */
public final class MobileChecks {
    static int checks;
    static void require(boolean ok,String note){
        if(!ok)throw new AssertionError(note);checks++;
    }
    static void displayFit(){
        require(DisplayFit.limitSurface(1920,1080,3840,2160),"no 4K shading for 1080p input");
        require(DisplayFit.limitSurface(864,1920,972,2160),"preserve portrait resolution inside UHD");
        require(!DisplayFit.limitSurface(1920,1080,1920,1080),"native-sized motion uses layout");
        require(!DisplayFit.limitSurface(864,1920,486,1080),"keep downscaled portrait viewport");
        require(!DisplayFit.limitSurface(1920,1080,486,1080),"avoid stale portrait geometry");
        require(!DisplayFit.limitSurface(0,0,1920,1080),"ignore missing source dimensions");
        for(int[] size:new int[][]{{864,1920},{1080,1920},{720,1280},{540,960}}){
            int w=size[0],h=size[1];
            require(!DisplayFit.changed(w,h,h,w),"rotate without resetting the projector mode");
            require(DisplayFit.changed(w,h,3840,2160),"detect resolution switch");
            for(int i=0;i<2;i++){
                require(DisplayFit.prefer(w,h,1920,1080,240,3840,2160,60),"fast 1080p fits");
                require(!DisplayFit.prefer(w,h,3840,2160,60,1920,1080,240),"avoid slow UHD fallback");
                require(DisplayFit.prefer(w,h,3840,2160,120,1920,1080,120),"same Hz preserves more pixels");
                int t=w;w=h;h=t;
            }
        }
        require(!DisplayFit.prefer(864,1920,1280,720,240,1920,1080,120),"keep full HD");
        require(!DisplayFit.prefer(3840,2160,1920,1080,240,3840,2160,60),"preserve actual UHD");
        require(DisplayFit.prefer(2160,3840,1920,1080,60,1280,720,240),"if no mode fits, prefer larger surface");
    }
    static void outputClock(){
        require(OutputClock.interval(60,240)==0,"preserve low-rate delivery");
        require(OutputClock.interval(240,0)==0 && OutputClock.interval(240,60)==0,"no high-rate pacing on an unknown or slow display");
        for(int fps:new int[]{90,100,120,144,165,180,200,240}){
            OutputClock clock=new OutputClock();
            long period=OutputClock.interval(fps,fps);
            long at=60000000000L;
            for(int i=0;i<fps*4;i+=2,at+=2*period){
                require(!clock.merge(at,period,3),"first decoded frame");
                require(clock.release(at,period)==at,"first frame now");
                require(!clock.merge(at,period,2),"avoid throwing away every other frame");
                require(clock.release(at,period)==at+period,"second frame one display slot later");
                require(clock.merge(at,period,4),"third immediately queued frame would increase latency");
            }
            require(clock.merge(at,period,8),"deep decoder queue catches up");
            for(int i=0;i<200;i++){
                long next=clock.release(at+i*10000,period);
                require(next>=at+i*10000 && next<=at+i*10000+period+period/4,"bounded burst");
            }
            at+=2900000000L;
            require(clock.release(at,period)==at,"resume without old frame debt");
        }
    }
    static void gate(int fps,int limit){
        final long period=1000000L/fps,start=10000000L,stop=start+2000000L,end=stop+500000L;
        FrameGate g=new FrameGate();g.reset(fps);
        Deque<Long> acks=new ArrayDeque<>();
        int last=-1,skipped=0,peak=0,firstAfter=-1,sent=0;
        for(int n=0;n<fps*5;n++){
            long now=start+n*period;
            while(!acks.isEmpty() && (now<stop || now>=end) && now-acks.peek()>=7000){
                long token=acks.remove();
                require(g.acknowledge(token),"ordered ack");
                require(g.presented(token,now),"ordered output");
            }
            if(g.reserve(now)){
                require(g.encoded(now,now+500).stamp==now,"encoder mapping");
                acks.add(now);last=n;sent++;
                if(firstAfter<0 && now>=end)firstAfter=n;
            }else skipped++;
            require(g.pending()==acks.size() && g.pending()<=limit,"bounded");
            require(!g.acknowledge(now+1),"future ack");
            peak=Math.max(peak,g.pending());
        }
        require(last==fps*5-1,"must recover");
        require(firstAfter==(end-start+period-1)/period,"resume with current frame");
        require(peak==limit && skipped>0,"stalled path exercised");
        g.reset(fps);
        require(g.pending()==0 && !g.acknowledge(start),"ignore old orientation");
        System.out.printf(Locale.US,"target=%d  input=%d  forwarded=%d  coalesced=%d  maxOutstanding=%d  recoveryLagFrames=0%n",fps,fps*5,sent,skipped,peak);
    }
    static byte[] packet(Wire.Packet p)throws Exception{
        ByteArrayOutputStream stream=new ByteArrayOutputStream();
        p.send(new DataOutputStream(stream));return stream.toByteArray();
    }
    static Wire.Packet read(byte[] raw,boolean audio)throws Exception{
        return Wire.read(new DataInputStream(new ByteArrayInputStream(raw)),audio);
    }
    static void reject(byte[] raw,boolean allow)throws Exception{
        try{read(raw,allow);throw new AssertionError("invalid packet accepted");}
        catch(IOException expected){checks++;}
    }
    static void media()throws Exception{
        ByteBuffer c0=ByteBuffer.wrap(new byte[]{1,2,3,4});c0.position(1);
        Wire.Packet config=Wire.config(576,1280,120,c0,ByteBuffer.wrap(new byte[]{5,6}));
        Wire.Format f=new Wire.Format(read(packet(config),true).bytes);
        require(f.width==576 && f.height==1280 && f.fps==120,"size");
        require(f.fits(1280,720,120,0) && !f.fits(1920,1080,60,0),"portrait phone");
        for(int fps:new int[]{30,60}){
            Wire.Format u=new Wire.Format(Wire.config(3840,2160,fps,c0,null).bytes);
            require(u.fits(3840,2160,60,60),"UHD accepted");
            require(!u.fits(1920,1080,60,0),"UHD requires capability");
            require(u.fits(1920,1080,60,30)==(fps==30),"UHD negotiated rate");
            require(!u.fits(3840,2160,fps-1,60),"session fps limit");
        }
        for(int[] v:new int[][]{{3840,2160,61},{3840,2000,60},{2160,3840,30},{4096,2160,30}}){
            try{new Wire.Format(Wire.config(v[0],v[1],v[2],c0,null).bytes);throw new AssertionError("invalid UHD");}
            catch(IOException expected){checks++;}
        }
        require(f.csd0.get()==2 && f.csd1.get()==5 && c0.position()==1,"avc csd");
        for(int fps:new int[]{60,75,90,100,120,144,165,180,200,240}){
            for(int h:new int[]{720,1080}){
                Wire.Format mode=new Wire.Format(Wire.config(h*16/9,h,fps,c0,null).bytes);
                require(mode.fits(1920,1080,240,0) && !mode.fits(1920,1080,fps-1,60),"HD high rate");
            }
        }
        for(int kind:new int[]{Wire.VIDEO,Wire.KEY,Wire.REPEAT_VIDEO,Wire.REPEAT_KEY}){
            Wire.Packet p=read(packet(new Wire.Packet(kind,1,new byte[]{1})),false);
            require(p.repeat()==(kind==10||kind==11),"repeated sample");
            require(p.key()==(kind==3||kind==11),"repeated key flag");
            reject(packet(new Wire.Packet(kind,0,new byte[]{1})),false);
            reject(packet(new Wire.Packet(kind,1,new byte[0])),false);
        }
        for(int on:new int[]{0,1})
            require(read(packet(new Wire.Packet(Wire.METER,on,new byte[0])),false).stamp==on,"display meter");
        for(int bad:new int[]{-1,2,60,240})reject(packet(new Wire.Packet(Wire.METER,bad,new byte[0])),true);
        reject(packet(new Wire.Packet(Wire.METER,1,new byte[1])),true);
        byte[] bytes=new byte[Wire.PCM_BYTES];
        byte[] valid=packet(new Wire.Packet(Wire.PCM,1,bytes));
        require(read(valid,true).stamp==1,"audio sequence");
        reject(packet(new Wire.Packet(Wire.PCM,0,bytes)),true);
        for(int blocks=1;blocks<=4;blocks++){
            byte[] combined=new byte[Wire.PCM_BYTES*blocks];
            Arrays.fill(combined,(byte)blocks);
            Wire.Packet p=read(packet(new Wire.Packet(Wire.PCM,blocks,combined)),true);
            require(p.stamp==blocks && Arrays.equals(p.bytes,combined),"audio batch contents");
            Wire.Packet dedup=Wire.audio(blocks,combined);
            require(dedup.kind==Wire.DUAL_MONO && dedup.bytes.length*2==combined.length,"identical channels");
            require(Arrays.equals(read(packet(dedup),true).bytes,combined),"dual mono reconstruction");
            reject(packet(dedup),false);
            combined[combined.length-1]++;
            require(Wire.audio(blocks,combined).kind==Wire.PCM,"distinct channels stay lossless");
            require(p.stamp==blocks && p.bytes.length==combined.length,"block sequence");
        }
        reject(packet(new Wire.Packet(Wire.PCM,4,new byte[Wire.PCM_BYTES*5])),true);
        reject(packet(new Wire.Packet(Wire.PCM,2,new byte[Wire.PCM_BYTES+1])),true);
        reject(valid,false);
        reject(Arrays.copyOf(valid,valid.length-1),true);
        reject(packet(new Wire.Packet(9,33,bytes)),true);
        byte[] bad=packet(new Wire.Packet(Wire.VIDEO,3,new byte[8]));
        ByteBuffer.wrap(bad).putInt(9,Integer.MAX_VALUE);reject(bad,true);
        ByteBuffer.wrap(bad).putInt(9,-1);reject(bad,true);
        for(int badSize:new int[]{-1,2048,Integer.MAX_VALUE}){
            ByteBuffer.wrap(config.bytes).putInt(0,badSize);
            try{new Wire.Format(config.bytes);throw new AssertionError("bad shape");}
            catch(IOException expected){checks++;}
        }
        require(!Wire.hasSignal(bytes),"silence");
        bytes[0]=-31;bytes[1]=-1;require(!Wire.hasSignal(bytes),"quiet");
        bytes[0]=-32;require(Wire.hasSignal(bytes),"negative signal");
        bytes[0]=32;bytes[1]=0;require(Wire.hasSignal(bytes),"positive signal");
        byte[] signal=PlaybackTone.complete();
        require(signal.length==Wire.CHIME_BYTES && Wire.hasSignal(signal),"full chime");
        Wire.Packet chime=new Wire.Packet(Wire.CHIME,10000,signal);
        require(Arrays.equals(signal,read(packet(chime),true).bytes),"chime delivered as one unit");
        reject(packet(chime),false);
        reject(packet(new Wire.Packet(Wire.CHIME,10000,new byte[10])),true);
        for(int i=0;i<signal.length;i+=4){
            require(signal[i]==signal[i+2] && signal[i+1]==signal[i+3],"stereo chime");
        }
        Random r=new Random(14);
        for(int i=0;i<1200;i++){
            int size=1+r.nextInt(32000);
            byte[] frame=new byte[size];r.nextBytes(frame);
            int kind=i%60==0?Wire.KEY:Wire.VIDEO;
            Wire.Packet p=read(packet(new Wire.Packet(kind,1+i,frame)),false);
            require(p.kind==kind && p.stamp==1+i && Arrays.equals(frame,p.bytes),"media roundtrip");
        }
        System.out.println("Codec configuration, 1200 packets, silence and bad input checks passed");
    }
    static void sound(){
        PlaybackTone t=new PlaybackTone();
        require(!t.active() && t.sample()==0,"no automatic audio");
        t.start();
        for(int hz:new int[]{620,880}){
            int count=0,prev=0,max=0;
            for(int i=0;i<14400;i++){
                int y=t.sample();
                if(prev<=0 && y>0)count++;
                max=Math.max(max,Math.abs(y));prev=y;
                if(i>=12000)require(y==0,"note gap");
            }
            require(max<=3300 && max>=3280 && count*4==hz,"tone frequency");
            System.out.println("Opt-in chime "+count*4+" Hz, peak="+max);
        }
        require(!t.active() && t.sample()==0,"automatic tone stop");
    }
    static void rtcSound(){
        local.n3duo.receiver.RtcSound r=new local.n3duo.receiver.RtcSound();
        r.observe(0,0,0,0,0);
        require(!r.current(0) && !r.recent(0),"no packets");
        for(int i=1;i<=60;i++){
            r.observe(i*1000L,i*50L,i*1e-8,i,.0002);
            require(!r.current(i*1000L),"quiet opus floor");
        }
        r.observe(61000,3050,.0003,61,0);
        require(r.current(61000) && r.recent(61000),"short sound between two readings");
        r.observe(65100,3050,.0003,61,.01);
        require(!r.current(65100) && r.recent(65100),"do not latch stale audio levels");
        require(!r.recent(91000),"forget history");
        r.observe(92000,3100,.0003,62,.02);
        require(r.current(92000),"instantaneous level");
        r.observe(93000,10,0,.2,0);
        require(!r.current(93000) && !r.recent(93000),"reset RTP source");
    }
    static void delivery(){
        for(int fps:new int[]{30,60,90,120,144,240}){
            FrameGate g=new FrameGate();g.reset(fps);
            long start=42000000L,step=1000000L/fps,last=0;
            int high=0;
            for(int i=0;i<fps*2;i++){
                long t=start+i*step;
                if(g.reserve(t)){
                    FrameGate.Draw f=g.encoded(t,t+1000);
                    require(f.stamp==t && !f.repeat,"encoded unique original");
                    require(g.acknowledge(t),"receive frees network only");
                    require(!g.acknowledge(t),"duplicate input receipt");
                    high++;last=t;
                }
            }
            int expected=fps>120?6:fps>60?4:3;
            require(high==expected && g.sending()==0 && g.pending()==expected,"bound output across fast input ACKs");
            long now=start+2000000;
            require(g.decoderStuck(now) && g.drain(now),"detect downstream stall");
            require(g.reserve(now,true),"one marked drain past the limit");
            require(g.encoded(now,now+1).repeat && g.acknowledge(now),"tagged drain accepted");
            require(!g.drain(now+1000000),"no endless repeats");
            require(!g.presented(last+1,now+2),"reject foreign stamps");
            require(g.presented(now,now+10) && g.pending()==0 && !g.presented(now,now+11),"cumulative display receipt");
            require(g.reserve(now+step),"newest texture immediately after unblock");
            System.out.printf(Locale.US,"display stall: target=%d pending=%d (unbounded receive-only simulation=%d) recovery lag=0 source frames%n",fps,high,2*fps);
        }
        FrameGate cold=new FrameGate();cold.reset(120);
        require(cold.reserve(1000000) && !cold.drain(1023999) && cold.drain(1024000),
            "an isolated cold image must not wait for two 35 ms polls");
        require(cold.pollMs(1005000)==19,"schedule the first check relative to the draw");
        require(cold.encoded(1000000,1010000)!=null && !cold.drain(1100000),
            "never duplicate a first image blocked in transit");
        require(cold.acknowledge(1000000,1020000) && cold.drain(1024000),"tagged decoder warm-up only");
        require(cold.presented(1000000,1025000) && !cold.drain(1050000),"cold drain ends on receipt");
        cold.reset(60);
        require(cold.reserve(1000000) && !cold.drain(1030000) && cold.drain(1033333),
            "respect the lower capture rate at startup");
        cold.reset(120);
        require(cold.reserve(1000000) && cold.reserve(1009000) && !cold.drain(1034000),
            "do not add startup copies to a live burst");
        FrameGate g=new FrameGate();g.reset(120);
        require(g.reserve(1000000) && g.reserve(1010000) && g.reserve(1020000),"3 draws");
        require(!g.acknowledge(1000000),"no premature ACK");
        require(g.encoded(1010000,1021000).stamp==1010000 && g.missing==1,"missing codec sample");
        require(g.encoded(1020500,1023000).stamp==1020000,"rounded pts");
        require(g.encoded(1021000,1024000)==null,"no duplicate callback");
        require(g.presented(1020000,1030000) && g.pending()==0,"render before input");
        require(!g.acknowledge(1020000),"old input ignored");
        require(g.reserve(2000000) && g.encoded(0,2000300).stamp==2000000,"vendor timestamp rewrite");
        require(g.transportAge(2100000)==99700 && !g.drain(2100000),"do not drain on blocked transport");
        require(g.acknowledge(2000000) && !g.drain(2030000) && g.drain(2050000),"isolated tap drain");
        require(g.presented(2000000,2051000) && !g.drain(2100000),"no idle duplicate after output");
        require(g.reserve(2200000) && g.encoderAge(3100000)==900000,"encoder hang");
        g.reset(60);
        // An idle decoder holds two optional copies for a long time. They
        // must never count as real latency or force a reset on the next tap.
        for(int i=0;i<3;i++){
            long token=4000000+i*120000;
            if(i>0)require(g.drain(token),"bounded two-frame hold");
            require(g.reserve(token,i>0) && g.encoded(token,token+1000)!=null && g.acknowledge(token),"decoder test draw");
        }
        require(!g.drain(4400000) && g.presented(4000000,4250000),"drain stops after two copies");
        require(g.displayDelay==250000 && g.originals()==0 && g.age(6000000)==0,"do not count old drain copies");
        require(!g.queued(true),"old repeats are not pressure");
        require(g.reserve(7000000) && g.encoded(7000000,7000100)!=null && g.acknowledge(7000000),"first tap after idle");
        require(!g.queued(false) && g.queued(true),"wait for a new original before cutting quality");
        require(!g.decoderStuck(7000500) && g.presented(4240000,7004000) && g.displayDelay<0,"late copy does not cause recovery or inflate delay");
        require(g.presented(7000000,7020000) && g.displayDelay==20000,"actual click latency");
        require(g.reserve(8000000) && !g.acknowledge(8000000),"reopen boundary pending");
        require(!g.confirmStall(8900000) && !g.confirmStall(9250000),"avoid timer false positive");
        require(g.encoded(8000000,9280000)!=null && !g.confirmStall(9440000),"encoder callback wins");
        require(g.acknowledge(8000000) && !g.confirmStall(9600000),"new receipt cancels recovery");
        require(g.confirmStall(10100000),"persistent decoder hang triggers recovery");
        require(g.presented(8000000,10101000) && !g.confirmStall(10200000),"display recovers");
        g.reset(60);
        require(g.encoderAge(9000000)==0 && !g.presented(8000000,9000000),"restart boundary");
        require(g.reserve(11000000) && g.encoded(11000000,11000100)!=null,"key recovery first draw");
        require(!g.needsKey(12000000),"do not send a key over a blocked network");
        g.retireDelivered();
        require(g.pending()==1 && g.acknowledge(11000000),"in-flight history intact");
        require(!g.needsKey(11400000) && g.needsKey(11800000),"stalled tap requests fresh key first");
        g.retireDelivered();
        require(g.pending()==0 && !g.presented(11000000,12000000),"ignore retired receipt");
        require(g.reserve(12000000) && g.encoded(12000000,12000300)!=null && g.presented(12000000,12510000),"slow path measurement");
        for(long t:new long[]{13000000,13020000}){
            require(g.reserve(t) && g.encoded(t,t+300)!=null && g.acknowledge(t),"slow path draw");
        }
        require(!g.needsKey(13900000) && !g.decoderStuck(13900000),"short spike on slow decoder");
        require(g.needsKey(14700000) && !g.confirmStall(14700000) && g.confirmStall(15800000),"persistent slow decoder still restarts");
    }
    // A scrolling source with two receipt streams, no packet loss, optional
    // jitter and a finite decoder service rate. Drain and check every picture.
    static int transit(int fps,int acceptedUs,int shownUs,boolean expectFast){
        return transit(fps,acceptedUs,shownUs,expectFast,0,1,0);
    }
    static int transit(int fps,int acceptedUs,int shownUs,boolean expectFast,int jitter,int serviceUs,int seed){
        FrameGate gate=new FrameGate();gate.reset(fps);
        ArrayDeque<long[]> received=new ArrayDeque<>(),shown=new ArrayDeque<>();
        Random rnd=new Random(seed);
        int sent=0,max=0,high=0,total=0,complete=0;
        long epoch=4000000,rx=epoch,display=epoch;
        for(int i=0;i<=fps*11;i++){
            boolean drain=i==fps*11;
            long at=drain?Long.MAX_VALUE:epoch+i*1000000L/fps;
            while(!received.isEmpty() && received.peek()[1]<=at){
                long[] t=received.remove();
                require(gate.acknowledge(t[0],t[1]),"in-order delayed input");
            }
            while(!shown.isEmpty() && shown.peek()[1]<=at){
                long[] t=shown.remove();
                require(gate.presented(t[0],t[1]),"in-order delayed display");complete++;
            }
            if(drain)break;
            int delta=rnd.nextInt(jitter*2+1)-jitter;
            if(!gate.full() && gate.reserve(at)){
                require(gate.encoded(at,at+1000)!=null,"encoded for round trip");
                rx=Math.max(rx+1,at+acceptedUs+delta);
                display=Math.max(display+serviceUs,at+shownUs+delta);
                received.add(new long[]{at,rx});shown.add(new long[]{at,display});total++;
                if(i>=fps)sent++;
            }
            high=Math.max(high,gate.sending());max=Math.max(max,gate.pending());
        }
        require(complete==total && gate.pending()==0 && received.isEmpty() && shown.isEmpty(),"no silent losses");
        if(jitter==0)System.out.printf(Locale.US,"pipeline target=%d inputRT=%d ms displayRT=%d ms accepted=%.1f/s max=%d/%d%n",fps,acceptedUs/1000,shownUs/1000,sent/10.0,high,max);
        require(max<=16 && high<=12,"bounded in-flight data");
        if(expectFast)require(sent>=fps*10*.975,"recover source cadence");
        return sent;
    }
    static void pace(){
        for(int peak:new int[]{60,75,90,120,144,165,239,240}){
            int[] order=Quality.order(peak);
            require(order.length==Quality.count(peak) && order[0]==Quality.preferred(peak),"preset order");
            boolean[] seen=new boolean[order.length];
            for(int k:order){require(!seen[k],"distinct choices");seen[k]=true;}
            Quality q=Quality.get(order[0]);
            require(q.limit==1920 && q.direct && q.negotiate(peak,240,240)==peak,"1080p default respects phone");
            require(q.negotiate(peak,60,120)==60 && q.negotiate(peak,240,60)==60,"display / AVC cap");
            require(q.negotiate(peak,0,0)==peak,"legacy capability");
        }
        MobilePace m=new MobilePace();
        m.reset(120,18000000);
        for(int i=1;i<=12;i++)m.feedback(i*1000L,240,120,119,118,24,64,false,8);
        require(m.rate()==120 && m.bits()==18000000,"stable transit at full frame rate is not backlog");
        m.reset(120,18000000);
        for(int i=1;i<=4;i++){
            m.input(1000*i);m.backlog(1000*i,120000,190000);
        }
        require(m.bits()==18000000,"sparse status redraws do not reduce bitrate");
        m.reset(120,18000000);
        for(int i=0;i<4;i++)m.input(900+i*10);
        m.backlog(1000,90000,95000);
        require(m.bits()==12600000 && m.rate()==120,"early transport pressure");
        m.backlog(1100,290000,300000);
        require(m.bits()==12600000,"cut cooldown");
        for(int i=0;i<8;i++)m.feedback(2000+1000*i,120,1,1,1,80,200,false,3);
        require(m.rate()==120 && m.bits()==12600000,"static scene not overload");
        for(int i=0;i<3;i++)m.feedback(10000+1000*i,120,110,65,39,70,175,false,3);
        require(m.rate()==100 && m.bits()>=4500000,"step down without resize");
        for(int i=0;i<24;i++)m.feedback(13000+1000*i,120,120,98,98,10,28,false,2);
        require(m.rate()==120 && m.bits()==18000000,"healthy recovery");
        m.feedback(37000,60,115,100,50,18,24,false,2);
        require(m.rate()==120,"isolated refresh reading");
        m.feedback(38000,60,115,100,50,18,24,false,2);
        require(m.rate()==60,"sustained display ceiling");
        for(int i=0;i<20;i++)m.feedback(39000+1000*i,60,120,60,60,10,28,false,1);
        require(m.rate()==60,"respect display during recovery");
        m.feedback(60000,60,90,60,60,10,28,true,1);
        require(m.bits()<18000000,"allow headroom for audio");
        for(int i=0;i<20;i++)m.feedback(61000+1000*i,60,90,40,30,87,198,true,3);
        require(m.rate()==24 && m.bits()==4500000,"finite lower bounds");
    }
    static void audioMix(){
        for(int hz:new int[]{44100,48000})for(int ch:new int[]{1,2}){
            PcmFrames block=new PcmFrames(hz,ch);
            Random r=new Random(hz+ch);int total=0;
            for(int frame=0;frame<60;frame++){
                while(block.remaining()!=0){
                    int n=1+r.nextInt(Math.min(block.remaining(),110));
                    for(int i=0;i<n;i++){
                        int j=block.offset()+i;
                        block.data[j]=(short)(j%ch==0?1800:-2500);
                    }
                    total+=n;
                    require(block.add(n)==(block.remaining()==0),"partial read");
                }
                byte[] data=new byte[Wire.PCM_BYTES];
                require(block.emit(data)==(ch==1?1800:2500),"channel peak");
                for(int i=0;i<data.length;i+=4){
                    require(((data[i+1]<<8)|(data[i]&255))==1800,"no zero-filled tail");
                    require(((data[i+3]<<8)|(data[i+2]&255))==(ch==1?1800:-2500),"channel conversion");
                }
            }
            require(total==60*hz/100*ch,"no skipped source samples");
            block.data[0]=Short.MIN_VALUE;block.add(block.data.length);
            require(block.emit(new byte[1920])==32768,"negative full scale");
        }
        MixHealth h=new MixHealth();h.opened(1000);
        require(!h.stalled(2499,0,false) && h.stalled(2600,0,false),"no-data timeout");
        require(h.stalled(2700,-6,true),"dead recorder");
        h.opened(4000);
        require(!h.stalled(4030,-3,false) && !h.stalled(4040,-2,false) && h.stalled(4050,-3,false),"persistent errors");
        h.route(5000,true,false,false);
        for(long t=5000;t<10000;t+=10){
            require(!h.stalled(t,960,false),"zero PCM is data");h.samples(t,0);
        }
        require(h.state(10000).contains("播放中") && !h.heard(10000),"silent mix evidence");
        h.route(10200,false,false,false);
        require(h.state(15000).contains("刚才媒体播放"),"remember after switching back");
        require(!h.state(45000).contains("刚才媒体播放"),"expire stale result");
        h.route(46000,true,false,true);
        require(h.state(46000).contains("系统正在静音"),"concurrent capture");
        h.route(47000,true,false,false);h.samples(47000,240);
        require(h.heard(47100) && !h.state(47100).contains("静音"),"sound after returning from silent app");
        h.route(52000,true,true,false);
        require(h.state(52000).contains("音量为零"),"muted phone");
        h.opened(60000);
        for(int i=0;i<30;i++)require(h.backoff()<=8000,"limit recovery retries");
        require(!h.stalled(65000,960,false) && h.backoff()==250,"reset backoff");
        MixProbe check=new MixProbe();
        require(check.begin(1000) && !check.begin(1100),"single probe");
        byte[] chime=PlaybackTone.complete();
        for(int i=0;i<60;i++)check.check(Arrays.copyOfRange(chime,i*1920,i*1920+1920),1300+10*i);
        require(check.status(2300).contains("通过"),"recognized captured signal");
        require(check.begin(3000),"repeat on demand");
        for(int i=0;i<60;i++){
            byte[] wrong=new byte[1920];
            for(int j=0;j<480;j++){
                int y=(int)(4000*Math.sin(2*Math.PI*440*j/48000));
                wrong[j*4]=(byte)y;wrong[j*4+1]=(byte)(y>>8);
            }
            check.check(wrong,3300+i*10);
        }
        require(!check.status(7300).contains("通过"),"ordinary playback cannot pass self-test");
        System.out.println("PASS partial PCM, dual rate mono/stereo, signal vs silence vs interrupted capture and two-tone validation");
    }
    private static void hints(){
        String[] names={"显示模式","临时降帧","协商结果","编解码配置","手机采集约 60","编码低于","接收低于","解码低于","画面被合并"};
        for(int j=0;j<names.length;j++){
            RateHint h=new RateHint();
            int t=j<4?60:120,c=(j==2||j==3)?60:120,n=j==2?60:120,hz=j==0?60:240;
            for(int i=1;i<=3;i++){
                String s=h.observe(i*1000L,120,t,c,n,hz,j==4?60:120,j==5?60:120,j==6?60:120,j==7?60:120,j==8?60:120);
                require(i==3?s.contains(names[j]):s.isEmpty(),"persistent frame limit "+names[j]+" got "+s);
            }
            require(h.observe(4000,120,t,c,n,hz,0,0,0,0,0).isEmpty(),"idle");
            require(h.observe(5000,120,t,c,n,hz,120,120,120,120,120).isEmpty(),"ignore first sample after idle");
        }
        RateHint healthy=new RateHint();
        for(int i=0;i<8;i++)require(healthy.observe(i*1000L,120,120,120,120,240,119,114,-1,-1,113).isEmpty(),"legacy data");
    }
    // The phone timestamps the actual capture submission, not an ideal
    // metronome. A late capture is often followed by a short interval.
    private static void jitteredMotion(int fps,int seed,int jitterNs){
        MotionCadence p=new MotionCadence();
        java.util.Random random=new java.util.Random(seed);
        int sent=12*fps,submitted=0,originals=0;
        long[] stamp=new long[sent+1],arrive=new long[sent+1];
        for(int i=0;i<=sent;i++){
            stamp[i]=1000000L+Math.round(i*1e6/fps)+random.nextInt(2401)-1200;
            arrive[i]=Math.max(i==0?0:arrive[i-1]+650000L,stamp[i]*1000+12000000+random.nextInt(2*jitterNs+1)-jitterNs);
        }
        // Unknown refresh phase. A pair of submissions that lands in
        // the same ideal display interval can represent at most one new
        // picture. This is a deterministic clock model, not hardware FPS.
        final int phases=16;
        long[] previousSlot=new long[phases];
        int unique=0;
        long free=0,peak=0,sum=0;
        for(int i=0;i<sent;i++){
            long time=Math.max(free,arrive[i]);
            p.evaluate(time);
            int slots=p.begin(stamp[i],time,240);
            free=time+700000;
            p.prepared(free);
            for(int next=1;next<=slots;next++){
                long lead=p.lead(next);
                long wake=Math.max(free,p.at(next)-lead+random.nextInt(750001));
                if(wake>=arrive[i+1] && !(next==1 && wake<=free+700000) &&
                   (!p.finish(next,Math.max(arrive[i+1],free)) || i+2<=sent && wake>=arrive[i+2])){
                    p.missed(slots-next+1);break;
                }
                int index=p.due(next,wake);
                p.missed(index-next);next=index;
                long deadline=Math.max(p.at(next),wake);
                free=wake+450000;
                p.swapped(deadline,450000+(next==1?700000:0));
                submitted++;
                for(int phase=0;phase<phases;phase++){
                    long slot=(Math.max(deadline,free)+Math.round(phase*1e9/240/phases))/4166667L;
                    if(slot>previousSlot[phase])unique++;
                    previousSlot[phase]=slot;
                }
                if(next==slots){
                    originals++;
                    long lag=Math.max(deadline,free)-arrive[i];
                    sum+=lag;peak=Math.max(peak,lag);
                }
            }
        }
        System.out.printf(java.util.Locale.US,
            "model jitter=%d src=%d seed=%d original=%d/%d submits=%d/2880 slots/s=%.1f mean=%.2f max=%.2f ms%n",
            jitterNs,fps,seed,originals,sent,submitted,unique/(12.0*phases),sum/1e6/Math.max(1,originals),peak/1e6);
        boolean rough=jitterNs>1600000;
        require(originals==sent,"no lost endpoints across these bounded jitter traces");
        require(submitted>=2875,"only the initial frame needs a previous image");
        require(unique>=239*12*phases,"preserve refresh opportunities at all tested phases");
        require(sum/(double)originals<=1000000000L/fps+(rough?1900000L:300000L),"mean wait stays close to one source period");
        require(peak<=1000000000L/fps+8200000L,"peak wait bounded to one source frame plus two display ticks");
    }
    private static void interpolation(){
        MotionStats stats=new MotionStats();
        stats.config(1000000000);
        stats.submit(false,0,1100000000,1103200000);
        stats.submit(true,0,1110000000,1113000000);
        stats.submit(false,1,1110000000,1116000000);
        MotionStats.Sample sample=stats.sample(500);
        require(sample.endpoints==4 && sample.extras==2 && sample.total==6,"real and generated swaps are separate");
        require(sample.firstMs==103 && sample.renderMs==4.6 && sample.missed==1,"first picture and actual renderer cost");
        sample=stats.sample(1000);
        require(sample.total==0 && sample.firstMs==103 && sample.renderMs<0,"idle never invents frames or fresh timings");
        stats.config(1500000000);
        stats.submit(false,0,1505000000,1507800000);
        sample=stats.sample(1000);
        require(sample.firstMs==103 && sample.renderMs==2.8 && sample.missed==1,"retain first picture across resize");
        MotionHealth h=new MotionHealth();
        require(!h.stalled(5000),"static page cannot time out");
        h.queued(5100);h.queued(6100);
        require(!h.stalled(6899) && h.stalled(6900),"a stalled renderer must release even the first picture");
        h.swapped();
        require(!h.stalled(12000),"completed frame stops watchdog");
        for(int i=0;i<10;i++)require(!h.starved(120,60,0,60),"never require more originals than refreshes");
        require(!h.starved(120,150,100,240) && !h.starved(120,150,100,240),"ignore short jitter");
        require(!h.starved(120,220,105,240),"good interval resets overload");
        require(!h.starved(60,180,150,240) && !h.starved(60,180,150,240) && h.starved(60,180,150,240),
            "extra frames cannot disguise dropped originals");
        Quality hd=Quality.get(7);
        require(hd.negotiate(120,240,60,true)==120,"new HD receiver tries above conservative declaration");
        require(hd.negotiate(120,240,60,false)==60,"legacy peer cannot reject a trial");
        require(hd.negotiate(120,60,120,true)==60,"respect display");
        require(hd.negotiate(120,0,60,true)==60,"unknown display");
        require(hd.negotiate(120,240,30,true)==30,"preserve slow codec limit");
        require(hd.negotiate(60,240,120,true)==60,"respect phone limit");
        for(int display:new int[]{60,90,120,144,240,360}){
            for(int fps:new int[]{24,30,60,90,120,144,240}){
                MotionCadence p=new MotionCadence();
                long start=1000000000L;
                require(p.begin(1000000,start,display)==1,"first image cannot be interpolated");
                int outputs=0;
                for(int i=1;i<=fps*8;i++){
                    long t=Math.round(i*1e6/fps);
                    long now=start+t*1000;
                    p.evaluate(now);
                    int count=p.begin(1000000+t,now,display);
                    require(count>=1 && count<=10 && p.target()==Math.min(display,240),"bounded motion");
                    // A fractional ratio (e.g. 8/3) alternates group lengths.
                    long room=p.target()%fps==0?p.period()+2000L:Math.min(2*p.period(),7800000L);
                    require(p.at(1)>=now && p.at(1)<=now+room,"no unbounded delay: "+fps+"@"+display+" diff="+(p.at(1)-now)+" ns at "+i+" / "+p.period());
                    for(int j=1;j<=count;j++){
                        require(p.due(j,p.at(j))==j,"on-time slot");
                        p.swapped(p.at(j),900000);
                    }
                    outputs+=count;
                }
                int expected=Math.max(fps,Math.min(display,240))*8;
                require(Math.abs(outputs-expected)<=1,"accumulated cadence "+fps+" -> "+display+" got "+outputs+" want "+expected);
            }
        }
        MotionCadence p=new MotionCadence();
        long now=1000000000L;
        p.begin(1000000,now,240);
        require(p.begin(1016667,now+=16667000,240)==4,"60 to 240");
        require(p.lead(4)>p.lead(3) && p.lead(4)<p.period(),"give the endpoint a bounded head start");
        long firstTime=p.at(1);
        p.prepared(firstTime+2900000L);
        require(p.at(1)==firstTime+3100000L,"bound correction when preparation runs late");
        p.prepared(firstTime+30000000L);
        require(p.at(1)==firstTime+3100000L,"very late rendering must skip overdue slots");
        require(p.due(1,p.at(3))==3 && p.due(2,p.at(4)+1000000000L)==4,"skip expired slots");
        require(!p.finish(1,now) && !p.finish(2,now) && !p.finish(4,p.at(4)-10000000),"do not retain a long or early sequence");
        require(p.finish(3,p.at(4)-7800000) && p.finish(4,p.at(4)-4000000),"bound a pending callback to the last two display ticks");
        require(!p.finish(4,p.at(4)+p.period()),"do not block new input for stale pictures");
        require(p.begin(1025000,now+=8333000,240)==2,"120 to 240");
        require(p.begin(1025000,now+=8333000,240)==1,"duplicate stamp");
        require(p.begin(1033333,now+=800000000,240)==1,"late burst");
        require(p.begin(1200000,now+=8333000,240)==1,"static gap");
        require(p.begin(1216667,now+=16667000,60)==1 && p.target()==60,"changed display");
        require(!p.finish(1,now),"no pacing hold on 60 Hz");
        require(p.begin(1233333,now+=16666000,0)==1 && p.target()==0,"no inferred refresh");
        p.begin(1250000,now+=16667000,240);p.evaluate(now);
        for(int i=1;i<=27;i++){
            for(int q=0;q<45;q++)p.swapped(now,1000000L);
            if(i<=5)p.missed(20);
            now+=1000000000L;
            p.evaluate(now);p.begin(now/1000,now,240);
            require(p.target()==(i<3?240:i<5?120:i<10?60:i<15?120:240),"fallback and recovery "+i);
            require(p.light()==(i<27),"reduce field first, restore after sustained headroom "+i);
        }
        p.missed(20);for(int i=0;i<45;i++)p.swapped(now,1100000);
        p.evaluate(now+=1000000000L);
        require(p.light(),"lower rendering cost before lowering target");
        p.begin(now/1000,now,120);
        require(!p.light() && p.target()==120,"re-evaluate after display change");
        System.out.println("PASS 24..240 fps motion cadence, 60..360 Hz cap, late, pause, display and load recovery");
    }
    private static void smoothSample(){
        SmoothRun run=new SmoothRun(1000);
        for(int second=1;second<=15;second++){
            double output=second<3?8:second==5?170:237;
            SmoothRun.Sample row=new SmoothRun.Sample(1000+second*1000L,1920,1080,240,120,output,output-117,1,240);
            run.add(row);run.add(row);
        }
        String summary=run.report();
        require(summary.contains("237.0") && summary.contains("170.0") && summary.contains("13 次"),
            "median with weakest report, exclude startup and duplicate ticks");
        require(summary.contains("1920 × 1080") && summary.contains("投影应用"),"label app submissions");
        SmoothRun unavailable=new SmoothRun(0);
        unavailable.add(new SmoothRun.Sample(12000,1920,1080,240,120,240,121,1,240));
        require(unavailable.report().contains("不足"),"do not infer smoothness from a single report");
        SmoothRun limited=new SmoothRun(0),nativeFeed=new SmoothRun(0),rotate=new SmoothRun(0);
        for(int i=3;i<=15;i++){
            limited.add(new SmoothRun.Sample(1000L*i,864,1920,60,60,60,0,1,60));
            nativeFeed.add(new SmoothRun.Sample(1000L*i,864,1920,240,120,119,0,-1,0));
            rotate.add(new SmoothRun.Sample(1000L*i,i>8?1080:1920,i>8?1920:1080,240,60,210,150,1,240));
        }
        require(limited.report().contains("60 Hz") && !limited.report().contains("接近 240"),"actual mode limit");
        require(nativeFeed.report().contains("原生直连"),"native route must not advertise synthesis");
        require(rotate.report().contains("方向"),"avoid mixing orientations");
        SmoothRun slow=new SmoothRun(0),gap=new SmoothRun(0);
        for(int i=3;i<=15;i++){
            slow.add(new SmoothRun.Sample(1000L*i,540,960,60,12,24,12,1,60));
            if(i<7 || i>9)gap.add(new SmoothRun.Sample(1000L*i,1920,1080,240,120,240,120,1,240));
        }
        require(slow.report().contains("采集偏低"),"prioritize a very slow capture over a 60 Hz panel");
        require(gap.report().contains("不足"),"do not hide gaps behind good samples");
        SmoothRun responsive=new SmoothRun(0),old=new SmoothRun(0),uneven=new SmoothRun(0);
        for(int i=3;i<=15;i++){
            responsive.add(new SmoothRun.Sample(i*1000L,1920,1080,240,120,238,119,1,240,i==9?81:i==3?-1:20));
            old.add(new SmoothRun.Sample(i*1000L,1920,1080,240,120,239,119,1,240,i==3?4:-1));
            uneven.add(new SmoothRun.Sample(i*1000L,1920,1080,240,120,235,170,1,240,43));
        }
        require(responsive.report().contains("回执中位数 20 ms") && responsive.report().contains("最高一轮 81 ms"),
            "report typical and worst measured feedback, excluding missing values");
        require(!old.report().contains("回执中位数"),"no fabricated delay on few observations");
        require(uneven.report().contains("部分原图"),"large synthetic output cannot mask real frame loss");
        require(responsive.size()==13 && responsive.original(3)==119 && responsive.total(3)==238,"chart shows actual submissions");
        require(gap.size()==0 && rotate.size()==0,"no misleading time series");
    }
    private static SmoothRun sustained(int seconds,int fault){
        SmoothRun run=new SmoothRun(1000,seconds*1000L);
        for(int second=1;second<=seconds;second++){
            int actual=fault==1?60:240;
            boolean glitch=second==10;
            int display=fault==6 && glitch?120:240;
            int state=fault==7 && glitch?2:fault==12 && second==seconds?0:1;
            int count=fault==9 && glitch?237:actual;
            SmoothRun.Screen screen=fault==2 || (fault==8 && glitch)?null:
                new SmoothRun.Screen(second+(fault==5 && second>10?1:0),1000,count,count/2,
                    fault==3 && glitch?8.3:1000.0/actual,glitch && fault==4?1:0,
                    glitch && fault==10?1:0,fault==11?120:display,display);
            run.add(new SmoothRun.Sample(1000+second*1000L,1920,1080,display,120,240,120,state,240,24,screen));
        }
        return run;
    }
    private static void checkSustained(){
        SmoothRun clean=sustained(60,0);
        require(clean.size()==58 && clean.screen(0)==240 && clean.screen(57)==240,"one minute, omit settling samples");
        String r=clean.report();
        require(r.contains("本段系统呈现接近 240") && r.contains("13920") && r.contains("4.2 ms"),
            "clean measured window, unique system presentations and worst interval");
        require(sustained(15,0).report().contains("短测"),"do not extrapolate a short observation");
        require(sustained(300,0).size()==298,"five-minute continuous test has enough storage");
        for(int fault=1;fault<=11;fault++)
            require(!sustained(60,fault).report().contains("本段系统呈现接近 240"),"never assert a clean trace under fault "+fault);
        require(sustained(60,1).report().contains("60.0") && sustained(60,1).report().contains("16.7 ms"),
            "distinguish a 60 Hz compositor from 240 application swaps");
        require(sustained(60,2).report().contains("未提供") && sustained(60,2).screen(2)<0,
            "unsupported timestamps are not submissions");
        require(sustained(60,3).report().contains("8.3 ms"),"flag a gap between reads even at high average");
        require(sustained(60,4).report().contains("丢弃 1") && sustained(60,10).report().contains("未确认 1"),
            "dropped and unknown never blended");
        require(sustained(60,5).report().contains("不完整") && sustained(60,8).report().contains("不完整"),
            "never bridge missing reports");
        require(!sustained(60,12).report().contains("未启动") && sustained(60,12).report().contains("中断"),"avoid false cold-start diagnosis after mode changes");
        SmoothRun stage=new SmoothRun(0,SmoothRun.SUSTAINED);
        for(int i=1;i<=60;i++){
            SmoothRun.Screen p=new SmoothRun.Screen(i,1000,240,120,i==32?16.7:4.2,0,0,240,240);
            p.spacing(240,i==32?2:0);
            SmoothRun.Sample sample=new SmoothRun.Sample(i*1000,1920,1080,240,120,240,120,1,240,13,p);
            sample.pipeline(119,118.5,117.1);
            stage.add(sample);
        }
        String details=stage.report();
        require(details.contains("编码 119.0") && details.contains("接收 118.5") && details.contains("解码 117.1"),"measure every stage during movement");
        require(details.contains("长间隔 2 / 13920") && !details.contains("本段系统呈现接近 240"),"report rare gaps even at a high average");
        require(sustained(60,11).report().contains("120.0 Hz"),"surface compositor can run below the requested rate");
    }
    static void reconnectBurst(){
        for(int fps:new int[]{60,120}){
            MotionCadence p=new MotionCadence();
            long now=1000000000,stamp=1000000,step=1000000/fps;
            p.begin(stamp,now,240);
            require(p.begin(stamp+=step,now+=step*1000,240)==240/fps,"normal interpolation before a burst");
            now+=32000000+step*1000;
            require(p.begin(stamp+=step,now,240)==1 && p.at(1)==now,"submit first original immediately after a delivery gap");
            require(p.begin(stamp+=step,now+=900000,240)==1,"stale packets cannot start a long interpolation sequence");
            require(p.begin(stamp+=step,now+=step*1000,240)==240/fps,"normally spaced packet may resume immediately");
            now+=35000000;
            require(p.begin(stamp+=35000,now,240)>1,"real slow source continues interpolating");
            require(p.begin(stamp+=step,now+=5400000,240)==240/fps,"bounded recovery window expires");
            p.begin(stamp+=step,now+=step*1000,240,false);
            require(!p.finish(p.slots(),now),"no extra wait when EGL scheduling is unavailable");
        }
    }
    static void displayPressure(){
        MotionHealth h=new MotionHealth();
        for(int j=0;j<12;j++)h.observe(240,240,120,240,190,10,40);
        require(!h.light() && h.limit()==0,"incomplete feedback cannot prove a render bottleneck");
        h.observe(240,240,120,240,221,19,0);
        require(!h.light(),"one bad interval does not change filter quality");
        h.observe(240,240,120,240,222,18,0);
        require(h.light() && h.limit()==0,"prefer a cheaper filter to lowering the requested rate");
        for(int j=0;j<10;j++)h.observe(240,240,120,240,240,0,0);
        require(!h.light(),"restore normal quality after healthy presentation");
        // A slow compositor must be confirmed both by scan-out data and
        // actual swap losses. Keep periodically probing the faster mode.
        for(int j=0;j<10;j++)h.observe(240,240,120,120,237,3,0);
        require(h.limit()==0,"a lone low composition estimate cannot override a working 240 Hz path");
        for(int j=0;j<2;j++)h.observe(240,240,120,120,119,121,0);
        require(h.limit()==0,"do not lock to a transient display cadence");
        h.observe(240,240,120,120,119,121,0);
        require(h.limit()==120,"confirmed 120 Hz compositor, avoid generating invisible frames");
        h.observe(240,120,0,240,120,0,0);
        require(h.limit()==0,"immediately follow higher composition rates");
        for(int j=0;j<3;j++)h.observe(240,238,178,60,60,178,0);
        require(h.limit()==60,"confirmed 60 Hz compositor");
        for(int j=0;j<9;j++)h.observe(240,60,0,60,60,0,0);
        require(h.limit()==0,"a stale reading must not pin a cap");
        for(int j=0;j<3;j++)h.observe(240,238,178,60,60,178,0);
        h.observe(120,120,60,60,60,60,0);
        require(h.limit()==0,"reset at a physical mode change");
        MotionCadence p=new MotionCadence();long now=1000000000L;
        p.begin(1000000,now,240);p.evaluate(now);
        for(int i=0;i<2;i++){
            for(int j=0;j<229;j++)p.swapped(now,950000);
            p.missed(11);now+=1000000000;p.evaluate(now);
        }
        require(p.light() && p.target()==240,"reduce GPU work before visibly missing one in five slots");
        for(int i=0;i<12;i++){
            for(int j=0;j<240;j++)p.swapped(now,950000);
            now+=1000000000;p.evaluate(now);
        }
        require(!p.light(),"normal grid resumes once planning is healthy");
    }
    static void presentHistory(){
        PresentTrace missing=new PresentTrace(null);
        require(!missing.sample(1000).available,"absent display feedback must stay unknown");
        final long step=4166667L;
        PresentTrace t=new PresentTrace(id->{
            if(id==55)return PresentTrace.INVALID;
            if(id==70)return PresentTrace.PENDING;
            if(id==80)return (id-1)*step;
            return id*step;
        });
        for(long i=1;i<=244;i++)t.swapped(i,i%2==1);
        PresentTrace.Sample s=t.sample(1000);
        require(s.available && s.fps==237 && s.extras==119,"count only unique, confirmed presentations");
        require(s.intervals==236 && s.late==3,"count confirmed long gaps independently of drops");
        require(s.unknown==1 && s.dropped==2 && s.gapMs==8.3,"distinguish pending, discarded and duplicate presentations");
        s=t.sample(1000);
        require(s.fps==0 && s.unknown==0 && s.gapMs==0,"static screen has no new presentations");
        PresentTrace delayed=new PresentTrace(id->1000000000+id*step);
        for(int i=1;i<=12;i++)delayed.swapped(i,i%2==0,1000000000+i*step-(i==1?25000000:11000000));
        PresentTrace.Sample lag=delayed.sample(1000);
        require(lag.count==8 && lag.generated==4 && lag.latency==14.5 && lag.peak==25,"receiver callback to confirmed original only");
        require(delayed.sample(1000).latency<0 && delayed.sample(1000).peak<0,"do not reuse old receiver lag");
        PresentTrace pending=new PresentTrace(id->PresentTrace.PENDING);
        for(int i=0;i<500;i++)pending.swapped(i,false);
        require(!pending.sample(1000).available,"unresolved history cannot prove any presentation");
        final int[] retry={0};
        PresentTrace deferred=new PresentTrace(id->id==1 && ++retry[0]==1?PresentTrace.PENDING:id*step);
        for(int i=1;i<=6;i++)deferred.swapped(i,false);
        require(deferred.sample(1000).fps==2 && retry[0]==2,"retry pending history after another successful swap");
        int[] slowFence={0};
        PresentTrace fence=new PresentTrace(id->id==1 && ++slowFence[0]<4?PresentTrace.PENDING:id*step);
        for(int i=1;i<=10;i++)fence.swapped(i,false);
        PresentTrace.Sample recovered=fence.sample(1000);
        require(recovered.unknown==0 && recovered.fps==6,"consume a late timestamp within the final history slot without waiting");
        PresentTrace fast=new PresentTrace(id->id),tv=new PresentTrace(id->id);
        for(int i=0;i<256;i++){
            fast.charge(i%19==0?2700000:80000,240);
            tv.charge(1300000,60);
        }
        require(fast.active() && tv.active(),"rare scheduling stalls, adapt query budget to refresh period");
        for(int i=0;i<48;i++)fast.charge(1100000,240);
        require(!fast.active(),"expensive timestamps must yield to actual projection");
        PresentTrace full=new PresentTrace(id->1000000000L+id*step);
        for(int i=1;i<=244;i++)full.swapped(i,i%2==0);
        s=full.sample(1000);
        require(s.available && s.fps==240 && s.extras==120 && s.gapMs==4.2 && s.unknown==0,"fully confirmed interval");
    }
    public static void main(String[] args)throws Exception{
        presentHistory();checkSustained();displayPressure();reconnectBurst();
        hints();interpolation();smoothSample();
        for(int seed=1;seed<=5;seed++)for(int jitter:new int[]{1600000,3200000}){
            jitteredMotion(120,seed,jitter);jitteredMotion(60,seed,jitter);
        }
        Quality phone=Quality.get(7);
        require(phone.sameSize(1200,2670,1200,2671) && !phone.sameSize(1200,2670,2670,1200),
            "coalesce harmless resize callbacks, preserve actual rotation");
        require(!phone.sameSize(1200,2670,1080,1920),"reconfigure when encoded aspect changes");
        require(Quality.preferred(120)==7 && Quality.count(120)==8,"Xiaomi 14 presets");
        require(Quality.count(60)==6 && Quality.count(240)==10,"display caps");
        int[] portrait=Quality.get(6).size(1200,2670),wide=Quality.get(6).size(2670,1200);
        require(portrait[0]==576 && portrait[1]==1280 && wide[0]==1280 && wide[1]==576,"aspect ratio");
        SoundWindow w=new SoundWindow();
        require(w.room(0,4)==0 && w.room(0,3)==1,"40 ms start");
        w.congestion(40);w.congestion(50);
        require(w.room(60,4)==0,"ignore an isolated glitch");
        for(int i=0;i<30;i++)w.congestion(1000+i*10);
        require(w.queuedLimit()==8 && w.room(1900,9)==1 && w.room(1900,10)==0,"100 ms ceiling");
        require(w.room(1900,0)==4,"block bound");
        require(w.room(15000,8)==0 && w.room(21000,6)==0 && w.room(27000,4)==0 && w.queuedLimit()==5,"restores short window");
        displayFit();outputClock();gate(60,2);gate(120,3);gate(240,4);media();sound();rtcSound();
        delivery();pace();audioMix();
        for(int i=1;i<=5;i++){
            transit(120,34000,64000,true,4500,1,i*773);
            int decoding=transit(120,34000,64000,false,2500,16667,i*773);
            require(decoding>=585 && decoding<=615,"no growth beyond decoder service rate");
        }
        transit(60,34000,64000,true);
        transit(120,34000,64000,true);
        transit(120,26000,49000,true);
        transit(240,20000,33000,true);
        transit(120,240000,300000,false);
        System.out.println("PASS "+checks+" checks");
    }
}
