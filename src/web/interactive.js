'use strict';
// Interactive H.264 sender. The receiver echoes the sender's monotonic
// timestamps, so no synchronized clock or estimate of the N3's clock is needed.
const now=()=>performance.now();
const MAX_FRAME=2*1024*1024;
let ws,encoder,config,canvas,ctx,closed=false,online=false;
let codedW=0,codedH=0,hasInput=false,forceBox=false,pendingShape=null,lastShape=0;
let encodeSum=0,encodeCount=0,wireSum=0,wireCount=0;
const sentAt=new Map();
let videoReader,audioReader,latest,retained,hasImage=false,sourceW,sourceH;
let readerId=0,lastRead=0,lastCheck=0,restoredAt=0,readCount=0,sourceRepairs=0,peakCaptureGap=0;
let fillAt=Infinity,fillTimer,fillCount=0,repeatFrames=0;
const repeated=new Set();
const audioQueuedAt=new Float64Array(8);
function stopFill(){
  clearTimeout(fillTimer);fillAt=Infinity;
}
function armFill(t,delay){
  // A new input cancels this timer. Only a still picture that hasn't
  // reached the decoder output can trigger more input. Some H.264
  // decoders need several following samples before returning a picture.
  stopFill();
  fillAt=t+delay;
  fillTimer=setTimeout(pump,Math.ceil(delay)+1);
}
function forgetImage(){
  stopFill();
  retained?.close();retained=null;
  hasImage=tail=false;
}
let key=true,resendConfig=true,parameterSets,lastKey=-Infinity,keyCount=0,tail=false;
let lastFrame=0,lastStamp=0,lastReport=0,lastNotice=0,lastReset=0,lastProgress=0,lastSent=0;
let started=0,bytes=0,frames=0,captured=0,merged=0,audioSkipped=0,refreshes=0,rateStep=0;
let audioSent=0,audioAck=0,tailAudio=0,filled=0,block=new Int16Array(960),fraction=0;
let submitted=0,notShown=0,flushing=false,flushAt=0,encoderRestarts=0,misses=0,peakWait=0,peakShow=0;
let incoming,shown=0,accepted=0,calm=0,hot=0,showMs=0,ackMs=0;
let tagCopies=false,allowMeter=false,requestedHd=false,reportId=0,lastStats=-Infinity,repeatBase=0;
let lastReal=0,lastProbe=-Infinity,lastInput=0,lastReturn=0,probes=0,stalls=0,stallStart=0,peakPause=0;
const timings=[];let timingIndex=0;
let sampleN=0,sampleShow=0,sampleBytes=0,sampleFrames=0,sampleIn=0,sampleMerge=0;
const flight=[],renderQueue=[];
let renderLimit=4,referenceFps=0,lowRate=0,extraInputs=0,nextTrial=0;
let windowBonus=0,windowGood=0,cpuBound=false;
let budgetTrim=false,pressure=0,smallWindow=0,sampleAudioSkipped=0;
let lateSince=0,lateResets=0,nextLateReset=0;
// Baseline queue caps for each rate. Input and displayed-frame receipts
// are accounted for separately, even when several arrive at once.
const defaultLimit=()=>config.fps>165?8:config.fps>120?(config.height===720?5:7):
  config.height===2160&&config.fps===60||config.height===1080&&config.fps>90?6:4;
