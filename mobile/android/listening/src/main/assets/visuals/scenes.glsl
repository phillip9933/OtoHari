// OtoHari • Live scenes. Shared source for Metal and OpenGL ES 3.
// Compile a single scene by prepending #define SCENE n (after #version on ES).
// Inputs 0: surface size, music clock, dt. 1: bass, mid, treble, level.
// 2: onset, spectralCenter, palette enabled, valid history. 3–4: frequency envelope.
// 5–7: gradient stops, 5.w: reduced motion. 8–9: held peak envelopes.
// Output and feedback are display-referred UNORM. Coordinates are y-up in
// short-axis radii. History is read from a different texture than the target.
#ifdef __METAL_VERSION__
#include <metal_stdlib>
using namespace metal;
#define vec2 float2
#define vec3 float3
#define vec4 float4
struct SceneRaster { float4 pos [[position]]; float2 uv; };
vertex SceneRaster sceneVertex(uint ix [[vertex_id]]) {
    SceneRaster v;
    v.uv = float2(ix == 1 ? 2.0 : 0.0, ix == 2 ? 2.0 : 0.0);
    v.pos = float4(v.uv * float2(2.0, -2.0) + float2(-1.0,1.0),0.0,1.0);
    return v;
}
fragment float4 scenePresent(SceneRaster vertexOut [[stage_in]], texture2d<float> image [[texture(0)]]) {
    constexpr sampler linearClamp(coord::normalized, address::clamp_to_edge, filter::linear);
    return image.sample(linearClamp, vertexOut.uv);
}
#define HISTORY(at) previousFrame.sample(smoothSample, (at)*vec2(1.0,-1.0)*pixelToUV+0.5).rgb
#define ANGLE(y,x) atan2(y,x)
#else
precision highp float;
precision highp int;
uniform highp sampler2D previousFrame;
uniform vec4 u[10];
out vec4 fragColor;
#define HISTORY(at) texture(previousFrame, (at)*pixelToUV+0.5).rgb
#define ANGLE(y,x) atan(y,x)
#endif

#define PI 3.14159265359
#define TAU 6.28318530718

float unit(float v) { return clamp(v,0.0,1.0); }
float sq(float a) { return a*a; }
float fall(float a, float b, float x) { return 1.0-smoothstep(a,b,x); }
vec2 spin(vec2 p, float a) {
    float c=cos(a), s=sin(a);
    return vec2(c*p.x-s*p.y,s*p.x+c*p.y);
}
vec2 wheel(float a) { return vec2(cos(a),sin(a)); }
float hash1(vec2 p) {
    vec3 v=fract(p.xyx*vec3(0.1031,0.1030,0.0973));
    v+=dot(v,v.yzx+33.33);
    return fract((v.x+v.y)*v.z);
}
vec2 hash2(vec2 p) {
    vec3 v=fract(p.xyx*vec3(0.1031,0.1030,0.0973));
    v+=dot(v,v.yzx+33.33);
    return fract((v.xx+v.yz)*v.zy);
}
float mist(vec2 p) {
    vec2 i=floor(p),f=fract(p);
    f=f*f*(3.0-2.0*f);
    return mix(mix(hash1(i),hash1(i+vec2(1,0)),f.x),
               mix(hash1(i+vec2(0,1)),hash1(i+1.0),f.x),f.y);
}
float clouds(vec2 p) {
    float sum=0.0;
    for(int k=0;k<4;k++) {
        sum+=mist(p)*exp2(-float(k)-1.0);
        p=vec2(1.6*p.x-1.24*p.y,1.24*p.x+1.6*p.y)+7.1;
    }
    return sum;
}
float stars(vec2 p, float pitch, float softness) {
    vec2 j=floor(p*pitch), q=fract(p*pitch)-0.5;
    vec2 n=hash2(j);
    q-=(n-0.5)*0.76;
    float r=length(q);
    return sq(sq(n.x))*(exp(-r*r/(softness*softness))+0.12*exp(-12.0*r));
}
float wrap(float x) { return fract(x/TAU+0.5)*TAU-PI; }
float polar(vec2 p) { return ANGLE(p.y,p.x+0.000001); }
float thin(float d, float w) { return 1.0/(1.0+sq(d/w)); }
float beam(float d, float w) {
    return thin(d,w)+0.25*thin(d,w*4.0)+0.08*thin(d,w*14.0);
}
vec3 prism(float h) {
    return 0.51+0.49*cos(TAU*(vec3(0.0,0.66,0.33)+h));
}
float band(float x,vec4 lo,vec4 hi) {
    float z=unit(x)*7.0;
    int i=int(z);
    int j=min(7,i+1);
    float a=(i<4 ? lo[i&3] : hi[i&3]);
    float b=(j<4 ? lo[j&3] : hi[j&3]);
    return mix(a,b,smoothstep(0.0,1.0,fract(z)));
}
#define SOUND(x) band(x,u[3],u[4])
// A harmonic trace whose partials follow separate frequency envelopes.
float traceLine(float x, float t, vec4 lo, vec4 hi) {
    return 0.36*lo.x*sin(x*4.0+t)+0.28*lo.z*sin(x*9.0-1.4*t)+0.24*hi.x*cos(x*15.0+1.8*t)
          +0.18*hi.y*cos(27.0*x-t)+0.14*hi.w*sin(45.0*x+2.0*t);
}

#if SCENE == 5
// Two intertwined chrome tubes on the surface of a torus.
float chrome(vec3 p,float clock, float bass) {
    vec2 q=spin(p.yz,.56+.23*sin(clock*.81));
    vec3 v=vec3(p.x,q.x,q.y);
    float a=polar(v.xy);
    vec2 c=vec2(length(v.xy)-0.545,v.z);
    float radius=.186+.06*bass;
    vec2 strand=wheel(1.5*a+clock*.62)*radius;
    return min(length(c-strand),length(c+strand))-(0.107+0.031*bass);
}
vec3 studio(vec3 rd, float t) {
    vec3 ray=vec3(spin(rd.xy,-0.4+0.22*sin(t*.29)),rd.z);
    float a=polar(ray.xz);
    vec3 col=mix(vec3(.004,.009,.018),vec3(.17,.21,.32),smoothstep(-.05,.8,ray.y));
    col+=vec3(.075,.006,.125)*thin(ray.y+.18,.039);
    col+=vec3(.35,.88,1.0)*beam(ray.y-.37,.046);
    col+=vec3(1.0,.21,.068)*beam(ray.y+.58,.052);
    float strip=abs(wrap(a*5.0+t*.64));
    col+=mix(vec3(.55,.11,.96),vec3(.08,.84,1.0),.5+.5*sin(a))*thin(strip,.3);
    col+=vec3(1.5,1.48,1.42)*fall(.12,.21,abs(wrap(a*3.0-.55)))*smoothstep(-.33,.05,ray.y);
    return col;
}
#endif

