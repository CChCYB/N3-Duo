package local.n3duo.phone;

/** Optional end-to-end test. Recognize both parts of our own short media
 * signal in the captured PCM. Sound from unrelated players is not proof. */
final class MixProbe {
    private int first,second;
    private long at,deadline;
    private boolean running;
    private volatile String result="";
    synchronized boolean begin(long now){
        if(running && now<deadline)return false;
        first=second=0;at=now;deadline=now+3800;running=true;
        result="内录自检中";return true;
    }
    synchronized void failed(){
        running=false;result="本机试音播放失败，请检查媒体音量";
    }
    synchronized String status(long now){
        if(running && now>=deadline){
            running=false;result="未从内录识别出两声，请检查媒体音量或重连内录";
        }
        return now-at<45000?result:"";
    }
    synchronized void check(byte[] pcm,long now){
        if(!running || now>deadline)return;
        int hz=first<4?620:880;
        if(tone(pcm,hz)){
            if(first<4)first++;
            else if(++second>=4){
                result="内录自检通过，已采到两声";running=false;
            }
        }
    }
    private static boolean tone(byte[] pcm,int hz){
        double coef=2*Math.cos(2*Math.PI*hz/48000),x=0,y=0,total=0;
        for(int i=0;i<pcm.length;i+=4){
            int v=(pcm[i+1]<<8)|(pcm[i]&255);
            double t=v+coef*x-y;
            y=x;x=t;total+=(double)v*v;
        }
        return total>480*24*24 && x*x+y*y-coef*x*y>total*480*.24;
    }
}
