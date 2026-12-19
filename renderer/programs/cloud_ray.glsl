// Shared primary and secondary cloud integrator. Inputs are camera-relative
// in XZ; altitude, material and incident optical depths are view-independent.
#include "cloud_material.glsl"
#include "cirrus.glsl"
layout(binding=154) uniform sampler3D opticalTex;

vec2 opticalDepth(int level,vec2 p,float k) {
    vec3 coord=vec3(cloudGridXZ(level,p),clamp(k,1.,63.)+float(level*64))/256.;
    vec2 depth=textureLod(opticalTex,coord,0.).rg;
    return vec2(48.,192.)*depth*depth;
}

layout(binding=168) uniform sampler3D insideTex;

// Schneider, Nubis Cubed (2023), notes p. 125, full up-resolution path.
// The atlas has R/G billows, B/A wisps and positive *retention*. Reorder
// it here to the paper's wispy/billowy erosion-channel convention.
float detailDensity(vec4 v,vec3 p,float t,float width) {
    float profile=v.r;
    if (profile<.001) return 0.;
    float kind=saturate(v.b/profile);
    float water=saturate(v.g/profile);
    vec3 point=vec3(p.xz+cloudPhase.xz,p.y);
    float lod=max(0.,log2(max(.0001,t*.0012)*1.28));
    vec4 n=1.-textureLod(billowTex,point*.01,lod).barg;
    float wisp=mix(n.r,n.g,profile);
    float billow=.3*mix(n.b,n.a,sqrt(sqrt(profile)));
    float erosion=mix(wisp,billow,kind);
    float range=saturate((t-50.)*.01);
    if (t<150.) {
        vec2 f=abs(2.*abs(2.*n.ga-1.)-1.);
        f*=f;
        float detail=mix(1.-f.x*f.x,f.y,kind);
        erosion=mix(detail,erosion,.9+.1*range);
    }
    // ValueErosion's body and the exact mip heuristic aren't specified.
    // Interpret it as a clamped linear remap of [erosion, 1] onto [0, 1].
    float fine=saturate((profile-erosion)/max(.00001,1.-erosion));
    float scale=water*water;
    scale*=scale;
    float density=pow(fine*scale,mix(.3,.6,max(.00001,scale)));
    if (t<150.) density=pow(density,mix(.5,1.,range))*mix(.666,1.,range);
    return density;
}

float insetAt(int level,vec2 p,float k) {
    return textureLod(insideTex,cloudUVW(level,cloudGridXZ(level,p),k),0.).r;
}

// The negative half of a narrow-band field, normalized to [-128,0] m.
// Distances are measured in each stamp, not recomputed for their union.
float glowDepth(vec3 p) {
    float k=heightCell(p.y);
    float r=length(p.xz);
    int level=cloudLevel(r);
    float a=insetAt(level,p.xz,k);
    float blend=smoothstep(CLOUD_JOIN[level],CLOUD_END[level],r);
    if (level<3 && blend>0.) a=mix(a,insetAt(level+1,p.xz,k),blend);
    return a;
}

vec2 columnAt(vec3 p) {
    float k=heightCell(p.y);
    float r=length(p.xz);
    int level=cloudLevel(r);
    vec2 depth=opticalDepth(level,p.xz,k);
    float blend=smoothstep(CLOUD_JOIN[level],CLOUD_END[level],r);
    if (level<3 && blend>0.) depth=mix(depth,opticalDepth(level+1,p.xz,k),blend);
    return depth;
}

struct Incident {
    vec3 beamLow,beamHigh,sky,ground;
    float single,forward,alignment;
};

Incident incident(vec3 d) {
    float mu=clamp(dot(d,mainLight()),-1.,1.);
    vec3 sky=airLight(4);
    vec3 upper=mix(sky,vec3(luminance(sky)),.31);
    vec3 ground=vec3(.17,.154,.123)*(.80*airLight(6)+directLight()*mainLight().y);
    // Keep the measured narrow droplet lobe. Repeated scattering loses
    // angular memory much more rapidly than the first interaction.
    float phase=phaseLookup(mu,false,true);
    float forward=exp2(-4.8*(1.-mu));
    float alignment=saturate(mu/.9);
    return Incident(airLight(7),airLight(8),upper,ground,phase,forward,alignment);
}

float sunDensity(vec3 q,float t,float width) {
    float r=length(q.xz);
    vec4 mass=materialAt(cloudLevel(r),q.xz,heightCell(q.y),r);
    return detailDensity(mass,q,t,width);
}

