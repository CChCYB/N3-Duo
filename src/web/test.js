'use strict';
const bars=[...document.querySelectorAll('.path i')];
const meter=document.querySelector('#rate'),counter=document.querySelector('#counter');
let previous=0,n=0,total=0;
function update(time){
  if(!previous || time-previous>1700){previous=time;n=0;}
  const seconds=(time-previous)/1000;
  if(seconds>=1){
    meter.textContent=(n/seconds).toFixed(1);
    previous=time;n=0;
  }
  ++n;++total;
  counter.textContent=String(total).padStart(6,'0');
  for(let j=0;j<bars.length;j++){
    // Only the sampling interval changes. Every bar follows the same
    // triangle wave, even when the page is captured in a background tab.
    const fps=[30,60,0][j];
    const sample=fps?Math.floor(time*fps/1000)*1000/fps:time;
    const t=(sample/1350)%2;
    const x=95.35*(1-Math.abs(1-t));
    bars[j].style.transform='translate3d('+x+'%,0,0)';
  }
  requestAnimationFrame(update);
}
requestAnimationFrame(update);
let audio;
document.querySelector('#sound').onclick=async()=>{
  audio??=new AudioContext();
  await audio.resume();
  const gain=audio.createGain(),tone=audio.createOscillator(),time=audio.currentTime;
  tone.frequency.value=440;gain.gain.value=0;
  gain.gain.linearRampToValueAtTime(.06,time+.025);
  gain.gain.linearRampToValueAtTime(0,time+.4);
  tone.connect(gain);gain.connect(audio.destination);tone.start();tone.stop(time+.42);
};
