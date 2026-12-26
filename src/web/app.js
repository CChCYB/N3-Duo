'use strict';
const $=id=>document.getElementById(id);
const modes={
  'hdBoost':{...highRateMode(1080,240),hdOnly:true,priority:true,fallback:'rtcHd'},
  'rtcHd':{width:1920,height:1080,fps:240,priority:true,hdOnly:true,bitrate:38000000},
  'boost':{...highRateMode(1080,240),priority:true,fallback:'rtcBoost'},
  'rtcBoost':{width:1920,height:1080,fps:240,priority:true,bitrate:38000000},
  'desk':highRateMode(1080,60),
  'desk90':highRateMode(1080,90),
  'desk120':highRateMode(1080,120),
  'desk240':{...highRateMode(1080,240),priority:true,hdOnly:true,trial:true,fallback:'rtcHd'},
  'desk720h':highRateMode(720,120),
  'desk720x':highRateMode(720,240),
  'desk4f':{width:3840,height:2160,fps:60,bitrate:30500000,fallback:'2160f',codec:'avc1.640034'},
  'desk4':{width:3840,height:2160,fps:30,bitrate:20800000,fallback:'2160',codec:'avc1.640033'},
  'desk720':highRateMode(720,60),
  '720f':{width:1280,height:720,fps:60,bitrate:6100000},
  '2160f':{width:3840,height:2160,fps:60,bitrate:26000000},
  '2160':{width:3840,height:2160,fps:30,bitrate:22000000},
  '720h':{width:1280,height:720,fps:120,bitrate:12000000},
  '720x':{width:1280,height:720,fps:240,bitrate:19500000},
  '1080n':{width:1920,height:1080,fps:90,bitrate:18800000},
  '1080x':{width:1920,height:1080,fps:240,bitrate:38000000},
  '1080h':{width:1920,height:1080,fps:120,bitrate:24500000},
  '1080f':{width:1920,height:1080,fps:60,bitrate:13500000},
  '1080':{width:1920,height:1080,fps:30,bitrate:8300000},
  '720':{width:1280,height:720,fps:30,bitrate:4200000}
};
let current,discovering=false,ipEdited=false;
const sources=CastSource.controls('scope','sound',(kind,surface)=>{
  $('startLabel').textContent='选择'+kind.name+'并投屏';
  $('previewTitle').textContent=kind.title;
  $('previewHint').textContent=({browser:'切到其他页面工作，投影仍显示选中的标签页',window:'把要投的网页放在同一个窗口，其他窗口可继续工作',monitor:'整屏时将隐藏预览，避免重复显示'})[surface];
});
const nextSources=CastSource.controls('nextScope','nextSound',kind=>{
  $('pickNext').textContent='选择'+kind.name+'并切换';
});
function say(message,error=false){
  $('message').textContent=message;
  $('message').className=error?'hint error':'hint';
}
function status(text,cls=''){
  $('status').className=cls;$('status').querySelector('b').textContent=text;
}
function lock(on){
  for(const id of ['ip','code','scope','sound','mode','codec','strategy']) $(id).disabled=on;
  $('find').disabled=on||discovering;
  $('start').hidden=on;
  $('movieLink').hidden=on;
  $('phoneOpen').disabled=on;
  $('stop').hidden=!on;
  $('switchSource').hidden=$('refresh').hidden=true;
  $('refresh').disabled=false;
  if(!on)showOptions();
  $('switchSource').disabled=false;
}
function showOptions(){
  const desk=!!modes[$('mode').value].fallback;
  $('adaptControl').hidden=!desk||modes[$('mode').value].priority||modes[$('mode').value].height===720;
  $('adaptive').disabled=!!current&&!current.live;
  $('codec').disabled=desk||!!current;
  const manual=desk&&modes[$('mode').value].height!==2160;
  $('codec').hidden=desk;$('codecInfo').hidden=!desk||manual;
  $('strategy').hidden=!manual;
  $('strategy').disabled=!!current&&(!current.live||current.changing||current.changingSource||current.repairing);
  $('codecLabel').htmlFor=manual?'strategy':desk?'codecInfo':'codec';
  for(const item of $('mode').options){
    const choice=modes[item.value];
    item.disabled=!!current&&(!!choice.fallback!==desk ||
      current.fast&&choice.fallback&&choice.height===2160&&current.uhd<choice.fps);
  }
}
function showTarget(){
  showOptions();
  const {width,height,fps}=modes[$('mode').value];
  if(modes[$('mode').value].priority){
    if(modes[$('mode').value].trial){
      $('note').textContent='按显示模式试用 1080p 高刷，最高 240 帧。允许试用高于硬解申报的档位，设备拒绝或持续跟不上时自动降帧。';
      return;
    }
    if(modes[$('mode').value].hdOnly){
      $('note').textContent=$('mode').value==='hdBoost'?
        '保留 1080p 档，最高 240 帧/秒。自动降帧时不切到 720p。不同尺寸的窗口按原比例显示。':
        '普通直连 · 优先保留 1080p，按实测刷新率调整帧率。浏览器可能根据资源改变实际画质。';
      return;
    }
    $('note').textContent=$('mode').value==='rtcBoost'?'普通直连 · 根据投影系统刷新率匹配，最高 240 帧。实际画质由浏览器调整。':'优先匹配投影刷新率，最高 240 帧/秒。自动选择 1080p 或 720p，先保流畅。';
    return;
  }
  if(modes[$('mode').value].fallback){
    $('note').textContent='互动直连 · '+width+' × '+height+'，最高 '+fps+' 帧/秒。'+
      (height===2160?'需新版接收端及 4K 硬解。条件不足时自动改用普通 4K 直连。':'适合点击和滚动。看超清视频可选 4K 档。');
    return;
  }
  $('note').textContent='目标 '+width+' × '+height+'，'+fps+' 帧/秒。'+
    (fps>60?'高刷需要投影系统开放相应模式。':height===2160?'实际清晰度还取决于画面原始尺寸。':'实际画质取决于画面、设备和网络。');
}
function clearDisplay(){
  $('tryHigh').hidden=true;
  $('rateRow').hidden=true;
  $('showRate').checked=false;$('showRate').disabled=true;
  $('meterText').textContent='在投影上显示刷新率';
}
function clearInfo(){
  clearDisplay();
  $('audio').textContent='尚未共享';
  $('sender').textContent=$('receiver').textContent=$('bitrate').textContent='—';
  $('sendDetail').textContent='实际分辨率与帧率';
  $('recvDetail').textContent='由接收端回传';
  $('netDetail').textContent='传输速率与延迟';
  showTarget();
  $('more').hidden=true;$('details').textContent='';$('copyState').textContent='';
}
async function api(route,payload={},signal){
  const r=await fetch(route,{method:'POST',body:JSON.stringify(payload),
    headers:{'Content-Type':'application/json'},signal});
  if(!r.ok)throw Error('控制端已关闭，请重新打开 N3Cast.exe。');
  return r.json();
}
async function discover(){
  if(current||discovering)return;
  discovering=true;ipEdited=false;
  $('find').disabled=true;$('find').textContent='查找中…';
  try {
    const result=await api('find');
    if(!current && !ipEdited){
      if(result.ip)$('ip').value=result.ip;
      else say('没找到已登记的投影仪，请手动输入投影上显示的地址。');
    }
  } catch {say('无法访问本机程序，请重新打开 N3Cast.exe。',true);}
  finally {
    discovering=false;$('find').disabled=!!current;$('find').textContent='重新识别';
    $('ip').placeholder='请输入投影地址';
  }
}
function stop(note='已停止。下次连接时，请输入投影上的新配对码。',error=false){
  const s=current;
  if(!s)return;
  current=null;
  s.abort.abort();
  if(s.fast){s.fast.postMessage({stop:true});setTimeout(()=>s.fast?.terminate(),250);}
  clearTimeout(s.timeout);clearTimeout(s.lost);clearInterval(s.meter);
  if($('replace').open)$('replace').close();
  CastSource.preview(null);
  if(s.dc?.readyState==='open'){
    try{s.dc.send('stop');}catch{}
    setTimeout(()=>s.pc?.close(),250);
  }else s.pc?.close();
  if(s.paired&&sources.read().surface!=='browser')sources.set({...sources.read(),sound:false});
  $('code').value=s.paired?'':s.entered;
  $('code').placeholder='0000  0000';
  if(s.live) {
    clearDisplay();
    $('audio').textContent='已停止';
    $('note').textContent='显示上次投屏结束前的数据。';
  }else clearInfo();
  lock(false);status(error?'连接未完成':'等待配对',error?'error':'');say(note,error);
}
function check(s){if(s!==current)throw new DOMException('Cancelled','AbortError');}
async function gather(s){
  const pc=s.pc;
  if(pc.iceGatheringState==='complete')return;
  await new Promise(resolve=>{
    const finish=()=>{clearTimeout(t);pc.removeEventListener('icegatheringstatechange',test);resolve();};
    const test=()=>{if(pc.iceGatheringState==='complete')finish();};
    const t=setTimeout(finish,2100);
    pc.addEventListener('icegatheringstatechange',test);
    s.abort.signal.addEventListener('abort',finish,{once:true});test();
  });
  check(s);
}
function prefer(transceiver,mode) {
  if(!transceiver.setCodecPreferences || !RTCRtpSender.getCapabilities)return;
  const all=RTCRtpSender.getCapabilities('video')?.codecs||[];
  const wanted=mode==='vp8'?'video/vp8':mode==='vp9'?'video/vp9':'video/h264';
  const primary=all.filter(c=>c.mimeType.toLowerCase()===wanted);
  const rest=all.filter(c=>!primary.includes(c));
  if(!primary.length)return;
  try{transceiver.setCodecPreferences(primary.concat(rest));}catch{}
}
function live(s) {
  if(current!==s)return;
  clearTimeout(s.lost);clearTimeout(s.timeout);
  status('投屏中','live');
  $('stop').textContent='停止投屏';
  s.live=true;showOptions();
  $('switchSource').hidden=$('refresh').hidden=false;
  if(!s.changingSource&&!s.changing){
    $('mode').disabled=false;
    say((s.compat?(s.config.height===2160?'未匹配到互动 4K，已改用普通 4K 直连。':'互动通道不可用，已切到普通直连。'):'')+CastSource.liveText(s.input));
  }
}
function sendPreference(s){
  if(current===s && s.dc?.readyState==='open'){
    const {width,height,fps}=s.config;
    s.dc.send('mode '+width+' '+height+' '+fps);
  }
}
async function setEncoder(s,config,level=0){
  const choices=config.hdOnly?['maintain-resolution',null]:level||config.fps>60?['maintain-framerate','balanced',null]:config.fps>=60?
    ['maintain-framerate-and-resolution','maintain-resolution',null]:['maintain-resolution',null];
  for(const choice of choices){
    check(s);
    const params=s.sender.getParameters();
    if(!params.encodings?.[0])throw Error('未建立编码通道');
    if(choice)params.degradationPreference=choice;
    Object.assign(params.encodings[0],VideoPace.target(config,level));
    try{
      await s.sender.setParameters(params);
      s.preference=choice;
      return;
    }catch(e){
      if(!choice)throw e;
    }
  }
}
// A frame-rate estimate is used by WebCodecs for rate control. Some
// hardware paths accept e.g. 165 as their estimate and still encode new
// input at 240. Keep the track request and every real timestamp intact.
async function supportedMode(s,config){
  const {width,height,codec='avc1.64002a',bitrate,fps}=config;
  const choice=height===2160?'gpu':$('strategy').value;
  s.probes??=new Map();
  // Keep the chosen fast encoder on a 240 -> 120 negotiation. Some
  // hardware paths queue multiple frames even at the lower rate.
  const retainCpu=choice==='auto'&&height===1080&&fps===120&&s.cpuAt240===true;
  const id=[width,height,codec,bitrate,fps,choice,retainCpu].join('/');
  if(s.probes.has(id))return s.probes.get(id);
  // The browser can impose different limits on its two H.264 implementations.
  // Probe the real target first. Keep a tested alternative for encoder failures.
  const probe=async engine=>{
    const hints=[fps,...[180,165,144,120,90,60].filter(n=>n<fps)];
    for(const hint of hints){
      check(s);
      try{
        const caps=await VideoEncoder.isConfigSupported({codec,width,height,framerate:hint,bitrate,
          avc:{format:'annexb'},hardwareAcceleration:engine==='cpu'?'prefer-software':'prefer-hardware',latencyMode:'realtime'});
        if(caps.supported)return {engine,hint};
      }catch{}
    }
    return null;
  };
  const gpu=await probe('gpu');
  const fast=height===1080&&(fps>120||retainCpu);
  const cpu=height!==2160&&(fast||choice==='cpu'||!gpu)?await probe('cpu'):null;
  const first=selectEncoder(choice,config,gpu,cpu,navigator.hardwareConcurrency,retainCpu);
  if(height===1080&&fps===240&&choice==='auto')s.cpuAt240=first?.engine==='cpu';
  const match=first?{...config,...first,second:first===gpu?cpu:gpu,autoEngine:choice==='auto'}:null;
  s.probes.set(id,match);
  return match;
}
async function chooseProfile(s,profile,step){
  if(profile instanceof FramePriority){
    step??=profile.best();
    while(step!=null){
      const choice=profile.mode(step);
      const config=await supportedMode(s,choice);
      if(config)return {config,step};
      // Lower levels (720p or lower rate) may be available even if a
      // hardware encoder refuses 5.2 at every rate-control estimate.
      step=profile.reject(choice.height,choice.fps);
    }
  }else{
    const config=await supportedMode(s,profile.mode(step||0));
    if(config)return {config,step:step||0};
  }
  return null;
}
function controller(target,caps){
  return target.priority?new FramePriority(target,caps):new InteractivePace(target);
}
async function setQuality(s,config) {
  await CastSource.quality(s.input.track,config);
  check(s);
  if(s.fast)s.fast.postMessage({quality:config});
  else await setEncoder(s,config);
  check(s);
  s.pace=new VideoPace();
}
async function changeMode(){
  const s=current;
  if(!s?.live||s.changing||s.changingSource||s.repairing)return;
  const next=modes[$('mode').value],old=s.config,goal=s.deskPace?.target||(old.priority?(old.hdOnly?modes.rtcHd:modes.rtcBoost):old);
  if(!!next.fallback!==!!s.fast)return;
  s.changing=true;
  $('refresh').disabled=$('switchSource').disabled=$('mode').disabled=$('strategy').disabled=$('adaptive').disabled=true;
  say('正在切换画质，声音会继续播放…');
  let attempted=false;
  try{
    const profile=s.fast&&controller(next,s.caps);
    const pick=profile?await chooseProfile(s,profile):{config:next};
    check(s);
    if(!pick||profile&&next.height===2160&&next.fps>s.uhd){
      $('mode').value=Object.keys(modes).find(key=>modes[key]===goal);
      say('当前设备无法用所选互动档，请尝试其他画质或普通直连。',true);
      return;
    }
    attempted=true;
    await setQuality(s,pick.config);
    s.config=pick.config;s.last=s.prior=s.rtcDisplay=undefined;sendPreference(s);
    if(profile){
      s.deskPace=profile;
      profile.applied(pick.step,performance.now());
    }
    say('目标画质已切换。请等几秒，再看投影端回传的分辨率与帧率。');
  }catch{
    if(current!==s)return;
    $('mode').value=Object.keys(modes).find(key=>modes[key]===goal);
    if(attempted)try{await setQuality(s,old);}catch{}
    if(current===s)say('浏览器未能切换画质，请停止后重新选择。',true);
  }finally{
    s.changing=false;
    if(current===s){$('refresh').disabled=$('switchSource').disabled=$('mode').disabled=false;showOptions();}
  }
}
async function adjustInteractive(s,step){
  if(current!==s||!s.live||!s.fast||s.changing||s.changingSource||s.repairing)return;
  const profile=s.deskPace;
  if(!profile||step===profile.step)return;
  s.changing=true;
  $('refresh').disabled=$('switchSource').disabled=$('mode').disabled=$('strategy').disabled=$('adaptive').disabled=true;
  try{
    const pick=await chooseProfile(s,profile,step);
    check(s);
    if(!pick)throw Error();
    if(pick.step!==profile.step)await setQuality(s,pick.config);
    check(s);
    s.config=pick.config;profile.applied(pick.step,performance.now());
  }catch{
    if(current!==s)return;
    profile.clear();
    if(!profile.target.priority&&!$('adaptive').checked)$('adaptive').checked=true;
    say('浏览器暂停了自动调整。可手动切换一次画质。',true);
  }finally{
    s.changing=false;
    if(current===s)$('refresh').disabled=$('switchSource').disabled=$('mode').disabled=$('strategy').disabled=$('adaptive').disabled=false;
  }
}
function showSource(s,input){
  s.input=input;
  s.stages?.reset();
  s.deskPace?.clear();
  s.pace.previous=null;
  s.last=s.prior=s.capture=undefined;
  s.energy=s.soundAt=s.heardAt=undefined;
  s.remoteEnergy=s.remote?.audioEnergy||0;
  CastSource.watch(input,text=>{if(current===s&&s.input===input)stop(text);});
  check(s);
  sources.set(input);
  $('audio').textContent=CastSource.audioStatus(input);
  CastSource.preview(input);
}
function switching(s,on){
  s.changingSource=on;
  $('switchSource').disabled=on;
  $('mode').disabled=$('strategy').disabled=on;
}
function openReplace(){
  const s=current;
  if(!s?.live||s.changing||s.changingSource||s.repairing)return;
  nextSources.set(s.input);
  $('replace').showModal();
}
async function replaceSource(){
  const s=current;
  $('replace').close();
  if(!s?.live||s.changing||s.changingSource||s.repairing)return;
  switching(s,true);
  const previous=s.input,selection=nextSources.read();
  say('原画面继续投放。'+CastSource.prompt(selection));
  let next,started=false;
  try{
    next=await CastSource.request(selection,s.config,s.abort.signal);
    check(s);
    if(!CastSource.valid(next))throw Error('新画面已关闭。');
    if(s.fast){
      fastSource(s,next);
      showSource(s,next);
      CastSource.release(previous);
      say(CastSource.liveText(next));
      return;
    }
    // Keep the old capture alive until the new tracks are accepted by both senders.
    started=true;
    if(previous.audio)await s.audioSender.replaceTrack(null);
    check(s);
    await s.sender.replaceTrack(next.track);
    check(s);
    if(next.audio)await s.audioSender.replaceTrack(next.audio);
    check(s);
    if(!CastSource.valid(next))throw Error('新画面已关闭。');
    showSource(s,next);
    CastSource.release(previous);
    say(CastSource.liveText(next));
  }catch(e){
    if(current!==s)return;
    if(started){
      try{
        await s.audioSender.replaceTrack(null);
        await s.sender.replaceTrack(previous.track);
        await s.audioSender.replaceTrack(previous.audio||null);
        check(s);
        if(!CastSource.valid(previous))throw Error();
      }catch{
        if(current===s)stop('切换失败，原画面已断开，请重新连接。',true);
        return;
      }
    }
    CastSource.release(next);
    say((started?'未能切到新画面。':CastSource.failure(e))+'仍在投放原画面。',e.name!=='NotAllowedError'&&e.name!=='AbortError');
  }finally{
    if(current===s)switching(s,false);
  }
}
async function handleUhdFailure(s){
  if(current!==s||!s.fast)return;
  s.uhd=0;
  if(s.deskPace?.target.height!==2160){showOptions();return;}
  if(s.changing||s.changingSource||s.repairing){
    setTimeout(()=>handleUhdFailure(s),180);
    return;
  }
  if(!$('adaptive').checked){
    stop('投影端无法解码互动 4K。已按固定分辨率设置停止，可重试普通 4K 或互动 1080p。',true);
    return;
  }
  $('mode').value='desk';
  await changeMode();
  if(current!==s)return;
  if(s.config.height>1080)stop('投影无法解码互动 4K，请尝试普通 4K。',true);
  else say('投影端未能解码互动 4K，已切至互动 1080p。若需要 4K，请停止后尝试普通直连。');
}
// New receivers can reject a hardware format without dropping the authenticated
// socket. Only act on the exact active format, including during a manual change.
async function handleRateFailure(s,m){
  if(current!==s||!s.live||!s.fast||s.config.fps!==m.rejectFps||s.config.height!==m.rejectHeight)return;
  if(s.changing||s.changingSource||s.repairing)return; // reported again with the next statistics
  const profile=s.deskPace;
  if(profile instanceof FramePriority){
    const next=profile.reject(m.rejectHeight,m.rejectFps);
    if(next!=null)await adjustInteractive(s,next);
  }else{
    if(!$('adaptive').checked && profile.target.height!==720){
      stop('投影解码器无法使用这个高刷档，请选「高帧优先」或较低帧率。',true);
      return;
    }
    $('mode').value=m.rejectHeight===1080?(m.rejectFps>120?'desk720x':'desk720h'):
      m.rejectFps>120?'desk720h':'desk720';
    await changeMode();
  }
  if(current!==s)return;
  if(s.config.fps===m.rejectFps&&s.config.height===m.rejectHeight)
    stop('投影无法解码该档，请改用互动 720p 60 帧。',true);
  else say('已按投影解码能力改为 '+s.config.height+'p · '+s.config.fps+' 帧，声音继续传输。');
}
function fastSource(s,input,reason){
  const video=new MediaStreamTrackProcessor({track:input.track,maxBufferSize:1}).readable;
  const audio=!reason&&input.audio?new MediaStreamTrackProcessor({track:input.audio,maxBufferSize:6}).readable:null;
  const reader=(s.reader||0)+1;
  s.fast.postMessage({video,audio,reader,refresh:reason==='refresh',restore:reason==='restore'},audio?[video,audio]:[video]);
  s.reader=reader;
}
function checkReader(s,m){
  if(!s.live||m.checkReader!==s.reader||Date.now()-m.at>480||
     s.changingSource||s.changing||s.repairing||!CastSource.valid(s.input))return;
  const track=s.input.track;
  // A track may legitimately go quiet when the browser does not support
  // minimum capture rate. Never widen permission or replace a muted source.
  if(track.muted||!track.enabled||!(track.getConstraints().frameRate?.min>=2))return;
  try{fastSource(s,s.input,'restore');}
  catch{say('没有读取到新画面。请检查被投窗口，或点「刷新画面」。',true);}
}
async function interactive(s,ip,code){
  if(!window.MediaStreamTrackProcessor||!window.VideoEncoder)return false;
  const target=s.config,initial=controller(target,{});
  const pick=await chooseProfile(s,initial);
  check(s);
  if(!pick)return false;
  return new Promise((resolve,reject)=>{
    const worker=s.fast=new Worker('interactive.js');
    const fault=text=>{
      if(current!==s)return;
      if(s.live)stop(text,true);
      else reject(Error(text));
    };
    s.abort.signal.addEventListener('abort',()=>resolve(false),{once:true});
    worker.onerror=()=>fault('无法启动互动编码，请改用普通直连。');
    worker.onmessage=async e=>{
      if(current!==s)return;
      const m=e.data;
      if(m.error){fault(m.error);return;}
      if(m.fallback){worker.terminate();s.fast=null;resolve(false);return;}
      if(m.rejectFps){handleRateFailure(s,m);return;}
      if(m.requestHd){handleUhdFailure(s);return;}
      if(m.checkReader){checkReader(s,m);return;}
      if(m.ready){
        s.uhd=m.uhd||0;s.caps=m.caps||{};s.allowMeter=m.meter;showOptions();
        s.paired=true;s.entered='';$('code').placeholder='已配对';
        try{
          const profile=s.deskPace=controller(target,s.caps);
          const match=await chooseProfile(s,profile);
          check(s);
          if(!match)throw Error('当前没有可用的 H.264 编码档，请尝试普通直连。');
          if(match.config!==pick.config||match.config.height!==target.height||match.config.fps!==target.fps)
            await setQuality(s,match.config);
          check(s);
          s.config=match.config;
          profile.applied(match.step,performance.now());
          fastSource(s,s.input);
        }catch(e){fault(e.message?.includes('没有可用')?e.message:'浏览器未能应用投影画质，请选择普通直连。');return;}
        live(s);resolve(true);
      }else if(m.metrics)fastMetrics(s,m.metrics);
    };
    s.timeout=setTimeout(()=>fault('互动投屏连接超时，请检查投影上的地址和配对码。'),27000);
    worker.postMessage({init:true,config:pick.config,ip,code});
  });
}
function displayStatus(s,r,fresh){
  if(current!==s||!s.live)return;
  $('rateRow').hidden=false;
  $('tryHigh').hidden=!(fresh&&s.fast&&s.deskPace?.target===modes.hdBoost&&
    r.hz>=239&&(!s.caps?.hz1080||s.caps.hz1080>=239)&&
    s.config.fps<240&&s.config.fps===s.caps?.rate1080&&!s.deskPace.blocked.size&&
    !s.changing&&!s.changingSource&&!s.repairing);
  const shortHz=v=>Number(v.toFixed(1))+' Hz';
  $('display').textContent=fresh&&r.hz>0?'投影当前 '+shortHz(r.hz)+
    (r.maxHz>0?' · 最高 '+shortHz(r.maxHz):''):'等待投影刷新率…';
  const reported=fresh&&typeof r.meter==='boolean'&&(!s.fast||s.allowMeter);
  const wait=s.pendingMeter;
  if(wait&&(reported&&r.meter===wait.on||performance.now()-wait.at>=3500))s.pendingMeter=null;
  if(!s.pendingMeter&&reported)$('showRate').checked=r.meter;
  const channel=s.fast?s.allowMeter:s.dc?.readyState==='open';
  $('showRate').disabled=!reported||!channel||!!s.pendingMeter;
  $('meterText').textContent=s.pendingMeter?'等待投影确认…':fresh&&!reported?
    '投影角标需接收端 1.5':'在投影上显示刷新率';
}
$('tryHigh').onclick=()=>{
  const s=current;
  if(!s?.live||!s.fast||s.changing||s.changingSource||s.repairing||
     $('tryHigh').hidden||$('mode').disabled||$('mode').value!=='hdBoost')return;
  $('tryHigh').hidden=true;
  $('mode').value='desk240';
  changeMode();
};
$('showRate').onchange=()=>{
  const s=current,on=$('showRate').checked;
  if(!s?.live||$('showRate').disabled)return;
  try{
    if(s.fast&&s.allowMeter)s.fast.postMessage({meter:on});
    else if(s.dc?.readyState==='open')s.dc.send(on?'meter 1':'meter 0');
    else throw Error();
    s.pendingMeter={on,at:performance.now()};
    $('showRate').disabled=true;$('meterText').textContent='等待投影确认…';
  }catch{
    $('showRate').checked=!on;
    say('投影显示开关暂不可用，请按遥控器 ↑ 切换。',true);
  }
};
function fastMetrics(s,m){
  const r=m.stats,fresh=r&&m.age<3500;
  const auto=s.deskPace;
  const history=s.stages??=new StageHistory();
  if(s.changing||s.changingSource||s.repairing||s.input.track.muted)history.reset();
  const recent=s.changing||s.changingSource||s.repairing||s.input.track.muted?null:history.observe(s.config,m,performance.now());
  if(auto&&!s.changing&&!s.changingSource&&!s.repairing){
    const step=auto.target.priority||$('adaptive').checked?auto.sample(m,performance.now()):0;
    if(step!=null&&step!==auto.step)adjustInteractive(s,step);
  }
  $('source').textContent=s.input.kind.name+'  ·  '+dim(m.sourceW,m.sourceH)+'  ·  '+n(m.captured)+' 帧/秒';
  $('sender').textContent=dim(m.codedW||s.config.width,m.codedH||s.config.height);
  $('sendDetail').textContent=n(m.sent)+' 帧/秒 · '+(m.engine==='cpu'?'CPU 优先':'显卡优先');
  $('receiver').textContent=fresh?dim(r.width,r.height):'—';
  $('recvDetail').textContent=!fresh?'等待回传':r.decodedFps!=null?
    n(r.decodedFps)+' 帧/秒 · 提交 '+n(r.fps):n(r.fps)+' 帧/秒 · 跳过 '+(r.framesDropped||0)+' 帧';
  $('bitrate').textContent=n(m.rate)+' Mbps';
  $('netDetail').textContent=m.showMs&&fresh&&!m.quiet?'显示回执 '+Math.round(m.showMs)+' 毫秒':'互动直连';
  displayStatus(s,r,fresh);
  $('audio').textContent=s.input.audio&&fresh&&r.audible?(r.playingAudio?'投影正在播放声音':'投影端收到声音'):CastSource.audioStatus(s.input);
  let note='互动模式优先发送最新画面。显示回执含编码、传输、解码提交和回程时间。';
  if(s.input.track.muted)note='系统暂停了共享画面，请恢复被投窗口。';
  else if(!fresh)note='等待投影端回传数据…';
  else if(m.backlog)note='投影反馈变慢，电脑正在合并旧画面。请检查局域网和投影接收负载。';
  else if(m.quiet)note='静止时会减少发送。若页面正在滚动，请展开被投窗口，或点「刷新画面」。';
  else if(auto?.target.priority){
    const {height,fps}=s.config;
    const tip=explainSpeed(s.config,m,auto)||recent?.note||(height===720?'已优先保留帧率。':'以实际发送与投影输出为准。');
    note=(auto.target.trial?'1080p 试播':auto.target.hdOnly?'1080p 优先':'高帧优先')+' · 目标 '+(auto.target.hdOnly?'':height+'p ')+fps+' 帧。'+tip;
  }
  else if(explainSpeed(s.config,m,auto))note=explainSpeed(s.config,m,auto);
  else if(recent?.note)note=recent.note;
  else if(auto?.step)note='正在使用 '+s.config.height+'p 减少卡顿，稳定后恢复 '+auto.target.height+'p。关闭自动调整可立即请求恢复。';
  else if(m.bitrate<s.config.bitrate)note='已临时降低码率以减少积压，稳定后会逐步恢复。';
  else if(m.showMs>135)note='显示回执较慢。建议先试互动 720p，并检查无线信号。';
  $('note').textContent=note;
  $('more').hidden=false;
  $('details').dataset.mode=$('mode').selectedOptions[0].textContent;
  $('details').textContent=[
    ...(recent?[recent.line,...(recent.note?['近期差距  '+recent.note]:[])]:[]),
    '互动直连  '+dim(s.config.width,s.config.height)+' / '+s.config.fps+' 帧    码率目标 '+n(m.bitrate/1e6)+' Mbps',
    '电脑采集  '+n(m.captured)+' 帧/秒    已发送 '+m.frames+' 帧    等待接收 '+m.inFlight+' 帧    等待显示共 '+m.unshown+' 帧    接收 / 显示上限 '+m.inputLimit+' / '+m.renderLimit+' 帧',
    '画面来源  '+dim(m.sourceW,m.sourceH)+'    实际编码 '+dim(m.codedW,m.codedH)+(m.nativeShape?'    按原比例发送':''),
    '编码选择  '+(m.engine==='cpu'?'优先 CPU':'优先显卡')+'    本次编码平均 '+n(m.enc)+' 毫秒    参考 '+m.hint+' 帧/秒',
    '传输与接收回执约  '+n(m.transit)+' 毫秒（含接收端入队，非单向网络延迟）',
    '高刷检测  '+(fresh&&r.inputFps!=null?'每秒收到 '+n(r.inputFps)+' 张新画面，解码 '+n(r.decodedFps)+' 张，提交 '+n(r.fps)+' 张':'升级到接收端 1.6 可区分到达、解码和提交'),
    '电脑发送已排除静止补发。组合使用 1.5 以上接收端时，提交帧率也排除静止补发。',
    '投影硬解申报  1080p '+(s.caps?.rate1080||'未知')+'    720p '+(s.caps?.rate720||'未知')+' 帧/秒',
    '投影显示可选  1080p '+(s.caps?.hz1080||'未知')+'    720p '+(s.caps?.hz720||'未知')+' Hz',
    '采集最长间隔  '+n(m.peakCaptureGap)+' 毫秒    重试采集 '+m.sourceRepairs+' 次',
    '累计合并  '+m.merged+' 帧    重复提交 '+m.repeatFrames+' 帧    刷新画面 '+m.refreshes+' 次    编码重启 '+m.encoderRestarts+' 次    跳过音频 '+m.droppedAudio+' 段',
    '接收回执  '+n(m.ackMs)+' 毫秒    显示回执 '+n(m.showMs)+' 毫秒',
    '最近显示回执  95% 在 '+Math.ceil(m.p95)+' 毫秒内    最长接收 '+n(m.peakWait)+' 毫秒    最长显示 '+n(m.peakShow)+' 毫秒',
    '画面回执间隔超过 350 毫秒  '+m.stalls+' 次    最长 '+n(m.peakPause)+' 毫秒    补发关键帧 '+m.probes+' 次    清理积压 '+m.lateResets+' 次',
    '投影解码  '+n(r?.decodeMs)+' 毫秒    已提交 '+(r?.frames??'—')+' 帧    跳过 '+(r?.framesDropped??'—')+' 帧    解码重启 '+(r?.decoderRestarts??'—')+' 次',
    '投影解码器  '+(r?.decoderName||'未报告')+(r?.operatingFps?'    申请 '+r.operatingFps+' 帧/秒':''),
    '互动 4K  '+(s.uhd?'接收端支持至 '+s.uhd+' 帧/秒':'接收端未报告支持，需新版和 4K 硬解'),
    '投影有效输出  '+(r?.originals!=null?r.originals+' 帧，已排除静止补发':'接收端未单独统计'),
    '投影显示  '+(r?.displayMode||'—')+'    低延迟解码 '+(r?.lowLatency?'已开启':'未报告开启'),
    '显示回执以解码器提交画面为准，未计入投影光学显示和系统插帧时间。'
  ].join('\n');
}
async function matchRtcDisplay(s,r,t){
  if(!s.rtcDisplay)s.rtcDisplay={display:new DisplayRate(),since:t-950};
  const observer=s.rtcDisplay;
  const fps=observer.display.sample(r,s.seen,t-observer.since,s.config.fps);
  if(!fps||fps===s.config.fps||t<observer.retry)return;
  const base=s.config.hdOnly?modes.rtcHd:modes.rtcBoost;
  const next={...base,fps,bitrate:Math.round(base.bitrate*Math.sqrt(fps/base.fps))};
  // Keep a congestion reduction in effect across display rate changes.
  s.changing=true;
  $('refresh').disabled=$('switchSource').disabled=$('mode').disabled=true;
  try{
    await CastSource.quality(s.input.track,next);check(s);
    await setEncoder(s,next,s.pace.level);check(s);
    s.config=next;s.pace.previous=null;observer.since=t;sendPreference(s);
  }catch{
    observer.retry=t+15000;
    if(current===s)await CastSource.quality(s.input.track,s.config).catch(()=>{});
  }finally{
    s.changing=false;
    if(current===s)$('refresh').disabled=$('switchSource').disabled=$('mode').disabled=false;
  }
}
async function recover(s,action){
  if(current!==s||!s.live||s.repairing||s.changing||s.changingSource)return;
  if(action.refresh&&!action.automatic&&s.lastRefresh&&performance.now()-s.lastRefresh<1200)return;
  if(action.refresh&&!action.automatic)s.lastRefresh=performance.now();
  s.repairing=true;
  $('refresh').disabled=$('mode').disabled=$('strategy').disabled=$('switchSource').disabled=true;
  try{
    if(s.fast){
      fastSource(s,s.input,'refresh');
    }
    else{
      const track=s.input.track;
      if(action.refresh){
        await s.sender.replaceTrack(null);
        check(s);
        if(!CastSource.valid(s.input))throw Error();
        await s.sender.replaceTrack(track);
        check(s);
        s.repairs++;
        s.pace.resetAt=performance.now();
      }
      await setEncoder(s,s.config,action.level);
      check(s);
      s.pace.level=action.level;
      s.pace.previous=null;
    }
    if(action.refresh)say('已请求刷新画面。若窗口已最小化，请恢复被投窗口。');
  }catch{
    if(current!==s)return;
    if(!s.fast&&!s.sender?.track)stop('画面未能恢复，请重新连接。',true);
    else say('浏览器未能调整视频参数，可尝试手动切换画质。',true);
  }finally{
    s.repairing=false;
    if(current===s)$('refresh').disabled=$('mode').disabled=$('strategy').disabled=$('switchSource').disabled=false;
  }
}
async function start() {
  if(current)return;
  const ip=$('ip').value.trim();
  const code=$('code').value.replace(/\s+/g,'');
  if(!/^(\d{1,3}\.){3}\d{1,3}$/.test(ip)||ip.split('.').some(v=>+v>255)){
    say('请先输入投影上显示的 IPv4 地址。',true);$('ip').focus();return;
  }
  if(!/^\d{8}$/.test(code)){
    say('请输入两组共 8 位的配对码。',true);$('code').focus();return;
  }
  if(!navigator.mediaDevices?.getDisplayMedia || !window.RTCPeerConnection){
    say('此浏览器不支持共享，请用新版 Chrome 或 Edge 打开。',true);return;
  }
  let config=modes[$('mode').value];
  const selection=sources.read();
  const s=current={abort:new AbortController(),config,choice:$('strategy').value,entered:$('code').value,pace:new VideoPace(),repairs:0};
  lock(true);clearInfo();status('选择画面','busy');
  // Keep the pairing code out of a screen capture, including its first frame.
  $('code').value='';$('code').placeholder='等待配对';
  $('stop').textContent='取消连接';
  say(CastSource.prompt(selection));
  try{
    const input=await CastSource.request(selection,config,s.abort.signal);
    check(s);
    showSource(s,input);
    if(config.fallback){
      status('互动配对','busy');say('正在连接低延迟通道…');
      const ready=await interactive(s,ip,code);
      check(s);clearTimeout(s.timeout);
      if(ready)return;
      $('mode').value=config.fallback;
      config=s.config=modes[config.fallback];
      s.compat=true;showTarget();
      await CastSource.quality(input.track,config).catch(()=>{});
      check(s);
    }
    const {fps,bitrate}=config;
    const {track,audio,stream}=input;
    const pc=s.pc=new RTCPeerConnection({iceServers:[],bundlePolicy:'max-bundle'});
    const dc=s.dc=pc.createDataChannel('screen');
    dc.onopen=()=>sendPreference(s);
    dc.onmessage=e=>{
      if(current!==s || typeof e.data!=='string')return;
      if(e.data==='stop'){stop('投影端已停止播放。');return;}
      try{
        const r=JSON.parse(e.data);
        if(r.type==='stats'){
          s.remote=r;s.seen=performance.now();
          if(!s.live && r.frames>0)live(s);
        }
      }catch{}
    };
    dc.onclose=()=>{if(current===s&&s.live)stop('接收端已退出或连接已断开。');};
    pc.onconnectionstatechange=()=>{
      if(current!==s)return;
      switch(pc.connectionState){
        case 'connected':live(s);break;
        case 'failed':case 'closed':stop('无法建立局域网视频连接。请检查网络隔离或防火墙，确认两台设备互通。',true);break;
        case 'disconnected':
          status('等待恢复','busy');clearTimeout(s.lost);
          s.lost=setTimeout(()=>{if(current===s)stop('网络已断开，请重新配对。',true);},11500);break;
      }
    };
    const video=pc.addTransceiver(track,{direction:'sendonly',streams:[stream],
      sendEncodings:[{maxBitrate:bitrate,maxFramerate:fps,scaleResolutionDownBy:1}]});
    s.sender=video.sender;
    prefer(video,$('codec').value);
    // Negotiate a send slot even for a silent start so a later selection can add sound.
    s.audioSender=pc.addTransceiver(audio||'audio',{direction:'sendonly',streams:[stream],sendEncodings:[{maxBitrate:128000}]}).sender;
    status('正在配对','busy');say('正在核对投影并建立局域网连接…');
    s.timeout=setTimeout(()=>{if(current===s)stop('连接超时，请查看投影显示的地址与配对码。',true);},32000);
    await pc.setLocalDescription(await pc.createOffer());
    await gather(s);check(s);
    const answer=await api('pair',{ip,code,sdp:pc.localDescription.sdp},s.abort.signal);
    check(s);
    if(!answer.ok)throw Error(answer.message||'无法连接投影仪。');
    s.paired=true;s.entered='';$('code').value='';$('code').placeholder='已配对';
    await pc.setRemoteDescription({type:'answer',sdp:answer.sdp});
    await setEncoder(s,config).catch(()=>{});
    check(s);
    s.meter=setInterval(()=>metrics(s),1000);metrics(s);
  } catch(e) {
    if(current!==s)return;
    if(e.name==='NotAllowedError'||e.name==='AbortError')stop(CastSource.failure(e));
    else stop(e.message==='Failed to fetch'?'本机程序已退出，请重新打开 N3Cast.exe。':CastSource.failure(e),true);
  }
}