vec3 sourceFunction(Incident light,vec3 p,float rho,
                    float profile,float t,float width,bool reflection) {
    // Only the incident component is changed in probes 3 through 6.
    if (cloudProbe==1 || cloudProbe==2) return vec3(1.);
    vec3 sun=mainLight();
    // Two detailed samples in front of the lookup point. These distances
    // and the conversion between extinction and water are in game units.
    float first=sunDensity(p+sun*5.,t,width);
    float second=sunDensity(p+sun*16.,t,width);
    float nearTau=CLOUD_EXTINCTION*(10.*first+14.*second);
    float tau=nearTau+columnAt(p+sun*24.).x;
    float height=saturate((p.y-CLOUD_BASE)/CLOUD_EXTENT);
    vec3 beam=mix(light.beamLow,light.beamHigh,height);
    vec3 power=beam*(light.single*exp(-tau));
    if (cloudProbe==3) return power;

    // Nubis Cubed notes p. 142. sun_dot remaps [0,.9], with interior
    // distance relaxing the far end of the attenuation from .25 to .05.
    float inward=light.alignment>0. ? glowDepth(p) : 0.;
    float decay=mix(.25,.05,light.alignment*inward);
    float multi=profile*exp(-decay*tau);
    power+=beam*(.37*multi);
    if (cloudProbe==4) return power;

    // Page 150. Upward and solar columns have different origins.
    float upper=columnAt(p).y;
    float ambient=sqrt(max(0.,1.-profile))*exp(-upper);
    power+=light.sky*ambient;
    if (cloudProbe==5) return power;
    // The game's integration of ground irradiance is separate from the
    // slide equations. This coefficient and .37 above are calibrations.
    return power+light.ground*(.29*(1.-.52*profile));
}

// Returns premultiplied in-scatter and opacity. Distance is an extinction
// centroid, not the midpoint of the deck. Empty pixels have distance zero.
vec4 traceCumulus(vec3 d,float reach,float jitter,bool reflection,out float meanRange) {
    meanRange=0.;
    float y=worldPosition.y;
    if (skyScale.x<0. || reach<=0.) return vec4(0.);
    float dy=d.y<0.?-1.:1.;
    vec3 invD=1./max(abs(d),vec3(.000001));
    float a=(CLOUD_BASE-y)*(invD.y*dy);
    float b=(CLOUD_BASE+CLOUD_EXTENT-y)*(invD.y*dy);
    float t=max(0.,min(a,b));
    float end=min(reach,max(a,b));
    if (t>=end) return vec4(0.);
    float horizontal=length(d.xz);
    float invH=1./max(.000001,horizontal);
    Incident light=incident(d);
    vec3 energy=vec3(0.);
    float tr=1.,moment=0.;
    float fixedJitter=gradeScale.w>.5 ? noise(floor(d.xy*vec2(screen))) : .5;
    float stop=light.forward>.87?.00045:.004;
    for (int i=0;i<4096 && t<end;i++) {
        float r=t*horizontal;
        int level=cloudLevel(r);
        float k=heightCell(y+d.y*t);
        vec2 xz=t*d.xz;
        float clear=emptyStep(level,xz,k,invD,dy);
        if (level<3) {
            if (r>=CLOUD_JOIN[level]) clear=min(clear,emptyStep(level+1,xz,k,invD,dy));
            else clear=min(clear,(CLOUD_JOIN[level]-r)*invH);
            clear=min(clear,(CLOUD_END[level]-r)*invH);
        }
        // Reference path, 2023 notes p. 174. Limit the step at a
        // foreground occluder, and jitter only the evaluation position.
        float width=max(1.,.08*sqrt(t));
        if (clear>width) {
            t+=clear;
            continue;
        }
        float ds=min(end-t,width);
        float at=t+ds*(t<250. ? jitter : fixedJitter);
        vec3 p=vec3(d.x*at,y+d.y*at,d.z*at);
        float radius=at*horizontal;
        int cascade=cloudLevel(radius);
        vec4 mass=materialAt(cascade,p.xz,heightCell(p.y),radius);
        t+=ds;
        if (mass.r<.001) continue;
        float rho=cloudProbe==1 ? mass.r : detailDensity(mass,p,at,ds);
        if (rho<.0005) continue;
        float absorbed=tr*(1.-exp(-CLOUD_EXTINCTION*ds*rho));
        vec3 source=sourceFunction(light,p,rho,mass.r,at,ds,reflection);
        energy+=absorbed*source;
        moment+=absorbed*at;
        tr-=absorbed;
        if (tr<stop) break;
    }
    float alpha=1.-tr;
    if (alpha<.0001) return vec4(0.);
    meanRange=moment/alpha;
    return vec4(airPerspective(energy/alpha,d,meanRange)*alpha,alpha);
}

vec4 traceClouds(vec3 d,float reach,float jitter,bool reflection,out float meanRange) {
    vec4 water=traceCumulus(d,reach,jitter,reflection,meanRange);
    if ((cloudProbe>=1 && cloudProbe<=5) || skyScale.x<0. || (water.a>.999 && d.y>0.)) return water;
    float t;
    vec4 ice=iceVeil(d,reach,t);
    if (ice.a<=0.) return water;
    bool behind=meanRange>0. && t>meanRange;
    vec4 sum=behind ? water+(1.-water.a)*ice : ice+(1.-ice.a)*water;
    float iceWeight=ice.a*(behind?1.-water.a:1.);
    meanRange=mix(meanRange,t,iceWeight/max(.0001,sum.a));
    return sum;
}
