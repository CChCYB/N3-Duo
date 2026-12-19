package local.n3duo.phone;

/** Audio only. Allow a few more unacknowledged 10 ms blocks if playback
 * would otherwise break up. The video gate always stays independent. */
final class SoundWindow {
    private int limit=4,strikes;
    private long last,shrink;
    int queuedLimit(){return limit==4?5:8;}
    void congestion(long now){
        if(now-last>1200)strikes=0;
        last=now;shrink=now+12000;
        if(++strikes>=3){
            strikes=0;
            limit=Math.min(10,limit+2);
        }
    }
    int room(long now,long outstanding){
        if(limit>4 && now>=shrink){
            limit-=2;shrink=now+5000;
        }
        return (int)Math.min(4L,Math.max(0L,limit-outstanding));
    }
}
