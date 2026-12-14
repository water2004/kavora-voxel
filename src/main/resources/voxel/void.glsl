#include "satellite.glsl"
#include "lens.glsl"
layout(binding=81) uniform sampler2D orbitTex;

// A sparse field of subpixel sources. Each pulse lives entirely inside a
// three-dimensional lattice cell, so there are no polar or longitude seams.
vec3 pinlights(vec3 d,float footprint) {
    vec3 q = d*139.;
    vec4 seed = cloudHash(ivec3(floor(q)),512);
    float strength = smoothstep(.921,1.,seed.x);
    if (strength<=0.) return vec3(0.);
    vec3 offset = fract(q)-.5-.42*(seed.yzw-.5);
    float size = .004+.003*strength*strength;
    float variance = size+min(.011,footprint*footprint*1720.);
    float shape = (size/variance)*exp(-.5*dot(offset,offset)/variance);
    vec3 hue = mix(vec3(.53,.66,1.),vec3(1.,.78,.60),seed.y);
    return hue*(.026+.65*strength*strength)*strength*shape*(1.-smoothstep(.002,.009,footprint));
}

vec3 nebula(vec3 d) {
    vec3 warp = textureLod(cloudBodyTex,.39*d+.64,0.).xyz-.5;
    vec3 p = d+.23*warp;
    vec4 a = textureLod(cloudBodyTex,p*.77+.34,0.);
    vec4 b = textureLod(cloudBodyTex,p*3.1+.17*a.xyz,0.);
    float gas = dot(a,vec4(.47,.29,.17,.07));
    float filaments = dot(b,vec4(.54,.26,.13,.07));
    float plane = dot(p,vec3(.54,.64,-.54))+.23*(a.y-.5);
    float band = .23+.77*exp(-5.*plane*plane);
    float dust = smoothstep(.12,.71,filaments*.4+.6*gas);
    float density = band*dust*dust*smoothstep(.12,.56,gas);
    vec3 hue = mix(vec3(.35,.19,.98),vec3(.82,.325,.77),smoothstep(.19,.72,a.x));
    float haze = exp(-7.*abs(plane+.18));
    return vec3(.00115,.00056,.0023)+.028*density*hue+
        vec3(.0036,.00168,.0092)*haze*(.34+1.5*filaments);
}

// Thin luminous disk with the zero-torque inner edge at r = 3. A
// circular emitter shifts by the projection of photon angular momentum
// on the disk pole. Keep a warm rim but moderate the blueshift in SDR.
vec4 stream(float u,vec3 radial,float moment,float footprint) {
    if (u<=.105 || u>=1./3.) return vec4(0.);
    float r = 1./u;
    float flux = 476.*u*u*u*(1.-sqrt(3.*u));
    float fade = smoothstep(.122,.183,u)*(1.-smoothstep(.323,1./3.,u));
    float omega = sqrt(.5*u*u*u);
    float shift = sqrt((1.-1.5*u)/(1.-OBSERVER_U))/max(.4,1.+omega*moment);
    float band = r*4.5;
    // The position on a circle is periodic, unlike a wrapped azimuth.
    vec3 q = radial+vec3(.21,.14,-.42)*r;
    float arms = cloudNoise(2.*q,64,true);
    float lanes = cloudNoise(vec3(band+arms,0.,6.*arms),256,false);
    float grain = cloudNoise(radial*7.+r*14.,256,true);
    float signal = mix(.065+1.78*lanes,.98,smoothstep(.003,.015,footprint));
    float temp = shift*sqrt(sqrt(max(0.,flux)));
    vec3 metal = mix(vec3(1.,.123,.022),vec3(1.,.73,.52),smoothstep(.31,.86,temp));
    metal = mix(metal,vec3(.69,.78,1.),smoothstep(.81,1.17,temp));
    float weight = flux*signal*pow(shift,2.6);
    float opacity = fade*smoothstep(.045,.74,grain*.65+.72*flux);
    return vec4(metal*(1.46*weight+.005)*opacity,opacity);
}

vec3 voidSky(vec3 ray,float footprint,bool detail) {
    vec3 axis = solar;
    vec3 up = vec3(-axis.y,axis.x,0.);
    float forward = dot(ray,axis);
    vec3 lateral = ray-axis*forward;
    float s = length(lateral);
    vec3 side = s<.00001 ? up : lateral/s;
    float alpha = atan(s,forward);
    vec3 pole = normalize(-up-vec3(0.,0.,.29)+axis*.084);
    float crossing = atan(dot(pole,axis),dot(pole,side));
    float row = (crossing*float(ORBIT_ARC)/ORBIT_PI+.5)/float(ORBIT_ARC+1);
    vec4 path = textureLod(orbitTex,vec2(orbitColumn(alpha),row),0.);
    float gap = alpha-CRITICAL_ANGLE;
    float jacobian = 1.+.148/max(.0001,gap);
    vec3 color = vec3(0.);
    if (gap>0. && dot(path.zw,path.zw)>.02) {
        vec3 d = normalize(-axis*path.z+side*path.w);
        float stable = smoothstep(.25,3.,gap/max(.0001,footprint));
        color = mix(vec3(.00063,.0003,.0021),nebula(d),stable);
        if (detail) color += pinlights(d,jacobian*footprint)*stable;
    }
    if (alpha<.91) {
        vec3 line = -axis*cos(crossing)+side*sin(crossing);
        float moment = dot(cross(-axis,side),pole)*s/ORBIT_FACTOR;
        vec4 front = stream(path.x,line,moment,footprint);
        vec4 back = stream(path.y,-line,moment,footprint);
        color = back.rgb+(1.-back.a)*color;
        color = front.rgb+(1.-front.a)*color;
        // The unresolved higher-order images collapse towards a thin
        // annulus. Preserve its angular integral as pixel size changes.
        float spread = sqrt(.0012*.0012+.23*footprint*footprint);
        float radius = gap/spread;
        color += vec3(.62,.73,1.4)*(.0012/spread)*exp(-.5*radius*radius);
        float halo = dot(side,up);
        float glow = exp(-26.*abs(gap))+.245*exp(-6.*abs(gap))+
                     .094*exp(-52.*(gap-.22)*(gap-.22))*(.58+.42*halo);
        color += vec3(.16,.147,.231)*glow*(1.-smoothstep(.37,.91,alpha));
    }
    return satellite(ray,axis,footprint,color);
}
