'use strict';
const $=id=>document.getElementById(id);
const modes={
  '2160f':{width:3840,height:2160,fps:60,bitrate:30000000},
  '2160':{width:3840,height:2160,fps:30,bitrate:22000000},
  '1080x':{width:1920,height:1080,fps:240,bitrate:38000000},
  '1080h':{width:1920,height:1080,fps:120,bitrate:24500000},
  '1080f':{width:1920,height:1080,fps:60,bitrate:13500000},
  '1080':{width:1920,height:1080,fps:30,bitrate:8300000},
  '720':{width:1280,height:720,fps:30,bitrate:4200000}
};
let current,discovering=false,ipEdited=false;
function say(message,error=false){
  $('message').textContent=message;
  $('message').className=error?'hint error':'hint';
}
function status(text,cls=''){
  $('status').className=cls;$('status').querySelector('b').textContent=text;
}
function lock(on){
  for(const id of ['ip','code','sound','mode','codec']) $(id).disabled=on;
  $('find').disabled=on||discovering;
  $('start').hidden=on;
  $('movieLink').hidden=on;
  $('phoneOpen').disabled=on;
  $('stop').hidden=!on;
}
function showTarget(){
  const {width,height,fps}=modes[$('mode').value];
  $('note').textContent='目标 '+width+' × '+height+'，'+fps+' 帧/秒。'+
    (fps>60?'高刷需要投影系统开放相应模式。':height===2160?'实际清晰度还取决于网页内容。':'实际画质取决于网页、设备和网络。');
}
function clearInfo(){
  $('display').hidden=true;
  $('audio').textContent='尚未共享';
  $('sender').textContent=$('receiver').textContent=$('bitrate').textContent='—';
  $('sendDetail').textContent='实际分辨率与帧率';
  $('recvDetail').textContent='由接收端回传';
  $('netDetail').textContent='传输速率与延迟';
  showTarget();
  $('more').hidden=true;$('details').textContent='';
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
  s.abort.abort();clearTimeout(s.timeout);clearTimeout(s.lost);clearInterval(s.meter);
  if(s.stream)s.stream.getTracks().forEach(t=>t.stop());
  $('preview').srcObject=null;
  if(s.dc?.readyState==='open'){
    try{s.dc.send('stop');}catch{}
    setTimeout(()=>s.pc?.close(),250);
  }else s.pc?.close();
  $('preview').hidden=$('source').hidden=true;
  $('empty').hidden=false;
  if(s.paired)$('code').value='';
  $('code').placeholder='0000  0000';
  if(s.live) {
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
  s.live=true;
  $('mode').disabled=false;
  say(s.silent?'画面已连接，但浏览器没有共享声音。需要声音请停止后重新勾选。':
    '可以随时切换画质。保留控制窗和原标签页，切到其他窗口即可继续工作。');
}
function sendPreference(s){
  if(current===s && s.dc?.readyState==='open'){
    const {width,height,fps}=s.config;
    s.dc.send('mode '+width+' '+height+' '+fps);
  }
}
async function setEncoder(s,config){
  const choices=config.fps>=60?
    ['maintain-framerate-and-resolution','maintain-resolution',null]:['maintain-resolution',null];
  for(const choice of choices){
    check(s);
    const params=s.sender.getParameters();
    if(!params.encodings?.[0])throw Error('未建立编码通道');
    if(choice)params.degradationPreference=choice;
    Object.assign(params.encodings[0],{maxBitrate:config.bitrate,maxFramerate:config.fps,scaleResolutionDownBy:1});
    try{
      await s.sender.setParameters(params);
      s.preference=choice;
      return;
    }catch(e){
      if(!choice)throw e;
    }
  }
}
async function setQuality(s,config) {
  const {width,height,fps}=config;
  const track=s.stream.getVideoTracks()[0];
  const base={width:{ideal:width,max:width},height:{ideal:height,max:height},frameRate:{ideal:fps,max:fps}};
  await track.applyConstraints({...base,frameRate:{...base.frameRate,min:fps}}).catch(()=>track.applyConstraints(base));
  check(s);
  await setEncoder(s,config);
  check(s);
}
async function changeMode(){
  const s=current;
  if(!s?.live || s.changing)return;
  const next=modes[$('mode').value],old=s.config;
  s.changing=true;
  $('mode').disabled=true;
  say('正在切换画质，声音会继续播放…');
  try{
    await setQuality(s,next);
    s.config=next;s.last=s.prior=undefined;sendPreference(s);
    say('目标画质已切换。请等几秒，再看投影端回传的分辨率与帧率。');
  }catch{
    if(current!==s)return;
    $('mode').value=Object.keys(modes).find(key=>modes[key]===old);
    try{await setQuality(s,old);}catch{}
    if(current===s)say('浏览器未能切换画质，请停止后重新选择。',true);
  }finally{
    s.changing=false;
    if(current===s)$('mode').disabled=false;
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
    say('此浏览器不支持共享，请用最新版 Chrome 打开。',true);return;
  }
  const config=modes[$('mode').value];
  const {width,height,fps,bitrate}=config;
  const sound=$('sound').checked;
  const s=current={abort:new AbortController(),config,start:performance.now()};
  lock(true);clearInfo();status('选择网页','busy');
  $('stop').textContent='取消连接';
  say('在 Chrome 的“标签页”列表里选择要投的网页。请核对共享声音的选项。');
  try{
    const controller=window.CaptureController?new CaptureController():undefined;
    controller?.setFocusBehavior?.('focus-capturing-application');
    const size={width:{ideal:width,max:width},height:{ideal:height,max:height}};
    const stream=await navigator.mediaDevices.getDisplayMedia({
      controller,video:{displaySurface:'browser',...size,frameRate:{ideal:fps,max:fps}},
      audio:sound?{suppressLocalAudioPlayback:true,echoCancellation:false,autoGainControl:false,noiseSuppression:false,channelCount:{ideal:2}}:false,
      selfBrowserSurface:'exclude',surfaceSwitching:'exclude',monitorTypeSurfaces:'exclude',systemAudio:'exclude'
    });
    if(current!==s){stream.getTracks().forEach(t=>t.stop());return;}
    s.stream=stream;
    const track=stream.getVideoTracks()[0];
    if(!track || track.getSettings().displaySurface!=='browser'){
      stop('已拒绝共享整个桌面或窗口。请在“标签页”里选一个网页。',true);return;
    }
    track.addEventListener('ended',()=>{if(current===s)stop('已停止共享标签页。');});
    if(!sound)stream.getAudioTracks().forEach(t=>{t.stop();stream.removeTrack(t);});
    const audio=stream.getAudioTracks()[0];s.silent=sound&&!audio;
    $('audio').textContent=audio?'已选网页声音':sound?'未勾选音频':'已静音';
    track.contentHint='motion';
    await track.applyConstraints({...size,frameRate:{min:fps,ideal:fps,max:fps}})
      .catch(()=>track.applyConstraints({...size,frameRate:{ideal:fps,max:fps}})).catch(()=>{});
    check(s);
    $('empty').hidden=true;$('preview').hidden=$('source').hidden=false;
    $('preview').srcObject=stream;$('preview').play().catch(()=>{});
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
    if(audio)pc.addTransceiver(audio,{direction:'sendonly',streams:[stream],sendEncodings:[{maxBitrate:128000}]});
    status('正在配对','busy');say('正在核对投影并建立局域网连接…');
    s.timeout=setTimeout(()=>{if(current===s)stop('连接超时，请查看投影显示的地址与配对码。',true);},32000);
    await pc.setLocalDescription(await pc.createOffer());
    await gather(s);check(s);
    const answer=await api('pair',{ip,code,sdp:pc.localDescription.sdp},s.abort.signal);
    check(s);
    if(!answer.ok)throw Error(answer.message||'无法连接投影仪。');
    s.paired=true;$('code').value='';$('code').placeholder='已配对';
    await pc.setRemoteDescription({type:'answer',sdp:answer.sdp});
    await setEncoder(s,config).catch(()=>{});
    check(s);
    s.meter=setInterval(()=>metrics(s),1000);metrics(s);
  } catch(e) {
    if(current!==s)return;
    if(e.name==='NotAllowedError'||e.name==='AbortError')stop('已取消共享。');
    else stop(e.message==='Failed to fetch'?'本机程序已退出，请重新打开 N3Cast.exe。':e.message,true);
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
    const track=s.stream.getVideoTracks()[0],src=track.getSettings();
    if(src.displaySurface!=='browser'){stop('共享源已改变，投屏已停止。',true);return;}
    const sourceVideo=all.find(x=>x.type==='media-source' && x.kind==='video');
    const frames=track.stats?.totalFrames;
    const moment=performance.now();
    let captured=sourceVideo?.framesPerSecond;
    if(frames!=null && s.capture && moment-s.capture.at>300)
      captured=(frames-s.capture.frames)*1000/(moment-s.capture.at);
    if(frames!=null)s.capture={frames,at:moment};
    $('source').textContent='采集  '+dim(src.width,src.height)+(captured!=null?'  ·  '+n(captured)+' 帧/秒':'');
    if(!v)return;
    const now=performance.now(),last=s.last,sec=last?(v.timestamp-last.timestamp)*.001:0;
    const fps=sec>0?(v.framesEncoded-last.framesEncoded)/sec:v.framesPerSecond;
    const rate=sec>0?(v.bytesSent-last.bytesSent)*8/1e6/sec:undefined;
    const encoder=report.get(v.codecId)?.mimeType?.split('/')[1]||'';
    const delay=path?.currentRoundTripTime;
    const r=s.remote,fresh=r&&now-s.seen<3600;
    $('display').hidden=!fresh||!r.hz;
    if(fresh && r.hz)$('display').textContent='投影系统  '+n(r.hz)+' Hz    ·    可选最高 '+n(r.maxHz)+' Hz'+
      (r.maxHz+1<s.config.fps?'，低于目标帧率':'');
    const audio=all.find(x=>x.type==='media-source'&&x.kind==='audio');
    if(s.stream.getAudioTracks().length){
      const energy=audio?.totalAudioEnergy??0;
      if(energy>(s.energy??0)+0.0000001 || audio?.audioLevel>0.0005)s.soundAt=now;
      s.energy=energy;
      if(fresh && r.audioEnergy>(s.remoteEnergy??0)+0.0000001)s.heardAt=now;
      if(fresh)s.remoteEnergy=r.audioEnergy;
      const active=now-s.soundAt<2600,heard=now-s.heardAt<2600;
      $('audio').textContent=heard?'投影端收到声音':active?'网页正在发声':'网页音轨静音中';
      if(!fresh && !s.live)$('audio').textContent='已选网页声音';
    }
    $('sender').textContent=dim(v.frameWidth,v.frameHeight);
    $('sendDetail').textContent=n(fps)+' 帧/秒 · '+encoder;
    $('receiver').textContent=fresh?dim(r.width,r.height):'—';
    $('recvDetail').textContent=fresh?n(r.fps)+' 帧/秒 · 丢 '+(r.framesDropped||0)+' 帧':'等待回传';
    $('bitrate').textContent=n(rate)+' Mbps';
    $('netDetail').textContent=delay==null?'局域网直连':'往返 '+Math.round(1000*delay)+' 毫秒';
    const lost=r?Math.max(0,r.packetsLost||0):0;
    const diff=s.prior&&r ? Math.max(0,lost-s.prior.lost):0;
    const dropped=s.prior&&r ? Math.max(0,(r.framesDropped||0)-s.prior.dropped):0;
    const small=v.frameWidth && Math.max(v.frameWidth/s.config.width,v.frameHeight/s.config.height)<.9;
    let note;
    if(!fresh)note='正在等待投影端回传数据…';
    else if(diff>=3)note='投影端出现丢包。请检查无线信号，或尝试较低的目标画质。';
    else if(dropped>2 || (fps>16 && r.fps<fps*.68 && s.prior?.behind))note='解码帧率低于发送帧率。如有卡顿，可先试 1080p · 30 帧。';
    else if(s.config.fps>60 && r.maxHz && r.maxHz+1<s.config.fps)note='安卓系统未开放目标刷新率。请以实际显示模式和解码帧率为准。';
    else if(v.qualityLimitationReason==='cpu')note='发送端处理速度受限。如有卡顿，可降低画质或切换视频编码。';
    else if(v.qualityLimitationReason==='bandwidth')note='连接正在调整码率，网络带宽可能限制画质。';
    else if(small)note='当前发送尺寸低于目标，可能受网页大小、编码器或网络影响。';
    else if(fps<10)note='画面更新较少。静止网页通常只在内容变化时发送新帧。';
    else note='遥控器按“确定”查看实时数据，按“返回”停止播放。';
    $('note').textContent=note;
    $('more').hidden=false;
    $('details').textContent=[
      '网页采集  '+dim(src.width,src.height)+'   目标  '+dim(s.config.width,s.config.height)+' / '+s.config.fps+' 帧',
      '实际采集  '+n(captured)+' 帧/秒   投影系统模式  '+(r?.displayMode||'—'),
      '浏览器策略  '+(s.preference==='maintain-framerate-and-resolution'?'优先保持分辨率和帧率':s.preference?'优先保持分辨率':'由浏览器选择'),
      '编码器  '+(v.encoderImplementation||encoder||'—')+'   已编码 '+(v.framesEncoded||0)+' 帧',
      '解码器  '+(r?.decoderImplementation||r?.codec||'—')+'   已解码 '+(r?.framesDecoded??r?.frames??'—')+' 帧',
      '累计丢包  '+lost+'   累计丢帧  '+(r?.framesDropped??'—')+'   抖动  '+n(r?.jitter==null?undefined:r.jitter*1000)+' 毫秒',
      '音频数据包  '+(r?.audioPackets??0)+'   累计卡顿  '+(r?.freezeCount??'—')+' 次'
    ].join('\n');
    s.last=v;if(r)s.prior={lost,dropped:r.framesDropped||0,behind:fps>16&&r.fps<fps*.68};
  }catch{}finally{s.measuring=false;}
}
$('find').onclick=discover;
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
