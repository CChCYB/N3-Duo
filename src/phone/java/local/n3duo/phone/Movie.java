package local.n3duo.phone;

import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.*;

/** Serve only the explicitly chosen, seekable MP4 to one IP. Nothing is copied to disk. */
final class Movie {
    private static final int MAX=4;
    private final CastService owner;
    private final Lan lan;
    private final InetAddress target;
    private final Uri uri;
    private final String name,location;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final String path="/"+UUID.randomUUID()+"/video.mp4";
    private final Set<Socket> readers=Collections.synchronizedSet(new HashSet<>());
    private final AtomicLong bytes=new AtomicLong();
    private volatile boolean closed;
    private volatile ServerSocket listening;
    private volatile Renderer device;
    private volatile String url;
    private Thread broker;
    private long size;
    Movie(CastService c,Lan network,InetAddress ip,String desc,String label,Uri src){
        owner=c;lan=network;target=ip;location=desc;name=label;uri=src;
    }
    void start(){broker=new Thread(this::run,"N3 Movie");broker.start();}
    private void status(String s,String desc){main.post(()->{if(!closed)owner.update(s,desc);});}
    private void finish(String why){main.post(()->{if(!closed)owner.end(why);});}
    private AssetFileDescriptor open()throws IOException{
        return uri==null ? owner.getAssets().openFd("motion.mp4") : owner.getContentResolver().openAssetFileDescriptor(uri,"r");
    }
    private void run(){
        try {
            if(uri!=null && !"content".equals(uri.getScheme())){finish("请重新选择本地 MP4 视频");return;}
            try(AssetFileDescriptor item=open()){
                if(item==null || (size=item.getLength())<12){finish("请选择能读取长度的本地 MP4 视频");return;}
                try(DataInputStream in=new DataInputStream(item.createInputStream())){
                    in.readInt();
                    if(in.readInt()!=0x66747970){finish("仅支持标准 MP4 视频，请重新选择");return;}
                }
            }
            device=Renderer.verify(lan,target,location);
            if(!name.equals(device.name)){finish("设备名已改变，请重新选择投影仪");return;}
            if(closed)return;
            try(ServerSocket server=new ServerSocket(0,5,lan.source)){
                listening=server;
                if(closed)return;
                url="http://"+lan.source.getHostAddress()+":"+server.getLocalPort()+path;
                Thread incoming=new Thread(()->accept(server),"N3 File Server");incoming.start();
                if(closed)return;
                device.play(url);
                long t=SystemClock.elapsedRealtime();boolean played=false;
                int misses=0,stops=0;
                while(!closed){
                    Thread.sleep(2000);
                    if(closed)return;
                    long seconds=(SystemClock.elapsedRealtime()-t)/1000;
                    if(bytes.get()>0)status("正在投视频",name+"\n已传输 "+String.format(Locale.CHINA,"%.1f MB",bytes.get()/1000000.0)+"  ·  原文件");
                    else if(seconds>25){finish("投影端未读取视频，请确认已打开坚果投屏");return;}
                    else status("等待投影端读取",name);
                    {
                        String current=device.current();
                        if(!current.isEmpty()&&!url.equals(current)){finish("投影内容已切换，已结束分享");return;}
                        try{
                            String state=device.state();
                            if("PLAYING".equals(state))played=true;
                            if("STOPPED".equals(state)||"NO_MEDIA_PRESENT".equals(state))stops++;else stops=0;
                            if(stops>=2 && (played || seconds>12)){finish("视频播放已结束");return;}
                            misses=0;
                        }catch(IOException e){if(++misses>5 && readers.isEmpty()){finish("投影端已断开");return;}}
                    }
                }
            }
        }catch(Exception e){
            if(!closed)finish("原片投送失败，请检查投影连接和文件格式");
        }finally{
            if(device!=null && url!=null){Thread.interrupted();device.stopOwn(url);}
        }
    }
    private void accept(ServerSocket server){
        try{
            while(!closed){
                Socket socket=server.accept();
                if(!socket.getInetAddress().equals(target)||readers.size()>=MAX){socket.close();continue;}
                readers.add(socket);
                if(closed){socket.close();return;}
                new Thread(()->send(socket),"N3 MP4").start();
            }
        }catch(IOException e){if(!closed)finish("视频传输已中断");}
    }
    private static String line(InputStream in)throws IOException{
        StringBuilder b=new StringBuilder();
        while(b.length()<4096){
            int ch=in.read();
            if(ch<0)throw new EOFException();
            if(ch==10)return b.toString();
            if(ch!=13)b.append((char)ch);
        }
        throw new IOException();
    }
    private void send(Socket s){
        try(Socket ignored=s){
            s.setSoTimeout(6000);
            InputStream in=new BufferedInputStream(s.getInputStream());
            OutputStream out=s.getOutputStream();
            String[] req=line(in).split(" ");
            if(req.length!=3 || !path.equals(req[1]) || !("HEAD".equals(req[0])||"GET".equals(req[0])))return;
            String range=null;
            for(int i=0;i<60;i++){
                String row=line(in);
                if(row.isEmpty())break;
                if(i==59)return;
                if(row.regionMatches(true,0,"Range:",0,6))range=row.substring(6).trim();
            }
            long[] r=range(range,size);
            if(r==null){out.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */"+size+"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));return;}
            long left=r[1]-r[0]+1;
            String reply="HTTP/1.1 "+(range==null?"200 OK":"206 Partial Content")+"\r\nContent-Type: video/mp4\r\nAccept-Ranges: bytes\r\nContent-Length: "+left+
                (range==null?"":"\r\nContent-Range: bytes "+r[0]+"-"+r[1]+"/"+size)+
                "\r\ntransferMode.dlna.org: Streaming\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
            out.write(reply.getBytes(StandardCharsets.US_ASCII));if("HEAD".equals(req[0]))return;
            try(AssetFileDescriptor fd=open();
                FileInputStream file=fd.createInputStream()){
                if(fd.getLength()!=size)return;
                file.getChannel().position(fd.getStartOffset()+r[0]);
                byte[] buf=new byte[65536];
                while(!closed&&left>0){
                    int n=file.read(buf,0,(int)Math.min(left,buf.length));
                    if(n<=0)return;
                    out.write(buf,0,n);bytes.addAndGet(n);left-=n;
                }
            }
        }catch(Exception ignored){}finally{readers.remove(s);}
    }
    static long[] range(String header,long size){
        if(header==null)return new long[]{0,size-1};
        Matcher m=Pattern.compile("(?i)bytes=(\\d*)-(\\d*)").matcher(header);
        if(!m.matches())return null;
        try{
            long a=m.group(1).isEmpty()?Math.max(0,size-Long.parseLong(m.group(2))):Long.parseLong(m.group(1));
            long b=m.group(1).isEmpty()||m.group(2).isEmpty()?size-1:Math.min(size-1,Long.parseLong(m.group(2)));
            return a>b||a>=size?null:new long[]{a,b};
        }catch(NumberFormatException e){return null;}
    }
    void close(){
        closed=true;main.removeCallbacksAndMessages(null);
        if(broker!=null)broker.interrupt();
        ServerSocket s=listening;
        try{if(s!=null)s.close();}catch(IOException ignored){}
        synchronized(readers){for(Socket client:readers)try{client.close();}catch(IOException ignored){}}
    }
}
