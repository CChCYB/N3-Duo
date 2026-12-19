package local.n3duo.phone;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.projection.*;
import android.os.*;
import android.util.Log;
import java.io.IOException;
import java.net.InetAddress;

public final class CastService extends Service {
    static final String STOP="local.n3duo.phone.STOP";
    static final String TEST="local.n3duo.phone.TEST";
    static final String CAST="local.n3duo.phone.CAST";
    static final String VIDEO="local.n3duo.phone.VIDEO";
    private static final String CHANNEL="n3_live";
    private static final int ID=724;
    interface Observer {void changed();}
    static Observer observer;
    static boolean active, fileMode,testable;
    static String status="准备连接",detail="";
    private Mirror mirror;
    private Direct direct;
    private Movie movie;
    private MediaProjection projection;
    private boolean registered,finished;
    private final BroadcastReceiver screen=new BroadcastReceiver(){
        public void onReceive(Context c,Intent i){
            if(Intent.ACTION_SCREEN_OFF.equals(i.getAction())&&!fileMode)end("屏幕已关闭，整屏投影已停止");
        }
    };
    @Override public IBinder onBind(Intent i){return null;}
    private Notification notification(boolean video){
        if(Build.VERSION.SDK_INT>=26){
            NotificationChannel channel=new NotificationChannel(CHANNEL,"投屏状态",NotificationManager.IMPORTANCE_LOW);
            channel.setSound(null,null);channel.enableVibration(false);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
        PendingIntent stop=PendingIntent.getService(this,10,new Intent(this,CastService.class).setAction(STOP),
            PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open=PendingIntent.getActivity(this,11,new Intent(this,CastActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,CHANNEL):new Notification.Builder(this);
        return b.setSmallIcon(android.R.drawable.ic_menu_view).setColor(0xff258974)
            .setContentTitle(video?"映页 · 正在投视频":"映页 · 正在共享手机屏幕")
            .setContentText(video?"仅分享指定的视频，可点此查看状态":"整块屏幕对投影端可见，点此查看状态")
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(new Notification.Action.Builder(null,"停止投屏",stop).build()).build();
    }
    @Override public int onStartCommand(Intent i,int flags,int id){
        if(i==null || STOP.equals(i.getAction())){end("投屏已停止");return START_NOT_STICKY;}
        if(TEST.equals(i.getAction())){
            if(testable && direct!=null)direct.test();
            else if(testable && mirror!=null)mirror.test();
            if(!active)stopSelf();
            return START_NOT_STICKY;
        }
        if(active || finished)return START_NOT_STICKY;
        fileMode=VIDEO.equals(i.getAction());
        if(!CAST.equals(i.getAction()) && !fileMode){stopSelf();return START_NOT_STICKY;}
        active=true;
        try{
            Notification n=notification(fileMode);
            if(Build.VERSION.SDK_INT>=29)startForeground(ID,n,fileMode?ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE:ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            else startForeground(ID,n);
            update("正在连接","请保持投影仪接收界面打开");
            Lan lan=Lan.current(this);
            InetAddress target=lan.target(i.getStringExtra("ip"));
            if(fileMode){
                movie=new Movie(this,lan,target,i.getStringExtra("desc"),i.getStringExtra("name"),i.getData());
                movie.start();
            }else{
                if(Build.VERSION.SDK_INT>=33)registerReceiver(screen,new IntentFilter(Intent.ACTION_SCREEN_OFF),Context.RECEIVER_NOT_EXPORTED);
                else registerReceiver(screen,new IntentFilter(Intent.ACTION_SCREEN_OFF));
                registered=true;
                MediaProjectionManager m=getSystemService(MediaProjectionManager.class);
                Intent data=i.getParcelableExtra("data");
                if(data==null)throw new IOException("没有获得屏幕共享授权");
                projection=m.getMediaProjection(Activity.RESULT_OK,data);
                if(projection==null)throw new IOException("屏幕共享授权已失效，请重试");
                Quality quality=Quality.get(i.getIntExtra("quality",1));
                boolean audio=i.getBooleanExtra("audio",false);
                String code=i.getStringExtra("code");
                if(quality.direct){
                    direct=new Direct(this,lan,target,code,quality,audio,projection);
                    direct.start();
                }else compatible(lan,target,code,quality,audio);
            }
        }catch(IOException e){end(e.getMessage());}
        catch(RuntimeException|LinkageError e){
            Log.w("N3Phone","Start failed",e);
            end("系统无法启动投屏，请确认已授权或尝试流畅档");
        }
        return START_NOT_STICKY;
    }
    void compatible(Lan lan,InetAddress target,String code,Quality q,boolean audio){
        if(finished)return;
        if(direct!=null){direct.close();direct=null;}
        try{
            mirror=new Mirror(this,lan,target,code,q,audio);
            mirror.start(projection);
        }catch(RuntimeException|LinkageError e){end("无法启动兼容模式，请重新授权再试");}
    }
    void update(String heading,String desc){
        if(finished)return;
        status=heading;detail=desc;
        if(observer!=null)observer.changed();
    }
    void end(String reason) {
        if(finished)return;
        finished=true;
        if(registered)try{unregisterReceiver(screen);}catch(RuntimeException ignored){}
        if(movie!=null){movie.close();movie=null;}
        if(direct!=null){direct.close();direct=null;}
        if(mirror!=null)try{mirror.close();}catch(RuntimeException e){Log.w("N3Phone","Release",e);}
        if(projection!=null)try{projection.stop();}catch(RuntimeException ignored){}
        projection=null;mirror=null;
        active=false;testable=false;status=reason;detail="";
        if(observer!=null)observer.changed();
        stopForeground(true);stopSelf();
    }
    @Override public void onDestroy(){
        end("投屏服务已结束");
        super.onDestroy();
    }
}
