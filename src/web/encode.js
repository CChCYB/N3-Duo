'use strict';
importScripts('ts.js');
const SEC=1000000;
let cfg,ve,ae,mux,clock=0,firstStamp,firstAudio,audioPosition=0,baseAudio=0,canvas,ctx;
let tick,failed=false,seq=0,index=0,videoEnd=-1,audioEnd=-1,nextAudio=0,frame,original=0,repeated=0,skipped=0;
const queue=[],packets=[],channels=[new Float32Array(192000),new Float32Array(192000)];
const counts=new Map();
function fail(e){
  if(failed)return;
  failed=true;clearInterval(tick);
  self.postMessage({error:String(e.message||e).slice(0,200)});
  for(const v of queue)v.close();
  frame?.close();
  if(ve&&ve.state!=='closed')ve.close();
  if(ae&&ae.state!=='closed')ae.close();
}
function encoded(chunk,video){
  if(failed)return;
  const pts=Math.round(chunk.timestamp*0.09);
  if(pts<0)return;
  const data=new Uint8Array(chunk.byteLength);chunk.copyTo(data);
  packets.push({pts,video,key:chunk.type==='key',data});
  if(video)videoEnd=pts;else audioEnd=pts;
  try{flush();}catch(e){fail(e);}
}
function flush(){
  const end=(seq+1)*90000;
  if(videoEnd<end || (cfg.audio && audioEnd<end))return;
  const samples=packets.filter(s=>s.pts<end).sort((a,b)=>a.pts-b.pts||Number(b.video)-Number(a.video));
  for(let i=packets.length-1;i>=0;i--)if(packets[i].pts<end)packets.splice(i,1);
  const v=samples.filter(s=>s.video);
  if(!v.length || !v[0].key || v[0].pts!==end-90000)
    throw Error('编码器未生成完整的关键帧，请降低画质或切换直连模式。');
  const ts=mux.segment(samples);
  const stat=counts.get(seq);
  counts.delete(seq);
  if(!stat)throw Error('视频时间戳不连续，请重新选择标签页。');
  self.postMessage({data:ts.buffer,n:seq++,encoded:v.length,...stat,
    audio:samples.length-v.length,width:cfg.width,height:cfg.height},[ts.buffer]);
}
async function init(c){
  cfg=c;
  const codec=c.height>1080?(c.fps>30?'avc1.640034':'avc1.640033'):'avc1.64002a';
  const bitrate=(c.height>1080?16000000:7200000)*(c.fps>30?1.5:1);
  const video={codec,width:c.width,height:c.height,framerate:c.fps,bitrate,
    latencyMode:'realtime',hardwareAcceleration:'prefer-hardware',avc:{format:'annexb'}};
  if(!self.VideoEncoder || !(await VideoEncoder.isConfigSupported(video)).supported)
    throw Error('浏览器无法使用 H.264 硬件编码，请启用图形加速或选择 1080p。');
  ve=new VideoEncoder({output:b=>encoded(b,true),error:fail});ve.configure(video);
  if(c.audio){
    const sound={codec:'mp4a.40.2',sampleRate:48000,numberOfChannels:2,bitrate:128000,aac:{format:'aac'}};
    if(!self.AudioEncoder || !(await AudioEncoder.isConfigSupported(sound)).supported)
      throw Error('浏览器没有可用的 AAC 编码器，请关闭共享声音后重试。');
    ae=new AudioEncoder({output:b=>encoded(b,false),error:fail});ae.configure(sound);
  }
  mux=new TransportStream(c.audio);
  self.postMessage({ready:true});
}
function inputAudio(a){
  try{
    if(!cfg.audio||firstStamp===undefined)return;
    const length=a.numberOfFrames,rate=a.sampleRate;
    if(firstAudio===undefined){
      firstAudio=a.timestamp;
      const measured=a.timestamp-firstStamp;
      baseAudio=Math.round((Math.abs(measured)<400000?measured:(performance.now()-clock)*1000)*.048);
      audioPosition=baseAudio;
    }
    const desired=baseAudio+Math.round((a.timestamp-firstAudio)*.048);
    if(Math.abs(desired-audioPosition)>2880)audioPosition=desired;
    const frames=Math.round(length*48000/rate);
    const data=new Float32Array(length);
    for(let ch=0;ch<2;ch++){
      a.copyTo(data,{planeIndex:Math.min(ch,a.numberOfChannels-1),format:'f32-planar'});
      const ring=channels[ch];
      for(let j=0;j<frames;j++){
        const at=audioPosition+j;
        if(at<nextAudio || at>=nextAudio+ring.length)continue;
        ring[at%ring.length]=data[Math.min(length-1,Math.floor(j*rate/48000))];
      }
    }
    audioPosition+=frames;
  }finally{a.close();}
}
function feedAudio(until){
  while(nextAudio+1024<=until && ae.encodeQueueSize<20){
    const pcm=new Float32Array(2048);
    for(let ch=0;ch<2;ch++){
      const buf=channels[ch];
      for(let j=0;j<1024;j++){
        const p=(nextAudio+j)%buf.length;
        pcm[j+1024*ch]=buf[p];buf[p]=0;
      }
    }
    const a=new AudioData({format:'f32-planar',sampleRate:48000,numberOfFrames:1024,numberOfChannels:2,
      timestamp:Math.round(nextAudio*SEC/48000),data:pcm});
    try{ae.encode(a);}finally{a.close();}
    nextAudio+=1024;
  }
}
function draw(v,opts){
  if(v.displayWidth===cfg.width && v.displayHeight===cfg.height)return new VideoFrame(v,opts);
  if(!canvas){
    canvas=new OffscreenCanvas(cfg.width,cfg.height);ctx=canvas.getContext('2d',{alpha:false,desynchronized:true});
  }
  const k=Math.min(cfg.width/v.displayWidth,cfg.height/v.displayHeight);
  const w=Math.round(v.displayWidth*k),h=Math.round(v.displayHeight*k);
  ctx.fillStyle='black';ctx.fillRect(0,0,cfg.width,cfg.height);
  ctx.drawImage(v,Math.round((cfg.width-w)/2),Math.round((cfg.height-h)/2),w,h);
  return new VideoFrame(canvas,opts);
}
function pump(){
  if(failed)return;
  try{
    // UHD hardware capture has a bounded pool of GPU buffers. At 60 fps a
    // 195 ms queue can hold more textures than the producer has available.
    const elapsed=(performance.now()-clock-(cfg.fps>30?75:195))/1000;
    if(elapsed<0)return;
    if(elapsed-index/cfg.fps>2.5 || index/cfg.fps-seq>5)throw Error('实时编码速度落后，请关闭其他重负载程序或选择 1080p。');
    if(ae)feedAudio(Math.round(elapsed*48000));
    for(let steps=0;steps<3 && index/cfg.fps<=elapsed && ve.encodeQueueSize<5;steps++){
      const ts=Math.round(index*SEC/cfg.fps);
      const target=firstStamp+ts,period=SEC/cfg.fps;
      // Use the jitter buffer before discarding a frame. A slightly early
      // capture is normally the next frame, not a duplicate of this one.
      while(queue.length>1 && queue[0].timestamp<target-period*2.25){
        queue.shift().close();skipped++;
      }
      if(queue.length && (!frame || queue[0].timestamp<=target+period*1.8)){
        frame?.close();frame=queue.shift();
      }else repeated++;
      if(!frame)break;
      const next=draw(frame,{timestamp:ts,duration:Math.round(SEC/cfg.fps)});
      try{ve.encode(next,{keyFrame:index%cfg.fps===0});}finally{next.close();}
      index++;
      if(index%cfg.fps===0)counts.set(index/cfg.fps-1,{source:original,repeated,skipped});
    }
  }catch(e){fail(e);}
}
self.onmessage=e=>{
  const {config,video,audio}=e.data;
  if(config){init(config).catch(fail);return;}
  if(failed){video?.close();audio?.close();return;}
  try{
    if(audio)inputAudio(audio);
    if(video){
      if(firstStamp===undefined){
        firstStamp=video.timestamp;clock=performance.now();tick=setInterval(pump,7);
      }
      if(queue.length>=(cfg.fps>30?25:16)){queue.shift().close();skipped++;}
      original++;queue.push(video);
    }
  }catch(e){fail(e);}
};
