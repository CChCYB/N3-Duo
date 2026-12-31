precision highp float;
uniform sampler2D older;
uniform sampler2D newer;
uniform vec2 pixel;
varying highp vec2 uv;
float dist(vec3 a,vec3 b){return min(0.45,dot(abs(a-b),vec3(0.25,0.625,0.125)));}
void main(){
    // Test axial motion on a sparse, irregular grid. Pixel-centred samples
    // preserve thin strokes, including odd displacements.
    float shift=floor(uv.x*193.0)-96.0;
    vec2 score=vec2(0.0);
    vec2 total=vec2(0.0);
    for(int i=0;i<8;i++)for(int j=0;j<8;j++){
        vec2 offset=fract(vec2(float(i)*0.725+float(j)*0.37,float(j)*0.63+float(i)*0.71));
        vec2 f=(vec2(float(i),float(j))+0.15+offset*0.7)/8.0;
        vec2 p=(floor((0.09+0.82*f)/pixel)+0.5)*pixel;
        vec3 a=texture2D(older,p).rgb,b=texture2D(newer,p).rgb;
        float before=dist(a,b),weight=0.22+0.78*smoothstep(0.014,0.10,before);
        vec2 x=p+pixel*vec2(shift,0.0),y=p+pixel*vec2(0.0,shift);
        if(x.x>=0.0 && x.x<=1.0){
            score.x+=weight*dist(a,texture2D(newer,x).rgb);
            total.x+=before*weight;
        }
        if(y.y>=0.0 && y.y<=1.0){
            score.y+=weight*dist(a,texture2D(newer,y).rgb);
            total.y+=before*weight;
        }
    }
    vec2 error=mix(vec2(1.0),score/max(total,vec2(0.02)),step(vec2(1.0),total));
    gl_FragColor=vec4(error,0.0,1.0);
}
