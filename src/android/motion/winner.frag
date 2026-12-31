precision highp float;
uniform sampler2D scores;
void main(){
    vec3 best=vec3(0.0,0.0,1.0);
    for(int i=0;i<193;i++){
        float delta=float(i)-96.0;
        vec2 cost=texture2D(scores,vec2((float(i)+0.5)/193.0,0.5)).rg+abs(delta)*0.0006;
        if(cost.x<best.z)best=vec3(delta,0.0,cost.x);
        if(cost.y<best.z)best=vec3(0.0,delta,cost.y);
    }
    gl_FragColor=vec4((best.xy+128.0)/255.0,1.0-best.z,1.0);
}
