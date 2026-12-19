package local.n3duo.receiver;

import android.media.*;
import android.os.Build;
import android.view.Surface;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;
import local.n3duo.shared.Wire;

/** H.264 to a display surface. Keep reference frames in the codec and only
 * skip already decoded output when a fresher frame is ready to present. */
final class AvcOutput {
    private final DirectReceiver receiver;
    private final Map<Long,Long> submitted=new LinkedHashMap<>();
    private MediaCodec codec;
    private Thread drain;
    private volatile boolean closed;
    volatile boolean shown,errored;
    long firstInput;
    String name;
    boolean lowLatency;
    AvcOutput(DirectReceiver sink){receiver=sink;}
    void start(Surface surface,Wire.Format format,String skip)throws IOException{
        MediaCodecInfo[] list=new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos();
        if(Build.VERSION.SDK_INT>=29)Arrays.sort(list,(a,b)->Boolean.compare(b.isHardwareAccelerated(),a.isHardwareAccelerated()));
        for(MediaCodecInfo info:list){
            if(info.isEncoder() || info.getName().equals(skip))continue;
            MediaCodecInfo.CodecCapabilities caps;
            try{caps=info.getCapabilitiesForType("video/avc");}
            catch(IllegalArgumentException ignored){continue;}
            boolean supports=Build.VERSION.SDK_INT>=30 && caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency);
            for(int mode=supports?1:0;mode>=0;mode--){
                MediaCodec trial=null;
                try{
                    MediaFormat m=MediaFormat.createVideoFormat("video/avc",format.width,format.height);
                    m.setInteger(MediaFormat.KEY_PRIORITY,0);
                    m.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,Wire.MAX_NAL);
                    m.setInteger(MediaFormat.KEY_FRAME_RATE,format.fps);
                    m.setByteBuffer("csd-0",format.csd0.duplicate());
                    if(format.csd1!=null)m.setByteBuffer("csd-1",format.csd1.duplicate());
                    if(mode==1)m.setInteger(MediaFormat.KEY_LOW_LATENCY,1);
                    trial=MediaCodec.createByCodecName(info.getName());
                    trial.configure(m,surface,null,0);
                    trial.start();
                    codec=trial;lowLatency=mode==1;name=info.getName();
                    drain=new Thread(this::output,"N3 Direct decode");drain.start();return;
                }catch(IOException|RuntimeException e){
                    if(trial!=null)try{trial.release();}catch(RuntimeException ignored){}
                }
            }
        }
        throw new IOException("No usable AVC decoder");
    }
    void feed(Wire.Packet p)throws IOException{
        int index=codec.dequeueInputBuffer(1200000);
        if(index<0)throw new IOException("Decoder blocked");
        ByteBuffer b=codec.getInputBuffer(index);
        if(b==null || b.capacity()<p.bytes.length)throw new IOException("AVC frame too large");
        b.clear();b.put(p.bytes);
        synchronized(submitted){
            if(submitted.size()>30)submitted.remove(submitted.keySet().iterator().next());
            submitted.put(p.stamp,System.nanoTime());
        }
        codec.queueInputBuffer(index,0,p.bytes.length,p.stamp,p.kind==Wire.KEY?MediaCodec.BUFFER_FLAG_KEY_FRAME:0);
        if(firstInput==0)firstInput=android.os.SystemClock.elapsedRealtime();
    }
    private void output(){
        try{
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            while(!closed){
                int current=codec.dequeueOutputBuffer(info,20000);
                if(current<0)continue;
                long stamp=info.presentationTimeUs;
                int skipped=0;
                for(int n=0;n<3 && !closed;n++){
                    int newer=codec.dequeueOutputBuffer(info,0);
                    if(newer<0)break;
                    codec.releaseOutputBuffer(current,false);
                    synchronized(submitted){submitted.remove(stamp);}
                    current=newer;stamp=info.presentationTimeUs;skipped++;
                }
                // Sender PTS is a phone clock token. Do not let SurfaceFlinger
                // schedule a frame against an unrelated device's uptime.
                if(closed)codec.releaseOutputBuffer(current,false);
                else codec.releaseOutputBuffer(current,System.nanoTime());
                Long start;
                synchronized(submitted){start=submitted.remove(stamp);}
                if(!closed && stamp>0){
                    shown=true;
                    receiver.rendered(stamp,skipped,start==null?0:System.nanoTime()-start);
                }
            }
        }catch(RuntimeException e){
            if(!closed){
                errored=true;
                if(shown)receiver.problem(e);
            }
        }
    }
    void close(){
        closed=true;
        if(drain!=null)try{drain.join(450);}catch(InterruptedException e){Thread.currentThread().interrupt();}
        if(codec!=null){
            try{codec.stop();}catch(RuntimeException ignored){}
            try{codec.release();}catch(RuntimeException ignored){}
        }
    }
}
