'use strict';
// H.264 Annex B + AAC-LC access units -> HLS media segment (ISO/IEC 13818-1).
// Stream and continuity counters persist across segment boundaries.
class TransportStream {
  constructor(audio) {
    this.audio=audio;this.count=new Uint8Array(8192);
  }
  crc(data) {
    let state=0xffffffff;
    for(const value of data) {
      state^=value<<24;
      for(let i=0;i<8;i++)state=(state<<1)^(state<0?0x04c11db7:0);
    }
    return [state>>>24,state>>>16&255,state>>>8&255,state&255];
  }
  start(pid,first,adapt) {
    if(this.at+188>this.output.length){
      const larger=new Uint8Array(this.output.length*2);larger.set(this.output);this.output=larger;
    }
    const p=this.output.subarray(this.at,this.at+188);this.at+=188;
    p.fill(255);
    p[0]=0x47;p[1]=(first?64:0)|(pid>>8);p[2]=pid;
    p[3]=(adapt?0x30:0x10)|(this.count[pid]++&15);
    return p;
  }
  table(pid,body) {
    const n=body.length+1;
    body[1]=0xb0|(n>>>8);body[2]=n&255;
    const packet=this.start(pid,true,false);packet.set([0,...body,...this.crc(body)],4);
  }
  program() {
    this.table(0,[0,0,0,0,1,0xc1,0,0,0,1,0xf0,0]);
    const streams=[0x1b,0xe1,0,0xf0,0];
    if(this.audio)streams.push(0x0f,0xe1,1,0xf0,0);
    this.table(4096,[2,0,0,0,1,0xc1,0,0,0xe1,0,0xf0,0,...streams]);
  }
  write(sample) {
    const v=sample.video,pts=(90000+sample.pts)%8589934592;
    // Raw AAC can start with a sync-like prefix. Accept a prefixed packet
    // only if its sample rate, channel layout and complete length also match.
    const a=sample.data;
    const adts=!v && !(a.length>=7 && a[0]===255 && (a[1]&0xf6)===0xf0 &&
      (a[2]&0xfd)===76 && (a[3]&0xc0)===128 &&
      (((a[3]&3)<<11)|(a[4]<<3)|(a[5]>>>5))===a.length);
    const len=sample.data.length+(v?6:adts?7:0);
    const payload=new Uint8Array(14+len);
    payload.set([0,0,1,v?224:192,v?0:(len+8)>>>8,v?0:(len+8)&255,
      0x80,0x80,5,0x21|((Math.floor(pts/1073741824)&7)<<1),pts>>>22,
      ((pts>>>15)&127)<<1|1,pts>>>7,((pts&127)<<1)|1]);
    let offset=14;
    if(v){payload.set([0,0,0,1,9,240],offset);offset+=6;}
    else if(adts){
      // MPEG-4 AAC LC, 48 kHz, stereo. A single raw_data_block.
      payload.set([255,241,76,128|(len>>>11),(len>>>3)&255,((len&7)<<5)|31,252],offset);offset+=7;
    }
    payload.set(sample.data,offset);
    for(let i=0;i<payload.length;){
      const first=i===0,clock=first&&v;
      const n=Math.min(clock?176:184,payload.length-i);
      const pad=184-n,packet=this.start(v?256:257,first,pad>0);
      if(pad>0)packet[4]=pad-1;
      if(pad>1)packet[5]=clock?(sample.key?0x50:0x10):0;
      if(clock){
        const pcr=(pts+8589934592-36000)%8589934592;
        packet.set([Math.floor(pcr/33554432),pcr>>>17,pcr>>>9,pcr>>>1,((pcr&1)<<7)|0x7e,0],6);
      }
      packet.set(payload.subarray(i,i+n),188-n);
      i+=n;
    }
  }
  segment(list) {
    const size=list.reduce((n,s)=>n+s.data.length,0);
    this.output=new Uint8Array(Math.ceil(size*1.06)+65536);this.at=0;
    let last=-Infinity;
    for(const sample of list){
      if(sample.pts-last>=9000){this.program();last=sample.pts;}
      this.write(sample);
    }
    const result=this.output.slice(0,this.at);
    this.output=null;
    return result;
  }
}
self.TransportStream=TransportStream;
