using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Security;
using System.Net.Sockets;
using System.Reflection;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Web.Script.Serialization;
using System.Windows.Forms;

[assembly: AssemblyTitle("映页 · N3 Duo")]
[assembly: AssemblyProduct("N3 Duo")]
[assembly: AssemblyVersion("1.6.0.0")]
[assembly: AssemblyFileVersion("1.6.0.0")]

namespace N3Duo {
    internal static partial class Program {
        const int Limit=96*1024, Port=49916;
        static readonly UTF8Encoding Utf8=new UTF8Encoding(false,true);
        static readonly string PathKey="/"+Guid.NewGuid().ToString("N")+"/";
        static string host,origin;
        static TcpListener listener;
        static long last;
        static int active;
        static bool Reachable(string input,out IPAddress remote,out IPAddress local) {
            local=null;
            if(!IPAddress.TryParse(input,out remote) || remote.AddressFamily!=AddressFamily.InterNetwork ||
               remote.ToString()!=input) return false;
#if LOCAL_TEST
            local=IPAddress.Loopback; return IPAddress.IsLoopback(remote);
#else
            var r=remote.GetAddressBytes();
            if(!(r[0]==10 || (r[0]==192 && r[1]==168) || (r[0]==172 && r[1]>=16 && r[1]<32)))return false;
            int best=-1;
            foreach(var nic in NetworkInterface.GetAllNetworkInterfaces()) {
                if(nic.OperationalStatus!=OperationalStatus.Up ||
                    nic.NetworkInterfaceType==NetworkInterfaceType.Loopback ||
                    nic.NetworkInterfaceType==NetworkInterfaceType.Tunnel)continue;
                foreach(var u in nic.GetIPProperties().UnicastAddresses) {
                    if(u.Address.AddressFamily!=AddressFamily.InterNetwork || u.IPv4Mask==null)continue;
                    if(u.Address.Equals(remote))return false;
                    byte[] a=u.Address.GetAddressBytes(), m=u.IPv4Mask.GetAddressBytes();
                    bool match=true,broadcast=true,network=true;int score=0;
                    for(int i=0;i<4;i++) {
                        if(((a[i]^r[i]) & m[i])!=0) match=false;
                        if((r[i]|m[i])!=255)broadcast=false;
                        if((r[i]&m[i])!=r[i])network=false;
                        for(int k=m[i];k>0;k>>=1)score+=k&1;
                    }
                    if(match && !network && !broadcast && score>=8 && score>best){best=score;local=u.Address;}
                }
            }
            return local!=null;
#endif
        }
        // Only unique, locally registered N3 endpoints may be selected.
        static string PickRegistered(string data,bool location,out string name) {
            name="";
            string selected="";
            foreach(string row in data.Split('\n')) {
                int sep=row.IndexOf('|');
                if(sep<=0)continue;
                string label=row.Substring(0,sep).Trim();
                if(!Regex.IsMatch(label,@"\AJMGO-N3(?:-[A-Z0-9]+)?\z",RegexOptions.IgnoreCase|RegexOptions.CultureInvariant))continue;
                Uri u; IPAddress remote,local;
                if(!Uri.TryCreate(row.Substring(sep+1).Trim(),UriKind.Absolute,out u) ||
                    u.Scheme!="http" || u.UserInfo.Length!=0 || u.Fragment.Length!=0 ||
                    u.Port<=0 || !Reachable(u.Host,out remote,out local))continue;
                string target=location?u.AbsoluteUri:remote.ToString();
                if(selected!="" && (selected!=target || name!=label)){
                    name="";
                    if(location)throw new DisplayError("检测到多个 N3 地址，请只保留目标投影的投屏服务，或在直连模式手动输入地址。");
                    return "";
                }
                selected=target;name=label;
            }
            return selected;
        }
        static string Discover(){string name;return Discover(false,out name);}
        static string Discover(bool location,out string name) {
            name="";
#if LOCAL_TEST
            if(!location)return "127.0.0.1";
            return PickRegistered((Environment.GetEnvironmentVariable("N3_TEST_NAME")??"JMGO-N3-TEST")+"|"+
                (Environment.GetEnvironmentVariable("N3_TEST_DESC")??""),true,out name);
#else
            // Read Windows registration data without probing the LAN.
            const string script="$ErrorActionPreference='SilentlyContinue';Get-PnpDevice -PresentOnly | Where-Object { $_.FriendlyName -like 'JMGO-N3*' } | ForEach-Object { $n=$_.FriendlyName; (Get-PnpDeviceProperty -InstanceId $_.InstanceId -KeyName DEVPKEY_Device_LocationInfo).Data | ForEach-Object { if($_){ $n + '|' + $_ } } }";
            try {
                var psi=new ProcessStartInfo(Path.Combine(Environment.SystemDirectory,@"WindowsPowerShell\v1.0\powershell.exe"),
                    "-NonInteractive -NoLogo -NoProfile -Command \""+script+"\"") {
                    UseShellExecute=false,CreateNoWindow=true,RedirectStandardOutput=true,RedirectStandardError=true
                };
                using(var p=Process.Start(psi)){
                    var output=p.StandardOutput.ReadToEndAsync();
                    if(!p.WaitForExit(5500)){try{p.Kill();}catch{} return "";}
                    if(p.ExitCode==0 && output.Wait(1000))return PickRegistered(output.Result,location,out name);
                }
            }catch(DisplayError){throw;}catch{}
            return "";
#endif
        }
        static string Line(Stream stream,int limit) {
            using(var buffer=new MemoryStream()){
                while(buffer.Length<limit){
                    int c=stream.ReadByte();if(c<0)throw new EndOfStreamException();
                    if(c==10)return Utf8.GetString(buffer.ToArray()).TrimEnd('\r');
                    buffer.WriteByte((byte)c);
                }
            }
            throw new InvalidDataException();
        }
        static void Write(Stream s,string data){byte[] raw=Utf8.GetBytes(data);s.Write(raw,0,raw.Length);s.Flush();}
        static Dictionary<string,string> Parse(string s) {return new JavaScriptSerializer().Deserialize<Dictionary<string,string>>(s);}
        static string Json(object o){return new JavaScriptSerializer().Serialize(o);}
        static string Field(Dictionary<string,string> d,string key){string value;return d!=null && d.TryGetValue(key,out value)?value??"":"";}
        static int Rate(Dictionary<string,string> data,string key){
            int rate;
            return int.TryParse(Field(data,key),out rate) && rate>=24 && rate<=240?rate:0;
        }
        static string Failure(string why) {return Json(new{ok=false,message=why});}
        static string Signal(string body,Interactive interactive=null) {
            var data=Parse(body);
            string code=Field(data,"code"),ip=Field(data,"ip"),sdp=Field(data,"sdp");
            int uhd=Field(data,"uhd")=="60"?60:Field(data,"uhd")=="30"?30:0;
            IPAddress remote,local;
            if(!Reachable(ip,out remote,out local))return Failure("投影地址必须是同一局域网里的 IPv4 地址，请核对投影上的数字。");
            if(!Regex.IsMatch(code,@"\A[0-9]{8}\z"))return Failure("请输入投影上显示的 8 位配对码。");
            if(interactive==null && (!sdp.StartsWith("v=0\r\n") || !sdp.Contains("m=video ") || sdp.Length>70000))return Failure("无法读取视频，请重新选择画面。");
            bool different=false;
            try {
                using(var socket=new TcpClient(new IPEndPoint(local,0))) {
                    var connecting=socket.BeginConnect(remote,Port,null,null);
                    using(var wait=connecting.AsyncWaitHandle) {
                        if(!wait.WaitOne(4000))return Failure("投影没有回应。请确认接收端已打开，地址正确，两台设备接在同一网络。");
                        socket.EndConnect(connecting);
                    }
                    socket.NoDelay=true; socket.ReceiveTimeout=14500; socket.SendTimeout=5500;
                    using(var ssl=new SslStream(socket.GetStream(),false,(sender,cert,chain,errors)=>{
                        if(cert==null)return false;
                        using(var sha=SHA256.Create()){
                            byte[] h=sha.ComputeHash(cert.GetRawCertData());
                            different=(((h[0]<<8)|h[1])%10000).ToString("D4")!=code.Substring(0,4);
                            return !different;
                        }
                    })) {
                        ssl.AuthenticateAsClient("n3duo.lan",null,SslProtocols.Tls12,false);
                        using(var reader=new BufferedStream(ssl,4096)){
                            Write(ssl,Json(new{app="n3duo-1",pin=code.Substring(4),fast=interactive!=null?1:0,stream=interactive!=null?2:1,speed=interactive!=null?1:0})+"\n");
                            var auth=Parse(Line(reader,1024));
                            switch(Field(auth,"status")){
                                case "ok": break;
                                case "busy":return Failure("这台投影正在播放。请先按遥控器返回键停止。");
                                case "pin":return Failure("配对码后 4 位不正确，请核对投影上的新号码。");
                                default:return Failure("配对失败，请重新打开投影接收端。");
                            }
                            if(interactive!=null){
                                if(Field(auth,"fast")!="1")return Json(new{fallback=true});
                                // UHD is opt-in at both ends. Older receivers keep the original
                                // 1080p request and can still take a normal WebRTC 4K offer.
                                int limit=Field(auth,"uhd")=="60"?60:Field(auth,"uhd")=="30"?30:0;
                                if(uhd>limit)return Json(new{fallback=true});
                                // Reserve the HD envelope for in-session changes. UHD has its own
                                // negotiated rate. The per-format CONFIG packet sets the actual FPS.
                                string hello=limit>0?Json(new{fast=1,w=1920,h=1080,fps=240,uhd=limit,audio=true}):
                                    Json(new{fast=1,w=1920,h=1080,fps=240,audio=true});
                                Write(ssl,hello+"\n");
                                var ready=Parse(Line(reader,1024));
                                if(Field(ready,"status")!="ok")return Failure("互动投屏未就绪，请改用普通直连档。");
                                var caps=new{rate1080=Rate(auth,"rate1080"),rate720=Rate(auth,"rate720"),
                                    hz1080=Rate(auth,"hz1080"),hz720=Rate(auth,"hz720")};
                                interactive.Transfer(socket,reader,ssl,limit,caps,Field(auth,"meter")=="1",Field(auth,"tagged")=="1");
                                return null;
                            }
                            Write(ssl,Json(new{sdp=sdp})+"\n");
                            var reply=Parse(Line(reader,Limit));
                            string answer=Field(reply,"sdp");
                            if(Field(reply,"status")!="ok" || !answer.StartsWith("v=0\r\n") || !answer.Contains("m=video "))
                                return Failure("投影端无法协商视频格式，请尝试切换编码后再连接。");
#if !LOCAL_TEST
                            // Only the projector the user paired can be an ICE destination.
                            var cleaned=new StringBuilder();int candidates=0;
                            foreach(string row in Regex.Split(answer,"\r?\n")){
                                if(row.StartsWith("a=candidate:",StringComparison.OrdinalIgnoreCase)){
                                    var parts=row.Split(new[]{' '},StringSplitOptions.RemoveEmptyEntries);
                                    if(parts.Length<8 || parts[4]!=ip || parts[7]!="host" || !parts[2].Equals("udp",StringComparison.OrdinalIgnoreCase))continue;
                                    candidates++;
                                }
                                if(row.Length>0)cleaned.Append(row).Append("\r\n");
                            }
                            if(candidates==0)return Failure("接收端没有可用的局域网视频地址，请检查投影网络。");
                            answer=cleaned.ToString();
#endif
                            return Json(new{ok=true,sdp=answer});
                        }
                    }
                }
            } catch(SocketException) {return Failure("无法连接，请打开投影上的「映页」，并核对投影地址。");}
              catch(Exception){return Failure(different?"配对码前 4 位与设备不符，请确认投影地址和号码。":"安全连接中断，请检查投影端并重新配对。");}
        }
        static byte[] Asset(string name) {
            using(var file=Assembly.GetExecutingAssembly().GetManifestResourceStream(name))
            using(var buffer=new MemoryStream()){file.CopyTo(buffer);return buffer.ToArray();}
        }
        static void Return(Stream s,string status,string mime,byte[] payload) {
            Write(s,"HTTP/1.1 "+status+"\r\nContent-Type: "+mime+"\r\nContent-Length: "+payload.Length+
                "\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff"+
                "\r\nX-Frame-Options: DENY\r\nPermissions-Policy: camera=(),microphone=(),display-capture=(self)"+
                "\r\nContent-Security-Policy: default-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'; script-src 'self'; worker-src 'self'; style-src 'self'; img-src 'self'; connect-src 'self' ws://"+host+"; media-src blob: 'self'"+
                "\r\nConnection: close\r\n\r\n");
            s.Write(payload,0,payload.Length);s.Flush();
        }
        static void Deny(Stream s) {Return(s,"404 Not Found","text/plain",new byte[0]);}
        static void Serve(TcpClient socket) {
            try{
                using(socket){
                    socket.NoDelay=true;socket.ReceiveTimeout=6000;socket.SendTimeout=6000;
                    using(var s=socket.GetStream())
                    using(var reader=new BufferedStream(s,4096)) {
                        var start=Line(reader,768).Split(' ');
                        if(start.Length!=3 || !start[1].StartsWith(PathKey,StringComparison.Ordinal)){Deny(s);return;}
                        var headers=new Dictionary<string,string>(StringComparer.OrdinalIgnoreCase);
                        int budget=16384;
                        while(true) {
                            string row=Line(reader,4096); if(row.Length==0)break;
                            budget-=row.Length+2;
                            int p=row.IndexOf(':');
                            if(p<1 || budget<0){Deny(s);return;}
                            headers.Add(row.Substring(0,p).Trim(),row.Substring(p+1).Trim());
                        }
                        if(Field(headers,"Host")!=host || headers.ContainsKey("Transfer-Encoding")){Deny(s);return;}
                        string route=start[1].Substring(PathKey.Length);
                        if(start[0]=="GET") {
                            if(route=="interactive"){
                                Interactive.Open(socket,reader,s,headers);return;
                            }
                            string mime;
                            switch(route) {
                                case "": route="index.html"; mime="text/html; charset=utf-8";break;
                                case "cinema.html":case "test.html":mime="text/html; charset=utf-8";break;
                                case "test.css":case "style.css":mime="text/css; charset=utf-8";break;
                                case "interactive.js":case "pace.js":case "capture.js":case "phone.js":case "qrcode.js":case "cinema.js":case "encode.js":case "ts.js":case "test.js":case "app.js":mime="application/javascript; charset=utf-8";break;
                                case "NOTICE.txt":mime="text/plain; charset=utf-8";break;
                                case "motion.mp4":case "detail.mp4":mime="video/mp4";break;
                                case "N3Receiver.apk":mime="application/vnd.android.package-archive";break;
                                case "icon.png":mime="image/png";break;
                                default: Deny(s);return;
                            }
                            Interlocked.Exchange(ref last,DateTime.UtcNow.Ticks);
                            Return(s,"200 OK",mime,Asset(route));return;
                        }
                        int length;
                        if(start[0]!="POST" || Field(headers,"Origin")!=origin ||
                           !int.TryParse(Field(headers,"Content-Length"),out length) || length<0 ||
                           length>(route.StartsWith("video-chunk/",StringComparison.Ordinal)?10*1024*1024:Limit)){
                            Deny(s);return;
                        }
                        byte[] raw=new byte[length];
                        for(int count=0;count<length;){
                            int n=reader.Read(raw,count,length-count);
                            if(n==0)return;
                            count+=n;
                        }
                        string result;
                        Interlocked.Exchange(ref last,DateTime.UtcNow.Ticks);
                        switch(route) {
                            case "find":result=Json(new {ip=Discover()});break;
                            case "pair":result=Signal(Utf8.GetString(raw));break;
                            case "phone-open":result=StartInstaller();break;
                            case "phone-stop":EndInstaller();result="{}";break;
                            case "pulse":result="{}";break;
                            case "leave":Interlocked.Exchange(ref last,DateTime.UtcNow.AddSeconds(-172).Ticks);result="{}";break;
                            default:
                                if(!route.StartsWith("video-",StringComparison.Ordinal)){Deny(s);return;}
                                result=VideoCommand(route,raw);break;
                        }
                        Return(s,"200 OK","application/json; charset=utf-8",Utf8.GetBytes(result));
                    }
                }
            } catch(Exception){} finally {Interlocked.Decrement(ref active);}
        }
        static void Open(string url) {
#if LOCAL_TEST
            File.WriteAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"testurl.txt"),url,Utf8);
#else
            foreach(string sub in new[]{@"Google\Chrome\Application\chrome.exe",@"Google\Chrome\Bin\chrome.exe",@"Microsoft\Edge\Application\msedge.exe"}){
                foreach(string root in new[]{Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                        Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles),
                        Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86)}){
                    string path=Path.Combine(root,sub);
                    if(!File.Exists(path))continue;
                    try{
                        Process.Start(new ProcessStartInfo(path,"--app="+url+" --window-size=1110,790"){UseShellExecute=false});
                        return;
                    }catch{}
                }
            }
            Process.Start(new ProcessStartInfo(url){UseShellExecute=true});
