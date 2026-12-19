package local.n3duo.phone;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.SystemClock;
import android.util.Xml;
import org.xmlpull.v1.XmlPullParser;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/** User-initiated UPnP video push. Only the discovered renderer on this subnet may be selected. */
final class Renderer {
    private static final String AV="urn:schemas-upnp-org:service:AVTransport:";
    private static final String TYPE="urn:schemas-upnp-org:device:MediaRenderer:";
    private static final String SEARCH="M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: "+TYPE+"1\r\n\r\n";
    private static final Pattern LOCATION=Pattern.compile("(?im)^location:[ \\t]*(http://[^\\s]+)");
    final String name,service;
    final URL description,control;
    final InetAddress address;
    private final Lan lan;
    private Renderer(Lan l,InetAddress ip,String n,String type,URL desc,URL command){
        lan=l;address=ip;name=n;service=type;description=desc;control=command;
    }
    private static URL safe(URL url,InetAddress target)throws IOException{
        if(!"http".equals(url.getProtocol()) || !url.getHost().equals(target.getHostAddress()) ||
           url.getUserInfo()!=null || url.getRef()!=null || url.getPort()>65535 || url.getPort()==0 ||
           url.toString().length()>1500 || url.toString().matches("(?s).*[\\s\\\\].*"))throw new IOException("设备地址无效");
        return url;
    }
    static List<Renderer> find(Context c,Lan lan)throws IOException{
        Map<String,InetAddress> endpoints=new LinkedHashMap<>();
        WifiManager wifi=(WifiManager)c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock lock=null;
        try(DatagramSocket s=new DatagramSocket(null)){
            if(wifi!=null)try{lock=wifi.createMulticastLock("N3Duo-Video");lock.acquire();}catch(RuntimeException ignored){}
            lan.network.bindSocket(s);s.bind(new InetSocketAddress(lan.source,0));s.setSoTimeout(380);
            InetAddress multicast=InetAddress.getByAddress(new byte[]{(byte)239,(byte)255,(byte)255,(byte)250});
            byte[] raw=SEARCH.getBytes(StandardCharsets.US_ASCII);
            DatagramPacket ping=new DatagramPacket(raw,raw.length,multicast,1900);
            byte[] buf=new byte[4096];long start=SystemClock.elapsedRealtime();boolean retry=false;
            s.send(ping);
            while(SystemClock.elapsedRealtime()-start<3100 && endpoints.size()<10 && !Thread.currentThread().isInterrupted()){
                if(!retry && SystemClock.elapsedRealtime()-start>950){retry=true;s.send(ping);}
                DatagramPacket p=new DatagramPacket(buf,buf.length);
                try{s.receive(p);}catch(SocketTimeoutException ignored){continue;}
                if(!lan.accepts(p.getAddress()))continue;
                String packet=new String(buf,0,p.getLength(),StandardCharsets.US_ASCII);
                Matcher m=LOCATION.matcher(packet);
                if(!packet.startsWith("HTTP/1.") || !m.find())continue;
                try{URL u=safe(new URL(m.group(1)),p.getAddress());endpoints.put(u.toString(),p.getAddress());}
                catch(IOException ignored){}
            }
        }finally{if(lock!=null && lock.isHeld())lock.release();}
        List<Renderer> result=new ArrayList<>();
        long deadline=SystemClock.elapsedRealtime()+6000;
        for(Map.Entry<String,InetAddress> e:endpoints.entrySet()){
            if(SystemClock.elapsedRealtime()>deadline || Thread.currentThread().isInterrupted())break;
            try{
                Renderer r=verify(lan,e.getValue(),e.getKey());
                if(r.name.matches("(?i)JMGO-N3(?:-[A-Z0-9]+)?"))result.add(0,r);
                else if(r.name.toUpperCase(Locale.US).contains("JMGO") || r.name.contains("坚果"))result.add(r);
            }catch(Exception ignored){}
        }
        return result;
    }
    static Renderer verify(Lan lan,InetAddress address,String location)throws IOException{
        if(!lan.accepts(address))throw new IOException("投影仪不在当前 Wi-Fi 内");
        try{
            URL url=safe(new URL(location),address);
            String xml=exchange(lan,url,null,null);
            XmlPullParser p=parser(xml);String name=null,device=null,service=null,type=null,path=null;
            boolean in=false;
            for(int event=p.getEventType();event!=XmlPullParser.END_DOCUMENT;event=p.next()){
                if(event==XmlPullParser.START_TAG){
                    String k=p.getName();
                    if("friendlyName".equals(k)&&name==null)name=p.nextText().trim();
                    else if("deviceType".equals(k)&&device==null)device=p.nextText().trim();
                    else if("service".equals(k)){in=true;type=path=null;}
                    else if(in && "serviceType".equals(k))type=p.nextText().trim();
                    else if(in && "controlURL".equals(k))path=p.nextText().trim();
                }else if(event==XmlPullParser.END_TAG && "service".equals(p.getName())){
                    in=false;
                    if(type!=null && type.matches(AV+"[0-9]+") && path!=null && !path.isEmpty()){
                        service=type;break;
                    }
                }
            }
            if(name==null || name.isEmpty() || name.length()>80 || device==null || !device.matches(TYPE+"[0-9]+") || service==null)
                throw new IOException("此设备不支持投视频");
            URL command=safe(new URL(url,path),address);
            if(command.getPort()!=url.getPort())throw new IOException("投屏服务地址不一致");
            return new Renderer(lan,address,name,service,url,command);
        }catch(IOException e){throw e;}
        catch(Exception e){throw new IOException("无法识别投影仪的播放服务");}
    }
    private static XmlPullParser parser(String s)throws Exception{
        if(s.contains("<!DOCTYPE")||s.contains("<!ENTITY"))throw new IOException("无法识别设备信息");
        XmlPullParser p=Xml.newPullParser();p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true);
        p.setInput(new StringReader(s));return p;
    }
    private static String value(String s,String field){
        try{
            XmlPullParser p=parser(s);
            for(int e=p.getEventType();e!=XmlPullParser.END_DOCUMENT;e=p.next())
                if(e==XmlPullParser.START_TAG && field.equals(p.getName()))return p.nextText().trim();
        }catch(Exception ignored){}
        return "";
    }
    private static String exchange(Lan lan,URL url,String action,String xml)throws IOException{
        HttpURLConnection h=(HttpURLConnection)lan.network.openConnection(url,Proxy.NO_PROXY);
        try{
            h.setInstanceFollowRedirects(false);h.setUseCaches(false);
            h.setConnectTimeout(2150);h.setReadTimeout(action==null?2700:4400);
            h.setRequestProperty("Connection","close");
            if(action!=null){
                h.setRequestMethod("POST");h.setDoOutput(true);
                h.setRequestProperty("Content-Type","text/xml; charset=\"utf-8\"");
                h.setRequestProperty("SOAPAction","\""+action+"\"");
                byte[] bytes=xml.getBytes(StandardCharsets.UTF_8);h.setFixedLengthStreamingMode(bytes.length);
                try(OutputStream o=h.getOutputStream()){o.write(bytes);}
            }
            int code=h.getResponseCode();
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            try(InputStream in=code>=400?h.getErrorStream():h.getInputStream()){
                int count;byte[] b=new byte[4096];
                while(in!=null && (count=in.read(b))>=0){
                    if(out.size()+count>128*1024)throw new IOException("设备响应超限");
                    out.write(b,0,count);
                }
            }
            String result=out.toString("UTF-8");
            String error=value(result,"errorCode");
            if(code!=200 || !error.isEmpty())throw new IOException("播放请求未通过 "+(error.matches("[0-9]{3}")?error:code));
            return result;
        }finally{h.disconnect();}
    }
    private static String esc(String s){return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;");}
    private String soap(String op,String args)throws IOException{
        String xml="<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:"+op+" xmlns:u=\""+service+"\"><InstanceID>0</InstanceID>"+args+"</u:"+op+"></s:Body></s:Envelope>";
        return exchange(lan,control,service+"#"+op,xml);
    }
    void play(String url)throws IOException{
        String info="<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"1\" parentID=\"0\" restricted=\"1\"><dc:title>N3 Duo</dc:title><upnp:class>object.item.videoItem</upnp:class><res protocolInfo=\"http-get:*:video/mp4:*\">"+esc(url)+"</res></item></DIDL-Lite>";
        String start="<CurrentURI>"+esc(url)+"</CurrentURI><CurrentURIMetaData>";
        try{soap("SetAVTransportURI",start+esc(info)+"</CurrentURIMetaData>");}
        catch(IOException e){
            if(!String.valueOf(e.getMessage()).matches(".* (402|714)$"))throw e;
            soap("SetAVTransportURI",start+"</CurrentURIMetaData>");
        }
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        try{soap("Play","<Speed>1</Speed>");}
        catch(IOException e){
            if(!String.valueOf(e.getMessage()).endsWith(" 701") || !url.equals(current()) || !"PLAYING".equals(state()))throw e;
        }
    }
    String current(){
        for(String[] q:new String[][]{{"GetMediaInfo","CurrentURI"},{"GetPositionInfo","TrackURI"}})
            try{
                String v=value(soap(q[0],""),q[1]);
                if(!v.isEmpty()&&!"NOT_IMPLEMENTED".equals(v))return v;
            }catch(IOException ignored){}
        return "";
    }
    String state()throws IOException{return value(soap("GetTransportInfo",""),"CurrentTransportState");}
    void stopOwn(String url){
        if(url.equals(current()))try{soap("Stop","");}catch(IOException ignored){}
    }
}
