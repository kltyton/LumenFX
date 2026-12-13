#version 330
#moj_import <lumenfx:material_fog.glsl>

#moj_import <riverlight:niagara_frames.glsl>

float ridge(float x, float t) {
    return 0.32*sin(4.0*x+t)+0.18*cos(11.0*x-0.18*t)+0.080*sin(24.0*x+0.8*t)
         + 0.040*cos(50.0*x+t)+0.021*sin(112.0*x)+0.008*sin(246.0*x);
}

void main() {
    vec2 p=effectUV*2.0-1.0;
    vec2 q=p*vec2(1.57,-1.0);
    float t=EffectClock.x;
    vec2 moon=q-vec2(0,0.22);
    float r=length(moon);
    vec3 gold=vec3(1.0,0.56,0.15);
    vec3 jade=vec3(0.038,0.57,0.55);
    vec3 c=gold*(0.67*exp(-abs(r-0.50)*118.0)+0.10*exp(-3.0*r));
    float inner=length(moon+vec2(0.13,-0.07));
    float crescent=(1.0-smoothstep(0.49,0.50,r))*smoothstep(0.43,0.535,inner);
    c+=gold*crescent*(0.43+0.08*sin(q.y*194.0))*smoothstep(-0.15,0.23,q.y);
    for(int i=0;i<6;i++) {
        float h=float(i);
        float x=q.x+0.08*sin(t*0.37+h)+h*1.35;
        float y=0.016-0.089*h+(0.24+0.56*abs(q.x))*ridge(x,h*2.4+0.18*t);
        float delta=q.y-y;
        vec3 colour=mix(jade,gold,0.29+0.28*cos(2.0*q.x+0.65*h+t*0.4));
        c*=0.40+0.60*smoothstep(-0.03,0.0,delta);
        c+=colour*(0.97*exp(-abs(delta)*232.0)+0.30*exp(-abs(delta)*14.0)*step(delta,0.0));
        c+=colour*0.09*exp(-abs(delta)*8.0)*pow(0.5+0.5*cos(144.0*delta),5.0);
    }
    float k=0.5-0.5*cos(t*1.65);
    vec3 haze=play(turn(0.32*t)*p*0.74,k);
    c+=jade*1.15*haze.b+gold*haze.r;
    lightField(p,c);
}
