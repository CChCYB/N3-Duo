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
        new Quality("低延迟  ·  720p  240 帧",1280,720,240,18000000,true)
    };
    Quality(String n,int l,int s,int f,int bits,boolean fast){name=n;limit=l;shortEdge=s;fps=f;bitrate=bits;direct=fast;}
    String label(int peak){return direct && fps>peak?name.replace(fps+" 帧",peak+" 帧"):name;}
    static int preferred(int peak){return peak>=119?6:4;}
    static int count(int peak){return peak>=239?9:peak>=90?8:6;}
    Quality fallback(){return limit>1280?ALL[2]:new Quality("兼容  ·  720p  60 帧",1280,720,60,6500000,false);}
    static Quality get(int n){return ALL[n>=0 && n<ALL.length?n:1];}
    // Preserve the full aspect ratio. Never upscale the phone display.
    int[] size(int w,int h){
        if(w<16 || h<16)throw new IllegalArgumentException("Bad capture dimensions");
        double scale=Math.min(1,Math.min(limit/(double)Math.max(w,h),shortEdge/(double)Math.min(w,h)));
        return new int[]{Math.max(16,((int)Math.round(w*scale/4))*4),Math.max(16,((int)Math.round(h*scale/4))*4)};
    }
}
