package local.n3duo.receiver;

import android.content.Context;
import android.view.*;

/** A centered view with separate layout and optional motion-buffer sizes. */
final class DirectSurface extends SurfaceView {
    private int width,height,fixedW,fixedH;
    private boolean motion;
    DirectSurface(Context c){super(c);}
    void fit(int w,int h,boolean effects){
        if(width==w && height==h && motion==effects)return;
        width=w;height=h;motion=effects;
        buffers(getWidth(),getHeight());
        requestLayout();
    }
    private void buffers(int w,int h){
        boolean limit=motion && DisplayFit.limitSurface(width,height,w,h);
        int x=limit?width:0,y=limit?height:0;
        if(fixedW==x && fixedH==y)return;
        if(limit)getHolder().setFixedSize(x,y);
        else getHolder().setSizeFromLayout();
        fixedW=x;fixedH=y;
    }
    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
        super.onSizeChanged(w,h,oldW,oldH);
        buffers(w,h);
    }
    @Override protected void onMeasure(int wSpec,int hSpec){
        int w=MeasureSpec.getSize(wSpec),h=MeasureSpec.getSize(hSpec);
        if(width>0 && height>0){
            double scale=Math.min(w/(double)width,h/(double)height);
            w=(int)Math.round(width*scale);h=(int)Math.round(height*scale);
        }
        setMeasuredDimension(Math.max(1,w),Math.max(1,h));
    }
    void clearImage(){setVisibility(GONE);fit(0,0,false);}
}
