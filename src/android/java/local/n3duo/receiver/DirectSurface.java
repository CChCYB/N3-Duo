package local.n3duo.receiver;

import android.content.Context;
import android.view.*;

/** The platform decoder submits directly to SurfaceFlinger, without an EGL copy. */
final class DirectSurface extends SurfaceView {
    private int width,height;
    DirectSurface(Context c){super(c);}
    void fit(int w,int h){
        if(width==w && height==h)return;
        width=w;height=h;
        requestLayout();
    }
    @Override protected void onMeasure(int wSpec,int hSpec){
        int w=MeasureSpec.getSize(wSpec),h=MeasureSpec.getSize(hSpec);
        if(width>0 && height>0){
            double scale=Math.min(w/(double)width,h/(double)height);
            w=(int)Math.round(width*scale);h=(int)Math.round(height*scale);
        }
        setMeasuredDimension(Math.max(1,w),Math.max(1,h));
    }
    void clearImage(){setVisibility(GONE);width=height=0;}
}
