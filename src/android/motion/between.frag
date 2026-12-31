precision highp float;
varying highp vec2 uv;
uniform sampler2D older;
uniform sampler2D newer;
uniform sampler2D flow;
uniform vec2 pixel;
uniform float phase;
void main(){
    vec3 field=texture2D(flow,uv).rgb;
    // Do not dissolve hard cuts or smear stationary interface text.
    if(field.b<0.20){
        gl_FragColor=phase<0.5?texture2D(older,uv):texture2D(newer,uv);
        return;
    }
    vec2 delta=(field.rg*255.0-128.0)*pixel;
    vec2 a=uv-phase*delta,b=uv+(1.0-phase)*delta;
    vec4 left=texture2D(older,a),right=texture2D(newer,b);
    vec3 error=abs(left.rgb-right.rgb);
    float blend=smoothstep(0.10,0.34,max(error.r,max(error.g,error.b)));
    // Prefer the closer endpoint across occlusions, never a double edge.
    float weight=mix(phase,step(0.5,phase),blend);
    if(any(lessThan(a,vec2(0.0))) || any(greaterThan(a,vec2(1.0))))weight=1.0;
    if(any(lessThan(b,vec2(0.0))) || any(greaterThan(b,vec2(1.0))))weight=0.0;
    gl_FragColor=vec4(mix(left.rgb,right.rgb,weight),1.0);
}
