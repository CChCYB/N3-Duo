// No network or input devices. Feed synthetic receiver feedback to the actual controllers.
import assert from 'node:assert/strict';
import vm from 'node:vm';
import {readFile} from 'node:fs/promises';
const script=name=>readFile(new URL('../web/'+name+'.js',import.meta.url),'utf8');
const Pace=vm.runInNewContext(await script('pace')+'\nVideoPace');
const base={width:3840,height:2160,fps:60,bitrate:26000000};
let m={at:0,tx:0,rx:0,captured:0,queue:0,packets:0,rtt:10,dropped:0,lost:0,fps:60,target:60};
const pace=new Pace();
function observe(sent,received,rtt=10){
  m={...m,at:m.at+1000,tx:m.tx+sent,rx:m.rx+received,captured:m.captured+sent,
    packets:m.packets+sent*15,fps:sent,rtt};
  const action=pace.sample(m);
  if(action)pace.level=action.level;
  return action;
}
for(let i=0;i<40;i++)assert.equal(observe(0,0),undefined);
for(let i=0;i<10;i++)assert.equal(observe(1,1),undefined);
assert.equal(observe(50,50,300),undefined);
assert.equal(pace.sample(m),undefined);
assert.equal(observe(50,50),undefined);
assert.equal(observe(50,0),undefined);
assert.equal(observe(50,0).refresh,true);
assert.equal(pace.level,1);
for(let i=0;i<4;i++)assert(!observe(50,0)?.refresh);
assert.equal(pace.level,3);
const reduced=Pace.target(base,pace.level);
assert.equal(reduced.maxFramerate,30);assert.equal(reduced.scaleResolutionDownBy,2);
assert(reduced.maxBitrate<base.bitrate);
for(let i=0;i<45;i++)observe(30,30);
assert.equal(pace.level,0);
assert.equal(observe(50,0),undefined);assert.equal(pace.sample(null),undefined);
assert.equal(observe(50,0),undefined);
console.log('PASS RTC stillness, report gaps, pressure, cooldown and gradual recovery');

let clock=5000,trigger,instance,liveFrames=0;
const sent=[],closed=[],checks=[];
class Encoder {
  constructor(callbacks){instance=this;this.callbacks=callbacks;this.encodeQueueSize=0;}
  configure(options){this.options=options;}
  encode(frame,opts){
    liveFrames++;
    const data=opts.keyFrame?Uint8Array.of(0,0,0,1,103,1,2,0,0,1,104,3,4,0,0,1,101,frame.id):
      Uint8Array.of(0,0,1,65,frame.id);
    this.callbacks.output({byteLength:data.length,timestamp:frame.timestamp,type:opts.keyFrame?'key':'delta',copyTo:a=>a.set(data)});
  }
  close(){this.state='closed';}
}
class Canvas{
  getContext(){return {drawImage:v=>this.id=v.id,fillRect(){}};}
}
class Frame{
  constructor(canvas,{timestamp}){this.timestamp=timestamp;this.id=canvas.id;}
  close(){}
}
const context=vm.createContext({
  setInterval:fn=>{trigger=fn;},clearInterval(){},setTimeout(){},clearTimeout(){},
  VideoEncoder:Encoder,VideoFrame:Frame,OffscreenCanvas:Canvas,performance:{now:()=>clock},
  self:{postMessage:m=>{assert(!m.error,m.error);if(m.checkReader)checks.push(m.checkReader);}},send:d=>sent.push(new Uint8Array(d))
});
vm.runInContext(await script('interactive'),context);
const run=text=>vm.runInContext(text,context);
run('ws={send,bufferedAmount:0};setup({width:1920,height:1080,fps:60,bitrate:10000000});online=true;started=lastReport=lastProgress=lastNotice=now();');
function input(id){
  clock+=17;
  context.input={id,displayWidth:1920,displayHeight:1080,close(){closed.push(id);}};
  run('if(latest){latest.close();merged++;}latest=input;pump();');
}
function acknowledge(stamp){
  const data=new ArrayBuffer(8);new DataView(data).setBigInt64(0,BigInt(stamp));
  context.handle(data);
}
const videos=()=>sent.filter(a=>[2,3].includes(a[0]));
const stamp=v=>Number(new DataView(v.buffer).getBigInt64(1));
for(let i=1;i<=120;i++)input(i);
assert.equal(liveFrames,3);assert.equal(videos().length,3);assert.equal(run('flight.length'),3);
assert.equal(closed.length,119);
acknowledge(stamp(videos()[2]));
assert.equal(videos().at(-1).at(-1),120);assert.equal(videos().at(-1)[0],3);
assert.equal(closed.length,120);
assert.equal(run('flight.length'),1);
const tail=stamp(videos().at(-1));acknowledge(tail);acknowledge(-tail);
clock+=190;trigger();
const last=stamp(videos().at(-1));acknowledge(last);acknowledge(-last);
for(let i=0;i<20;i++){clock+=300;trigger();}
assert.equal(videos().length,4);
assert.equal(run('refreshes'),0);
instance.encodeQueueSize=2;input(121);input(122);
assert.equal(videos().length,4);
instance.encodeQueueSize=0;trigger();assert.equal(videos().at(-1).at(-1),122);
acknowledge(stamp(videos().at(-1)));
// A single delayed tail frame on a static page cannot establish a freeze.
clock+=1350;run('lastReport=now()');trigger();
assert.equal(run('refreshes'),0);
acknowledge(stamp(videos().at(-1)));acknowledge(-stamp(videos().at(-1)));
for(let i=123;i<135;i++){
  input(i);acknowledge(stamp(videos().at(-1)));
}
clock+=1350;run('lastReport=now()');trigger();
assert.equal(run('refreshes'),1);
assert.equal(sent.filter(a=>a[0]===1).length,2);
assert.equal(videos().at(-1)[0],3);
console.log('PASS bounded interactive queue, newest frame wins, idle tail, stalled decoder refresh');

