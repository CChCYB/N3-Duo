package local.n3duo.phone;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;

/** A continuously scrolling pattern for a screen-capture test. Only
 * receiver feedback contributes to the score, never this view's draws. */
final class MotionPattern extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private final long epoch,duration;
    private final String[] numbers=new String[32];
    private SmoothRun result;
    private int top;
    MotionPattern(Context c,long start,long length){
        super(c);
        epoch=start;duration=length;density=getResources().getDisplayMetrics().density;
        for(int i=0;i<numbers.length;i++)numbers[i]=(i<9?"0":"")+(i+1);
        setContentDescription("匀速滚动的无声测试画面");
    }
    void finish(SmoothRun run){
        int n=run.size();
        if(n==0){setVisibility(GONE);return;}
        result=run;
        double peak=0;
        for(int i=0;i<n;i++)peak=Math.max(peak,Math.max(run.total(i),run.screen(i)));
        top=peak<=10?10:30*(int)Math.ceil(peak/30);
        setContentDescription("每轮帧率，从左到右按时间排列，绿色为原图，橙色为补帧"+(run.hasScreen()?"，白线为系统呈现":""));
        android.widget.LinearLayout.LayoutParams layout=(android.widget.LinearLayout.LayoutParams)getLayoutParams();
        layout.height=Math.round(128*density);layout.weight=0;
        setLayoutParams(layout);invalidate();
    }
    private void chart(Canvas c,float w,float h){
        final int green=0xff7de7c8,orange=0xffffbc91;
        paint.setTextSize(12);
        paint.setColor(0xffb8d3eb);
        c.drawText("帧/秒",0,14,paint);
        if(result.hasScreen()){
            paint.setColor(0xfff5f9ff);c.drawRect(w-160,9,w-148,11,paint);c.drawText("呈现",w-142,14,paint);
        }
        paint.setColor(green);c.drawCircle(w-96,10,4,paint);c.drawText("原图",w-86,14,paint);
        paint.setColor(orange);c.drawCircle(w-38,10,4,paint);c.drawText("补帧",w-28,14,paint);
        float base=h-9,scale=(base-32)/top;
        paint.setColor(0xff9abbce);paint.setTextSize(11);
        for(int i=0;i<=2;i++){
            float y=base-i*top*scale/2;
            c.drawText(String.valueOf(i*top/2),0,y+4,paint);
            paint.setColor(0xff294356);c.drawRect(30,y,w,y+1,paint);
            paint.setColor(0xff9abbce);
        }
        int n=result.size();
        // In the five-minute trace use whole-pixel bars, even on narrow screens.
        float space=(w-30)/n;
        for(int i=0;i<n;i++){
            float x=30+space*(i+.16f),right=x+Math.max(.68f*space,1f/density);
            float y=base-scale*(float)result.original(i);
            paint.setColor(green);c.drawRect(x,y,right,base,paint);
            paint.setColor(orange);c.drawRect(x,base-scale*(float)result.total(i),right,y,paint);
        }
        if(result.hasScreen()){
            paint.setStrokeWidth(1.4f);paint.setColor(0xfff5f9ff);
            for(int i=0;i<n;i++){
                if(result.screen(i)<0)continue;
                float x=30+space*(i+.5f),y=base-scale*(float)result.screen(i);
                if(i==0 || result.screen(i-1)<0)c.drawCircle(x,y,1.4f,paint);
                else c.drawLine(x-space,base-scale*(float)result.screen(i-1),x,y,paint);
            }
            paint.setStrokeWidth(0);
        }
    }
    @Override protected void onDraw(Canvas canvas){
        final float w=getWidth()/density,h=getHeight()/density;
        final long elapsed=SystemClock.elapsedRealtime()-epoch;
        final float offset=elapsed*.36f;
        canvas.save();canvas.scale(density,density);
        if(result!=null){chart(canvas,w,h);canvas.restore();return;}
        paint.setTextSize(13);
        final int head=(int)(offset/52);
        for(int i=0;i<h/52+2;i++){
            final int index=(head+i)%numbers.length;
            final float top=i*52-offset%52;
            paint.setColor(0xff172f41);
            canvas.drawRoundRect(0,top+2,w,top+49,9,9,paint);
            paint.setColor((index&3)==0?0xffffbc91:0xff7de7c8);
            canvas.drawText(numbers[index],12,top+30,paint);
            float span=Math.max(20,w-100);
            canvas.drawRoundRect(45,top+14,45+span*(.38f+(index*13%19)*.032f),top+20,3,3,paint);
            paint.setColor(0xff59758a);
            canvas.drawRoundRect(45,top+29,45+span*(.30f+(index*7%13)*.04f),top+33,2,2,paint);
            paint.setColor(0xffb8d3eb);
            canvas.drawCircle(w-24,top+25,4+index%6,paint);
        }
        canvas.restore();
        if(elapsed<duration && isShown())postInvalidateOnAnimation();
    }
}
