// Synthetic time and frames. Never opens a screen, a network port or an audio device.
import vm from 'node:vm';
import {readFile} from 'node:fs/promises';
import assert from 'node:assert/strict';
const code=await readFile(new URL('../web/encode.js',import.meta.url),'utf8');
function fixture(fps,short){
  const outputs=[],segments=[],frames=[];
  const state={now:0,blocked:false,drop:false};
  class VideoFrame {
    constructor(v,opts){this.timestamp=opts.timestamp;this.number=v.number;}
    close(){}
  }
  const worker={postMessage(m){
    if(m.error)throw Error(m.error);
    if(m.data)segments.push(m);
  }};
  const context=vm.createContext({self:worker,importScripts(){},VideoFrame,
    performance:{now:()=>state.now},setInterval(){return 1;},clearInterval(){},
    fps,short,writer:{
      get encodeQueueSize(){return state.blocked?5:0;},
      encode(frame,{keyFrame}){
        const item={pts:frame.timestamp,key:keyFrame,n:frame.number};
        frames.push(item);
        if(!keyFrame&&state.drop)return;
        outputs.push(item);
      }
    },
    muxer:{segment(samples){assert(samples[0].key);return new Uint8Array(188);}}});
  const run=s=>vm.runInContext(s,context);
  run(code);
  run('cfg={surface:"browser",width:3840,height:2160,fps};ve=writer;mux=muxer;segmentFrames=short?Math.ceil(fps/2):fps;segmentTicks=90000*segmentFrames/fps;bufferMs=0;');
  function step(i,{block=false,offset=0,drop=false,still=false}={}){
    state.now=i*1000/fps+.001;state.blocked=block;state.drop=drop;
    if(!still)worker.onmessage({data:{video:{number:i,timestamp:Math.round(i*1e6/fps+offset),
      displayWidth:3840,displayHeight:2160,close(){}}}});
    run('pump()');
    while(outputs.length){
      const {pts,key}=outputs.shift();
      context.chunk={timestamp:pts,type:key?'key':'delta',byteLength:1,copyTo(){}};
      run('encoded(chunk,true)');
    }
  }
  return {run,step,frames,segments};
}
for(const fps of [24,25,30,60])for(const short of [false,true]){
  const {run,step,segments,frames}=fixture(fps,short);
  const size=short?Math.ceil(fps/2):fps;
  for(let i=0;i<=size*10;i++){
    // Block across two or more IDRs, then give the worker time to catch up.
    step(i,{block:i>=size-2&&i<size*2+2,offset:i>=size*4?350000:0});
  }
  assert.equal(segments.length,10);
  assert.equal(segments.at(-1).n,9);
  assert(segments.at(-1).missed>0);
  const keys=frames.filter(f=>f.key);
  assert.equal(keys.length,11);
  for(let i=0;i<keys.length;i++)assert.equal(keys[i].pts,Math.round(i*size*1e6/fps));
  for(let i=1;i<frames.length;i++)assert(frames[i].pts>frames[i-1].pts);
  assert(frames.at(-1).n>=size*10-24);
  assert.equal(run('copies.size'),0);
}
console.log('PASS real-time HLS timeline, keyframes after backpressure, future captures at 24/25/30/60 fps');
{
  const {step,segments,run}=fixture(60,true);
  for(let i=0;i<=60;i++)step(i,{still:i>0&&i<30,drop:i>4&&i<30});
  assert.equal(segments[0].encoded,5);
  assert.equal(segments[0].reused,4);
  assert.equal(segments[1].reused,0);
  assert.equal(run('copies.size'),0);
  assert.equal(run('counts.size'),0);
}
console.log('PASS HLS repeat counts exclude dropped encoder outputs');
{
  const {run}=fixture(60,true);
  for(const [fps,was,expected] of [[60,51,52],[60,52,52],[30,42,51],[25,62,62]]){
    assert.equal(run('const a'+was+'=new Uint8Array([0,0,0,1,103,100,0,'+was+',1]);levelForUhd(a'+was+','+fps+');a'+was+'[7]'),expected);
  }
  assert.equal(run('const image=new Uint8Array([0,0,1,101,100,0,42,0]);levelForUhd(image,60);image[6]'),42);
}
console.log('PASS UHD SPS level floor, preserve higher level and frame bytes');
