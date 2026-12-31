package local.n3duo.receiver;

import android.app.Activity;
import android.content.Context;
import android.graphics.*;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.*;
import android.util.Log;
import android.view.*;
import android.widget.FrameLayout;
import org.webrtc.*;
import org.webrtc.audio.JavaAudioDeviceModule;
import org.json.JSONObject;

public final class Receiver extends Activity implements Pairing.View, Stream.View {
    private static boolean initialized;
    private EglBase egl;
    private MotionWarmup warmup;
    private PeerConnectionFactory factory;
    private VideoSurface video;
    private boolean videoReady;
    private DirectSurface directVideo;
    private ScreenMode fastMode;
    private ScreenMode display;
    private Panel panel;
    private Pairing server;
    private Advertisement advertisement;
    private Feed session;
    private AudioManager audio;
    private boolean audioFocus;
    private final AudioManager.OnAudioFocusChangeListener focus=change->{
        if(change==AudioManager.AUDIOFOCUS_LOSS && session!=null)
            finishCast("播放已停止");
    };
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        audio=(AudioManager)getSystemService(Context.AUDIO_SERVICE);
        immersive();
        FrameLayout base=new FrameLayout(this);
        base.setBackgroundColor(Color.BLACK);
        video=new VideoSurface(this);
        video.setVisibility(View.GONE);
        display=new ScreenMode(this,video);
        FrameLayout.LayoutParams size=new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER);
        base.addView(video,size);
        directVideo=new DirectSurface(this);
        directVideo.setVisibility(View.GONE);
        fastMode=new ScreenMode(this,directVideo);
        base.addView(directVideo,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        panel=new Panel(this);
        panel.display=display.summary();
        base.addView(panel,new FrameLayout.LayoutParams(-1,-1));
        panel.setOnClickListener(v->action());
        setContentView(base);
        try {
            egl=EglBase.create();
        } catch(RuntimeException | LinkageError e) {
            Log.e("N3Duo","Playback setup",e);
            panel.error=true;panel.note="设备无法启动解码器，请按返回退出";panel.invalidate();
        }
    }
    // Direct sessions need EGL but no WebRTC peer, codec factory or audio
    // device module. Initialize them on the first compatibility request.
    private void prepareCompatibility(){
        if(factory!=null)return;
        if(!initialized) {
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions
                .builder(getApplicationContext()).setEnableInternalTracer(false).createInitializationOptions());
            initialized=true;
        }
        if(!videoReady){video.init(egl.getEglBaseContext());videoReady=true;}
        JavaAudioDeviceModule adm=JavaAudioDeviceModule.builder(getApplicationContext())
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setUseStereoOutput(true).setEnableVolumeLogger(false).createAudioDeviceModule();
        adm.setAudioRecordEnabled(false);
        try {
            PeerConnectionFactory.Options options=new PeerConnectionFactory.Options();
            options.disableNetworkMonitor=true;
            factory=PeerConnectionFactory.builder().setOptions(options).setVideoDecoderFactory(
                new DefaultVideoDecoderFactory(egl.getEglBaseContext()))
                .setAudioDeviceModule(adm).createPeerConnectionFactory();
        } finally { adm.release(); }
    }
    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN|
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus); if(focus) immersive();
    }
    private void prepareMotion(){
        if(server!=null && warmup==null)warmup=new MotionWarmup(egl.getEglBaseContext(),getAssets());
    }
    @Override protected void onStart() {
        super.onStart();
        if(egl!=null){
            listen();
            // Give the entry screen its first traversal, then warm up
            // while pairing is still being prepared.
            panel.post(this::prepareMotion);
        }
    }
    private void listen() {
        if(server!=null) server.close();
        panel.reset();
        server=new Pairing(this,this);
        server.start();
    }
    @Override protected void onStop() {
        unpublish();
        Pairing old=server; server=null;
        if(old!=null)old.close();
        finishCast("");
        super.onStop();
    }
    @Override protected void onDestroy() {
        if(warmup!=null)warmup.close();
        if(factory!=null)factory.dispose();
        if(videoReady)video.release();
        if(egl!=null)egl.release();
        super.onDestroy();
    }
    @Override public void address(Pairing s,String ip,String code,String note) {
        runOnUiThread(()->{
            if(s!=server || session!=null) return;
            panel.reset();panel.ip=ip;panel.code=code;panel.note=note;panel.display=display.summary();panel.invalidate();
            if(advertisement==null) advertisement=new Advertisement(this);
            prepareMotion();
        });
    }
    private void unpublish(){
        if(advertisement!=null){advertisement.close();advertisement=null;}
    }
    @Override public void error(Pairing s,String note) {
        runOnUiThread(()->{
            if(s!=server) return;
            unpublish();panel.error=true;panel.note=note;panel.invalidate();
        });
    }
    @Override public void request(Pairing s,String offer,Pairing.Response answer) {
        runOnUiThread(()->{
            if(s!=server || session!=null) {answer.finish(null);return;}
            unpublish();panel.note="正在连接发送端";panel.code="••••  ••••";panel.connecting=true;panel.invalidate();
            try {
                prepareCompatibility();video.setVisibility(View.VISIBLE);
                if(offer.contains("m=audio "))
                    audioFocus=audio.requestAudioFocus(focus,AudioManager.STREAM_MUSIC,AudioManager.AUDIOFOCUS_GAIN)
                        ==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
                Stream rtc=new Stream(this,video,answer,display);
                session=rtc;rtc.start(factory,offer);
            } catch(RuntimeException|LinkageError e) {
                Log.e("N3Duo","Connection setup",e);
                answer.finish(null); finishCast("无法连接，请重试");
            }
        });
    }
    @Override public void direct(Pairing serverRef,DirectReceiver incoming){
        runOnUiThread(()->{
            if(serverRef!=server || session!=null){incoming.close();return;}
            if(incoming.expired){incoming.close();server.renew("连接已超时，请重新配对");return;}
            session=incoming;
            unpublish();panel.note="低延迟直连 · 正在准备画面";panel.code="••••  ••••";panel.connecting=true;panel.invalidate();
            try{
                if(incoming.audio)audioFocus=audio.requestAudioFocus(focus,AudioManager.STREAM_MUSIC,AudioManager.AUDIOFOCUS_GAIN)
                    ==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
                video.setVisibility(View.GONE);
                incoming.attach(directVideo,fastMode,warmup);
            }catch(RuntimeException e){finishCast("无法启动低延迟画面，请切换兼容模式");}
        });
    }
    @Override public void audioState(JSONObject j){
        try{
            j.put("muted",audio.getStreamVolume(AudioManager.STREAM_MUSIC)==0 || audio.isStreamMute(AudioManager.STREAM_MUSIC));
            j.put("focus",audioFocus);
        }catch(Exception ignored){}
    }
    @Override public void buffering(Feed s) {
        if(s==session && !panel.playing){panel.note="已收到视频，正在启动解码";panel.invalidate();}
    }
    @Override public void playing(Feed s) {
        if(s==session){panel.playing=true;panel.invalidate();}
    }
    @Override public void meter(Feed s,boolean on) {
        if(s==session){panel.meter=on;panel.invalidate();}
    }
    @Override public void report(Feed s,String message,JSONObject data) {
        if(s!=session)return;
        panel.stats=message;
        panel.hz=data.optDouble("hz",0);
        panel.fps=data.optDouble("originalFps",data.optDouble("fps",0));
        panel.light=data.optBoolean("motionLight");
        panel.prepared=data.optBoolean("motionReady");
        panel.goal=data.optInt("motionGoal");
        panel.received=data.optDouble("inputFps",-1);
        panel.decoded=data.optDouble("decodedFps",-1);
        panel.motion=data.optInt("motionState",-1);
        panel.output=data.optDouble("outputFps",0);
        panel.presented=data.optDouble("presentFps",-1);
        panel.extra=data.optDouble("extraFps",0);
        try{data.put("meter",panel.meter);}catch(Exception ignored){}
        if(panel.info||panel.meter)panel.invalidate();
    }
    @Override public void stopped(Feed s,String note) {if(s==session)finishCast(note);}
    private void finishCast(String note) {
        Feed old=session;session=null;
        if(old!=null)old.close();
        if(old instanceof DirectReceiver){
            fastMode.reset();directVideo.clearImage();
        }else{
            display.reset();
            video.setVisibility(View.GONE);
        }
        if(audioFocus) {audio.abandonAudioFocus(focus);audioFocus=false;}
        panel.reset();
        if(server!=null)server.renew(note);
    }
    private void action() {
        if(panel.playing) {panel.info=!panel.info;panel.invalidate();}
        else if(session==null && egl!=null) listen();
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int key=event.getKeyCode();
        if(panel.playing && key==KeyEvent.KEYCODE_DPAD_UP){
            if(event.getAction()==KeyEvent.ACTION_DOWN && event.getRepeatCount()==0)meter(session,!panel.meter);
            return true;
        }
        if(key==KeyEvent.KEYCODE_DPAD_CENTER || key==KeyEvent.KEYCODE_ENTER ||
           key==KeyEvent.KEYCODE_NUMPAD_ENTER || key==KeyEvent.KEYCODE_MENU) {
            if(event.getAction()==KeyEvent.ACTION_DOWN && event.getRepeatCount()==0) action();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }
    @Override public void onBackPressed() {
        if(session!=null) finishCast("已停止投屏");
        else finish();
    }

    /** One 1280×720 design grid scales to the TV's safe area. */
    private static final class Panel extends View {
        static final int WHITE=0xfff0f6ff,MUTED=0xffa7b8ca,ACCENT=0xff74edce,INK=0xff0a171d;
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Typeface heavy=Typeface.create("sans-serif",Typeface.BOLD);
        private final Typeface regular=Typeface.create("sans-serif",Typeface.NORMAL);
        boolean error,connecting,playing,info,meter;
        double hz,fps,received=-1,decoded=-1,output,extra,presented=-1;
        int motion=-1,goal;
        boolean light,prepared;
        String note,ip,code,stats,display="";
        Panel(Context c) {super(c);reset();}
        void reset() {
            error=connecting=playing=info=meter=false;hz=fps=extra=output=0;received=decoded=presented=-1;motion=-1;goal=0;light=prepared=false;
            note="正在准备接收";ip="—";code="····  ····";stats="";invalidate();
        }
        private void rect(Canvas c,float x,float y,float w,float h,float r,int color){
            p.setStyle(Paint.Style.FILL);p.setColor(color);c.drawRoundRect(x,y,x+w,y+h,r,r,p);
        }
        private void label(Canvas c,String s,float x,float y,float size,int color,boolean bold) {
            p.setStyle(Paint.Style.FILL);p.setTypeface(bold?heavy:regular);p.setTextSize(size);
            p.setColor(color);c.drawText(s,x,y,p);
        }
        private void step(Canvas c,int num,String text,int y) {
            rect(c,82,y-24,33,33,17,0xff153639);
            label(c,""+num,93,y,19,ACCENT,true);
            label(c,text,134,y+1,23,WHITE,false);
        }
        private void rate(Canvas c,String title,double value,int y,boolean display){
            label(c,title,1015,y,17,MUTED,false);
            p.setTextAlign(Paint.Align.RIGHT);
            String number=value<0||display&&value==0?"检测中":
                String.format(java.util.Locale.US,display?"%.1f Hz":"%.1f 帧/秒",value);
            label(c,number,1207,y+1,display?24:21,display?ACCENT:WHITE,true);
            p.setTextAlign(Paint.Align.LEFT);
        }
        @Override protected void onDraw(Canvas c) {
            float scale=Math.min(getWidth()/1280f,getHeight()/720f);
            if(!playing)c.drawColor(0xff09121d);
            c.save(); c.translate((getWidth()-1280*scale)/2,(getHeight()-720*scale)/2);c.scale(scale,scale);
            if(playing) {
                if(info) {
                    rect(c,52,38,1176,68,14,0xe60b1723);
                    label(c,"映页",75,81,23,ACCENT,true);
                    label(c,stats,160,81,19,WHITE,false);
                    label(c,"确定  隐藏",1090,80,17,MUTED,false);
                }
                if(meter){
                    int y=info?117:35;
                    boolean detailed=received>=0&&decoded>=0;
                    int h=detailed?motion<0?145:motion==1?264:175:84;
                    rect(c,982,y,248,h,14,0xe6091924);
                    rect(c,998,y+16,4,h-32,2,ACCENT);
                    rate(c,"显示",hz,y+33,true);
                    if(detailed){
                        rate(c,"接收",received,y+63,false);
                        rate(c,"解码",decoded,y+93,false);
                        rate(c,motion>=0?"原图":"提交",fps,y+123,false);
                        if(motion==1){
                            rate(c,"补帧",extra,y+153,false);
                            rate(c,"提交",output,y+183,false);
                            if(presented>=0)rate(c,"呈现",presented,y+213,false);
                            else label(c,"系统呈现  ·  无读数",1015,y+213,16,MUTED,false);
                            label(c,(light?"轻量":"标准")+"补帧  ·  上限 "+goal,1015,y+242,16,ACCENT,false);
                        }else if(motion>=0)label(c,motion==2?"已回退原生直连":prepared?"等待连续画面":"原图先行 · 补帧预热中",1015,y+153,17,MUTED,false);
                    }else rate(c,"解码",fps,y+64,false);
                }
                c.restore();return;
            }
            p.setShader(new RadialGradient(1025,308,635,0xff143642,0xff09121d,Shader.TileMode.CLAMP));
            c.drawRect(0,0,1280,720,p);p.setShader(null);
            rect(c,80,57,52,43,12,ACCENT);
            rect(c,91,68,31,20,4,INK);rect(c,94,71,25,14,2,ACCENT);rect(c,99,90,15,3,2,INK);
            label(c,"映页",149,91,31,WHITE,true);
            label(c,"N3   DUO     1.6.3",232,89,18,ACCENT,true);
            p.setTextAlign(Paint.Align.RIGHT);
            label(c,display,1190,89,19,MUTED,false);
            p.setTextAlign(Paint.Align.LEFT);
            label(c,"连接这台投影仪",80,244,50,WHITE,true);
            step(c,1,"在手机或电脑上打开「映页」",322);
            step(c,2,"核对投影地址，输入右侧配对码",385);
            step(c,3,"选择标签页、窗口或整个屏幕",448);
            label(c,"请将两台设备连接到同一局域网。",82,527,20,MUTED,false);
            rect(c,630,168,570,373,30,0xff274550);
            rect(c,631,169,568,371,29,0xff101f2d);
            label(c,"配对码",683,240,23,MUTED,false);
            label(c,code,678,331,77,ACCENT,true);
            rect(c,683,375,463,1,0,0xff294052);
            label(c,"投影地址",683,431,20,MUTED,false);
            label(c,ip,682,485,35,WHITE,true);
            rect(c,82,603,1116,1,0,0xff253344);
            int color=error ? 0xffffaf91 : ACCENT;
            rect(c,83,647,12,12,6,color);
            label(c,note,111,660,20,color,false);
            label(c,connecting?"返回   取消连接":"确定   刷新配对码        返回   退出",connecting?1035:867,660,19,MUTED,false);
            c.restore();
        }
    }
}