// A realtime encoder can skip inputs. Even a successful flush may emit no
// chunk for the missing timestamps. They must not block later input forever.
acknowledge(stamp(videos().at(-1)));acknowledge(-stamp(videos().at(-1)));
const realEncode=instance.encode;
instance.encode=()=>{};
instance.flush=()=>Promise.resolve();
for(let i=135;i<=138;i++)input(i);
assert.equal(run('flight.length'),3);
instance.encode=realEncode;
clock+=260;trigger();await new Promise(resolve=>setImmediate(resolve));
assert.equal(videos().at(-1).at(-1),138);
assert.equal(videos().at(-1)[0],3);
assert.equal(run('flight.length'),1);
acknowledge(stamp(videos().at(-1)));acknowledge(-stamp(videos().at(-1)));
// Delayed network feedback must never trigger an encoder restart.
const prior=instance;
for(let i=139;i<=142;i++)input(i);
clock+=1550;run('lastReport=now()');trigger();
assert.equal(instance,prior);assert.equal(run('flight.length'),3);
acknowledge(stamp(videos().at(-1)));acknowledge(stamp(videos().at(-1)));acknowledge(-stamp(videos().at(-1)));
assert.equal(videos().at(-1).at(-1),142);
// A wedged encoder never resolves flush(). Recreate only the encoder,
// preserving the current frame, receiver, original audio and clock.
instance.encode=()=>{};
let finish;
instance.flush=()=>new Promise(resolve=>finish=resolve);
for(let i=143;i<=146;i++)input(i);
clock+=275;trigger();assert.equal(typeof finish,'function');
clock+=1100;run('lastReport=now()');trigger();
assert.notEqual(instance,prior);
assert.equal(videos().at(-1).at(-1),146);
assert.equal(videos().at(-1)[0],3);
assert.equal(run('flight.length'),1);
finish();await new Promise(resolve=>setImmediate(resolve));
assert.equal(run('flushing'),false);
assert.equal(run('flight.length'),1);
console.log('PASS dropped encoder batch, stalled encoder, untouched network backlog');

const Interactive=vm.runInNewContext(await script('pace')+'\nInteractivePace');
for(const height of [720,1080,2160])for(const fps of [30,60]){
  const target={width:Math.round(height*16/9),height,fps,fallback:'rtc'};
  const logic=new Interactive(target);
  let at=0;
  const metric={age:120,quiet:false,stats:{decodeMs:13,framesDropped:0},ackMs:14,showMs:57,sent:fps,captured:fps,recentMerge:0};
  const next=override=>logic.sample({...metric,...override},at+=1000);
  const heavy={sent:Math.round(fps*.4),recentMerge:Math.round(fps*.6),ackMs:135};
  for(let i=0;i<30;i++)assert.equal(next(),undefined);
  for(let i=0;i<12;i++)assert.equal(next({...heavy,quiet:true}),undefined);
  for(let i=0;i<5;i++)assert.equal(next(heavy),undefined);
  assert.equal(next({age:3400}),undefined);
  for(let i=0;i<5;i++)assert.equal(next(heavy),undefined);
  const res=next(heavy);
  if(height===720){assert.equal(res,undefined);continue;}
  assert.equal(res,1);logic.applied(res,at);
  assert.equal(logic.mode(res).fps,fps);
  assert.equal(logic.mode(res).height,height===2160?1080:720);
  for(let i=0;i<17;i++)assert.equal(next(),undefined);
  assert.equal(next(),0);logic.applied(0,at);
  assert.equal(logic.mode(0),target);
  for(let i=0;i<5;i++)assert.equal(next(heavy),undefined);
  assert.equal(next(heavy),1);logic.applied(1,at);
  for(let i=0;i<35;i++)assert.equal(next(),undefined);
  assert.equal(next(),0);
}
console.log('PASS sustained overload, stable recovery, no up/down oscillation at 30/60 fps');

