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
    private final HandlerThread worker=new HandlerThread("N3 Capture",android.os.Process.THREAD_PRIORITY_DISPLAY);
    private final FrameGate gate=new FrameGate();
    private final float[] transform=new float[16];
    private Handler handler;
    private MediaCodec encoder;
    private VirtualDisplay virtual;
    private SurfaceTexture texture;
    private Surface input,screen;
    private EglBase egl;
    private GlRectDrawer drawer;
    private int textureId,rawW,rawH,bits,budget,healthy,pressure;
    private boolean waiting,scheduled,configured,registered;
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
    FastCapture(Context c,MediaProjection p,Quality q,Direct session){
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
    private void configure(int w,int h){
        if(closed || w<16 || h<16 || (rawW==w && rawH==h))return;
        rawW=w;rawH=h;
        try{
            if(virtual!=null)virtual.setSurface(null);
            releaseEncoder();
            waiting=false;scheduled=false;configured=false;
            handler.removeCallbacks(draw);
            if(!openEncoder(w,h))throw new IOException("AVC surface unavailable");
            gate.reset(fps);
            egl.createSurface(input);egl.makeCurrent();
            if(texture==null){
                drawer=new GlRectDrawer();
                textureId=GlUtil.generateTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);
                texture=new SurfaceTexture(textureId);
                texture.setOnFrameAvailableListener(this::receive,handler);
            }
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
            virtualHz=Math.round(virtual.getDisplay().getRefreshRate());
        }catch(IOException|RuntimeException|LinkageError e){problem(e);}
    }
    private static int aligned(int v,int align){
        align=Math.max(2,align);
        return Math.max(align,v/align*align);
    }
    private boolean openEncoder(int sw,int sh){
        MediaCodecInfo[] list=new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos();
        if(Build.VERSION.SDK_INT>=29)Arrays.sort(list,(a,b)->Boolean.compare(b.isHardwareAccelerated(),a.isHardwareAccelerated()));
        for(Quality q:new Quality[]{quality,Quality.get(4)}){
            int[] size=q.size(sw,sh);
            for(MediaCodecInfo info:list){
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
                int max=Math.min(q.fps,peak);
                try{max=Math.min(max,(int)Math.round(limits.getSupportedFrameRatesFor(w,h).getUpper()));}
                catch(IllegalArgumentException ignored){}
                int earlier=0;
                for(int target:new int[]{max,60,30}){
                    if(target<1 || target>max || earlier==target)continue;
                    earlier=target;
                    // Vendor encoders sometimes reject optional tuning keys.
                    // Retry the same size and rate with the required fields only.
                    for(int attempt=0;attempt<2;attempt++){
                    int ceiling=limits.getBitrateRange().clamp(Math.max(2400000,(int)(q.bitrate*Math.sqrt(target/(double)q.fps))));
                    MediaCodec codec=null;
                    Surface producer=null;
                    try{
                        MediaFormat f=MediaFormat.createVideoFormat("video/avc",w,h);
                        f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                        f.setInteger(MediaFormat.KEY_FRAME_RATE,target);
                        if(attempt==0)f.setInteger(MediaFormat.KEY_PRIORITY,0);
                        f.setInteger(MediaFormat.KEY_BIT_RATE,ceiling);
                        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,2);
                        if(attempt==0 && Build.VERSION.SDK_INT>=29)f.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);
                        if(attempt==0 && caps.getEncoderCapabilities().isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR))
                            f.setInteger(MediaFormat.KEY_BITRATE_MODE,MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
                        codec=MediaCodec.createByCodecName(info.getName());
                        codec.setCallback(callbacks,handler);
                        codec.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
                        producer=codec.createInputSurface();
                        codec.start();
                        width=w;height=h;fps=target;
                        bits=budget=ceiling;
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
            frames++;
            if(waiting)replaced++;
            waiting=true;
            if(!scheduled)submit();
        }catch(RuntimeException e){problem(e);}
    }
    private final Runnable draw=()->{scheduled=false;submit();};
    private void submit(){
        if(closed || !waiting || encoder==null || gate.full())return;
        long now=System.nanoTime()/1000;
        if(!gate.reserve(now)){
            if(!scheduled){scheduled=true;handler.postDelayed(draw,(gate.waitUs(now)+999)/1000);}
            return;
        }
        try{
            waiting=false;
            texture.getTransformMatrix(transform);
            drawer.drawOes(textureId,transform,width,height,0,0,width,height);
            egl.swapBuffers(now*1000L);
        }catch(RuntimeException e){problem(e);}
    }
    void ack(long stamp){
        if(!closed)handler.post(()->{
            if(closed)return;
            if(gate.acknowledge(stamp) && !scheduled)submit();
        });
    }
    void feedback(int latency,double decodeMs,boolean keyRequested){
        if(closed)return;
        handler.post(()->{
            if(closed || encoder==null)return;
            if(keyRequested && frames>0){
                try{
                    Bundle sync=new Bundle();sync.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0);
                    encoder.setParameters(sync);
                    waiting=true;if(!scheduled)submit();
                }catch(RuntimeException ignored){}
            }
            if(gate.age(System.nanoTime()/1000)>9500000L){direct.fail("编码或网络长时间阻塞，请切换兼容模式");return;}
            if(latency<0)return;
            int next=bits;
            if(latency>85 || decodeMs>45){
                healthy=0;
                if(++pressure>=2){pressure=0;next=Math.max(budget/3,bits*3/4);}
            }else if(latency<48){
                pressure=0;
                if(++healthy>=6){healthy=0;next=Math.min(budget,bits+budget/12);}
            }else healthy=pressure=0;
            if(next!=bits)try{
                Bundle b=new Bundle();b.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE,next);
                encoder.setParameters(b);bits=next;
            }catch(RuntimeException ignored){}
        });
    }
    private final MediaCodec.Callback callbacks=new MediaCodec.Callback(){
        public void onInputBufferAvailable(MediaCodec codec,int index){}
        public void onOutputFormatChanged(MediaCodec codec,MediaFormat format){
            if(closed || codec!=encoder)return;
            try{
                direct.enqueue(Wire.config(width,height,fps,format.getByteBuffer("csd-0"),format.getByteBuffer("csd-1")));
                configured=true;
            }catch(IOException|RuntimeException e){problem(e);}
        }
        public void onOutputBufferAvailable(MediaCodec codec,int index,MediaCodec.BufferInfo info){
            if(closed || codec!=encoder)return;
            try{
                if(info.size==0 || (info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)!=0)return;
                if(!configured || info.size>Wire.MAX_NAL || info.presentationTimeUs<=0)
                    throw new IOException("Invalid AVC packet");
                ByteBuffer buf=codec.getOutputBuffer(index);
                buf.position(info.offset);buf.limit(info.offset+info.size);
                byte[] b=new byte[info.size];buf.get(b);
                int kind=(info.flags&MediaCodec.BUFFER_FLAG_KEY_FRAME)!=0?Wire.KEY:Wire.VIDEO;
                direct.enqueue(new Wire.Packet(kind,info.presentationTimeUs,b));encoded++;
            }catch(IOException|RuntimeException e){problem(e);}
            finally{try{codec.releaseOutputBuffer(index,false);}catch(RuntimeException ignored){}}
        }
        public void onError(MediaCodec codec,MediaCodec.CodecException error){
            if(!closed && codec==encoder)problem(error);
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
