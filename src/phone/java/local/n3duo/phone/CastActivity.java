package local.n3duo.phone;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.ClipboardManager;
import android.content.pm.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.projection.*;
import android.os.*;
import android.text.*;
import android.text.method.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.io.IOException;
import java.util.*;

public final class CastActivity extends Activity implements CastService.Observer {
    static final int BG=0xff09131e,CARD=0xff112232,BORDER=0xff263e4f,ACCENT=0xff7de7c8,
        TEXT=0xfff2f7fc,MUTED=0xffabbed0,INK=0xff082321,WARN=0xffffba98;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final LinkedHashSet<String> found=new LinkedHashSet<>();
    private ScrollView scroll;
    private LinearLayout page,form,selector,live;
    private TextView tip,search,primary,soundHelp,qualityBtn,headline,readout,foot,testAudio;
    private Switch audio,meter,motion;
    private TextView motionHelp,measure;
    private Dialog testDialog;
    private TextView refresh,systemLink,copyStats;
    private LinearLayout extraTools;
    private boolean openWhenStopped;
    private EditText ip,pin;
    private Finder finder;
    private int quality=1,peak=60;
    private boolean waiting,started,videoMode;
    private static final int NOTIFY=111,SOUND=112,SCREEN=113,FILE=114;
    private LinearLayout videoForm;
    private TextView screenTab,fileTab,videoTip,selectDevice,pick,sample,liveTip;
    private Thread lookup;
    private Renderer selected;
    private android.net.Uri selectedFile;
    private boolean demo;
    private final Runnable endSearch=()->stopSearch(true);
    private int dp(int n){return Math.round(getResources().getDisplayMetrics().density*n);}
    private GradientDrawable surface(int color,int r,int outline){
        GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(r));
        if(outline!=0)g.setStroke(dp(1),outline);
        return g;
    }
    private Drawable button(int bg,int r){
        return new RippleDrawable(android.content.res.ColorStateList.valueOf(0x3384cfff),surface(bg,r,0),null);
    }
    private <T extends View> T add(LinearLayout parent,T child,int w,int h,int gap,float weight){
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(w>=0?dp(w):w,h>=0?dp(h):h,weight);
        p.topMargin=dp(gap);parent.addView(child,p);return child;
    }
    private LinearLayout group(LinearLayout parent,boolean row,int gap){
        LinearLayout x=new LinearLayout(this);x.setOrientation(row?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        if(row)x.setGravity(Gravity.CENTER_VERTICAL);
        if(parent!=null)add(parent,x,-1,-2,gap,0);return x;
    }
    private LinearLayout card(LinearLayout parent,int gap){
        LinearLayout c=group(parent,false,gap);
        c.setPadding(dp(17),dp(13),dp(17),dp(16));c.setBackground(surface(CARD,20,BORDER));return c;
    }
    private TextView label(String t,int size,int col,boolean bold){
        TextView x=new TextView(this);x.setText(t);x.setTextSize(size);x.setTextColor(col);
        x.setIncludeFontPadding(false);x.setLineSpacing(dp(3),1);
        if(bold)x.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL),Typeface.BOLD);
        return x;
    }
    private TextView line(LinearLayout parent,String text,int size,int color,int gap,boolean bold){
        return add(parent,label(text,size,color,bold),-1,-2,gap,0);
    }
    private TextView action(LinearLayout parent,String text,int gap,int bg,int fg){
        TextView b=add(parent,label(text,17,fg,true),-1,-2,gap,0);
        b.setMinHeight(dp(54));b.setPadding(dp(10),dp(8),dp(10),dp(8));b.setGravity(Gravity.CENTER);
        b.setBackground(button(bg,16));b.setFocusable(true);return b;
    }
    private EditText field(LinearLayout parent,String hint,boolean secret){
        EditText x=new EditText(this);x.setSingleLine();x.setTextColor(TEXT);x.setHintTextColor(0xff8299af);
        x.setTextSize(secret?21:18);x.setPadding(dp(13),dp(9),dp(10),dp(9));
        x.setGravity(Gravity.CENTER_VERTICAL);
        x.setHint(hint);x.setBackground(surface(BG,12,BORDER));x.setMinHeight(dp(48));
        x.setInputType(InputType.TYPE_CLASS_NUMBER|(secret?InputType.TYPE_NUMBER_VARIATION_PASSWORD:InputType.TYPE_NUMBER_FLAG_DECIMAL));
        if(!secret)x.setKeyListener(DigitsKeyListener.getInstance("0123456789."));
        if(secret){
            x.setTransformationMethod(PasswordTransformationMethod.getInstance());x.setLetterSpacing(.10f);
            x.setSaveEnabled(false);
            if(Build.VERSION.SDK_INT>=26)x.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        }
        x.setFilters(new InputFilter[]{new InputFilter.LengthFilter(secret?8:15)});
        x.setImeOptions(secret?EditorInfo.IME_ACTION_DONE:EditorInfo.IME_ACTION_NEXT);
        x.setContentDescription(secret?"投影配对码":"投影地址");
        return add(parent,x,-1,-2,7,0);
    }
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN|WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        scroll=new ScrollView(this);scroll.setBackgroundColor(BG);scroll.setFillViewport(true);
        if(Build.VERSION.SDK_INT>=30){
            getWindow().setDecorFitsSystemWindows(false);
            scroll.setOnApplyWindowInsetsListener((v,in)->{
                Insets p=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
                v.setPadding(p.left,p.top,p.right,p.bottom);return in;
            });
        }
        page=group(null,false,0);page.setFocusableInTouchMode(true);
        scroll.addView(page,new FrameLayout.LayoutParams(-1,-2));
        pad();setContentView(scroll);
        LinearLayout head=group(page,true,0);
        ImageView icon=add(head,new ImageView(this),32,32,0,0);icon.setImageResource(getApplicationInfo().icon);
        add(head,label("  映页",21,TEXT,true),0,-2,0,1);
        TextView mark=add(head,label("N3 DUO    1.6.3",12,ACCENT,true),-2,-2,0,0);
        mark.setLetterSpacing(.10f);
        selector=group(page,true,18);
        selector.setPadding(dp(4),dp(4),dp(4),dp(4));selector.setBackground(surface(CARD,16,BORDER));
        screenTab=tab("投整屏",false);fileTab=tab("投视频",true);
        form=group(page,false,17);
        line(form,"投射整个手机屏幕",25,TEXT,0,true);
        line(form,"在 N3 打开「映页」，将手机连到同一路由器。",14,MUTED,7,false);
        LinearLayout device=card(form,15);
        LinearLayout r=group(device,true,0);
        add(r,label("投影地址",14,TEXT,true),0,-2,0,1);
        search=add(r,label("自动查找",14,ACCENT,true),-2,-2,0,0);
        search.setBackground(button(0xff17333c,12));search.setGravity(Gravity.CENTER);
        search.setMinHeight(dp(36));search.setPadding(dp(12),dp(4),dp(12),dp(4));
        search.setOnClickListener(v->discover(false));
        ip=field(device,"手动填写投影上的地址",false);
        ip.setText(pref().getString("ip",""));
        line(device,"8 位配对码",14,TEXT,14,true);
        pin=field(device,"输入投影上的数字",true);
        pin.setOnEditorActionListener((v,id,event)->{if(id==EditorInfo.IME_ACTION_DONE){hideKeys();return true;}return false;});
        LinearLayout opts=card(form,12);
        peak=FastCapture.peak(this);
        quality=pref().getInt("profile12",Quality.preferred(peak));
        if(quality<0 || quality>=Quality.count(peak))quality=Quality.preferred(peak);
        qualityBtn=line(opts,"",15,TEXT,0,true);qualityBtn.setGravity(Gravity.CENTER_VERTICAL);
        qualityBtn.setMinHeight(dp(39));qualityBtn.setBackground(button(CARD,6));
        qualityBtn.setOnClickListener(v->chooseQuality());
        motion=add(opts,new Switch(this),-1,-2,6,0);
        motion.setText("运动补帧 · 最高 240 帧");motion.setTextColor(TEXT);motion.setTextSize(15);
        motion.setMinHeight(dp(40));motion.setSwitchPadding(dp(10));
        motion.setChecked(pref().getBoolean("motion161",true));
        motion.setOnCheckedChangeListener((v,enabled)->{
            pref().edit().putBoolean("motion161",enabled).apply();showQuality();
        });
        motionHelp=line(opts,"",13,MUTED,1,false);showQuality();
        add(opts,new View(this),-1,1,7,0).setBackgroundColor(BORDER);
        audio=add(opts,new Switch(this),-1,-2,8,0);
        audio.setText("共享设备内部声音");audio.setTextColor(TEXT);audio.setTextSize(15);
        audio.setMinHeight(dp(40));audio.setSwitchPadding(dp(12));
        audio.setEnabled(Build.VERSION.SDK_INT>=29);
        audio.setChecked(Build.VERSION.SDK_INT>=29 && pref().getBoolean("sharePlayback",false));
        audio.setOnCheckedChangeListener((v,b1)->{
            pref().edit().putBoolean("sharePlayback",b1).apply();audioHelp();
        });
        soundHelp=line(opts,"",13,MUTED,1,false);audioHelp();
        tip=line(form,"",13,ACCENT,12,false);tip.setMinHeight(dp(20));
        primary=action(form,"开始整屏投影",9,ACCENT,INK);primary.setOnClickListener(v->validate());
        foot=line(form,"共享时，通知和切换后的应用也会显示。请先收好隐私内容。可从通知栏停止投屏。",13,MUTED,12,false);
        TextView fallback=action(form,"声音受限？试用系统投屏",12,0xff17333c,ACCENT);
        fallback.setTextSize(15);fallback.setOnClickListener(v->chooseSystemCast());
        setupVideo();
        live=group(page,false,12);
        LinearLayout panel=card(live,0);
        LinearLayout statusRow=group(panel,true,0);
        add(statusRow,label("●   局域网投屏",13,ACCENT,true),0,-2,0,1);
        measure=add(statusRow,label("流畅度自检",13,ACCENT,true),-2,-2,0,0);
        measure.setGravity(Gravity.CENTER);measure.setMinHeight(dp(44));
        measure.setPadding(dp(10),dp(6),dp(10),dp(6));
        measure.setBackground(button(0xff173d42,13));measure.setFocusable(true);
        measure.setOnClickListener(v->smoothTest());
        headline=line(panel,"",24,TEXT,9,true);
        readout=line(panel,"",15,MUTED,11,false);
        readout.setMinHeight(dp(60));readout.setLineSpacing(dp(6),1);
        meter=add(panel,new Switch(this),-1,-2,8,0);
        meter.setText("在投影上显示刷新率");meter.setTextSize(15);meter.setTextColor(TEXT);
        meter.setMinHeight(dp(46));meter.setSwitchPadding(dp(10));
        meter.setOnClickListener(v->command(CastService.METER));
        LinearLayout tools=group(live,true,12);
        testAudio=action(tools,"声音诊断",0,0xff173d42,ACCENT);
        testAudio.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        testAudio.setOnClickListener(v->showSoundTools());
        refresh=action(tools,"刷新画面",0,0xff1b3448,TEXT);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);p.leftMargin=dp(8);
        refresh.setLayoutParams(p);refresh.setOnClickListener(v->command(CastService.REFRESH));
        action(live,"停止投屏",12,0xffffc3ae,0xff451e18).setOnClickListener(v->command(CastService.STOP));
        extraTools=group(live,true,12);
        copyStats=action(extraTools,"复制诊断",0,0xff1b3448,TEXT);
        copyStats.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        copyStats.setTextSize(15);copyStats.setOnClickListener(v->copyDiagnostics());
        systemLink=action(extraTools,"试用系统投屏",0,0xff17333c,ACCENT);
        LinearLayout.LayoutParams right=new LinearLayout.LayoutParams(0,-2,1);right.leftMargin=dp(8);
        systemLink.setLayoutParams(right);
        systemLink.setTextSize(15);systemLink.setOnClickListener(v->chooseSystemCast());
        liveTip=line(live,"",14,MUTED,14,false);
        page.requestFocus();switchMode(CastService.active && CastService.fileMode);changed();
    }
    private void command(String action){
        if(!CastService.active)return;
        Intent i=new Intent(this,CastService.class).setAction(action);
        if(CastService.METER.equals(action))i.putExtra("enabled",meter.isChecked());
        startService(i);
    }
    private void smoothTest(){
        if(!CastService.active || !CastService.directSession || testDialog!=null)return;
        String[] labels={"15 秒  ·  快速检查","60 秒  ·  连续测试","5 分钟  ·  检查长时间掉帧"};
        new AlertDialog.Builder(this).setTitle("流畅度自检").setItems(labels,(d,n)->
            smoothTest(n==1?SmoothRun.SUSTAINED:n==2?SmoothRun.SOAK:SmoothRun.DURATION))
            .setNegativeButton("取消",null).show();
    }
    private void smoothTest(long duration){
        if(!CastService.active || !CastService.directSession || testDialog!=null)return;
        final Dialog dialog=testDialog=new Dialog(this,android.R.style.Theme_Material_NoActionBar);
        Window window=dialog.getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        window.setStatusBarColor(BG);window.setNavigationBarColor(BG);
        ScrollView sheet=new ScrollView(this);
        sheet.setBackgroundColor(BG);sheet.setFillViewport(true);
        if(Build.VERSION.SDK_INT>=30){
            window.setDecorFitsSystemWindows(false);
            sheet.setOnApplyWindowInsetsListener((v,in)->{
                Insets pad=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                v.setPadding(pad.left,pad.top,pad.right,pad.bottom);return in;
            });
        }
        LinearLayout body=group(null,false,0);
        body.setPadding(dp(20),dp(20),dp(20),dp(18));
        sheet.addView(body,new FrameLayout.LayoutParams(-1,-2));
        line(body,"映页   /   流畅度自检",14,ACCENT,0,true);
        TextView title=line(body,"准备测试",24,TEXT,12,true);
        long start=SystemClock.elapsedRealtime();
        SmoothRun run=new SmoothRun(start,duration);
        MotionPattern pattern=add(body,new MotionPattern(this,start,duration),-1,200,18,1);
        TextView results=line(body,"等待投影端读数",16,TEXT,16,true);
        TextView note=line(body,"保持本页打开，尽量不要旋转手机。测试图无声，会随整屏一起投出。",14,MUTED,10,false);
        TextView done=action(body,"结束自检",18,0xff173d42,ACCENT);
        done.setOnClickListener(v->dialog.dismiss());
        TextView copy=action(body,"复制诊断与结果",10,ACCENT,INK);
        copy.setVisibility(View.GONE);copy.setOnClickListener(v->copyDiagnostics());
        dialog.setContentView(sheet);
        WindowManager.LayoutParams params=window.getAttributes();
        params.preferredRefreshRate=peak;
        window.setAttributes(params);
        CastService.smoothResult="";
        Runnable tick=new Runnable(){public void run(){
            if(testDialog!=dialog || !dialog.isShowing())return;
            long remaining=duration-(SystemClock.elapsedRealtime()-start);
            SmoothRun.Sample row=CastService.liveSample;
            run.add(row);
            if(remaining<=0){
                pattern.finish(run);
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                WindowManager.LayoutParams p=window.getAttributes();p.preferredRefreshRate=0;window.setAttributes(p);
                title.setText("自检结束");
                String report=run.report();
                CastService.smoothResult=(duration/1000)+" 秒流畅度自检\n"+report;
                results.setText(report);
                note.setText("略过前 2 秒。系统呈现按 Android 返回的时间统计，包含补帧，无法核实光学输出。回执不含触控、补帧和投影显示时间。");
                done.setText("返回投屏");copy.setVisibility(View.VISIBLE);
                sheet.scrollTo(0,0);return;
            }
            title.setText("持续滚动   "+((remaining+999)/1000)+" 秒");
            if(row!=null && row.time>=start){
                String status=String.format(Locale.CHINA,"手机采集 %d  ·  投影提交 %.1f 帧/秒",row.captured,row.total);
                if(row.screen!=null)status+=String.format(Locale.CHINA,"\n系统呈现 %.1f  ·  最大间隔 %.1f ms",row.screen.rate(),row.screen.gap);
                else if(row.state==1)status+="\n等待系统呈现时间";
                results.setText(status);
            }
            main.postDelayed(this,Math.min(remaining,250));
        }};
        dialog.setOnDismissListener(d->{main.removeCallbacks(tick);if(testDialog==dialog)testDialog=null;});
        dialog.show();main.post(tick);
    }
    private void copyDiagnostics(){
        String text=CastService.diagnostics();
        if(text.isEmpty()){
            Toast.makeText(this,"正在等待投影回执",Toast.LENGTH_SHORT).show();return;
        }
        try{
            ClipboardManager cm=getSystemService(ClipboardManager.class);
            cm.setPrimaryClip(ClipData.newPlainText("映页投屏诊断",text));
            if(Build.VERSION.SDK_INT<33)
                Toast.makeText(this,"已复制帧率与声音状态，不含画面和配对码",Toast.LENGTH_SHORT).show();
        }catch(RuntimeException e){
            Toast.makeText(this,"无法复制，请查看上方的投屏状态",Toast.LENGTH_SHORT).show();
        }
    }
    private void showSoundTools(){
        if(!CastService.active || !CastService.testable)return;
        String[] options={"内录自检　手机播放两声并检测","投影试音　只给投影端发两声","重连内录　保留当前画面","打开系统投屏设置"};
        new AlertDialog.Builder(this).setTitle("声音诊断").setItems(options,(d,n)->{
            if(n==0){
                new AlertDialog.Builder(this).setTitle("检查手机内录？")
                    .setMessage("请先暂停其他媒体，调低手机和投影音量。手机会播放两声短音，映页检查能否从系统内部声音采到它们。投影端也可能响，不会打开麦克风。")
                    .setPositiveButton("播放并检测",(v,id)->command(CastService.CHECK))
                    .setNegativeButton("取消",null).show();
            }else if(n==1)command(CastService.TEST);
            else if(n==2){
                command(CastService.RETRY);
                Toast.makeText(this,"正在重新连接内部声音",Toast.LENGTH_SHORT).show();
            }else chooseSystemCast();
        }).setNegativeButton("关闭",null).show();
    }
    private void chooseSystemCast(){
        if(waiting)return;
        boolean active=CastService.active;
        new AlertDialog.Builder(this).setTitle("试用手机系统投屏")
            .setMessage((active?"继续会先停止本次映页共享。":"")+
                "在投影仪上打开支持安卓同屏的系统接收功能，再从手机设置中选择设备。系统会自行处理声音，效果取决于双方支持的协议和播放应用。映页不会自动投放。")
            .setPositiveButton(active?"停止并打开设置":"打开设置",(d,n)->{
                if(CastService.active){openWhenStopped=true;command(CastService.STOP);}
                else openCastSettings();
            }).setNegativeButton("取消",null).show();
    }
    private void openCastSettings(){
        stopSearch(false);
        try{
            startActivity(new Intent(android.provider.Settings.ACTION_CAST_SETTINGS));return;
        }catch(ActivityNotFoundException|SecurityException ignored){}
        Toast.makeText(this,"请在系统设置中搜索「投屏」或「无线显示」",Toast.LENGTH_LONG).show();
        for(String action:new String[]{android.provider.Settings.ACTION_WIRELESS_SETTINGS,android.provider.Settings.ACTION_SETTINGS}){
            try{startActivity(new Intent(action));return;}
            catch(ActivityNotFoundException|SecurityException ignored){}
        }
    }
    private TextView tab(String label,boolean movie){
        TextView t=add(selector,label(label,15,TEXT,true),0,-2,0,1);
        t.setGravity(Gravity.CENTER);t.setMinHeight(dp(42));t.setOnClickListener(v->switchMode(movie));return t;
    }
    private void switchMode(boolean movie){
        if(waiting || CastService.active)return;
        hideKeys();videoMode=movie;
        screenTab.setBackground(button(movie?CARD:0xff225049,12));screenTab.setTextColor(movie?MUTED:ACCENT);
        fileTab.setBackground(button(movie?0xff225049:CARD,12));fileTab.setTextColor(movie?ACCENT:MUTED);
        videoForm.setVisibility(movie?View.VISIBLE:View.GONE);form.setVisibility(movie?View.GONE:View.VISIBLE);
        if(movie)stopSearch(false);
        else if(started && ip.length()==0)discover(false);
        scroll.scrollTo(0,0);
    }
    private void setupVideo(){
        videoForm=group(page,false,17);
        line(videoForm,"交给 N3 播放原片",25,TEXT,0,true);
        line(videoForm,"退出投影端「映页」，打开「坚果投屏」。此模式只发送视频，手机可以继续使用。",14,MUTED,7,false);
        LinearLayout dev=card(videoForm,16);
        line(dev,"系统播放器   ·   DLNA",13,ACCENT,3,true);
        selectDevice=action(dev,"查找坚果投影仪",12,0xff1b3a47,TEXT);
        selectDevice.setOnClickListener(v->lookForPlayers());
        videoTip=line(dev,"请连接投影仪所在的 Wi-Fi",13,MUTED,12,false);
        pick=action(videoForm,"选择手机里的 MP4",17,ACCENT,INK);
        pick.setOnClickListener(v->{
            if(!hasDevice())return;
            try {
                Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/mp4").addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_LOCAL_ONLY,true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivityForResult(i,FILE);
            }catch(RuntimeException e){videoTip.setText("无法打开系统文件选择器");}
        });
        LinearLayout test=card(videoForm,18);
        line(test,"运动补偿对照",17,TEXT,2,true);
        line(test,"3840 × 2160   ·   24 帧/秒   ·   24 秒无声",13,MUTED,7,false);
        sample=action(test,"投放内置 4K 对照片",14,0xff1b3a47,ACCENT);
        sample.setOnClickListener(v->{if(hasDevice())confirm(null);});
        line(videoForm,"无需录屏权限。请在可信局域网使用，视频通过本地 HTTP 传输。补偿是否可用取决于投影端播放器和画面设置。",13,MUTED,15,false);
    }
    private boolean hasDevice(){
        if(selected!=null)return true;
        videoTip.setText("请先查找并选择要播放的投影仪");lookForPlayers();return false;
    }
    private void lookForPlayers(){
        if(lookup!=null || waiting)return;
        selected=null;selectDevice.setText("正在查找…");videoTip.setText("查找局域网中的坚果播放器");
        Thread th=new Thread(()->{
            Thread current=Thread.currentThread();
            List<Renderer> devices=new ArrayList<>();
            try{devices.addAll(Renderer.find(this,Lan.current(this)));}catch(Exception ignored){}
            main.post(()->{
                if(current!=lookup)return;
                lookup=null;selectDevice.setText("重新查找投影仪");
                if(!started || CastService.active || !videoMode)return;
                if(devices.isEmpty()){videoTip.setText("没有发现设备，请打开坚果投屏并检查网络隔离设置");return;}
                String[] labels=new String[devices.size()];
                for(int j=0;j<labels.length;j++)labels[j]=devices.get(j).name+"\n"+devices.get(j).address.getHostAddress();
                videoTip.setText("已发现 "+devices.size()+" 台，点击查找可重新选择");
                new AlertDialog.Builder(this).setTitle("选择系统播放器").setItems(labels,(d,id)->{
                    selected=devices.get(id);selectDevice.setText(selected.name+"    ›");
                    videoTip.setText(selected.address.getHostAddress()+"   ·   已选择");
                }).setNegativeButton("取消",null).show();
            });
        },"N3 Discovery");
        lookup=th;th.start();
    }
    private void confirm(android.net.Uri uri){
        if(selected==null || CastService.active || waiting)return;
        new AlertDialog.Builder(this).setTitle(uri==null?"投放运动补偿对照片？":"投放所选的 MP4？")
            .setMessage("将在 "+selected.name+"（"+selected.address.getHostAddress()+"）上切换到此视频。")
            .setPositiveButton("开始播放",(d,n)->{
                demo=uri==null;selectedFile=uri;waiting=true;
                if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED && !pref().getBoolean("noticeAsked",false)){
                    pref().edit().putBoolean("noticeAsked",true).apply();requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},NOTIFY);
                }else sendMovie();
            }).setNegativeButton("取消",null).show();
    }
    private void sendMovie(){
        if(selected==null || (!demo && selectedFile==null)){waiting=false;return;}
        Intent s=new Intent(this,CastService.class).setAction(CastService.VIDEO)
            .putExtra("ip",selected.address.getHostAddress()).putExtra("name",selected.name)
            .putExtra("desc",selected.description.toString());
        if(!demo)s.setData(selectedFile).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        selectedFile=null;
        try{if(Build.VERSION.SDK_INT>=26)startForegroundService(s);else startService(s);}
        catch(RuntimeException e){waiting=false;videoTip.setText("发送失败，请重新选择");}
    }
    private SharedPreferences pref(){return getSharedPreferences("local",MODE_PRIVATE);}
    private void pad(){
        int w=getResources().getDisplayMetrics().widthPixels;
        int side=Math.max(dp(19),(w-dp(500))/2);
        page.setPadding(side,dp(22),side,dp(35));
    }
    @Override public void onConfigurationChanged(android.content.res.Configuration c){super.onConfigurationChanged(c);pad();}
    private void chooseQuality(){
        int length=Quality.count(peak);
        String[] options=new String[length];
        int[] order=Quality.order(peak);
        int selected=0;
        for(int i=0;i<length;i++){
            int k=order[i];if(k==quality)selected=i;
            options[i]=Quality.ALL[k].label(peak)+(k==Quality.preferred(peak)?"   推荐":"");
        }
        new AlertDialog.Builder(this).setTitle("画质上限 · 手机最高 "+peak+" Hz").setSingleChoiceItems(options,selected,(d,n)->{
            quality=order[n];showQuality();pref().edit().putInt("profile12",quality).apply();d.dismiss();
        }).setNegativeButton("取消",null).show();
    }
    private void showQuality(){
        Quality q=Quality.get(quality);
        motion.setVisibility(q.direct?View.VISIBLE:View.GONE);
        motionHelp.setVisibility(q.direct?View.VISIBLE:View.GONE);
        boolean enabled=q.direct && motion.isChecked();
        String label=q.label(peak);
        if(enabled)label=label.replace("低延迟","采集上限");
        qualityBtn.setText(label+"     ›");
        motionHelp.setText(enabled?"先显示手机原图，投影端就绪后按实际刷新率补帧。追求最低延迟可关闭。":
            "原生低延迟直连，只显示手机传来的画面。");
    }
    private void audioHelp(){
        soundHelp.setText(Build.VERSION.SDK_INT<29?"内部声音需要安卓 10 或更高版本":audio.isChecked()?
            "只传允许内录的声音，不开麦克风。手机仍会出声。连接后可做内录自检。":"打开后可在投影端听到允许内录的应用声音。");
    }
    private void hideKeys(){
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(page.getWindowToken(),0);page.requestFocus();
    }
    private void message(String msg,boolean warning){
        tip.setTextColor(warning?WARN:ACCENT);tip.setText(msg);
    }
    private void discover(boolean initial){
        if(!started || waiting || CastService.active || videoMode)return;
        String original=ip.getText().toString();
        stopSearch(false);found.clear();
        try{
            Lan lan=Lan.current(this);
            if(!initial || original.isEmpty())message("正在查找局域网内的接收端…",false);
            search.setText("查找中…");
            finder=new Finder(this,lan,value->{
                if(!found.add(value))return;
                String typed=ip.getText().toString();
                if(found.size()==1 && !ip.hasFocus() && (typed.equals(original)||typed.isEmpty())){
                    ip.setText(value);message("已找到接收端，请核对投影地址",false);
                }else if(found.size()>1)message("发现多台设备，点击查找可重新选择",false);
            });
            main.postDelayed(endSearch,5000);
        }catch(IOException e){message(e.getMessage(),true);}
    }
    private void stopSearch(boolean done){
        main.removeCallbacks(endSearch);search.setText("自动查找");
        if(finder!=null){finder.close();finder=null;}
        if(!done || !started || CastService.active || waiting)return;
        if(found.isEmpty() && !pin.hasFocus())message("也可以手动填写投影上的地址",false);
        if(found.size()>1){
            String[] ips=found.toArray(new String[0]);
            new AlertDialog.Builder(this).setTitle("选择投影地址").setItems(ips,(d,i)->ip.setText(ips[i])).setNegativeButton("取消",null).show();
        }
    }
    private void validate(){
        if(waiting || CastService.active)return;
        stopSearch(false);hideKeys();
        try{Lan.current(this).target(ip.getText().toString());}
        catch(IOException e){message(e.getMessage(),true);return;}
        if(!pin.getText().toString().matches("[0-9]{8}")){message("请填写投影仪上显示的 8 位配对码",true);return;}
        waiting=true;primary.setEnabled(false);
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED && !pref().getBoolean("noticeAsked",false)){
            pref().edit().putBoolean("noticeAsked",true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},NOTIFY);
        }else requestSound();
    }
    private void requestSound(){
        if(audio.isChecked() && Build.VERSION.SDK_INT>=29 && checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},SOUND);
        }else permission();
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);
        if(!waiting)return;
        if(request==NOTIFY){if(videoMode)sendMovie();else requestSound();}
        else if(request==SOUND){
            if(results.length==0||results[0]!=PackageManager.PERMISSION_GRANTED){
                audio.setChecked(false);cancel("未获得录音权限，可继续静音投屏");
            }else permission();
        }
    }
    private void permission(){
        try{
            MediaProjectionManager m=getSystemService(MediaProjectionManager.class);
            Intent auth=Build.VERSION.SDK_INT>=34?m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()):m.createScreenCaptureIntent();
            startActivityForResult(auth,SCREEN);
        }catch(RuntimeException e){cancel("当前系统不支持整屏共享");}
    }
    private void cancel(String text){
        waiting=false;primary.setEnabled(true);message(text,true);
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==FILE){
            if(result==RESULT_OK && data!=null && data.getData()!=null)confirm(data.getData());
            return;
        }
        if(request!=SCREEN || !waiting)return;
        if(result!=RESULT_OK || data==null){cancel("已取消授权，没有共享画面");return;}
        String address=ip.getText().toString();
        Intent start=new Intent(this,CastService.class).setAction(CastService.CAST)
            .putExtra("data",data).putExtra("ip",address).putExtra("quality",quality)
            .putExtra("motion",Quality.get(quality).direct && motion.isChecked())
            .putExtra("audio",audio.isChecked()).putExtra("code",pin.getText().toString());
        pin.setText("");pref().edit().putString("ip",address).apply();
        try{
            if(Build.VERSION.SDK_INT>=26)startForegroundService(start);else startService(start);
            message("连接中…",false);
        }catch(RuntimeException e){cancel("无法启动共享，请保持应用在前台重试");}
    }
    @Override public void changed(){
        boolean on=CastService.active;
        if(on){stopSearch(false);waiting=false;primary.setEnabled(true);}
        if(testDialog!=null && (!on || !CastService.directSession))testDialog.dismiss();
        measure.setVisibility(on && CastService.directSession && CastService.liveSample!=null?View.VISIBLE:View.GONE);
        boolean was=live.getVisibility()==View.VISIBLE;
        form.setVisibility(on||videoMode?View.GONE:View.VISIBLE);selector.setVisibility(on?View.GONE:View.VISIBLE);
        videoForm.setVisibility(on||!videoMode?View.GONE:View.VISIBLE);
        live.setVisibility(on?View.VISIBLE:View.GONE);
        if(on){
            headline.setText(CastService.status);
            int lines=CastService.fileMode?2:CastService.testable?8:6;
            if(readout.getMinLines()!=lines)readout.setMinLines(lines);
            readout.setText(CastService.detail);
            testAudio.setVisibility(CastService.testable?View.VISIBLE:View.GONE);
            refresh.setVisibility(CastService.directSession?View.VISIBLE:View.GONE);
            meter.setVisibility(CastService.canMeter?View.VISIBLE:View.GONE);
            meter.setChecked(CastService.showMeter);
            extraTools.setVisibility(CastService.fileMode?View.GONE:View.VISIBLE);
            systemLink.setVisibility(CastService.testable?View.VISIBLE:View.GONE);
            liveTip.setText(CastService.fileMode?"仅分享选定的视频。可继续使用其他应用，请保持 Wi-Fi 连接。":
                (CastService.testable?"手机继续出声是正常的。投影没声音时，点「声音诊断」检查。若内录自检和投影试音均正常，只有抖音等应用静音，可能受应用或系统限制，可尝试系统投屏。\n\n":"")+
                "切换应用可继续共享，锁屏会停止投屏。");
        }else if(!waiting){
            primary.setEnabled(true);
            message(CastService.status,!CastService.status.equals("准备连接") && !CastService.status.contains("已停止"));
            if(videoMode && !CastService.status.equals("准备连接"))videoTip.setText(CastService.status);
        }
        if(was!=on)scroll.scrollTo(0,0);
        if(!on && openWhenStopped && started){openWhenStopped=false;openCastSettings();}
    }
    @Override protected void onStart(){
        super.onStart();started=true;CastService.observer=this;changed();
        if(!CastService.active && !waiting && CastService.status.equals("准备连接"))discover(true);
    }
    @Override protected void onStop(){
        if(testDialog!=null)testDialog.dismiss();
        started=false;stopSearch(false);
        if(lookup!=null){lookup.interrupt();lookup=null;selectDevice.setText("重新查找投影仪");}
        if(CastService.observer==this)CastService.observer=null;
        super.onStop();
    }
}
