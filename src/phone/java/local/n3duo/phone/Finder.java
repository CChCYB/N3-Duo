package local.n3duo.phone;

import android.content.Context;
import android.net.nsd.*;
import android.os.*;
import java.net.*;
import java.util.*;

final class Finder implements NsdManager.DiscoveryListener {
    interface Listener { void address(String ip); }
    private final Handler main=new Handler(Looper.getMainLooper());
    private final NsdManager manager;
    private final Lan lan;
    private final Listener listener;
    private final ArrayDeque<NsdServiceInfo> queue=new ArrayDeque<>();
    private boolean stopped,busy;
    Finder(Context c,Lan lan,Listener listener) {
        this.lan=lan;this.listener=listener;
        manager=(NsdManager)c.getSystemService(Context.NSD_SERVICE);
        try {manager.discoverServices("_n3duo._tcp.",NsdManager.PROTOCOL_DNS_SD,this);}
        catch(RuntimeException ignored){stopped=true;}
    }
    public void onStartDiscoveryFailed(String type,int code) {main.post(this::close);}
    public void onStopDiscoveryFailed(String type,int code){}
    public void onDiscoveryStarted(String type){}
    public void onDiscoveryStopped(String type){}
    public void onServiceLost(NsdServiceInfo info){}
    public void onServiceFound(NsdServiceInfo info){
        main.post(()->{if(!stopped && queue.size()<10){queue.add(info);next();}});
    }
    private void next(){
        if(busy || stopped || queue.isEmpty())return;
        busy=true;
        try {
            manager.resolveService(queue.remove(),new NsdManager.ResolveListener(){
                public void onResolveFailed(NsdServiceInfo info,int code){ main.post(()->{busy=false;next();});}
                public void onServiceResolved(NsdServiceInfo info){
                    main.post(()->{
                        busy=false;
                        InetAddress ip=info.getHost();
                        if(Build.VERSION.SDK_INT>=34)for(InetAddress candidate:info.getHostAddresses())
                            if(lan.accepts(candidate)){ip=candidate;break;}
                        if(!stopped && info.getPort()==49916 && lan.accepts(ip))listener.address(ip.getHostAddress());
                        next();
                    });
                }
            });
        } catch (RuntimeException ignored){busy=false;next();}
    }
    void close(){
        if(stopped)return;
        stopped=true;queue.clear();
        try{manager.stopServiceDiscovery(this);}catch(RuntimeException ignored){}
        main.removeCallbacksAndMessages(null);
    }
}
