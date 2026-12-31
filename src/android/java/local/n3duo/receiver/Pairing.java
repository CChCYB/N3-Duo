package local.n3duo.receiver;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import javax.security.auth.x500.X500Principal;
import org.json.JSONObject;

/** The same TLS admission protects WebRTC signaling and direct mobile media. */
final class Pairing implements Closeable {
    static final int PORT=49916;
    private static final String ALIAS="n3duo.lan.ec.v1";
    private static final int LIMIT=96*1024;
    interface View extends Stream.View {
        void address(Pairing server,String ip,String code,String message);
        void request(Pairing server,String offer,Response response);
        void direct(Pairing server,DirectReceiver incoming);
        void error(Pairing server,String message);
    }
    static final class Response {
        final ArrayBlockingQueue<String> result = new ArrayBlockingQueue<>(1);
        void finish(String sdp) { result.offer(sdp == null ? "" : sdp); }
    }
    private final Context context;
    private final View view;
    private final SecureRandom random=new SecureRandom();
    private volatile boolean dead,busy;
    private volatile ServerSocket listening;
    private volatile Socket current;
    private volatile String pin;
    private String identity, ip;
    private int wrong;
    private Thread thread;

    Pairing(Context c, View v) { context=c.getApplicationContext(); view=v; }
    void start() {
        thread=new Thread(this::listen,"N3-Pairing");
        thread.start();
    }
    private InetAddress lanAddress() {
        ConnectivityManager cm=(ConnectivityManager)context.getSystemService(Context.CONNECTIVITY_SERVICE);
        LinkProperties props=cm.getLinkProperties(cm.getActiveNetwork());
        if(props!=null) for(LinkAddress a:props.getLinkAddresses()) {
            InetAddress addr=a.getAddress();
            if(addr instanceof Inet4Address && addr.isSiteLocalAddress()) return addr;
        }
        try {
            for(NetworkInterface nic: Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if(!nic.isUp() || nic.isLoopback() || nic.isPointToPoint()) continue;
                for(InetAddress addr: Collections.list(nic.getInetAddresses()))
                    if(addr instanceof Inet4Address && addr.isSiteLocalAddress()) return addr;
            }
        } catch(Exception ignored) {}
        return null;
    }
    private SSLServerSocketFactory tls() throws Exception {
        KeyStore keys=KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        if(!keys.containsAlias(ALIAS)) {
            KeyPairGenerator g=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore");
            Calendar until=Calendar.getInstance();
            until.add(Calendar.YEAR,20);
            g.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN|KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                .setCertificateSubject(new X500Principal("CN=N3 Duo LAN"))
                .setCertificateNotAfter(until.getTime())
                // Conscrypt may supply the already hashed TLS handshake to the keystore.
                .setDigests(KeyProperties.DIGEST_NONE,KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_SHA384,KeyProperties.DIGEST_SHA512)
                .build());
            g.generateKeyPair();
        }
        X509Certificate cert=(X509Certificate)keys.getCertificate(ALIAS);
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
        identity=String.format(Locale.US,"%04d",(((digest[0]&255)<<8)|(digest[1]&255))%10000);
        KeyManagerFactory km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys,null);
        SSLContext ssl=SSLContext.getInstance("TLS");
        ssl.init(km.getKeyManagers(),null,random);
        return ssl.getServerSocketFactory();
    }
    synchronized void renew(String note) {
        if(dead || identity==null || ip==null) return;
        wrong=0;
        pin=String.format(Locale.US,"%04d", random.nextInt(10000));
        busy=false;
        view.address(this,ip,identity+"  "+pin,note);
    }
    private void listen() {
        try {
            InetAddress bind=lanAddress();
            if(bind==null) {view.error(this,"未找到局域网，请连接家庭网络后按确定重试");return;}
            ip=bind.getHostAddress();
            try(SSLServerSocket server=(SSLServerSocket)tls().createServerSocket()) {
                listening=server;
                if(dead) return;
                server.setReuseAddress(true);
                server.setEnabledProtocols(new String[]{"TLSv1.2"});
                server.setEnabledCipherSuites(new String[]{"TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256",
                    "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384"});
                server.bind(new InetSocketAddress(bind,PORT),3);
                renew("等待手机或电脑连接");
                while(!dead) {
                    try(SSLSocket s=(SSLSocket)server.accept()) {
                        current=s;
                        if(dead) break;
                        if(!s.getInetAddress().isSiteLocalAddress() && !s.getInetAddress().isLoopbackAddress()) continue;
                        s.setSoTimeout(8000);
                        s.setTcpNoDelay(true);
                        s.startHandshake();
                        BufferedInputStream in=new BufferedInputStream(s.getInputStream());
                        OutputStream out=s.getOutputStream();
                        JSONObject login=read(in);
                        if(!"n3duo-1".equals(login.optString("app"))) continue;
                        if(busy) { send(out,"busy",""); continue; }
                        if(!pin.equals(login.optString("pin"))) {
                            if(++wrong>=3) renew("配对码已更新，请重新输入");
                            Thread.sleep(650);
                            send(out,"pin",""); continue;
                        }
                        boolean direct=login.optInt("fast")==1;
                        boolean speed=direct && login.optInt("stream")==2 && login.optInt("speed")==1;
                        if(direct){
                            JSONObject reply=new JSONObject().put("status","ok").put("fast",1);
                            if(login.optInt("stream")==2)reply.put("uhd",AvcOutput.maxUhdRate());
                            if(speed){
                                reply.put("rate1080",AvcOutput.maxRate(1080)).put("rate720",AvcOutput.maxRate(720));
                                reply.put("meter",1).put("tagged",1).put("motion",1).put("hdTrial",1);
                                ScreenMode.capabilities(context,reply);
                            }
                            out.write((reply.toString()+"\n").getBytes(StandardCharsets.UTF_8));out.flush();
                        }else send(out,"ok","");
                        JSONObject request=read(in);
                        if(direct && request.optInt("fast")==1){
                            DirectReceiver incoming=new DirectReceiver(view,s,request,speed);
                            busy=true;
                            view.direct(this,incoming);
                            try{
                                if(!incoming.ready()){send(out,"negotiate","");continue;}
                                send(out,"ok","");
                                incoming.receive(in,out);
                            }finally{incoming.disconnected();}
                            continue;
                        }
                        String offer=request.optString("sdp","");
                        if(!offer.startsWith("v=0") || !offer.contains("m=video ") || !offer.contains("m=application ")) {
                            send(out,"offer",""); continue;
                        }
                        Response response=new Response();
                        busy=true;
                        view.request(this,offer,response);
                        String answer=response.result.poll(11,TimeUnit.SECONDS);
                        if(answer==null || answer.isEmpty()) send(out,"negotiate","");
                        else send(out,"ok",answer);
                    } catch(InterruptedException stopped){ break; }
                    catch(Exception e) {
                        if(server.isClosed()) break;
                        if(e instanceof SSLException) Log.w("N3Duo","TLS handshake failed",e);
                        else if(!(e instanceof EOFException)) Log.w("N3Duo","Pairing ended "+e.getClass().getSimpleName());
                    }
                    finally { current=null; }
                }
            }
        } catch(Exception e) {
            if(!dead) {
                Log.w("N3Duo","Pairing unavailable",e);
                view.error(this, e instanceof BindException ? "端口被占用，请按确定重试" : "无法启动安全连接，请按确定重试");
            }
        }
    }
    private static JSONObject read(InputStream in) throws Exception {
        ByteArrayOutputStream buf=new ByteArrayOutputStream();
        for(int i=0;i<LIMIT;i++) {
            int b=in.read();
            if(b==-1) throw new EOFException();
            if(b=='\n') return new JSONObject(buf.toString("UTF-8"));
            buf.write(b);
        }
        throw new IOException("Size limit");
    }
    private static void send(OutputStream out,String status,String answer) throws Exception {
        JSONObject obj=new JSONObject().put("status",status);
        if(!answer.isEmpty()) obj.put("sdp",answer);
        out.write((obj.toString()+"\n").getBytes(StandardCharsets.UTF_8)); out.flush();
    }
    private static void quietly(Closeable c){try { if(c!=null) c.close(); }catch(Exception ignored){}}
    public void close() {
        dead=true;
        if(thread!=null) thread.interrupt();
        quietly(listening); quietly(current);
    }
}
