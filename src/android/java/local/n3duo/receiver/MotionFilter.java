package local.n3duo.receiver;

import android.content.res.AssetManager;
import java.io.IOException;
import java.nio.FloatBuffer;
import org.webrtc.GlShader;
import org.webrtc.GlTextureFrameBuffer;
import org.webrtc.GlUtil;
import static android.opengl.GLES20.*;

/** Only the linked programs are retained while the receiver is in use.
 * Textures, framebuffer objects and vertex bindings belong to one context
 * and are rebuilt for each stream. No decoded pixels survive detach(). */
final class MotionFilter {
    private static final int[] STEPS={16,8,4,2,1},LIGHT_STEPS={16,8,4,2};
    private static final int COLOR=0,SMALL=2,FIELD=4,LIGHT=6,SCORES=8,PAN=9;
    private final FloatBuffer quad=MotionGl.quad();
    private final GlTextureFrameBuffer[] targets=new GlTextureFrameBuffer[10];
    private final GlShader sample,reduce,estimate,mix,axis,winner;
    private final int strideId,phaseId;
    private int current,field,grid;
    private boolean smallReady;

    private static GlShader program(AssetManager assets,String vertex,String frag,String... samplers)throws IOException{
        GlShader p=new GlShader(vertex,MotionGl.read(assets,frag));
        p.useProgram();
        for(int i=0;i<samplers.length;i++)glUniform1i(p.getUniformLocation(samplers[i]),i);
        return p;
    }
    MotionFilter(AssetManager assets)throws IOException{
        String vert=MotionGl.read(assets,"plane.vert");
        sample=program(assets,vert,"sample.frag","source");
        reduce=program(assets,vert,"reduce.frag","source");
        estimate=program(assets,vert,"estimate.frag","older","newer","prior","pan");
        strideId=estimate.getUniformLocation("stridePx");
        mix=program(assets,vert,"between.frag","older","newer","flow");
        phaseId=mix.getUniformLocation("phase");
        axis=program(assets,vert,"axis.frag","older","newer");
        winner=program(assets,vert,"winner.frag","scores");
    }
    void attach(int width,int height){
        for(GlShader p:new GlShader[]{sample,reduce,estimate,mix,axis,winner}){
            p.useProgram();p.setVertexAttribArray("position",2,quad);
            if(p!=sample && p!=winner)
                glUniform2f(p.getUniformLocation("pixel"),1f/width,1f/height);
        }
        for(int i=0;i<targets.length;i++){
            // Under pressure use a coarser displacement grid and omit
            // the one-pixel local refinement. Axial matching stays exact.
            // Both decoded pictures and all intermediate outputs stay full size.
            int d=i<SMALL?1:i<FIELD?4:i<LIGHT?24:40;
            GlTextureFrameBuffer f=targets[i]=new GlTextureFrameBuffer(GL_RGBA);
            if(i==SCORES)f.setSize(193,1);
            else if(i==PAN)f.setSize(1,1);
            else f.setSize(Math.max(1,(width+d-1)/d),Math.max(1,(height+d-1)/d));
        }
        current=field=0;smallReady=false;grid=FIELD;
        GlUtil.checkNoGLES2Error("Motion targets");
    }
    void detach(){
        glBindFramebuffer(GL_FRAMEBUFFER,0);
        for(int i=0;i<targets.length;i++){
            if(targets[i]!=null){targets[i].release();targets[i]=null;}
        }
    }
    private void dest(int index){
        GlTextureFrameBuffer f=targets[index];
        glBindFramebuffer(GL_FRAMEBUFFER,f.getFrameBufferId());
        glViewport(0,0,f.getWidth(),f.getHeight());
    }
    private void bind(int unit,int index){
        glActiveTexture(GL_TEXTURE0+unit);glBindTexture(GL_TEXTURE_2D,targets[index].getTextureId());
    }
    private void draw(){glDrawArrays(GL_TRIANGLE_STRIP,0,4);}
    void next(){
        current=1-current;dest(COLOR+current);
    }
    private void reduce(int i){dest(SMALL+i);bind(0,COLOR+i);draw();}
    void match(boolean interpolate,boolean light){
        if(!interpolate){smallReady=false;return;}
        reduce.useProgram();
        if(!smallReady)reduce(1-current);
        reduce(current);smallReady=true;
        axis.useProgram();dest(SCORES);bind(0,COLOR+1-current);bind(1,COLOR+current);draw();
        winner.useProgram();dest(PAN);bind(0,SCORES);draw();
        estimate.useProgram();bind(3,PAN);
        bind(0,SMALL+1-current);bind(1,SMALL+current);
        grid=light?LIGHT:FIELD;
        for(int step:light?LIGHT_STEPS:STEPS){
            int other=1-field;
            dest(grid+other);bind(2,grid+field);
            glUniform1f(strideId,step);draw();field=other;
        }
    }
    void paint(float phase){
        if(phase>=1){
            sample.useProgram();bind(0,COLOR+current);
        }else{
            mix.useProgram();bind(0,COLOR+1-current);bind(1,COLOR+current);bind(2,grid+field);
            glUniform1f(phaseId,phase);
        }
        draw();
    }
    // Several GLES drivers defer compilation until the first actual draw.
    // Use two synthetic colours and force completion only on the loader.
    void preheat(){
        try{
            attach(96,64);
            next();glClearColor(.08f,.16f,.37f,1);glClear(GL_COLOR_BUFFER_BIT);
            next();glClearColor(.18f,.65f,.23f,1);glClear(GL_COLOR_BUFFER_BIT);
            match(true,false);
            glBindFramebuffer(GL_FRAMEBUFFER,0);glViewport(0,0,96,64);
            paint(.5f);paint(1);glFinish();
            GlUtil.checkNoGLES2Error("Motion warm-up");
        }finally{detach();}
    }
}