#define TRACE(x,tm) traceLine(x,tm,u[3],u[4])
#ifdef __METAL_VERSION__
fragment float4 sceneFragment(SceneRaster vertexOut [[stage_in]], constant float4 *u [[buffer(0)]],
                              texture2d<float> previousFrame [[texture(0)]]) {
    constexpr sampler smoothSample(coord::normalized, address::clamp_to_edge, filter::linear);
    vec2 uv=vec2(vertexOut.uv.x,1.0-vertexOut.uv.y);
#else
void main() {
    vec2 uv=gl_FragCoord.xy/u[0].xy;
#endif
    vec2 res=u[0].xy;
    float span=min(res.x,res.y);
    vec2 pixelToUV=0.5*span/res;
    vec2 p=(uv-0.5)/pixelToUV;
    float aa=2.0/span;
    float t=u[0].z, dt=clamp(u[0].w,0.001,0.08);
    float bass=unit(u[1].x), mid=unit(u[1].y), high=unit(u[1].z), level=unit(u[1].w);
    float pulse=unit(u[2].x), spectralCenter=unit(u[2].y);
    float memory=u[2].w*(1.0-u[5].w);
    float r=length(p), angle=polar(p);
    vec3 col=vec3(0.0);
    vec3 dark=vec3(0.006,0.008,0.023);
    float shade=1.0;
    // History is combined after color grading so a steady frame cannot pump to white.
    vec3 echo=vec3(0.0);
    float persist=0.0;

#if SCENE == 0
    // Silk Current • dye filaments advected through two counter-rotating vortices
    vec2 c=wheel(t*0.33)*vec2(0.42,0.24);
    vec2 q=spin(p,0.22*sin(t*0.3));
    vec2 a=q-c,b=q+c;
    vec2 wind=0.048*(vec2(-a.y,a.x)/(dot(a,a)+0.067)-vec2(-b.y,b.x)/(dot(b,b)+0.08));
    vec2 v=p+dt*(wind*3.0-vec2(0.24+0.15*bass,0.08*sin(t+3.0*p.x)));
    echo=HISTORY(v);
    persist=exp(-dt*(2.6+level));
    float s=t*0.41;
    q+=1.35*wind;
    for (int k=1;k<=4;k++) {
        float f=float(k);
        q+=0.34/f*vec2(sin(f*2.35*q.y+s*1.41+f),cos(f*2.21*q.x-s-0.6*f));
    }
    float filament=q.y+0.13*sin(2.3*q.x+s)+0.075*TRACE(q.x,t);
    float grad=mist(q*vec2(3.2,7.0)+s)*0.75+0.2*sin(q.x*2.0+s);
    float w=0.18+0.16*bass;
    float plane=filament+0.29*sin(q.x*1.86+s);
    col=dark+vec3(0.15,0.013,0.155)*thin(plane,w*2.1);
    for(int k=0;k<3;k++) {
        float j=float(k);
        float d=filament+(j-1.0)*w+0.13*sin(q.x*(3.0+j)+s+j*1.7);
        vec3 ink=mix(vec3(0.008,0.73,1.0),vec3(0.95,0.018,0.32),0.5+0.5*sin(q.x*2.3+j*2.0+s));
        if(k==2) ink=mix(ink,vec3(1.0,0.5,0.065),0.74);
        float fiber=abs(sin(52.0*d+4.0*grad+0.5*cos(d*47.0+s)));
        float field=thin(d,w*0.41);
        col+=ink*(0.18*thin(d,w)+field*(0.26+thin(fiber,0.085+aa*21.0)*(0.3+high)));
        col+=mix(ink,vec3(1.0),0.42)*beam(d,0.005+0.004*level)*(.46+0.85*SOUND(j*0.44));
    }
    col+=vec3(0.72,0.92,1.0)*stars(q,23.0,0.046)*thin(filament,0.49);

#elif SCENE == 1
    // Prism Palace • nested stained glass with glinting beveled seams
    vec2 q=p*(1.0+0.18*sin(t*0.33)-0.09*bass);
    col=vec3(0.022,0.006,0.048);
    for(int k=0;k<5;k++) {
        float f=float(k), d=length(q);
        float ang=abs(wrap(polar(q)*8.0))*0.125;
        q=d*wheel(ang);
        q.x-=0.57+0.048*cos(t*0.56+f*2.4);
        q=spin(q,0.57+0.49*sin(f+t*0.31)+mid*0.11)*1.58;
        float cut=abs(q.y+0.06*sin(3.8*q.x+t*0.34));
        float rim=abs(length(q)-0.37-0.03*high);
        vec3 gem=mix(vec3(0.015,0.47,1.0),vec3(1.0,0.095,0.4),0.5+0.5*cos(1.25*f+t*.23+2.3*q.x));
        gem=mix(gem,vec3(1.0,0.58,0.13),smoothstep(0.18,0.42,abs(q.y)));
        float w=0.004*exp2(f*0.47);
        float fade=fall(0.25,1.2,d)*(0.33+0.36*SOUND(f*0.25));
        col+=gem*fade*(0.29*thin(cut,0.16)+0.39*beam(rim,w)+beam(cut,w));
        col+=vec3(0.95,0.82,0.55)*fade*3.5*thin(cut,0.06)*thin(rim,0.026);
    }
    col+=vec3(1.0,0.6,0.19)*thin(r,0.048+0.026*pulse);

#elif SCENE == 2
    // Spiral Arm • oblique, differentially rotating galaxy and star-forming dust
    vec2 q=spin(p,0.39+0.18*cos(t*0.18));
    q.y*=1.93-0.23*mid;
    float d=length(q), w=polar(q)+2.55*log(0.23+d)-0.27*t;
    vec2 disc=spin(q,w-polar(q));
    float dust=clouds(disc*6.0+0.22*t);
    float lane=exp(-2.7*sq(sin(w+1.32*dust)));
    float neb=exp(-d*1.62)*(0.18+1.7*lane)*sq(1.42*dust);
    col=vec3(0.007,0.011,0.045)+vec3(0.066,0.021,0.15)*clouds(3.0*p);
    col+=vec3(0.54,0.7,1.0)*stars(p,37.0,0.039);
    col+=neb*mix(vec3(0.3,0.18,0.95),vec3(0.06,0.84,1.0),dust);
    col+=vec3(0.59,0.095,0.43)*thin(d-.55,.29)*dust;
    for(int k=0;k<4;k++) {
        float j=float(k);
        vec2 z=spin(q,0.034*j-.08*t/(0.5+j+d));
        float light=stars(z+0.17*j,16.0+7.0*j,0.096+0.033*high);
        vec3 tint=mix(vec3(0.46,0.75,1.0),vec3(1.0,0.64,0.32),0.5+0.5*cos(w*2.0+j));
        col+=tint*light*(0.5+4.0*lane+high)*fall(0.1,1.45,d);
    }
    col+=vec3(1.0,0.54,0.21)*thin(d,0.225)*(1.12+0.6*bass);
    col+=vec3(1.0,0.91,0.68)*(thin(d,0.079+0.021*pulse)*3.3+thin(q.y,.013)*thin(q.x,.44)*.53);

#elif SCENE == 3
    // Magnetic Bloom • long-exposure trails of a precessing toroidal field
    vec2 q=spin(p,t*.18);
    echo=HISTORY(spin(p*(1.0-dt*0.076),dt*0.18));
    persist=exp(-dt*2.2);
    col=dark+vec3(0.016,0.052,0.064)*thin(r-.42,.44);
    float a=polar(q);
    for(int k=0;k<14;k++) {
        float j=float(k)/14.0;
        float wind=a+j*PI+0.16*sin(t*.37+j*TAU);
        float path=0.48+0.22*sin(3.0*wind+t*0.66)+0.099*cos(2.0*a-6.283*j-t*0.3);
        path+=0.072*SOUND(j)+0.037*sin(a*7.0+t+j*3.0)*mid;
        float d=r-path;
        float node=0.5+0.5*cos(a*3.0-t*1.38+j*TAU);
        float brightness=0.026+0.32*node*node+1.6*pow(node,32.0);
        vec3 hue=mix(vec3(0.045,0.68,0.9),vec3(1.0,0.48,0.07),smoothstep(0.3,0.7,j));
        col+=hue*beam(d,0.0024+aa*0.38+0.002*high)*brightness;
        col+=vec3(1.0,0.89,0.66)*thin(d,0.016)*pow(node,120.0)*0.89;
    }
    col+=vec3(1.0,0.6,0.2)*thin(r,.045+.055*bass)+0.38*stars(q,18.0,.04);

#elif SCENE == 4
    // Tidal Echo • luminous breakers, frequency ridges and a mirrored moon
    vec2 q=p+vec2(0.0,-0.04);
    float horizon=-0.04;
    vec2 sun=vec2(0.24+0.15*sin(t*.27),.31);
    vec2 sky=q;
    if(q.y<horizon) {
        float z=horizon-q.y;
        float n=mist(vec2(q.x*7.0,41.0*sqrt(z)-t*.9));
        sky=vec2(q.x+.07*sin(11.0*q.x+3.0*n+sin(t)),horizon+z*0.65+(n-.5)*.29);
    }
    float d=length(sky-sun);
    col=mix(vec3(.051,.014,.19),vec3(.92,.19,.29),exp(-3.1*max(0.0,sky.y)));
    col+=vec3(.51,.16,.055)*thin(d,.36);
    col+=vec3(.85,.61,.23)*fall(.238,.241+aa,d);
    col+=stars(sky,19.0,.047)*smoothstep(.27,.73,sky.y);
    if(q.y<horizon) col*=.64;
    for(int k=0;k<9;k++) {
        float z=float(k)/8.0;
        float x=q.x/(.83+z*1.18);
        float h=0.04-0.84*z+0.10*sin(3.4*x+3.0*z+t*.78)+.14*TRACE(x+t*.08,t-4.1*z);
        h+=.071*sin(5.0*x-z*6.0-t*.45)+.15*bass*(1.0-z);
        float dist=q.y-h;
        vec3 tint=mix(vec3(.97,.25,.42),vec3(0.03,0.75,1.0),z);
        vec3 water=mix(vec3(.016,.015,.115),vec3(.002,.012,.04),z);
        float threads=thin(fract(24.0*dist+.5)-.5,.056);
        water+=tint*(.12+.22*threads)*exp(-9.0*abs(dist));
        col=mix(col,water,fall(-aa,aa,dist)*(.78-.36*thin(q.x-sun.x,.15)));
        col+=tint*beam(dist,0.002+aa*.43)*(.44+high*.61);
    }
    col+=vec3(.85,.55,.23)*thin(q.x-sun.x,.10)*fall(-.08,.04,q.y)*thin(sin(q.y*86.0+mist(q*15.0)+t),.33)*.48;

#elif SCENE == 5
    // Liquid Chrome • specular studio lighting on a real 3-D twisted link
    vec2 q=spin(p,.31*t);
    vec3 origin=vec3(0.0,0.0,2.5), ray=normalize(vec3(q,-2.6));
    float travel=1.48;
    float limit=max(.0012,aa*.25);
    float d=1.0;
    for(int k=0;k<36;k++) {
        d=chrome(origin+travel*ray,t,bass);
        if(d<limit || travel>3.7) break;
        travel+=d*.69;
    }
    col=vec3(.012,.013,.035)+vec3(.117,.047,.198)*thin(r-.56,.26);
    col+=vec3(.072,.19,.31)*thin(p.y+.67,.06)*thin(p.x,.62);
    if(d<limit) {
        vec3 pos=origin+travel*ray;
        vec2 e=vec2(limit*.33,0.0);
        vec3 grad=vec3(chrome(pos+e.xyy,t,bass)-d,chrome(pos+e.yxy,t,bass)-d,chrome(pos+e.yyx,t,bass)-d);
        vec3 normal=grad/max(length(grad),0.00001);
        vec3 reflected=reflect(ray,normal);
        float fresnel=sq(unit(1.0+dot(ray,normal)));
        col=studio(reflected,t)*(.78+.32*mid);
        col+=vec3(.36,.66,1.0)*fresnel*(.62+.47*pulse);
        col*=.67+.49*smoothstep(-.45,.45,pos.z);
        col+=vec3(1.0,.93,.82)*pow(unit(dot(reflected,normalize(vec3(-.4,.63,.71)))),58.0)*(1.7+high);
    }

#elif SCENE == 6
    // Abyssal Drift • a bell of translucent tissue and luminous tentacles
    vec2 q=p;
    q.x+=0.14*sin(q.y*2.2-t*.65);
    q.y-=0.26+.11*sin(t*.69);
    float contraction=.5+.5*sin(t*1.1+1.8*bass);
    q.x*=1.06+0.25*contraction-.13*bass;
    q.y*=1.12-.16*contraction;
    vec3 blue=vec3(.04,.83,1.0), violet=vec3(.68,.096,.88);
    col=vec3(.003,.012,.061)+vec3(.016,.18,.19)*thin(p.x+.25,.57)*smoothstep(-1.3,.86,p.y);
    col+=blue*stars(p+vec2(0.0,-t*.049),13.0,.061)*.54+violet*stars(p+vec2(0.0,-t*.096),7.0,.06)*.66;
    float trail=-q.y;
    if(trail>-.1) {
        for(int k=0;k<15;k++) {
            float f=float(k)/14.0;
            float flow=trail*(6.8+f*2.51)+t*1.57+f*4.0;
            float x=.93*(f-.5)*(.91-.37*trail)+(.084+.12*mid)*sin(flow)*trail;
            x+=.021*sin(3.0*flow+f*30.0)+.042*sin(trail*17.0-f*7.0+t);
            float flare=thin(sin(flow+f*24.0),.25);
            float width=0.0025+.0024*flare+.0023*high;
            float fade=fall(.37,1.03+.42*cos(f*15.0),trail)*smoothstep(-.1,.035,trail);
            col+=mix(blue,violet,.5+.48*cos(f*26.0))*beam(q.x-x,width)*fade*(.24+.57*flare);
        }
    }
    float x=q.x/.59, y=q.y/.48;
    float rim=length(vec2(x,max(y,0.0)))-1.0;
    float lip=q.y+.038*sin(17.0*x+t*1.5)+.015*sin(32.0*x);
    float edge=max(rim*.52,-lip);
    float meridian=x/sqrt(max(.022,1.0-y*y));
    float ridge=thin(sin(meridian*11.5+.24*sin(y*7.0+t)),.18);
    float core=thin(q.x,.19)*thin(q.y-.19,.22);
    col+=mix(blue,violet,.5+.48*sin(6.0*y+t*.62))*(.13+.36*ridge+.47*core+.35*thin(edge,.09))*fall(0.0,.007,edge);
    col+=blue*(.68+.5*bass)*beam(edge,.006)+vec3(1.0,.36,.88)*core*(.38+pulse);
    col+=vec3(.62,.96,1.0)*thin(rim,.058)*thin(sin(polar(vec2(x,y))*31.0+t),.34)*smoothstep(0.0,.1,y);
    echo=HISTORY(p+vec2(.035,-.07)*dt);
    persist=exp(-dt*6.0);

#elif SCENE == 7
    // Clockwork Iris • gilded, independently geared apertures
    float scale=.94+.06*sin(.75*t);
    float d=r/scale;
    col=dark+vec3(.33,.095,.013)*thin(d,.47);
    for(int k=0;k<7;k++) {
        float j=float(k);
        float rad=.143*exp(j*.327)+.018*bass;
        float a=angle+(.25+.095*j)*t*(k%2==0 ? 1.0:-1.0);
        float teeth=10.0+4.0*j;
        float stepA=wrap(teeth*a);
        float axis=d/rad-1.0;
        float rim=abs(axis)-.086;
        float blade=abs(wrap(stepA+axis*7.0));
        float cut=max(abs(axis)-.151, (blade-1.4)*.048);
        float sdf=min(rim,cut)*rad;
        float spec=.5+.5*cos(3.0*angle-.47*t+2.0*stepA+axis*19.0);
        vec3 gold=mix(vec3(.31,.099,.023),vec3(1.0,.78,.32),sq(spec));
        vec3 metalTint=mix(vec3(.008,.025,.043),gold,.35+.34*high);
        col=mix(col,metalTint,fall(-.004,.004,sdf));
        col+=gold*beam(sdf,.002+aa*.22)*(.76+SOUND(j/6.0)*.53);
        col+=vec3(.11,.75,.83)*thin(axis,.026)*fall(.5,.9,blade)*(.68+high);
    }
    col+=vec3(1.0,.44,.071)*thin(r,.055+.06*pulse)*1.39;
    col+=vec3(.26,.85,1.0)*beam(p.y,.0034)*thin(p.x,.21)*(.56+.6*mid);

#elif SCENE == 8
    // Molten Veins • rolling basalt, glowing fissures and rising sparks
    vec2 q=spin(p,-.54);
    vec2 flow=vec2(clouds(q*1.61+t*.129),clouds(q*1.94-vec2(.13,.19)*t))-.48;
    vec2 v=spin(flow,1.64)*(.9+.43*bass);
    vec2 warped=q*1.57+v;
    float f=clouds(warped*2.46+vec2(.03,-.263)*t);
    float vein=abs(f-.438-.045*cos(3.0*q.x+t*.4));
    float d=abs(sin(vein*14.0+flow.y*1.42));
    float lava=thin(vein,.064+.037*bass);
    float fracture=thin(d,.114+.12*mid);
    float crust=clouds(warped*12.0);
    col=dark+vec3(.072,.071,.093)*crust;
    col+=vec3(.71,.051,.004)*lava*(1.19-crust)+vec3(.75,.088,.021)*thin(d,.5)*lava;
    col+=vec3(1.0,.43,.03)*fracture*(.12+1.75*lava);
    col+=vec3(1.0,.77,.29)*sq(fracture)*sq(lava)*(1.24+high);
    col+=vec3(1.0,.42,.07)*stars(2.0*q+vec2(.08,-.33)*t,13.0,.058)*(.5+.79*pulse);
    echo=HISTORY(p+(v*.34-vec2(.0,.14))*dt);
    persist=exp(-dt*5.2);

#elif SCENE == 9
    // Solar Storm • granulation and luminous prominences against an occulted disc
    float radius=.406+bass*.092;
    vec2 dir=p/max(.001,r);
    float gap=r-radius;
    vec2 swirl=spin(dir,0.23*t+2.2*gap);
    float jet=clouds(4.6*swirl+vec2(.53,.1)*t);
    float fine=clouds(13.6*swirl+jet*3.4-vec2(t*.31,gap*8.0));
    float corona=mist(dir*38.0+fine*1.35-.35*t);
    float reach=.06+.21*sq(jet)+.16*sq(fine)+.105*high;
    float intensity=exp(-max(gap,0.0)/reach*2.6);
    float gleam=thin(wrap(angle-1.75+.31*t),.16);
    vec3 gas=mix(vec3(1.0,.19,.024),vec3(1.0,.83,.35),fine);
    col=vec3(.021,.006,.038)+stars(p,26.0,.056)*vec3(.74,.63,.8);
    col+=vec3(.54,.051,.024)*thin(gap,.37)*(.34+jet);
    col+=gas*intensity*(.23+2.32*sq(corona)+sq(fine)*1.95+gleam);
    col+=gas*thin(gap-.088-.135*jet,.013+.013*high)*sq(fine)*1.34;
    col+=vec3(1.0,.71,.41)*thin(gap,.028)*1.19;
    col=mix(vec3(.009,.004,.018)+vec3(.15,.021,.021)*thin(gap,.031),col,smoothstep(-aa,aa,gap));
    col+=vec3(1.0,.92,.65)*beam(gap,.004)*(.63+2.0*gleam);
    vec2 spark=p-wheel(1.75-.31*t)*radius;
    col+=vec3(1.0,.75,.46)*thin(spark.y,.0037)*thin(spark.x,.34)*(.54+pulse);
    col+=vec3(1.0,.77,.37)*thin(length(spark),.057)*(1.47+pulse);
    echo=HISTORY(p*(1.0-.37*dt));
    persist=exp(-dt*5.5)*smoothstep(-.001,.055,gap);

#elif SCENE == 10
    // Glass Garden • iridescent bubbles with refracted skylight, thin film and soft focus
    vec2 q=p+wheel(.27*t)*.18;
    col=mix(vec3(.023,.017,.12),vec3(.023,.35,.44),unit(q.y*.68+.32));
    col+=vec3(.51,.04,.31)*thin(length(q+vec2(.5,.44)),.69);
    for(int k=0;k<19;k++) {
        float j=float(k);
        vec2 seed=hash2(vec2(j,23.4));
        vec2 locus=(seed-.5)*vec2(2.43,2.65);
        float rad=.065+.162*seed.x+.025*bass;
        if(k>14) {
            float phi=(j-15.0)*1.91;
            locus=wheel(phi+t*.138)*(.51+.17*sin(phi+t*.64));
            rad=.192+.13*seed.x+.058*SOUND(fract(j*.3));
        }
        vec2 z=(p-locus-.115*wheel(seed.y*4.0+t*(.39+.09*seed.x)))/rad;
        float d=length(z);
        if(k<10) {
            col+=mix(vec3(.035,.39,.45),vec3(.51,.13,.39),seed.y)*(.36*fall(.56,1.28,d)+.15*thin(d-.91,.17));
        } else if(d<1.15) {
            float depth=sqrt(max(0.0,1.0-d*d));
            vec3 n=vec3(z,depth);
            vec3 refl=reflect(vec3(0.0,0.0,-1.0),n);
            float a=polar(z);
            vec3 film=prism(.38*t*.21+1.36*depth+.21*sin(2.0*a+t*.26)+seed.y+.11*mid);
            vec3 glass=mix(col*.51,vec3(.022,.035,.139),.22);
            glass+=film*(.12+.65*sq(1.0-depth));
            glass+=mix(vec3(.016,.48,.85),vec3(.91,.24,.69),seed.x)*thin(d-.68,.18)*unit(-z.y);
            float strip=dot(refl,normalize(vec3(.59,.8,.0)));
            glass+=vec3(.58,.92,1.0)*thin(strip-.73,.068)*unit(1.0-z.x)*1.6;
            glass+=vec3(.99,.96,1.0)*pow(unit(dot(n,normalize(vec3(-.36,.68,.67)))),62.0)*2.02;
            col=mix(col,glass,fall(1.0-aa/rad,1.0,d));
            col+=(.52*film+.26)*beam(d-.978,.012)*(.66+high);
        }
    }
    col+=vec3(.88,.96,1.0)*stars(q,19.0,.033)*.75;

#elif SCENE == 11
    // Midnight Drive • a rolling neon causeway with reactive towers and an afterglow
    vec2 q=vec2(p.x,p.y-.045);
    float z=1.0/max(.024,-q.y);
    float bend=.105*sin(t*.47+min(6.0,z)*.61);
    vec2 sky=q;
    if(q.y<0.0) sky.y=-q.y*.45;
    float d=length(sky-vec2(0.0,.18));
    col=mix(vec3(.042,.009,.137),vec3(.91,.09,.414),exp(-3.49*sky.y));
    col+=vec3(.86,.16,.032)*thin(d,.31);
    float scan=fract(sky.y*19.0-.27*t);
    float sun=fall(.287,.287+aa,d)*smoothstep(.0,.05,scan-.5*fall(0.0,.37,sky.y));
    col+=vec3(.99,.41+sky.y,.051)*sun;
    col+=stars(sky,25.0,.047)*smoothstep(.25,.76,sky.y);
    for(int k=0;k<3;k++) {
        float j=float(k);
        float rx=abs(q.x+.041*sin(j+t*.3));
        float a=rx*(20.0-4.7*j)+2.73*j;
        float seed=hash1(vec2(floor(a),j+step(0.0,q.x)));
        float h=(.046+(.57+.36*mid)*seed*rx+.115*SOUND(fract(seed+j*.31)))*(.96-.18*j);
        float dw=abs(fract(a)-.5);
        float dy=sky.y-h;
        if(dy<0.0 && dw<.456 && rx>.15+j*.069) {
            vec3 tower=mix(vec3(.081,.027,.18),vec3(.014,.011,.065),j*.48);
            float window=step(.41,fract(a*4.0))*step(.47,fract(sky.y*43.0));
            float grid=hash1(vec2(floor(a*4.0),floor(sky.y*43.0)));
            tower+=vec3(.14,.62,.94)*window*step(.79,grid)*(.43+high);
            tower+=vec3(.85,.033,.61)*thin(dw-.42,.033)*.55;
            col=tower+vec3(.85,.13,.61)*thin(dy,.0036)*seed;
        }
    }
    if(q.y<0.0) {
        float x=(q.x-bend*.47)*z;
        float gz=fract(z*1.67-1.62*t);
        float path=fract(.79*x+.5)-.5;
        vec3 asphalt=vec3(.013,.008,.051)+col*0.27;
        asphalt+=vec3(.02,.47,1.0)*(thin(gz-.5,.041)+thin(path,.027))*fall(3.0,9.0,z);
        float lane=abs(q.x-bend*.47)+.91*q.y;
        col=mix(asphalt,vec3(.045,.008,.087)+col*.19,fall(-aa,aa,lane));
        col+=vec3(.93,.034,.61)*beam(lane,.006+.006*bass);
        col+=vec3(.064,.82,1.0)*beam(lane-.19*q.y,.004)*.84;
        col+=vec3(.84,.56,1.0)*thin(x,.019)*smoothstep(.55,.69,gz)*.91;
    }
    col+=vec3(1.0,.19,.37)*thin(q.y,.028)*(.36+level);

#elif SCENE == 12
    // Butterfly Effect • mirrored fluid wings and iridescent cells
    vec2 q=vec2(abs(p.x),p.y);
    vec2 w=q;
    w.x*=1.06+.17*sin(t*.84)-.08*bass;
    float a=polar(w);
    float reach=.56+.24*sin(a*3.0+.14)+.18*cos(4.0*a-.69)+.073*bass;
    float rr=length(w);
    float wing=rr-reach;
    float warp=sin(12.0*rr+t*.72+3.4*a)*.052;
    float f=clouds(w*4.4+vec2(t*.14,-.36*t));
    float veins=abs(sin(11.0*(a+warp)+f*1.61+.28*t));
    float cells=abs(sin(rr*26.0+veins*1.53+2.9*f-t*.41));
    vec3 hue=prism(.54+.33*rr+.16*a+.12*f+.032*t);
    vec3 wingLight=mix(vec3(.095,.48,1.0),hue,.86);
    col=dark+vec3(.08,.018,.103)*thin(wing,.26);
    col+=wingLight*fall(.0,.12,wing)*(.08+.28*thin(veins,.28)+.65*thin(cells,.11)*f);
    col+=wingLight*beam(wing,.012+aa)*(.68+.33*mid);
    col+=vec3(.64,.91,1.0)*thin(veins,.09)*thin(cells,.29)*(.57+high)*fall(.0,.086,wing);
    col+=vec3(1.0,.62,.18)*thin(wing+.079,.023)*thin(veins,.41)*1.27;
    col+=vec3(1.0,.66,.32)*beam(q.x,.008)*thin(q.y,.32);
    col+=stars(p+vec2(.0,-.031*t),16.0,.053)*.53;
    vec2 wind=vec2(.31*sin(5.0*w.y+t),.34*cos(6.0*w.x-t*.84));
    echo=HISTORY((q-dt*wind)*(1.0-.19*dt));
    persist=exp(-dt*2.94);

#elif SCENE == 13
    // Polar Lights • folded atmosphere curtains and layered alpine silhouettes
    vec2 q=p;
    float lake=-.43;
    if(q.y<lake) {
        q.y=2.0*lake-q.y+.049*sin(q.x*12.0+t)*sin(q.y*88.0-t);
    }
    col=mix(vec3(.002,.018,.086),vec3(.16,.29,.49),fall(-.36,.83,q.y));
    col+=stars(q,30.0,.044)*(.69+.6*high);
    for(int k=0;k<8;k++) {
        float j=float(k)*.075;
        float x=q.x+sin(t*.39+j*3.0)*.31;
        float curtain=q.y-.12-.4*j-.22*cos(3.3*x+t*.31+j*1.97)-.12*sin(6.0*x-t*.41+j*5.0);
        float dust=mist(vec2(58.0*(x-.24*curtain),t*.66+2.0*j));
        float ray=fall(.0,.68,curtain)*smoothstep(-.21,.0,curtain);
        vec3 tint=mix(vec3(.036,.94,.67),vec3(.36,.086,.75),smoothstep(.04,.46,curtain+j*.36));
        col+=tint*ray*(.085+.23*sq(dust)+.13*mid)*(.46+.5*cos(2.0*x+t*.34));
        col+=vec3(.11,.79,.76)*thin(curtain,.026)*(.063+.12*bass);
    }
    for(int k=0;k<4;k++) {
        float j=float(k);
        float x=q.x*.93+.053*t/(1.0+j)+13.0*j;
        float face=clouds(vec2(x*4.4,2.0));
        float y=q.y+.39+.097*j-.33*face-.196*abs(q.x)-.071*SOUND(fract(x*.21));
        if(y<0.0) {
            float snow=thin(y,.026)*sq(mist(14.0*q+.11*face))*1.17;
            col=mix(vec3(.052,.119,.221),vec3(.004,.006,.018),j*.34);
            col+=vec3(.43,.68,.83)*snow*fall(.0,2.8,j);
        }
    }
    if(p.y<lake) {
        float waves=mist(vec2(p.x*7.0,p.y*112.0-t*.45));
        col*=.49+.29*waves;
        col+=vec3(.12,.65,.79)*sq(waves)*(.12+high*.16);
    }

#elif SCENE == 14
    // Lotus Temple • rotating layers of enamel, filigree and petal veins
    col=vec3(.008,.012,.032)+vec3(.016,.27,.23)*thin(r-.86,.32);
    float cycle=t*.16;
    for(int k=0;k<9;k++) {
        float j=float(k), z=1.0-j*.1;
        float n=6.0+2.0*floor(z*6.0);
        float w=angle+cycle*(k%2==0 ? .65:-.38)+j*.53;
        float arc=wrap(w*n);
        float factor=1.0+.068*sin(t*1.32-j*.87)+.09*bass;
        float petal=z*(.968+.13*cos(arc))*factor;
        float d=r-petal;
        float heart=fall(-aa,aa,d);
        float ridge=thin(arc,.097);
        float silk=thin(sin(arc*4.1+3.0*cos(d*13.0)),.2);
        vec3 hue=mix(vec3(.022,.76,.61),vec3(.81,.038,.47),.5+.5*cos(j*.7+t*.36));
        vec3 body=mix(vec3(.011,.014,.078),hue,.24+.50*thin(d,.078)+.17*ridge+.063*silk);
        body*=.68+.32*cos(arc*.9);
        col=mix(col,body,heart);
        vec3 gilding=vec3(1.0,.65,.23);
        col+=gilding*beam(d,.002+.42*aa)*(.81+.17*high);
        col+=vec3(.86,.84,.52)*thin(arc,.16)*thin(d+.038,.012)*1.62;
    }
    col+=vec3(.94,.57,.23)*thin(r,.123+.051*pulse);
    col+=vec3(1.0,.88,.59)*thin(r,.048);

#elif SCENE == 15
    // Peak Parade • stepped LEDs with independent peak hold and glass reflection
    vec2 q=uv*2.0-1.0;
    float x=(uv.x-.044)/.912;
    float y=(q.y+.61)/1.37;
    float cells=32.0;
    float pos=(floor(x*cells)+.5)/cells;
    float gain=.81+.12*cos(41.0*pos)+.06*sin(68.0*pos);
    float amp=unit((.08+SOUND(pos)*1.28)*gain);
    float peak=unit((.08+band(pos,u[8],u[9])*1.28)*gain);
    float led=fract(x*cells);
    float row=floor(abs(y)*26.0);
    float edge=step(.072,led)*step(led,.928)*step(.15,fract(abs(y)*26.0));
    float visible=step(0.0,x)*step(x,1.0)*step(abs(y),1.0);
    vec3 hue=mix(vec3(.034,.99,.19),vec3(.85,.99,.074),smoothstep(.14,.63,abs(y)));
    hue=mix(hue,vec3(1.0,.072,.023),smoothstep(.56,.86,abs(y)));
    float lit=step(row+.37,amp*26.0);
    float cap=step(abs(row-min(25.0,floor(peak*26.0)+1.0)),.34);
    vec3 display=hue*lit*(.18+.76*edge);
    display+=vec3(.86,.96,.92)*cap*edge;
    display+=vec3(.027,.049,.065)*edge;
    display*=y<0.0 ? .29*fall(.0,.27,-y):1.0;
    col=dark+display*visible+vec3(.058,.103,.146)*thin(y,.019);
    col+=vec3(.078,.11,.115)*thin(abs(q.x)-.958,.003)*fall(.76,.79,abs(q.y));

#elif SCENE == 16
    // Vector Scope • phase-locked, quadrature CRT traces with phosphor persistence
    vec2 q=p*vec2(1.03,1.26);
    vec2 grid=abs(fract(q*4.0+.5)-.5);
    col=vec3(.003,.022,.023)+vec3(.035,.091,.077)*fall(.0,.016,min(grid.x,grid.y));
    col+=vec3(.056,.13,.103)*thin(min(abs(q.x),abs(q.y)),aa*.56);
    q=spin(q,.3*sin(t*.32));
    float x=q.x/(.69+.27*bass);
    float y=q.y/(.61+.33*mid);
    float phase=t*.86+1.23*spectralCenter;
    float a=asin(clamp(x,-1.0,1.0));
    float h1=1.5*a+phase, h2=1.5*(PI-a)+phase;
    float da=max(.11,sqrt(max(0.0,1.0-x*x)));
    float d1=abs(abs(y)-abs(sin(h1)))*da/(.41+abs(cos(h1)));
    float d2=abs(abs(y)-abs(sin(h2)))*da/(.41+abs(cos(h2)));
    float d=length(vec2(max(0.0,abs(x)-1.0),min(d1,d2)));
    float stroke=beam(d,aa*.68+.004);
    col+=vec3(.11,.98,.51)*stroke*(.62+.53*high)+vec3(.31,.34,.33)*thin(d,.003);
    col+=vec3(.065,.47,.38)*thin(d,.061)*.31;
    echo=HISTORY(p);
    persist=exp(-dt*5.9);
    shade=.94+.06*cos(uv.y*res.y*PI);

#elif SCENE == 17
    // Twin VU • a pair of incandescent needle meters behind smoked glass
    vec2 q=vec2(abs(p.x),p.y);
    float side=step(0.0,p.x);
    float val=mix(.57*bass+.43*mid,.51*high+.49*mid,side);
    vec2 m=q-vec2(.475,0.0);
    m.x*=2.0*side-1.0;
    vec2 border=abs(m)-vec2(.391,.293);
    float bezel=length(max(border,vec2(0.0)))+min(max(border.x,border.y),0.0)-.034;
    col=vec3(.03,.035,.043)+.014*sin(280.0*p.y);
    col+=vec3(.27,.21,.125)*thin(bezel-.022,.008);
    col+=vec3(.34,.21,.12)*thin(bezel-.034,.002);
    if(bezel<0.0) {
        vec2 v=m+vec2(0.0,.332);
        float d=length(v);
        float a=ANGLE(v.x,v.y+.001);
        vec3 face=vec3(1.05,.744,.353)*(.81+.23*thin(m.x,.31));
        face+=vec3(.19,.16,.15)*thin(m.y-.19,.14);
        face*=.68+.32*smoothstep(0.0,.081,-bezel);
        vec3 ink=mix(vec3(.12,.065,.047),vec3(.86,.039,.019),step(.3,a));
        if(abs(a)<.728) {
            float marks=(a+.728)/1.456*32.0;
            float tick=thin(fract(marks+.5)-.5,.123);
            float major=thin(fract(marks*.25+.5)-.5,.029);
            float arc=thin(d-.463,.0047);
            float scale=tick*step(.467,d)*step(d,.496)+major*step(.459,d)*step(d,.538);
            face=mix(face,ink,unit(scale*1.72+arc+step(.31,a)*step(abs(d-.443),.016)));
        }
        float needle=a-(-.68+1.39*sqrt(val));
        float line=thin(needle,.009)*fall(.549,.553,d);
        face*=1.0-.39*thin(needle-.033,.021)*fall(.52,.57,d);
        face=mix(face,vec3(.032,.018,.014),unit(line*1.8));
        face=mix(face,vec3(.06,.038,.019),fall(.103,.109,d));
        col=face+.096*thin(m.y+.49*m.x-.19,.098);
    }
    float lamp=length(q-vec2(.48,-.438));
    col+=mix(vec3(.11,.93,.51),vec3(1.0,.049,.021),smoothstep(.72,.86,val))*beam(lamp,.016);
    vec2 scale=vec2(q.x-.478,q.y-.438);
    col+=vec3(.43,.29,.16)*thin(scale.y,.005)*fall(.12,.23,abs(scale.x));

#elif SCENE == 18
    // Mountain Range • scrolling wire mesh built from the spectrum and echo
    vec2 q=p;
    col=vec3(.005,.004,.034)+vec3(.061,.012,.119)*thin(q.y-.18,.48);
    col+=stars(p,26.0,.033)*vec3(.63,.64,.93)*smoothstep(.12,.44,q.y);
    for(int k=0;k<23;k++) {
        float j=float(k)/22.0;
        float x=q.x/(.61+.72*j);
        float a=x*.45+.5;
        float s=t*1.22-j*7.6;
        float profile=.11*sin(x*6.2+s)+.053*cos(x*13.1-s)+.028*sin(x*20.0+2.0*s);
        profile+=.48*SOUND(a)*(.62+.33*cos(x*6.0+s*.78));
        float h=.33-1.17*j+profile*fall(.49,1.0,abs(x));
        float dist=q.y-h;
        float slab=fall(.982,1.01,abs(x));
        vec3 hue=prism(.84-.38*j+.054*sin(t*.31));
        col=mix(col,vec3(.012,.008,.03),slab*.94*fall(-aa,aa,dist));
        float vert=thin(fract(x*18.0+.5)-.5,.073);
        col+=hue*slab*(.68*beam(dist,.0018+aa*.43)+.27*vert*thin(dist+.028,.036));
    }
    echo=HISTORY(p+vec2(.0,.15)*dt);
    persist=exp(-dt*12.0);

#elif SCENE == 19
    // Star Flight • projected points streak through a moving vanishing point
    vec2 q=p-wheel(t*.67)*vec2(.19,.13);
    float a=polar(q);
    float d=max(.001,length(q));
    col=dark+vec3(.09,.15,.32)*thin(d,.22);
    for(int k=0;k<6;k++) {
        float j=float(k);
        float count=37.0+15.0*j;
        float p0=(a/TAU+.5)*count;
        vec2 rand=hash2(vec2(floor(p0),j));
        float z=fract(rand.x+t*(.31+.036*j));
        float dist=.066/(1.04-z);
        float width=.0022+.002*high+.0021*z;
        float tail=.006+min(.23*dist,(.14+.21*bass)*dist*dist);
        vec2 delta=vec2(d-dist,(fract(p0)-rand.y)*TAU/count*d);
        float streak=thin(delta.y,width)*thin(delta.x,delta.x<0.0 ? tail:width);
        vec3 hue=mix(vec3(.069,.31,1.0),vec3(.38,.93,1.0),rand.y);
        if(rand.y>.71) hue=vec3(1.0,.16,.19);
        col+=hue*(streak+.13*thin(delta.y,.014)*thin(delta.x,tail*.64))*1.43*z*smoothstep(.075,.3,d);
        col+=vec3(.81,.84,.92)*thin(length(delta),width*1.68)*z;
    }
    col+=vec3(.58,.74,1.0)*thin(d,.049+level*.027);
    echo=HISTORY((p-q)+q*(1.0-dt*.74));
    persist=exp(-dt*4.5);

#elif SCENE == 20
    // Plasma Tile • a palette-cycling interference texture on a rotating grid
    vec2 q=spin(p,.48*t)*(1.06+.37*sin(.81*t)+.27*bass);
    q+=.14*vec2(sin(q.y*3.0-t),cos(q.x*3.0+t));
    vec2 pixel=floor(q*106.0)/106.0;
    float waves=sin(7.0*pixel.x+t)+sin(7.0*pixel.y-1.4*t)+cos(6.3*(pixel.x+pixel.y)+t*.5);
    waves+=2.0*cos(9.0*length(pixel-.63*wheel(t*.63))+2.0*t);
    waves+=.54*TRACE(pixel.x-pixel.y,t);
    float v=waves*.12+t*.17;
    vec3 hue=prism(v);
    vec2 tile=abs(fract(q*3.8)-.5);
    float bevel=thin(max(tile.x,tile.y)-.485,.028);
    col=hue*(.57+.31*cos(waves*1.57)+.15*level);
    col+=vec3(.37,.19,.35)*beam(fract(v*1.5)-.5,.014+.025*high);
    col*=.83+.17*cos(PI*floor(q.x*3.8)+PI*floor(q.y*3.8));
    col+=bevel*.154;
    shade=.92+.08*sin(uv.y*res.y*PI*.78);

#elif SCENE == 21
    // Neon Tunnel • scrolling fluted bore with canted polygonal ribs
    vec2 q=p-.21*wheel(.82*t)*vec2(1.0,.53);
    float d=max(length(q),.01);
    float a=polar(q)+.55*log(d)-t*.37;
    float oct=cos(wrap(a*8.0)/8.0);
    float distanceToWall=d*oct*(1.0+.056*TRACE(angle,t*.37));
    float depth=-log(max(.015,distanceToWall))*3.7-t*2.31;
    float line=fract(depth)-.5;
    float pillar=fract(a*8.0/PI+.5)-.5;
    float mask=smoothstep(.018,.31,d);
    vec3 neon=mix(vec3(.92,.026,.53),vec3(.0,.77,1.0),.5+.5*cos(angle*2.0-t*.72));
    float width=clamp(.011+aa*1.21/d,.01,.16);
    col=dark+neon*(.075+beam(line,width)*(.83+high*.33)+.38*beam(pillar,width))*mask;
    col+=vec3(.68,.72,1.0)*thin(line,.12)*thin(pillar,.071)*mask;
    col+=vec3(.29,.095,.95)*thin(d,.087+.04*pulse)+vec3(.16,.26,.51)*thin(d,.24);
    echo=HISTORY(spin(p-q+q*(1.0-dt*.44),dt*.13));
    persist=exp(-dt*6.0);

#elif SCENE == 22
    // Dot Cyclone • hundreds of trailing points on a twisting polar mesh
    vec2 q=spin(p,-.58*t);
    float radius=max(.0001,r);
    float a=polar(q);
    col=dark+vec3(.037,.043,.093)*thin(r-.48,.43);
    for(int k=0;k<3;k++) {
        float j=float(k);
        float v=a+.71*sin(r*5.0-t*.77+j*2.0)+1.75*r+.38*sin(t*.65+r*3.0);
        float z=radius+.1*sin(a*3.0-t*.91+j*2.0)*radius+.021*sin(a*7.0+t*.91);
        float rings=z*14.0+.81*t+.27*j;
        float rays=v*48.0/TAU;
        vec2 delta=vec2(fract(rings)-.5,(fract(rays)-.5)*1.53*radius);
        float f=fract((floor(rays)+j*16.0)/48.0);
        float bandLevel=SOUND(1.0-abs(2.0*f-1.0));
        float w=.041+.066*bandLevel;
        float shape=thin(length(delta),w)*(.72+bandLevel);
        vec3 hue=prism(.13*j+.49+z*.27-t*.065);
        col+=hue*shape*smoothstep(.063,.18,radius)*fall(.82,1.04,z);
    }
    echo=HISTORY(spin(p*(1.0+.1*dt),-.39*dt));
    persist=exp(-dt*4.45);

#elif SCENE == 23
    // Frequency Ring • fan-out equalizer with a radial oscilloscope trail
    float a=angle/TAU+.5;
    float bins=72.0;
    float index=(floor(a*bins)+.5)/bins;
    float x=1.0-abs(2.0*index-1.0);
    float base=.396+.07*bass+.035*TRACE(angle,t*.93);
    float s=SOUND(x);
    float tip=base+.082+.41*s*(.79+.21*cos(index*82.0));
    float gap=abs(fract(a*bins)-.5);
    float ring=thin(r-base,.012);
    float rail=smoothstep(base,base+.018,r)*fall(tip,tip+.009,r);
    float led=step(.21,fract((r-base)*45.0))*fall(.26,.39,gap);
    vec3 hue=prism(a+.061*t);
    col=dark+hue*rail*(.13+led*.92);
    col+=hue*beam(r-base,.011)*.88+vec3(.76,.67,.67)*ring*.44;
    col+=hue*thin(r-tip,.005)*fall(.27,.43,gap);
    col+=vec3(.3,.53,.91)*thin(r-base-.36,.136)*.13;
    float trace=base-.077-.055*TRACE(angle,t*1.48);
    col+=mix(hue,vec3(1.0),.5)*beam(r-trace,.003+.45*aa)*.63;
    echo=HISTORY(spin(p*(1.0+.24*dt),dt*.61));
    persist=exp(-dt*4.0);

#elif SCENE == 24
    // Spectral Rain • a scrolling RGB waterfall. Inject one line of levels, then
    // transport the actual earlier samples down the screen at a time-based rate.
    float x=uv.x;
    float z=1.0-uv.y;
    float lane=(floor(x*52.0)+.5)/52.0;
    float s=SOUND(lane);
    float drop=max(1.0/res.y,.51*dt);
    float levelNow=unit((s*.88+.13*(.5+.5*cos(lane*97.0)))*1.04);
    float density=levelNow*(.79+.21*step(.10,fract(x*52.0)));
    float scale=.94+.19*sin(lane*61.0+t*3.1)+.36*pulse;
    float v=density*scale*1.075;
    vec3 cold=mix(vec3(.012,.005,.057),vec3(.01,.57,.99),smoothstep(.05,.48,v));
    vec3 hot=mix(vec3(.88,.033,.62),vec3(1.0,.61,.063),smoothstep(.56,.89,v));
    vec3 signal=mix(cold,hot,smoothstep(.29,.56,v))+.39*thin(v-.61,.041)*vec3(.65,.96,.93);
    if(memory>.5 && z>drop) {
        vec3 prior=HISTORY(p+vec2(0.0,drop)/pixelToUV);
        float decay=exp(-dt*.36);
        signal=prior*decay;
        // Already graded pixels must not pass through the palette or vignette twice.
        #ifdef __METAL_VERSION__
        return vec4(signal,1.0);
        #else
        fragColor=vec4(signal,1.0);
        return;
        #endif
    }
    if(memory<.5) {
        float seeds=mist(vec2(14.0*lane,14.0*z));
        signal*=exp(-z*.89)*(.39+1.03*seeds);
    }
    col=signal;

#endif
    col=max(col,vec3(0.0));
    // Soft shoulder, dark toe and a restrained highlight compression.
    col=col/(1.0+max(col-0.63,vec3(0.0))*0.94);
    col*=mix(1.0,0.63,smoothstep(0.55,1.48,length(uv*2.0-1.0)))*shade;
    if(u[2].z>0.001) {
        float brightness=max(col.r,max(col.g,col.b));
        float h=unit(brightness*0.85+0.22*(col.r-col.b)+0.05);
        vec3 grade=mix(mix(u[5].rgb,u[6].rgb,smoothstep(0.0,0.52,h)),u[7].rgb,smoothstep(0.52,1.0,h));
        grade=mix(grade,vec3(1.0),0.63*smoothstep(0.78,1.0,brightness));
        col=mix(col,grade*brightness,unit(u[2].z)*0.94);
    }
    col=max(col,echo*(memory*persist));
    vec4 finalColor=vec4(clamp(col,0.0,1.0),1.0);
#ifdef __METAL_VERSION__
    return finalColor;
#else
    fragColor=finalColor;
#endif
}
