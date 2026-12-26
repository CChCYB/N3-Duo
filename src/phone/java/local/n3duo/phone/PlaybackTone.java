package local.n3duo.phone;

/** Two short opt-in tones for the independent output and playback-mix checks. */
final class PlaybackTone {
    private int position=-1;
    void start(){position=0;}
    boolean active(){return position>=0;}
    static byte[] complete(){
        PlaybackTone tone=new PlaybackTone();tone.start();
        byte[] pcm=new byte[60*1920];
        for(int i=0;i<pcm.length;i+=4){
            int y=tone.sample();
            pcm[i]=pcm[i+2]=(byte)y;
            pcm[i+1]=pcm[i+3]=(byte)(y>>8);
        }
        return pcm;
    }
    int sample(){
        if(position<0)return 0;
        int j=position%14400;
        double env=Math.min(1,Math.min(j,Math.max(0,12000-j))/600.0);
        int value=(int)(3300*env*Math.sin(2*Math.PI*(position<14400?620:880)*j/48000));
        if(++position>=28800)position=-1;
        return value;
    }
}
