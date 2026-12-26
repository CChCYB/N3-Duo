// Native WebCodecs integration test. A test-only WebSocket double decodes
// the actual Annex B stream and returns cumulative input/output receipts.
// No desktop capture, LAN access, browser profile or pairing code needed.
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {readFile} from 'node:fs/promises';
const {chromium}=createRequire(import.meta.url)('playwright');
const worker=await readFile(new URL('../web/interactive.js',import.meta.url),'utf8');
const receiver=`
'use strict';
class MemoryPeer {
  bufferedAmount=0;
  paused=false;
  stuck=false;
  pending=[];
  frames=0;
  decoder=null;
  constructor(){
    const canvas=new OffscreenCanvas(1,1);
    this.context=canvas.getContext('2d',{willReadFrequently:true});
    this.timer=setInterval(()=>this.feedback({stats:{type:'stats',width:1280,height:720,
      frames:this.frames,framesDropped:0,decodeMs:8,fps:60}}),800);
    self.addEventListener('message',event=>{
      const eventType=event.data.test;
      if(eventType==='hold')this.paused=true;
      if(eventType==='freeze')this.stuck=true;
      if(eventType==='resume'){
        this.paused=false;
        for(const item of this.pending)this.receive(item);
        this.pending.length=0;
      }
      if(eventType)postMessage({eventType});
    });
    setTimeout(()=>this.onopen(),0);
  }
  feedback(message){this.onmessage({data:JSON.stringify(message)});}
  ack(v){
    const data=new ArrayBuffer(8);
    new DataView(data).setBigInt64(0,BigInt(v));
    queueMicrotask(()=>this.onmessage({data}));
  }
  send(bytes){
    if(typeof bytes==='string'){this.feedback({ready:true});return;}
    if(this.paused){
      if(bytes[0]===2||bytes[0]===3){
        this.pending.push(bytes);postMessage({pending:this.pending.length});
      }
      return;
    }
    this.receive(bytes);
  }
  receive(bytes){
    const view=new DataView(bytes.buffer,bytes.byteOffset);
    if(bytes[0]===1){
      this.decoder?.close();this.stuck=false;
      this.decoder=new VideoDecoder({
        error:e=>postMessage({error:String(e)}),
        output:frame=>{
          try{
            this.context.drawImage(frame,0,0,1,1);
            const value=this.context.getImageData(0,0,1,1).data[0];
            this.frames++;
            this.ack(-frame.timestamp);
            postMessage({image:value,size:[frame.displayWidth,frame.displayHeight]});
          }finally{frame.close();}
        }
      });
      this.decoder.configure({codec:'avc1.64002a',optimizeForLatency:true});
      postMessage({configured:true});return;
    }
    if(bytes[0]!==2&&bytes[0]!==3)return;
    const timestamp=Number(view.getBigInt64(1));
    this.ack(timestamp);
    if(!this.stuck)this.decoder.decode(new EncodedVideoChunk({
      type:bytes[0]===3?'key':'delta',timestamp,data:bytes.subarray(13)
    }));
  }
  close(){clearInterval(this.timer);this.decoder?.close();}
}
self.WebSocket=MemoryPeer;
`;
const browser=await chromium.launch({
  ...(process.env.N3_TEST_CHROME?{executablePath:process.env.N3_TEST_CHROME}:{channel:'chrome'}),
  args:['--disable-background-networking','--disable-audio-output']
});
try{
  const context=await browser.newContext();
  const base='http://127.0.0.1:31642/';
  await context.route('**/*',route=>{
    const url=route.request().url();
    if(url===base)return route.fulfill({contentType:'text/html',body:'<!DOCTYPE html><title>test</title>'});
    if(url===base+'interactive.js')return route.fulfill({contentType:'text/javascript',body:receiver+worker});
    return route.abort();
  });
  const page=await context.newPage();
  await page.goto(base);
  const summary=await page.evaluate(async()=>{
    const driver=new Worker('interactive.js');
    const canvas=new OffscreenCanvas(1280,720),ctx=canvas.getContext('2d',{alpha:false});
    const track=new MediaStreamTrackGenerator({kind:'video'}),writer=track.writable.getWriter();
    const video=new MediaStreamTrackProcessor({track,maxBufferSize:1}).readable;
    const delay=t=>new Promise(resolve=>setTimeout(resolve,t));
    let ready=false,notice,latest=-1,screen,problem,configs=0,images=0,pending=0,maxFlight=0;
    driver.onerror=e=>{problem=e.message;};
    driver.onmessage=({data:m})=>{
      if(m.error||m.fallback)problem=m.error||'This test needs H.264 WebCodecs.';
      if(m.ready)ready=true;
      if(m.configured)configs++;
      if(m.eventType)notice=m.eventType;
      if(m.image!=null){latest=m.image;screen=m.size;images++;}
      if(m.pending)pending=Math.max(pending,m.pending);
      if(m.metrics)maxFlight=Math.max(maxFlight,m.metrics.inFlight);
    };
    async function until(condition,description){
      const end=performance.now()+5000;
      while(!condition()){
        if(problem)throw Error(problem);
        if(performance.now()>end)throw Error(description+' timed out, received '+images+' images');
        await delay(10);
      }
    }
    async function paint(white){
      ctx.fillStyle=white?'white':'black';ctx.fillRect(0,0,1280,720);
      const v=new VideoFrame(canvas,{timestamp:Math.round(performance.now()*1000)});
      try{await writer.write(v);}finally{v.close();}
    }
    async function control(test){
      driver.postMessage({test});
      await until(()=>notice===test,test);
    }
    try{
      driver.postMessage({init:true,config:{width:1280,height:720,fps:60,bitrate:5600000}});
      await until(()=>ready,'sender');
      driver.postMessage({video,reader:1},[video]);
      await paint(false);await until(()=>latest>=0&&latest<22,'first image');
      await delay(500);
      await paint(true);await until(()=>latest>230,'first click after idle');
      await delay(180);
      await control('hold');
      for(let i=0;i<65;i++){await paint(true);await delay(17);}
      await paint(false);await delay(140);
      await control('resume');await until(()=>latest<22,'last change after hold');
      const afterHold=configs;
      await delay(1200);
      await control('freeze');
      for(let i=0;i<170&&latest<220;i++){await paint(true);await delay(17);}
      await until(()=>latest>230,'decoder recovery');
      if(problem)throw Error(problem);
      return {configs,afterHold,pending,maxFlight,screen,images};
    }finally{driver.terminate();await writer.close();track.stop();}
  });
  assert.deepEqual(summary.screen,[1280,720]);
  assert.equal(summary.afterHold,1);
  assert.equal(summary.configs,2);
  assert(summary.pending>0&&summary.pending<=3&&summary.maxFlight<=3);
  console.log('PASS actual H.264 encode/decode, isolated click, blocked transport, last change and decoder recovery',summary);
}finally{await browser.close();}
