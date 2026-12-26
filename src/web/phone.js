'use strict';
(()=>{
  const el=id=>document.getElementById(id);
  let timer,session=0,open=false;
  const dlg=el('phoneDialog');
  function clear(){
    clearInterval(timer);el('receiverSetup').hidden=false;el('phoneQR').hidden=true;el('phoneStart').hidden=false;el('phoneStop').hidden=true;
    el('phoneURL').textContent='';el('phoneHash').textContent='';el('phoneCanvas').width=1;
  }
  function close(){
    session++;clear();
    if(open){open=false;navigator.sendBeacon('phone-stop','{}');}
  }
  el('phoneOpen').onclick=()=>{el('phoneMsg').textContent='';dlg.showModal();};
  el('phoneClose').onclick=()=>dlg.close();
  dlg.addEventListener('close',close);
  el('phoneStop').onclick=()=>{close();el('phoneMsg').textContent='安装包分享已关闭。';};
  el('phoneStart').onclick=async()=>{
    const nonce=++session;
    const btn=el('phoneStart');
    btn.disabled=true;btn.textContent='正在准备安装包…';el('phoneMsg').textContent='';
    try{
      const reply=await fetch('phone-open',{method:'POST',body:'{}'});
      const info=await reply.json();
      if(!info.ok)throw Error(info.message);
      open=true;
      if(!dlg.open||nonce!==session){close();return;}
      const qr=qrcode(0,'M');qr.addData(info.url,'Byte');qr.make();
      const n=qr.getModuleCount(),canvas=el('phoneCanvas'),ctx=canvas.getContext('2d'),size=5;
      canvas.height=canvas.width=(n+8)*size;
      ctx.fillStyle='#fff';ctx.fillRect(0,0,canvas.width,canvas.height);
      ctx.fillStyle='#071a21';
      for(let row=0;row<n;row++)for(let col=0;col<n;col++)
        if(qr.isDark(row,col))ctx.fillRect((col+4)*size,(row+4)*size,size,size);
      el('phoneURL').textContent=info.url;el('phoneHash').textContent=info.hash;
      el('receiverSetup').hidden=true;el('phoneQR').hidden=false;btn.hidden=true;el('phoneStop').hidden=false;
      const until=Date.now()+300000;
      const update=()=>{
        const seconds=Math.ceil((until-Date.now())/1000);
        if(seconds<=0){close();el('phoneMsg').textContent='本次下载码已到期。';return;}
        el('phoneTime').textContent='有效时间  '+Math.floor(seconds/60)+':'+String(seconds%60).padStart(2,'0');
      };
      timer=setInterval(update,500);update();
    }catch(e){close();el('phoneMsg').textContent=e.message;}
    finally{btn.disabled=false;btn.textContent='生成 5 分钟下载码';}
  };
  window.addEventListener('pagehide',close);
})();
