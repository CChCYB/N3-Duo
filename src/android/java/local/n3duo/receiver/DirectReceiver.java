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
import local.n3duo.shared.Wire;
import org.json.*;

/** Session bound to one foreground Surface and one authenticated sender. */
final class DirectReceiver implements Feed,SurfaceHolder.Callback {
    private final Stream.View view;
    private final Socket socket;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final CountDownLatch started=new CountDownLatch(1);
    private final Object outputLock=new Object();
    private final int w,h,requested;
    final boolean audio;
    volatile boolean expired;
    private volatile boolean closed;
    private volatile Surface surface;
    private DirectSurface screen;
    private ScreenMode display;
    private volatile Speaker speaker;
    private volatile AvcOutput decoder;
    private volatile boolean needKey;
    private volatile long submitted;
    private volatile boolean retried;
    private Wire.Format format;
    private volatile int width,height;
    private long lastAt,lastCount,lastDecode;
    private final AtomicLong rendered=new AtomicLong(),drop=new AtomicLong(),decodeNs=new AtomicLong();
    private long receivedStamp,renderStamp,audioStamp;
    private byte[] report;

    DirectReceiver(Stream.View v,Socket peer,JSONObject request)throws IOException{
        view=v;socket=peer;
        audio=request.optBoolean("audio",false);
        w=request.optInt("w");h=request.optInt("h");requested=request.optInt("fps");
        if(!((w==1280 && h==720)||(w==1920 && h==1080)) || requested<1 || requested>240)
            throw new IOException("Unsupported direct geometry");
    }
    void attach(DirectSurface target,ScreenMode mode){
        screen=target;display=mode;
        display.request(w,h,requested);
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
                if(closed)break;
                if(packet.kind!=Wire.CONFIG && decoder!=null && !retried && !decoder.shown &&
                   (decoder.errored || decoder.firstInput>0 && SystemClock.elapsedRealtime()-decoder.firstInput>3500)){
                    retryDecoder();
                }
                if(packet.kind==Wire.PING)continue;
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
                    Wire.Format f=new Wire.Format(packet.bytes);
                    if(Math.max(f.width,f.height)>w || Math.min(f.width,f.height)>h || f.fps>requested)
                        throw new IOException("Out of range video format");
                    if(decoder!=null)decoder.close();
                    width=f.width;height=f.height;format=f;retried=false;needKey=false;
                    ui.post(()->{if(!closed){screen.fit(f.width,f.height);view.buffering(this);}});
                    decoder=new AvcOutput(this);
                    decoder.start(surface,f,null);
                    continue;
                }
                if(decoder==null)throw new IOException("AVC configuration required");
                if(!needKey || packet.kind==Wire.KEY){
                    try{
                        decoder.feed(packet);submitted++;needKey=false;
                    }catch(IOException|RuntimeException err){
                        if(retried || decoder.shown)throw err;
                        retryDecoder();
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
            if(decoder!=null)decoder.close();
        }
    }
    private void retryDecoder()throws IOException{
        retried=true;
        String skip=decoder.name;
        decoder.close();
        if(closed)throw new EOFException();
        decoder=new AvcOutput(this);
        decoder.start(surface,format,skip);
        needKey=true;
    }
    void rendered(long stamp,int skipped,long timeNs){
        if(closed)return;
        decodeNs.addAndGet(timeNs);drop.addAndGet(skipped);
        if(rendered.incrementAndGet()==1)ui.post(()->{if(!closed)view.playing(this);});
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
        double speed=Math.round(count*10000.0/elapsed)/10.0;
        double delay=count<=0?0:Math.round((time-lastDecode)/100000.0/count)/10.0;
        lastAt=now;lastCount=n;lastDecode=time;
        try{
            JSONObject s=new JSONObject().put("type","stats").put("width",width).put("height",height)
                .put("fps",speed).put("frames",n).put("framesDropped",drop.get()).put("decodeMs",delay);
            display.describe(s);
            if(speaker!=null){speaker.describe(s);view.audioState(s);}
            AvcOutput current=decoder;
            s.put("lowLatency",current!=null && current.lowLatency).put("inputFrames",submitted)
                .put("requestKey",needKey).put("decoderRetry",retried);
            String sound=!audio?"静音":s.optBoolean("muted")?"音量为零":s.optBoolean("playError")?"声音异常":
                s.optBoolean("audible")?(s.optBoolean("playingAudio")?"声音播放中":"收到声音"):"等待声音";
            view.report(DirectReceiver.this,String.format(Locale.CHINA,
                "直连    %d × %d    %.1f 帧/秒    解码 %.1f ms    跳过 %d    %s    屏幕 %d Hz",
                width,height,speed,delay,drop.get(),sound,Math.round(s.optDouble("hz",0))));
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
        if(!closed)ui.post(()->{if(!closed)view.stopped(this,"手机已停止投屏");});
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
