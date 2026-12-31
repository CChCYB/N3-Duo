// Compile the receiver GLSL and compare reconstructed frames with known
// translations. This measures image quality, not the projector's refresh rate.
import {createRequire} from 'node:module';
import {readFile} from 'node:fs/promises';
import assert from 'node:assert/strict';
const {chromium}=createRequire(import.meta.url)('playwright');
const source={};
for(const name of ['plane.vert','sample.frag','reduce.frag','axis.frag','winner.frag','estimate.frag','between.frag'])
  source[name]=await readFile(new URL('../android/motion/'+name,import.meta.url),'utf8');
const browser=await chromium.launch({
  ...(process.env.N3_TEST_CHROME?{executablePath:process.env.N3_TEST_CHROME}:{channel:'chrome'}),
  args:['--disable-background-networking','--disable-audio-output','--enable-unsafe-swiftshader','--use-angle=swiftshader']
});
try{
  const page=await browser.newPage();
  async function check(grid,w,h){
    const result=await page.evaluate(({shaders,grid,w,h})=>{
      const canvas=document.createElement('canvas');
      canvas.width=w;canvas.height=h;
      const gl=canvas.getContext('webgl',{preserveDrawingBuffer:true,antialias:false,alpha:false});
      if(!gl)throw Error('WebGL unavailable');
      const compile=(name,type)=>{
        const s=gl.createShader(type);
        gl.shaderSource(s,shaders[name]);gl.compileShader(s);
        if(!gl.getShaderParameter(s,gl.COMPILE_STATUS))throw Error(name+' '+gl.getShaderInfoLog(s));
        return s;
      };
      const buffer=gl.createBuffer();
      gl.bindBuffer(gl.ARRAY_BUFFER,buffer);
      gl.bufferData(gl.ARRAY_BUFFER,new Float32Array([-1,-1,1,-1,-1,1,1,1]),gl.STATIC_DRAW);
      const programs={};
      for(const name of ['sample','reduce','axis','winner','estimate','between']){
        const p=programs[name]=gl.createProgram();
        gl.attachShader(p,compile('plane.vert',gl.VERTEX_SHADER));
        gl.attachShader(p,compile(name+'.frag',gl.FRAGMENT_SHADER));gl.linkProgram(p);
        if(!gl.getProgramParameter(p,gl.LINK_STATUS))throw Error(gl.getProgramInfoLog(p));
      }
      function image(width,height){
        const t=gl.createTexture();gl.bindTexture(gl.TEXTURE_2D,t);
        gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MIN_FILTER,gl.LINEAR);
        gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MAG_FILTER,gl.LINEAR);
        gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_WRAP_S,gl.CLAMP_TO_EDGE);
        gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_WRAP_T,gl.CLAMP_TO_EDGE);
        gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA,width,height,0,gl.RGBA,gl.UNSIGNED_BYTE,null);
        const fb=gl.createFramebuffer();gl.bindFramebuffer(gl.FRAMEBUFFER,fb);
        gl.framebufferTexture2D(gl.FRAMEBUFFER,gl.COLOR_ATTACHMENT0,gl.TEXTURE_2D,t,0);
        return {width,height,t,fb};
      }
      const a=image(w,h),b=image(w,h),left=image(w/4,h/4),right=image(w/4,h/4);
      const scores=image(193,1),pan=image(1,1);
      const columns=Math.ceil(w/grid),lines=Math.ceil(h/grid);
      const fields=[image(columns,lines),image(columns,lines)],out=image(w,h);
      function draw(name,dest,inputs,uniforms={}){
        const p=programs[name];gl.useProgram(p);
        gl.bindFramebuffer(gl.FRAMEBUFFER,dest.fb);gl.viewport(0,0,dest.width,dest.height);
        const attr=gl.getAttribLocation(p,'position');
        gl.enableVertexAttribArray(attr);gl.vertexAttribPointer(attr,2,gl.FLOAT,false,0,0);
        gl.uniform2f(gl.getUniformLocation(p,'pixel'),1/w,1/h);
        let i=0;
        for(const [key,val] of Object.entries(inputs)){
          gl.activeTexture(gl.TEXTURE0+i);gl.bindTexture(gl.TEXTURE_2D,val.t);
          gl.uniform1i(gl.getUniformLocation(p,key),i++);
        }
        for(const [key,val] of Object.entries(uniforms))gl.uniform1f(gl.getUniformLocation(p,key),val);
        gl.drawArrays(gl.TRIANGLE_STRIP,0,4);
        const err=gl.getError();if(err)throw Error('GL error '+err+' at '+name);
      }
      function pattern(dx,dy,type){
        const data=new Uint8Array(w*h*4);
        for(let y=0,n=0;y<h;y++)for(let x=0;x<w;x++){
          const u=x-dx,v=y-dy;
          const shade=114+34*Math.cos(.073*u)+39*Math.sin(.065*v)+32*Math.cos(.051*(u-v))+28*Math.sin(.109*(u+v));
          const row=Math.floor((v+260)/26),col=Math.floor((u+160)/11);
          const ink=(v+260)%26<12 && (v+260)%26>1 && (u+165)%11<8 && (col+7)*row%7<4 && (u+210)%98<85;
          const shape=type==='tile'?(((u-140)**2+(v-130)**2<60*60)?222:25):
            type==='ui'?(ink?224:25):type==='text'?(((u+255)%85<67&&(v+182)%26<7&&(u+140)%14<9)?232:17):shade;
          const val=type==='black'?0:type==='white'?255:Math.min(255,Math.max(0,Math.round(shape)));
          data[n++]=val;data[n++]=val;data[n++]=val;data[n++]=255;
        }
        return data;
      }
      function load(dest,data){
        gl.bindTexture(gl.TEXTURE_2D,dest.t);
        gl.texSubImage2D(gl.TEXTURE_2D,0,0,0,w,h,gl.RGBA,gl.UNSIGNED_BYTE,data);
      }
      const rows=[];
      const cases=w===1920?[
        [0,7,'ui'],[0,-30,'ui'],[0,52,'ui'],[-27,0,'ui'],[26,13,'pan'],
        [10,6,'pan'],[0,-8,'pan'],[0,4,'text'],[0,0,'text'],[0,0,'cut']
      ]:[
        [0,5,'ui'],[0,7,'ui'],[0,-8,'ui'],[0,12,'ui'],
        [0,20,'ui'],[0,-30,'ui'],[0,40,'ui'],[0,52,'ui'],
        [0,65,'ui'],[0,-80,'ui'],[14,0,'ui'],[16,0,'tile'],
        [24,8,'tile'],[5,0,'pan'],[13,0,'pan'],[0,28,'pan'],
        [0,-37,'pan'],[10,6,'pan'],[-24,17,'pan'],[-7,-4,'pan'],
        [0,7,'text'],[0,40,'text'],[0,52,'text'],[0,16,'pan'],
        [32,0,'pan'],[0,-8,'pan'],[16,16,'pan'],[0,12,'text'],
        [0,0,'text'],[0,0,'cut'],[0,26,'text'],
        [36,0,'tile'],[40,0,'tile'],[0,48,'tile'],[0,-64,'tile'],[18,10,'tile'],
        [8,-16,'tile'],[16,-16,'tile'],[26,13,'pan'],[-22,-12,'pan'],[-8,3,'pan'],
        [18,0,'ui'],[-27,0,'ui'],[-7,0,'ui'],[0,-3,'ui'],[0,3,'ui'],
        [0,-13,'text'],[0,2,'text'],[0,4,'text']
      ];
      for(const [dx,dy,type] of cases){
        const cut=type==='cut';
        const old=pattern(0,0,cut?'black':type),current=pattern(dx,dy,cut?'white':type);
        load(a,old);load(b,current);
        draw('reduce',left,{source:a});draw('reduce',right,{source:b});
        draw('axis',scores,{older:a,newer:b});draw('winner',pan,{scores});
        const dp=new Uint8Array(4);gl.readPixels(0,0,1,1,gl.RGBA,gl.UNSIGNED_BYTE,dp);
        let index=0;
        for(const stridePx of grid===40?[16,8,4,2]:[16,8,4,2,1]){
          draw('estimate',fields[index],{older:left,newer:right,prior:fields[1-index],pan},{stridePx});
          index=1-index;
        }
        const vec=new Uint8Array(columns*lines*4);
        gl.readPixels(0,0,columns,lines,gl.RGBA,gl.UNSIGNED_BYTE,vec);
        let dxMean=0,dyMean=0;
        for(let i=0;i<vec.length;i+=4){dxMean+=vec[i]-128;dyMean+=vec[i+1]-128;}
        let diff=0,base=0,total=0;
        for(const phase of [0.25,0.5,0.75]){
          draw('between',out,{older:a,newer:b,flow:fields[1-index]},{phase});
          const rendered=new Uint8Array(w*h*4);
          gl.readPixels(0,0,w,h,gl.RGBA,gl.UNSIGNED_BYTE,rendered);
          // Two identical periodic inputs contain no evidence of displacement.
          const repeated=type==='text' && dy%26===0;
          const expected=cut?(phase<0.5?old:current):repeated?old:pattern(dx*phase,dy*phase,type);
          for(let y=40;y<h-40;y++)for(let x=40;x<w-40;x++){
            const i=(y*w+x)*4;
            diff+=Math.abs(rendered[i]-expected[i]);
            base+=Math.abs((phase<0.5?old[i]:current[i])-expected[i]);total++;
          }
        }
        rows.push({type,dx,dy,dom:[dp[0]-128,dp[1]-128,dp[2]],x:Math.round(dxMean*4/vec.length),y:Math.round(dyMean*4/vec.length),estimated:Math.round(diff/total*100)/100,nearest:Math.round(base/total*100)/100});
      }
      return rows;
    },{shaders:source,grid,w,h});
    for(const r of result){
      if(r.nearest===0)assert(r.estimated<0.1,'static image or cut was corrupted');
      else assert(r.estimated<r.nearest*.74,'motion reconstruction failed for '+JSON.stringify(r));
      if(r.type==='ui')assert.deepEqual(r.dom.slice(0,2),[r.dx,r.dy],'scroll vector for '+JSON.stringify(r));
    }
    console.log('PASS '+result.length+' GLSL samples, '+w+'x'+h+', '+grid+' px grid at 25%, 50%, 75%');
  }
  for(const grid of [24,40]){
    await check(grid,384,240);
    if(process.env.N3_FULL_HD==='1')await check(grid,1920,1080);
  }
}finally{await browser.close();}
