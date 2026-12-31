precision highp float;
uniform sampler2D source;
uniform vec2 pixel;
varying highp vec2 uv;
// A 4 x 4 box from four bilinear taps. Pack a column of features per
// texel so nine-point block matching only fetches three pairs of texels.
vec3 box(vec2 p){
    vec2 d=pixel,e=vec2(d.x,-d.y);
    return (texture2D(source,p-d).rgb+texture2D(source,p+d).rgb+
            texture2D(source,p-e).rgb+texture2D(source,p+e).rgb)*0.25;
}
float luma(vec3 c){return dot(c,vec3(0.25,0.625,0.125));}
void main(){
    vec2 y=vec2(0.0,8.0*pixel.y);
    vec3 c=box(uv);
    gl_FragColor=vec4(luma(box(uv-y)),luma(c),luma(box(uv+y)),dot(c,vec3(0.3333333)));
}
