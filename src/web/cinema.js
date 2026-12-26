'use strict';
const $=id=>document.getElementById(id);
const note=$('note').textContent;
let device,current,file,finding=false;
const sources=CastSource.controls('scope','sound',kind=>{
  if($('kind').value==='live')$('start').textContent='选择'+kind.name+'并投屏';
});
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
  for(const k of ['find','choose','kind','scope','sound','quality','buffer','fine'])$(k).disabled=busy || finding;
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
function setDetailMode(){
  const uhd=$('quality').value.startsWith('2160-');
  $('qualityRow').hidden=!uhd;
  $('fineText').textContent='4K 高码率 · '+($('quality').value.endsWith('-60')?46:32)+' Mbps';
}
function original(){
  const t=file?.track;
  if(!t){
    $('note').textContent=file?'无法读取该 MP4 的视频轨规格。仍会按文件原样发送，不做转码。':'选好文件即可检查视频轨尺寸、平均帧率和码率。只在开始投放后提供原片。';
    return;
  }
  const format=t.width+' × '+t.height;
  const rate=t.fps>0?t.fps+' 帧/秒':'平均帧率未知';
  const size=t.megabytes>1000?(t.megabytes/1000).toFixed(2)+' GB':t.megabytes+' MB';
  const bits=t.videoMbps>0?t.videoMbps+' Mbps':'未知';
  const uhd=t.width>=3840&&t.height>=2160;
  const small=t.width<=1920&&t.height<=1080;
  $('caption').textContent=format+'  ·  '+rate+'  ·  '+t.codec+(t.transfer?'  ·  '+t.transfer:'');
  $('out').textContent=format;
  $('outInfo').textContent=t.codec+' · 原片';
  $('note').textContent=(uhd?'已识别 4K 或更高分辨率视频轨。':small?'这条视频轨的编码尺寸不超过 1080p，放大播放不能增加原有细节。':'请以视频轨的实际尺寸为准。')+
    '原片直送，不经录屏或转码。'+(t.videoMbps>0?'视频平均 '+bits+'。':'')+'系统播放器的实际显示尺寸需在投影上确认。';
  $('more').hidden=false;
  $('details').textContent=[
    '视频轨编码尺寸  '+format+'    '+t.codec+(t.transfer?'    色彩传递 '+t.transfer:''),
    '平均帧率  '+rate+'    视频平均码率  '+bits,
    '文件大小  '+size+(t.seconds>0?'    视频时长 '+(Math.round(t.seconds*10)/10)+' 秒':''),
    '读取 MP4 容器中最大画幅的视频轨。平均码率按该轨视频样本大小计算。',
    '采样尺寸不能证明原始素材含有同等细节。片源和投影仪的缩放、对焦也会影响观感。'
  ].join('\n');
}
function showKind(){
  if(current)return;
  const kind=$('kind').value;
  $('liveOptions').hidden=kind!=='live';$('fileOptions').hidden=kind!=='file';$('sampleNote').hidden=kind!=='sample';
  $('detailNote').hidden=kind!=='detail';setDetailMode();
  if(kind==='live')sources.set(sources.read());
  else $('start').textContent=kind==='file'?'投放所选视频':kind==='detail'?'投放 16 秒清晰度对照':'投放 24 秒对照片';
  $('title').textContent={live:'系统投视频',file:'本地 MP4 原片',detail:'4K 清晰度对照',sample:'4K 运动补偿对照'}[kind];
  $('caption').textContent=kind==='sample'||kind==='detail'?'3840 × 2160   ·   24 帧/秒   ·   无声':'选好内容后，N3 将从电脑读取视频';
  if(device)message(kind==='live'?($('buffer').value==='short'?'短缓冲可减少等待。若播放不稳，请改选标准。':'标准缓冲适合连续看视频。')+'鼠标操作建议用互动直连。':'开始后会切换投影内容。只在可信的局域网使用。');
  $('audio').textContent='尚未共享';$('out').textContent=$('read').textContent=$('player').textContent='—';
  $('outInfo').textContent=kind==='live'?'H.264 视频':'MP4 原片';
  $('note').textContent=note;
  $('readInfo').textContent='等待连接';$('more').hidden=true;
  if(kind==='file')original();
  if(kind==='detail')$('note').textContent='先看原生 4K 侧的细线和圆心。8 秒后两侧交换。请在投影上观察，缩小的电脑预览无法还原 4K 细节。';
  controls();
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
  const reuse=m.reused,late=m.missed-(s.lastMissed||0);
  s.lastMissed=m.missed;
  const fresh=m.encoded-reuse,seconds=m.duration/1000;
  const sourceSmall=s.w>0&&s.h>0&&(s.w<m.width*.95||s.h<m.height*.95);
  const enlarged=sourceSmall&&m.height===2160;
  $('out').textContent=(m.height===2160?'4K':'1080p')+' · '+Math.round(m.encoded/seconds)+' 帧';
  $('outInfo').textContent=m.width+' × '+m.height+(enlarged?' · 放大':'');
  $('note').textContent=enlarged?'实际采集 '+s.w+' × '+s.h+'，编码时缩放至 4K，不能补回缺失细节。电脑上的电影可用「MP4 · 原片」直接发送。':'最近 '+seconds+' 秒采用 '+fresh+' 帧新采样，重复 '+reuse+' 帧，编码输出 '+m.encoded+' 帧。'+
    (late>1?'编码跟不上目标，已跳过 '+late+' 个过期时刻以同步声音。持续出现时建议降一档帧率。':reuse>m.encoded*0.15?'静止画面和低帧率片源会有重复。动态画面若持续卡顿，建议改用 4K 30 帧或 1080p。':m.height===2160?'即使采集为 4K，网页内的视频仍受片源清晰度限制。':'投影端的解码帧率和运动补偿效果请在 N3 上查看。');
  $('more').hidden=false;
  $('details').textContent='实际采集  '+s.w+' × '+s.h+'    编码输出  '+m.width+' × '+m.height+(enlarged?'  ·  采集尺寸不足 4K':'')+'\n视频目标  '+(m.bitrate/1e6).toFixed(1)+' Mbps\n视频片段  '+(m.n+1)+'   每段 '+m.duration+' 毫秒  '+(bytes*8/1e6/seconds).toFixed(2)+' Mbps\n'+s.input.kind.name+'累计输入  '+m.source+' 帧   补发旧画面  '+m.repeated+' 帧   跳过  '+m.skipped+' 帧\n本段采用新采样  '+fresh+' 帧   重复输出  '+reuse+' 帧    累计跳过过期编码  '+m.missed+' 帧\n本段音频包  '+m.audio+'   以上数据均来自电脑端\n浏览器可能提供内容相同的采样。重复数只统计本程序补帧。';
  if(++s.backlog>5){stop('编码数据积压，请降低画质。',true);return;}
  s.chunks=s.chunks.then(async()=>{
    if(current!==s)return;
    await api('video-chunk/'+s.id+'/'+m.n+'/'+m.duration,m.data);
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
        $('source').textContent=s.input.kind.name+'  ·  '+s.w+' × '+s.h;$('source').hidden=false;
      }
      s.worker.postMessage({[type]:value},[value]);
    }
  }catch(e){if(current===s)stop('读取'+(type==='video'?'画面':'声音')+'失败，请重试。',true);}
}
async function capture(s){
  if(!window.MediaStreamTrackProcessor)throw Error('请使用支持实时画面共享的新版 Chrome 或 Edge。');
  const [height,fps]=$('quality').value.split('-').map(Number);
  s.config={width:height===2160?3840:1920,height,fps,fine:height===2160&&$('fine').checked,short:$('buffer').value==='short'};
  const selection=sources.read();
  message(CastSource.prompt(selection));
  // Reserve a little capture headroom for 30 fps tabs. The muxer still
  // writes the chosen rate and the 24/25 fps film profiles stay unchanged.
  const more=selection.surface==='browser'&&s.config.fine&&fps===30;
  const input=await CastSource.request(selection,more?{...s.config,fps:45}:s.config,s.abort.signal);
  if(current!==s)return;
  s.input=input;s.track=input.track;s.audio=input.audio;
  CastSource.watch(input,text=>{if(current===s)stop(text);});
  if(current!==s)return;
  $('audio').textContent=CastSource.audioStatus(input);
  CastSource.preview(input);
}
async function start(){
  if(!device||current)return;
  const s=current={abort:new AbortController(),mode:$('kind').value,readers:[],backlog:0,chunks:Promise.resolve(),started:false};
  controls();status('准备视频','busy');
  try{
    if(s.mode==='live')await capture(s);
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
      s.worker.postMessage({config:{...s.config,surface:s.input.surface,audio:!!s.audio}});
      s.timer=setTimeout(()=>{if(current===s&&!s.started)stop('未能及时生成视频，请切换直连或降低画质。',true);},16000);
    }else{
      const demo=s.mode==='sample'||s.mode==='detail';
      $('audio').textContent=demo?'无声对照片':'随原片播放';
      $('out').textContent=demo?'4K · 24 帧':'MP4 原片';
      $('outInfo').textContent=demo?'3840 × 2160':'保留原始码流';
      if(s.mode==='file')original();
      if(demo){
        $('empty').hidden=true;
        const v=$('preview');v.hidden=false;v.src=s.mode==='detail'?'detail.mp4':'motion.mp4';v.load();
      }
      await play(s);
    }
  }catch(e){if(current===s)stop(CastSource.failure(e),!['NotAllowedError','AbortError'].includes(e.name));}
}
async function play(s){
  if(current!==s||s.started)return;
  s.started=true;status('请求播放','busy');message('等待 N3 从电脑读取视频…');
  try{
    await api('video-play/'+s.id);
    if(current!==s)return;
    if(s.mode==='sample'||s.mode==='detail')$('preview').play().catch(()=>{});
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
    if((s.mode==='sample'||s.mode==='detail')&&m.seconds>55){stop('对照片已结束。');return;}
    if(m.bytes){
      status('正在投放','live');
      if(s.mode==='live'&&m.idle>25&&m.state!=='PAUSED_PLAYBACK'){stop('投影端长时间未取新片段，已停止共享。',true);return;}
      if(s.mode==='live')$('audio').textContent=CastSource.audioStatus(s.input);
      message(s.mode==='live'?CastSource.liveText(s.input)+'N3 会缓存几秒视频。':'正在提供原始视频，电脑可继续使用。');
    }
  }catch(e){if(current===s)stop(e.message,true);}
  finally{s.polling=false;}
}
function stop(text='已停止投视频。',bad=false,leaving=false){
  const s=current;current=null;
  if(s){
    clearInterval(s.poll);clearTimeout(s.timer);s.worker?.terminate();
    for(const r of s.readers)r.cancel().catch(()=>{});
    s.abort.abort();
    if(s.mode==='live'&&s.started&&sources.read().surface!=='browser')sources.set({...sources.read(),sound:false});
    if(s.id){
      if(leaving)navigator.sendBeacon('video-stop/'+s.id,'{}');
      else api('video-stop/'+s.id).catch(()=>{});
    }
  }
  CastSource.preview(null);
  const v=$('preview');v.removeAttribute('src');v.load();
  $('player').textContent='已停止';$('audio').textContent='未共享';controls();
  status(bad?'未能投放':'已停止',bad?'error':'');message(text,bad);
}
$('start').onclick=start;$('stop').onclick=()=>stop();$('find').onclick=discover;$('choose').onclick=choose;
$('kind').onchange=showKind;$('guide').onclick=()=>$('help').showModal();$('close').onclick=()=>$('help').close();
$('buffer').onchange=showKind;
$('quality').onchange=()=>{
  setDetailMode();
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
