package local.n3duo.receiver;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;
import org.webrtc.*;

/** All peer lifecycle changes are serialized onto the activity thread. */
final class Stream implements Feed,PeerConnection.Observer, VideoSink, DataChannel.Observer {
    interface View {
        void buffering(Feed session);
        void playing(Feed session);
        void meter(Feed session,boolean enabled);
        void report(Feed session,String detail,JSONObject data);
        void stopped(Feed session,String note);
        void audioState(JSONObject obj);
    }
    private final View view;
    private final ScreenMode display;
    private final VideoSurface screen;
    private final Pairing.Response response;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final AtomicLong frames=new AtomicLong();
    private final long start=SystemClock.elapsedRealtime();
    private volatile int width,height;
    private volatile boolean closed;
    private PeerConnection peer;
    private VideoTrack video;
    private DataChannel control;
    private boolean local,answered;
    private final List<IceCandidate> gathered=new ArrayList<>();
    private long lastAt=start,lastCount,disconnected;
    private boolean hasAudio,receivedVideo;
    private final RtcSound sound=new RtcSound();

    Stream(View v, VideoSurface renderer,Pairing.Response res,ScreenMode mode) {
        view=v; screen=renderer; response=res;display=mode;
    }
    void start(PeerConnectionFactory factory,String offer) {
        PeerConnection.RTCConfiguration cfg=new PeerConnection.RTCConfiguration(Collections.emptyList());
        cfg.sdpSemantics=PeerConnection.SdpSemantics.UNIFIED_PLAN;
        cfg.bundlePolicy=PeerConnection.BundlePolicy.MAXBUNDLE;
        cfg.rtcpMuxPolicy=PeerConnection.RtcpMuxPolicy.REQUIRE;
        cfg.tcpCandidatePolicy=PeerConnection.TcpCandidatePolicy.DISABLED;
        cfg.enableIceGatheringOnAnyAddressPorts=true;
        peer=factory.createPeerConnection(cfg,this);
        if(peer==null) { fail("无法建立连接，请重试"); return; }
        peer.setAudioRecording(false); peer.setAudioPlayout(true);
        peer.setRemoteDescription(new Step(){
            public void onSetSuccess() { post(()->peer.createAnswer(new Step(){
                public void onCreateSuccess(SessionDescription answer) { post(()->peer.setLocalDescription(new Step(){
                    public void onSetSuccess() { post(()->{
                        local=true;
                        if(peer.iceGatheringState()==PeerConnection.IceGatheringState.COMPLETE) reply();
                        ui.postDelayed(()->{if(!closed) reply();},2000);
                    }); }
                },answer)); }
            },new MediaConstraints())); }
        },new SessionDescription(SessionDescription.Type.OFFER,offer));
        ui.postDelayed(this::tick,1000);
    }
    private abstract class Step implements SdpObserver {
        public void onCreateSuccess(SessionDescription d) {}
        public void onSetSuccess() {}
        public void onCreateFailure(String err){ problem(err); }
        public void onSetFailure(String err){ problem(err); }
        private void problem(String err) {
            Log.w("N3Duo","Media negotiation failed: "+err);
            post(()->fail("格式协商失败，请尝试兼容模式"));
        }
    }
    private void post(Runnable task) { ui.post(()->{if(!closed)task.run();}); }
    private void reply() {
        if(!local || answered) return;
        SessionDescription desc=peer.getLocalDescription();
        if(desc==null) return;
        String answer=desc.description;
        if(!answer.contains("a=candidate:") && !gathered.isEmpty()){
            StringBuilder buf=new StringBuilder();int section=-1;
            for(String line:answer.split("\\r?\\n")){
                if(line.startsWith("m="))section++;
                buf.append(line).append("\r\n");
                if(line.startsWith("a=mid:"))for(IceCandidate c:gathered) {
                    if(c.sdpMLineIndex==section)buf.append("a=").append(c.sdp).append("\r\n");
                }
            }
            answer=buf.toString();
        }
        if(!answer.contains("a=candidate:")) {
            if(SystemClock.elapsedRealtime()-start<5000){
                ui.removeCallbacks(recheck);
                ui.postDelayed(recheck,250);
            }else {
                Log.w("N3Duo","No ICE hosts after gathering, events="+gathered.size());
                fail("没有可用的网络地址，请检查局域网");
            }
            return;
        }
        answered=true; response.finish(answer);
    }
    private final Runnable recheck=this::reply;
    @Override public void onAddTrack(RtpReceiver r,MediaStream[] streams) {
        MediaStreamTrack t=r.track();
        post(()->{
            if(t instanceof VideoTrack && video==null) {
                video=(VideoTrack)t; video.setEnabled(true); video.addSink(this);
            } else if(t instanceof AudioTrack) {
                hasAudio=true; t.setEnabled(true);
            }
        });
    }
    @Override public void onFrame(VideoFrame frame) {
        if(closed) return;
        int w=frame.getRotatedWidth(),h=frame.getRotatedHeight();
        if(w!=width || h!=height) {
            width=w;height=h;
            post(()->screen.fit(w,h));
        }
        screen.onFrame(frame);
        if(frames.incrementAndGet()==1) post(()->view.playing(this));
    }
    private void tick() {
        if(closed) return;
        long now=SystemClock.elapsedRealtime(),n=frames.get();
        if(!answered && now-start>9000) { fail("连接超时，请重试");return; }
        // Only extend startup when RTP video actually reached the receiver.
        // Slow MediaCodec initialization must not look like packet loss.
        if(n==0 && now-start>(receivedVideo?35000:20000)) {
            fail(receivedVideo?"已收到视频，但解码未启动。请降低画质或切换编码":"没有收到画面，请检查网络或重新连接");
            return;
        }
        if(disconnected>0 && now-disconnected>11500) { fail("网络已断开，请重新连接");return; }
        double rate=(n-lastCount)*1000.0/Math.max(1,now-lastAt);
        lastAt=now;lastCount=n;
        peer.getStats(stats->post(()->statistics(stats,rate,n)));
        ui.postDelayed(this::tick,1000);
    }
    private void statistics(RTCStatsReport stats,double rate,long n) {
        try {
            JSONObject j=new JSONObject().put("type","stats").put("width",width).put("height",height)
                .put("fps",Math.round(rate*10)/10.0).put("frames",n).put("audio",hasAudio);
            display.describe(j);
            for(RTCStats item:stats.getStatsMap().values()) {
                if(!"inbound-rtp".equals(item.getType())) continue;
                Map<String,Object> m=item.getMembers();
                if("video".equals(m.get("kind"))) {
                    for(String key:new String[]{"framesDecoded","framesDropped","packetsReceived","packetsLost","decoderImplementation","jitter","freezeCount","powerEfficientDecoder"})
                        if(m.containsKey(key)) j.put(key,m.get(key));
                    RTCStats codec=stats.getStatsMap().get(m.get("codecId"));
                    if(codec!=null) j.put("codec",codec.getMembers().get("mimeType"));
                    if(!receivedVideo && j.optLong("packetsReceived",0)>0) {
                        receivedVideo=true;
                        if(frames.get()==0)view.buffering(this);
                    }
                } else if("audio".equals(m.get("kind"))) {
                    j.put("audioPackets",m.get("packetsReceived"));
                    j.put("audioEnergy",m.get("totalAudioEnergy"));
                    long now=SystemClock.elapsedRealtime();
                    double duration=m.get("totalSamplesDuration") instanceof Number?
                        ((Number)m.get("totalSamplesDuration")).doubleValue():0;
                    double level=m.get("audioLevel") instanceof Number?((Number)m.get("audioLevel")).doubleValue():0;
                    sound.observe(now,j.optLong("audioPackets",0),j.optDouble("audioEnergy",0),duration,level);
                    j.put("audible",sound.current(now)).put("recentAudio",sound.recent(now));
                    view.audioState(j);
                }
            }
            String state=!hasAudio?"静音":j.optBoolean("muted")?"音量为零":
                j.optBoolean("audible")?"收到声音":j.optLong("audioPackets")>0?"有音频包":"等待声音";
            String text=width+" × "+height+"    "+String.format(Locale.US,"%.1f",rate)+" 帧/秒    "+
                j.optString("codec","").replace("video/","")+"    "+state+
                "    丢帧 "+j.optInt("framesDropped",0)+"    丢包 "+Math.max(0,j.optInt("packetsLost",0))+
                "    屏幕 "+Math.round(j.optDouble("hz",0))+" Hz";
            view.report(this,text,j);
            if(control!=null && control.state()==DataChannel.State.OPEN && control.bufferedAmount()<16384)
                send(j.toString());
        } catch(Exception e) { Log.w("N3Duo","Stats unavailable",e); }
    }
    private void send(String msg) {
        control.send(new DataChannel.Buffer(ByteBuffer.wrap(msg.getBytes(StandardCharsets.UTF_8)),false));
    }
    @Override public void onDataChannel(DataChannel ch) { post(()->{
        if(!"screen".equals(ch.label()) || control!=null) {ch.close();ch.dispose();return;}
        control=ch;control.registerObserver(this);
    }); }
    @Override public void onMessage(DataChannel.Buffer b) {
        if(b.binary || b.data.remaining()>64) return;
        byte[] bytes=new byte[b.data.remaining()]; b.data.get(bytes);
        String command=new String(bytes,StandardCharsets.UTF_8);
        if("stop".equals(command)) post(()->fail("发送端已停止投屏"));
        else if("meter 1".equals(command)||"meter 0".equals(command)){
            post(()->view.meter(this,command.endsWith("1")));
        }
        else if(command.matches("mode [0-9]{1,4} [0-9]{1,4} [0-9]{1,3}")){
            String[] fields=command.split(" ");
            int w=Integer.parseInt(fields[1]),h=Integer.parseInt(fields[2]),fps=Integer.parseInt(fields[3]);
            post(()->display.request(w,h,fps));
        }
    }
    @Override public void onStateChange() { post(()->{
        if(control!=null && control.state()==DataChannel.State.CLOSED) fail("投屏已结束");
    }); }
    @Override public void onBufferedAmountChange(long previous) {}
    @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {
        if(s==PeerConnection.IceGatheringState.COMPLETE) post(this::reply);
    }
    @Override public void onConnectionChange(PeerConnection.PeerConnectionState s) {
        post(()->{
            switch(s) {
                case CONNECTED: disconnected=0;break;
                case DISCONNECTED: disconnected=SystemClock.elapsedRealtime();break;
                case FAILED:case CLOSED: fail("连接已断开，请重新连接");break;
                default:break;
            }
        });
    }
    @Override public void onSignalingChange(PeerConnection.SignalingState state) {}
    @Override public void onIceCandidate(IceCandidate c) {
        post(()->{
            if(!answered && c.sdp!=null && c.sdp.startsWith("candidate:")) gathered.add(c);
        });
    }
    @Override public void onIceCandidatesRemoved(IceCandidate[] c) {}
    @Override public void onIceConnectionReceivingChange(boolean r) {}
    @Override public void onIceConnectionChange(PeerConnection.IceConnectionState s) {}
    @Override public void onAddStream(MediaStream s) {}
    @Override public void onRemoveStream(MediaStream s) {}
    @Override public void onRenegotiationNeeded() {}
    private void fail(String note) { if(!closed) view.stopped(this,note); }
    @Override public void close() {
        if(closed) return;
        closed=true;ui.removeCallbacksAndMessages(null);
        if(!answered) response.finish(null);
        if(control!=null) {
            if(control.state()==DataChannel.State.OPEN) send("stop");
            control.unregisterObserver();control.close();control.dispose();control=null;
        }
        if(video!=null){video.removeSink(this);video=null;}
        if(peer!=null){peer.dispose();peer=null;}
        screen.clearImage();
    }
}
