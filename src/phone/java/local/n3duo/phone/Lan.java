package local.n3duo.phone;

import android.content.Context;
import android.net.*;
import java.io.*;
import java.net.*;
import java.util.*;

final class Lan {
    final Network network;
    final Inet4Address source;
    final int mask;
    private Lan(Network n, Inet4Address a, int prefix) {
        network=n; source=a; mask=(-1)<<(32-prefix);
    }
    static Lan current(Context c) throws IOException {
        ConnectivityManager cm=(ConnectivityManager)c.getSystemService(Context.CONNECTIVITY_SERVICE);
        Network first=cm.getActiveNetwork();
        ArrayList<Network> list=new ArrayList<>();
        if(first!=null)list.add(first);
        Collections.addAll(list,cm.getAllNetworks());
        for(Network n:list) {
            NetworkCapabilities caps=cm.getNetworkCapabilities(n);
            if(caps==null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
              !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
            LinkProperties p=cm.getLinkProperties(n);
            if(p==null)continue;
            for(LinkAddress a:p.getLinkAddresses()) {
                InetAddress address=a.getAddress();
                if(address instanceof Inet4Address && address.isSiteLocalAddress() &&
                    a.getPrefixLength()>0 && a.getPrefixLength()<=30)
                    return new Lan(n,(Inet4Address)address,a.getPrefixLength());
            }
        }
        throw new IOException("请将手机连到投影仪所在的 Wi-Fi");
    }
    private static int asInt(InetAddress a){
        byte[] b=a.getAddress();
        return ((b[0]&255)<<24)|((b[1]&255)<<16)|((b[2]&255)<<8)|(b[3]&255);
    }
    boolean accepts(InetAddress target) {
        if(!(target instanceof Inet4Address) || !target.isSiteLocalAddress() || source.equals(target))return false;
        int v=asInt(target);
        return (v&mask)==(asInt(source)&mask) && (v&~mask)!=0 && (v&~mask)!=~mask;
    }
    InetAddress target(String ip) throws IOException {
        if(!ip.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))throw new IOException("请输入投影仪上显示的 IPv4 地址");
        String[] parts=ip.split("\\.");
        byte[] bytes=new byte[4];
        for(int i=0;i<4;i++) {
            int part=Integer.parseInt(parts[i]);
            if(part>255 || !Integer.toString(part).equals(parts[i]))throw new IOException("投影地址格式有误");
            bytes[i]=(byte)part;
        }
        InetAddress a=InetAddress.getByAddress(bytes);
        if(!accepts(a))throw new IOException("投影仪与手机需要在同一个局域网网段");
        return a;
    }
    Socket socket(InetAddress ip,int port,int timeout) throws IOException {
        if(!accepts(ip))throw new IOException("投影仪不在当前局域网内");
        Socket s=network.getSocketFactory().createSocket();
        try {
            s.bind(new InetSocketAddress(source,0));
            s.connect(new InetSocketAddress(ip,port),timeout);
            s.setSoTimeout(timeout);
            s.setTcpNoDelay(true);
            return s;
        } catch(IOException e){try{s.close();}catch(IOException ignored){}throw e;}
    }
}
