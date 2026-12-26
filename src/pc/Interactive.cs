using System;
using System.Collections.Generic;
using System.IO;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Threading;

namespace N3Duo {
    internal static partial class Program {
        // Browser to loopback only. The LAN side uses the same authenticated TLS
        // connection as pairing and the existing Android DirectReceiver protocol.
        sealed class Interactive {
            const int MaxPayload=2*1024*1024+13;
            readonly TcpClient client;
            readonly Stream input,output;
            readonly object sending=new object();
            volatile bool closed;
            static int busy;

            Interactive(TcpClient c,Stream read,Stream write){
                client=c;input=read;output=write;
            }
            public static void Open(TcpClient c,Stream read,Stream write,Dictionary<string,string> headers){
                string key=Field(headers,"Sec-WebSocket-Key");
                if(Field(headers,"Origin")!=origin || Field(headers,"Sec-WebSocket-Version")!="13" ||
                   !Field(headers,"Upgrade").Equals("websocket",StringComparison.OrdinalIgnoreCase) ||
                   !Array.Exists(Field(headers,"Connection").Split(','),v=>v.Trim().Equals("upgrade",StringComparison.OrdinalIgnoreCase)) ||
                   headers.ContainsKey("Content-Length") || key.Length!=24 || Convert.FromBase64String(key).Length!=16 ||
                   Interlocked.CompareExchange(ref busy,1,0)!=0){Deny(write);return;}
                try{
                    // RFC 6455 opening handshake. This value does not authenticate the projector.
                    string accept;
                    using(var hash=SHA1.Create()){
                        accept=Convert.ToBase64String(hash.ComputeHash(Encoding.ASCII.GetBytes(key+"258EAFA5-E914-47DA-95CA-C5AB0DC85B11")));
                    }
                    Write(write,"HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Accept: "+accept+"\r\n\r\n");
                    var link=new Interactive(c,read,write);
                    var greeting=new byte[512];
                    int n=link.ReadMessage(greeting,1);
                    if(n<2)return;
                    string result=Signal(Utf8.GetString(greeting,0,n),link);
                    if(!link.closed && result!=null)link.Text(result);
                }finally{Interlocked.Exchange(ref busy,0);}
            }
            void Send(int opcode,byte[] data,int n){
                // Outgoing messages are small feedback records, at most 4096 bytes.
                if(n>65535)throw new InvalidDataException();
                int p=n<126?2:4;
                byte[] packet=new byte[p+n];
                packet[0]=(byte)(128|opcode);
                if(p==2)packet[1]=(byte)n;
                else{packet[1]=126;packet[2]=(byte)(n>>8);packet[3]=(byte)n;}
                Buffer.BlockCopy(data,0,packet,p,n);
                lock(sending){if(!closed)output.Write(packet,0,packet.Length);}
            }
            void Text(string value){var data=Utf8.GetBytes(value);Send(1,data,data.Length);}
            static int ByteFrom(Stream s){
                int b=s.ReadByte();if(b<0)throw new EndOfStreamException();return b;
            }
            static void ReadAll(Stream s,byte[] destination,int offset,int size){
                while(size>0){
                    int n=s.Read(destination,offset,size);if(n<=0)throw new EndOfStreamException();
                    size-=n;offset+=n;
                }
            }
            int ReadMessage(byte[] data,int expected){
                int offset=0;
                byte[] mask=new byte[4];
                for(int parts=0;parts<512;parts++){
                    int a=ByteFrom(input),b=ByteFrom(input),op=a&15;
                    bool final=(a&128)!=0,control=op>=8;
                    if((a&112)!=0 || (b&128)==0)throw new InvalidDataException();
                    long len=b&127;
                    if(control && (!final||len>=126))throw new InvalidDataException();
                    if(len==126)len=(ByteFrom(input)<<8)|ByteFrom(input);
                    else if(len==127){
                        len=0;
                        for(int i=0;i<8;i++){
                            len=(len<<8)|((byte)ByteFrom(input));
                            if(len>MaxPayload)throw new InvalidDataException();
                        }
                    }
                    if(!control && (op!=expected || len>data.Length-offset))throw new InvalidDataException();
                    int size=(int)len;
                    byte[] block=control?new byte[size]:data;
                    int from=control?0:offset;
                    ReadAll(input,mask,0,4);
                    ReadAll(input,block,from,size);
                    for(int i=0;i<size;i++)block[from+i]^=mask[i&3];
                    if(control){
                        if(op==8){Send(8,block,size);return 0;}
                        if(op==9)Send(10,block,size);
                        else if(op!=10)throw new InvalidDataException();
                        continue;
                    }
                    offset+=size;expected=0;
                    if(final)return offset;
                }
                throw new InvalidDataException();
            }
            static int Int32From(byte[] data,int off){
                return (data[off]<<24)|(data[off+1]<<16)|(data[off+2]<<8)|data[off+3];
            }
            static void CheckPacket(byte[] frame,int count,bool meter,bool tagged){
                if(count<13 || Int32From(frame,9)!=count-13)throw new InvalidDataException();
                int n=count-13;
                switch(frame[0]){
                    case 0: if(n==0)return;break;
                    case 7:
                        if(meter && n==0 && Int32From(frame,1)==0 && (Int32From(frame,5)==0 || Int32From(frame,5)==1))return;
                        break;
                    case 1: if(n>20 && n<=65536)return;break;
                    case 10:case 11: if(tagged && n>0 && n<=MaxPayload-13)return;break;
                    case 2:case 3: if(n>0 && n<=MaxPayload-13)return;break;
                    case 4: if(n>=1920 && n<=7680 && n%1920==0)return;break;
                }
                throw new InvalidDataException();
            }
            void Feedback(Stream source){
                var record=new byte[4096];
                while(!closed){
                    ReadAll(source,record,0,8);
                    int hi=Int32From(record,0),lo=Int32From(record,4);
                    if(hi==0 && lo==0){
                        ReadAll(source,record,0,4);
                        int size=Int32From(record,0);
                        if(size<2 || size>record.Length)throw new InvalidDataException();
                        ReadAll(source,record,0,size);
                        // Distinguish receiver statistics from local control messages.
                        Text("{\"stats\":"+Utf8.GetString(record,0,size)+"}");
                    }else if(hi==int.MinValue && lo==0){
                        ReadAll(source,record,8,8);Send(2,record,16);
                    }else Send(2,record,8);
                }
            }
            public void Transfer(TcpClient remote,Stream read,Stream write,int uhd,object caps,bool meter,bool tagged){
                var packet=new byte[MaxPayload];
                client.ReceiveTimeout=12000;remote.ReceiveTimeout=12000;
                remote.SendTimeout=3500;
                var feedback=new Thread(()=>{
                    try{Feedback(read);}catch(Exception){}
                    finally{try{client.Close();}catch{}}
                }){IsBackground=true,Name="N3 interactive feedback"};
                Text(Json(new{ready=true,uhd=uhd,caps=caps,meter=meter,tagged=tagged}));
                feedback.Start();
                try{
                    while(!closed){
                        int n=ReadMessage(packet,2);
                        if(n==0)break;
                        CheckPacket(packet,n,meter,tagged);
                        Interlocked.Exchange(ref last,DateTime.UtcNow.Ticks);
                        write.Write(packet,0,n);
                    }
                }finally{
                    closed=true;
                    try{remote.Close();}catch{}
                    feedback.Join(600);
                }
            }
        }
    }
}
