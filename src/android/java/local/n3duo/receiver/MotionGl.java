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
import org.webrtc.GlTextureFrameBuffer;
import org.webrtc.GlUtil;
import static android.opengl.GLES20.*;

/** Owned by one display-priority thread. Two decoded frames and a small
 * motion field remain GPU-resident. No per-frame CPU pixel readback. */
final class MotionGl {
    private static final int EXTERNAL=GLES11Ext.GL_TEXTURE_EXTERNAL_OES;
    private static final int[] STEPS={16,8,4,2,1};
    private static final int COLOR=0,SMALL=2,FIELD=4,SCORES=6,PAN=7;
    private final int width,height;
    private final float[] transform=new float[16];
    private final FloatBuffer quad=GlUtil.createFloatBuffer(new float[]{-1,-1,1,-1,-1,1,1,1});
    private final GlTextureFrameBuffer[] targets=new GlTextureFrameBuffer[8];
    private final GlShader[] programs=new GlShader[7];
    private EglBase egl;
    private EGLDisplay connection;
    private EGLSurface window;
    private int outWidth,outHeight,oes,current,field;
    private int transformId,reduceSize,strideId,phaseId;
    private boolean smallReady;
    private SurfaceTexture texture;
    Surface input;
    MotionGl(int w,int h){width=w;height=h;}
    private static String read(AssetManager assets,String name)throws IOException{
        try(InputStream in=assets.open("motion/"+name); ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[4096];
            for(int n;(n=in.read(buf))>=0;)out.write(buf,0,n);
            return new String(out.toByteArray(),StandardCharsets.UTF_8);
        }
    }
    private GlShader program(int i,String vertex,String frag,String... samplers){
        GlShader p=programs[i]=new GlShader(vertex,frag);
        p.useProgram();
        p.setVertexAttribArray("position",2,quad);
        for(int j=0;j<samplers.length;j++)glUniform1i(p.getUniformLocation(samplers[j]),j);
        return p;
    }
    SurfaceTexture init(AssetManager assets,Surface output)throws IOException{
        egl=EglBase.createEgl14(EglBase.CONFIG_PLAIN);
        egl.createSurface(output);egl.makeCurrent();
        connection=EGL14.eglGetCurrentDisplay();
        window=EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW);
        String vert=read(assets,"plane.vert"),sample=read(assets,"sample.frag");
        transformId=program(0,vert,read(assets,"external.frag"),"decoderImage").getUniformLocation("transform");
        program(1,vert,sample,"source");
        reduceSize=program(2,vert,read(assets,"reduce.frag"),"source").getUniformLocation("pixel");
        GlShader estimate=program(3,vert,read(assets,"estimate.frag"),"older","newer","prior","pan");
        strideId=estimate.getUniformLocation("stridePx");
        glUniform2f(estimate.getUniformLocation("pixel"),1f/width,1f/height);
        GlShader mix=program(4,vert,read(assets,"between.frag"),"older","newer","flow");
        phaseId=mix.getUniformLocation("phase");
        glUniform2f(mix.getUniformLocation("pixel"),1f/width,1f/height);
        GlShader axis=program(5,vert,read(assets,"axis.frag"),"older","newer");
        glUniform2f(axis.getUniformLocation("pixel"),1f/width,1f/height);
        program(6,vert,read(assets,"winner.frag"),"scores");
        for(int i=0;i<targets.length;i++){
            int d=i<2?1:i<4?4:24;
            GlTextureFrameBuffer f=targets[i]=new GlTextureFrameBuffer(GL_RGBA);
            if(i==SCORES)f.setSize(193,1);
            else if(i==PAN)f.setSize(1,1);
            else f.setSize(Math.max(1,(width+d-1)/d),Math.max(1,(height+d-1)/d));
        }
        glDisable(GL_BLEND);glDisable(GL_DEPTH_TEST);glDisable(GL_DITHER);
        oes=GlUtil.generateTexture(EXTERNAL);
        texture=new SurfaceTexture(oes);texture.setDefaultBufferSize(width,height);
        input=new Surface(texture);
        GlUtil.checkNoGLES2Error("Motion setup");
        return texture;
    }
    private void dest(int index){
        if(index<0){
            glBindFramebuffer(GL_FRAMEBUFFER,0);
            glViewport(0,0,outWidth,outHeight);
        }else{
            GlTextureFrameBuffer f=targets[index];
            glBindFramebuffer(GL_FRAMEBUFFER,f.getFrameBufferId());
            glViewport(0,0,f.getWidth(),f.getHeight());
        }
    }
    private void bind(int unit,int index){
        glActiveTexture(GL_TEXTURE0+unit);glBindTexture(GL_TEXTURE_2D,targets[index].getTextureId());
    }
    private void draw(){glDrawArrays(GL_TRIANGLE_STRIP,0,4);}
    long acquire(){
        glActiveTexture(GL_TEXTURE0);texture.updateTexImage();
        return texture.getTimestamp()/1000L;
    }
    void capture(boolean interpolate){
        current=1-current;
        outWidth=egl.surfaceWidth();outHeight=egl.surfaceHeight();
        if(outWidth<1 || outHeight<1)throw new IllegalStateException("No output surface");
        texture.getTransformMatrix(transform);
        dest(COLOR+current);
        programs[0].useProgram();glActiveTexture(GL_TEXTURE0);glBindTexture(EXTERNAL,oes);
        glUniformMatrix4fv(transformId,1,false,transform,0);draw();
        glBindTexture(EXTERNAL,0);
        if(!interpolate){smallReady=false;return;}
        programs[2].useProgram();glUniform2f(reduceSize,1f/width,1f/height);
        if(!smallReady)reduce(1-current);
        reduce(current);smallReady=true;
        // An axial page scroll is cheap to verify once per pair. Share it
        // across the image, but let independent regions choose local vectors.
        programs[5].useProgram();dest(SCORES);bind(0,COLOR+1-current);bind(1,COLOR+current);draw();
        programs[6].useProgram();dest(PAN);bind(0,SCORES);draw();
        programs[3].useProgram();bind(3,PAN);
        bind(0,SMALL+1-current);bind(1,SMALL+current);
        for(int step:STEPS){
            int other=1-field;
            dest(FIELD+other);bind(2,FIELD+field);
            glUniform1f(strideId,step);draw();field=other;
        }
    }
    private void reduce(int i){dest(SMALL+i);bind(0,COLOR+i);draw();}
    void present(float phase,long when){
        dest(-1);
        if(phase>=1){
            programs[1].useProgram();bind(0,COLOR+current);
        }else{
            programs[4].useProgram();bind(0,COLOR+1-current);bind(1,COLOR+current);bind(2,FIELD+field);
            glUniform1f(phaseId,phase);
        }
        draw();
        GlUtil.checkNoGLES2Error("Motion draw");
        if(when>0)EGLExt.eglPresentationTimeANDROID(connection,window,when);
        if(!EGL14.eglSwapBuffers(connection,window))throw new IllegalStateException("Swap failed");
    }
    void release(){
        if(input!=null)input.release();
        if(texture!=null)texture.release();
        if(egl==null)return;
        try{
            if(oes!=0)glDeleteTextures(1,new int[]{oes},0);
            for(GlTextureFrameBuffer f:targets)if(f!=null)f.release();
            for(GlShader p:programs)if(p!=null)p.release();
        }finally{egl.release();egl=null;}
    }
}
