package local.n3duo.phone;

/** Accumulate complete 10 ms frames, including partial AudioRecord reads.
 * Normalize a playback mix to 48 kHz PCM16 stereo before either transport. */
final class PcmFrames {
    final short[] data;
    final int channels,rate;
    private int used;
    PcmFrames(int hz,int ch){
        if((hz!=48000 && hz!=44100) || (ch!=1 && ch!=2))throw new IllegalArgumentException();
        rate=hz;channels=ch;data=new short[hz/100*ch];
    }
    int offset(){return used;}
    int remaining(){return data.length-used;}
    boolean add(int n){
        if(n<0 || n>remaining())throw new IllegalArgumentException();
        used+=n;return used==data.length;
    }
    private int interpolate(int index,int fraction){
        int other=index+channels;
        if(other>=data.length || fraction==0)return data[index];
        return (data[index]*(48000-fraction)+data[other]*fraction)/48000;
    }
    int emit(byte[] pcm){
        if(used!=data.length || pcm.length!=1920)throw new IllegalStateException();
        int peak=0;
        for(int i=0;i<480;i++){
            int x=i*rate,ix=x/48000*channels,frac=x%48000;
            int a=interpolate(ix,frac),b=channels==2?interpolate(ix+1,frac):a;
            peak=Math.max(peak,Math.max(Math.abs(a),Math.abs(b)));
            int off=i*4;
            pcm[off]=(byte)a;pcm[off+1]=(byte)(a>>8);
            pcm[off+2]=(byte)b;pcm[off+3]=(byte)(b>>8);
        }
        used=0;return peak;
    }
}
