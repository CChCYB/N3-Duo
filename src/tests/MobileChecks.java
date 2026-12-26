package local.n3duo.phone;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import local.n3duo.shared.Wire;
import local.n3duo.receiver.OutputClock;

/** Deterministic host checks. No Android device or network is contacted. */
public final class MobileChecks {
    static int checks;
    static void require(boolean ok,String note){
        if(!ok)throw new AssertionError(note);checks++;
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
                require(g.acknowledge(acks.remove()),"ordered ack");
            }
            if(g.reserve(now)){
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
    public static void main(String[] args)throws Exception{
        require(Quality.preferred(120)==6 && Quality.count(120)==8,"Xiaomi 14 presets");
        require(Quality.count(60)==6 && Quality.count(240)==9,"display caps");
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
        outputClock();gate(60,2);gate(120,3);gate(240,4);media();sound();rtcSound();
        System.out.println("PASS "+checks+" checks");
    }
}
