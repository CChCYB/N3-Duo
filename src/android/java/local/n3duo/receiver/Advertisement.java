package local.n3duo.receiver;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;

/** Discovery advertises a service only. Pairing always requires the code on screen. */
final class Advertisement implements NsdManager.RegistrationListener {
    private final NsdManager manager;
    private volatile boolean closed, registered;
    Advertisement(Context c) {
        manager=(NsdManager)c.getSystemService(Context.NSD_SERVICE);
        try {
            NsdServiceInfo info=new NsdServiceInfo();
            info.setServiceName("N3 Duo");
            info.setServiceType("_n3duo._tcp.");
            info.setPort(Pairing.PORT);
            manager.registerService(info,NsdManager.PROTOCOL_DNS_SD,this);
        } catch (RuntimeException ignored) { /* Manual address works without mDNS. */ }
    }
    public void onRegistrationFailed(NsdServiceInfo info,int e) {}
    public void onUnregistrationFailed(NsdServiceInfo info,int e) {}
    public void onServiceRegistered(NsdServiceInfo info) {
        registered=true;
        if(closed)close();
    }
    public void onServiceUnregistered(NsdServiceInfo info) { registered=false; }
    synchronized void close() {
        closed=true;
        if(registered) {
            registered=false;
            try { manager.unregisterService(this); } catch(RuntimeException ignored){}
        }
    }
}
