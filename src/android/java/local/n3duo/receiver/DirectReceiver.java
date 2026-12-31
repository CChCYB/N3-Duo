package local.n3duo.receiver;

import android.os.*;
import android.util.Log;
import android.view.*;
import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;
import local.n3duo.shared.Wire;
import org.json.*;

/** Session bound to one foreground Surface and one authenticated sender. */
final class DirectReceiver implements Feed,SurfaceHolder.Callback,MotionRenderer.Client {
    private final Stream.View view;
    private final Socket socket;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final CountDownLatch started=new CountDownLatch(1);
    private final Object outputLock=new Object();
    private final int w,h,requested,uhd;
    private long lastRestart;
    private volatile int restarts;
    final boolean audio;
    private final boolean speed,wantMotion;
    private volatile float activeHz;
    boolean highSpeed(){return speed;}
    public float outputHz(){return speed?activeHz:0;}
    private MotionWarmup warmup;
    private volatile MotionRenderer motion;
    private volatile boolean motionFailed;
    private volatile int motionGoal;
    private long statsSequence;
    private final MotionStats submission=new MotionStats();
    private final AtomicBoolean playing=new AtomicBoolean();
    private void onPicture(){
        if(playing.compareAndSet(false,true))ui.post(()->{if(!closed)view.playing(this);});
    }
    void beforeSwap(){
        MotionRenderer renderer=motion;
        if(renderer!=null)renderer.health.queued(SystemClock.elapsedRealtime());
    }
    @Override public void swapped(boolean extra,int goal,int late,long inputNs,long doneNs){
        if(closed)return;
        submission.submit(extra,late,inputNs,doneNs);
        motionGoal=goal;onPicture();
    }
    private volatile Wire.Format rejected;
    volatile boolean expired;
    private volatile boolean closed;
    private volatile Surface surface;
    private DirectSurface screen;
    private ScreenMode display;
    private volatile Speaker speaker;
    private volatile AvcOutput decoder;
    private volatile boolean needKey,requestHd;
    private volatile long submitted;
    private volatile boolean retried;
    private Wire.Format format;
    private volatile int width,height;
    private long lastAt,lastCount,lastDecode,lastReal,lastOriginalInput,lastRaw;
    private final AtomicLong originalInput=new AtomicLong(),decodedOriginals=new AtomicLong();
    private final AtomicLong real=new AtomicLong();
    private final AtomicLong rendered=new AtomicLong(),drop=new AtomicLong(),decodeNs=new AtomicLong();
    private long receivedStamp,renderStamp,audioStamp;
    private byte[] report;