// Input receipts alone must not fill a long decoder queue. Keep only the
// newest pending input and release it directly when a surface receipt arrives.
acknowledge(stamp(videos().at(-1)));acknowledge(-stamp(videos().at(-1)));
for(let id=147;id<=155;id++){
  input(id);acknowledge(stamp(videos().at(-1)));
}
assert.equal(run('flight.length'),0);
assert(run('pendingDisplay()')<=6);
assert(run('latest.id')===155);
const pre=stamp(videos().at(-1));
acknowledge(-pre);
assert.equal(videos().at(-1).at(-1),155);
assert.equal(run('pendingDisplay()'),1);
acknowledge(stamp(videos().at(-1)));acknowledge(-stamp(videos().at(-1)));
clock+=290;trigger();
const idleStamp=stamp(videos().at(-1));acknowledge(idleStamp);acknowledge(-idleStamp);
const stalls=run('stalls');
clock+=4500;run('lastReport=now()');trigger();input(156);trigger();
assert.equal(run('stalls'),stalls);
assert.equal(videos().at(-1).at(-1),156);
console.log('PASS bounded decoder queue, first click after idle and cumulative output acknowledgements');

// High decode latency after warm-up tightens the window. Restore it for
// codecs which need queued compressed frames to sustain their output rate.
clock+=2250;
run('lastReport=lastProgress=now();flight.length=0;sampleFrames=frames-20;incoming={decodeMs:68};sampleN=26;showMs=148;captured=sampleIn+55;tuneDisplay(now(),1)');
assert.equal(run('renderLimit'),2);
for(let i=0;i<3;i++){
  clock+=1000;
  run('lastReport=now();sampleN=0;extraInputs=5;sampleFrames=frames;tuneDisplay(now(),1)');
}
assert.equal(run('renderLimit'),2);
run('sampleFrames=frames-15;');
for(let i=0;i<2;i++){
  clock+=1000;
  run('lastReport=lastProgress=now();sampleN=15;extraInputs=4;tuneDisplay(now(),1)');
}
assert.equal(run('renderLimit'),3);
clock+=1100;
run('lastReport=lastProgress=now();sampleN=25;tuneDisplay(now(),1)');
assert.equal(run('renderLimit'),3);
console.log('PASS renderer window adapts on slow output and backs off when starved');

// A pause can end with multiple input ACKs before a single display ACK.
// Do not restart a healthy decoder while those old replies arrive together.
run('setup({width:1920,height:1080,fps:60,bitrate:10000000});lastReport=now()');
input(157);acknowledge(stamp(videos().at(-1)));acknowledge(-stamp(videos().at(-1)));
clock+=3000;input(158);input(159);input(160);input(161);
const beforeRecovery=run('refreshes'),lastInput=stamp(videos().at(-1));
clock+=3100;run('lastReport=now()');trigger();
assert.equal(run('refreshes'),beforeRecovery);
acknowledge(lastInput);trigger();
assert.equal(run('refreshes'),beforeRecovery);
assert.equal(videos().at(-1).at(-1),161);
acknowledge(stamp(videos().at(-1)));acknowledge(-stamp(videos().at(-1)));
assert.equal(run('pendingDisplay()'),0);
console.log('PASS delayed cumulative input receipt after a network pause');

// Normal 4K encoding time must not permanently pin a recovered stream to
// its throttled bitrate, especially at a 33 ms frame period.
for(const fps of [30,60]){
  run('setup({width:3840,height:2160,fps:'+fps+',bitrate:20800000,codec:"avc1.640033"});incoming={decodeMs:20};sampleN=27;sampleShow=5700;ackMs=102;');
  assert.equal(run('renderLimit'),fps===60?6:4);
  for(let i=0;i<6;i++)run('tune()');
  assert.equal(run('rateStep'),3);
  run('sampleShow=27*121;ackMs=51;');
  for(let i=0;i<30;i++)run('tune()');
  assert.equal(run('rateStep'),0);
}
console.log('PASS 4K 30/60 rate recovery after a sustained delay');

// Simulate a single click going into a decoder which withholds the last
// two outputs. Extra submits are bounded and cease on the real frame's ACK.
// The two duplicates are released many seconds later, after the next click.
run('setup({width:1920,height:1080,fps:60,bitrate:10500000});lastReport=lastNotice=now();');
clock+=1000;input(162);
const clickStamp=stamp(videos().at(-1)),startCount=videos().length;
acknowledge(clickStamp);
for(let i=0;i<2;i++){
  clock+=20;trigger();
  assert.equal(videos().length,startCount+i+1);
  assert.equal(videos().at(-1).at(-1),162);
  acknowledge(stamp(videos().at(-1)));
}
const heldCopy=stamp(videos().at(-1));
acknowledge(-clickStamp);
assert.equal(run('fillAt'),Infinity);
const lastPeak=run('peakShow');
for(let i=0;i<10;i++){
  clock+=500;run('lastReport=now()');trigger();
}
assert.equal(videos().length,startCount+2);
input(163);
const second=stamp(videos().at(-1));
acknowledge(second);acknowledge(-heldCopy);
assert.equal(run('peakShow'),lastPeak);
assert.equal(run('repeated.size'),0);
clock+=20;trigger();
const fillStamp=stamp(videos().at(-1));
acknowledge(fillStamp);acknowledge(-fillStamp);
assert.equal(run('fillAt'),Infinity);
assert.equal(run('repeated.size'),0);
assert.equal(run('pendingDisplay()'),0);
assert.equal(run('peakShow'),lastPeak);
assert(run('timings.length')>=2);
console.log('PASS single click, on-demand decoder drain and delayed duplicate receipts');

