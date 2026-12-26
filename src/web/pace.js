'use strict';
// Use deltas from distinct receiver reports. Do not turn a static desktop,
// a delayed UI timer or a missing report into a false decoder stall.
class VideoPace {
  constructor(level=0){
    this.level=level;this.previous=null;this.resetAt=-Infinity;
    this.stalled=0;this.hot=0;this.calm=0;
  }
  static target(base,level){
    if(base.fps>60 && base.height<=1080){
      return {
        maxBitrate:Math.round(base.bitrate*[1,.75,.52,.32][level]),
        maxFramerate:Math.min(base.fps,[240,240,120,60][level]),
        scaleResolutionDownBy:!base.hdOnly&&base.height>720?[1,1.5,1.5,1.5][level]:1
      };
    }
    const scale=base.hdOnly?[1,1,1,1]:base.height>1080?[1,1,1.5,2]:base.height>720?[1,1,1.25,1.5]:[1,1,1,1];
    return {
      maxBitrate:Math.round(base.bitrate*[1,.75,.52,.34][level]),
      maxFramerate:Math.min(base.fps,[240,60,60,30][level]),
      scaleResolutionDownBy:scale[level]
    };
  }
  sample(m){
    const p=this.previous;
    if(!m||!Number.isFinite(m.rx)){this.previous=null;this.stalled=this.hot=this.calm=0;return;}
    if(p&&m.at===p.at)return;
    this.previous=m;
    if(!p||m.at-p.at>3200||m.at-p.at<400||m.rx<p.rx||m.tx<p.tx){
      this.stalled=this.hot=this.calm=0;return;
    }
    const sent=m.tx-p.tx,received=m.rx-p.rx;
    const packets=m.packets-p.packets;
    const waiting=packets>0?1000*(m.queue-p.queue)/packets:0;
    const lag=m.rtt>120||waiting>65;
    const loss=m.lost-p.lost,drop=m.dropped-p.dropped;
    const busy=sent>=6;
    const frozen=busy&&received===0;
    const behind=sent>=12&&received<sent*.62;
    const noEncode=sent===0&&m.captured-p.captured>=12&&(lag||m.limited);
    this.stalled=frozen||noEncode?this.stalled+1:0;
    const bad=(busy&&(lag||loss>=5||drop>=5||behind||m.limited&&m.fps<m.target*.67))||noEncode;
    this.hot=bad?this.hot+1:0;
    this.calm=!bad&&sent>=8&&received>=sent*.83&&drop<=1&&loss<=1?this.calm+1:0;
    if(this.stalled>=2&&m.at-this.resetAt>=8500){
      this.resetAt=m.at;this.stalled=this.hot=this.calm=0;
      return {refresh:true,level:Math.min(3,this.level+1)};
    }
    if(this.hot>=2&&this.level<3){this.hot=0;return {level:this.level+1};}
    if(this.calm>=14&&this.level>0){this.calm=0;return {level:this.level-1};}
  }
}

// The bitrate controller acts first. Change geometry only after sustained
// pressure, with a longer quiet period before attempting the next step up.
class InteractivePace {
  constructor(target){
    this.target=target;
    this.step=0;this.retries=0;this.lastDrop=-Infinity;
    this.clear();
  }
  clear(){
    this.hot=this.calm=0;this.dropped=null;
  }
  mode(step){
    if(!step)return this.target;
    if(this.target.fps>60)return highRateMode(720,this.target.fps);
    const hd=this.target.height===2160 && step===1;
    return {width:hd?1920:1280,height:hd?1080:720,fps:this.target.fps,
      bitrate:(hd?10500000:5600000)*(this.target.fps===30 ? .65 : 1),fallback:this.target.fallback};
  }
  sample(m,t){
    const max=this.target.height===2160?2:this.target.height===1080?1:0;
    if(!max||m.age>2500||!m.stats||m.quiet||m.captured<12||m.sent<3){
      this.clear();return;
    }
    const drops=m.stats.framesDropped||0;
    const delta=this.dropped==null?0:Math.max(0,drops-this.dropped);
    this.dropped=drops;
    const slow=m.ackMs>58||m.showMs>135||m.stats.decodeMs>90;
    const limited=this.target.fps>60?
      m.sent<Math.min(m.captured,this.target.fps)*.86 && m.recentMerge>=Math.max(5,m.captured*.1):
      m.sent<this.target.fps*.70 && m.recentMerge>=Math.max(5,m.captured*.25);
    const overloaded=limited||slow&&delta>=4||m.stats.decodeMs>160&&m.sent>=10;
    const smooth=!overloaded&&m.ackMs<40&&m.showMs<110&&delta<=1&&
      m.sent>=this.target.fps*.65&&m.recentMerge<3&&m.stats.decodeMs<65;
    this.hot=overloaded?this.hot+1:0;
    this.calm=smooth?this.calm+1:0;
    if(this.hot>=6&&this.step<max)return this.step+1;
    if(this.step>0&&this.calm>=18&&t-this.lastDrop>=18000*Math.pow(2,this.retries))return this.step-1;
  }
  applied(step,t){
    if(step>this.step){
      if(t-this.lastDrop<90000)this.retries=Math.min(3,this.retries+1);
      else this.retries=0;
      this.lastDrop=t;
    }
    this.step=step;this.clear();
  }
}

