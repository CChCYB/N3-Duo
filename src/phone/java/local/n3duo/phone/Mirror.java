package local.n3duo.phone;

import android.media.projection.MediaProjection;
import android.os.*;
import android.util.Log;
import java.io.IOException;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONObject;
import org.webrtc.*;
import org.webrtc.audio.JavaAudioDeviceModule;

/** Same single-use TLS admission and WebRTC control protocol as the Windows sender. */
final class Mirror implements PeerConnection.Observer, DataChannel.Observer {
    private static boolean initialized;
    private final CastService owner;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final PairClient pairing=new PairClient();
    private final Playback playback=new Playback();
    private final Lan lan;
    private final InetAddress address;
    private final Quality quality;
    private final boolean wantsAudio;
    private final List<IceCandidate> candidates=new ArrayList<>();
    private String code;
    private PeerConnectionFactory factory;
    private EglBase egl;
    private Projection projection;
    private PeerConnection peer;
    private VideoSource source;
    private VideoTrack video;
    private AudioSource sound;
    private AudioTrack audio;
    private DataChannel control;
    private boolean ready,submitted,sharingSound,connected,modeSent;
    private volatile boolean closed;
    private long lastReport,previousFrames,previousSent,measured;
    private int captured=-1,sent=-1;
    private final Runnable disconnected=()->fail("网络已断开，投屏已停止");
    Mirror(CastService owner,Lan lan,InetAddress ip,String code,Quality quality,boolean audio) {
        this.owner=owner;this.lan=lan;this.address=ip;this.code=code;
        this.quality=quality;this.wantsAudio=audio;
    }
    static synchronized void prepare(android.content.Context owner) {
        if(!initialized){
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(owner.getApplicationContext())
                .setEnableInternalTracer(false).createInitializationOptions());initialized=true;
        }
    }
    void start(MediaProjection mp) {
        prepare(owner);
        egl=EglBase.create();
        JavaAudioDeviceModule adm=JavaAudioDeviceModule.builder(owner.getApplicationContext())
            .setInputSampleRate(48000).setUseStereoInput(true)
            .setUseHardwareAcousticEchoCanceler(false).setUseHardwareNoiseSuppressor(false)
            .setEnableVolumeLogger(false).setAudioBufferCallback(playback::fill).createAudioDeviceModule();
        // Disable the SDK microphone at the source, even in the internal-audio mode.
        adm.setAudioRecordEnabled(false);
        try {
            PeerConnectionFactory.Options opts=new PeerConnectionFactory.Options();
            opts.disableNetworkMonitor=true;
            factory=PeerConnectionFactory.builder().setOptions(opts)
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(),true,true))
                // WebRTC can allocate a receive stream during SDP application,
                // even though the negotiated media direction is send-only.
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext()))
                .setAudioDeviceModule(adm).createPeerConnectionFactory();
        }finally{adm.release();}
        PeerConnection.RTCConfiguration cfg=new PeerConnection.RTCConfiguration(Collections.emptyList());
        cfg.sdpSemantics=PeerConnection.SdpSemantics.UNIFIED_PLAN;
        cfg.bundlePolicy=PeerConnection.BundlePolicy.MAXBUNDLE;
        cfg.rtcpMuxPolicy=PeerConnection.RtcpMuxPolicy.REQUIRE;
        cfg.tcpCandidatePolicy=PeerConnection.TcpCandidatePolicy.DISABLED;
        cfg.enableIceGatheringOnAnyAddressPorts=true;
        peer=factory.createPeerConnection(cfg,this);
        if(peer==null)throw new IllegalStateException("No peer");
        peer.setAudioPlayout(false);
        source=factory.createVideoSource(quality.fps<60);
        projection=new Projection(owner,quality,mp,source,()->fail("系统已结束屏幕共享"));
        projection.start(egl.getEglBaseContext());
        video=factory.createVideoTrack("display",source);
        List<String> ids=Collections.singletonList("phone");
        RtpSender tx=peer.addTrack(video,ids);
        RtpParameters params=tx.getParameters();
        params.degradationPreference=quality.fps>=60?RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE:
            RtpParameters.DegradationPreference.BALANCED;
        for(RtpParameters.Encoding enc:params.encodings){
            enc.maxFramerate=quality.fps;
            enc.maxBitrateBps=quality.bitrate;
        }
        tx.setParameters(params);
        peer.setBitrate(null,Math.min(3500000,quality.bitrate),quality.bitrate);
        sharingSound=wantsAudio && playback.start(owner,mp,null);
        if(sharingSound){
            MediaConstraints mc=new MediaConstraints();
            for(String key:new String[]{"googEchoCancellation","googAutoGainControl","googNoiseSuppression","googHighpassFilter"})
                mc.optional.add(new MediaConstraints.KeyValuePair(key,"false"));
            sound=factory.createAudioSource(mc);
            audio=factory.createAudioTrack("internal",sound);
            peer.addTrack(audio,ids);
        }else peer.setAudioRecording(false);
        for(RtpTransceiver t:peer.getTransceivers()){
            t.setDirection(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY);
            if(t.getMediaType()==MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO){
                List<RtpCapabilities.CodecCapability> codecs=new ArrayList<>(factory.getRtpSenderCapabilities(t.getMediaType()).codecs);
                Collections.sort(codecs,(a,b)->Integer.compare(rank(a.name),rank(b.name)));
                t.setCodecPreferences(codecs);
            }
        }
        control=peer.createDataChannel("screen",new DataChannel.Init());
        if(control==null)throw new IllegalStateException("No control channel");
        control.registerObserver(this);
        peer.createOffer(new Step(){
            public void onCreateSuccess(SessionDescription sdp){post(()->peer.setLocalDescription(new Step(){
                public void onSetSuccess(){post(()->{
                    ready=true;
                    if(peer.iceGatheringState()==PeerConnection.IceGatheringState.COMPLETE)connect();
                    main.postDelayed(()->{if(!closed)connect();},1800);
                });}
            },sdp));}
        },new MediaConstraints());
        main.postDelayed(()->{if(!closed && !connected)fail("连接超时，请检查配对码或尝试流畅档");},32000);
    }
    private int rank(String name){return "H264".equalsIgnoreCase(name)?0:"VP8".equalsIgnoreCase(name)?1:2;}
    private abstract class Step implements SdpObserver {
        public void onCreateSuccess(SessionDescription sdp){}
        public void onSetSuccess(){}
        public void onCreateFailure(String error){post(()->fail("无法建立画面连接，请重新投屏"));}
        public void onSetFailure(String error){post(()->fail("两端未能协商画面格式，请重新投屏"));}
    }
    private void post(Runnable action){
        main.post(()->{
            if(closed)return;
            try{action.run();}catch(RuntimeException e){
                Log.w("N3Phone","Media state: "+e.getClass().getSimpleName());
                fail("画面连接已中断，请重新投屏");
            }
        });
    }
    // Disclose only the selected Wi-Fi address. Ignore unrelated candidates
    // (cellular, VPN, another network interface) from both devices.
    private String localOnly(String text,InetAddress ip,boolean offer)throws IOException{
        StringBuilder out=new StringBuilder();
        int index=-1;
        boolean added=false,expand=offer && !text.contains("a=candidate:");
        for(String row:text.split("\\r?\\n")){
            if(row.startsWith("m="))index++;
            if(row.startsWith("a=candidate:")){
                if(!candidate(row,ip))continue;
                added=true;
            }
            out.append(row).append("\r\n");
            if(expand && row.startsWith("a=mid:"))
                for(IceCandidate c:candidates)if(c.sdpMLineIndex==index && candidate(c.sdp,ip)){
                    out.append("a=").append(c.sdp).append("\r\n");added=true;
                }
        }
        if(!added)throw new IOException("没有找到同网段的媒体地址，请检查 Wi-Fi 或 VPN");
        return out.toString();
    }
    private static boolean candidate(String line,InetAddress ip){
        String[] f=line.trim().split(" +");
        return f.length>=8 && "udp".equalsIgnoreCase(f[2]) && ip.getHostAddress().equals(f[4]) && "host".equals(f[7]);
    }
    private int tries;
    private void connect(){
        if(!ready || submitted || closed)return;
        SessionDescription desc=peer.getLocalDescription();
        if(desc==null){fail("无法准备连接");return;}
        final String offer;
        try{offer=localOnly(desc.description,lan.source,true);}
        catch(IOException e){
            if(tries++<10)main.postDelayed(this::connect,320);else fail(e.getMessage());
            return;
        }
        submitted=true;
        String secret=code;code=null;
        owner.update("正在核对投影仪",address.getHostAddress());
        new Thread(()->{
            try{
                String reply=pairing.pair(owner,lan,address,secret,offer);
                String sdp=localOnly(reply,address,false);
                post(()->peer.setRemoteDescription(new Step(){
                    public void onSetSuccess(){post(()->{if(!connected)owner.update("已配对，等待画面","请保持投影接收端在前台");});}
                },new SessionDescription(SessionDescription.Type.ANSWER,sdp)));
            } catch(IOException e){post(()->fail(e.getMessage()));}
            catch(RuntimeException e){post(()->fail("配对失败，请重试"));}
        },"N3 Handshake").start();
    }
    @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s){
        if(s==PeerConnection.IceGatheringState.COMPLETE)post(this::connect);
    }
    @Override public void onIceCandidate(IceCandidate c){post(()->{if(!submitted && c.sdp!=null)candidates.add(c);});}
    @Override public void onConnectionChange(PeerConnection.PeerConnectionState s){
        post(()->{
            switch(s){
                case CONNECTED:
                    connected=true;main.removeCallbacks(disconnected);lastReport=SystemClock.elapsedRealtime();
                    CastService.testable=sharingSound;
                    owner.update("兼容模式 · 投整屏",audioState(null)+"  ·  可切换到其他应用");
                    main.removeCallbacks(watch);main.postDelayed(watch,3000);
                    break;
                case DISCONNECTED:
                    main.removeCallbacks(disconnected);main.postDelayed(disconnected,8000);
                    owner.update("正在恢复连接","若网络持续中断，投屏将自动停止");break;
                case FAILED:case CLOSED:fail("连接已断开，投屏已停止");break;
                default:break;
            }
        });
    }
    private final Runnable watch=new Runnable(){public void run(){
        if(closed)return;
        if(SystemClock.elapsedRealtime()-lastReport>16000){fail("收不到投影端反馈，已停止共享");return;}
        main.postDelayed(this,3000);
    }};
    void test(){playback.test();}
    void checkMix(){if(sharingSound && !closed)playback.checkMix();}
    void retrySound(){if(sharingSound && !closed)playback.retry();}
    private String audioState(JSONObject stats){
        if(!wantsAudio)return "静音";
        return sharingSound?playback.status(stats,false):"内部声音不可用，已静音";
    }
    private void measure(){
        peer.getStats(stats->post(()->{
            long now=SystemClock.elapsedRealtime(),n=projection.frames(),encoded=0;
            for(RTCStats item:stats.getStatsMap().values()){
                Map<String,Object> m=item.getMembers();
                if(!"outbound-rtp".equals(item.getType()) || !"video".equals(m.get("kind")))continue;
                Object f=m.get("framesSent");
                if(f instanceof Number)encoded+=((Number)f).longValue();
            }
            if(measured!=0 && now>measured){
                captured=(int)Math.max(0,((n-previousFrames)*1000+500)/(now-measured));
                sent=(int)Math.max(0,((encoded-previousSent)*1000+500)/(now-measured));
            }
            measured=now;previousSent=encoded;previousFrames=n;
        }));
    }
    private void requestDisplay(){
        if(modeSent || control==null || control.state()!=DataChannel.State.OPEN)return;
        // The projection surface stays in landscape even for a portrait phone.
        String cmd="mode "+quality.limit+" "+quality.shortEdge+" "+quality.fps;
        modeSent=control.send(new DataChannel.Buffer(ByteBuffer.wrap(cmd.getBytes(StandardCharsets.UTF_8)),false));
    }
    static String refreshRate(JSONObject stats){
        long hz=Math.round(stats.optDouble("hz",0)),max=Math.round(stats.optDouble("maxHz",0));
        if(hz<=0 || hz>1000)return "";
        return "\n投影显示  "+hz+" Hz"+(max>hz && max<=1000?"  ·  最高可选 "+max+" Hz":"");
    }
    @Override public void onMessage(DataChannel.Buffer b){
        if(b.binary || b.data.remaining()>8192)return;
        byte[] buf=new byte[b.data.remaining()];b.data.get(buf);
        String text=new String(buf,StandardCharsets.UTF_8);
        if("stop".equals(text)){post(()->fail("投影端已停止投屏"));return;}
        try{
            JSONObject s=new JSONObject(text);
            if(!"stats".equals(s.optString("type")))return;
            int w=s.optInt("width"),h=s.optInt("height");
            String report=w>0&&h>0?String.format(Locale.CHINA,"%d × %d    解码 %.1f 帧/秒    丢帧 %d",w,h,s.optDouble("fps",0),s.optInt("framesDropped",0)):"等待投影端解码";
            post(()->{
                lastReport=SystemClock.elapsedRealtime();
                requestDisplay();
                measure();
                if(sharingSound)owner.soundNotice(playback.notice(s));
                String speeds=captured>=0?"手机采集 "+captured+"  ·  发送 "+sent+" 帧/秒\n":"";
                owner.sampled(w>0?"兼容模式 · 投整屏":"已连接",speeds+report+refreshRate(s)+"\n"+audioState(s));
            });
        }catch(Exception ignored){}
    }
    @Override public void onStateChange(){post(()->{
        if(control!=null && control.state()==DataChannel.State.CLOSED)fail("投影端已结束连接");
        else requestDisplay();
    });}
    public void onIceCandidatesRemoved(IceCandidate[] cs){}
    public void onIceConnectionReceivingChange(boolean b){}
    public void onIceConnectionChange(PeerConnection.IceConnectionState s){}
    public void onSignalingChange(PeerConnection.SignalingState s){}
    public void onDataChannel(DataChannel ch){post(()->{ch.close();ch.dispose();});}
    public void onAddStream(MediaStream s){}
    public void onRemoveStream(MediaStream s){}
    public void onRenegotiationNeeded(){}
    public void onBufferedAmountChange(long n){}
    private void fail(String message){if(!closed)owner.end(message);}
    void close(){
        if(closed)return;
        closed=true;main.removeCallbacksAndMessages(null);pairing.close();code=null;
        if(control!=null){
            control.unregisterObserver();
            if(control.state()==DataChannel.State.OPEN)
                control.send(new DataChannel.Buffer(ByteBuffer.wrap("stop".getBytes(StandardCharsets.UTF_8)),false));
            control.close();control.dispose();control=null;
        }
        if(projection!=null)projection.close();
        if(peer!=null)peer.dispose();
        playback.close();
        if(video!=null)video.dispose();
        if(audio!=null)audio.dispose();
        if(source!=null)source.dispose();
        if(sound!=null)sound.dispose();
        if(factory!=null)factory.dispose();
        if(egl!=null)egl.release();
    }
}