const inputLimit=()=>config.fps>165?(cpuBound?4:5+windowBonus):config.fps>120?4:3;
function pendingDisplay(){
  let count=renderQueue.length;
  for(const stamp of flight)if(stamp>submitted)count++;
  return count;
}
function roomToDisplay(t){
  // Decoder input ACKs alone can keep a deep MediaCodec queue full. Bound
  // frames until the receiver releases decoded output to its Surface.
  // Some codecs and parsers need more initial input. Advance one extra
  // frame per interval if necessary, but never let this become a large FIFO.
  if(resendConfig&&key)return true;
  const extra=Math.min(11-renderLimit,Math.max(0,Math.floor((t-Math.max(lastProgress,lastReturn)-45)/50)));
  return pendingDisplay()<renderLimit+extra;
}
const abortReader=r=>{if(r)r.cancel().catch(()=>{});};
function close(){
  if(closed)return;
  closed=true;
  clearInterval(tick);
  abortReader(videoReader);abortReader(audioReader);
  latest?.close();latest=null;forgetImage();
  if(encoder&&encoder.state!=='closed')encoder.close();
  ws?.close();
}
function fail(message){
  if(closed)return;
  self.postMessage({error:message});
  close();
}
function fallback(){self.postMessage({fallback:true});close();}
function options(){
  return {codec:config.codec||'avc1.64002a',width:codedW||config.width,height:codedH||config.height,framerate:config.hint||config.fps,
    bitrate:Math.round(config.bitrate*[1,.72,.5,.34,.23][rateStep]),
    avc:{format:'annexb'},hardwareAcceleration:config.engine==='cpu'?'prefer-software':'prefer-hardware',latencyMode:'realtime'};
}
function packet(kind,stamp,data){
  const length=data?.byteLength||0;
  const raw=new Uint8Array(13+length),view=new DataView(raw.buffer);
  raw[0]=kind;view.setBigInt64(1,BigInt(stamp));view.setUint32(9,length);
  if(data)raw.set(data,13);
  ws.send(raw);bytes+=raw.length;
}
function parameters(data){
  // Android MediaCodec expects Annex B parameter sets, including the start codes.
  let sps,pps;
  for(let pos=0,begin=-1,type=-1;pos<=data.length;){
    const end=pos===data.length;
    const marker=!end&&data[pos]===0&&data[pos+1]===0?
      data[pos+2]===1?3:data[pos+2]===0&&data[pos+3]===1?4:0:0;
    if(!end&&!marker){pos++;continue;}
    if(type===7)sps=data.subarray(begin,pos);
    if(type===8)pps=data.subarray(begin,pos);
    if(end||sps&&pps)break;
    begin=pos;pos+=marker;type=data[pos]&31;
    if(type===7&&pos+3<data.length&&(config.fps>60||codedH>=2160)){
      // Some H.264 encoders signal level 4.2 even at 1080p240. Raise only
      // level_idc to cover the actual padded macroblock budget. Leave the
      // frame data, profile, VUI timing and any higher declared level intact.
      const blocks=Math.ceil(codedW/16)*Math.ceil(codedH/16)*config.fps;
      const floor=blocks>983040?52:blocks>522240||codedH>=2160?51:42;
      if(data[pos+3]>0&&data[pos+3]<floor)data[pos+3]=floor;
    }
  }
  if(!sps||!pps)return null;
  const out=new Uint8Array(20+sps.length+pps.length),view=new DataView(out.buffer);
  [codedW,codedH,config.fps,sps.length,pps.length].forEach((n,i)=>view.setUint32(i*4,n));
  out.set(sps,20);out.set(pps,20+sps.length);
  return out;
}
function encoded(chunk){
  if(closed)return;
  try{
    if(chunk.byteLength>MAX_FRAME||!chunk.byteLength)throw Error('单帧数据过大，请选择互动 720p。');
    const data=new Uint8Array(chunk.byteLength);chunk.copyTo(data);
    const idr=chunk.type==='key';
    if(idr){
      const sets=parameters(data);
      if(sets&&(!parameterSets||parameterSets.length!==sets.length||!sets.every((v,i)=>parameterSets[i]===v))){
        parameterSets=sets;resendConfig=true;
      }
      if(!parameterSets)throw Error('浏览器未提供 H.264 参数，请使用普通直连。');
      if(resendConfig){
        packet(1,0,parameterSets);resendConfig=false;
        for(const s of repeated)if(s<chunk.timestamp)repeated.delete(s);
        renderQueue.length=0;lastReset=lastProgress=now();notShown=0;
      }
    }
    if(!parameterSets)throw Error('没有收到首个关键帧，请切换普通直连。');
    const copy=repeated.has(chunk.timestamp);
    packet((idr?3:2)+(copy&&tagCopies?8:0),chunk.timestamp,data);
    renderQueue.push(chunk.timestamp);
    if(copy)repeatFrames++;
    frames++;submitted=chunk.timestamp;lastSent=now();misses=0;
    if(!copy){encodeSum+=Math.max(0,lastSent-submitted/1000);encodeCount++;}
    sentAt.set(submitted,lastSent);
    if(sentAt.size>32)sentAt.delete(sentAt.keys().next().value);
  }catch(e){fail(e.message);}
}
function openEncoder(){
  if(encoder&&encoder.state!=='closed')encoder.close();
  const target=encoder=new VideoEncoder({
    output:chunk=>{if(target===encoder)encoded(chunk);},
    error:()=>{if(target===encoder&&!closed)recoverFormat();}
  });
  encoder.configure(options());
  key=true;flushing=false;
}
function setup(next){
  // Downshifting the frame rate must not also reset a network-limited
  // software encoder to its full bitrate and fill the link again.
  const retain=config&&next.height===1080&&config.height===1080&&
    next.fps<config.fps&&next.fps>165&&next.engine===config.engine&&pressure>0;
  config=next;rateStep=retain?rateStep:0;hot=calm=0;
  if(!retain)pressure=0;
  smallWindow=0;sampleAudioSkipped=audioSkipped;
  windowBonus=windowGood=lateSince=0;cpuBound=budgetTrim=false;
  renderLimit=defaultLimit();referenceFps=lowRate=extraInputs=nextTrial=0;
  forceBox=hasInput=false;pendingShape=null;lastShape=0;
  configureShape(config.width,config.height);
}
function configureShape(w,h){
  codedW=w;codedH=h;
  canvas=new OffscreenCanvas(w,h);
  ctx=canvas.getContext('2d',{alpha:false,desynchronized:true});
  if(!ctx)throw Error('无法建立互动绘图环境。');
  parameterSets=null;resendConfig=key=true;forgetImage();
  // Preserve the cap even with slow receiver feedback during a quality switch.
  while(flight.length&&flight[flight.length-1]>submitted)repeated.delete(flight.pop());
  notShown=misses=lastReal=stallStart=0;timings.length=timingIndex=0;
  openEncoder();
}
function directSize(v){
  if(forceBox||!tagCopies||config.height!==1080||config.fps<=60||v.rotation||v.flip)return null;
  const w=v.displayWidth,h=v.displayHeight;
  // Omit only the padding bars of a full-width or full-height image. Smaller
  // sources still keep the chosen profile. No cropping or arbitrary stretch.
  if(!(w===1920&&h>=800&&h<1080||h===1080&&w>=1280&&w<1920) ||
     w%2||h%2||v.visibleRect?.width!==w||v.visibleRect?.height!==h)return null;
  return [w,h];
}
function matchSize(v,t){
  const dims=directSize(v),w=dims?dims[0]:config.width,h=dims?dims[1]:config.height;
  if(w===codedW&&h===codedH){pendingShape=null;return;}
  // During a window drag keep the old encoder until the new dimensions settle.
  if(hasInput){
    if(!pendingShape||pendingShape.w!==w||pendingShape.h!==h){pendingShape={w,h,at:t};return;}
    if(t-pendingShape.at<320||t-lastShape<1200)return;
  }
  pendingShape=null;lastShape=t;
  try{configureShape(w,h);}catch{recoverFormat();}
}
function recoverFormat(){
  if(closed)return false;
  const last=retained?.clone();
  try{
    if(codedW!==config.width||codedH!==config.height){
      // A nonstandard but legal window size can fail either codec. Retry
      // the same rate and same connection with the standard padded image.
      forceBox=true;
    }else if(config.second){
      config={...config,...config.second,second:null};encoderRestarts++;
    }else{fail('互动编码已中断，请尝试其他编码方式或普通直连。');return false;}
    configureShape(config.width,config.height);
    if(last&&!latest){latest=last;key=true;queueMicrotask(pump);}
    return true;
  }catch{fail('浏览器未能恢复编码，请尝试其他画质。');return false;}
  finally{if(last&&last!==latest)last.close();}
}
function draw(v){
  sourceW=v.displayWidth;sourceH=v.displayHeight;
  matchSize(v,now());hasInput=true;
  if(closed)return;
  forgetImage();
  // Keep a single reference for the idle tail and recovery. Matching native
  // frames can go straight to the encoder without a canvas round trip.
  if(sourceW===codedW&&sourceH===codedH&&
     !v.rotation&&!v.flip&&v.visibleRect?.width===sourceW&&v.visibleRect?.height===sourceH){
    retained=v.clone();hasImage=true;
    return;
  }
  const scale=Math.min(codedW/sourceW,codedH/sourceH);
  const w=Math.round(sourceW*scale),h=Math.round(sourceH*scale);
  if(w!==codedW||h!==codedH){
    ctx.fillStyle='black';ctx.fillRect(0,0,codedW,codedH);
  }
  ctx.drawImage(v,Math.round((codedW-w)/2),Math.round((codedH-h)/2),w,h);
  hasImage=true;
}
function reserveAudio(t){
  const count=audioSent-audioAck;
  if(config.height!==1080||config.fps<=165||count<5||count>=8)return false;
  const age=t-audioQueuedAt[(audioAck+1)&7];
  return age>=33&&age<140;
}
function pump(){
  if(closed||!online||!encoder||flushing)return;
  const t=now(),fill=!latest&&!tail&&lastReal>shown&&t>=fillAt;
  if(!latest&&!tail&&!fill)return;
  // Bound work BEFORE encoding. Dropping P frames after encoding would
  // break the reference chain and freeze the decoder until the next IDR.
  // Captured audio often arrives in batches. The number of 10 ms blocks
  // alone cannot tell us how long traffic has actually been waiting.
  if(flight.length>=2&&reserveAudio(t))return;
  if(flight.length>=inputLimit()||encoder.encodeQueueSize>=(config.fps>165?3:2)||ws.bufferedAmount>131072)return;
  if(!roomToDisplay(t))return;
  if(!latest&&(!hasImage||!fill&&t-lastFrame<115))return;
  try{
    const real=!!latest;
    if(latest){
      const v=latest;latest=null;
      try{draw(v);}finally{v.close();}
      if(closed)return;
      const single=!lastReal||t-lastFrame>95;
      lastFrame=t;tail=false;fillCount=0;
      armFill(t,single?Math.max(12,1000/config.fps):Math.max(46,1420/config.fps));
    }else{
      tail=false;
      if(fill&&++fillCount<4)armFill(t,Math.max(18,1000/config.fps));
      else stopFill();
    }
    const stamp=lastStamp=Math.max(lastStamp+1,Math.round(t*1000));
    if(real){
      if(lastReal<=shown)lastProgress=t;
      lastReal=stamp;
    }else repeated.add(stamp);
    const frame=new VideoFrame(retained||canvas,{timestamp:stamp,duration:Math.round(1e6/config.fps)});
    // Avoid bursts of large intra pictures on idle slides. Explicit repair
    // and source changes always request a new key frame immediately.
    const intra=key||t-lastKey>=4500||t-lastKey>=1400&&frames-keyCount>=18;
    if(intra){key=false;lastKey=t;keyCount=frames;}
    if(pendingDisplay()>=renderLimit)extraInputs++;
    flight.push(stamp);
    try{encoder.encode(frame,{keyFrame:intra});}finally{frame.close();}
  }catch(e){fail('互动编码失败，请尝试普通直连。');}
}
function audio(a){
  const n=a.numberOfFrames,channels=a.numberOfChannels;
  const left=new Float32Array(n),right=channels>1?new Float32Array(n):left;
  a.copyTo(left,{format:'f32-planar',planeIndex:0});
  if(right!==left)a.copyTo(right,{format:'f32-planar',planeIndex:1});
  const step=a.sampleRate/48000;
  for(;fraction<n;fraction+=step){
    const i=Math.floor(fraction);
    block[filled++]=Math.max(-32768,Math.min(32767,Math.round(32768*left[i])));
    block[filled++]=Math.max(-32768,Math.min(32767,Math.round(32768*right[i])));
    if(filled===960){
      const signal=block.some(x=>Math.abs(x)>31);
      if(signal)tailAudio=12;
      else if(tailAudio)tailAudio--;
      if(signal||tailAudio){
        if(audioSent-audioAck<8&&ws.bufferedAmount<262144){
          audioQueuedAt[(++audioSent)&7]=now();
          packet(4,audioSent,new Uint8Array(block.buffer));
        }else audioSkipped++;
      }
      filled=0;
    }
  }
  fraction-=n;
}
async function consume(reader,isVideo){
  const active=()=>!closed&&reader===(isVideo?videoReader:audioReader);
  try{
    while(active()){
      const {done,value}=await reader.read();
      if(done)break;
      if(!active()){value.close();break;}
      if(isVideo){
        const t=now();
        if(readCount||restoredAt)peakCaptureGap=Math.max(peakCaptureGap,t-lastRead);
        captured++;readCount++;lastRead=t;
        // Windows can use a tiny shared capture pool. Release the previous
        // native image immediately, even when a new encode must wait for ACK.
        if(retained)forgetImage();
        if(latest){latest.close();merged++;}
        latest=value;pump();
      }else try{audio(value);}finally{value.close();}
    }
  }catch(e){
    if(active())fail(isVideo?'读取共享画面失败，请重新选择。':'读取声音失败，请关闭声音或切换普通直连。');
  }
}
function attach(m){
  abortReader(videoReader);
  videoReader=m.video.getReader();
  readerId=m.reader;lastCheck=now();readCount=0;
  if(m.restore){
    // Retry only the reader. Keep the existing picture, decoder and audio
    // running while we wait for a new frame from the same approved source.
    restoredAt=now();sourceRepairs++;key=true;
    consume(videoReader,true);return;
  }
  restoredAt=0;lastRead=lastCheck;
  if(m.refresh){
    // Rebind only the existing authorized video track, preserving the audio reader.
    latest?.close();latest=null;
    consume(videoReader,true);refresh(true);
    return;
  }
  abortReader(audioReader);
  latest?.close();latest=null;forgetImage();key=true;
  lastReal=stallStart=0;notShown=0;
  filled=fraction=tailAudio=0;lastFrame=now();
  audioReader=m.audio?.getReader();
  consume(videoReader,true);
  if(audioReader)consume(audioReader,false);
}
function watchSource(t){
  // No input, as opposed to a busy encoder or an unresponsive receiver.
  // Re-arm only after the replacement has actually delivered frames.
  if(!readerId||!videoReader||t-lastRead<700||t-lastCheck<850||
     t-lastReport>2200||flight.length||latest||flushing)return;
  if(restoredAt&&(readCount<18||t-restoredAt<10000))return;
  lastCheck=t;peakCaptureGap=Math.max(peakCaptureGap,t-lastRead);
  self.postMessage({checkReader:readerId,at:Date.now()});
}
// On a fast link one 240 Hz frame lasts about 4 ms. A few more acknowledgements
// may be outstanding without adding latency if the decoder keeps up. Withdraw
// that allowance on a slow reply, a quiet source or a gap in decoder reports.
function tuneFastWindow(source,displayed,enough,t){
  if(config.fps<=165)return;
  const old=windowBonus;
  const fresh=enough && t-lastStats<2200;
  const busy=fresh && source>=Math.min(config.fps*.8,165) && displayed>=90;
  // A longer queue can cover network RTT. If the work is on this PC,
  // extra pending encodes add latency without increasing throughput.
  const enc=encodeCount?encodeSum/encodeCount:0,wire=wireCount?wireSum/wireCount:Infinity;
  cpuBound=busy&&config.height===1080&&config.engine==='cpu'&&wire<6&&
    enc>(cpuBound?11:17)&&merged-sampleMerge>3;
  // A moderate feedback delay needs more in-flight frames only when
  // decoding is healthy and most waiting occurs after encoding.
  const waitForWire=busy&&wire>=14&&wire<=35&&enc<22&&incoming.decodeMs<=25&&
    ackMs<=52&&showMs<=76;
  const slow=cpuBound||!waitForWire&&(ackMs>43||showMs>65)||incoming?.decodeMs>40||rateStep>0&&!budgetTrim;
  if(!busy||slow||renderLimit<8){
    windowBonus=windowGood=0;
    if(old>0)renderLimit=Math.min(renderLimit,8);
    return;
  }
  if(!old){
    if(!waitForWire&&(showMs>52||ackMs>34)||incoming.decodeMs>30||merged-sampleMerge<3){windowGood=0;return;}
    if(++windowGood<2)return;
    windowGood=0;
  }
  windowBonus=ackMs>=17||showMs>=32?2:1;
  renderLimit=8+windowBonus;
}
function tuneDisplay(t,dt){
  // A long decoder queue can hide behind fast input acknowledgements.
  // Try a shorter queue when the receiver reports expensive decoding.
  // Retain extra headroom for decoders which need more compressed inputs
  // to emit the next output. Avoid retesting a known poor limit every second.
  const displayed=sampleN/dt,source=(captured-sampleIn)/dt;
  // No frame rate can be inferred during a blocked transport. Do not
  // increase decoder buffering because a network interruption reduced FPS.
  const wireWaiting=flight.length&&t-flight[0]/1000>160;
  const enough=incoming&&t-lastReport<2500&&source>=12&&dt<2&&t-lastReset>1200&&
    sampleN>0&&frames>sampleFrames&&!wireWaiting&&t-lastProgress<350;
  tuneFastWindow(source,displayed,enough,t);
  // On a fast input path a saturated 120 fps decoder may still accept
  // 240 fps configuration. Try one fewer pending frame, then compare
  // against measured throughput so that a decoder is never starved.
  const delayBound=enough&&pressure===0&&dt>.7&&t-lastStats<2200&&config.height===1080&&config.fps>165&&
    displayed>=45&&displayed<Math.min(source,config.fps)*.87&&
    merged-sampleMerge>source*.1&&showMs>41&&ackMs<32&&showMs-ackMs>24&&
    incoming.fps>=displayed*.82&&t-lastProgress<95;
  smallWindow=delayBound?smallWindow+1:0;
  if(smallWindow>=2&&t>=nextTrial&&renderLimit>=8){
    referenceFps=displayed;renderLimit=7;
    nextTrial=t+20000;smallWindow=lowRate=0;
  }
  if(enough){
    const starving=extraInputs>=3&&displayed<Math.min(source*.7,config.fps*.7);
    const trial=renderLimit>=6&&referenceFps>0&&config.fps>165;
    const slower=referenceFps>0&&source>=referenceFps*.9&&displayed<referenceFps*(trial ? .94 : .79);
    const faster=trial&&displayed>referenceFps*1.15&&showMs<44;
    lowRate=starving||slower?lowRate+1:0;
    if((faster||lowRate>=(trial?1:2))&&renderLimit<Math.max(defaultLimit(),6)){
      renderLimit++;lowRate=0;nextTrial=t+45000;
      if(renderLimit>=defaultLimit())referenceFps=0;
    }else if(t>=nextTrial&&renderLimit>2&&displayed>=8&&showMs>82&&
       incoming.decodeMs>34&&!starving&&t-lastProgress<250){
      referenceFps=displayed;
      renderLimit=config.height===1080&&config.fps>165?Math.max(5,renderLimit-1):2;
      lowRate=0;nextTrial=t+30000;
    }
  }else lowRate=0;
  extraInputs=0;
}
function tune(dt=1){
  // Only react to new feedback. Still pages and a backgrounded UI do not
  // imply congestion. Recover gradually once the receiver catches up.
  if(!sampleN&&frames===sampleFrames)return;
  const avg=sampleN?sampleShow/sampleN:0;
  // Include ordinary encode time and the duration of a frame in the
  // threshold. Otherwise a healthy 4K 30 stream can stay at minimum bitrate
  // indefinitely after a single Wi-Fi interruption.
  const uhd=config.height===2160;
  const frameTime=1000/config.fps;
  const rapid=config.height===1080&&config.engine==='cpu'&&config.fps>165;
  const wire=wireCount?wireSum/wireCount:0;
  const active=rapid&&dt>=.7&&dt<2&&
    sampleN/dt>=25&&wireCount>=15&&now()-lastStats<2500;
  const constrained=active&&wire>=(pressure?16:22)&&(frames-sampleFrames)<(captured-sampleIn)*.82&&
    merged-sampleMerge>=10&&avg>43;
  // At 240 fps software AVC may spend more than requested. Budget by
  // actual congestion, with a faster return when the path clears up.
  const clear=active&&wire<9&&avg<38&&ackMs<27;
  if(constrained)pressure=36;
  else if(pressure>0)pressure=Math.max(0,pressure-(clear?9:1));
  const slow=constrained||ackMs>(uhd?78:58)||avg>(uhd?120:92)+2*frameTime||incoming?.decodeMs>85;
  const recovered=sampleN>=8&&avg<(uhd?108:71)+1.45*frameTime&&ackMs<(uhd?63:40);
  // Software H.264 can overshoot its target on rapid full-screen text.
  // Reduce by one step only under sustained load, and avoid rate oscillations
  // while the actual stream remains well above the requested data rate.
  const actual=8*(bytes-sampleBytes)/dt;
  const overshoot=rapid&&actual>config.bitrate*2.45&&(cpuBound||merged-sampleMerge>3);
  if(slow)budgetTrim=false;
  if(slow||overshoot&&rateStep===0){hot++;calm=0;}
  else{hot=0;calm=recovered?calm+1:0;}
  if(pressure>0||rapid&&rateStep===1&&actual>config.bitrate*1.75)calm=0;
  const urgent=constrained&&(wire>=34||audioSkipped>sampleAudioSkipped);
  const limit=constrained?4:Math.max(3,rateStep);
  const next=hot>=2||urgent?Math.min(limit,rateStep+(urgent&&rateStep===0?2:1)):
    calm>=(clear&&rateStep>=2?6:10)?Math.max(0,rateStep-1):rateStep;
  if(next!==rateStep){
    budgetTrim=next===1&&rateStep===0&&overshoot&&!slow;
    rateStep=next;hot=calm=0;
    encoder.configure(options());key=true;
  }
}
function report(t){
  const dt=Math.max(1,t-lastNotice)/1000;
  if(sampleN)showMs=sampleShow/sampleN;
  tuneDisplay(t,dt);tune(dt);
  const sorted=timings.slice().sort((a,b)=>a-b);
  const p95=sorted[Math.max(0,Math.ceil(sorted.length*.95)-1)]||0;
  self.postMessage({metrics:{
    sourceW,sourceH,codedW,codedH,nativeShape:codedW!==config.width||codedH!==config.height,
    engine:config.engine||'gpu',enc:encodeCount?encodeSum/encodeCount:0,transit:wireCount?wireSum/wireCount:0,
    sourceRepairs,peakCaptureGap,captured:(captured-sampleIn)/dt,
    sent:(frames-sampleFrames-repeatFrames+repeatBase)/dt,frames,merged,reportId,hint:options().framerate,
    ackMs,showMs,p95,peakWait,peakShow,stalls,peakPause,probes,lateResets,rate:8*(bytes-sampleBytes)/dt/1e6,inFlight:flight.length,refreshes,encoderRestarts,
    droppedAudio:audioSkipped,repeatFrames,unshown:pendingDisplay(),renderLimit,inputLimit:inputLimit(),bitrate:options().bitrate,stats:incoming,quiet:t-lastFrame>2400&&!latest,
    backlog:flight.length>0&&t-flight[0]/1000>180,
    recentMerge:merged-sampleMerge,age:t-lastStats
  }});
  encodeSum=encodeCount=wireSum=wireCount=0;
  lastNotice=t;sampleN=sampleShow=0;sampleBytes=bytes;sampleFrames=frames;sampleIn=captured;sampleMerge=merged;repeatBase=repeatFrames;
}
function refresh(reopen){
  key=true;tail=hasImage;refreshes++;
  if(reopen)resendConfig=true;
  lastProgress=now();notShown=0;pump();
}
function handle(data){
  if(closed)return;
  const t=now();
  if(typeof data==='string'){
    const msg=JSON.parse(data);
    if(!online){
      if(msg.fallback)return fallback();
      if(!msg.ready)return fail(msg.message||'无法启动互动投屏。');
      online=true;started=lastNotice=lastProgress=lastReport=t;
      allowMeter=msg.meter===true;tagCopies=msg.tagged===true;
      self.postMessage({ready:true,uhd:msg.uhd||0,caps:msg.caps,meter:allowMeter});
    }else if(msg.stats){
      lastReport=t;
      if(msg.stats.requestHd&&!requestedHd){
        requestedHd=true;self.postMessage({requestHd:true});
      }
      if(msg.stats.rejectFps===config.fps&&msg.stats.rejectHeight===codedH&&config.fps>60){
        if(codedH!==config.height||codedW!==config.width){recoverFormat();return;}
        self.postMessage({rejectFps:config.fps,rejectHeight:config.height});
      }
      if(msg.stats.type==='stats'){incoming=msg.stats;lastStats=t;reportId++;}
      if(msg.stats.requestKey)refresh(false);
    }
    return;
  }
  const view=new DataView(data);
  if(data.byteLength===16){audioAck=Math.max(audioAck,Math.min(audioSent,Number(view.getBigInt64(8))));return;}
  const stamp=Number(view.getBigInt64(0));
  if(stamp>0&&stamp<=lastStamp){
    const sent=sentAt.get(stamp);
    if(sent!=null){wireSum+=Math.max(0,t-sent);wireCount++;}
    for(const id of sentAt.keys())if(id<=stamp)sentAt.delete(id);
    while(flight.length&&flight[0]<=stamp)flight.shift();
    const delay=Math.max(0,t-stamp/1000);
    ackMs=ackMs?ackMs*.8+delay*.2:delay;
    peakWait=Math.max(peakWait,delay);
    if(delay>160){
      // A run of delayed acknowledgements can arrive before the first
      // decoded picture. Give that picture time to return before resetting.
      if(t-lastInput>160)lastReturn=t;
      if(t-lastKey>300)key=true;
    }
    lastInput=t;
    if(accepted<=shown)lastProgress=t;
    if(stamp>accepted)notShown++;
    accepted=stamp;pump();
  }else if(stamp<0&&-stamp<=lastStamp&&-stamp>shown){
    shown=-stamp;lastProgress=t;notShown=0;
    if(stallStart){peakPause=Math.max(peakPause,t-stallStart);stallStart=0;}
    // A decoder can keep a trailing duplicate for minutes until the next
    // click. Its age is not the delay experienced by the user. In the case
    // of a cumulative receipt, measure the newest actual picture it covers.
    let actual=0;
    while(renderQueue.length&&renderQueue[0]<=shown){
      const s=renderQueue.shift();
      if(!repeated.has(s))actual=s;
    }
    for(const s of repeated)if(s<=shown)repeated.delete(s);
    if(shown>=lastReal)stopFill();
    if(actual){
      const delta=Math.max(0,t-actual/1000);
      timings[timingIndex]=delta;timingIndex=(timingIndex+1)%180;
      sampleN++;sampleShow+=delta;peakShow=Math.max(peakShow,delta);
    }
    pump();
  }
}
// A hardware encoder can retain an incomplete batch. Drain it once if
// no submitted frame has left the encoder. Never flush to "fix" network lag.
function finishDrain(target,timedOut){
  if(closed||target!==encoder)return;
  // A realtime encoder may discard a complete batch. Only frames actually
  // written to the socket can receive a cumulative acknowledgement.
  const pending=flight.length&&flight[flight.length-1]>submitted;
  while(flight.length&&flight[flight.length-1]>submitted)repeated.delete(flight.pop());
  flushing=false;key=true;
  if(pending||timedOut){
    tail=hasImage;
    if(++misses>4)return fail('电脑编码器未恢复，请改用普通直连。');
    if(timedOut||misses===2){
      encoderRestarts++;
      openEncoder();
    }
  }
  pump();
}
function drainEncoder(){
  const target=encoder;
  flushing=true;flushAt=now();
  target.flush().then(()=>finishDrain(target,false),()=>finishDrain(target,true))
    .catch(()=>{if(!closed)fail('视频编码器未响应，请尝试普通直连。');});
}
// Sparse replies can keep resetting the "no decoded output" timer while
// the user still sees seconds-old pictures. Require a healthy input path,
// active capture, several pending frames and a sustained old queue head.
function checkLateOutput(t){
  const old=renderQueue[0];
  const blocked=flight.length&&t-flight[0]/1000>135;
  const late=shown&&config.fps>=60&&!resendConfig&&renderQueue.length>=4&&
    old>shown&&accepted>=old&&t-old/1000>520&&t-lastRead<160&&
    t-lastStats<2100&&t-lastInput<340&&t-lastProgress<420&&
    !blocked&&t>nextLateReset&&t-Math.max(lastReset,lastReturn)>1800;
  if(!late){lateSince=0;return;}
  if(!lateSince){lateSince=t;return;}
  if(t-lateSince<420)return;
  nextLateReset=t+8500;lateSince=0;lateResets++;
  refresh(true);
}
const tick=setInterval(()=>{
  if(!online||closed)return;
  const t=now();
  try{
    if(t-lastReport>10800)return fail('长时间未收到投影反馈，请检查局域网。');
    if(!shown&&t-started>16500)return fail('投影未开始解码，请改用普通直连。');
    watchSource(t);
    checkLateOutput(t);
    if(t-lastSent>950&&ws.bufferedAmount<16384){packet(0,0);lastSent=t;}
    if(flushing&&t-flushAt>900)finishDrain(encoder,true);
    else if(flight.length&&flight[0]>submitted&&!flushing&&t-flight[0]/1000>220)drainEncoder();
    // No display gap is counted while a still page has nothing new to show.
    // Compare the latest real image, not the extra submission used to drain it.
    const awaiting=lastReal>shown&&(accepted>shown||flight.length);
    if(shown&&awaiting&&t-lastProgress>350&&(stallStart||latest||t-lastFrame<450)){
      if(!stallStart){stalls++;stallStart=lastProgress;}
      peakPause=Math.max(peakPause,t-stallStart);
    }
    // Try an IDR before a more disruptive decoder reset. Missing network
    // replies alone are never a reason to reopen a decoder.
    const waitingForInput=flight.length&&t-flight[0]/1000>160;
    if(accepted>shown&&(hasImage||latest)&&awaiting&&!waitingForInput){
      const idle=t-Math.max(lastProgress,lastReturn);
      if(shown&&idle>Math.min(380,Math.max(205,showMs*2.5))&&t-lastProbe>950&&
         (notShown>=4||accepted>=lastReal&&t-lastFrame>170)){
        lastProbe=t;probes++;key=true;tail=true;
      }
      const busy=notShown>=3&&(latest||t-lastFrame<700);
      const timeout=!shown?4200:busy?Math.min(720,Math.max(490,showMs*4)):1250;
      if(idle>timeout&&t-lastReset>(shown?2250:4200)&&(busy||notShown>=5||!shown))refresh(true);
    }
    pump();
    if(t-lastNotice>=975)report(t);
  }catch(e){fail('互动连接已关闭，请重新连接。');}
},50);
async function start(m){
  config=m.config;
  if(!self.VideoEncoder||!self.OffscreenCanvas)return fallback();
  try{
    if(!(await VideoEncoder.isConfigSupported(options())).supported)return fallback();
    setup(config);
  }catch{return fallback();}
  const url=new URL('interactive',self.location.href);
  url.protocol='ws:';
  ws=new WebSocket(url);ws.binaryType='arraybuffer';
  ws.onopen=()=>{ws.send(JSON.stringify({ip:m.ip,code:m.code,uhd:config.height===2160?config.fps:0}));m.code='';};
  ws.onmessage=e=>{try{handle(e.data);}catch{fail('投影反馈异常，已停止共享。');}};
  ws.onclose=()=>fail(online?'投影端已结束或连接已断开。':'无法连接互动通道，请重新打开控制窗。');
  ws.onerror=()=>fail('无法连接互动通道，请尝试普通直连。');
}
self.onmessage=e=>{
  if(closed)return;
  const m=e.data;
  try{
    if(m.init)start(m).catch(()=>fail('无法初始化互动投屏。'));
    else if(online&&allowMeter&&typeof m.meter==='boolean')packet(7,m.meter?1:0);
    else if(m.video)attach(m);
    else if(m.quality)setup(m.quality);
    else if(m.stop)close();
  }catch{fail('未能更新互动投屏，请选择普通直连。');}
};
