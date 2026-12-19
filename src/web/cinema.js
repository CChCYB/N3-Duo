'use strict';
const $=id=>document.getElementById(id);
const note=$('note').textContent;
let device,current,file,finding=false;
async function api(route,data={}){
  const raw=data instanceof ArrayBuffer;
  const r=await fetch(route,{method:'POST',headers:{'Content-Type':raw?'application/octet-stream':'application/json'},body:raw?data:JSON.stringify(data)});
  if(!r.ok)throw Error('本地控制程序已关闭，请重新打开映页。');
  const result=await r.json();
  if(result.ok===false)throw Error(result.message);
  return result;
}
function status(text,kind=''){
  $('status').className=kind;$('status').querySelector('b').textContent=text;
}
function message(text,bad=false){$('message').textContent=text;$('message').classList.toggle('bad',bad);}
function controls(){
  const busy=!!current;
  for(const k of ['find','choose','kind','sound','quality'])$(k).disabled=busy || finding;
  $('start').disabled=!device||finding||($('kind').value==='file'&&!file);
  $('start').hidden=busy;$('stop').hidden=!busy;
}
async function discover(){
  if(current||finding)return;
  device=null;finding=true;controls();status('正在识别','busy');
  $('device').textContent='正在查找电脑登记的 N3…';
  try{
    device=await api('video-find');status('可以投放');
    $('device').textContent=device.name+'  ·  '+device.ip;showKind();
  }catch(e){status('未找到设备','error');$('device').textContent='未连接';message(e.message,true);}
  finally{finding=false;controls();}
}
function showKind(){
  if(current)return;
  const kind=$('kind').value;
  $('liveOptions').hidden=kind!=='live';$('fileOptions').hidden=kind!=='file';$('sampleNote').hidden=kind!=='sample';
  $('start').textContent={live:'选择标签页并投屏',file:'投放所选视频',sample:'投放 24 秒对照片'}[kind];
  $('title').textContent={live:'系统投视频',file:'本地 MP4 原片',sample:'4K 运动补偿对照'}[kind];
  $('caption').textContent=kind==='sample'?'3840 × 2160   ·   24 帧/秒   ·   无声':'选好内容后，N3 将从电脑读取视频';
  if(device)message(kind==='live'?'只投选中的标签页。HLS 会缓冲几秒，适合看视频。':'开始后会切换投影内容。只在可信的局域网使用。');
  $('audio').textContent='尚未共享';$('out').textContent=$('read').textContent=$('player').textContent='—';
  $('outInfo').textContent=kind==='live'?'H.264 视频':'MP4 原片';
  $('note').textContent=note;
  $('readInfo').textContent='等待连接';$('more').hidden=true;controls();
}
async function choose(){
  try{file=await api('video-choose');$('fileName').textContent=file.title;showKind();}
  catch(e){message(e.message,true);}
}
function update(s,m){
  if(current!==s)return;
  if(m.error){stop(m.error,true);return;}
  if(m.ready){
    s.ready=true;pump(s,s.track,'video');
    if(s.audio)pump(s,s.audio,'audio');
    return;
  }
  if(!m.data)return;
  const bytes=m.data.byteLength;
  const reuse=m.repeated-(s.lastRepeated||0);
  s.lastRepeated=m.repeated;
  const fresh=s.config.fps-reuse;
  $('out').textContent=(m.height===2160?'4K':'1080p')+' · '+m.encoded+' 帧';
  $('outInfo').textContent=m.width+' × '+m.height;
  $('note').textContent='最近 1 秒采用 '+fresh+' 帧新采样，重复 '+reuse+' 帧，编码输出 '+m.encoded+' 帧。'+
    (reuse>s.config.fps*0.15?'静止网页和低帧率片源会有重复。动态画面若持续卡顿，建议改用 4K 30 帧或 1080p。':'投影端的解码帧率和运动补偿效果请在 N3 上查看。');
  $('more').hidden=false;
  $('details').textContent='视频片段  '+(m.n+1)+'   最近 1 秒  '+(bytes*8/1e6).toFixed(2)+' Mbps\n标签页累计输入  '+m.source+' 帧   补发旧画面  '+m.repeated+' 帧   跳过  '+m.skipped+' 帧\n本段音频包  '+m.audio+'   以上数据均来自电脑端\n浏览器可能提供内容相同的采样。重复数只统计本程序补帧。';
  if(++s.backlog>5){stop('编码数据积压，请降低画质。',true);return;}
  s.chunks=s.chunks.then(async()=>{
    if(current!==s)return;
    await api('video-chunk/'+s.id+'/'+m.n+'/1000',m.data);
    s.backlog--;
    if(current!==s)return;
    if(m.n<2)message('正在缓冲视频片段  '+(m.n+1)+' / 3');
    else if(m.n===2)play(s);
  }).catch(e=>{if(current===s)stop(e.message,true);});
}
async function pump(s,track,type){
  try{
    const reader=new MediaStreamTrackProcessor({track,maxBufferSize:type==='video'?3:12}).readable.getReader();
    s.readers.push(reader);
    while(s===current){
      const {done,value}=await reader.read();
      if(done)break;
      if(current!==s){value.close();return;}
      if(type==='video'&&(s.w!==value.displayWidth||s.h!==value.displayHeight)){
        s.w=value.displayWidth;s.h=value.displayHeight;
        $('source').textContent='实际采集  '+s.w+' × '+s.h;$('source').hidden=false;
      }
      s.worker.postMessage({[type]:value},[value]);
    }
  }catch(e){if(current===s)stop('读取网页'+(type==='video'?'画面':'声音')+'失败，请重试。',true);}
}
async function capture(s){
  if(!window.MediaStreamTrackProcessor||!navigator.mediaDevices?.getDisplayMedia)throw Error('请使用支持标签页共享的新版 Chrome 浏览器。');
  const [height,fps]=$('quality').value.split('-').map(Number),width=height===2160?3840:1920,sound=$('sound').checked;
  s.config={width,height,fps};
  const size={width:{ideal:width,max:width},height:{ideal:height,max:height}};
  const controller=window.CaptureController?new CaptureController():undefined;
  controller?.setFocusBehavior?.('focus-capturing-application');
  const stream=await navigator.mediaDevices.getDisplayMedia({
    controller,video:{displaySurface:'browser',...size,frameRate:{ideal:fps,max:fps}},
    audio:sound?{suppressLocalAudioPlayback:true,echoCancellation:false,autoGainControl:false,noiseSuppression:false,channelCount:{ideal:2}}:false,
    selfBrowserSurface:'exclude',surfaceSwitching:'exclude',monitorTypeSurfaces:'exclude',systemAudio:'exclude'
  });
  if(current!==s){stream.getTracks().forEach(t=>t.stop());return;}
  s.stream=stream;s.track=stream.getVideoTracks()[0];
  if(!s.track||s.track.getSettings().displaySurface!=='browser')throw Error('已拒绝共享桌面或窗口，请选一个 Chrome 标签页。');
  s.track.addEventListener('ended',()=>{if(current===s)stop('已停止共享标签页。');});
  if(!sound)stream.getAudioTracks().forEach(t=>{t.stop();stream.removeTrack(t);});
  s.audio=stream.getAudioTracks()[0];
  $('audio').textContent=s.audio?'标签页声音':sound?'未勾选音频':'静音';
  s.track.contentHint='motion';
  await s.track.applyConstraints({...size,frameRate:{min:fps,ideal:fps,max:fps}}).catch(()=>{});
  if(current!==s)return;
  $('empty').hidden=true;
  const v=$('preview');v.hidden=false;v.srcObject=new MediaStream([s.track]);v.play().catch(()=>{});
}
async function start(){
  if(!device||current)return;
  const s=current={mode:$('kind').value,readers:[],backlog:0,chunks:Promise.resolve(),started:false};
  controls();status('准备视频','busy');
  try{
    if(s.mode==='live'){message('请在标签页列表中选一个网页。');await capture(s);}
    if(current!==s)return;
    message('正在确认投影仪连接…');
    const ready=await api('video-begin',{ip:device.ip,mode:s.mode,token:file?.token||''});
    if(current!==s){api('video-stop/'+ready.id).catch(()=>{});return;}
    s.id=ready.id;
    s.poll=setInterval(()=>poll(s),1300);
    if(s.mode==='live'){
      message('正在启动 H.264 编码…');
      s.worker=new Worker('encode.js');
      s.worker.onmessage=e=>update(s,e.data);
      s.worker.onerror=()=>{if(current===s)stop('无法启动视频编码器，请检查浏览器和图形加速。',true);};
      s.worker.postMessage({config:{...s.config,audio:!!s.audio}});
      s.timer=setTimeout(()=>{if(current===s&&!s.started)stop('未能及时生成视频，请切换直连或降低画质。',true);},16000);
    }else{
      const demo=s.mode==='sample';
      $('audio').textContent=demo?'无声对照片':'随原片播放';
      $('out').textContent=demo?'4K · 24 帧':'MP4 原片';
      $('outInfo').textContent=demo?'3840 × 2160':'保留原始码流';
      if(demo){
        $('empty').hidden=true;
        const v=$('preview');v.hidden=false;v.src='motion.mp4';v.load();
      }
      await play(s);
    }
  }catch(e){if(current===s)stop(e.name==='NotAllowedError'?'已取消共享。':e.message,true);}
}
async function play(s){
  if(current!==s||s.started)return;
  s.started=true;status('请求播放','busy');message('等待 N3 从电脑读取视频…');
  try{
    await api('video-play/'+s.id);
    if(current!==s)return;
    if(s.mode==='sample')$('preview').play().catch(()=>{});
  }catch(e){if(current===s)stop(e.message,true);}
}
async function poll(s){
  if(current!==s||s.polling)return;
  s.polling=true;
  try{
    const m=await api('video-status/'+s.id);
    if(current!==s)return;
    $('read').textContent=(m.bytes/1e6).toFixed(1)+' MB';
    $('readInfo').textContent=m.fetched+' 次读取';
    $('player').textContent=({PLAYING:'播放中',PAUSED_PLAYBACK:'暂停',ENDED:'已结束',CHANGED:'已切换'})[m.state]||(m.bytes?'已读取':'等待中');
    if(m.state==='ENDED'||m.state==='CHANGED'){stop(m.state==='ENDED'?'视频已结束。':'投影内容已切换，已停止提供视频。');return;}
    if(!s.started)return;
    if(!m.bytes&&m.seconds>23){stop('N3 尚未读取视频。请确认系统投屏已打开，或切换直连。',true);return;}
    if(s.mode==='sample'&&m.seconds>55){stop('对照片已结束。');return;}
    if(m.bytes){
      status('正在投放','live');
      if(s.mode==='live'&&m.idle>25&&m.state!=='PAUSED_PLAYBACK'){stop('投影端长时间未取新片段，已停止共享。',true);return;}
      message(s.mode==='live'?'仅投选中的网页，可以最小化控制窗。N3 会缓存几秒视频。':'正在提供原始视频，电脑可继续使用。');
    }
  }catch(e){if(current===s)stop(e.message,true);}
  finally{s.polling=false;}
}
function stop(text='已停止投视频。',bad=false,leaving=false){
  const s=current;current=null;
  if(s){
    clearInterval(s.poll);clearTimeout(s.timer);s.worker?.terminate();
    for(const r of s.readers)r.cancel().catch(()=>{});
    s.stream?.getTracks().forEach(t=>t.stop());
    if(s.id){
      if(leaving)navigator.sendBeacon('video-stop/'+s.id,'{}');
      else api('video-stop/'+s.id).catch(()=>{});
    }
  }
  const v=$('preview');v.pause();v.srcObject=null;v.removeAttribute('src');v.load();v.hidden=true;
  $('empty').hidden=false;$('source').hidden=true;
  $('player').textContent='已停止';$('audio').textContent='未共享';controls();
  status(bad?'未能投放':'已停止',bad?'error':'');message(text,bad);
}
$('start').onclick=start;$('stop').onclick=()=>stop();$('find').onclick=discover;$('choose').onclick=choose;
$('kind').onchange=showKind;$('guide').onclick=()=>$('help').showModal();$('close').onclick=()=>$('help').close();
$('quality').onchange=()=>{
  if(device&&$('quality').value.endsWith('-60'))message('60 帧需要较高的硬件解码能力。验证运动补偿请优先试 24 或 30 帧。');
  else showKind();
};
document.addEventListener('visibilitychange',()=>{
  if(current?.mode!=='live'||!$('preview').srcObject)return;
  if(document.hidden)$('preview').pause();else $('preview').play().catch(()=>{});
});
window.addEventListener('pagehide',()=>{if(current)stop('',false,true);navigator.sendBeacon('leave','{}');});
setInterval(()=>api('pulse').catch(()=>{}),15000);
showKind();discover();
