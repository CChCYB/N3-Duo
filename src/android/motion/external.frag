#extension GL_OES_EGL_image_external : require
precision highp float;
uniform samplerExternalOES decoderImage;
uniform highp mat4 transform;
varying highp vec2 uv;
void main(){
    gl_FragColor=texture2D(decoderImage,(transform*vec4(uv,0.0,1.0)).xy);
}
