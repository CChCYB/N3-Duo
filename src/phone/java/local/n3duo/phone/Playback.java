package local.n3duo.phone;

import android.media.*;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.SystemClock;
import java.io.Closeable;
import java.nio.ByteBuffer;
import org.json.JSONObject;

/** SDK 29+ playback audio only. No microphone source or microphone fallback. */
final class Playback implements Closeable {
    private volatile AudioRecord record;
    private final byte[] samples=new byte[1920];
    private final short[] input=new short[960];
    private ByteBuffer nativePcm;
    private int channels,rate;
    private volatile long lastSignal,lastTest;
    private volatile boolean askTone;
    private final PlaybackTone tone=new PlaybackTone();
    volatile boolean failed;
    private long next;
    boolean start(MediaProjection projection) {
        if(Build.VERSION.SDK_INT<29)return false;
        // Some devices expose the playback mix as mono or as 44.1 kHz.
        // No attempt ever falls back to an AudioSource or to a microphone.
        for(int hz:new int[]{48000,44100})for(int ch:new int[]{2,1})
            if(open(projection,hz,ch))return true;
        failed=true;return false;
    }
    private boolean open(MediaProjection projection,int hz,int ch) {
        try {
            AudioPlaybackCaptureConfiguration cfg=new AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .excludeUid(android.os.Process.myUid()).build();
            int mask=ch==2?AudioFormat.CHANNEL_IN_STEREO:AudioFormat.CHANNEL_IN_MONO;
            AudioFormat fmt=new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(hz).setChannelMask(mask).build();
            int floor=AudioRecord.getMinBufferSize(hz,mask,AudioFormat.ENCODING_PCM_16BIT);
            if(floor<=0)return false;
            rate=hz;channels=ch;
            record=new AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(Math.max(floor*2,hz*ch/10))
                .setAudioPlaybackCaptureConfig(cfg).build();
            record.startRecording();
            if(record.getRecordingState()==AudioRecord.RECORDSTATE_RECORDING)return true;
        }catch(RuntimeException ignored){}
        close();return false;
    }
    // The direct channel is clocked by the audio device itself. Blocking reads
    // collect one complete 10 ms block even on devices that deliver in bursts.
    boolean block(byte[] target){
        AudioRecord a=record;
        if(a!=null && rate==48000 && channels==2){
            try{
                if(nativePcm==null)nativePcm=ByteBuffer.allocateDirect(target.length);
                nativePcm.clear();
                int n=a.read(nativePcm,target.length,AudioRecord.READ_BLOCKING);
                if(n>0){
                    nativePcm.rewind();nativePcm.get(target,0,n);
                    if(n<target.length)java.util.Arrays.fill(target,n,target.length,(byte)0);
                    failed=false;
                    boolean active=local.n3duo.shared.Wire.hasSignal(target);
                    if(active)lastSignal=SystemClock.elapsedRealtime();
                    return active;
                }
                if(n<0)failed=true;
            }catch(RuntimeException e){failed=true;}
        }
        read(target);
        return local.n3duo.shared.Wire.hasSignal(target);
    }
    void stopRead(){
        AudioRecord a=record;
        if(a!=null)try{a.stop();}catch(RuntimeException ignored){}
    }
    void test(){askTone=true;}
    boolean heard(){return lastSignal>0 && SystemClock.elapsedRealtime()-lastSignal<4000;}
    String status(JSONObject s,boolean direct){
        long now=SystemClock.elapsedRealtime();
        boolean testing=lastTest>0 && now-lastTest<3500;
        String source=testing?"正在试音":failed?"系统内录不可用":heard()?"手机采到应用声音":
            (lastSignal>0 && now-lastSignal<30000?"刚才采到过声音":"暂未采到应用声音");
        String output="";
        if(s!=null){
            if(s.optBoolean("muted"))output="投影媒体音量为零";
            else if(s.optBoolean("playError"))output="投影音频输出异常";
            else if(s.optBoolean("audible"))output=s.optBoolean("playingAudio")?"投影已收音，正在播放":"投影收到声音";
            else if(s.optBoolean("recentAudio"))output="投影刚才收到过声音";
            else if(s.optLong("audioPackets")>0)output=direct?"投影端未检测到声音":"已传音频包";
            else output="等待投影收音";
        }
        return source+(output.isEmpty()?"":"  ·  "+output);
    }
    // Read ten milliseconds at a time. A stalled consumer skips missed
    // deadlines so it cannot generate a burst of stale audio.
    long read(byte[] target) {
        long now=System.nanoTime();
        if(next==0 || next<now-30000000L)next=now;
        while(next>now){
            java.util.concurrent.locks.LockSupport.parkNanos(next-now);
            if(Thread.currentThread().isInterrupted())break;
            now=System.nanoTime();
        }
        next+=10000000L;
        AudioRecord a=record;
        int got=0;
        if(a!=null){
            try {
                int wanted=rate/100*channels;
                got=a.read(input,0,wanted,AudioRecord.READ_NON_BLOCKING);
                if(got<0){got=0;failed=true;}
                else if(got>0)failed=false;
            }catch(RuntimeException ignored){failed=true;}
        }
        if(askTone){askTone=false;tone.start();}
        int peak=0;
        for(int i=0;i<480;i++){
            int ix=(i*rate/48000)*channels;
            int left=ix<got?input[ix]:0;
            int right=channels==2 && ix+1<got?input[ix+1]:left;
            peak=Math.max(peak,Math.max(Math.abs(left),Math.abs(right)));
            if(tone.active())left=right=tone.sample();
            int off=4*i;
            target[off]=(byte)left;target[off+1]=(byte)(left>>8);
            target[off+2]=(byte)right;target[off+3]=(byte)(right>>8);
        }
        if(peak>=32)lastSignal=SystemClock.elapsedRealtime();
        if(tone.active())lastTest=SystemClock.elapsedRealtime();
        return now;
    }
    long fill(ByteBuffer data,int format,int channels,int rate,int count,long captureNs) {
        long now=read(samples);
        data.clear();
        if(format==AudioFormat.ENCODING_PCM_16BIT && rate==48000 && channels==2 && data.remaining()==1920)
            data.put(samples);
        else if(format==AudioFormat.ENCODING_PCM_16BIT && rate==48000 && channels==1 && data.remaining()==960){
            for(int i=0;i<1920;i+=4){data.put(samples[i]);data.put(samples[i+1]);}
        }else if(record!=null)failed=true;
        while(data.hasRemaining())data.put((byte)0);
        data.rewind();
        return now;
    }
    public void close() {
        AudioRecord a=record;record=null;
        if(a!=null){try{a.stop();}catch(RuntimeException ignored){}a.release();}
    }
}