// Prefer a full-rate hardware path when available. At 1080p high refresh,
// a software encoder can keep up where some GPU drivers advertise only 165.
// Do not move heavy 4K work to the CPU or assume all PCs have spare cores.
function selectEncoder(choice,c,gpu,cpu,threads,retainCpu=false){
  if(choice==='gpu'||c.height>=2160)return gpu||cpu;
  if(choice==='cpu')return cpu||gpu;
  if(!gpu||!cpu)return gpu||cpu;
  const high=c.fps>120&&gpu.hint<c.fps;
  if(c.height===1080&&(high||c.fps===120&&retainCpu)&&cpu.hint>=c.fps&&threads>=8)return cpu;
  return gpu;
}

// All rates below come from independently measured stages. Quiet inputs,
// delayed feedback and short mode changes cannot establish a bottleneck.
function explainSpeed(c,m,profile){
  const r=m.stats||{},fps=c.fps;
  const captured=Math.round(m.captured),sent=Math.round(m.sent),output=Math.round(r.fps);
  const sourceSmall=m.sourceW&&m.sourceH&&(m.sourceW<c.width*.95||m.sourceH<c.height*.95);
  if(c.height===2160&&sourceSmall)
    return '采集 '+m.sourceW+' × '+m.sourceH+'，缩放到 4K 不能补回细节。本地电影请选「投视频 → 电脑上的 MP4 · 原片」。';
  if(r.hz>0&&r.hz+1<fps)return '投影当前 '+Math.round(r.hz)+' Hz，低于目标刷新率。';
  if(profile?.target.hdOnly&&!profile.target.trial&&fps<240&&profile.caps?.rate1080===fps&&(!r.hz||r.hz>fps+1))
    return '投影报告的 1080p 硬解上限为 '+fps+' 帧/秒。';
  if(profile?.target.trial&&fps<240&&profile.blocked?.size)return '投影拒绝了更高的档位，已回到可用帧率。';
  if(m.quiet||m.age>2500||m.sent<5||!Number.isFinite(output))return '';
  if(m.backlog||m.transit>42)
    return '接收回执偏慢，请检查局域网及投影接收负载。';
  if(r.skippedFps>=5&&r.skippedFps>r.fps*.12)
    return '投影每秒跳过约 '+Math.round(r.skippedFps)+' 张已解码画面，正在优先显示最新画面。';
  if(output>=5&&output<sent*.75&&r.decodeMs>35)
    return '发送 '+sent+'，投影输出 '+output+' 帧/秒，投影解码或显示提交偏慢。';
  if(captured>=8&&captured<fps*.8&&sent>=captured*.86)
    return '源画面采集约 '+captured+' 帧/秒。试用「测试画面」对照，静止内容会减少更新。';
  if(sent<Math.min(captured,fps)*.82&&m.recentMerge>5){
    if(m.enc>18&&m.enc>m.ackMs*.58)return '电脑编码跟不上采集，可切换试用「'+(m.engine==='cpu'?'优先显卡':'优先 CPU')+'」。';
    if(m.showMs-m.ackMs>40)return '投影返回画面较慢，正在合并等待中的旧画面。';
    return '发送低于采集速度，已优先保留最新画面。';
  }
  if(m.nativeShape)return '按窗口原始像素发送，投影按比例显示，无需编码黑边。';
  if(sourceSmall&&c.height===1080&&m.sourceW<c.width*.9&&m.sourceH<c.height*.9)
    return '源画面小于 1080p。放大被投窗口可以增加实际细节。';
  return '';
}

