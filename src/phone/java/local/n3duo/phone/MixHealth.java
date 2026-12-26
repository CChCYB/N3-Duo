package local.n3duo.phone;

/** Keep short-lived, numeric evidence when the user switches back from a
 * player. Never infer an application's capture policy from zero PCM alone. */
final class MixHealth {
    private long readAt,sinceMusic,activeSince,quietAt;
    private int errors,attempts;
    private volatile long signal,mutedAt,conflictAt;
    private volatile boolean receivedMusicSilence;
    private volatile long lastSilence;
    private volatile boolean music,muted,silenced;
    void opened(long now){
        readAt=now;errors=0;activeSince=now;
    }
    // Zero samples means the recorder did not supply data. All-zero PCM
    // is still a successful read and must never trigger a restart loop.
    boolean stalled(long now,int n,boolean dead){
        if(n>0){
            readAt=now;errors=0;
            if(now-activeSince>4000)attempts=0;
            return false;
        }
        return dead || (n<0 && ++errors>=3) || now-readAt>=1600;
    }
    int backoff(){
        int delay=250<<Math.min(5,attempts);
        if(attempts<5)attempts++;
        return delay;
    }
    void route(long now,boolean playing,boolean volumeZero,boolean suppressed){
        music=playing;muted=volumeZero;silenced=suppressed;
        if(silenced)conflictAt=now;
        if(muted && music)mutedAt=now;
        if(!music || muted || silenced)sinceMusic=0;
        else if(sinceMusic==0)sinceMusic=now;
    }
    void samples(long now,int peak){
        if(peak>=32){
            signal=now;quietAt=0;receivedMusicSilence=false;
            conflictAt=mutedAt=0;
            return;
        }
        if(quietAt==0)quietAt=now;
        if(sinceMusic>0 && now-Math.max(quietAt,sinceMusic)>=3000){
            lastSilence=now;receivedMusicSilence=true;
        }
    }
    private static boolean recent(long now,long at,long duration){return at>0 && now>=at && now-at<duration;}
    boolean heard(long now){return recent(now,signal,2600);}
    boolean silentMedia(long now){
        return receivedMusicSilence && recent(now,lastSilence,30000) && !heard(now);
    }
    String state(long now){
        if(silenced)return "系统正在静音内录，请检查其他录音或通话";
        if(heard(now))return "手机采到内部声音";
        if(muted && music)return "手机媒体音量为零";
        if(recent(now,conflictAt,25000))return "刚才内录被系统静音";
        if(recent(now,mutedAt,25000))return "刚才手机媒体音量为零";
        if(silentMedia(now))
            return music?"媒体播放中，内录持续静音":"刚才媒体播放时内录静音";
        if(recent(now,signal,30000))return "刚才采到内部声音";
        return music?"正在检测媒体声音":"等待允许内录的媒体播放";
    }
}
