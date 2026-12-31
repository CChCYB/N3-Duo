precision highp float;
uniform sampler2D source;
varying highp vec2 uv;
void main(){
    gl_FragColor=texture2D(source,uv);
}
