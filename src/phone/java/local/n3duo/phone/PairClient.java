package local.n3duo.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Locale;
import javax.net.ssl.*;
import org.json.JSONObject;

/** No server outside the LAN. Prove the displayed certificate code before sending the one-use PIN. */
final class PairClient implements Closeable {
    private volatile boolean cancelled;
    private volatile Socket active;
    private static final class Check implements X509TrustManager {
        final String expected;
        final String remembered;
        String fingerprint;
        Check(String shortCode,String saved){expected=shortCode;remembered=saved;}
        public void checkServerTrusted(X509Certificate[] chain,String type)throws CertificateException{
            try {
                if(chain==null || chain.length==0)throw new CertificateException();
                X509Certificate c=chain[0];c.checkValidity();
                byte[] hash=MessageDigest.getInstance("SHA-256").digest(c.getEncoded());
                String prefix=String.format(Locale.US,"%04d",(((hash[0]&255)<<8)|(hash[1]&255))%10000);
                fingerprint=Base64.encodeToString(hash,Base64.NO_WRAP);
                if(!expected.equals(prefix) || (remembered!=null&&!remembered.equals(fingerprint)))
                    throw new CertificateException("Receiver mismatch");
            }catch(GeneralSecurityException e){throw new CertificateException(e);}
        }
        public void checkClientTrusted(X509Certificate[] chain,String type)throws CertificateException{throw new CertificateException();}
        public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
    }
    String pair(Context c,Lan lan,InetAddress target,String code,String offer)throws IOException{
        return exchange(c,lan,target,code,offer,null);
    }
    boolean fast(Context c,Lan lan,InetAddress target,String code,Direct direct)throws IOException{
        return exchange(c,lan,target,code,null,direct)!=null;
    }
    private String exchange(Context c,Lan lan,InetAddress target,String code,String offer,Direct direct)throws IOException{
        if(!code.matches("[0-9]{8}"))throw new IOException("配对码为 8 位数字");
        String key=target.getHostAddress()+"/"+code.substring(0,4);
        SharedPreferences db=c.getSharedPreferences("receivers",Context.MODE_PRIVATE);
        Check check=new Check(code.substring(0,4),db.getString(key,null));
        try(Socket socket=lan.socket(target,49916,6500)) {
            active=socket;
            socket.setTcpNoDelay(true);
            if(cancelled)throw new IOException("已取消");
            SSLContext ctx=SSLContext.getInstance("TLS");
            ctx.init(null,new TrustManager[]{check},new SecureRandom());
            try(SSLSocket tls=(SSLSocket)ctx.getSocketFactory().createSocket(socket,target.getHostAddress(),49916,true)){
                tls.setEnabledProtocols(new String[]{"TLSv1.2"});
                tls.setSoTimeout(15500);
                tls.startHandshake();
                BufferedInputStream in=new BufferedInputStream(tls.getInputStream());
                OutputStream out=tls.getOutputStream();
                JSONObject login=new JSONObject().put("app","n3duo-1").put("pin",code.substring(4));
                if(direct!=null)login.put("fast",1).put("stream",2).put("speed",1);
                send(out,login);
                JSONObject hello=read(in);
                if(cancelled)throw new IOException("已取消");
                if(direct!=null){
                    // Older receivers leave the PIN valid until they receive an offer.
                    if(hello.optInt("fast")!=1)return null;
                    send(out,direct.request(hello));
                    read(in);
                    db.edit().putString(key,check.fingerprint).apply();
                    if(cancelled)throw new IOException("已取消");
                    tls.setSoTimeout(10000);
                    direct.run(in,out);
                    return "done";
                }
                send(out,new JSONObject().put("sdp",offer));
                String answer=read(in).optString("sdp","");
                if(!answer.startsWith("v=0") || !answer.contains("m=video ") || !answer.contains("m=application "))
                    throw new IOException("投影端未返回有效的画面参数");
                db.edit().putString(key,check.fingerprint).apply();
                return answer;
            }
        } catch(SSLException e){ throw new IOException(direct!=null && direct.online?"投影连接已结束":"投影身份校验失败，请核对地址、配对码前四位和两端时间"); }
        catch(SocketTimeoutException | SocketException e){throw new IOException(direct!=null && direct.online?"投影连接已结束":"连接超时，请确认接收端已打开，两台设备在同一局域网");}
        catch(GeneralSecurityException | org.json.JSONException e){throw new IOException("无法完成安全配对，请重新打开接收端");}
        finally{active=null;}
    }
    private static void send(OutputStream o,JSONObject data)throws IOException{
        byte[] bytes=(data.toString()+"\n").getBytes(StandardCharsets.UTF_8);
        if(bytes.length>96*1024)throw new IOException("会话信息过长");
        o.write(bytes);o.flush();
    }
    private static JSONObject read(InputStream in)throws IOException,org.json.JSONException {
        ByteArrayOutputStream b=new ByteArrayOutputStream();
        for(int i=0;i<96*1024;i++){
            int m=in.read();
            if(m<0)break;
            if(m!='\n'){b.write(m);continue;}
            JSONObject reply=new JSONObject(b.toString("UTF-8"));
            switch(reply.optString("status")){
                case "ok":return reply;
                case "pin":throw new IOException("配对码不匹配，请查看投影上的最新号码");
                case "busy":throw new IOException("投影端正在接收，先结束原有投屏");
                default:throw new IOException("投影端未接受连接，请重新配对");
            }
        }
        throw new IOException("连接已中断，请重新配对");
    }
    public void close() {
        cancelled=true;
        Socket s=active;
        if(s!=null)try{s.close();}catch(IOException ignored){}
    }
}
