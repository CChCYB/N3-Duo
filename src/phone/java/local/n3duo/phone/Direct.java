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
    private final boolean audio;
    private final MediaProjection projection;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final PairClient pairing=new PairClient();
    private final Playback playback=new Playback();
    private final Deque<Wire.Packet> queue=new ArrayDeque<>();
    private int sounds;
    private long audioSent,audioAck;
    private volatile long missed,pressureUntil;
    private final SoundWindow audioWindow=new SoundWindow();
    private long previousMissed;
    private volatile long requestedTest;
    private long confirmedTest,playedTest;
    private volatile boolean closed;
    volatile boolean online;
    private volatile FastCapture capture;
    private volatile Thread writer,sound;
    private long previousAt,previousIn,previousOut,previousSkipped,connectedAt;
    private volatile long lastFeedback;
    private long sumUs,samples;
    private int sampleMs=-1;

    Direct(CastService c,Lan network,InetAddress ip,String pin,Quality q,boolean share,MediaProjection mp){
        owner=c;lan=network;address=ip;code=pin;quality=q;audio=share;projection=mp;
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
    JSONObject request()throws JSONException{
        return new JSONObject().put("fast",1).put("w",quality.limit).put("h",quality.shortEdge)
            .put("fps",quality.fps).put("audio",audio);
    }
    private void begin(){
        if(closed)return;
        try{
            Mirror.prepare(owner);
            CastService.testable=audio;
            owner.update("低延迟直连","正在启动画面"+(audio?"和内部声音":""));
            capture=new FastCapture(owner,projection,quality,this);
            capture.start();
            if(audio){
                sound=new Thread(()->{
                    try{
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_MORE_FAVORABLE);
                        if(!closed)playback.start(projection);
                        int tail=0;
                        byte[] data=new byte[Wire.PCM_BYTES];
                        while(!closed){
                            boolean signal=playback.block(data);
                            long probe=requestedTest;
                            if(probe>0 && SystemClock.elapsedRealtime()-probe<700)continue;
                            // Finish the audio device's current buffer at the end of a
                            // sound, but do not fill the TLS socket with digital silence.
                            if(signal)tail=12;
                            else if(tail>0)tail--;
                            else continue;
                            enqueue(new Wire.Packet(Wire.PCM,0,data));
                            data=new byte[Wire.PCM_BYTES];
                        }
                    }catch(RuntimeException e){playback.failed=true;}
                    finally{playback.close();}
                },"N3 Playback mix");sound.start();
            }
            connectedAt=previousAt=SystemClock.elapsedRealtime();
            ui.postDelayed(guard,2000);
        }catch(RuntimeException|LinkageError e){fail("系统无法启动低延迟录屏，请切换兼容模式");}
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
                if(c!=null && stamp<=now)c.ack(stamp);
            }else if(stamp<0){
                long us=now+stamp;
                if(us>0 && us<30000000L){sumUs+=us;samples++;}
            }else{
                int n=in.readInt();
                if(n<2 || n>Wire.MAX_REPORT)throw new IOException("Bad feedback");
                byte[] b=new byte[n];in.readFully(b);
                try{
                    JSONObject s=new JSONObject(new String(b,StandardCharsets.UTF_8));
                    lastFeedback=SystemClock.elapsedRealtime();
                    final int latency=samples>0?(int)((sumUs/samples+500)/1000):-1;
                    sumUs=samples=0;
                    ui.post(()->{if(!closed)report(s,latency);});
                }catch(JSONException e){throw new IOException("Bad feedback");}
            }
        }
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
        String detail=String.format(Locale.CHINA,
            "%d × %d  ·  上限 %d 帧/秒\n手机采集 %d  ·  编码 %d  ·  解码 %.1f 帧/秒",
            c.width,c.height,c.fps,read,sent,s.optDouble("fps",0));
        detail+=Mirror.refreshRate(s);
        if(c.virtualHz>0)detail+="\n录屏显示 "+c.virtualHz+" Hz";
        if(latency>=0)detail+="  ·  回执 "+latency+" ms";
        detail+="\n本次采样合并 "+bypassed+" 帧";
        long skipped=missed;
        boolean audioPressure=audio && skipped-previousMissed>=5;
        previousMissed=skipped;
        if(requestedTest>0 && s.optLong("chime")==requestedTest)confirmedTest=requestedTest;
        if(requestedTest>0 && s.optLong("chimePlayed")==requestedTest)playedTest=requestedTest;
        detail+="\n"+(audio?playback.status(s,true):"静音");
        if(audioPressure)detail+="\n音频不连续，可试兼容档";
        if(audio && requestedTest>0 && now-requestedTest<25000){
            String note=playedTest==requestedTest?"投影端已播放试音":confirmedTest==requestedTest?"试音已送达":
                now-requestedTest>8000?"未收到试音回执":"试音发送中";
            detail+="\n"+note;
        }
        owner.update("低延迟直连",detail);
        c.feedback(latency,s.optDouble("decodeMs",0),s.optBoolean("requestKey"));
    }
    void enqueue(Wire.Packet p){
        synchronized(queue){
            if(closed)return;
            if(p.kind==Wire.PCM && sounds>=audioWindow.queuedLimit()){
                for(Iterator<Wire.Packet> i=queue.iterator();i.hasNext();){
                    if(i.next().kind==Wire.PCM){i.remove();sounds--;missed++;long now=SystemClock.elapsedRealtime();audioWindow.congestion(now);pressureUntil=now+4000;break;}
                }
            }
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
        if(sound!=null){sound.interrupt();playback.stopRead();}
        synchronized(queue){queue.clear();queue.notifyAll();}
        pairing.close();
    }
}