function dim(w,h){return w&&h?w+' × '+h:'—';}
function n(v){return typeof v==='number'?v.toFixed(1):'—';}
async function metrics(s) {
  if(current!==s||s.measuring)return;
  s.measuring=true;
  try{
    const report=await s.pc.getStats();check(s);
    const all=Array.from(report.values());
    const v=all.find(x=>x.type==='outbound-rtp'&&x.kind==='video'&&!x.isRemote);
    const path=all.find(x=>x.type==='candidate-pair' && x.state==='succeeded' && x.nominated);
    const {track,kind}=s.input,src=track.getSettings();
    const sourceVideo=all.find(x=>x.type==='media-source' && x.kind==='video');
    const frames=track.stats?.totalFrames;
    const moment=performance.now();
    let captured=sourceVideo?.framesPerSecond;
    if(frames!=null && s.capture && moment-s.capture.at>300)
      captured=(frames-s.capture.frames)*1000/(moment-s.capture.at);
    if(frames!=null)s.capture={frames,at:moment};
    $('source').textContent=kind.name+'  ·  '+dim(src.width,src.height)+(captured!=null?'  ·  '+n(captured)+' 帧/秒':'');
    if(!v)return;
    const now=performance.now(),last=s.last,sec=last?(v.timestamp-last.timestamp)*.001:0;
    const fps=sec>0?(v.framesEncoded-last.framesEncoded)/sec:v.framesPerSecond;
    const rate=sec>0?(v.bytesSent-last.bytesSent)*8/1e6/sec:undefined;
    const encoder=report.get(v.codecId)?.mimeType?.split('/')[1]||'';
    const delay=path?.currentRoundTripTime;
    const r=s.remote,fresh=r&&now-s.seen<3600;
    displayStatus(s,r,fresh);
    const audio=all.find(x=>x.type==='media-source'&&x.kind==='audio');
    if(s.input.audio?.readyState==='live'){
      const energy=audio?.totalAudioEnergy??0;
      if(energy>(s.energy??0)+0.0000001 || audio?.audioLevel>0.0005)s.soundAt=now;
      s.energy=energy;
      if(fresh && r.audioEnergy>(s.remoteEnergy??0)+0.0000001)s.heardAt=now;
      if(fresh)s.remoteEnergy=r.audioEnergy;
      const active=now-s.soundAt<2600,heard=now-s.heardAt<2600;
      $('audio').textContent=heard?'投影端收到声音':active?'正在发送声音':'音轨静音中';
      if(!fresh && !s.live)$('audio').textContent=CastSource.audioStatus(s.input);
    }else $('audio').textContent=CastSource.audioStatus(s.input);
    $('sender').textContent=dim(v.frameWidth,v.frameHeight);
    $('sendDetail').textContent=n(fps)+' 帧/秒 · '+encoder;
    $('receiver').textContent=fresh?dim(r.width,r.height):'—';
    $('recvDetail').textContent=fresh?n(r.fps)+' 帧/秒 · 丢 '+(r.framesDropped||0)+' 帧':'等待回传';
    $('bitrate').textContent=n(rate)+' Mbps';
    $('netDetail').textContent=delay==null?'局域网直连':'往返 '+Math.round(1000*delay)+' 毫秒';
    const lost=r?Math.max(0,r.packetsLost||0):0;
    const diff=s.prior&&r ? Math.max(0,lost-s.prior.lost):0;
    const dropped=s.prior&&r ? Math.max(0,(r.framesDropped||0)-s.prior.dropped):0;
    const action=s.pace.sample(fresh&&s.live&&!s.changing&&!s.changingSource&&!s.repairing?{
      at:s.seen,tx:v.framesEncoded,rx:r.frames,captured:frames??sourceVideo?.frames,
      packets:v.packetsSent,queue:v.totalPacketSendDelay||0,rtt:1000*(delay||0),dropped:r.framesDropped||0,lost,
      limited:['cpu','bandwidth'].includes(v.qualityLimitationReason),fps,target:s.config.fps
    }:null);
    if(action)recover(s,{...action,automatic:true});
    else if(s.config.priority&&fresh&&s.live&&!s.changing&&!s.changingSource&&!s.repairing)
      matchRtcDisplay(s,r,now);
    const small=v.frameWidth && Math.max(v.frameWidth/s.config.width,v.frameHeight/s.config.height)<.9;
    let note;
    if(!fresh)note='正在等待投影端回传数据…';
    else if(track.muted)note='系统暂停了共享画面，请展开被投窗口。';
    else if(s.pace.stalled>0)note='正在检查投影画面是否停止更新…';
    else if(s.pace.level)note='正在降低发送负载，画面稳定后会逐步恢复。操作页面可试互动直连档。';
    else if(diff>=3)note='投影端出现丢包。请检查无线信号，或尝试较低的目标画质。';
    else if(dropped>2 || (fps>16 && r.fps<fps*.68 && s.prior?.behind))note='解码帧率低于发送帧率。如有卡顿，可先试 1080p · 30 帧。';
    else if(s.config.fps>60 && r.maxHz && r.maxHz+1<s.config.fps)note='安卓系统未开放目标刷新率。请以实际显示模式和解码帧率为准。';
    else if(v.qualityLimitationReason==='cpu')note='发送端处理速度受限。如有卡顿，可降低画质或切换视频编码。';
    else if(v.qualityLimitationReason==='bandwidth')note='连接正在调整码率，网络带宽可能限制画质。';
    else if(s.config.priority)note='普通直连 · 当前目标 '+s.config.fps+' 帧/秒。浏览器会根据网络和性能调整清晰度。';
    else if(small)note='当前发送尺寸低于目标，可能受原始尺寸、编码器或网络影响。';
    else if(fps<10)note='画面更新较少。静止画面通常只在内容变化时发送新帧。';
    else note='遥控器按“确定”查看实时数据，按“返回”停止播放。';
    $('note').textContent=note;
    $('more').hidden=false;
    $('details').dataset.mode=$('mode').selectedOptions[0].textContent;
    $('details').textContent=[
      kind.name+'采集  '+dim(src.width,src.height)+'   目标  '+dim(s.config.width,s.config.height)+' / '+s.config.fps+' 帧',
      '实际采集  '+n(captured)+' 帧/秒   投影系统模式  '+(r?.displayMode||'—'),
      '自适应级别  '+s.pace.level+' / 3    刷新画面 '+s.repairs+' 次',
      '浏览器策略  '+(s.pace.level||s.preference==='maintain-framerate'?'优先保持流畅':s.preference==='maintain-framerate-and-resolution'?'优先保持分辨率和帧率':s.preference?'优先保持分辨率':'由浏览器选择'),
      '编码器  '+(v.encoderImplementation||encoder||'—')+'   已编码 '+(v.framesEncoded||0)+' 帧',
      '解码器  '+(r?.decoderImplementation||r?.codec||'—')+'   已解码 '+(r?.framesDecoded??r?.frames??'—')+' 帧',
      '累计丢包  '+lost+'   累计丢帧  '+(r?.framesDropped??'—')+'   抖动  '+n(r?.jitter==null?undefined:r.jitter*1000)+' 毫秒',
      '音频数据包  '+(r?.audioPackets??0)+'   累计卡顿  '+(r?.freezeCount??'—')+' 次'
    ].join('\n');
    s.last=v;if(r)s.prior={lost,dropped:r.framesDropped||0,behind:fps>16&&r.fps<fps*.68};
  }catch{}finally{s.measuring=false;}
}
// Build the text from media counters only. Never include the pairing code,
// selected tab/window title, local URLs or machine and projector addresses.
$('copyDetails').onclick=async()=>{
  const node=$('details');
  if(!node.textContent)return;
  const lines=['映页 1.6 · 直连诊断',node.dataset.mode,
    '发送 '+$('sender').textContent+'    '+$('sendDetail').textContent,
    '接收 '+$('receiver').textContent+'    '+$('recvDetail').textContent,
    $('bitrate').textContent+'    '+$('netDetail').textContent,node.textContent];
  try{
    await navigator.clipboard.writeText(lines.join('\n'));
    $('copyState').textContent='已复制，不含画面和配对码';
  }catch{
    const selection=window.getSelection(),range=document.createRange();
    range.selectNodeContents(node);selection.removeAllRanges();selection.addRange(range);
    $('copyState').textContent='已选中详情，请按 Ctrl+C';
  }
};
$('adaptive').onchange=()=>{
  const s=current;
  if(!s?.deskPace||s.deskPace.target.priority)return;
  s.deskPace.clear();
  if(!$('adaptive').checked&&s.deskPace.step)adjustInteractive(s,0);
};
$('refresh').onclick=()=>{if(current)recover(current,{refresh:true,level:current.pace.level});};
$('switchSource').onclick=openReplace;
$('closeReplace').onclick=()=>$('replace').close();
$('pickNext').onclick=replaceSource;
$('find').onclick=discover;
$('strategy').onchange=async()=>{
  const s=current;
  if(s){
    const prior=s.choice;
    if(!s.live||!s.fast||s.changing||s.changingSource||s.repairing){$('strategy').value=prior;return;}
    s.changing=true;
    $('refresh').disabled=$('switchSource').disabled=$('mode').disabled=$('strategy').disabled=$('adaptive').disabled=true;
    try{
      // Reuse the selected source, current resolution, rejected rates, and
      // authenticated connection. Audio and its sequence continue unchanged.
      const preset=s.deskPace.mode(s.deskPace.step);
      const config=await supportedMode(s,preset);
      check(s);
      if(!config)throw Error();
      s.fast.postMessage({quality:config});
      s.config=config;s.choice=$('strategy').value;
      s.deskPace.applied(s.deskPace.step,performance.now());
      say('编码方式已调整。当前帧率档不变，请观察电脑发送和投影解码。');
    }catch{
      if(current!==s)return;
      $('strategy').value=prior;say('该编码方式不可用，已保留原设置。',true);
    }finally{
      s.changing=false;
      if(current===s){$('refresh').disabled=$('switchSource').disabled=$('mode').disabled=false;showOptions();}
    }
    return;
  }
  showTarget();
  say($('strategy').value==='cpu'?'优先用 CPU 编码。适合高刷新率，可能增加处理器负载。':
    $('strategy').value==='gpu'?'优先用显卡编码，减少处理器负载。':'根据档位和浏览器支持选择编码方式。');
};
$('mode').onchange=()=>{if(current)changeMode();else clearInfo();};
$('ip').oninput=()=>{ipEdited=true;};
$('code').oninput=()=>{
  const v=$('code').value.replace(/\D/g,'').slice(0,8);
  $('code').value=v.slice(0,4)+(v.length>4?'  '+v.slice(4):'');
};
$('code').onkeydown=e=>{if(e.key==='Enter')start();};
$('start').onclick=start;$('stop').onclick=()=>stop();
$('guide').onclick=()=>$('help').showModal();
$('close').onclick=()=>$('help').close();
document.addEventListener('visibilitychange',()=>{
  const v=$('preview');
  if(!v.srcObject)return;
  if(document.hidden)v.pause();else v.play().catch(()=>{});
});
window.addEventListener('pagehide',()=>{
  if(current)stop();
  navigator.sendBeacon('leave','{}');
});
setInterval(()=>api('pulse').catch(()=>{}),15000);
showTarget();
discover();