// Stop padding a still picture when there is no input ACK, and keep
// the newest actual click ready even when the sender's window is full.
clock+=1300;input(164);
const firstStuck=videos().length,repairsBefore=run('refreshes');
for(let i=0;i<30;i++){clock+=25;trigger();}
assert.equal(run('flight.length'),3);
assert.equal(videos().length,firstStuck+2);
assert.equal(run('refreshes'),repairsBefore);
input(165);input(166);
assert.equal(run('latest.id'),166);
acknowledge(stamp(videos().at(-1)));
assert.equal(videos().at(-1).at(-1),166);
acknowledge(stamp(videos().at(-1)));acknowledge(-stamp(videos().at(-1)));
assert.equal(run('repeated.size'),0);
assert.equal(run('pendingDisplay()'),0);
console.log('PASS static drain respects transport cap and yields to fresh input');

// Reread the original authorized track only on missing source input and
// an otherwise responsive session. An idle replacement cannot loop.
run('videoReader={};readerId=1;readCount=48;restoredAt=0;lastRead=lastReport=lastCheck=now()');
clock+=610;
run('watchSource(now())');assert.deepEqual(checks,[]);
clock+=280;
run('flight.push(20000);watchSource(now());flight.length=0');assert.deepEqual(checks,[]);
run('watchSource(now());watchSource(now())');assert.deepEqual(checks,[1]);
run('readerId=2;restoredAt=lastCheck=now();readCount=0');
clock+=12500;
run('lastReport=now();watchSource(now())');assert.deepEqual(checks,[1]);
run('readCount=75;lastRead=now();');clock+=3000;
run('watchSource(now())');assert.deepEqual(checks,[1]);
run('lastReport=now();watchSource(now())');assert.deepEqual(checks,[1,2]);
console.log('PASS reader recovery requires a healthy transport and a progressing replacement');

// A rate is bounded by the intersection of display, codec and sender support.
// Validate all combinations, including an old receiver which knows only Hz.
const P=vm.runInNewContext(await script('pace')+'\nFramePriority');
const autoTarget={width:1920,height:1080,fps:240,priority:true};
const rates=[240,200,180,165,144,120,100,90,75,60,50,48,30,24];
for(const hz1080 of rates)for(const hz720 of rates)for(const rate1080 of [0,60,144,240])for(const rate720 of [0,90,165,240]){
  const p=new P(autoTarget,{hz1080,hz720,rate1080,rate720});
  const mode=p.mode(p.best());
  const a=Math.min(hz1080,rate1080||240),b=Math.min(hz720,rate720||240);
  assert.equal(mode.fps,Math.max(a,b));assert.equal(mode.height,a>=b?1080:720);
  assert.equal(mode.width,mode.height*16/9);
  if(mode.height===1080&&mode.fps>120)assert.equal(mode.codec,'avc1.640034');
  if(mode.height===720&&mode.fps>120)assert.equal(mode.codec,'avc1.640033');
}
const decline=new P(autoTarget);
for(const fps of rates)for(const height of [1080,720]){
  const top=decline.mode(decline.best());
  assert.equal(top.fps,fps);assert.equal(top.height,height);
  decline.reject(height,fps);
}
assert.equal(decline.best(),null);
for(const fps of [90,120,240]){
  const v=new Interactive({...autoTarget,priority:false,fps});
  assert.equal(v.mode(1).height,720);assert.equal(v.mode(1).fps,fps);
  const hd={...autoTarget,bitrate:34000000,fps};
  assert.equal(Pace.target(hd,1).maxFramerate,fps);
  assert.equal(Pace.target(hd,1).scaleResolutionDownBy,1.5);
  assert.equal(Pace.target(hd,2).maxFramerate,Math.min(120,fps));
  assert.equal(Pace.target(hd,3).maxFramerate,60);
}
console.log('PASS 3136 display / decoder combinations, ordered fallback on rejection and high-rate RTC');

