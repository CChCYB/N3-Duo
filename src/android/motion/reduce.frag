precision highp float;
uniform sampler2D source;
uniform vec2 pixel;
varying highp vec2 uv;
void main(){
    // Filter both directions before estimating motion so thin strokes
    // don't alternate between adjacent rows in the smaller image.
    vec2 d=pixel;
    vec2 e=vec2(d.x,-d.y);
    vec3 c=(texture2D(source,uv-d).rgb+texture2D(source,uv+d).rgb+
            texture2D(source,uv-e).rgb+texture2D(source,uv+e).rgb)*0.25;
    gl_FragColor=vec4(c,dot(c,vec3(0.25,0.625,0.125)));
}
