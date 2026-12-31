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
    vec2 x=vec2(pixel.x*9.0,0.0),y=vec2(0.0,pixel.y*9.0);
    vec4 middle=abs(texture2D(older,a)-texture2D(newer,b));
    float sum=2.0*middle.a+dot(middle.rgb,vec3(0.3333333));
    sum+=abs(texture2D(older,a+x).a-texture2D(newer,b+x).a);
    sum+=abs(texture2D(older,a-x).a-texture2D(newer,b-x).a);
    sum+=abs(texture2D(older,a+y).a-texture2D(newer,b+y).a);
    sum+=abs(texture2D(older,a-y).a-texture2D(newer,b-y).a);
    sum+=abs(texture2D(older,a+x+y).a-texture2D(newer,b+x+y).a);
    sum+=abs(texture2D(older,a-x-y).a-texture2D(newer,b-x-y).a);
    sum+=abs(texture2D(older,a+x-y).a-texture2D(newer,b+x-y).a);
    sum+=abs(texture2D(older,a-x+y).a-texture2D(newer,b-x+y).a);
    // Bias ambiguous or flat regions toward a short, stable displacement.
    return sum/11.0+dot(abs(v),vec2(0.00010));
}
void consider(inout vec3 best,vec2 v){
    float error=cost(v);
    if(error<best.z)best=vec3(v,error);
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
    if(dominant.b>0.77){
        vec2 global=floor(dominant.rg*255.0+0.5)-128.0;
        float match=cost(global);
        if(match<still*0.90+0.05){
            gl_FragColor=vec4(dominant.rg,1.0,0.0);
            return;
        }
    }
    vec3 best=vec3(0.0,0.0,still);
    if(stridePx>12.0){
        // Long axial searches handle scrolling, shorter diagonals handle pans.
        for(int i=1;i<=8;i++){
            float d=i<5?float(i)*4.0:float(i-3)*16.0;
            consider(best,vec2(0.0, d));consider(best,vec2(0.0,-d));
            consider(best,vec2( d,0.0));consider(best,vec2(-d,0.0));
        }
        for(int i=0;i<4;i++){
            vec2 v=vec2(i<2?-16.0:16.0,(i==0 || i==2)?-16.0:16.0);
            consider(best,v);
        }
    }else{
        vec2 center=floor(texture2D(prior,uv).rg*255.0+0.5)-128.0;
        consider(best,center);
        for(int i=-1;i<=1;i++){
            for(int j=-1;j<=1;j++){
                if(i!=0 || j!=0)consider(best,center+stridePx*vec2(float(i),float(j)));
            }
        }
    }
    float gain=clamp((still-best.z)/max(still,0.01),0.0,1.0);
    float confidence=smoothstep(0.1,0.55,gain)*(1.0-smoothstep(0.05,0.17,best.z));
    gl_FragColor=vec4((best.xy+128.0)/255.0,confidence,1.0);
}
