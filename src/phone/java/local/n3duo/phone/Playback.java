package local.n3duo.phone;

import android.content.Context;
import android.media.*;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.SystemClock;
import java.io.Closeable;
import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.locks.LockSupport;
import local.n3duo.shared.Wire;
import org.json.JSONObject;

/** Only an authorized playback mix. Neither transport opens a microphone.
 * The mixer has one owner. Slow opens, route recovery and short reads never
 * block the video encoder, UI thread or real-time WebRTC callback. */
final class Playback implements Closeable {
    // A true result transfers ownership of the array to the sender.
    interface Sink {boolean send(byte[] data,int peak);}
    private final MixHealth health=new MixHealth();
    private final MixProbe probe=new MixProbe();
    private final ArrayBlockingQueue<byte[]> rtc=new ArrayBlockingQueue<>(5);
    private final PlaybackTone tone=new PlaybackTone();
    private final byte[] silence=new byte[Wire.PCM_BYTES];
    private volatile Thread worker,probeThread;
    private volatile boolean closed,restart,asking,failed,ready;
    private volatile int recoveries;
    private volatile String format="";
    private volatile long lastTest;
    private long next;

    boolean start(Context context,MediaProjection projection,Sink sink){
        if(Build.VERSION.SDK_INT<29 || projection==null || closed)return false;
        AudioManager manager=context.getSystemService(AudioManager.class);
        worker=new Thread(()->run(projection,manager,sink),"N3 Playback mix");
        worker.start();return true;
    }
    private static final class Mix {
        final AudioRecord recorder;
        final PcmFrames frames;
        Mix(AudioRecord r,int hz,int ch){recorder=r;frames=new PcmFrames(hz,ch);}
    }
    private Mix open(MediaProjection projection,int offset){
        final int[] rates={48000,48000,44100,44100};
        for(int j=0;j<4 && !closed;j++){
            int i=(j+offset)%4,hz=rates[i],ch=(i&1)==0?2:1;
            AudioRecord record=null;
            try{
                // These are the three playback usages allowed by Android.
                // Our only local player is the explicitly requested mix test.
                AudioPlaybackCaptureConfiguration cfg=new AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build();
                int mask=ch==2?AudioFormat.CHANNEL_IN_STEREO:AudioFormat.CHANNEL_IN_MONO;
                AudioFormat fmt=new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(hz).setChannelMask(mask).build();
                int floor=AudioRecord.getMinBufferSize(hz,mask,AudioFormat.ENCODING_PCM_16BIT);
                if(floor<=0)continue;
                record=new AudioRecord.Builder().setAudioFormat(fmt)
                    .setBufferSizeInBytes(Math.max(floor*2,hz*ch/10)).setAudioPlaybackCaptureConfig(cfg).build();
                if(record.getState()!=AudioRecord.STATE_INITIALIZED)continue;
                record.startRecording();
                if(record.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING)continue;
                Mix mix=new Mix(record,hz,ch);
                format=(hz==48000?"48":"44.1")+" kHz "+(ch==1?"单声道":"立体声");
                record=null;
                return mix;
            }catch(RuntimeException ignored){}
            finally{release(record);}
        }
        return null;
    }
    private static void release(AudioRecord r){
        if(r==null)return;
        try{r.stop();}catch(RuntimeException ignored){}
        try{r.release();}catch(RuntimeException ignored){}
    }
    private void inspect(AudioManager am,AudioRecord record,long now){
        boolean suppressed=false,zero=false,music=false;
        try{
            AudioRecordingConfiguration c=record.getActiveRecordingConfiguration();
            suppressed=c!=null && c.isClientSilenced();
        }catch(RuntimeException ignored){}
        try{
            if(am!=null){music=am.isMusicActive();zero=am.getStreamVolume(AudioManager.STREAM_MUSIC)==0;}
        }catch(RuntimeException ignored){}
        health.route(now,music,zero,suppressed);
    }
    private void run(MediaProjection projection,AudioManager am,Sink sink){
        try{android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);}
        catch(RuntimeException ignored){}
        int offset=0;
        byte[] pcm=new byte[Wire.PCM_BYTES];
        while(!closed){
            Mix mix=null;
            try{
                restart=false;
                mix=open(projection,offset);
                if(mix!=null && !closed){
                    PcmFrames frames=mix.frames;
                    health.opened(SystemClock.elapsedRealtime());
                    long inspectAt=0;
                    while(!closed && !restart){
                        int n=mix.recorder.read(frames.data,frames.offset(),frames.remaining(),AudioRecord.READ_NON_BLOCKING);
                        long now=SystemClock.elapsedRealtime();
                        if(closed || restart)break;
                        if(now>=inspectAt){inspect(am,mix.recorder,now);inspectAt=now+500;}
                        if(health.stalled(now,n,n==AudioRecord.ERROR_DEAD_OBJECT))break;
                        if(n<=0){
                            LockSupport.parkNanos(n<0?18000000L:2500000L);
                            continue;
                        }
                        if(!frames.add(n))continue;
                        int peak=frames.emit(pcm);
                        failed=false;ready=true;
                        health.samples(now,peak);
                        probe.check(pcm,now);
                        if(sink!=null){
                            if(!sink.send(pcm,peak))continue;
                        }else if(!rtc.offer(pcm)){rtc.poll();rtc.offer(pcm);}
                        pcm=new byte[Wire.PCM_BYTES];
                    }
                }
            }catch(RuntimeException ignored){}
            finally{
                ready=false;
                if(mix!=null)release(mix.recorder);
                rtc.clear();
            }
            if(closed)break;
            recoveries++;
            offset=(offset+1)%4;
            if(!restart){
                failed=true;
                long until=SystemClock.elapsedRealtime()+health.backoff();
                while(!closed && !restart && SystemClock.elapsedRealtime()<until)
                    LockSupport.parkNanos(30000000L);
            }else failed=false;
        }
    }
    void retry(){
        if(worker==null || closed)return;
        restart=true;LockSupport.unpark(worker);
    }
    void test(){asking=true;}
    // This test is played as ordinary phone media ONLY after explicit consent.
    // It is never injected into the outgoing channel. A positive result must
    // come from recognition after AudioPlaybackCapture returned PCM.
    synchronized void checkMix(){
        if(closed || worker==null || (probeThread!=null && probeThread.isAlive()) ||
           !probe.begin(SystemClock.elapsedRealtime()))return;
        probeThread=new Thread(()->{
            AudioTrack track=null;
            try{
                byte[] data=PlaybackTone.complete();
                if(closed)return;
                track=new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_ALL).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(48000)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(data.length).build();
                if(track.write(data,0,data.length)!=data.length){probe.failed();return;}
                if(closed)return;
                track.play();
                Thread.sleep(950);
            }catch(InterruptedException ignored){}
            catch(RuntimeException e){probe.failed();}
            finally{
                if(track!=null){
                    try{track.stop();}catch(RuntimeException ignored){}
                    try{track.release();}catch(RuntimeException ignored){}
                }
            }
        },"N3 Internal sound check");
        probeThread.start();
    }
    String notice(JSONObject s){
        long now=SystemClock.elapsedRealtime();
        if(s.optBoolean("muted"))return "投影媒体音量为零";
        if(s.optBoolean("playError"))return "投影音频输出异常，点此诊断";
        if(failed)return "内录中断，正在重连";
        if(!ready)return "等待手机系统内录";
        if(health.silentMedia(now))return "媒体播放时内录静音，点此诊断";
        if(health.heard(now)){
            if(!s.optBoolean("audible"))return "手机采到声音，等待投影收音";
            return s.optBoolean("playingAudio")?"手机采到声音，投影正在播放":"手机采到声音，投影已收音";
        }
        return health.state(now);
    }
    String status(JSONObject s,boolean direct){
        long now=SystemClock.elapsedRealtime();
        String source=failed?"内录读取中断，正在重连":!ready?"等待系统内录数据":health.state(now);
        String output="";
        if(s!=null){
            if(s.optBoolean("muted"))output="投影媒体音量为零";
            else if(s.optBoolean("playError"))output=s.has("audioRestarts")?"投影音频输出异常，等待重试":"投影音频输出异常";
            else if(ready && health.silentMedia(now))output="请点声音诊断，或试用系统投屏";
            else if(s.optBoolean("audible"))output=s.optBoolean("playingAudio")?"投影正在播放声音":"投影收到声音";
            else if(s.optBoolean("recentAudio"))output="此前有声音送达投影";
            else if(s.optLong("audioPackets")>0)output=direct?"投影当前未检测到声音":"音频包已送达";
            else output="等待投影收音";
        }
        if(s!=null && s.optLong("audioRestarts")>0 && !s.optBoolean("playError"))
            output+="  ·  音频输出恢复 "+s.optLong("audioRestarts")+" 次";
        String check=probe.status(now);
        String reading=source+(ready && !format.isEmpty()?"  ·  "+format:"")+(recoveries>0?"  ·  重连 "+recoveries+" 次":"");
        if(!output.isEmpty())reading+="\n"+output;
        if(!check.isEmpty())reading+="\n"+check;
        if(lastTest>0 && now-lastTest<3200)reading+="\n正在投影试音";
        return reading;
    }
    // With the SDK audio recorder disabled we supply the WebRTC clock.
    // Do not drain all old samples in a burst after a scheduling pause.
    long fill(ByteBuffer data,int format,int channels,int rate,int count,long captureNs){
        long now=System.nanoTime();
        if(next==0 || next<now-25000000L)next=now;
        while(next>now && !closed){
            LockSupport.parkNanos(next-now);
            if(Thread.currentThread().isInterrupted())break;
            now=System.nanoTime();
        }
        next+=10000000L;
        byte[] pcm=rtc.poll();
        if(asking){asking=false;tone.start();}
        if(tone.active() && !closed){
            pcm=new byte[Wire.PCM_BYTES];lastTest=SystemClock.elapsedRealtime();
            for(int i=0;i<pcm.length;i+=4){
                int y=tone.sample();
                pcm[i]=pcm[i+2]=(byte)y;
                pcm[i+1]=pcm[i+3]=(byte)(y>>8);
            }
        }
        if(pcm==null || closed)pcm=silence;
        data.clear();
        if(format==AudioFormat.ENCODING_PCM_16BIT && rate==48000 && channels==2 && data.remaining()==1920)
            data.put(pcm);
        else if(format==AudioFormat.ENCODING_PCM_16BIT && rate==48000 && channels==1 && data.remaining()==960){
            for(int i=0;i<1920;i+=4){data.put(pcm[i]);data.put(pcm[i+1]);}
        }
        while(data.hasRemaining())data.put((byte)0);
        data.rewind();
        return now;
    }
    public synchronized void close(){
        closed=true;rtc.clear();
        if(worker!=null)worker.interrupt();
        if(probeThread!=null)probeThread.interrupt();
    }
}
