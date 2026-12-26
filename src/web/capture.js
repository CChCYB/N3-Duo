'use strict';
// Both transports use the same explicit choice and the same browser permission check.
const CastSource=(()=>{
  const kinds={
    browser:{name:'标签页',sound:'标签页',title:'单个标签页',tip:'只投一个网页。找不到目标页面时，试试应用窗口。',live:'保留原标签页和控制窗，其他窗口可以继续使用。'},
    window:{name:'应用窗口',sound:'窗口',title:'应用窗口',tip:'可选其他浏览器或软件，切换窗口内的页面会同步。',live:'可在选定窗口内切页。请保持这个窗口展开。'},
    monitor:{name:'整个屏幕',sound:'系统',title:'整个屏幕',tip:'选中屏幕上的所有窗口、通知和新页面都会显示。',live:'屏幕上的通知也会显示。建议最小化控制窗。'}
  };
  const el=id=>document.getElementById(id);
  function controls(id,audioId,changed){
    const root=el(id),sound=el(audioId),label=sound.parentNode.querySelector('.soundLabel');
    const choices=root.querySelector('.choices'),hint=root.querySelector('p');
    const buttons=new Map();
    for(const [key,kind] of Object.entries(kinds)){
      const entry=document.createElement('label'),radio=document.createElement('input'),text=document.createElement('span');
      radio.type='radio';radio.name=id;radio.value=key;
      radio.setAttribute('aria-describedby',hint.id);
      text.textContent=kind.name;
      entry.append(radio,text);choices.append(entry);buttons.set(key,radio);
    }
    const read=()=>({surface:root.querySelector(':checked').value,sound:sound.checked});
    let tabSound=true;
    function set({surface,sound:enabled}){
      const kind=kinds[surface];
      buttons.get(surface).checked=true;
      root.dataset.surface=surface;
      sound.checked=enabled;
      if(surface==='browser')tabSound=enabled;
      hint.textContent=kind.tip;
      label.textContent='共享'+kind.sound+'声音'+(surface==='window'?'（若支持）':'');
      changed(kind,surface);
    }
    // A wider scope always needs a fresh audio opt-in, including after a cancelled picker.
    root.onchange=e=>set({surface:e.target.value,sound:e.target.value==='browser'&&tabSound});
    sound.onchange=()=>{if(read().surface==='browser')tabSound=sound.checked;};
    set({surface:'browser',sound:true});
    return {read,set};
  }
  function prompt({surface,sound}){
    return '在浏览器的「'+(surface==='window'?'窗口':kinds[surface].name)+'」中选择目标。'+(sound?'需要声音时请同时勾选音频。':'本次只共享画面。');
  }
  function valid(input){
    return input.track?.readyState==='live' && input.track.getSettings().displaySurface===input.surface;
  }
  function release(input){
    if(!input)return;
    clearInterval(input.guard);
    input.signal.removeEventListener('abort',input.dispose);
    input.stream.getTracks().forEach(t=>t.stop());
  }
  function constraints({width,height,fps}){
    return {cursor:{ideal:"always"},width:{ideal:width,max:width},height:{ideal:height,max:height},frameRate:{ideal:fps,max:fps}};
  }
  async function quality(track,config){
    const base=constraints(config);
    // A small floor catches the last change when a browser stops updating
    // immediately after a video is paused. Interactive mode drains a still
    // picture on demand without re-encoding it at the full target rate.
    const min=config.fallback?6:config.fps;
    try{await track.applyConstraints({...base,frameRate:{...base.frameRate,min}});}
    catch{await track.applyConstraints(base);}
  }
  async function request({surface,sound},config,signal){
    const kind=kinds[surface];
    if(!kind||!navigator.mediaDevices?.getDisplayMedia)throw Error('请使用支持画面共享的新版 Chrome 或 Edge。');
    const controller=window.CaptureController?new CaptureController():undefined;
    if(surface!=='monitor')controller?.setFocusBehavior?.('focus-capturing-application');
    const stream=await navigator.mediaDevices.getDisplayMedia({
      controller,video:{displaySurface:surface,...constraints(config)},
      audio:sound?{suppressLocalAudioPlayback:surface==='browser',echoCancellation:false,autoGainControl:false,noiseSuppression:false,channelCount:{ideal:2}}:false,
      selfBrowserSurface:'exclude',
      surfaceSwitching:surface==='browser'?'include':'exclude',
      monitorTypeSurfaces:surface==='monitor'?'include':'exclude',
      systemAudio:sound&&surface==='monitor'?'include':'exclude',
      windowAudio:sound&&surface==='window'?'window':'exclude'
    });
    const track=stream.getVideoTracks()[0],input={stream,track,signal,kind,surface,sound};
    input.dispose=()=>release(input);
    try{
      signal.throwIfAborted();
      signal.addEventListener('abort',input.dispose,{once:true});
      // displaySurface is a preference. Never forward a different type, even on browsers that ignore it.
      if(!valid(input))throw Error('共享范围不符，已释放所选画面。请在「'+kind.name+'」中选择目标，或先更改投屏范围。');
      input.audio=sound?stream.getAudioTracks().find(t=>t.readyState==='live'):undefined;
      for(const t of stream.getTracks()){
        if(t!==track&&t!==input.audio){t.stop();stream.removeTrack(t);}
      }
      track.contentHint='motion';
      await quality(track,config).catch(()=>{});
      signal.throwIfAborted();
      if(!valid(input))throw Error('画面已关闭或共享范围已改变，请重新选择。');
      return input;
    }catch(e){release(input);throw e;}
  }
  function watch(input,onStop){
    const check=()=>{
      if(!valid(input))onStop('已停止共享'+input.kind.name+'。');
    };
    input.track.addEventListener('ended',check,{once:true});
    input.guard=setInterval(check,1000);
    check();
  }
  function preview(input){
    const v=el('preview'),screen=input?.surface==='monitor';
    // A full-screen preview would capture itself recursively.
    v.pause();v.srcObject=null;v.hidden=true;
    el('screenInfo').hidden=!screen;
    el('empty').hidden=!!input;
    el('source').hidden=!input;
    if(!input)return;
    el('source').textContent=input.kind.name;
    if(screen)return;
    v.srcObject=input.stream;v.hidden=false;
    if(!document.hidden)v.play().catch(()=>{});
  }
  function audioStatus(input){
    if(!input.sound)return '已静音';
    return input.audio?.readyState==='live'?input.kind.sound+'声音':'未共享声音';
  }
  function liveText(input){
    const silent=input.sound&&input.audio?.readyState!=='live';
    if(silent)return input.surface==='window'?'没有收到窗口音频。可改用标签页，或选整个屏幕并共享系统声音。':'没有收到音频，请重新选择画面并勾选音频。';
    return input.kind.live;
  }
  function failure(e){
    if(e.name==='NotAllowedError'||e.name==='AbortError')return '已取消共享或未获授权。';
    if(e.name==='NotReadableError')return '无法读取该画面。请展开窗口，或尝试其他投屏范围。';
    return e.message;
  }
  return {controls,prompt,request,quality,watch,valid,preview,release,audioStatus,liveText,failure};
})();
