using System;
using System.Net;
using System.Net.Sockets;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Xml;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Windows.Forms;

namespace N3Duo {
    internal static partial class Program {
        // DLNA is separate from the authenticated WebRTC receiver. Only the exact
        // Windows-registered N3 may be given a media URL, and only on user action.
        sealed class DisplayError:Exception {public DisplayError(string message):base(message){}}
        sealed class Renderer {
            public IPAddress Remote,Local;
            public string Name,DeviceId;
            string Service;
            Uri Control;
            static string Node(XmlNode x,string name) {
                XmlNode n=x.SelectSingleNode(".//*[local-name()='"+name+"']");
                return n==null?"":n.InnerText.Trim();
            }
            static bool MediaUri(Uri u) {
                return u.Scheme=="http" && u.UserInfo.Length==0 && u.Fragment.Length==0 && u.Port>0;
            }
            public static Renderer Find(){
                Uri u;
                var r=new Renderer();
                string registeredName;
                if(!Uri.TryCreate(Discover(true,out registeredName),UriKind.Absolute,out u) || !MediaUri(u) || !Reachable(u.Host,out r.Remote,out r.Local))
                    throw new DisplayError("未找到已登记的坚果 N3。请在同一局域网打开坚果投屏，或切换直连模式。");
                var xml=r.Exchange(u,null,null);
                r.Name=Node(xml,"friendlyName");
                r.DeviceId=Node(xml,"UDN");
                if(!string.Equals(r.Name,registeredName,StringComparison.OrdinalIgnoreCase) || !Regex.IsMatch(Node(xml,"deviceType"),@"^urn:schemas-upnp-org:device:MediaRenderer:[0-9]+$") ||
                    !Regex.IsMatch(r.DeviceId,@"^uuid:[A-Za-z0-9-]+$"))
                    throw new DisplayError("设备与电脑登记的 N3 不符，已取消。");
                foreach(XmlNode item in xml.SelectNodes("//*[local-name()='service']")){
                    string type=Node(item,"serviceType"),path=Node(item,"controlURL");
                    if(!Regex.IsMatch(type,@"^urn:schemas-upnp-org:service:AVTransport:[0-9]+$") || path=="")continue;
                    if(!Uri.TryCreate(u,path,out r.Control) || !MediaUri(r.Control) || r.Control.Host!=u.Host || r.Control.Port!=u.Port)
                        throw new DisplayError("投影播放服务地址无效。");
                    r.Service=type;return r;
                }
                throw new DisplayError("投影没有提供系统视频播放服务，请打开坚果投屏。");
            }
            XmlDocument Exchange(Uri url,string action,string body){
                var request=(HttpWebRequest)WebRequest.Create(url);
                request.Proxy=null; request.AllowAutoRedirect=false;request.KeepAlive=false;
                request.Timeout=action==null?3500:5200;request.ReadWriteTimeout=request.Timeout;
                request.ServicePoint.Expect100Continue=false;
                request.ServicePoint.BindIPEndPointDelegate=(sp,endpoint,retry)=>retry==0?new IPEndPoint(Local,0):null;
                if(body!=null){
                    byte[] bytes=Utf8.GetBytes(body);
                    request.Method="POST";request.ContentType="text/xml; charset=\"utf-8\"";
                    request.Headers.Add("SOAPAction","\""+Service+"#"+action+"\"");
                    request.ContentLength=bytes.Length;
                    using(var output=request.GetRequestStream())output.Write(bytes,0,bytes.Length);
                }
                HttpWebResponse response;
                try{response=(HttpWebResponse)request.GetResponse();}
                catch(WebException ex){response=ex.Response as HttpWebResponse;if(response==null)throw;}
                using(response)using(var input=response.GetResponseStream())
                using(var reader=XmlReader.Create(input,new XmlReaderSettings{
                    XmlResolver=null,DtdProcessing=DtdProcessing.Prohibit,MaxCharactersInDocument=131072,IgnoreComments=true})){
                    XmlDocument doc=new XmlDocument();doc.XmlResolver=null;doc.Load(reader);
                    string code=Node(doc,"errorCode");
                    if(response.StatusCode!=HttpStatusCode.OK || code.Length>0 || doc.SelectSingleNode("//*[local-name()='Fault']")!=null)
                        throw new DisplayError("N3 拒绝了播放请求 "+(Regex.IsMatch(code,"^[0-9]{3}$")?code:((int)response.StatusCode).ToString()));
                    return doc;
                }
            }
            XmlDocument Soap(string action,string args=""){
                string xml="<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:"+action+" xmlns:u=\""+Service+"\"><InstanceID>0</InstanceID>"+args+"</u:"+action+"></s:Body></s:Envelope>";
                return Exchange(Control,action,xml);
            }
            static string Escape(string s){return System.Security.SecurityElement.Escape(s);}
            public void Play(string uri,bool live,Func<bool> running){
                string meta="<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"1\" parentID=\"0\" restricted=\"1\"><dc:title>N3 Duo</dc:title><upnp:class>object.item.videoItem</upnp:class><res protocolInfo=\"http-get:*:"+(live?"video/m3u8":"video/mp4")+":*\">"+Escape(uri)+"</res></item></DIDL-Lite>";
                string prefix="<CurrentURI>"+Escape(uri)+"</CurrentURI><CurrentURIMetaData>";
                try{Soap("SetAVTransportURI",prefix+Escape(meta)+"</CurrentURIMetaData>");}
                catch(DisplayError ex){
                    if(!ex.Message.EndsWith(" 402") && !ex.Message.EndsWith(" 714"))throw;
                    if(!running())return;
                    Soap("SetAVTransportURI",prefix+"</CurrentURIMetaData>");
                }
                if(!running())return;
                try{Soap("Play","<Speed>1</Speed>");}
                catch(DisplayError ex){
                    if(!ex.Message.EndsWith(" 701") || Current()!=uri || State()!="PLAYING")throw;
                }
            }
            public string Current(){
                foreach(string[] q in new[]{new[]{"GetMediaInfo","CurrentURI"},new[]{"GetPositionInfo","TrackURI"}})
                    try{string addr=Node(Soap(q[0]),q[1]);if(addr!="" && addr!="NOT_IMPLEMENTED")return addr;}catch{}
                return "";
            }
            public string State(){return Node(Soap("GetTransportInfo"),"CurrentTransportState");}
            public void StopOwn(string uri){
                try{if(Current()==uri)Soap("Stop");}catch{}
            }
        }
        sealed class Segment {
            public int Index;
            public byte[] Data;
            public double Time;
        }
        sealed class VideoSession {
            public readonly string Id=Guid.NewGuid().ToString("N");
            public readonly Renderer Renderer;
            readonly string prefix="/"+Guid.NewGuid().ToString("N")+"/";
            public readonly string Url,Mode;
            public readonly bool Live;
            readonly string file;
            readonly byte[] demo;
            readonly long fileSize;
            readonly TcpListener socket;
            readonly object gate=new object(),control=new object();
            readonly List<TcpClient> readers=new List<TcpClient>();
            readonly List<Segment> segments=new List<Segment>();
            public volatile bool Closed,Started;
            volatile string playback="WAITING";
            int index,requested,checks;
            long transferred,lastGet,startedAt;
            public long Pulse=DateTime.UtcNow.Ticks;
            public VideoSession(Renderer r,string mode,string path){
                Renderer=r;Mode=mode;file=path;Live=mode=="live";
                if(mode=="sample"||mode=="detail"){demo=Asset(mode=="sample"?"motion.mp4":"detail.mp4");fileSize=demo.Length;}
                if(mode=="file")using(var src=File.OpenRead(file)){
                    fileSize=src.Length;byte[] intro=new byte[12];
                    if(src.Read(intro,0,12)!=12 || Encoding.ASCII.GetString(intro,4,4)!="ftyp")throw new DisplayError("请选择本机可读的标准 MP4 视频。");
                }
                socket=new TcpListener(r.Local,0);socket.Start(6);
                Url="http://"+r.Local+":"+((IPEndPoint)socket.LocalEndpoint).Port+prefix+(Live?"index.m3u8":"video.mp4");
                new Thread(Accept){IsBackground=true,Name="N3 Media"}.Start();
            }
            public void Add(int n,int duration,byte[] data){
                lock(gate){
                    if(!Live || Closed || n!=index || data.Length<376 || data.Length%188!=0 || data[0]!=0x47 || duration<250 || duration>2600)
                        throw new DisplayError("直播片段不完整，请重试。");
                    segments.Add(new Segment{Index=index++,Data=data,Time=duration/1000.0});
                    if(segments.Count>12)segments.RemoveAt(0);
                }
            }
            public void Start(){
                lock(control){
                    if(Closed || Started || (Live&&index<3))throw new DisplayError("投屏尚未就绪，请稍候。");
                    Started=true;startedAt=DateTime.UtcNow.Ticks;
                    Renderer.Play(Url,Live,()=>!Closed);
                    if(!Closed)new Thread(Check){IsBackground=true,Name="N3 Status"}.Start();
                }
            }
            void Check(){
                int stopped=0;
                while(!Closed){
                    Thread.Sleep(3200);if(Closed)break;
                    try{
                        string uri=Renderer.Current();
                        if(Closed)break;
                        if(uri!="" && uri!=Url){playback="CHANGED";break;}
                        string state=Renderer.State();
                        if(state=="PLAYING"||state=="PAUSED_PLAYBACK")playback=state;
                        if(state=="STOPPED"||state=="NO_MEDIA_PRESENT")stopped++;else stopped=0;
                        if(stopped>=2 && (playback=="PLAYING" || ++checks>2)){playback="ENDED";break;}
                    }catch{}
                }
            }
            public object Stats(){
                long now=DateTime.UtcNow.Ticks,t=Interlocked.Read(ref lastGet);
                return new {ok=true,bytes=Interlocked.Read(ref transferred),fetched=requested,segments=index,state=playback,
                    seconds=Started?(now-Interlocked.Read(ref startedAt))/10000000:0,
                    idle=t==0?-1:(now-t)/10000000};
            }
            void Accept(){
                while(!Closed){
                    TcpClient c;
                    try{c=socket.AcceptTcpClient();}catch{break;}
                    lock(gate){
                        if(Closed || !((IPEndPoint)c.Client.RemoteEndPoint).Address.Equals(Renderer.Remote) || readers.Count>=6){
                            c.Close();continue;
                        }
                        readers.Add(c);
                    }
                    ThreadPool.QueueUserWorkItem(_=>ServeFile(c));
                }
            }
            byte[] Playlist(){
                int first=Math.Max(0,segments.Count-6);
                var sb=new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-INDEPENDENT-SEGMENTS\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:");
                sb.Append(segments[first].Index).Append('\n');
                for(int i=first;i<segments.Count;i++){
                    var s=segments[i];
                    sb.Append("#EXTINF:").Append(s.Time.ToString("0.000",CultureInfo.InvariantCulture)).Append(",\npart").Append(s.Index).Append(".ts\n");
                }
                return Utf8.GetBytes(sb.ToString());
            }
            static bool Range(string header,long size,out long a,out long b){
                a=0;b=size-1;if(string.IsNullOrEmpty(header))return true;
                var m=Regex.Match(header,@"^bytes=(\d*)-(\d*)$",RegexOptions.IgnoreCase);
                if(!m.Success)return false;
                long n;
                if(m.Groups[1].Length==0){
                    if(!long.TryParse(m.Groups[2].Value,out n)||n==0)return false;
                    a=Math.Max(0,size-n);
                }else{
                    if(!long.TryParse(m.Groups[1].Value,out a))return false;
                    if(m.Groups[2].Length!=0){
                        if(!long.TryParse(m.Groups[2].Value,out n))return false;
                        b=Math.Min(n,b);
                    }
                }
                return a<=b && a<size;
            }
            void ServeFile(TcpClient client){
                try{
                    using(client){
                        client.NoDelay=true;client.SendTimeout=11000;client.ReceiveTimeout=5000;
                        using(var stream=client.GetStream())
                        using(var input=new BufferedStream(stream,4096)){
                            var line=Line(input,1024).Split(' ');
                            if(line.Length!=3 || !line[1].StartsWith(prefix,StringComparison.Ordinal) || (line[0]!="GET"&&line[0]!="HEAD")){Deny(stream);return;}
                            string range="";
                            for(int k=0;k<50;k++){
                                string h=Line(input,4096);if(h=="")break;
                                if(h.StartsWith("Range:",StringComparison.OrdinalIgnoreCase))range=h.Substring(6).Trim();
                                if(k==49)return;
                            }
                            string path=line[1].Substring(prefix.Length),mime="video/mp4";
                            bool dataFile=true;byte[] data=demo;
                            if(Live){
                                lock(gate){
                                    if(path=="index.m3u8" && segments.Count>0){
                                        data=Playlist();mime="application/vnd.apple.mpegurl";dataFile=false;
                                    }else{
                                        foreach(var p in segments)if(path=="part"+p.Index+".ts"){data=p.Data;break;}
                                        mime="video/MP2T";
                                    }
                                }
                                if(data==null){Deny(stream);return;}
                            }else if(path!="video.mp4"){Deny(stream);return;}
                            long size=data==null?fileSize:data.Length,a,b;
                            if(!Range(range,size,out a,out b)){
                                Write(stream,"HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\nContent-Range: bytes */"+size+"\r\nConnection: close\r\n\r\n");return;
                            }
                            long remain=b-a+1;
                            Write(stream,"HTTP/1.1 "+(range==""?"200 OK":"206 Partial Content")+"\r\nContent-Type: "+mime+"\r\nContent-Length: "+remain+
                                (range==""?"":"\r\nContent-Range: bytes "+a+"-"+b+"/"+size)+
                                "\r\nCache-Control: no-store\r\nAccept-Ranges: bytes\r\ntransferMode.dlna.org: Streaming\r\nConnection: close\r\n\r\n");
                            if(line[0]=="HEAD")return;
                            if(dataFile)Interlocked.Increment(ref requested);
                            using(Stream src=data==null?(Stream)File.OpenRead(file):new MemoryStream(data,false)){
                                if(src.Length!=size)return;
                                src.Position=a;byte[] buf=new byte[65536];
                                while(!Closed && remain>0){
                                    int n=src.Read(buf,0,(int)Math.Min(remain,buf.Length));if(n==0)break;
                                    stream.Write(buf,0,n);remain-=n;
                                    if(dataFile){Interlocked.Add(ref transferred,n);Interlocked.Exchange(ref lastGet,DateTime.UtcNow.Ticks);}
                                }
                            }
                        }
                    }
                }catch{}finally{lock(gate)readers.Remove(client);}
            }
            public void Close(){
                lock(gate){
                    if(Closed)return;Closed=true;
                    socket.Stop();
                    foreach(var c in readers)try{c.Close();}catch{}
                    segments.Clear();
                }
                if(Started)ThreadPool.QueueUserWorkItem(_=>{lock(control)Renderer.StopOwn(Url);});
            }
        }
        static readonly object videoLock=new object();
        static VideoSession movie;
        static Renderer selected;
        static string choiceToken,choicePath;
        static string ChooseMovie(){
            string path="";
#if LOCAL_TEST
            // The isolated test build never opens a picker or reads a desktop file.
            path=Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"fixture.mp4");
            if(!File.Exists(path))return Failure("本机测试片未准备好。");
#else
            var thread=new Thread(()=>{
                try{
                    using(var dlg=new OpenFileDialog{Title="选择要投放到 N3 的本地 MP4",Filter="MP4 视频|*.mp4",CheckFileExists=true,RestoreDirectory=true,Multiselect=false}){
                        if(dlg.ShowDialog()==DialogResult.OK)path=dlg.FileName;
                    }
                }catch{}
            });
            thread.SetApartmentState(ApartmentState.STA);thread.Start();thread.Join();
            if(path=="")return Failure("未选择视频。");
#endif
            if(!path.EndsWith(".mp4",StringComparison.OrdinalIgnoreCase) || new Uri(path).IsUnc)return Failure("请选择电脑本地 MP4 文件。");
            var track=Mp4Info.Describe(path);
            lock(videoLock){
                choicePath=path;choiceToken=Guid.NewGuid().ToString("N");
                return Json(new{ok=true,token=choiceToken,title=Path.GetFileName(path),track=track});
            }
        }
        static string VideoCommand(string route,byte[] raw){
            try{
                if(route=="video-find"){
                    var r=Renderer.Find();
                    lock(videoLock)selected=r;
                    return Json(new{ok=true,ip=r.Remote.ToString(),name=r.Name});
                }
                if(route=="video-choose")return ChooseMovie();
                if(route=="video-begin"){
                    var data=Parse(Utf8.GetString(raw));
                    string mode=Field(data,"mode"),path=null;
                    if(mode!="live"&&mode!="file"&&mode!="sample"&&mode!="detail")return Failure("播放类型无效。");
                    Renderer device;
                    lock(videoLock){
                        device=selected;
                        if(device==null||device.Remote.ToString()!=Field(data,"ip"))return Failure("请先识别 N3。");
                        if(mode=="file"){
                            if(string.IsNullOrEmpty(choicePath)||choiceToken!=Field(data,"token"))return Failure("请重新选择文件。");
                            path=choicePath;
                        }
                    }
                    // Re-check the registered renderer just before opening the media listener.
                    var fresh=Renderer.Find();
                    if(!fresh.Remote.Equals(device.Remote) || fresh.Name!=device.Name || fresh.DeviceId!=device.DeviceId)
                        return Failure("投影设备或地址已变化，请重新识别。");
                    lock(videoLock){
                        if(movie!=null)return Failure("请先停止当前视频。");
                        movie=new VideoSession(fresh,mode,path);
                        return Json(new{ok=true,id=movie.Id});
                    }
                }
                var parts=route.Split('/');
                VideoSession session;
                lock(videoLock){
                    session=movie;
                    if(parts.Length<2 || session==null || session.Closed || parts[1]!=session.Id)return Failure("这次投屏已结束。");
                    Interlocked.Exchange(ref session.Pulse,DateTime.UtcNow.Ticks);
                }
                switch(parts[0]){
                    case "video-chunk":
                        int index,len;
                        if(parts.Length!=4 || !int.TryParse(parts[2],out index)||!int.TryParse(parts[3],out len))return Failure("片段编号有误。");
                        session.Add(index,len,raw);break;
                    case "video-play":session.Start();break;
                    case "video-status":return Json(session.Stats());
                    case "video-stop":lock(videoLock){if(movie==session)CloseVideo();}break;
                    default:return Failure("此操作不可用。");
                }
                return Json(new{ok=true});
            }catch(DisplayError ex){return Failure(ex.Message);}
            catch(SocketException){return Failure("无法打开电脑的本地视频服务，请检查网络连接。");}
            catch(IOException){return Failure("读取失败，请检查本地视频或 N3 的网络连接。");}
            catch(Exception){return Failure("无法连接 N3 的系统播放器，请打开坚果投屏后重新识别。");}
        }
        static void CloseVideo(){
            lock(videoLock){if(movie!=null){movie.Close();movie=null;}}
        }
        static void ExpireVideo(){
            lock(videoLock){
                if(movie!=null&&DateTime.UtcNow.Ticks-Interlocked.Read(ref movie.Pulse)>TimeSpan.FromSeconds(movie.Live?22:105).Ticks)CloseVideo();
            }
        }
    }
}
