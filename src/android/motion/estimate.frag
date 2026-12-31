precision highp float;
varying highp vec2 uv;
uniform sampler2D older;
uniform sampler2D newer;
uniform sampler2D prior;
uniform sampler2D pan;
uniform vec2 pixel;
uniform float stridePx;

// Symmetric block matching. A vector points from the earlier image
// towards the later one, and is measured at the temporal midpoint.
float cost(vec2 v){
    vec2 shift=v*pixel*0.5;
    vec2 a=uv-shift,b=uv+shift;
    vec2 x=vec2(pixel.x*8.0,0.0);
    vec4 middle=abs(texture2D(older,a)-texture2D(newer,b));
    vec3 left=abs(texture2D(older,a-x)-texture2D(newer,b-x)).rgb;
    vec3 right=abs(texture2D(older,a+x)-texture2D(newer,b+x)).rgb;
    float sum=dot(middle.rgb+left+right,vec3(1.0))+middle.g+middle.a;
    // Bias ambiguous or flat regions toward a short, stable displacement.
    return sum/11.0+dot(abs(v),vec2(0.00010));
}
void main(){
    if(stridePx<12.0){
        vec4 existing=texture2D(prior,uv);
        if(existing.a<0.5){gl_FragColor=existing;return;}
    }
    float still=cost(vec2(0.0));
    if(still<=0.004){
        gl_FragColor=vec4(128.0/255.0,128.0/255.0,0.0,0.0);return;
    }
    vec3 dominant=texture2D(pan,vec2(0.5)).rgb;
    // A successful global match has already returned with alpha 0.
    // Its cost and the reference samples do not change during refinement.
    if(stridePx>12.0 && dominant.b>0.77){
        vec2 global=floor(dominant.rg*255.0+0.5)-128.0;
        float match=cost(global);
        if(match<still*0.90+0.05){
            gl_FragColor=vec4(dominant.rg,1.0,0.0);
            return;
        }
    }
    vec3 best=vec3(0.0,0.0,still);
    // Refine a 3 x 3 local neighbourhood. Long page scrolls are
    // resolved once per pair by the axial search above.
    vec2 center=stridePx>12.0?vec2(0.0):floor(texture2D(prior,uv).rg*255.0+0.5)-128.0;
    for(int i=0;i<9;i++){
        int index=i==0?4:(i<5?i-1:i);
        vec2 v=center+stridePx*(vec2(floor(float(index)/3.0),mod(float(index),3.0))-1.0);
        float error=cost(v);
        if(error<best.z)best=vec3(v,error);
    }
    float gain=clamp((still-best.z)/max(still,0.01),0.0,1.0);
    float confidence=smoothstep(0.1,0.55,gain)*(1.0-smoothstep(0.05,0.17,best.z));
    gl_FragColor=vec4((best.xy+128.0)/255.0,confidence,1.0);
}