    DirectReceiver(Stream.View v,Socket peer,JSONObject request,boolean speed)throws IOException{
        view=v;socket=peer;this.speed=speed;
        audio=request.optBoolean("audio",false);
        w=request.optInt("w");h=request.optInt("h");requested=request.optInt("fps");
        wantMotion=speed && w<=1920 && request.optInt("motion")==1;
        int rate=request.optInt("uhd",0);
        uhd=(rate==30||rate==60)?Math.min(AvcOutput.maxUhdRate(),rate):0;
        boolean supported=w==1280 && h==720 || w==1920 && h==1080 ||
            w==3840 && h==2160 && uhd>0 && requested<=60;
        if(!supported || requested<1 || requested>240)
            throw new IOException("Unsupported direct geometry");
    }
    void attach(DirectSurface target,ScreenMode mode,MotionWarmup bank){
        warmup=bank;screen=target;display=mode;
        display.request(w,h,requested);activeHz=display.currentHz();
        target.getHolder().addCallback(this);
        target.setVisibility(View.VISIBLE);
        if(target.getHolder().getSurface().isValid())surfaceCreated(target.getHolder());
    }
    public void surfaceCreated(SurfaceHolder holder){
        if(closed)return;
        surface=holder.getSurface();
        if(surface!=null && surface.isValid())started.countDown();
    }
    public void surfaceChanged(SurfaceHolder holder,int f,int w,int h){surfaceCreated(holder);}
    public void surfaceDestroyed(SurfaceHolder holder){
        if(!closed)view.stopped(this,"接收画面已关闭");
    }
    boolean ready()throws InterruptedException{
        return started.await(8,TimeUnit.SECONDS) && !closed && surface!=null && surface.isValid();
    }
    void receive(InputStream input,OutputStream out)throws IOException{
        DataInputStream in=new DataInputStream(input);
        if(closed)return;
        Thread feedback=new Thread(()->feedback(out),"N3 Direct feedback");
        feedback.start();
        try{
            if(audio){speaker=new Speaker();speaker.start();}
            ui.post(()->{if(!closed){lastAt=SystemClock.elapsedRealtime();ui.postDelayed(tick,1000);}});
            long audioHead=0;
            while(!closed){
                Wire.Packet packet=Wire.read(in,audio);
                if(packet.repeat() && !speed)throw new IOException("Unnegotiated repeat marker");
                if(closed)break;
                if(packet.kind!=Wire.CONFIG && decoder!=null && motion!=null && (motion.failed || motion.health.stalled(SystemClock.elapsedRealtime()))){
                    motionFailed=true;recoverDecoder();
                }else if(packet.kind!=Wire.CONFIG && decoder!=null &&
                   (decoder.errored || !decoder.shown && decoder.firstInput>0 &&
                    SystemClock.elapsedRealtime()-decoder.firstInput>3500)){
                    recoverDecoder();
                }
                if(packet.kind==Wire.PING)continue;
                if(packet.kind==Wire.METER){
                    if(!speed)throw new IOException("Unnegotiated display control");
                    ui.post(()->{if(!closed)view.meter(this,packet.stamp==1);});
                    continue;
                }
                if(packet.kind==Wire.CHIME){speaker.chime(packet.bytes,packet.stamp);continue;}
                if(packet.kind==Wire.PCM){
                    int count=packet.bytes.length/Wire.PCM_BYTES;
                    if(packet.stamp!=audioHead+count)throw new IOException("Bad audio sequence");
                    audioHead=packet.stamp;
                    synchronized(outputLock){
                        audioStamp=packet.stamp;outputLock.notifyAll();
                    }
                    if(count==1)speaker.receive(packet.bytes);
                    else for(int i=0;i<count;i++)speaker.receive(java.util.Arrays.copyOfRange(
                        packet.bytes,i*Wire.PCM_BYTES,(i+1)*Wire.PCM_BYTES));
                    continue;
                }
                if(packet.kind==Wire.CONFIG){
                    if(wantMotion)submission.config(System.nanoTime());
                    Wire.Format f=new Wire.Format(packet.bytes);
                    if(!f.fits(w,h,requested,uhd))
                        throw new IOException("Out of range video format");
                    if(requestHd && f.width==3840)continue;
                    if(rejected!=null && f.width==rejected.width && f.height==rejected.height && f.fps==rejected.fps)continue;
                    rejected=null;
                    int previous=width>0?width:w;
                    boolean switchScreen=speed?DisplayFit.changed(previous,height>0?height:h,f.width,f.height):
                        (previous==3840)!=(f.width==3840);
                    closeOutput();
                    width=f.width;height=f.height;format=f;retried=false;needKey=false;
                    ui.post(()->{if(!closed){
                        if(switchScreen)display.request(f.width,f.height,f.fps);
                        screen.fit(f.width,f.height,wantMotion && !motionFailed);view.buffering(this);
                    }});
                    try{startOutput(f,null);}
                    catch(IOException|RuntimeException error){
                        if(f.width!=3840 && !(speed && f.fps>60))throw error;
                        requestLowerMode();
                    }
                    continue;
                }
                if(decoder==null && !requestHd && rejected==null)throw new IOException("AVC configuration required");
                // Acknowledge rejected frames already in transit, but do not feed
                // them into a codec that rejected the format.
                if(decoder!=null && (!needKey || packet.key())){
                    try{
                        decoder.feed(packet);submitted++;needKey=false;
                        if(!packet.repeat())originalInput.incrementAndGet();
                    }catch(IOException|RuntimeException err){
                        recoverDecoder();
                    }
                }
                synchronized(outputLock){receivedStamp=packet.stamp;outputLock.notifyAll();}
            }
        }catch(EOFException end){throw end;}
        catch(IOException|RuntimeException err){
            if(!closed && !(err instanceof java.net.SocketException))problem(err);
        }finally{
            feedback.interrupt();
            if(speaker!=null)speaker.close();
            closeOutput();
        }
    }
    private void closeOutput(){
        AvcOutput old=decoder;decoder=null;
        if(old!=null)old.close();
        MotionRenderer renderer=motion;motion=null;
        if(renderer!=null)renderer.close();
    }
    private void startOutput(Wire.Format f,String skip)throws IOException{
        if(wantMotion && (warmup==null || warmup.failed))motionFailed=true;
        if(wantMotion && !motionFailed && !closed){
            try{
                MotionRenderer renderer=new MotionRenderer(this,f.width,f.height,warmup);
                motionGoal=0;motion=renderer;
                Surface input=renderer.open(screen.getContext().getAssets(),surface);
                if(closed)throw new EOFException();
                decoder=new AvcOutput(this,true);decoder.start(input,f,skip);
                return;
            }catch(IOException|RuntimeException|LinkageError e){
                closeOutput();
                if(closed)throw new EOFException();
                motionFailed=true;
                Log.w("N3Duo","Motion initialization failed, falling back to native output",e);
            }
        }
        if(closed)throw new EOFException();
        decoder=new AvcOutput(this,false);decoder.start(surface,f,skip);
    }
    private void requestLowerMode(){
        closeOutput();
        needKey=false;
        String message;
        if(format.width==3840){
            requestHd=true;
            message="{\"type\":\"format\",\"requestHd\":true}";
        }else{
            rejected=format;
            message="{\"type\":\"format\",\"rejectHeight\":"+format.height+",\"rejectFps\":"+format.fps+"}";
        }
        synchronized(outputLock){
            report=message.getBytes(StandardCharsets.UTF_8);
            outputLock.notifyAll();
        }
    }
    private void recoverDecoder()throws IOException{
        try{retryDecoder();}
        catch(IOException|RuntimeException error){
            if(closed || format==null || format.width!=3840 && !(speed && format.fps>60))throw error;
            requestLowerMode();
        }
    }
    private void retryDecoder()throws IOException{
        long now=SystemClock.elapsedRealtime();
        // Bound retries. A decoder that jammed after displaying good frames
        // should be reopened on the same surface without dropping the session.
        boolean disableMotion=motion!=null;
        if(disableMotion)motionFailed=true;
        if(!disableMotion && restarts>0 && now-lastRestart<3000)throw new IOException("Decoder cannot recover");
        lastRestart=now;restarts++;
        boolean opened=decoder.shown;
        String skip=opened || disableMotion || format.width==3840?null:decoder.name;
        if(!opened && retried)throw new IOException("Decoder failed to start");
        retried=!opened;
        closeOutput();
        if(closed)throw new EOFException();
        startOutput(format,skip);
        synchronized(outputLock){
            needKey=true;
            report="{\"type\":\"key\",\"requestKey\":true}".getBytes(StandardCharsets.UTF_8);
            outputLock.notifyAll();
        }
    }
    void rendered(long stamp,int skipped,long timeNs,int originals){
        if(closed)return;
        decodeNs.addAndGet(timeNs);drop.addAndGet(skipped);
        if(originals>0){
            decodedOriginals.addAndGet(originals);
            real.incrementAndGet();
        }
        rendered.incrementAndGet();
        if(motion==null)onPicture();
        synchronized(outputLock){renderStamp=stamp;outputLock.notifyAll();}
    }
    private void feedback(OutputStream out){
        DataOutputStream data=new DataOutputStream(new BufferedOutputStream(out,8192));
        try{
            while(!closed){
                long input,shown,audioReceipt;
                byte[] stats;
                synchronized(outputLock){
                    while(!closed && receivedStamp==0 && renderStamp==0 && audioStamp==0 && report==null)outputLock.wait();
                    if(closed)return;
                    input=receivedStamp;shown=renderStamp;audioReceipt=audioStamp;stats=report;
                    receivedStamp=renderStamp=audioStamp=0;report=null;
                }
                if(audioReceipt>0){data.writeLong(Wire.AUDIO_ACK);data.writeLong(audioReceipt);}
                if(input>0)data.writeLong(input);
                if(shown>0)data.writeLong(-shown);
                if(stats!=null){data.writeLong(0);data.writeInt(stats.length);data.write(stats);}
                data.flush();
            }
        }catch(InterruptedException ignored){}
        catch(IOException e){disconnected();}
    }
    private final Runnable tick=new Runnable(){public void run(){
        if(closed)return;
        long now=SystemClock.elapsedRealtime(),n=rendered.get(),elapsed=Math.max(1,now-lastAt);
        long time=decodeNs.get(),count=n-lastCount;
        long originals=real.get();
        double speed=Math.round((originals-lastReal)*10000.0/elapsed)/10.0;
        long read=originalInput.get(),raw=decodedOriginals.get();
        double received=Math.round((read-lastOriginalInput)*10000.0/elapsed)/10.0;
        double decoded=Math.round((raw-lastRaw)*10000.0/elapsed)/10.0;
        lastOriginalInput=read;lastRaw=raw;
        lastReal=originals;
        double delay=count<=0?0:Math.round((time-lastDecode)/100000.0/count)/10.0;
        lastAt=now;lastCount=n;lastDecode=time;
        try{
            JSONObject s=new JSONObject().put("type","stats").put("width",width).put("height",height)
                .put("fps",speed).put("frames",n).put("originals",originals)
                .put("inputFps",received).put("decodedFps",decoded)
                .put("skippedFps",Math.max(0,Math.round((decoded-speed)*10.0)/10.0))
                .put("framesDropped",drop.get()).put("decodeMs",delay);
            // Keep the driver's precision for pacing. JSON values are
            // rounded for the on-screen meter and older senders.
            activeHz=display.describe(s);
            if(wantMotion){
                MotionRenderer renderer=motion;
                MotionStats.Sample frames=submission.sample(elapsed);
                boolean live=renderer!=null && !renderer.failed && !motionFailed && motionGoal>0;
                boolean bypass=motionFailed || warmup==null || warmup.failed;
                s.put("motionLight",live && renderer.light).put("motionReady",!bypass && warmup.elapsed>0);
                s.put("motionState",bypass?2:live?1:0).put("motionGoal",live?motionGoal:0)
                    .put("outputFps",bypass?speed:frames.total).put("extraFps",live?frames.extras:0)
                    .put("originalFps",bypass?speed:frames.endpoints).put("motionSkipped",frames.missed);
                s.put("statsSeq",++statsSequence).put("statsMs",elapsed);
                if(live){
                    renderer.times.report(s,elapsed);
                    renderer.health.observe(activeHz,frames.total,frames.extras,
                        s.optDouble("compositorHz",0),s.optDouble("presentFps",-1),
                        s.optInt("presentDrops",0),s.optInt("presentUnknown",-1));
                    int limit=renderer.health.limit();
                    if(limit>0)s.put("compositorLimit",limit);
                }
                if(frames.firstMs>=0)s.put("firstFrameMs",frames.firstMs);
                if(frames.renderMs>=0)s.put("renderMs",frames.renderMs);
                // A device can accept the shaders but still be unable to
                // keep up. Resume direct decode if even originals are starved.
                if(live && renderer.health.starved(speed,frames.total,frames.extras,activeHz))renderer.failed=true;
            }
            Wire.Format failed=rejected;
            if(failed!=null)s.put("rejectHeight",failed.height).put("rejectFps",failed.fps);
            if(speaker!=null){speaker.describe(s);view.audioState(s);}
            AvcOutput current=decoder;
            if(current!=null)s.put("decoderName",current.name).put("operatingFps",current.operatingFps);
            s.put("lowLatency",current!=null && current.lowLatency).put("inputFrames",submitted)
                .put("requestKey",needKey).put("requestHd",requestHd).put("decoderRetry",retried).put("decoderRestarts",restarts);
            String sound=!audio?"静音":s.optBoolean("muted")?"音量为零":s.optBoolean("playError")?"声音异常":
                s.optBoolean("audible")?(s.optBoolean("playingAudio")?"声音播放中":"收到声音"):"等待声音";
            view.report(DirectReceiver.this,String.format(Locale.CHINA,
                "直连    %d × %d    原始提交 %.1f 帧/秒    解码 %.1f ms    跳过 %d    %s    屏幕 %d Hz",
                width,height,speed,delay,drop.get(),sound,Math.round(s.optDouble("hz",0))),s);
            byte[] bytes=s.toString().getBytes(StandardCharsets.UTF_8);
            if(bytes.length<=Wire.MAX_REPORT)synchronized(outputLock){report=bytes;outputLock.notifyAll();}
        }catch(JSONException ignored){}
        ui.postDelayed(this,1000);
    }};
    void problem(Throwable err){
        if(!closed){
            Log.w("N3Duo","Direct video",err);
            ui.post(()->{if(!closed)view.stopped(this,"直连解码异常，请改用兼容模式");});
        }
    }
    void disconnected(){
        expired=true;
        if(!closed)ui.post(()->{if(!closed)view.stopped(this,"发送端已停止投屏");});
    }
    public void close(){
        if(closed)return;
        closed=true;started.countDown();
        if(screen!=null)screen.getHolder().removeCallback(this);
        ui.removeCallbacksAndMessages(null);
        synchronized(outputLock){outputLock.notifyAll();}
        if(speaker!=null)speaker.close();
        new Thread(()->{try{socket.close();}catch(IOException ignored){}},"N3 Direct close").start();
    }
}
