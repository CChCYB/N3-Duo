// Standalone browser regression. Only in-memory test patterns are captured.
// Node.js, Playwright and Chrome. No Windows sender or physical display required.
import {createRequire} from 'node:module';
import {readFile} from 'node:fs/promises';
import assert from 'node:assert/strict';
const {chromium}=createRequire(import.meta.url)('playwright');
const browser=await chromium.launch({
  ...(process.env.N3_TEST_CHROME?{executablePath:process.env.N3_TEST_CHROME}:{channel:'chrome'}),
  args:['--use-fake-device-for-media-stream','--disable-background-networking','--disable-audio-output','--autoplay-policy=no-user-gesture-required']
});
const page=await browser.newPage({viewport:{width:1080,height:720}});
const issues=[];
page.on('pageerror',e=>issues.push(e.message));
page.setDefaultTimeout(10000);
const base='http://127.0.0.1:31642/';
const web=new URL('../web/',import.meta.url);
await page.route('**/*',async route=>{
  const u=route.request().url(),path=u.slice(base.length)||'index.html';
  if(!u.startsWith(base)||!isWebAsset(path))return route.abort();
  const type={html:'text/html',js:'application/javascript',css:'text/css'}[path.split('.').at(-1)];
  return route.fulfill({contentType:type+'; charset=utf-8',body:await readFile(new URL(path,web))});
});
function isWebAsset(path){return /^[a-z]+\.(js|html|css)$/.test(path);}
await page.addInitScript(()=>{
  const state=window.fixture={streams:[],offers:0,requests:[],mock:{},videoCalls:0};
  navigator.sendBeacon=()=>true;
  navigator.mediaDevices.getDisplayMedia=async options=>{
    const {video,audio,systemAudio,windowAudio,monitorTypeSurfaces,surfaceSwitching}=options;
    state.requests.push({surface:video.displaySurface,audio:!!audio,systemAudio,windowAudio,monitorTypeSurfaces,surfaceSwitching});
    const {result=video.displaySurface,delay=false,silent=false,unexpectedAudio=false}=state.mock;
    if(result==='cancel')throw new DOMException('cancelled','NotAllowedError');
    const canvas=document.createElement('canvas'),g=canvas.getContext('2d');
    canvas.width=result==='window'?360:640;canvas.height=result==='window'?640:360;
    let count=0;
    const paint=()=>{
      g.fillStyle={browser:'red',window:'lime',monitor:'blue'}[result]||'black';
      g.fillRect(0,0,canvas.width,canvas.height);
      g.fillStyle='white';g.fillRect((count++%100)*3,10,5,5);
    };
    paint();
    const stream=canvas.captureStream(24),track=stream.getVideoTracks()[0];
    const timer=setInterval(()=>{if(track.readyState==='ended')clearInterval(timer);else paint();},45);
    const settings=track.getSettings.bind(track);
    state.streams.push(stream);
    track.surface=result;
    track.getSettings=()=>({...settings(),displaySurface:track.surface});
    if((audio&&!silent)||unexpectedAudio){
      const ctx=state.ctx??=new AudioContext();
      const tone=ctx.createOscillator(),target=ctx.createMediaStreamDestination();
      tone.connect(target);tone.start();stream.addTrack(target.stream.getAudioTracks()[0]);
    }
    if(delay)await new Promise(r=>state.resume=r);
    return stream;
  };
  async function connect(offer){
    state.offers++;
    const peer=state.peer=new RTCPeerConnection({iceServers:[]});
    const sink=state.sink=document.createElement('video');
    sink.muted=true;sink.autoplay=true;
    peer.ontrack=e=>{if(e.track.kind==='video')sink.srcObject=new MediaStream([e.track]);};
    peer.ondatachannel=e=>state.channel=e.channel;
    await peer.setRemoteDescription({type:'offer',sdp:offer});
    await peer.setLocalDescription(await peer.createAnswer());
    if(peer.iceGatheringState!=='complete')await new Promise(resolve=>{
      const timer=setTimeout(resolve,2500);
      peer.onicegatheringstatechange=()=>{if(peer.iceGatheringState==='complete'){clearTimeout(timer);resolve();}};
    });
    return {ok:true,sdp:peer.localDescription.sdp};
  }
  window.fetch=async(path,options)=>{
    if(path==='find'||path==='video-find')return Response.json({ip:'127.0.0.1',name:'JMGO-N3-TEST'});
    if(path==='pair')return Response.json(await connect(JSON.parse(options.body).sdp));
    if(path==='video-begin')state.videoCalls++;
    return Response.json({});
  };
});
const choose=async (scope,from='scope')=>page.locator('#'+from+' input[value="'+scope+'"]+span').click();
const mock=options=>page.evaluate(value=>{fixture.mock=value;},options);
const sound=async (on,id='sound')=>{
  if(on!==await page.isChecked('#'+id))await page.locator('#'+id+'+span').click();
};
const start=()=>page.click('#start');
const waitIdle=()=>page.waitForFunction(()=>!document.getElementById('start').hidden);
const lastReleased=()=>page.waitForFunction(()=>fixture.streams.at(-1).getTracks().every(t=>t.readyState==='ended'));
const waitPicture=async scope=>{
  await page.waitForFunction(kind=>{
    const v=fixture.sink;
    if(!v?.videoWidth||v.readyState<2)return false;
    const g=document.createElement('canvas').getContext('2d');
    g.drawImage(v,0,0,1,1);
    const rgb=g.getImageData(0,0,1,1).data;
    return rgb[['browser','window','monitor'].indexOf(kind)]>160;
  },scope);
  assert.equal(await page.isVisible('#screenInfo'),scope==='monitor');
  assert.equal(await page.isVisible('#preview'),scope!=='monitor');
  assert.equal(await page.inputValue('#code'),'');
};
async function change(surface,withSound,options={}){
  await mock(options);await page.click('#switchSource');await choose(surface,'nextScope');
  await sound(withSound,'nextSound');await page.click('#pickNext');
  if(!options.delay)await page.waitForFunction(()=>!document.getElementById('switchSource').disabled);
}
try{
  for(const path of ['','cinema.html']){
    await page.goto(base+path);
    if(!path){
      await page.waitForFunction(()=>document.getElementById('ip').value==='127.0.0.1');
      await page.fill('#code','12345678');
    }
    await page.waitForSelector('#start:enabled');
    assert.equal(await page.isChecked('#scope input[value=browser]'),true);
    assert.equal(await page.isChecked('#sound'),true);
    for(const scope of ['browser','window','monitor']){
      await choose(scope);
      assert.equal(await page.isChecked('#sound'),scope==='browser');
      await sound(true);
      await mock({result:scope==='monitor'?'window':'monitor'});
      await start();await waitIdle();await lastReleased();
      const req=await page.evaluate(()=>fixture.requests.at(-1));
      assert.equal(req.surface,scope);assert.equal(req.audio,true);
      assert.equal(req.systemAudio,scope==='monitor'?'include':'exclude');
      assert.equal(req.windowAudio,scope==='window'?'window':'exclude');
      assert.equal(req.monitorTypeSurfaces,scope==='monitor'?'include':'exclude');
      assert.equal(req.surfaceSwitching,scope==='browser'?'include':'exclude');
      assert.equal(await page.isVisible('#preview'),false);
      assert.match(await page.innerText('#message'),/共享范围不符/);
      if(!path)assert.equal((await page.inputValue('#code')).replaceAll(' ',''),'12345678');
    }
    assert.equal(await page.evaluate(()=>fixture.offers+fixture.videoCalls),0);
    await choose('browser');await choose('monitor');
    assert.equal(await page.isChecked('#sound'),false);
    if(path){
      await page.selectOption('#kind','sample');assert.equal(await page.isVisible('#scope'),false);
      await page.selectOption('#kind','live');assert.equal(await page.isVisible('#scope'),true);
    }
  }
  console.log('PASS default scope, audio controls, wrong source rejected before either transport');
  await page.goto(base);
  await page.waitForFunction(()=>document.getElementById('ip').value==='127.0.0.1');
  await page.fill('#code','12345678');await page.selectOption('#mode','720');
  await choose('window');await mock({unexpectedAudio:true});await start();
  await page.waitForSelector('#status.live');await waitPicture('window');
  assert.equal(await page.evaluate(()=>current.audioSender.track),null);
  await change('monitor',true,{result:'cancel'});await waitPicture('window');
  await change('browser',true,{result:'monitor'});await lastReleased();await waitPicture('window');
  assert.match(await page.innerText('#message'),/仍在投放原画面/);
  await change('browser',true);await waitPicture('browser');
  await page.waitForFunction(async()=>[...(await fixture.peer.getStats()).values()].some(r=>r.type==='inbound-rtp'&&r.kind==='audio'&&r.packetsReceived>1));
  await page.selectOption('#mode','1080');await page.waitForSelector('#switchSource:enabled');
  assert.equal(await page.inputValue('#mode'),'1080');
  // Reject one replacement after sound was detached. The original tracks must resume.
  await page.evaluate(()=>{
    const sender=current.sender,replace=sender.replaceTrack.bind(sender);
    sender.replaceTrack=async track=>{sender.replaceTrack=replace;throw Error('test rejection');};
  });
  await change('monitor',false);await lastReleased();await waitPicture('browser');
  assert.equal(await page.evaluate(()=>current.audioSender.track===current.input.audio),true);
  await change('monitor',false);await waitPicture('monitor');
  assert.equal(await page.evaluate(()=>current.audioSender.track),null);
  await change('window',true,{silent:true});await waitPicture('window');
  assert.match(await page.innerText('#audio'),/未共享声音/);
  await change('monitor',true);await waitPicture('monitor');
  assert.equal(await page.evaluate(()=>fixture.offers),1);
  assert.equal(await page.evaluate(()=>fixture.streams.slice(0,-1).every(s=>s.getTracks().every(t=>t.readyState==='ended'))),true);
  console.log('PASS WebRTC portrait / landscape, one pairing, audio on/off, rollback, quality change, hidden screen preview');
  await change('browser',true,{delay:true});
  await page.click('#stop');await page.evaluate(()=>fixture.resume());
  await lastReleased();await waitIdle();
  assert.equal(await page.evaluate(()=>fixture.streams.every(s=>s.getTracks().every(t=>t.readyState==='ended'))),true);
  await page.fill('#code','12345678');await mock({});await start();
  await page.waitForSelector('#status.live');
  await page.evaluate(()=>{current.input.track.surface='window';});
  await waitIdle();await lastReleased();
  await page.fill('#code','12345678');await mock({});await start();
  await page.waitForSelector('#status.live');
  await page.evaluate(()=>{current.input.track.stop();current.input.track.dispatchEvent(new Event('ended'));});
  await waitIdle();await lastReleased();
  assert.deepEqual(issues,[]);
  console.log('PASS late picker cleanup, monitoring surface type, no page errors');
} catch(e){
  console.error('Browser state',await page.locator('#message').textContent().catch(()=>''),issues);throw e;
} finally{await browser.close();}