function priority(caps={}){
  const p=new P(autoTarget,caps);
  p.applied(p.best(),0);
  let t=0;
  function next(args={}){
    t+=1000;
    const stats={framesDropped:0,decodeMs:10,hz:240,maxHz:240,fps:235,...args.stats};
    const m={sent:235,captured:238,age:10,recentMerge:3,reportId:t,showMs:33,ackMs:14,...args,stats};
    const result=p.sample(m,t);
    if(result!=null)p.applied(result,t);
    return p.mode(p.step);
  }
  return next;
}
const oldHz=priority();
for(let i=0;i<10;i++)assert.equal(oldHz({reportId:1,stats:{hz:60}}).fps,240);
for(let i=0;i<6;i++)assert.equal(oldHz({age:2700,stats:{hz:60}}).fps,240);
for(let i=0;i<3;i++)assert.equal(oldHz({stats:{hz:59.94}}).fps,240);
assert.equal(oldHz({stats:{hz:59.94}}).fps,60);
for(let i=0;i<4;i++)oldHz({stats:{hz:119.88}});
assert.equal(oldHz({stats:{hz:119.88}}).fps,120);
const max60=priority();
assert.equal(max60({stats:{hz:60,maxHz:60}}).fps,240);
assert.equal(max60({stats:{hz:60,maxHz:60}}).fps,60);
const busy=priority();
const load={sent:160,recentMerge:76};
for(const m of [{quiet:true}, {age:4000}, {captured:60,sent:60,recentMerge:0}, {backlog:true}])
  for(let i=0;i<12;i++)assert.equal(busy({...load,...m}).height,1080);
for(let i=0;i<2;i++)assert.equal(busy(load).height,1080);
const smaller=busy(load);
assert.equal(smaller.height,720);assert.equal(smaller.fps,240);
for(let i=0;i<50;i++)assert.equal(busy().height,720);
for(let i=0;i<4;i++)assert.equal(busy({sent:76,recentMerge:159}).fps,240);
assert.equal(busy({sent:76,recentMerge:159}).fps,200);
for(let i=0;i<29;i++)assert.equal(busy().fps,200);
assert.equal(busy().fps,240);
console.log('PASS report identity, 59.94/119.88 Hz, stable higher mode, quiet / stale windows and gradual fallback');
// Test the 240 fps burst allowance independently of the network. No extra
// work can be queued after a timeout or when only the capture counter moves.
run('setup({width:1280,height:720,fps:240,bitrate:17500000,hint:165,codec:"avc1.640033"});');
assert.equal(run('options().framerate'),165);
assert.equal(run('config.fps'),240);
run('lastStats=now();incoming={decodeMs:9};ackMs=22;showMs=36;sampleMerge=merged-12;');
const health=(source=236,output=180,fresh=true)=>run('tuneFastWindow('+source+','+output+','+fresh+',now());inputLimit()');
assert.equal(health(),5);assert.equal(health(),7);assert.equal(run('renderLimit'),10);
assert.equal(health(30,30),5);assert.equal(run('renderLimit'),8);
assert.equal(health(),5);assert.equal(health(),7);
run('ackMs=120');assert.equal(health(),5);
run('ackMs=12;showMs=25');assert.equal(health(),5);assert.equal(health(),6);
run('lastStats=now()-2400;');assert.equal(health(),5);assert.equal(run('renderLimit'),8);
run('lastStats=now();renderLimit=2;');health();assert.equal(health(),5);assert.equal(run('renderLimit'),2);
console.log('PASS high-rate hint, bounded headroom, slow/quiet/stale withdrawal, preserve decoder cap');