// Compare the same recent activity across stages. Do not retain images,
// source identifiers, or partial measurements across a source / mode change.
class StageHistory {
  reset(){
    this.samples=[];this.last=null;this.key=null;this.result=null;
  }
  constructor(){this.reset();}
  observe(c,m,t){
    const r=m.stats;
    if(!r||m.age>2200||m.quiet||m.captured<8||!Number.isFinite(m.reportId)||
       ![m.captured,m.sent,r.inputFps,r.decodedFps,r.fps].every(x=>Number.isFinite(x)&&x>=0)||
       (r.width&&m.codedW&&r.width!==m.codedW)||(r.height&&m.codedH&&r.height!==m.codedH)){
      this.reset();return null;
    }
    const key=[c.width,c.height,c.fps,m.engine,m.codedW,m.codedH,m.sourceW,m.sourceH].join('/');
    if(key!==this.key||t-this.at>2800||m.reportId<this.last)this.reset();
    if(m.reportId===this.last)return this.result;
    this.key=key;this.at=t;this.last=m.reportId;
    const data=this.samples;
    data.push([m.captured,m.sent,r.inputFps,r.decodedFps,r.fps,t]);
    while(data.length>7||t-data[0][5]>9800)data.shift();
    if(data.length<5||t-data[0][5]<3200)return this.result=null;
    const values=['采集','发送','接收','解码','提交'].map((name,i)=>{
      const sorted=data.map(row=>row[i]).sort((a,b)=>a-b);
      return {name,value:Math.round((sorted[(data.length-1)>>1]+sorted[data.length>>1])/2)};
    });
    const line='最近 '+data.length+' 次中位数（帧/秒）  '+values.map(x=>x.name+' '+x.value).join(' → ');
    const [capture,sent,input,decoded,shown]=values.map(x=>x.value);
    // Name the first gap, without inferring a hardware maximum from it.
    const gap=(a,b)=>a>=16&&a-b>=6&&b<a*.8;
    let note='';
    if(gap(c.fps,capture)&&sent>=capture*.8)note='采集约 '+capture+' 帧/秒，先看网页原速和浏览器采集。';
    else if(gap(Math.min(capture,c.fps),sent))
      note='采集 '+capture+'，发送 '+sent+'。请对比编码方式和接收回执。';
    else if(gap(sent,input))
      note='发送 '+sent+'，接收 '+input+'。请检查网络和投影端入队速度。';
    else if(gap(input,decoded))
      note='接收 '+input+'，解码 '+decoded+'。请检查投影解码负载。';
    else if(gap(decoded,shown))
      note='解码 '+decoded+'，提交 '+shown+'。投影端正在跳过部分已解码画面。';
    return this.result={line,note};
  }
}

// High profile level depends on the actual macroblock rate, including
// the padded 1088 lines in a 1080p stream. Keep the encoder hint separate.
function highRateMode(height,fps){
  const hd=height===1080;
  const bitrate=hd?(fps>120?34500000:fps>90?20500000:fps>60?16500000:10500000):
    (fps>120?17500000:fps>60?10600000:5600000);
  const codec=hd&&fps>120?'avc1.640034':hd&&fps>60||fps>120?'avc1.640033':
    fps<=30?'avc1.640028':'avc1.64002a';
  const suffix=fps>120?'x':fps>90?'h':fps>60?(hd?'n':'h'):'f';
  return {width:hd?1920:1280,height,fps,bitrate,codec,fallback:height+suffix};
}

// The window manager can take several updates to grant a mode. Only
// distinct reports count, including when the control page is in the background.
class DisplayRate {
  static rates=[240,200,180,165,144,120,100,90,75,60,50,48,30,24];
  reset(){this.same=0;this.last=this.serial=null;}
  sample(r,id,elapsed,target){
    if(id!=null&&id===this.serial)return null;
    this.serial=id;
    if(!(r.hz>=23&&r.hz<1000)){this.same=0;return 0;}
    const hz=DisplayRate.rates.find(v=>v<=r.hz+1)||24;
    this.same=this.last===hz?this.same+1:1;this.last=hz;
    const settled=r.maxHz>0&&r.maxHz<=r.hz+1?2:4;
    if(this.same>=settled&&elapsed>=settled*900)return hz;
    // While a lower mode is pending, don't also switch resolution.
    return hz<target&&elapsed<5000?null:0;
  }
}

