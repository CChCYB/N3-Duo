package local.n3duo.receiver;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.view.*;
import java.util.Locale;
import org.json.JSONObject;

/** Use only display modes Android reports to this foreground window. */
final class ScreenMode implements SurfaceHolder.Callback {
    private final Activity activity;
    private final SurfaceHolder holder;
    private float requested;
    ScreenMode(Activity a, SurfaceView v) {
        activity=a; holder=v.getHolder(); holder.addCallback(this);
    }
    private Display display(){return activity.getWindowManager().getDefaultDisplay();}
    private static int width(Display.Mode m){return Math.max(m.getPhysicalWidth(),m.getPhysicalHeight());}
    private static int height(Display.Mode m){return Math.min(m.getPhysicalWidth(),m.getPhysicalHeight());}
    private static float fastest(Display.Mode[] choices){
        float max=0;
        for(Display.Mode m:choices)max=Math.max(max,m.getRefreshRate());
        return max;
    }
    // Collect per-resolution modes without opening a new window or changing
    // the projector. A 240 Hz mode at 720p may not exist at 1080p.
    static void capabilities(Context context,JSONObject result){
        try{
            WindowManager manager=(WindowManager)context.getSystemService(Context.WINDOW_SERVICE);
            Display.Mode[] choices=manager.getDefaultDisplay().getSupportedModes();
            for(int h:new int[]{1080,720}){
                float hz=0;
                for(Display.Mode m:choices)
                    if(height(m)>=h && width(m)>=h*16/9)hz=Math.max(hz,m.getRefreshRate());
                // Android can still scale to a smaller physical display.
                if(hz==0)hz=fastest(choices);
                if(hz>0)result.put("hz"+h,Math.min(240,Math.round(hz)));
            }
        }catch(Exception ignored){}
    }
    String summary(){
        try{
            Display d=display();
            return "当前 "+Math.round(d.getRefreshRate())+" Hz     可选最高 "+Math.round(fastest(d.getSupportedModes()))+" Hz";
        }catch(Exception ignored){return "局域网接收端";}
    }
    void describe(JSONObject obj){
        try{
            Display d=display();
            Display.Mode now=d.getMode();
            float hz=d.getRefreshRate();
            obj.put("hz",Math.round(hz*10)/10.0);
            obj.put("maxHz",Math.round(fastest(d.getSupportedModes())*10)/10.0);
            obj.put("displayMode",String.format(Locale.US,"%d × %d / %.1f Hz",width(now),height(now),hz));
            obj.put("requestedHz",requested);
        }catch(Exception ignored){}
    }
    void request(int w,int h,int fps){
        if(w<1 || h<1 || fps<1 || w>3840 || h>2160 || fps>240)return;
        try{
            Display d=display();
            Display.Mode selected=d.getMode();
            for(Display.Mode candidate:d.getSupportedModes()){
                boolean meets=width(candidate)>=w && height(candidate)>=h;
                boolean found=width(selected)>=w && height(selected)>=h;
                int area=width(candidate)*height(candidate);
                int oldArea=width(selected)*height(selected);
                float speed=candidate.getRefreshRate(),oldSpeed=selected.getRefreshRate();
                if(meets && !found ||
                    meets && found && (speed>oldSpeed+.1f || Math.abs(speed-oldSpeed)<.1f && area>oldArea) ||
                    !meets && !found && (area>oldArea || area==oldArea && speed>oldSpeed+.1f))
                    selected=candidate;
            }
            // Request the fastest refresh preserving the requested resolution. Never
            // assume this advisory request was granted. Report the live Display state.
            Window window=activity.getWindow();
            WindowManager.LayoutParams p=window.getAttributes();
            p.preferredDisplayModeId=selected.getModeId();
            requested=selected.getRefreshRate();
            window.setAttributes(p);surfaceRate();
        }catch(RuntimeException ignored){}
    }
    void reset(){
        try{
            requested=0;surfaceRate();
            Window w=activity.getWindow();WindowManager.LayoutParams p=w.getAttributes();
            if(p.preferredDisplayModeId!=0){p.preferredDisplayModeId=0;w.setAttributes(p);}
        }catch(RuntimeException ignored){}
    }
    private void surfaceRate(){
        if(Build.VERSION.SDK_INT>=30)try{
            Surface s=holder.getSurface();
            if(s!=null && s.isValid()) s.setFrameRate(requested,Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
        }catch(RuntimeException ignored){}
    }
    public void surfaceCreated(SurfaceHolder h){surfaceRate();}
    public void surfaceChanged(SurfaceHolder h,int f,int w,int v){surfaceRate();}
    public void surfaceDestroyed(SurfaceHolder h){}
}
