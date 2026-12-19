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
    private final ArrayBlockingQueue<byte[]> queue=new ArrayBlockingQueue<>(5);
    private final Thread thread=new Thread(this,"N3 Media sound");
    private volatile boolean closed,failed;
    private volatile long nonzero,advance,packets,written,receivedTest,playedTest;
    private volatile byte[] testData;
    void start(){thread.start();}
    void chime(byte[] b,long id){
        if(closed)return;
        testData=b;receivedTest=id;
        queue.clear();queue.offer(b);
    }
    void receive(byte[] b){
        if(closed)return;
        packets++;
        if(Wire.hasSignal(b))nonzero=SystemClock.elapsedRealtime();
        if(!queue.offer(b)){
            // A delayed AudioTrack must still get the whole user-requested
            // chime before it resumes normal (replaceable) app audio.
            byte[] first=queue.peek();
            if(first!=null && first==testData)return;
            queue.poll();queue.offer(b);
        }
    }
    void describe(JSONObject s)throws JSONException{
        long now=SystemClock.elapsedRealtime();
        s.put("chime",receivedTest).put("chimePlayed",playedTest)
            .put("audible",nonzero>0 && now-nonzero<4000)
            .put("recentAudio",nonzero>0 && now-nonzero<30000)
            .put("audioPackets",packets).put("audioBytes",written)
            .put("playingAudio",advance>0 && now-advance<1800)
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
        return builder.build();
    }
    public void run(){
        AudioTrack track=null;
        try{
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
            try{track=open(true);}catch(RuntimeException e){track=open(false);}
            track.play();
            int position=track.getPlaybackHeadPosition();
            while(!closed){
                byte[] data=queue.take();
                long probe=data==testData?receivedTest:0;
                int before=track.getPlaybackHeadPosition();
                int off=0;
                while(off<data.length && !closed){
                    int n=track.write(data,off,data.length-off,AudioTrack.WRITE_BLOCKING);
                    if(n<=0){failed=true;return;}
                    written+=n;off+=n;
                }
                int current=track.getPlaybackHeadPosition();
                if(current!=position){position=current;advance=SystemClock.elapsedRealtime();}
                if(probe>0 && !closed && current!=before){
                    playedTest=probe;
                    if(data==testData)testData=null;
                }
            }
        }catch(InterruptedException ignored){}
        catch(RuntimeException e){failed=true;}
        finally{
            if(track!=null){
                try{track.pause();track.flush();}catch(RuntimeException ignored){}
                track.release();
            }
        }
    }
    void close(){closed=true;thread.interrupt();queue.clear();}
}