#endif
        }
        [STAThread] static void Main() {
            try {
                listener=new TcpListener(IPAddress.Loopback,0);listener.Start(12);
                host="127.0.0.1:"+((IPEndPoint)listener.LocalEndpoint).Port;
                origin="http://"+host;
                last=DateTime.UtcNow.Ticks;
                Open(origin+PathKey);
                using(var timer=new System.Threading.Timer(_=>{
                    ExpireVideo();
                    ExpireInstaller();
                    if(DateTime.UtcNow.Ticks-Interlocked.Read(ref last)>TimeSpan.FromMinutes(3).Ticks)
                        try{listener.Stop();}catch{}
                },null,2000,2000)){
                    while(true){
                        TcpClient c=listener.AcceptTcpClient();
                        if(Interlocked.Increment(ref active)>20){Interlocked.Decrement(ref active);c.Close();continue;}
                        ThreadPool.QueueUserWorkItem(_=>Serve(c));
                    }
                }
            }catch(SocketException e){if(host==null)MessageBox.Show(e.Message,"映页");}
             catch(ObjectDisposedException){}
             catch(Exception e){MessageBox.Show("无法打开控制窗，请检查 Chrome 是否已安装。\n"+e.Message,"映页");}
            finally{EndInstaller();CloseVideo();if(listener!=null)listener.Stop();}
        }
    }
}
