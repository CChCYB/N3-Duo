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
    private static final class Submission {
        final long at=System.nanoTime();
        final boolean repeat;
        Submission(boolean extra){repeat=extra;}
    }
    private final Map<Long,Submission> submitted=new LinkedHashMap<>();
    private MediaCodec codec;
    private Thread drain;
    private volatile boolean closed;
    volatile boolean shown,errored;
    long firstInput;
    String name;
    volatile boolean lowLatency;
    volatile int operatingFps;
    private int requestedFps;
    private final OutputClock clock=new OutputClock();
    private final boolean interpolated;
    AvcOutput(DirectReceiver sink,boolean motion){receiver=sink;interpolated=motion;}
    // Advertise high-profile 4K only if a hardware decoder reports this
    // size and rate. Runtime feedback is still needed for sustained load.
    private static boolean uhdDecoder(MediaCodecInfo i,MediaCodecInfo.CodecCapabilities caps,int fps){
        if(Build.VERSION.SDK_INT<29 || !i.isHardwareAccelerated())return false;
        MediaCodecInfo.VideoCapabilities video=caps.getVideoCapabilities();
        if(video==null || !video.areSizeAndRateSupported(3840,2160,fps))return false;
        int level=fps>30?MediaCodecInfo.CodecProfileLevel.AVCLevel52:MediaCodecInfo.CodecProfileLevel.AVCLevel51;
        for(MediaCodecInfo.CodecProfileLevel p:caps.profileLevels){
            if(p.profile==MediaCodecInfo.CodecProfileLevel.AVCProfileHigh && p.level>=level)return true;
        }
        return false;
    }
    private static int detectUhd(){
        int rate=0;
        try{
            for(MediaCodecInfo i:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
                if(i.isEncoder())continue;
                try{
                    MediaCodecInfo.CodecCapabilities c=i.getCapabilitiesForType("video/avc");
                    if(uhdDecoder(i,c,60))return 60;
                    if(uhdDecoder(i,c,30))rate=30;
                }catch(RuntimeException ignored){}
            }
        }catch(RuntimeException ignored){}
        return rate;
    }
    private static int detectRate(int h){
        if(Build.VERSION.SDK_INT<29)return 0;
        int best=0;
        try{
            for(MediaCodecInfo i:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
                if(i.isEncoder()||!i.isHardwareAccelerated())continue;
                try{
                    MediaCodecInfo.CodecCapabilities caps=i.getCapabilitiesForType("video/avc");
                    MediaCodecInfo.VideoCapabilities video=caps.getVideoCapabilities();
                    if(video==null)continue;
                    int high=0;
                    for(MediaCodecInfo.CodecProfileLevel p:caps.profileLevels)
                        if(p.profile==MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)high=Math.max(high,p.level);
                    for(int fps:new int[]{240,200,180,165,144,120,100,90,75,60,50,48,30,24}){
                        if(fps<=best)break;
                        int level=h==1080&&fps>120?MediaCodecInfo.CodecProfileLevel.AVCLevel52:
                            h==1080&&fps>60||fps>120?MediaCodecInfo.CodecProfileLevel.AVCLevel51:
                            fps>30?MediaCodecInfo.CodecProfileLevel.AVCLevel42:MediaCodecInfo.CodecProfileLevel.AVCLevel4;
                        if(high>=level&&video.areSizeAndRateSupported(h*16/9,h,fps)){
                            best=fps;break;
                        }
                    }
                }catch(RuntimeException ignored){}
            }
        }catch(RuntimeException ignored){}
        return best;
    }
    private static final class Capabilities {
        static final int RATE=detectUhd(),HD=detectRate(1080),SMALL=detectRate(720);
    }
    static int maxRate(int height){return height==1080?Capabilities.HD:Capabilities.SMALL;}
    static int maxUhdRate(){return Capabilities.RATE;}
    private static int priority(MediaCodecInfo info,Wire.Format f){
        try{
            if(info.isEncoder()||!info.isHardwareAccelerated())return 0;
            MediaCodecInfo.CodecCapabilities caps=info.getCapabilitiesForType("video/avc");
            MediaCodecInfo.VideoCapabilities v=caps.getVideoCapabilities();
            int score=1;
            if(v!=null&&v.areSizeAndRateSupported(f.width,f.height,f.fps))score+=4;
            if(Build.VERSION.SDK_INT>=30&&caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency))score++;
            return score;
        }catch(RuntimeException e){return 0;}
    }
    void start(Surface surface,Wire.Format format,String skip)throws IOException{
        MediaCodecInfo[] list=new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos();
        if(Build.VERSION.SDK_INT>=29){
            Map<MediaCodecInfo,Integer> scores=new IdentityHashMap<>();
            for(MediaCodecInfo info:list)scores.put(info,priority(info,format));
            Arrays.sort(list,(a,b)->Integer.compare(scores.get(b),scores.get(a)));
        }
        for(MediaCodecInfo info:list){
            if(info.isEncoder() || info.getName().equals(skip))continue;
            MediaCodecInfo.CodecCapabilities caps;
            try{
                caps=info.getCapabilitiesForType("video/avc");
                if(format.width==3840 && !uhdDecoder(info,caps,format.fps))continue;
            }catch(RuntimeException ignored){continue;}
            boolean supports=Build.VERSION.SDK_INT>=30 && caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency);
            // Low latency and operating-rate are separate optional capabilities.
            // Preserve a plain configuration for devices that reject either.
            int trials=(supports?1:0)|(format.fps>60&&receiver.highSpeed()?2:0);
            for(int mode=trials;mode>=0;mode--){
                if((mode&~trials)!=0)continue;
                MediaCodec trial=null;
                try{
                    MediaFormat m=MediaFormat.createVideoFormat("video/avc",format.width,format.height);
                    m.setInteger(MediaFormat.KEY_PRIORITY,0);
                    m.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,Wire.MAX_NAL);
                    m.setInteger(MediaFormat.KEY_FRAME_RATE,format.fps);
                    m.setByteBuffer("csd-0",format.csd0.duplicate());
                    if(format.csd1!=null)m.setByteBuffer("csd-1",format.csd1.duplicate());
                    if((mode&1)!=0)m.setInteger(MediaFormat.KEY_LOW_LATENCY,1);
                    if((mode&2)!=0)m.setInteger(MediaFormat.KEY_OPERATING_RATE,format.fps);
                    trial=MediaCodec.createByCodecName(info.getName());
                    trial.configure(m,surface,null,0);
                    trial.start();
                    codec=trial;lowLatency=(mode&1)!=0;name=info.getName();
                    requestedFps=format.fps;operatingFps=(mode&2)!=0?format.fps:0;
                    drain=new Thread(this::output,"N3 Direct decode");drain.start();return;
                }catch(IOException|RuntimeException e){
                    if(trial!=null)try{trial.release();}catch(RuntimeException ignored){}
                }
            }
        }
        throw new IOException("No usable AVC decoder");
    }
    void feed(Wire.Packet p)throws IOException{
        int index=codec.dequeueInputBuffer(shown?480000:1200000);
        if(index<0)throw new IOException("Decoder blocked");
        ByteBuffer b=codec.getInputBuffer(index);
        if(b==null || b.capacity()<p.bytes.length)throw new IOException("AVC frame too large");
        b.clear();b.put(p.bytes);
        synchronized(submitted){
            if(submitted.size()>30)submitted.remove(submitted.keySet().iterator().next());
            submitted.put(p.stamp,new Submission(p.repeat()));
        }
        codec.queueInputBuffer(index,0,p.bytes.length,p.stamp,p.key()?MediaCodec.BUFFER_FLAG_KEY_FRAME:0);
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
                int originals=0,queued;
                synchronized(submitted){queued=submitted.size();}
                long period=OutputClock.interval(requestedFps,receiver.outputHz());
                boolean merge=interpolated?queued>=7:clock.merge(System.nanoTime(),period,queued);
                for(int n=0;merge && n<3 && !closed;n++){
                    int newer=codec.dequeueOutputBuffer(info,0);
                    if(newer<0)break;
                    codec.releaseOutputBuffer(current,false);
                    synchronized(submitted){
                        Submission old=submitted.remove(stamp);
                        if(old!=null && !old.repeat)originals++;
                    }
                    current=newer;stamp=info.presentationTimeUs;skipped++;
                }
                Submission start;
                synchronized(submitted){start=submitted.remove(stamp);}
                // Direct SurfaceView timestamps use the projector clock. The
                // offscreen consumer uses only differences between input PTS.
                boolean copy=start!=null && start.repeat && originals==0;
                if(closed || interpolated && copy)codec.releaseOutputBuffer(current,false);
                else if(interpolated){
                    receiver.beforeSwap();
                    codec.releaseOutputBuffer(current,true);
                }
                else codec.releaseOutputBuffer(current,clock.release(System.nanoTime(),period));
                if(!closed && stamp>0){
                    shown=true;
                    // If the decoder released a newer copy while discarding
                    // its original in this batch, count the displayed image once.
                    if(start==null||!start.repeat)originals++;
                    receiver.rendered(stamp,skipped,start==null?0:System.nanoTime()-start.at,originals);
                }
            }
        }catch(RuntimeException e){
            if(!closed){
                // The single input thread owns teardown and can recover the
                // decoder on its next packet or the next keepalive.
                errored=true;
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
