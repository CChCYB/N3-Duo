package local.n3duo.receiver;

import android.media.*;
import android.os.Build;
import android.os.SystemClock;
import java.util.concurrent.ArrayBlockingQueue;
import local.n3duo.shared.Wire;
import org.json.*;

/** Bounded PCM playout. Video decoding never waits for the audio device. */
final class Speaker implements Runnable {
    private static final int HZ=48000;
    private static final class Sound {
        final byte[] data;
        final long probe,at=SystemClock.elapsedRealtime();
        Sound(byte[] b,long id){data=b;probe=id;}
    }
    private final ArrayBlockingQueue<Sound> queue=new ArrayBlockingQueue<>(5);
    private final Thread thread=new Thread(this,"N3 Media sound");
    private volatile boolean closed,failed;
    private volatile long nonzero,advance,packets,written,receivedTest,playedTest,drops,restarts;
    void start(){thread.start();}
    void chime(byte[] b,long id){
        if(closed)return;
        receivedTest=id;queue.clear();queue.offer(new Sound(b,id));
    }
    void receive(byte[] b){
        if(closed)return;
        packets++;
        if(Wire.hasSignal(b))nonzero=SystemClock.elapsedRealtime();
        Sound sound=new Sound(b,0);
        if(!queue.offer(sound)){
            // Keep an explicitly requested test in front of replaceable media.
            Sound first=queue.peek();
            if(first!=null && first.probe!=0)return;
            if(first!=null && queue.remove(first))drops++;
            queue.offer(sound);
        }
    }
    void describe(JSONObject s)throws JSONException{
        long now=SystemClock.elapsedRealtime();
        s.put("chime",receivedTest).put("chimePlayed",playedTest)
            .put("audible",nonzero>0 && now-nonzero<4000)
            .put("recentAudio",nonzero>0 && now-nonzero<30000)
            .put("audioPackets",packets).put("audioBytes",written)
            .put("audioDrops",drops).put("audioRestarts",restarts)
            .put("playingAudio",!failed && advance>0 && now-advance<1800)
            .put("playError",failed);
    }
    private AudioTrack open(boolean low){
        int floor=AudioTrack.getMinBufferSize(HZ,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack.Builder builder=new AudioTrack.Builder()
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(HZ).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(Math.max(floor,Wire.PCM_BYTES*4));
        if(low && Build.VERSION.SDK_INT>=26)builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
        AudioTrack track=builder.build();
        try{
            if(track.getState()!=AudioTrack.STATE_INITIALIZED)throw new IllegalStateException("AudioTrack init");
            track.play();
            if(track.getPlayState()!=AudioTrack.PLAYSTATE_PLAYING)throw new IllegalStateException("AudioTrack play");
            return track;
        }catch(RuntimeException e){release(track);throw e;}
    }
    private static void release(AudioTrack track){
        if(track==null)return;
        try{track.pause();track.flush();}catch(RuntimeException ignored){}
        try{track.release();}catch(RuntimeException ignored){}
    }
    public void run(){
        try{android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);}
        catch(RuntimeException ignored){}
        boolean low=Build.VERSION.SDK_INT>=26;
        long retry=120;
        Sound sound=null;
        while(!closed){
            AudioTrack track=null;
            try{
                if(sound==null)sound=queue.take();
                if(closed)return;
                try{track=open(low);}
                catch(RuntimeException e){
                    if(!low || closed)throw e;
                    low=false;track=open(false);
                }
                int position=track.getPlaybackHeadPosition();
                long lastWrite=0,noAdvance=0;
                while(!closed){
                    if(sound==null)sound=queue.take();
                    if(closed)return;
                    long now=SystemClock.elapsedRealtime();
                    boolean stale=sound.probe==0?now-sound.at>180:(now-sound.at>3000 || sound.probe!=receivedTest);
                    if(stale){
                        sound=null;continue;
                    }
                    int before=track.getPlaybackHeadPosition();
                    int off=0;
                    long progress=now;
                    while(!closed && off<sound.data.length){
                        int n=track.write(sound.data,off,sound.data.length-off,AudioTrack.WRITE_NON_BLOCKING);
                        now=SystemClock.elapsedRealtime();
                        if(n<0 || (n==0 && now-progress>=650))throw new IllegalStateException("AudioTrack write");
                        if(n==0){Thread.sleep(2);continue;}
                        off+=n;written+=n;progress=now;
                    }
                    if(closed)return;
                    int current=track.getPlaybackHeadPosition();
                    if(sound.probe>0){
                        long until=now+250;
                        while(current==before && !closed && SystemClock.elapsedRealtime()<until){
                            Thread.sleep(5);current=track.getPlaybackHeadPosition();
                        }
                        if(closed)return;
                        if(current==before)throw new IllegalStateException("No test playout");
                        playedTest=sound.probe;
                    }
                    if(current!=position){
                        position=current;advance=now;failed=false;retry=120;noAdvance=0;
                    }else if(noAdvance==0 || now-lastWrite>250)noAdvance=now;
                    else if(now-noAdvance>1200)throw new IllegalStateException("AudioTrack stalled");
                    lastWrite=now;
                    sound=null;
                }
            }catch(InterruptedException e){return;}
            catch(RuntimeException e){
                if(closed)return;
                failed=true;advance=0;low=false;restarts++;
                // Never replay old media after a route change. An explicit
                // test may be retried briefly until its playback is confirmed.
                if(sound!=null && sound.probe==0)sound=null;
            }finally{release(track);}
            if(!closed){
                try{Thread.sleep(retry);}catch(InterruptedException e){return;}
                retry=Math.min(2000,retry*2);
            }
        }
    }
    void close(){closed=true;thread.interrupt();queue.clear();}
}