// 1.6 keeps the HD mode independent from 720p and allows a named trial
// above the advisory codec limit, still subject to display and rejection.
const locked={...autoTarget,hdOnly:true};
const caps16={rate1080:120,rate720:240,hz1080:240,hz720:240};
const standard=new P(locked,caps16);
const trial=new P({...locked,trial:true},caps16);
assert.equal(standard.best(),1080120);
assert.equal(trial.best(),1080240);
for(const fps of rates){
  assert.equal(trial.best(),1080000+fps);
  trial.reject(1080,fps);
}
assert.equal(trial.best(),null);
for(const hz1080 of rates)for(const rate1080 of [0,...rates]){
  const p=new P(locked,{...caps16,hz1080,rate1080});
  assert.equal(p.best(),1080000+Math.min(hz1080,rate1080||240));
  assert.equal(p.best(240,true),p.best());
  assert.equal(new P({...locked,trial:true},{...caps16,hz1080,rate1080}).best(),1080000+hz1080);
}
for(const level of [0,1,2,3])assert.equal(Pace.target({...locked,bitrate:34000000},level).scaleResolutionDownBy,1);
const busy16=new P(locked);
busy16.applied(busy16.best(),0);
function sample16(i,sent,age=0,codedH=1080){
  const m={sent,captured:239,age,recentMerge:240-sent,reportId:i,showMs:38,ackMs:23,codedH,
    stats:{height:codedH,hz:240,maxHz:240,fps:sent,decodeMs:9,framesDropped:0}};
  const next=busy16.sample(m,i*1000);
  if(next!=null)busy16.applied(next,i*1000);
  return busy16.step;
}
for(let i=1;i<=13;i++)assert.equal(sample16(i,184),1080240);
for(let i=14;i<=22;i++)assert.equal(sample16(i,120,3000),1080240);
for(let i=23;i<=26;i++)assert.equal(sample16(i,100,0,944),1080240);
assert.equal(sample16(27,100,0,944),1080200);
for(let i=28;i<57;i++)assert.equal(sample16(i,195),1080200);
assert.equal(sample16(57,197),1080240);
const {selectEncoder,explainSpeed}=vm.runInNewContext(await script('pace')+'\n({selectEncoder,explainSpeed})');
const gpu={engine:'gpu',hint:165},cpu={engine:'cpu',hint:240};
assert.equal(selectEncoder('auto',locked,gpu,cpu,12),cpu);
assert.equal(selectEncoder('auto',locked,gpu,cpu,4),gpu);
assert.equal(selectEncoder('auto',locked,{...gpu,hint:240},cpu,16).engine,'gpu');
assert.equal(selectEncoder('gpu',locked,gpu,cpu,16),gpu);
assert.equal(selectEncoder('cpu',locked,gpu,cpu,4),cpu);
assert.equal(selectEncoder('auto',locked,gpu,null,16),gpu);
assert.equal(selectEncoder('auto',{...locked,fps:120},gpu,cpu,12,true),cpu);
assert.equal(selectEncoder('auto',{...locked,fps:120},gpu,cpu,12,false),gpu);
assert.equal(selectEncoder('auto',{...locked,fps:120},gpu,cpu,4,true),gpu);
assert.equal(selectEncoder('gpu',{...locked,fps:120},gpu,cpu,16,true),gpu);
assert.equal(selectEncoder('auto',{...locked,fps:90},gpu,cpu,16,true),gpu);
const measure={sourceW:1920,sourceH:1080,captured:235,sent:233,age:0,enc:4,ackMs:12,transit:8,stats:{fps:232,hz:240}};
assert.match(explainSpeed({...locked,fps:120},measure,standard),/硬解上限为 120/);
assert.match(explainSpeed({width:3840,height:2160,fps:30},measure),/不能补回/);
assert.match(explainSpeed(locked,{...measure,captured:120,sent:120}),/采集约 120/);
assert.match(explainSpeed(locked,{...measure,sent:124,recentMerge:112,enc:37,ackMs:42}),/电脑编码/);
assert.match(explainSpeed(locked,{...measure,stats:{fps:115,skippedFps:120}}),/已解码/);
assert.match(explainSpeed(locked,{...measure,stats:{fps:115,decodeMs:60}}),/解码或显示/);
assert.match(explainSpeed(locked,{...measure,transit:60}),/接收回执/);
assert.equal(explainSpeed(locked,{...measure,age:3400}),"");
assert.equal(explainSpeed(locked,measure),"");
console.log('PASS 1080p only, optional trial, fallbacks, gradual recovery, CPU/GPU and stage diagnosis');

run('tagCopies=true;setup({width:1920,height:1080,fps:240,engine:"cpu",hint:240,bitrate:34500000,codec:"avc1.640034"});');
assert.equal(run('options().hardwareAcceleration'),'prefer-software');
assert.equal(run('options().framerate'),240);
for(const [fps,level] of [[90,51],[120,51],[144,52],[240,52]]){
  run('config.fps='+fps);
  const au=Uint8Array.of(0,0,0,1,103,100,0,42,1,2,0,0,1,104,1,0,0,1,101,2);
  const unchanged=au.slice();context.au=au;
  const header=run('parameters(au)');
  assert.equal(header[27],level);assert.equal(au[7],level);
  unchanged[7]=level;assert.deepEqual(au,unchanged);
  au[7]=62;run('parameters(au)');assert.equal(au[7],62);
}
for(const [rate,expected] of [[30,51],[60,52]]){
  context.uhd=Uint8Array.of(0,0,1,103,100,0,42,1,2,0,0,1,104,1,0,0,1,101,2);
  run('config.fps='+rate+';codedW=3840;codedH=2160;parameters(uhd)');
  assert.equal(context.uhd[6],expected);
}
run('config.fps=240;codedW=1920;codedH=1080;');
context.wide={displayWidth:1920,displayHeight:944,visibleRect:{width:1920,height:944}};
assert.equal(run('directSize(wide)[1]'),944);
assert.equal(run('directSize({...wide,rotation:90})'),null);
assert.equal(run('directSize({...wide,displayHeight:945})'),null);
run('matchSize(wide,now());hasInput=true;');
assert.equal(run('codedH'),944);
run('matchSize({...wide,displayHeight:1080},now()+40);');
assert.equal(run('codedH'),944);
run('matchSize({...wide,displayHeight:1080},now()+1500);');
assert.equal(run('codedH'),1080);
run('tagCopies=false;');
assert.equal(run('directSize(wide)'),null);
console.log('PASS aligned wide window, stable resizing, 1080p240 AVC level and fallback');
const History=vm.runInNewContext(await script('pace')+'\nStageHistory');
const recent=new History();
function record(id,values,time=id*1000,extra={}){
  const [captured,sent,inputFps,decodedFps,fps]=values;
  return recent.observe({width:1920,height:1080,fps:240},
    {reportId:id,captured,sent,stats:{inputFps,decodedFps,fps,width:1920,height:1080},
    age:100,sourceW:1920,sourceH:1080,codedW:1920,codedH:1080,engine:'cpu',...extra},time);
}
const full=[240,239,239,237,236];
for(const [row,message] of [
  [[120,120,120,120,120],/采集约 120/],
  [[240,120,120,120,120],/发送 120/],
  [[240,239,120,120,120],/接收 120/],
  [[240,239,239,120,120],/解码 120/],
  [[240,239,239,237,120],/提交 120/],
  [full,/^$/]
]){
  recent.reset();
  for(let j=1;j<=4;j++){
    assert.equal(record(j,j===1?full:row),null);
    assert.equal(record(j,full,j*1000+190),null); // same receiver report
  }
  assert.match(record(5,row).note,message);
  for(let j=6;j<=13;j++)record(j,row);
  assert.match(record(14,row).line,/最近 7 次中位数/);
  assert.equal(recent.samples.length,7);
  assert.equal(record(15,row,15000,{engine:'gpu'}),null);
  assert.equal(record(16,row,16000,{quiet:true}),null);
  assert.equal(record(17,row,17000,{age:3200}),null);
  assert.equal(record(18,row,18000,{stats:{fps:240}}),null);
  assert.equal(record(19,row,19000,{codedH:944}),null);
  assert.equal(recent.samples.length,0);
}
console.log('PASS actual 5-stage history, one outlier, duplicate/stale feedback and configuration changes');

