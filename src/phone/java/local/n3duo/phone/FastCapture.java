package local.n3duo.phone;

import android.content.Context;
import android.graphics.Point;
import android.graphics.SurfaceTexture;
import android.hardware.display.*;
import android.media.*;
import android.media.projection.MediaProjection;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.*;
import android.util.Log;
import android.view.Display;
import android.view.Surface;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import local.n3duo.shared.Wire;
import org.webrtc.EglBase;
import org.webrtc.GlRectDrawer;
import org.webrtc.GlUtil;

/** One GL actor owns the latest screen texture and the AVC encoder.
 * Backpressure stops draws, not capture. No raw pixels ever cross into Java. */
final class FastCapture implements DisplayManager.DisplayListener {
    private final MediaProjection mp;
    private final DisplayManager display;
    private final Quality quality;
    private final Direct direct;
    private final int dpi,peak;
    private final boolean tagged;
    private int allowedFps;
    private final HandlerThread worker=new HandlerThread("N3 Capture",android.os.Process.THREAD_PRIORITY_DISPLAY);
    private final FrameGate gate=new FrameGate();
    private final MobilePace pace=new MobilePace();
    private final float[] transform=new float[16];
    private Handler handler;
    private MediaCodec encoder;
    private Wire.Packet pendingConfig;
    private VirtualDisplay virtual;
    private SurfaceTexture texture;
    private Surface input,screen;
    private EglBase egl;
    private GlRectDrawer drawer;
    private int textureId,rawW,rawH;
    private boolean hasImage,monitoring,triedSync;
    private long openedAt,lastReopen,lastSync,lastTextureStamp,lastTextureTime;
    private int trialLimit;
    private int repeatFailures;
    volatile int bits,targetFps,inFlight,reopens;
    volatile long codecDrops,extras;
    volatile boolean presented;
    private boolean waiting,scheduled,configured,registered;
    private Quality activeQuality;
    private MediaCodecInfo[] encoders;
    private volatile boolean closed;
    volatile long frames,encoded,replaced;
    volatile int width,height,fps,virtualHz;
    static int peak(Context context){
        try{
            Display d=context.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            float max=d.getRefreshRate();
            for(Display.Mode m:d.getSupportedModes())max=Math.max(max,m.getRefreshRate());
            return Math.max(1,Math.round(max));
        }catch(RuntimeException e){return 60;}
    }
    FastCapture(Context c,MediaProjection p,Quality q,Direct session,int maxRate,boolean markRepeats){
        allowedFps=maxRate;tagged=markRepeats;
        mp=p;quality=q;direct=session;peak=peak(c);
        display=c.getSystemService(DisplayManager.class);
        dpi=c.getResources().getConfiguration().densityDpi;
    }
    private final MediaProjection.Callback callback=new MediaProjection.Callback(){
        @Override public void onStop(){if(!closed)direct.fail("系统已结束屏幕共享");}
        @Override public void onCapturedContentResize(int w,int h){
            if(!closed && w>=16 && h>=16)configure(w,h);
        }
    };
    void start(){
        worker.start();handler=new Handler(worker.getLooper());
        handler.post(()->{
            if(closed)return;
            try{
                mp.registerCallback(callback,handler);registered=true;
                if(Build.VERSION.SDK_INT<34)display.registerDisplayListener(this,handler);
                egl=EglBase.create(null,EglBase.CONFIG_RECORDABLE);
                readSize();
            }catch(RuntimeException|LinkageError e){problem(e);}
        });
    }
    private void readSize(){
        if(closed)return;
        try{
            Point p=new Point();
            display.getDisplay(Display.DEFAULT_DISPLAY).getRealSize(p);
            configure(p.x,p.y);
        }catch(RuntimeException e){problem(e);}
    }
    private void configure(int w,int h){configure(w,h,false);}
    private void configure(int w,int h,boolean restart){
        if(closed || w<16 || h<16 || (!restart && rawW==w && rawH==h))return;
        // Android may report a second, slightly different content size
        // immediately after capture starts. If it maps to identical video
        // dimensions, keep the running codec and the very first key frame.
        if(!restart && virtual!=null && encoder!=null && activeQuality!=null &&
           activeQuality.sameSize(rawW,rawH,w,h)){
            rawW=w;rawH=h;return;
        }
        int oldW=width,oldH=height;
        rawW=w;rawH=h;
        try{
            if(!restart && virtual!=null)virtual.setSurface(null);
            releaseEncoder();
            waiting=false;scheduled=false;configured=false;pendingConfig=null;
            handler.removeCallbacks(draw);
            handler.removeCallbacks(watch);monitoring=false;
            if(!openEncoder(w,h))throw new IOException("AVC surface unavailable");
            gate.reset(fps);inFlight=0;targetFps=fps;
            pace.reset(fps,bits);openedAt=SystemClock.elapsedRealtime();presented=false;triedSync=false;
            egl.createSurface(input);egl.makeCurrent();
            if(texture==null){
                drawer=new GlRectDrawer();
                textureId=GlUtil.generateTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);
                texture=new SurfaceTexture(textureId);
                texture.setOnFrameAvailableListener(this::receive,handler);
            }
            // Same-size recovery only replaces the encoder. Reuse the existing
            // capture grant, VirtualDisplay, texture and newest pixels.
            if(restart && virtual!=null && oldW==width && oldH==height){
                if(hasImage){waiting=true;submit();}
                return;
            }
            if(restart && virtual!=null)virtual.setSurface(null);
            hasImage=false;lastTextureStamp=lastTextureTime=0;
            texture.setDefaultBufferSize(width,height);
            if(screen!=null)screen.release();
            screen=new Surface(texture);
            if(virtual!=null && Build.VERSION.SDK_INT<31){
                virtual.release();virtual=null;
            }
            if(virtual==null){
                virtual=mp.createVirtualDisplay("N3 screen",width,height,dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,screen,null,handler);
                if(virtual==null)throw new IOException("No virtual display");
            }else{
                virtual.resize(width,height,dpi);virtual.setSurface(screen);
            }
            refreshRate();
        }catch(IOException|RuntimeException|LinkageError e){problem(e);}
    }
    private void refreshRate(){
        try{
            Display d=virtual!=null?virtual.getDisplay():null;
            virtualHz=d!=null?Math.round(d.getRefreshRate()):0;
        }catch(RuntimeException ignored){virtualHz=0;}
    }
    private static int aligned(int v,int align){
        align=Math.max(2,align);
        return Math.max(align,v/align*align);
    }
    private boolean openEncoder(int sw,int sh){
        if(encoders==null){
            encoders=new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos();
            if(Build.VERSION.SDK_INT>=29)Arrays.sort(encoders,(a,b)->Boolean.compare(b.isHardwareAccelerated(),a.isHardwareAccelerated()));
        }
        for(Quality q:new Quality[]{quality,Quality.get(4)}){
            int[] size=q.size(sw,sh);
            for(MediaCodecInfo info:encoders){
                if(!info.isEncoder())continue;
                MediaCodecInfo.CodecCapabilities caps;
                try{caps=info.getCapabilitiesForType("video/avc");}
                catch(IllegalArgumentException ignored){continue;}
                boolean surface=false;
                for(int color:caps.colorFormats)if(color==MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)surface=true;
                if(!surface)continue;
                MediaCodecInfo.VideoCapabilities limits=caps.getVideoCapabilities();
                int w=aligned(size[0],Math.max(4,limits.getWidthAlignment()));
                int h=aligned(size[1],Math.max(4,limits.getHeightAlignment()));
                if(!limits.isSizeSupported(w,h))continue;
                int max=Math.min(allowedFps,Math.min(q.fps,peak));
                int reported=max;
                try{
                    reported=Math.min(max,(int)Math.round(limits.getSupportedFrameRatesFor(w,h).getUpper()));
                    // A conservative hardware declaration can understate burst performance.
                    // Bound the trial. A runtime error immediately restores the safe rate.
                    max=Build.VERSION.SDK_INT>=29 && info.isHardwareAccelerated() && reported>=60?
                        Math.min(max,reported*2):reported;
                }
                catch(IllegalArgumentException ignored){}
                int earlier=0;
                for(int target:new int[]{max,120,90,60,30}){
                    if(target<1 || target>max || earlier==target)continue;
                    earlier=target;
                    // Vendor encoders sometimes reject optional tuning keys.
                    // Retry the same size and rate with the required fields only.
                    for(int attempt=0;attempt<4;attempt++){
                    if(attempt==1 && target<=60)continue;
                    int ceiling=limits.getBitrateRange().clamp(Math.max(2400000,(int)(q.bitrate*Math.sqrt(target/(double)q.fps))));
                    MediaCodec codec=null;
                    Surface producer=null;
                    try{
                        MediaFormat f=MediaFormat.createVideoFormat("video/avc",w,h);
                        f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                        f.setInteger(MediaFormat.KEY_FRAME_RATE,target);
                        if(attempt<3)f.setInteger(MediaFormat.KEY_PRIORITY,0);
                        // A device may support a high operating rate yet
                        // reject zero-latency, CBR or no-B-frame requests.
                        if(attempt<=1)f.setInteger(MediaFormat.KEY_OPERATING_RATE,target);
                        if(attempt==0 && Build.VERSION.SDK_INT>=26)f.setInteger(MediaFormat.KEY_LATENCY,0);
                        boolean tuned=attempt==0 || attempt==2;
                        f.setInteger(MediaFormat.KEY_BIT_RATE,ceiling);
                        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,2);
                        if(tuned && Build.VERSION.SDK_INT>=29)f.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);
                        if(tuned && caps.getEncoderCapabilities().isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR))
                            f.setInteger(MediaFormat.KEY_BITRATE_MODE,MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
                        codec=MediaCodec.createByCodecName(info.getName());
                        codec.setCallback(callbacks,handler);
                        codec.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
                        producer=codec.createInputSurface();
                        codec.start();
                        width=w;height=h;fps=target;activeQuality=q;
                        trialLimit=target>reported?reported:0;
                        bits=ceiling;
                        encoder=codec;input=producer;
                        return true;
                    }catch(IOException|RuntimeException e){
                        if(producer!=null)producer.release();
                        if(codec!=null)try{codec.release();}catch(RuntimeException ignored){}
                    }
                    }
                }
            }
            if(q.limit==1280)break;
        }
        return false;
    }
    private void receive(SurfaceTexture st){
        if(closed || st!=texture || encoder==null)return;
        try{
            st.updateTexImage();
            long stamp=st.getTimestamp(),now=SystemClock.elapsedRealtime();
            // Bursts of callbacks can all latch the same newest buffer.
            if(hasImage && stamp>0 && stamp==lastTextureStamp && now-lastTextureTime<100)return;
            lastTextureStamp=stamp;lastTextureTime=now;
            hasImage=true;frames++;pace.input(now);
            if(waiting)replaced++;
            waiting=true;
            if(!scheduled)submit();
        }catch(RuntimeException e){problem(e);}
    }
    private final Runnable draw=()->{scheduled=false;submit();};
    private void submit(){submit(false);}
    private void submit(boolean repeat){
        if(closed || !hasImage || encoder==null || (repeat?waiting:!waiting || gate.full()))return;
        long now=System.nanoTime()/1000;
        if(!gate.reserve(now,repeat)){
            if(!repeat && !scheduled){scheduled=true;handler.postDelayed(draw,(gate.waitUs(now)+999)/1000);}
            return;
        }
        try{
            waiting=false;inFlight=gate.originals();
            texture.getTransformMatrix(transform);
            drawer.drawOes(textureId,transform,width,height,0,0,width,height);
            egl.swapBuffers(now*1000L);
            monitor();
        }catch(RuntimeException e){problem(e);}
    }
    void ack(long stamp,boolean output,long now){
        if(closed || handler==null)return;
        handler.post(()->{
            if(closed)return;
            boolean changed=output?gate.presented(stamp,now):gate.acknowledge(stamp,now);
            if(!changed)return;
            if(output){
                presented=true;repeatFailures=0;triedSync=false;
                if(gate.displayDelay>=0)direct.displayed(gate.displayDelay);
            }
            inFlight=gate.originals();
            if(!scheduled)submit();
        });
    }
    private boolean requestSync(boolean renew){
        if(closed || encoder==null || !hasImage)return false;
        long now=SystemClock.elapsedRealtime();
        if(lastSync!=0 && now-lastSync<400)return false;
        lastSync=now;
        try{
            Bundle sync=new Bundle();sync.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0);
            encoder.setParameters(sync);
            // Earlier frames are already on the receiver. Never retire a
            // draw that still needs an encoder callback or a network receipt.
            if(renew){gate.retireDelivered();inFlight=gate.originals();}
            waiting=true;if(!scheduled)submit();
            return true;
        }catch(RuntimeException ignored){return false;}
    }
    void refresh(boolean fromReceiver){
        if(closed || handler==null)return;
        handler.post(()->requestSync(fromReceiver || gate.full()));
    }
    void reject(int heightReported,int rejectedFps){
        if(closed || handler==null)return;
        handler.post(()->{
            if(closed || encoder==null || heightReported!=height || rejectedFps!=fps || fps<=60)return;
            allowedFps=MobilePace.lower(fps);
            configure(rawW,rawH,true);
        });
    }
    private void applyPace(){
        if(encoder==null || closed)return;
        if(pace.rate()!=targetFps){
            targetFps=pace.rate();gate.rate(targetFps);
            if(scheduled){handler.removeCallbacks(draw);scheduled=false;}
            submit();
        }
        if(pace.bits()!=bits)try{
            Bundle b=new Bundle();b.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE,pace.bits());
            encoder.setParameters(b);bits=pace.bits();
        }catch(RuntimeException ignored){}
    }
    void feedback(int hz,int input,int sent,int shown,double decodeMs,int latency,boolean loss){
        if(closed || handler==null)return;
        handler.post(()->{
            if(closed || encoder==null)return;
            refreshRate();
            pace.feedback(SystemClock.elapsedRealtime(),hz,input,sent,shown,decodeMs,latency,loss,gate.originals());
            applyPace();
        });
    }
    private void monitor(){
        if(monitoring || closed || gate.pending()==0 || (!waiting && !gate.hasOriginal()))return;
        monitoring=true;handler.postDelayed(watch,tagged?gate.pollMs(System.nanoTime()/1000):35);
    }
    private final Runnable watch=new Runnable(){public void run(){
        monitoring=false;
        if(closed || encoder==null || gate.pending()==0 || (!waiting && !gate.hasOriginal()))return;
        long now=System.nanoTime()/1000,ms=SystemClock.elapsedRealtime();
        long wire=gate.transportAge(now);
        if(wire>9500000L){direct.fail("传输长时间无回执，请尝试兼容模式");return;}
        if(gate.queued(waiting)){pace.backlog(ms,wire,gate.age(now));applyPace();}
        if(!triedSync && (presented || ms-openedAt>2400) && gate.needsKey(now)){
            triedSync=requestSync(true);
            if(triedSync){monitor();return;}
        }
        if(!waiting && tagged && gate.drain(now))submit(true);
        // Do not pile fresh configurations on top of a blocked transport.
        // Give a cold hardware decoder more time than one already running.
        if(gate.confirmStall(now) && (presented || ms-openedAt>3200) &&
            (lastReopen==0 || ms-lastReopen>=(presented?8000:3600))){
            if(++repeatFailures>2){direct.fail("画面恢复失败，请改用兼容模式");return;}
            lastReopen=ms;reopens++;
            configure(rawW,rawH,true);
        }
        monitor();
    }};
    private final MediaCodec.Callback callbacks=new MediaCodec.Callback(){
        public void onInputBufferAvailable(MediaCodec codec,int index){}
        public void onOutputFormatChanged(MediaCodec codec,MediaFormat format){
            if(closed || codec!=encoder)return;
            try{
                // Do not interrupt the current decoder until the replacement
                // has a frame. Several resizes may arrive before that happens.
                pendingConfig=Wire.config(width,height,fps,format.getByteBuffer("csd-0"),format.getByteBuffer("csd-1"));
                configured=true;
            }catch(IOException|RuntimeException e){problem(e);}
        }
        public void onOutputBufferAvailable(MediaCodec codec,int index,MediaCodec.BufferInfo info){
            if(closed || codec!=encoder)return;
            try{
                if(info.size==0 || (info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)!=0)return;
                if(!configured || info.size>Wire.MAX_NAL)
                    throw new IOException("Invalid AVC packet");
                FrameGate.Draw frame=gate.encoded(info.presentationTimeUs,System.nanoTime()/1000);
                if(frame==null)return;
                codecDrops=gate.missing;inFlight=gate.originals();
                ByteBuffer buf=codec.getOutputBuffer(index);
                buf.position(info.offset);buf.limit(info.offset+info.size);
                byte[] b=new byte[info.size];buf.get(b);
                int kind=(info.flags&MediaCodec.BUFFER_FLAG_KEY_FRAME)!=0?Wire.KEY:Wire.VIDEO;
                if(frame.repeat){
                    kind=kind==Wire.KEY?Wire.REPEAT_KEY:Wire.REPEAT_VIDEO;extras++;
                }else encoded++;
                direct.video(pendingConfig,new Wire.Packet(kind,frame.stamp,b));
                pendingConfig=null;
            }catch(IOException|RuntimeException e){problem(e);}
            finally{try{codec.releaseOutputBuffer(index,false);}catch(RuntimeException ignored){}}
        }
        public void onError(MediaCodec codec,MediaCodec.CodecException error){
            if(closed || codec!=encoder)return;
            if(trialLimit>0){
                allowedFps=trialLimit;trialLimit=0;configure(rawW,rawH,true);
            }else problem(error);
        }
    };
    private void problem(Throwable e){
        if(closed)return;
        Log.w("N3Phone","Low latency encoder",e);
        direct.fail("低延迟录屏不可用，请改用兼容模式");
    }
    private void releaseEncoder(){
        if(egl!=null && egl.hasSurface()){
            egl.detachCurrent();egl.releaseSurface();
        }
        MediaCodec old=encoder;encoder=null;
        if(old!=null){
            try{old.stop();}catch(RuntimeException ignored){}
            try{old.release();}catch(RuntimeException ignored){}
        }
        if(input!=null){input.release();input=null;}
    }
    private final Runnable refresh=this::readSize;
    public void onDisplayAdded(int id){}
    public void onDisplayRemoved(int id){}
    public void onDisplayChanged(int id){
        if(closed || id!=Display.DEFAULT_DISPLAY)return;
        handler.removeCallbacks(refresh);handler.postDelayed(refresh,70);
    }
    void close(){
        if(closed)return;
        closed=true;
        if(handler==null)return;
        handler.postAtFrontOfQueue(()->{
            try{
                if(registered)mp.unregisterCallback(callback);
                if(Build.VERSION.SDK_INT<34)display.unregisterDisplayListener(this);
                if(virtual!=null)virtual.release();
                if(screen!=null)screen.release();
                if(texture!=null)texture.release();
                if(drawer!=null && egl!=null && egl.hasSurface()){
                    drawer.release();
                    GLES20.glDeleteTextures(1,new int[]{textureId},0);
                }
            }catch(RuntimeException ignored){}
            try{releaseEncoder();}catch(RuntimeException ignored){}
            try{if(egl!=null)egl.release();}catch(RuntimeException ignored){}
            worker.quitSafely();
        });
    }
}
