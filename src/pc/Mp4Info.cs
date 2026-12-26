using System;
using System.Collections.Generic;
using System.IO;
using System.Text;

namespace N3Duo {
    // Read a bounded set of ISO BMFF box headers in a file the user selected.
    // Do not decode, rewrite, or buffer mdat, even when moov is at the end.
    internal sealed class Mp4Info {
        readonly FileStream file;
        int remaining=4096;
        Mp4Info(FileStream source){file=source;}
        struct Box {
            public string Type;
            public long Data,End;
            public long Length {get{return End-Data;}}
        }
        byte[] Read(Box box,long offset,int length){
            if(offset<0 || length<0 || length>65536 || offset>box.Length-length)throw new InvalidDataException();
            long position=box.Data+offset;
            if(file.Position!=position)file.Position=position;
            byte[] data=new byte[length];
            for(int i=0;i<length;){
                int n=file.Read(data,i,length-i);
                if(n<=0)throw new EndOfStreamException();
                i+=n;
            }
            return data;
        }
        static int U16(byte[] d,int i){return (d[i]<<8)|d[i+1];}
        static uint U32(byte[] d,int i){return (uint)U16(d,i)<<16|(uint)U16(d,i+2);}
        static ulong U64(byte[] d,int i){return (ulong)U32(d,i)<<32|U32(d,i+4);}
        static string Tag(byte[] d,int i){return Encoding.ASCII.GetString(d,i,4);}
        IEnumerable<Box> Children(Box p,long skip=0){
            for(long pos=skip;pos<=p.Length-8;){
                if(--remaining<0)throw new InvalidDataException();
                byte[] first=Read(p,pos,8);
                ulong size=U32(first,0);
                int header=8;
                if(size==1){size=U64(Read(p,pos+8,8),0);header=16;}
                else if(size==0)size=(ulong)(p.Length-pos);
                if(size<(ulong)header||size>(ulong)(p.Length-pos))throw new InvalidDataException();
                yield return new Box{Type=Tag(first,4),Data=p.Data+pos+header,End=p.Data+pos+(long)size};
                pos+=(long)size;
            }
        }
        Box Find(Box parent,string name){
            foreach(Box child in Children(parent))if(child.Type==name)return child;
            return default(Box);
        }
        public sealed class Track {
            public int width,height;
            public double fps,seconds,videoMbps,megabytes;
            public string codec,transfer;
        }
        static string Codec(string tag){
            switch(tag){
                case "avc1":case "avc3":return "H.264";
                case "hvc1":case "hev1":return "HEVC";
                case "av01":return "AV1";
                case "vp09":return "VP9";
                case "dvhe":case "dvh1":return "Dolby Vision";
                case "mp4v":return "MPEG-4";
                case "encv":return "加密视频";
                default:return "未知编码";
            }
        }
        void Timing(Track t,Box media,Box table){
            Box mdhd=Find(media,"mdhd"),sizes=Find(table,"stsz");
            if(mdhd.Length<20)return;
            bool v1=Read(mdhd,0,1)[0]==1;
            byte[] timing=Read(mdhd,v1?20:12,v1?12:8);
            uint timescale=U32(timing,0);
            ulong duration=v1?U64(timing,4):U32(timing,4);
            if(timescale==0 || duration==0 || duration==(v1?ulong.MaxValue:uint.MaxValue))return;
            double seconds=duration/(double)timescale;
            if(seconds<.001 || seconds>8640000)return;
            t.seconds=Math.Round(seconds,3);
            if(sizes.Length<12)return;
            byte[] state=Read(sizes,4,8);
            uint constant=U32(state,0),samples=U32(state,4);
            if(samples==0||samples/seconds>2000)return;
            if(constant==0 && samples>(sizes.Length-12)/4)return;
            t.fps=Math.Round(samples/seconds,3);
            ulong total=(ulong)samples*constant;
            if(constant==0){
                // Limit the exact sum to 16 MiB of sample sizes (over 18 h at 60 fps).
                if(samples>4194304)return;
                for(int first=0;first<samples;first+=16384){
                    int count=(int)Math.Min(16384L,samples-first);
                    byte[] entries=Read(sizes,12+4L*first,4*count);
                    for(int k=0;k<entries.Length;k+=4)total+=U32(entries,k);
                }
            }
            if(total>0 && total<=(ulong)file.Length)t.videoMbps=Math.Round(total*8.0/seconds/1000000.0,2);
        }
        Track Inspect(Box trak){
            Box media=Find(trak,"mdia"),handler=Find(media,"hdlr");
            if(handler.Length<12||Tag(Read(handler,8,4),0)!="vide")return null;
            Box table=Find(Find(media,"minf"),"stbl");
            Box desc=Find(table,"stsd");
            if(desc.Length<16 || U32(Read(desc,4,4),0)==0)return null;
            foreach(Box entry in Children(desc,8)){
                if(entry.Length<78||entry.Type=="jpeg"||entry.Type=="png ")continue;
                byte[] dimensions=Read(entry,24,4);
                var t=new Track{width=U16(dimensions,0),height=U16(dimensions,2),codec=Codec(entry.Type),
                    megabytes=Math.Round(file.Length/1000000.0,2)};
                if(t.width<16||t.height<16)continue;
                try{
                    foreach(Box child in Children(entry,78)){
                        if(child.Type!="colr"||child.Length<10)continue;
                        byte[] color=Read(child,0,10);
                        string kind=Tag(color,0);
                        if(kind!="nclx"&&kind!="nclc")continue;
                        int curve=U16(color,6);
                        if(curve==13)t.transfer="sRGB";
                        if(curve==16)t.transfer="PQ";
                        if(curve==18)t.transfer="HLG";
                        if(curve==1)t.transfer="BT.709";
                        break;
                    }
                }catch(InvalidDataException){}
                try{Timing(t,media,table);}catch(InvalidDataException){}
                return t;
            }
            return null;
        }
        Track Inspect(){
            var root=new Box{Data=0,End=file.Length};
            if(Find(root,"ftyp").Length<4)return null;
            var movie=Find(root,"moov");
            Track best=null;
            foreach(Box item in Children(movie)){
                if(item.Type!="trak")continue;
                var t=Inspect(item);
                if(t!=null && (best==null || (long)t.width*t.height>(long)best.width*best.height))best=t;
            }
            return best;
        }
        public static Track Describe(string path){
            try{
                using(var file=new FileStream(path,FileMode.Open,FileAccess.Read,FileShare.Read,16384,FileOptions.RandomAccess))
                    return new Mp4Info(file).Inspect();
            }catch(IOException){return null;}
            catch(InvalidDataException){return null;}
            catch(UnauthorizedAccessException){return null;}
        }
    }
}