run('setup({width:1920,height:1080,fps:240,bitrate:34500000,hint:240,engine:"cpu",codec:"avc1.640034"});');
run('lastStats=now();incoming={decodeMs:9};ackMs=26;showMs=42;sampleMerge=merged-30;encodeSum=22;encodeCount=1;wireSum=1;wireCount=1;');
assert.equal(health(240,175),4);
assert.equal(health(240,175),4);
run('sampleN=170;sampleShow=170*45;sampleBytes=0;bytes=12000000;tune()');
assert.equal(run('rateStep'),0);
assert.equal(run('tune();rateStep'),1);
assert.equal(run('for(let j=0;j<16;j++)tune();rateStep'),1);
run('wireSum=17');
assert.equal(health(240,175),5);
assert.equal(health(240,175),7);
assert.equal(run('for(let j=0;j<10;j++)tune();rateStep'),1);
assert.equal(run('bytes=5000000;for(let j=0;j<10;j++)tune();rateStep'),0);
assert.equal(health(240,175),7);
assert.equal(health(30,30),5);
run('wireSum=30;encodeSum=9;ackMs=40;showMs=62;');
assert.equal(health(240,174),5);
assert.equal(health(240,174),7);
run('incoming.decodeMs=55;');
assert.equal(health(240,174),5);
run('wireSum=55;incoming.decodeMs=9;');
assert.equal(health(240,174),5);
assert.equal(health(240,174),5);
console.log('PASS distinguish encoder time from delayed transport, bounded bitrate change and recovery');

function lateSample(overrides=''){
  run('lastStats=lastRead=lastProgress=lastInput=now();lastReset=lastReturn=0;resendConfig=false;'+
      'renderQueue.splice(0,renderQueue.length,...[900,850,780,700].map(n=>(now()-n)*1000));'+
      'flight.length=0;accepted=renderQueue.at(-1);shown=renderQueue[0]-1;'+overrides+';checkLateOutput(now());');
}
clock+=12000;
run('online=false;lateSince=lateResets=nextLateReset=0;');
for(const override of ['lastRead-=300','lastStats-=2500','lastInput-=1200',
    'flight.push((now()-220)*1000)','renderQueue.splice(0,2)','lastProgress-=700','lastReturn=now()']){
  lateSample(override);clock+=510;lateSample(override);
  assert.equal(run('lateResets'),0);
}
lateSample();clock+=290;lateSample();
assert.equal(run('lateResets'),0);
clock+=210;lateSample();
assert.equal(run('lateResets'),1);
assert(run('resendConfig'));
clock+=700;lateSample();clock+=600;lateSample();
assert.equal(run('lateResets'),1);
console.log('PASS late but progressing display recovers, excluding still pages and network pauses');