// The fastest *common* rate wins. A 720p-only fast display mode is useful
// even on a 4K projector. Missing data on an older receiver is not a 60 Hz cap.
class FramePriority {
  static rates=DisplayRate.rates;
  constructor(target,caps={}){
    this.target=target;
    this.caps=caps;
    this.ceiling=240;this.display=new DisplayRate();
    this.blocked=new Set();
    this.lastDrop=this.promotedAt=this.retryAfter=-Infinity;
    this.step=null;
    this.clear();
  }
  clear(){
    this.hot=this.calm=this.limited=this.recovered=0;
    this.display.reset();this.dropped=null;
  }
  mode(step){
    return highRateMode(Math.floor(step/1000),step%1000);
  }
  // Steps are stable identifiers, including when a receiver revises its limits.
  best(max=this.ceiling,preferSmall=false){
    for(const fps of FramePriority.rates){
      if(fps>max)continue;
      for(const h of this.target.hdOnly?[1080]:preferSmall?[720,1080]:[1080,720]){
        const step=h*1000+fps;
        // An explicit 1080p trial may exceed a conservative codec declaration.
        // Keep the actual display limit and all runtime rejections in force.
        const rate=this.target.trial&&h===1080?240:this.caps['rate'+h]||240;
        const hz=this.caps['hz'+h]||240;
        if(fps<=Math.min(rate,hz+1)&&!this.blocked.has(step))return step;
      }
    }
    return null;
  }
  reject(height,fps){
    for(const n of FramePriority.rates)if(n>=fps)this.blocked.add(height*1000+n);
    return this.best();
  }
  applied(step,t){
    if(this.step!=null){
      if(step%1000>this.step%1000)this.promotedAt=t;
      else if(step%1000<this.step%1000&&t-this.promotedAt<25000)this.retryAfter=t+90000;
    }
    this.step=step;this.lastDrop=t;this.clear();this.lastRecoveryReport=null;
  }
  sample(m,t){
    const r=m.stats;
    if(!r||m.age>2500||this.step==null){this.clear();return;}
    const {height,fps}=this.mode(this.step);
    if(r.height&&r.height!==(m.codedH||height))return;
    const elapsed=t-this.lastDrop;
    const hz=this.display.sample(r,m.reportId,elapsed,fps);
    if(hz==null)return;
    if(hz&&this.ceiling!==hz){
      this.ceiling=hz;
      const match=this.best();
      if(match!=null&&match!==this.step&&this.mode(match).fps!==fps)return match;
    }
    const drops=r.framesDropped||0;
    const skipped=this.dropped==null?0:Math.max(0,drops-this.dropped);
    this.dropped=drops;
    if(m.quiet||m.backlog||m.captured<18||m.sent<5||elapsed<900){
      this.hot=this.calm=this.limited=this.recovered=0;return;
    }
    const active=Math.min(m.captured,fps);
    const encode=m.sent<active*.9 && m.recentMerge>=Math.max(5,active*.09);
    const decode=skipped>=Math.max(4,m.sent*.08)||r.decodeMs>90||
      r.fps>=5 && r.fps<m.sent*.7 && m.showMs>48;
    const slow=m.showMs>105||m.ackMs>67;
    this.hot=encode||decode||slow?this.hot+1:0;
    if(!this.target.hdOnly&&height===1080&&this.hot>=3){
      const small=this.best(fps,true);
      if(small!=null&&this.mode(small).height===720)return small;
    }
    // A moderate throughput gap is not a reason to discard achievable
    // frames. Only sustained, severe backpressure steps down the rate.
    const severe=slow||decode||encode&&m.sent<active*(this.target.hdOnly ? .65 : .58);
    this.limited=severe?this.limited+1:0;
    this.calm=!severe&&m.sent>=fps*.88&&m.showMs<55&&skipped<2?this.calm+1:0;
    if(this.limited>=5&&fps>60){
      const next=this.best(fps-1,true);
      if(next!=null)return next;
    }
    // Only accelerate recovery with fresh evidence from both ends. Wait
    // longer if a recent promotion produced another drop or feedback is partial.
    const healthy=this.target.hdOnly&&fps>=120&&fps<this.ceiling&&t>=this.retryAfter&&
      this.calm&&m.age<1500&&m.showMs>0&&m.showMs<42&&m.ackMs>0&&m.ackMs<25&&
      m.transit<14&&m.enc<14&&m.captured>=fps*.95&&m.sent>=fps*.95&&
      r.inputFps>=fps*.93&&r.decodedFps>=fps*.93&&r.fps>=fps*.93;
    if(!healthy||!Number.isFinite(m.reportId))this.recovered=0;
    else if(m.reportId!==this.lastRecoveryReport)this.recovered++;
    this.lastRecoveryReport=m.reportId;
    if(this.calm>=22&&elapsed>=30000||this.recovered>=10&&elapsed>=12000){
      const top=this.best(this.ceiling,true);
      // A fixed HD session is never promoted via a smaller image.
      if(top!=null && this.mode(top).fps>fps){
        if(!this.target.hdOnly)return top;
        const next=FramePriority.rates.filter(v=>v>fps&&v<=this.ceiling).reverse();
        for(const v of next){
          const candidate=this.best(v);
          if(candidate!=null && this.mode(candidate).fps>fps)return candidate;
        }
      }
    }
  }
}
