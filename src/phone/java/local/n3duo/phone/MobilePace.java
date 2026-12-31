package local.n3duo.phone;

/** One-second feedback windows for the direct sender. All times here are
 * from the phone. A static source or a single lost report is not overload. */
final class MobilePace {
    private static final int[] STEPS={24,30,45,60,75,90,100,120,144,165,180,200,240};
    private int maxRate,displayLimit,observedHz,hzCount,boostWait;
    private int bad,good,floor,ceiling,rate,bits;
    private long lastReport,lastCut;
    private boolean waitingForRecovery;
    private final long[] recentInput=new long[4];
    private int cursor;
    void input(long now){
        recentInput[cursor]=now;
        cursor=(cursor+1)%recentInput.length;
    }
    int rate(){return rate;}
    int bits(){return bits;}
    int limit(){return Math.min(maxRate,displayLimit);}
    static int lower(int n){
        for(int i=STEPS.length-1;i>=0;i--)if(STEPS[i]<n)return STEPS[i];
        return n;
    }
    static int higher(int n,int max){
        for(int step:STEPS)if(step>n)return Math.min(max,step);
        return max;
    }
    void reset(int target,int budget){
        rate=displayLimit=maxRate=target;
        bits=ceiling=budget;
        floor=Math.min(budget,Math.max(1600000,budget/4));
        observedHz=hzCount=bad=good=boostWait=0;
        lastReport=lastCut=0;waitingForRecovery=false;
        java.util.Arrays.fill(recentInput,0);cursor=0;
    }
    private void cut(long now){
        if(lastCut!=0 && now-lastCut<650)return;
        lastCut=now;
        bits=Math.max(floor,bits*7/10);good=0;
    }
    // React to actual queueing between stats, not just to low content FPS.
    void backlog(long now,long wireUs,long oldestUs){
        if(recentInput[cursor]==0 || now-recentInput[cursor]>450)return;
        if(wireUs>=88000 || (wireUs>=36000 && oldestUs>=130000))cut(now);
    }
    void feedback(long now,int hz,int input,int encoded,int displayed,double decodeMs,
                  int receiptMs,boolean soundLoss,int waiting){
        if(lastReport>0 && (now-lastReport>2700 || now<=lastReport)){bad=good=hzCount=0;}
        if(lastReport>0 && now>=lastReport && now-lastReport<500)return;
        lastReport=now;
        if(hz>=24 && hz<=1000){
            if(Math.abs(hz-observedHz)>1){observedHz=hz;hzCount=1;}else hzCount=Math.min(4,hzCount+1);
            if(hzCount>=2){
                displayLimit=Math.min(maxRate,observedHz);
                if(rate>limit()){rate=limit();good=bad=0;}
            }
        }else hzCount=0;
        boolean busy=input>=Math.min(18,Math.max(8,rate/3)) && encoded>=6;
        boolean keepingUp=encoded>=Math.min(input,rate)*9/10 && displayed>=encoded*9/10;
        boolean backed=!keepingUp && waiting>=2 && receiptMs>=58;
        boolean slow=receiptMs>85 || decodeMs>52 || backed ||
            (encoded>=18 && displayed>=0 && displayed*100<encoded*68 && (waiting>=2 || decodeMs>=22));
        if(soundLoss || busy && slow){
            good=0;
            bad++;
            if(soundLoss || receiptMs>105 || bad>=2)cut(now);
            if(bad>=3){
                int next=lower(rate);
                if(next<rate){
                    rate=next;
                    boostWait=waitingForRecovery?15:7;
                    waitingForRecovery=true;
                }
                bad=0;
            }
        }else if(busy && receiptMs>=0 && (receiptMs<=48 || keepingUp && receiptMs<=72) && decodeMs<32 && (displayed<0 || displayed*10>=encoded*8)){
            bad=0;good++;
            if(good%3==0)bits=Math.min(ceiling,bits+Math.max(1,ceiling/9));
            if(rate<limit() && good>=Math.max(5,boostWait) && input>=rate*7/10){
                rate=higher(rate,limit());good=0;boostWait=6;
            }
            if(good>=12 && rate==limit())waitingForRecovery=false;
        }else good=bad=0;
    }
}