// High-rate screen sharing must distinguish video waiting for the network
// from video accepted quickly but still waiting for decoder output.
{
  const hd=(fps=240,engine='cpu')=>{
    run('setup({width:1920,height:1080,bitrate:34500000,fps:'+fps+',hint:'+fps+',engine:"'+engine+'",codec:"avc1.640034"});'+
      'resendConfig=false;flight.length=renderQueue.length=0;encodeCount=0;'+
      'sampleAudioSkipped=audioSkipped;cpuBound=false;online=false;');
  };
  function sample(sent,wire,ack,show,extra='',target=240){
    clock+=1000;
    run('lastReport=lastProgress=lastStats=now();lastReset=0;'+
      'sampleN='+sent+';sampleShow=sampleN*'+show+';showMs='+show+';ackMs='+ack+';'+
      'sampleIn=captured;captured+='+target+';sampleFrames=frames;frames+=sampleN;'+
      'sampleMerge=merged;merged+='+target+'-sampleN;wireCount=sampleN;wireSum=sampleN*'+wire+';'+
      'sampleBytes=bytes;bytes+=5000000;incoming={fps:sampleN,decodeMs:9};'+extra+
      ';tuneDisplay(now(),1);tune(1);sampleAudioSkipped=audioSkipped;');
    return run('rateStep');
  }
  hd();
  for(let i=0;i<5;i++)assert.equal(sample(120,28,32,66,'lastStats-=3100'),0);
  assert.equal(run('renderLimit'),8);
  assert.equal(sample(120,10,14,66),0);
  assert.equal(run('renderLimit'),8);
  assert.equal(sample(120,10,14,66),0);
  assert.equal(run('renderLimit'),7);
  sample(119,10,14,58);
  assert.equal(run('renderLimit'),7);
  sample(96,10,14,70);
  assert.equal(run('renderLimit'),8);
  hd();
  sample(120,10,14,66);sample(120,10,14,66);
  sample(185,10,14,36);
  assert.equal(run('renderLimit'),8);
  for(const engine of ['cpu','gpu']){
    hd(240,engine);
    for(let i=0;i<5;i++)assert.equal(sample(236,23,27,46),0);
  }
  hd();
  assert.equal(sample(80,42,50,88),2);
  assert.equal(sample(108,36,41,70),3);
  assert.equal(sample(120,31,35,60),3);
  assert.equal(sample(120,31,35,60),4);
  assert.equal(run('options().bitrate'),7935000);
  hd(200);
  assert.equal(run('rateStep'),4);
  assert.equal(run('options().bitrate'),7935000);
  for(let i=0;i<65;i++)sample(196,4,9,18,'',200);
  assert.equal(run('rateStep'),0);
  hd();
  assert.equal(sample(120,28,32,65,'audioSkipped++'),2);
  hd(200,'gpu');assert.equal(run('rateStep'),0);
  hd(240);
  assert.equal(sample(120,28,32,65),0);
  assert.equal(sample(120,28,32,65),1);
  hd(120);
  assert.equal(run('rateStep'),0);
  console.log('PASS decoder-limited queue trial and undo, stale feedback, congested audio, live rate changes and recovery');
}

// A proven high-rate path may try the next step sooner. A repeated report,
// a stale value or a decoder rejection is not evidence of spare capacity.
{
  function recovery(){
    const p=new P(locked);
    p.applied(1080180,0);
    const sample=(n,change={})=>{
      const fps=p.step%1000;
      const m={sent:fps,captured:fps,age:80,ackMs:14,enc:4,transit:10,showMs:30,recentMerge:0,
        reportId:n,stats:{height:1080,hz:240,maxHz:240,fps,decodedFps:fps,inputFps:fps,decodeMs:12,framesDropped:0},...change};
      const next=p.sample(m,n*1000);
      if(next!=null)p.applied(next,n*1000);
      return p.step;
    };
    return {p,sample};
  }
  const a=recovery();
  for(let j=1;j<12;j++)assert.equal(a.sample(j),1080180);
  assert.equal(a.sample(12),1080200);
  assert.equal(a.sample(13),1080200);
  for(let j=14;j<24;j++)assert.equal(a.sample(j),1080200);
  assert.equal(a.sample(24),1080240);
  for(let j=25;j<=29;j++)a.sample(j,{sent:102,recentMerge:138});
  assert.equal(a.p.step,1080200);
  for(let j=30;j<59;j++)assert.equal(a.sample(j),1080200);
  assert.equal(a.sample(59),1080240);
  for(const hold of [{reportId:2},{age:1700},{transit:25},{showMs:68},{ackMs:30},{enc:22},
    {stats:{height:1080,hz:240,fps:180,decodedFps:120,inputFps:180}},
    {stats:{height:1080,hz:240,fps:180}}]){
    const b=recovery();
    for(let j=1;j<=22;j++)assert.equal(b.sample(j,hold),1080180);
  }
  const c=recovery();
  c.p.reject(1080,200);
  for(let i=1;i<=65;i++)assert.equal(c.sample(i),1080180);
  console.log('PASS verified recovery at 180, 200 and 240 fps, rejection, duplicate feedback and slower retry after a failed promotion');
}

// Bursts of multiple 10 ms blocks do not imply a slow connection.
// Verify the age of the oldest unacknowledged packet, including wraparound.
{
  run('setup({width:1920,height:1080,fps:240,bitrate:34500000,hint:240,engine:"cpu"});');
  const reserve=(count,base,age)=>run('audioAck='+base+';audioSent=audioAck+'+count+
   ';audioQueuedAt[(audioAck+1)&7]=now()-'+age+';reserveAudio(now())');
  for(let base=0;base<20;base++){
    for(let count=0;count<=8;count++){
      assert.equal(reserve(count,base,15),false);
      assert.equal(reserve(count,base,34),count>=5&&count<8);
      assert.equal(reserve(count,base,150),false);
    }
  }
  run('config.fps=120');assert.equal(reserve(7,19,45),false);
  run('config.fps=240;config.height=720');assert.equal(reserve(7,19,45),false);
  console.log('PASS sound headroom depends on age, batch size, monotonic acknowledgements and wraparound');
}
