package local.n3duo.receiver;

import android.content.res.AssetManager;
import android.graphics.SurfaceTexture;
import android.opengl.*;
import android.view.Surface;
import java.io.*;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import org.webrtc.EglBase;
import org.webrtc.GlShader;
import org.webrtc.GlUtil;
import static android.opengl.GLES20.*;

/** The display thread initially needs only an external texture. Full-size
 * buffers and the optional interpolation pipeline are attached only after
 * the first successful original swap and a nonblocking warm-up handoff. */
final class MotionGl {
    private static final int EXTERNAL=GLES11Ext.GL_TEXTURE_EXTERNAL_OES;
    private final int width,height;
    private final float[] transform=new float[16];
    private final FloatBuffer quad=quad();
    private final MotionWarmup warmup;
    private MotionWarmup.Ready lease;
    private MotionFilter filter;
    private EglTimes times;
    private GlShader external;
    private EglBase egl;
    private EGLDisplay connection;
    private EGLSurface window;
    private int outWidth,outHeight,oes,transformId;
    private boolean visible,timed=true;
    boolean timed(){return timed;}
    private SurfaceTexture texture;
    Surface input;
    MotionGl(int w,int h,MotionWarmup bank){width=w;height=h;warmup=bank;bank.opening();}
    static FloatBuffer quad(){return GlUtil.createFloatBuffer(new float[]{-1,-1,1,-1,-1,1,1,1});}
    static String read(AssetManager assets,String name)throws IOException{
        try(InputStream in=assets.open("motion/"+name); ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[4096];
            for(int n;(n=in.read(buf))>=0;)out.write(buf,0,n);
            return new String(out.toByteArray(),StandardCharsets.UTF_8);
        }
    }
    static void configure(){
        glDisable(GL_BLEND);glDisable(GL_DEPTH_TEST);glDisable(GL_DITHER);
    }
    SurfaceTexture init(AssetManager assets,Surface output)throws IOException{
        lease=warmup.take();
        egl=lease==null?EglBase.create(warmup.root,EglBase.CONFIG_PIXEL_BUFFER):lease.egl;
        egl.createSurface(output);egl.makeCurrent();
        connection=EGL14.eglGetCurrentDisplay();
        window=EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW);
        configure();
        external=new GlShader(read(assets,"plane.vert"),read(assets,"external.frag"));
        external.useProgram();external.setVertexAttribArray("position",2,quad);
        glUniform1i(external.getUniformLocation("decoderImage"),0);
        transformId=external.getUniformLocation("transform");
        oes=GlUtil.generateTexture(EXTERNAL);
        texture=new SurfaceTexture(oes);texture.setDefaultBufferSize(width,height);
        input=new Surface(texture);
        GlUtil.checkNoGLES2Error("Motion input");
        return texture;
    }
    private void migrate(){
        // A connection may have arrived before preheating finished. Keep
        // the window, decoder Surface, current image and timestamps intact.
        // Change contexts once, while holding no display or decoder lock.
        texture.detachFromGLContext();oes=0;
        synchronized(EglBase.lock){
            if(!EGL14.eglMakeCurrent(connection,window,window,lease.context))
                throw new IllegalStateException("Cannot activate motion context");
        }
        configure();
        external.useProgram();external.setVertexAttribArray("position",2,quad);
        glActiveTexture(GL_TEXTURE0);
        int[] name=new int[1];
        glGenTextures(1,name,0);oes=name[0];
        texture.attachToGLContext(oes);
        glTexParameteri(EXTERNAL,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
        glTexParameteri(EXTERNAL,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
        glTexParameteri(EXTERNAL,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);
        glTexParameteri(EXTERNAL,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
        glBindTexture(EXTERNAL,0);
        GlUtil.checkNoGLES2Error("Motion context handoff");
    }
    boolean activate(EglTimes clock){
        if(filter!=null)return true;
        if(lease==null){
            lease=warmup.take();
            if(lease==null)return false;
            migrate();
        }
        filter=lease.filter;
        filter.attach(width,height);
        times=clock;
        times.attach();
        return true;
    }
    long acquire(){
        glActiveTexture(GL_TEXTURE0);texture.updateTexImage();
        return texture.getTimestamp()/1000L;
    }
    private void screen(){
        glBindFramebuffer(GL_FRAMEBUFFER,0);
        glViewport(0,0,outWidth,outHeight);
    }
    private void original(){
        external.useProgram();glActiveTexture(GL_TEXTURE0);glBindTexture(EXTERNAL,oes);
        glUniformMatrix4fv(transformId,1,false,transform,0);
        glDrawArrays(GL_TRIANGLE_STRIP,0,4);
        glBindTexture(EXTERNAL,0);
    }
    void capture(boolean interpolate,boolean light){
        outWidth=egl.surfaceWidth();outHeight=egl.surfaceHeight();
        if(outWidth<1 || outHeight<1)throw new IllegalStateException("No output surface");
        texture.getTransformMatrix(transform);
        if(filter!=null){
            filter.next();original();filter.match(interpolate,light);
        }
    }
    void present(float phase,long when,long inputNs){
        screen();
        if(filter==null)original();
        else filter.paint(phase);
        GlUtil.checkNoGLES2Error("Motion draw");
        if(timed && when>0)timed=EGLExt.eglPresentationTimeANDROID(connection,window,when);
        long id=times==null?PresentTrace.UNKNOWN:times.beforeSwap();
        if(!EGL14.eglSwapBuffers(connection,window))throw new IllegalStateException("Swap failed");
        if(times!=null)times.afterSwap(id,phase<1f,inputNs);
        if(!visible){visible=true;warmup.displayed();}
    }
    void release(){
        if(!visible)warmup.displayed();
        if(input!=null)input.release();
        if(texture!=null)texture.release();
        if(egl==null)return;
        boolean cleared=false;
        try{
            if(oes!=0)glDeleteTextures(1,new int[]{oes},0);
            if(external!=null)external.release();
            if(filter!=null)filter.detach();
            cleared=true;
        }finally{
            boolean returned=false;
            try{
                if(lease!=null)lease.egl.detachCurrent();
                if(lease!=null && lease.egl==egl)egl.releaseSurface();
                else egl.release();
                returned=cleared;
            }finally{
                if(lease!=null){
                    if(!returned)warmup.failed=true;
                    warmup.giveBack(lease);
                }
                filter=null;lease=null;egl=null;
            }
        }
    }
}
