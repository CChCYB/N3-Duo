package local.n3duo.receiver;

import android.content.Context;
import android.view.SurfaceView;
import org.webrtc.*;

/** Keep the decoded buffer and the centered view at the same aspect ratio.
 * Android may composite a UHD buffer even when its UI is only 1080p. */
final class VideoSurface extends SurfaceView implements VideoSink {
    private final SurfaceEglRenderer renderer=new SurfaceEglRenderer("N3 video");
    private int bufferWidth,bufferHeight;

    VideoSurface(Context context) {
        super(context);
        getHolder().addCallback(renderer);
    }
    void init(EglBase.Context shared) {
        renderer.init(shared,null,EglBase.CONFIG_PLAIN,new GlRectDrawer());
        renderer.setMirror(false);
        // The view handles fitting. Keep every pixel of the decoded frame.
        renderer.setLayoutAspectRatio(0f);
    }
    void fit(int width,int height) {
        if(width<=0 || height<=0 || (width==bufferWidth && height==bufferHeight))return;
        bufferWidth=width;bufferHeight=height;
        getHolder().setFixedSize(width,height);
        requestLayout();
    }
    @Override protected void onMeasure(int widthSpec,int heightSpec) {
        int w=MeasureSpec.getSize(widthSpec),h=MeasureSpec.getSize(heightSpec);
        if(bufferWidth>0 && bufferHeight>0) {
            double scale=Math.min((double)w/bufferWidth,(double)h/bufferHeight);
            w=(int)Math.round(scale*bufferWidth);
            h=(int)Math.round(scale*bufferHeight);
        }
        setMeasuredDimension(Math.max(1,w),Math.max(1,h));
    }
    @Override public void onFrame(VideoFrame frame){renderer.onFrame(frame);}
    void clearImage() {
        renderer.clearImage();
        bufferWidth=bufferHeight=0;
        getHolder().setSizeFromLayout();
        requestLayout();
    }
    void release(){renderer.release();}
}
