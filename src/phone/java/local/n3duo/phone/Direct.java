package local.n3duo.phone;

import android.media.projection.MediaProjection;
import android.os.*;
import java.io.*;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;
import local.n3duo.shared.Wire;

/** Interactive LAN mode. The existing paired TLS socket is full duplex.
 * It carries H.264 and optional 10 ms PCM blocks, without a media player. */
final class Direct {
    private final CastService owner;
    private final Lan lan;
    private final InetAddress address;
    private String code;
    private final Quality quality;
    private final boolean audio,wantMotion;
    private boolean useMotion;
    private int decoderHint,requestedRate;
    private final RateHint rateHint=new RateHint();
    private final MediaProjection projection;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final PairClient pairing=new PairClient();
    private final Playback playback=new Playback();
    private final Deque<Wire.Packet> queue=new ArrayDeque<>();
    private int sounds;
    private long audioSent,audioAck;
    private volatile long missed,pressureUntil;
    private final SoundWindow audioWindow=new SoundWindow();
    private long previousMissed,previousRemoteDrops;
    private volatile long requestedTest;
    private long confirmedTest,playedTest;
    private volatile boolean closed;
    volatile boolean online;
    private volatile FastCapture capture;
    private volatile Thread writer;
    private int audioTail,negotiated;
    private boolean tagged,canMeter;
    private long previousCodecDrops;
    private long previousAt,previousIn,previousOut,previousSkipped,connectedAt;
    private volatile long lastFeedback;
    private long sumUs,samples;
    private int sampleMs=-1;

