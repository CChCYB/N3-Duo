package local.n3duo.receiver;

/** The projector is landscape even when the submitted pixels are portrait.
 * Mode negotiation compares long and short edges, never camera orientation. */
public final class DisplayFit {
    private DisplayFit(){}
    // Do not run every motion pass at the launcher's resolution if the
    // compositor can upscale an already complete source-sized frame.
    public static boolean limitSurface(int w,int h,int viewW,int viewH){
        return w>0 && h>0 && viewW>=w && viewH>=h && (viewW>w || viewH>h);
    }
    public static boolean changed(int oldW,int oldH,int w,int h){
        return Math.max(oldW,oldH)!=Math.max(w,h) || Math.min(oldW,oldH)!=Math.min(w,h);
    }
    public static boolean prefer(int w,int h,int candidateW,int candidateH,float hz,
                                 int currentW,int currentH,float currentHz){
        int longEdge=Math.max(w,h),shortEdge=Math.min(w,h);
        boolean fits=candidateW>=longEdge && candidateH>=shortEdge;
        boolean currentFits=currentW>=longEdge && currentH>=shortEdge;
        if(fits!=currentFits)return fits;
        long area=(long)candidateW*candidateH,oldArea=(long)currentW*currentH;
        if(!fits)return area>oldArea || (area==oldArea && hz>currentHz+.1f);
        return hz>currentHz+.1f || (Math.abs(hz-currentHz)<.1f && area>oldArea);
    }
}
