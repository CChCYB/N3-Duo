package local.n3duo.phone;

import java.util.Arrays;
import java.util.Locale;

/** One explicit, local-only motion test. All observations come from
 * receiver reports. Drawing ticks, requested fps and Hz are not output. */
final class SmoothRun {
    static final long DURATION=15000;
    static final class Sample {
        final long time;
        final int w,h,hz,captured,state,goal,ack;
        final double total,extra;
        Sample(long t,int width,int height,int display,int source,double all,double added,int mode,int limit){
            this(t,width,height,display,source,all,added,mode,limit,-1);
        }
        Sample(long t,int width,int height,int display,int source,double all,double added,int mode,int limit,int delay){
            time=t;w=width;h=height;hz=display;captured=source;ack=delay;
            total=all;extra=added;state=mode;goal=limit;
        }
    }
    private final long start;
    private final double[] values=new double[30];
    private final double[] endpoints=new double[values.length];
    private final int[] receipts=new int[values.length];
    private int n,w,h,hz,goal,state,ackCount;
    private double captured,extra,original;
    private long first,last;
    private boolean resize,missing;
    SmoothRun(long now){start=now;}
    void add(Sample s){
        if(s==null || s.time-start<=2000 || s.time-start>DURATION ||
           s.time-last<500 || n>=values.length || s.w<=0 || s.h<=0 ||
           !(s.total>=0 && s.total<=1000 && s.extra>=0 && s.extra<=s.total))return;
        if(n==0){first=s.time;w=s.w;h=s.h;}
        else if(s.time-last>2600)missing=true;
        if(w!=s.w || h!=s.h)resize=true;
        last=s.time;
        endpoints[n]=s.total-s.extra;
        if(s.ack>=0 && s.ack<30000)receipts[ackCount++]=s.ack;
        values[n++]=s.total;
        original+=s.total-s.extra;extra+=s.extra;captured+=s.captured;
        hz=s.hz;state=s.state;goal=s.goal;
    }
    int size(){
        if(resize || missing || n<8 || last-first<7000 || first-start>4600 || start+DURATION-last>2500)return 0;
        return n;
    }
    double original(int i){return endpoints[i];}
    double total(int i){return values[i];}
    String report(){
        if(resize)return "画面尺寸发生变化。请固定手机方向后再测一次。";
        if(size()==0)
            return "有效读数不足。请等画面稳定后保持自检页在前台，再测一次。";
        double[] sorted=Arrays.copyOf(values,n);
        Arrays.sort(sorted);
        double median=(sorted[(n-1)/2]+sorted[n/2])/2.0;
        String summary=String.format(Locale.CHINA,
            "%d × %d  ·  %s  ·  %d 次读数\n投影应用输出中位数 %.1f 帧/秒\n最低一轮 %.1f 帧/秒\n平均采集 %.1f  ·  原图 %.1f  ·  补帧 %.1f",
            w,h,hz>0?hz+" Hz":"刷新率未知",n,median,sorted[0],captured/n,original/n,extra/n);
        // Each receipt is the average of one reporting interval. Never
        // replace a window without fresh receipts with its predecessor.
        if(ackCount>=6 && ackCount*3>=n*2){
            int[] delays=Arrays.copyOf(receipts,ackCount);
            Arrays.sort(delays);
            int typical=(delays[(ackCount-1)/2]+delays[ackCount/2]+1)/2;
            summary+="\n回执中位数 "+typical+" ms  ·  最高一轮 "+delays[ackCount-1]+" ms";
        }
        String note;
        boolean low=captured/n<Math.min(45,hz>0?hz*.70:45);
        if(state<0 && low)note="原生直连，手机采集偏低。请检查录屏帧率和省电模式。";
        else if(state<0)note="原生直连，以上为解码提交。可开启运动补帧再对比。";
        else if(state==2)note="已回退原生直连。可关闭补帧，优先保持操作响应。";
        else if(state==0)note="补帧还未启动。请等待预热完成后再测。";
        else if(low)note="本次手机采集偏低，请检查系统录屏帧率和省电模式。";
        else if(hz>0 && hz<239)note="本次显示模式最高按 "+hz+" Hz 输出。请查看投影显示设置。";
        else if(goal>0 && goal<239)note="补帧上限已调至 "+goal+" 帧/秒，负载降低后会重试。";
        else if(original<captured*.78)note="部分原图没有及时输出。可关闭补帧对比，检查无线传输与投影负载。";
        else if(median>=230 && sorted[0]>=215)note="应用输出接近 240 帧/秒。";
        else note="可对比关闭补帧后的操作延迟和原图输出。";
        return summary+"\n\n"+note;
    }
}
