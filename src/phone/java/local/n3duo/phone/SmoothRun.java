package local.n3duo.phone;

import java.util.Arrays;
import java.util.Locale;

/** One explicit, local-only motion test. All observations come from
 * receiver reports. Drawing ticks, requested fps and Hz are not output. */
final class SmoothRun {
    static final long DURATION=15000,SUSTAINED=60000,SOAK=300000;
    // Receiver-local intervals and counts. No clock synchronization or
    // Android frame identifiers are needed on the phone.
    static final class Screen {
        final long sequence,elapsed;
        final int count,extras,drops,unknown;
        final double gap,compositor,display;
        double lag=-1,peak=-1;
        int intervals=-1,late;
        void spacing(int pairs,int longGaps){
            if(pairs>=0 && pairs<=count && longGaps>=0 && longGaps<=pairs){
                intervals=pairs;late=longGaps;
            }
        }
        void receiverDelay(double meanMs,double peakMs){
            if(meanMs>=0 && meanMs<=peakMs && peakMs<30000){lag=meanMs;peak=peakMs;}
        }
        Screen(long seq,long interval,int shown,int generated,double gapMs,int skipped,int pending,
               double compositionHz,double displayHz){
            sequence=seq;elapsed=interval;count=shown;extras=generated;gap=gapMs;
            drops=skipped;unknown=pending;compositor=compositionHz;display=displayHz;
        }
        boolean valid(){
            return sequence>0 && elapsed>=250 && elapsed<=3000 && count>=0 && count<=elapsed &&
                extras>=0 && extras<=count && drops>=0 && drops<1000000 && unknown>=0 && unknown<1000000 &&
                gap>=0 && gap<=86400000 && compositor>=0 && compositor<=1000 && display>=0 && display<=1000;
        }
        double rate(){return count*1000.0/elapsed;}
    }
    static final class Sample {
        final long time;
        final int w,h,hz,captured,state,goal,ack;
        final double total,extra;
        final Screen screen;
        double sent=-1,received=-1,decoded=-1;
        void pipeline(double out,double in,double dec){
            if(out>=0 && out<=1000 && in>=0 && in<=1000 && dec>=0 && dec<=1000){
                sent=out;received=in;decoded=dec;
            }
        }
        Sample(long t,int width,int height,int display,int source,double all,double added,int mode,int limit){
            this(t,width,height,display,source,all,added,mode,limit,-1);
        }
        Sample(long t,int width,int height,int display,int source,double all,double added,int mode,int limit,int delay){
            this(t,width,height,display,source,all,added,mode,limit,delay,null);
        }
        Sample(long t,int width,int height,int display,int source,double all,double added,int mode,int limit,int delay,Screen measured){
            time=t;w=width;h=height;hz=display;captured=source;ack=delay;
            screen=measured!=null && measured.valid()?measured:null;
            total=all;extra=added;state=mode;goal=limit;
        }
    }
    private final long start,duration;
    private final double[] values,endpoints,screens;
    private final int[] receipts;
    private int measured,lagCount,stages,spacingCount;
    private long intervals,late;
    private double sent,received,decoded;
    private double sumLag,peakLag;
    private long sequence,shown,generated,observedMs,dropped,unresolved;
    private double worst=Double.MAX_VALUE,longest,minCompositor=Double.MAX_VALUE;
    private boolean incomplete,slower,changedMode,gapMissing;
    private int n,w,h,hz,goal,state,ackCount;
    private double captured,extra,original;
    private long first,last;
    private boolean resize,missing;
    SmoothRun(long now){this(now,DURATION);}
    SmoothRun(long now,long length){
        start=now;duration=length==SUSTAINED || length==SOAK?length:DURATION;
        int capacity=(int)(duration/500)+1;
        values=new double[capacity];endpoints=new double[capacity];receipts=new int[capacity];
        screens=new double[capacity];Arrays.fill(screens,-1);
    }
    void add(Sample s){
        if(s==null || s.time-start<=2000 || s.time-start>duration ||
           s.time-last<500 || n>=values.length || s.w<=0 || s.h<=0 ||
           !(s.total>=0 && s.total<=1000 && s.extra>=0 && s.extra<=s.total))return;
        if(n==0){first=s.time;w=s.w;h=s.h;}
        else if(s.time-last>2600)missing=true;
        if(w!=s.w || h!=s.h)resize=true;
        if(n>0 && (s.hz!=hz || s.state!=state || s.goal!=goal))changedMode=true;
        if(s.hz<240 || s.state!=1 || s.goal<240)slower=true;
        if(s.sent>=0){sent+=s.sent;received+=s.received;decoded+=s.decoded;stages++;}
        Screen panel=s.screen;
        if(panel!=null){
            if(measured>0 && panel.sequence!=sequence+1)incomplete=true;
            if(panel.display<239.5)slower=true;
            if(panel.compositor>0)minCompositor=Math.min(minCompositor,panel.compositor);
            if(panel.gap==0)gapMissing=true;
            if(panel.intervals>=0){intervals+=panel.intervals;late+=panel.late;spacingCount++;}
            if(panel.lag>=0){
                sumLag+=panel.lag;peakLag=Math.max(peakLag,panel.peak);lagCount++;
            }
            screens[n]=panel.rate();
            worst=Math.min(worst,screens[n]);longest=Math.max(longest,panel.gap);
            dropped+=panel.drops;unresolved+=panel.unknown;
            shown+=panel.count;generated+=panel.extras;observedMs+=panel.elapsed;
            sequence=panel.sequence;measured++;
        }
        last=s.time;
        endpoints[n]=s.total-s.extra;
        if(s.ack>=0 && s.ack<30000)receipts[ackCount++]=s.ack;
        values[n++]=s.total;
        original+=s.total-s.extra;extra+=s.extra;captured+=s.captured;
        hz=s.hz;state=s.state;goal=s.goal;
    }
    int size(){
        if(resize || missing || n<8 || last-first<duration-8000 || first-start>4600 || start+duration-last>2500)return 0;
        return n;
    }
    double original(int i){return endpoints[i];}
    double total(int i){return values[i];}
    double screen(int i){return screens[i];}
    boolean hasScreen(){return measured>0;}
    private String measuredReport(){
        if(measured==0)return state<0?"":"\n系统未提供呈现时间，无法核实实际呈现帧率。";
        double average=shown*1000.0/observedMs;
        String info=String.format(Locale.CHINA,
            "\n系统呈现平均 %.1f  ·  最低一轮 %.1f 帧/秒\n确认 %d 帧（含补帧 %d） ·  %.1f 秒\n最大间隔 %.1f ms  ·  丢弃 %d  ·  未确认 %d",
            average,worst,shown,generated,observedMs/1000.0,longest,dropped,unresolved);
        if(spacingCount==measured && intervals>0 && !changedMode && hz==240)
            info+="\n长间隔 "+late+" / "+intervals+" 次（超过 6.25 ms）";
        if(lagCount>=6 && lagCount*3>=n*2)
            info+=String.format(Locale.CHINA,"\n接收端原图呈现平均 %.1f ms  ·  最慢 %.1f ms",sumLag/lagCount,peakLag);
        if(minCompositor!=Double.MAX_VALUE)
            info+=String.format(Locale.CHINA,"\n系统合成最低 %.1f Hz",minCompositor);
        if(changedMode)info+="\n测试期间刷新率或补帧模式发生变化。";
        if(measured!=n || incomplete || unresolved>0 || Math.abs(observedMs-(duration-2000))>1500)
            return info+"\n呈现记录不完整，无法确认稳定性。";
        if(changedMode || slower || minCompositor<239.5)
            return info+"\n本段没有全程运行在 240 Hz 补帧模式。";
        if(gapMissing || longest>6.2 || late>0 || dropped!=0 || worst<238 || average<239.5 ||
           average>240.5 || original<captured*.78 || captured<45.0*n ||
           (shown-generated)*1000.0/observedMs<captured*.78/n)
            return info+"\n本段没有达到 240 帧连续呈现标准。";
        return info+(duration<SUSTAINED?"\n短测接近 240 帧，建议再测 60 秒。":"\n本段系统呈现接近 240 帧/秒，包含补帧。");
    }
    String report(){
        if(resize)return "画面尺寸发生变化。请固定手机方向后再测一次。";
        if(size()==0)
            return "有效读数不足。请等画面稳定后保持自检页在前台，再测一次。";
        double[] sorted=Arrays.copyOf(values,n);
        Arrays.sort(sorted);
        double median=(sorted[(n-1)/2]+sorted[n/2])/2.0;
        String summary=String.format(Locale.CHINA,
            "%d × %d  ·  %s  ·  %d 次读数\n投影应用提交中位数 %.1f 帧/秒\n最低一轮 %.1f 帧/秒\n平均采集 %.1f  ·  原图 %.1f  ·  补帧 %.1f",
            w,h,hz>0?hz+" Hz":"刷新率未知",n,median,sorted[0],captured/n,original/n,extra/n);
        if(stages==n)summary+=String.format(Locale.CHINA,"\n平均编码 %.1f  ·  接收 %.1f  ·  解码 %.1f",sent/n,received/n,decoded/n);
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
        else if(state==0 && changedMode)note="测试期间补帧曾中断，请检查投影负载或连接是否重启。";
        else if(state==0)note="补帧还未启动。请等待预热完成后再测。";
        else if(low)note="本次手机采集偏低，请检查系统录屏帧率和省电模式。";
        else if(hz>0 && hz<239)note="本次显示模式最高按 "+hz+" Hz 输出。请查看投影显示设置。";
        else if(goal>0 && goal<239)note="补帧上限已调至 "+goal+" 帧/秒，负载降低后会重试。";
        else if(original<captured*.78)note="部分原图没有及时输出。可关闭补帧对比，检查无线传输与投影负载。";
        else if(measured>0)note="";
        else if(median>=230 && sorted[0]>=215)note="应用提交包含补帧，无法据此判断投影实际显示。";
        else note="可对比关闭补帧后的操作延迟和原图输出。";
        return summary+measuredReport()+(note.isEmpty()?"":"\n\n"+note);
    }
}
