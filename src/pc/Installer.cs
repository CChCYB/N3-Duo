using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Net.NetworkInformation;
using System.Security.Cryptography;
using System.Threading;

namespace N3Duo {
    internal static partial class Program {
        // A short-lived, opt-in download of the embedded Android sender. The
        // installer has its own port and has no access to desktop control routes.
        sealed class Installer {
            readonly string token="/"+Guid.NewGuid().ToString("N")+"/N3Phone.apk";
            readonly TcpListener socket;
            readonly IPAddress local;
            readonly byte[] package;
            readonly object gate=new object();
            readonly List<TcpClient> clients=new List<TcpClient>();
            IPAddress first;
            volatile bool stopped;
            public readonly string Link,Hash;
            public readonly DateTime Expiry=DateTime.UtcNow.AddMinutes(5);
            public Installer(IPAddress address){
                local=address;
                package=Asset("N3Phone.apk");
                using(var sha=SHA256.Create())Hash=BitConverter.ToString(sha.ComputeHash(package)).Replace("-","");
                socket=new TcpListener(local,0);socket.Start(4);
                Link="http://"+local+":"+((IPEndPoint)socket.LocalEndpoint).Port+token;
                new Thread(Run){IsBackground=true,Name="N3 Installer"}.Start();
            }
            void Run(){
                while(!stopped){
                    TcpClient c;
                    try{c=socket.AcceptTcpClient();}catch{break;}
                    lock(gate){
                        if(stopped||clients.Count>=4){c.Close();continue;}
                        clients.Add(c);
                    }
                    ThreadPool.QueueUserWorkItem(_=>Download(c));
                }
            }
            void Download(TcpClient c){
                try{
                    using(c){
                        c.NoDelay=true;c.SendTimeout=10000;c.ReceiveTimeout=4500;
                        IPAddress peer,source;
                        if(!Reachable(((IPEndPoint)c.Client.RemoteEndPoint).Address.ToString(),out peer,out source)||!source.Equals(local))return;
                        using(var wire=c.GetStream())
                        using(var input=new BufferedStream(wire,4096)){
                            string[] line=Line(input,768).Split(' ');
                            if(line.Length!=3 || line[1]!=token || (line[0]!="GET" && line[0]!="HEAD")){Deny(wire);return;}
                            string authority=null;
                            for(int k=0;k<48;k++){
                                string h=Line(input,4096);
                                if(h=="")break;
                                if(k==47)return;
                                if(h.StartsWith("Host:",StringComparison.OrdinalIgnoreCase))authority=h.Substring(5).Trim();
                            }
                            if(authority!=new Uri(Link).Authority || DateTime.UtcNow>Expiry){Deny(wire);return;}
                            lock(gate){
                                if(stopped || first!=null&&!first.Equals(peer)){Deny(wire);return;}
                                if(line[0]=="GET" && first==null)first=peer;
                            }
                            Write(wire,"HTTP/1.1 200 OK\r\nContent-Type: application/vnd.android.package-archive\r\n"+
                                "Content-Disposition: attachment; filename=\"N3Phone.apk\"\r\nContent-Length: "+package.Length+
                                "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n");
                            if(line[0]=="GET")wire.Write(package,0,package.Length);
                        }
                    }
                }catch{}finally{lock(gate)clients.Remove(c);}
            }
            public void Stop(){
                lock(gate){
                    if(stopped)return;
                    stopped=true;socket.Stop();
                    foreach(var c in clients)try{c.Close();}catch{}
                }
            }
        }
        static readonly object installLock=new object();
        static Installer installer;
        static IPAddress HomeAddress(){
#if LOCAL_TEST
            return IPAddress.Loopback;
#else
            IPAddress dest,local;
            if(Reachable(Discover(),out dest,out local))return local;
            IPAddress one=null;
            foreach(var nic in NetworkInterface.GetAllNetworkInterfaces()){
                if(nic.OperationalStatus!=OperationalStatus.Up ||
                    (nic.NetworkInterfaceType!=NetworkInterfaceType.Ethernet &&
                     nic.NetworkInterfaceType!=NetworkInterfaceType.Wireless80211))continue;
                foreach(var g in nic.GetIPProperties().GatewayAddresses){
                    if(g.Address.AddressFamily!=AddressFamily.InterNetwork || !Reachable(g.Address.ToString(),out dest,out local))continue;
                    if(one!=null&&!one.Equals(local))return null;
                    one=local;
                }
            }
            return one;
#endif
        }
        static string StartInstaller(){
            try{
                var home=HomeAddress();
                if(home==null)return Failure("无法确定家庭网络。请确认电脑连接到 N3 所在的路由器。");
                lock(installLock){
                    EndInstaller();
                    installer=new Installer(home);
                    return Json(new{ok=true,url=installer.Link,hash=installer.Hash});
                }
            }catch{return Failure("无法开启安装包分享。也可把文件夹里的 N3Phone.apk 拷到手机安装。");}
        }
        static void EndInstaller(){
            lock(installLock){if(installer!=null){installer.Stop();installer=null;}}
        }
        static void ExpireInstaller(){
            lock(installLock){if(installer!=null && DateTime.UtcNow>=installer.Expiry)EndInstaller();}
        }
    }
}
