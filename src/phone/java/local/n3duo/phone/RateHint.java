package local.n3duo.phone;

/** Point to the first sustained gap. A single mismatched stats window,
 * an idle screen and generated frames must not diagnose the sender. */
final class RateHint {
    private int prior,count;
    private long last;
    private static boolean gap(double before,double after){
        return before>=45 && after>=0 && after<before*.76;
    }
    String observe(long now,int request,int target,int configured,int negotiated,int hz,
                   int source,int encoded,double received,double decoded,double submitted){
        int k=0;
        if(request>=75 && target>0 && source>=20){
            if(gap(request,target)){
                if(hz>=24 && hz<=target+1)k=1;
                else if(target<configured)k=2;
                else if(negotiated<request)k=3;
                else k=4;
            }else if(gap(target,source))k=5;
            else if(gap(Math.min(target,source),encoded))k=6;
            else if(gap(encoded,received))k=7;
            else if(gap(received,decoded))k=8;
            else if(gap(decoded,submitted))k=9;
        }
        if(k==0 || k!=prior || now<=last || now-last>2600)count=0;
        prior=k;last=now;
        if(k==0 || (count=Math.min(3,count+1))<3)return "";
        switch(k){
            case 1:return "投影当前显示模式限制了采集目标";
            case 2:return "传输负载较高，已临时降帧，稳定后会重试";
            case 3:return "当前目标受两端协商结果限制，检查接收端版本和显示模式";
            case 4:return "当前编解码配置已降档，可对比其他画质";
            case 5:return "手机采集约 "+source+" 帧，检查内容帧率、高刷和系统录屏限制";
            case 6:return "编码低于采集，查看待回执与合并帧数";
            case 7:return "接收低于编码，检查网络和投影负载";
            case 8:return "解码低于接收，建议对比关闭补帧后的读数";
            case 9:return "部分解码画面被合并，检查投影负载与刷新率";
            default:return "";
        }
    }
}
