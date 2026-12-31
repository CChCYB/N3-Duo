package local.n3duo.phone;

final class Quality {
    final int limit,shortEdge,fps,bitrate;
    final String name;
    final boolean direct;
    // The first four indices are the original WebRTC profiles.
    static final Quality[] ALL={
        new Quality("兼容  ·  720p  30 帧",1280,720,30,3800000,false),
        new Quality("兼容  ·  1080p  30 帧",1920,1080,30,7500000,false),
        new Quality("兼容  ·  1080p  60 帧",1920,1080,60,13000000,false),
        new Quality("原画  ·  最高 4K  30 帧",3840,2160,30,22000000,false),
        new Quality("低延迟  ·  720p  60 帧",1280,720,60,6500000,true),
        new Quality("低延迟  ·  1080p  60 帧",1920,1080,60,11500000,true),
        new Quality("低延迟  ·  720p  120 帧",1280,720,120,10500000,true),
        new Quality("低延迟  ·  1080p  120 帧",1920,1080,120,18500000,true),
        new Quality("低延迟  ·  720p  240 帧",1280,720,240,18000000,true),
        new Quality("低延迟  ·  1080p  240 帧",1920,1080,240,28000000,true)
    };
    Quality(String n,int l,int s,int f,int bits,boolean fast){name=n;limit=l;shortEdge=s;fps=f;bitrate=bits;direct=fast;}
    String label(int peak){return direct && fps>peak?name.replace(fps+" 帧",peak+" 帧"):name;}
    static int preferred(int peak){return peak>120?9:peak>60?7:5;}
    static int count(int peak){return peak>120?10:peak>60?8:6;}
    static int[] order(int peak){
        return peak>120?new int[]{9,7,5,8,6,4,0,1,2,3}:
            peak>60?new int[]{7,5,6,4,0,1,2,3}:new int[]{5,4,0,1,2,3};
    }
    int negotiate(int peak,int hz,int decoder){
        return negotiate(peak,hz,decoder,false);
    }
    int negotiate(int peak,int hz,int decoder,boolean highRateTrial){
        int cap=Math.max(1,Math.min(peak,fps));
        if(hz>=24 && hz<=1000)cap=Math.min(cap,hz);
        // Only newer peers can reject an optimistic HD configuration and
        // recover at a lower rate. Never overrule a low-refresh display.
        boolean trial=highRateTrial && direct && cap>60 && hz>=cap && hz<=1000 && decoder>=60;
        if(!trial && decoder>=24 && decoder<=240)cap=Math.min(cap,decoder);
        return cap;
    }
    Quality fallback(){return limit>1280?ALL[2]:new Quality("兼容  ·  720p  60 帧",1280,720,60,6500000,false);}
    static Quality get(int n){return ALL[n>=0 && n<ALL.length?n:1];}
    boolean sameSize(int oldW,int oldH,int w,int h){
        if(oldW<16 || oldH<16 || w<16 || h<16)return false;
        return java.util.Arrays.equals(size(oldW,oldH),size(w,h));
    }
    // Preserve the full aspect ratio. Never upscale the phone display.
    int[] size(int w,int h){
        if(w<16 || h<16)throw new IllegalArgumentException("Bad capture dimensions");
        double scale=Math.min(1,Math.min(limit/(double)Math.max(w,h),shortEdge/(double)Math.min(w,h)));
        return new int[]{Math.max(16,((int)Math.round(w*scale/4))*4),Math.max(16,((int)Math.round(h*scale/4))*4)};
    }
}
