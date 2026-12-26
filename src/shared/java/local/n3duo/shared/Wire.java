package local.n3duo.shared;

import java.io.*;
import java.nio.ByteBuffer;

/** Entirely inside the authenticated TLS session. Times are always in the
 * phone's monotonic clock domain. The receiver only echoes those values. */
public final class Wire {
    private Wire(){}
    public static final long AUDIO_ACK=Long.MIN_VALUE;
    public static final int PING=0, CONFIG=1, VIDEO=2, KEY=3, PCM=4, CHIME=5, DUAL_MONO=6, METER=7;
    // Fast PC peers can tag an extra decoder-drain sample. Preserve its
    // reference/key semantics; the tag only changes the live frame counter.
    public static final int REPEAT_VIDEO=10,REPEAT_KEY=11;
    public static final int PCM_BYTES=1920, CHIME_BYTES=60*PCM_BYTES, MAX_NAL=2*1024*1024, MAX_CONFIG=65536, MAX_REPORT=4096;
    public static final class Packet {
        public final int kind;
        public final long stamp;
        public final byte[] bytes;
        public boolean repeat(){return kind==REPEAT_VIDEO || kind==REPEAT_KEY;}
        public boolean key(){return kind==KEY || kind==REPEAT_KEY;}
        public Packet(int k,long t,byte[] b){kind=k;stamp=t;bytes=b;}
        public void send(DataOutputStream out)throws IOException{
            out.writeByte(kind);out.writeLong(stamp);out.writeInt(bytes.length);
            out.write(bytes);out.flush();
        }
    }
    public static Packet read(DataInputStream in,boolean audio)throws IOException{
        int kind=in.readUnsignedByte();
        long stamp=in.readLong();
        int n=in.readInt();
        boolean valid=kind==METER && n==0 && (stamp==0||stamp==1) ||
            kind==PING && n==0 || kind==CONFIG && n>20 && n<=MAX_CONFIG ||
            kind==PCM && audio && stamp>0 && n>=PCM_BYTES && n<=4*PCM_BYTES && n%PCM_BYTES==0 ||
            kind==DUAL_MONO && audio && stamp>0 && n>=PCM_BYTES/2 && n<=2*PCM_BYTES && n%(PCM_BYTES/2)==0 ||
            kind==CHIME && audio && stamp>0 && n==CHIME_BYTES ||
            (kind==VIDEO||kind==KEY||kind==REPEAT_VIDEO||kind==REPEAT_KEY) && stamp>0 && n>0 && n<=MAX_NAL;
        if(!valid)throw new IOException("Bad media header");
        byte[] b=new byte[n];in.readFully(b);
        if(kind==DUAL_MONO){
            byte[] stereo=new byte[2*n];
            for(int i=0,j=0;i<n;i+=2,j+=4){
                stereo[j]=stereo[j+2]=b[i];stereo[j+1]=stereo[j+3]=b[i+1];
            }
            return new Packet(PCM,stamp,stereo);
        }
        return new Packet(kind,stamp,b);
    }
    /** Preserve all samples. Only identical channels may share their payload. */
    public static Packet audio(long sequence,byte[] data){
        for(int i=0;i<data.length;i+=4){
            if(data[i]!=data[i+2] || data[i+1]!=data[i+3])return new Packet(PCM,sequence,data);
        }
        byte[] mono=new byte[data.length/2];
        for(int i=0,j=0;i<data.length;i+=4,j+=2){
            mono[j]=data[i];mono[j+1]=data[i+1];
        }
        return new Packet(DUAL_MONO,sequence,mono);
    }
    public static Packet config(int w,int h,int fps,ByteBuffer sps,ByteBuffer pps)throws IOException{
        if(sps==null || !sps.hasRemaining())throw new IOException("Missing AVC config");
        int a=sps.remaining(),b=pps==null?0:pps.remaining();
        if(a>MAX_CONFIG-20 || b>MAX_CONFIG-20-a)throw new IOException("AVC config too long");
        ByteBuffer d=ByteBuffer.allocate(20+a+b).putInt(w).putInt(h).putInt(fps).putInt(a).putInt(b);
        d.put(sps.duplicate());
        if(b>0)d.put(pps.duplicate());
        return new Packet(CONFIG,0,d.array());
    }
    public static final class Format {
        public final int width,height,fps;
        public final ByteBuffer csd0,csd1;
        /** Separate the sender's initial format from permission to switch to UHD. */
        public boolean fits(int w,int h,int rate,int uhdRate){
            if(fps>rate)return false;
            if(width==3840 && height==2160)return uhdRate>=fps;
            return Math.max(width,height)<=Math.min(w,1920) && Math.min(width,height)<=Math.min(h,1080);
        }
        public Format(byte[] config)throws IOException{
            if(config.length<=20 || config.length>MAX_CONFIG)throw new IOException("Invalid format");
            ByteBuffer d=ByteBuffer.wrap(config);
            width=d.getInt();height=d.getInt();fps=d.getInt();
            int a=d.getInt(),b=d.getInt();
            int longer=Math.max(width,height),shorter=Math.min(width,height);
            boolean validSize=longer<=1920 && shorter<=1080 ||
                width==3840 && height==2160 && fps<=60;
            if(a<1 || a>d.remaining() || b!=d.remaining()-a ||
              shorter<16 || !validSize || (width&1)!=0 || (height&1)!=0 ||
              fps<1 || fps>240)throw new IOException("Invalid format");
            // Codecs on some Android releases use the base of a backing array
            // instead of its slice offset. Give each CSD its own native buffer.
            csd0=ByteBuffer.allocateDirect(a);csd0.put(config,20,a);csd0.flip();
            if(b>0){csd1=ByteBuffer.allocateDirect(b);csd1.put(config,20+a,b);csd1.flip();}
            else csd1=null;
        }
    }
    public static boolean hasSignal(byte[] data){
        for(int i=1;i<data.length;i+=2){
            int value=(data[i]<<8)|(data[i-1]&255);
            if(value>=32 || value<=-32)return true;
        }
        return false;
    }
}