    Direct(CastService c,Lan network,InetAddress ip,String pin,Quality q,boolean share,MediaProjection mp,boolean smooth){
        owner=c;lan=network;address=ip;code=pin;quality=q;audio=share;projection=mp;wantMotion=smooth;
    }
    void start(){
        owner.update("正在连接低延迟模式",address.getHostAddress());
        String pin=code;code=null;
        new Thread(()->{
            try{
                if(!pairing.fast(owner,lan,address,pin,this)){
                    ui.post(()->{
                        if(!closed){
                            owner.update("切换为兼容模式","更新投影接收端可开启低延迟模式");
                            owner.compatible(lan,address,pin,quality.fallback(),audio);
                        }
                    });
                }
            }catch(IOException e){fail(online?"投影连接已结束":e.getMessage());}
            catch(RuntimeException|LinkageError e){fail("无法建立直连，请改用兼容模式");}
        },"N3 Fast handoff").start();
    }
    JSONObject request(JSONObject hello)throws JSONException{
        int hz=hello.optInt("hz"+quality.shortEdge);
        int decoder=hello.optInt("rate"+quality.shortEdge);
        int peak=FastCapture.peak(owner);
        requestedRate=Math.min(peak,quality.fps);
        negotiated=quality.negotiate(peak,hz,decoder,hello.optInt("hdTrial")==1);
        decoderHint=decoder;
        useMotion=wantMotion && hello.optInt("motion")==1;
        tagged=hello.optInt("tagged")==1;canMeter=hello.optInt("meter")==1;
        JSONObject request=new JSONObject().put("fast",1).put("w",quality.limit).put("h",quality.shortEdge)
            .put("fps",negotiated).put("audio",audio);
        if(useMotion)request.put("motion",1);
        return request;
    }
    private void begin(){
        if(closed)return;
        try{
            // The direct encoder uses Android MediaCodec and EGL only.
            CastService.testable=audio;CastService.canMeter=canMeter;
            owner.update("低延迟直连","正在启动画面"+(audio?"和内部声音":""));
            capture=new FastCapture(owner,projection,quality,this,negotiated,tagged);
            capture.start();
            if(audio)playback.start(owner,projection,this::mix);
            connectedAt=previousAt=SystemClock.elapsedRealtime();
            ui.postDelayed(guard,2000);
        }catch(RuntimeException|LinkageError e){fail("系统无法启动低延迟录屏，请切换兼容模式");}
    }
    private boolean mix(byte[] data,int peak){
        long probe=requestedTest;
        if(closed || (probe>0 && SystemClock.elapsedRealtime()-probe<700))return false;
        // Keep quiet passages, but do not send an idle stream of zeroes.
        if(peak>1)audioTail=12;
        else if(audioTail>0)audioTail--;
        else return false;
        enqueue(new Wire.Packet(Wire.PCM,0,data));return true;
    }
    void checkMix(){if(audio && !closed)playback.checkMix();}
    void retrySound(){if(audio && !closed)playback.retry();}
    void refresh(){FastCapture c=capture;if(!closed && c!=null)c.refresh(false);}
    void meter(boolean value){
        if(closed || !canMeter)return;
        enqueue(new Wire.Packet(Wire.METER,value?1:0,new byte[0]));
    }
    private final Runnable guard=new Runnable(){public void run(){
        if(closed)return;
        long now=SystemClock.elapsedRealtime();
        if(now-lastFeedback>10000){fail("投影端已失去响应，已结束共享");return;}
        if(now-connectedAt>18000 && sampleMs<0){fail("投影解码未启动，请尝试兼容模式");return;}
        ui.postDelayed(this,2000);
    }};
    void run(InputStream input,OutputStream output)throws IOException{
        if(closed)return;
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
        online=true;lastFeedback=SystemClock.elapsedRealtime();
        writer=new Thread(()->write(output),"N3 TLS media");
        writer.start();
        ui.post(this::begin);
        DataInputStream in=new DataInputStream(input);
        while(!closed){
            long stamp=in.readLong();
            long now=System.nanoTime()/1000;
            if(stamp==Wire.AUDIO_ACK){
                long ack=in.readLong();
                synchronized(queue){if(ack>audioAck && ack<=audioSent){audioAck=ack;queue.notifyAll();}}
            }else if(stamp>0){
                FastCapture c=capture;
                if(c!=null && stamp<=now)c.ack(stamp,false,now);
            }else if(stamp<0){
                long us=now+stamp;
                if(us>=0 && us<30000000L){
                    FastCapture c=capture;
                    if(c!=null)c.ack(-stamp,true,now);
                }
            }else{
                int n=in.readInt();
                if(n<2 || n>Wire.MAX_REPORT)throw new IOException("Bad feedback");
                byte[] b=new byte[n];in.readFully(b);
                try{
                    JSONObject s=new JSONObject(new String(b,StandardCharsets.UTF_8));
                    lastFeedback=SystemClock.elapsedRealtime();
                    FastCapture c=capture;
                    if(c!=null){
                        if(s.optBoolean("requestKey"))c.refresh(true);
                        if(s.optInt("rejectFps")>0)c.reject(s.optInt("rejectHeight"),s.optInt("rejectFps"));
                    }
                    if(!"stats".equals(s.optString("type","stats")))continue;
                    final int latency=takeDelay();
                    ui.post(()->{if(!closed)report(s,latency);});
                }catch(JSONException e){throw new IOException("Bad feedback");}
            }
        }
    }
    synchronized void displayed(long us){
        if(us>=0 && us<30000000L){sumUs+=us;samples++;}
    }
    private synchronized int takeDelay(){
        int ms=samples>0?(int)((sumUs/samples+500)/1000):-1;
        sumUs=samples=0;return ms;
    }
    private void report(JSONObject s,int latency){
        long now=SystemClock.elapsedRealtime();
        FastCapture c=capture;if(c==null)return;
        long in=c.frames,out=c.encoded,skips=c.replaced;
        long elapsed=Math.max(1,now-previousAt);
        int read=(int)Math.round((in-previousIn)*1000.0/elapsed);
        int sent=(int)Math.round((out-previousOut)*1000.0/elapsed);
        long bypassed=skips-previousSkipped;
        previousIn=in;previousOut=out;previousAt=now;previousSkipped=skips;
        if(latency>=0)sampleMs=latency;
        double fps=s.optDouble("fps",0);
        String detail=String.format(Locale.CHINA,
            "%d × %d  ·  目标 %d 帧/秒  ·  %.1f Mbps\n采集 %d  ·  编码 %d  ·  待回执 %d",
            c.width,c.height,c.targetFps,c.bits/1000000.0,read,sent,c.inFlight);
        if(s.has("decodedFps"))detail+=String.format(Locale.CHINA,"\n接收 %.1f  ·  解码 %.1f  ·  提交 %.1f",
            s.optDouble("inputFps",0),s.optDouble("decodedFps",0),fps);
        else detail+=String.format(Locale.CHINA,"\n投影输出 %.1f 帧/秒",fps);
        int state=s.optInt("motionState",0);
        SmoothRun.Screen screen=null;
        if(wantMotion && !useMotion)detail+="\n更新投影端至 1.6.2 可用运动补帧";
        else if(useMotion){
            if(state==1)detail+=String.format(Locale.CHINA,"\n补帧 +%.1f  ·  合计提交 %.1f  ·  上限 %d 帧/秒",
                s.optDouble("extraFps",0),s.optDouble("outputFps",0),s.optInt("motionGoal",0));
            else if(state==2)detail+="\n补帧负载过高或不兼容，已切回原生直连";
            else if(s.optBoolean("motionReady"))detail+="\n补帧已就绪，等待连续画面";
            else detail+="\n原图先行，正在准备补帧";
            if(state==1 && s.has("originalFps")){
                detail+=String.format(Locale.CHINA,"\n原图输出 %.1f 帧/秒",s.optDouble("originalFps",0));
                if(s.optBoolean("motionLight"))detail+="  ·  轻量补帧";
            }
            if(state==1 && s.optBoolean("presentSupport")){
                SmoothRun.Screen readout=new SmoothRun.Screen(s.optLong("statsSeq",-1),s.optLong("statsMs",-1),
                    s.optInt("presentCount",-1),s.optInt("presentGenerated",-1),s.optDouble("presentGapMs",-1),
                    s.optInt("presentDrops",-1),s.optInt("presentUnknown",-1),
                    s.optDouble("compositorHz",0),s.optDouble("hz",0));
                readout.spacing(s.optInt("presentIntervals",-1),s.optInt("presentLate",-1));
                readout.receiverDelay(s.optDouble("presentDelayMs",-1),s.optDouble("presentPeakMs",-1));
                if(readout.valid())screen=readout;
            }
            if(screen!=null){
                detail+=String.format(Locale.CHINA,"\n系统呈现 %.1f 帧/秒  ·  最大间隔 %.1f ms",
                    screen.rate(),screen.gap);
                if(screen.lag>=0)detail+=String.format(Locale.CHINA,"\n接收端原图呈现 %.1f ms  ·  最慢 %.1f ms",screen.lag,screen.peak);
                if(screen.drops>0 || screen.unknown>0)
                    detail+="\n丢弃 "+screen.drops+"  ·  未确认 "+screen.unknown;
            }else if(state==1)detail+=s.has("presentSupport")?"\n系统呈现暂无读数":"\n更新接收端可检测系统呈现帧率";
            if(state==1 && s.optDouble("compositorHz",0)>0)
                detail+=String.format(Locale.CHINA,"\n系统合成 %.1f Hz",s.optDouble("compositorHz"));
            if(state==1 && s.optInt("compositorLimit",0)>0)
                detail+="\n暂按合成频率 "+s.optInt("compositorLimit")+" Hz 提交，稍后重试";
            if(s.has("firstFrameMs")){
                detail+="\n接收端首帧 "+s.optLong("firstFrameMs")+" ms";
                if(s.has("renderMs"))detail+=String.format(Locale.CHINA,
                    "  ·  原图处理 %.1f ms",s.optDouble("renderMs",0));
            }
        }
        detail+=Mirror.refreshRate(s);
        int hz=(int)Math.round(s.optDouble("hz",0)),mode=(int)Math.round(s.optDouble("modeHz",0));
        SmoothRun.Sample sample=new SmoothRun.Sample(now,s.optInt("width",0),s.optInt("height",0),hz,read,
            useMotion?s.optDouble("outputFps",fps):fps,useMotion?s.optDouble("extraFps",0):0,
            useMotion?state:-1,s.optInt("motionGoal",0),latency,screen);
        sample.pipeline(sent,s.optDouble("inputFps",-1),s.optDouble("decodedFps",-1));
        CastService.liveSample=sample;
        if(hz>0 && mode>=24 && mode<=1000 && Math.abs(mode-hz)>1)detail+="  ·  系统模式 "+mode+" Hz";
        if(c.virtualHz>0)detail+="  ·  录屏 "+c.virtualHz+" Hz";
        detail+="\n"+(latency>=0?"回执 "+latency+" ms":"等待新画面回执")+"  ·  合并 "+bypassed+" 帧";
        if(decoderHint>=60 && negotiated>decoderHint && c.targetFps>decoderHint)
            detail+="  ·  尝试超出解码标称 "+decoderHint+" 帧";
        long drops=c.codecDrops;
        if(drops>previousCodecDrops)detail+="  ·  编码跳过 "+(drops-previousCodecDrops);
        previousCodecDrops=drops;
        if(c.reopens>0)detail+="  ·  恢复 "+c.reopens+" 次";
        String hint=rateHint.observe(now,requestedRate,c.targetFps,c.fps,negotiated,hz,read,sent,
            s.optDouble("inputFps",-1),s.optDouble("decodedFps",-1),fps);
        if(!hint.isEmpty())detail+="\n"+hint;
        long skipped=missed,remoteDrops=s.optLong("audioDrops",0);
        boolean outputLoss=remoteDrops-previousRemoteDrops>=5 && !s.optBoolean("playError");
        boolean audioPressure=audio && (skipped-previousMissed>=5 || outputLoss) &&
            (requestedTest==0 || now-requestedTest>=1600);
        previousMissed=skipped;previousRemoteDrops=remoteDrops;
        if(requestedTest>0 && s.optLong("chime")==requestedTest)confirmedTest=requestedTest;
        if(requestedTest>0 && s.optLong("chimePlayed")==requestedTest)playedTest=requestedTest;
        detail+="\n"+(audio?playback.status(s,true):"静音");
        if(audioPressure)detail+="\n音频不连续，可试兼容档";
        if(audio && requestedTest>0 && now-requestedTest<25000){
            String note=playedTest==requestedTest?"投影端已播放试音":confirmedTest==requestedTest?"试音已送达":
                now-requestedTest>8000?"未收到试音回执":"试音发送中";
            detail+="\n"+note;
        }
        if(canMeter && s.has("meter"))owner.receiverMeter(s.optBoolean("meter"));
        if(audio)owner.soundNotice(playback.notice(s));
        owner.sampled(useMotion && state==1?"直连 · 运动补帧":"低延迟直连",detail);
        c.feedback(hz,read,sent,(int)Math.round(fps),
            s.optDouble("decodeMs",0),latency,audioPressure);
    }
    void video(Wire.Packet format,Wire.Packet frame){
        if(format==null){enqueue(frame);return;}
        synchronized(queue){
            if(closed)return;
            // A new encoder starts a fresh reference chain. Unsent frames
            // from the previous orientation can no longer improve playback.
            if(frame.key()){
                for(Iterator<Wire.Packet> i=queue.iterator();i.hasNext();){
                    int k=i.next().kind;
                    if(k==Wire.CONFIG || k==Wire.VIDEO || k==Wire.KEY ||
                       k==Wire.REPEAT_VIDEO || k==Wire.REPEAT_KEY)i.remove();
                }
            }
            enqueue(format);enqueue(frame);
        }
    }
    private void audioBacklog(){
        long now=SystemClock.elapsedRealtime();
        missed++;audioWindow.congestion(now);pressureUntil=now+4000;
    }
    void enqueue(Wire.Packet p){
        synchronized(queue){
            if(closed)return;
            // At high frame rates a full video window can coincide with
            // several 10 ms audio blocks. Retire stale PCM before overflow,
            // never discard a video reference. Merge redundant meter requests.
            if(p.kind==Wire.METER){
                for(Iterator<Wire.Packet> i=queue.iterator();i.hasNext();)if(i.next().kind==Wire.METER)i.remove();
            }
            if(sounds>0 && (queue.size()>=16 || p.kind==Wire.PCM && sounds>=audioWindow.queuedLimit())){
                for(Iterator<Wire.Packet> i=queue.iterator();i.hasNext();){
                    if(i.next().kind==Wire.PCM){i.remove();sounds--;audioBacklog();break;}
                }
            }
            if(queue.size()>=16 && p.kind==Wire.PCM){audioBacklog();return;}
            if(queue.size()>16){fail("网络持续阻塞，已停止共享");return;}
            if(p.kind==Wire.PCM)sounds++;
            queue.addLast(p);queue.notifyAll();
        }
    }
    // Do not wait for a batch on a healthy network. If an operation was slow,
    // send the contiguous little-endian samples in one TLS record, keeping
    // their original order. Only sustained audio loss expands the sound window.
    private Wire.Packet nextPacket()throws InterruptedException{
        synchronized(queue){
            if(queue.isEmpty())queue.wait(900);
            if(closed || queue.isEmpty())return null;
            int room=audioWindow.room(SystemClock.elapsedRealtime(),audioSent-audioAck);
            if(queue.peekFirst().kind!=Wire.PCM)return queue.removeFirst();
            if(room<=0){
                for(Iterator<Wire.Packet> i=queue.iterator();i.hasNext();){
                    Wire.Packet p=i.next();
                    if(p.kind!=Wire.PCM){i.remove();return p;}
                }
                queue.wait(12);
                return null;
            }
            // During congestion only, allow up to one extra block to share
            // the next write. Video enqueues wake this wait immediately.
            if(sounds==1 && queue.size()==1 && room>=2 && SystemClock.elapsedRealtime()<pressureUntil){
                queue.wait(10);
                if(closed || queue.isEmpty())return null;
                if(queue.peekFirst().kind!=Wire.PCM)return queue.removeFirst();
            }
            int n=0;
            for(Wire.Packet p:queue){
                if(p.kind!=Wire.PCM || n>=room)break;
                n++;
            }
            byte[] data=queue.removeFirst().bytes;
            if(n>1){
                data=Arrays.copyOf(data,n*Wire.PCM_BYTES);
                for(int i=1;i<n;i++)System.arraycopy(queue.removeFirst().bytes,0,data,i*Wire.PCM_BYTES,Wire.PCM_BYTES);
            }
            sounds-=n;audioSent+=n;
            return new Wire.Packet(Wire.PCM,audioSent,data);
        }
    }
    private void write(OutputStream stream){
        DataOutputStream out=new DataOutputStream(new BufferedOutputStream(stream,16384));
        Wire.Packet ping=new Wire.Packet(Wire.PING,0,new byte[0]);
        try{
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
            long previous=0;
            while(!closed){
                Wire.Packet p=nextPacket();
                if(closed)return;
                long now=SystemClock.elapsedRealtime();
                if(p==null && now-previous<800)continue;
                if(p!=null && p.kind==Wire.PCM)p=Wire.audio(p.stamp,p.bytes);
                (p==null?ping:p).send(out);previous=now;
            }
        }catch(InterruptedException ignored){}
        catch(IOException|RuntimeException e){fail("投影连接已结束");}
    }
    void test(){
        long now=SystemClock.elapsedRealtime();
        if(closed || !audio || (requestedTest!=0 && now-requestedTest<2000))return;
        requestedTest=now;
        // A vendor's playback mixer may stall inside a blocking read. Keep
        // the independent output check available even when that happens.
        new Thread(()->{
            byte[] data=PlaybackTone.complete();
            if(!closed && requestedTest==now)enqueue(new Wire.Packet(Wire.CHIME,now,data));
        },"N3 Output test").start();
    }
    void fail(String note){if(!closed)ui.post(()->{if(!closed)owner.end(note);});}
    void close(){
        if(closed)return;
        closed=true;ui.removeCallbacksAndMessages(null);
        if(capture!=null)capture.close();
        if(writer!=null)writer.interrupt();
        playback.close();
        synchronized(queue){queue.clear();queue.notifyAll();}
        pairing.close();
    }
}
