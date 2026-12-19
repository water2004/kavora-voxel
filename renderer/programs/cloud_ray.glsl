// Shared primary and secondary cloud integrator. Inputs are camera-relative
// in XZ; altitude, material and incident optical depths are view-independent.
#include "cloud_material.glsl"
#include "cirrus.glsl"
layout(binding=154) uniform sampler3D opticalTex;

vec2 opticalDepth(int level,vec2 p,float k) {
    vec3 coord=vec3(cloudGridXZ(level,p),clamp(k,1.,63.)+float(level*64))/256.;
    vec2 depth=textureLod(opticalTex,coord,0.).rg;
    return 48.*depth*depth;
}

float detailDensity(vec4 v,vec3 p,float t,float width) {
    float profile=v.r;
    if (profile<.026) return 0.;
    float kind=saturate(v.b/profile);
    // The tile period divides the CPU's wind wrap. Keeping an offset
    // bounded to a single period also avoids visible jumps far from spawn.
    vec2 xz=p.xz+mod(cloudPhase.xz,1000.);
    float h=p.y-cloudPhase.y;
    vec3 point=vec3(xz.x+.19*p.y,xz.y-.08*p.y,h);
    float lod=clamp(log2(max(1.,width*(.128*.5))),0.,6.);
    vec4 n=textureLod(billowTex,point*.001,lod);
    float billow=mix(n.x,n.y,.84*sqrt(sqrt(profile)));
    float wisp=mix(n.z,n.w,profile);
    float edge=mix(wisp,billow,kind);
    if (t<190.) {
        float high=mix(n.w,n.y,kind);
        float fold=abs(2.*abs(2.*high-1.)-1.);
        edge+=.17*(fold-.5)*(1.-smoothstep(18.,190.,t));
    }
    float erosion=clamp(.27+.68*(.5-edge),.045,.71);
    float fine=saturate((profile-erosion)/(1.-erosion));
    float density=fine*(.18+.82*v.g/profile);
    // Leave the high frequency range continuously as footprints grow.
    return mix(density,bulkWater(v),smoothstep(86.,336.,width));
}

struct Incident {
    vec3 beamLow,beamHigh,sky,ground;
    float single,forward,back;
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
    float back=exp2(-2.2*(1.+mu));
    return Incident(airLight(7),airLight(8),upper,ground,phase,forward,back);
}

vec3 sourceFunction(Incident light,vec3 p,int level,float r,float rho,
                    float profile,float t,bool reflection) {
    vec3 sun=mainLight();
    float local=mix(13.,52.,smoothstep(600.,4400.,t));
    vec3 q=p+sun*local;
    // The cache integral starts at q. Only the short segment p..q
    // needs a local sample, independently of the path length to the sun.
    float close=rho;
    if (!reflection && t<3200. && cloudQuality>0) {
        vec3 mid=p+sun*(.54*local);
        float mass=macroWater(mid);
        close=mix(mix(rho,mass,.72),rho,smoothstep(1750.,3200.,t));
    }
    float k=heightCell(q.y);
    vec2 depth=opticalDepth(level,q.xz,k);
    float blend=smoothstep(CLOUD_JOIN[level],CLOUD_END[level],r);
    if (level<3 && blend>0.) depth=mix(depth,opticalDepth(level+1,q.xz,k),blend);
    float tau=depth.x+local*close*CLOUD_EXTINCTION;
    float height=saturate((p.y-CLOUD_BASE)/CLOUD_EXTENT);
    vec3 beam=mix(light.beamLow,light.beamHigh,height);
    float penetration=1.-exp2(-3.9*profile);
    float direct=light.single*exp(-tau);
    // As angular memory broadens, a deeper, still illuminated core
    // contributes more backscatter than the outermost skin. Toward the
    // light, retain a broad forward component through optical thickness.
    float glow=light.forward*penetration;
    float edge=mix(.29,1.,penetration);
    float second=(.144+.031*light.back+.12*light.forward)*edge*exp(-.31*tau);
    float multi=(.095+.092*glow)*penetration*exp(-(.071-.041*glow)*tau);
    float diff=second+multi;
    float open=exp(-.072*depth.y);
    float skyLight=(.39+.47*sqrt(max(0.,1.-profile)))*open;
    float bounce=(.54+.28*profile)*(1.-.62*open);
    return beam*(direct/(1.+.084*direct)+diff)+light.sky*skyLight+light.ground*bounce;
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
    float ratio=reflection?1.94:cloudQuality==0?1.28:cloudQuality==2?.76:1.;
    float stop=light.forward>.87?.00045:.004;
    for (int i=0;i<388 && t<end;i++) {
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
        float width=ratio*(4.2+.016*t);
        if (clear>width) {
            t+=clear;
            continue;
        }
        float ds=min(end-t,width);
        float at=t+ds*jitter;
        vec3 p=vec3(d.x*at,y+d.y*at,d.z*at);
        float radius=at*horizontal;
        int cascade=cloudLevel(radius);
        vec4 mass=materialAt(cascade,p.xz,heightCell(p.y),radius);
        t+=ds;
        if (mass.r<.026) continue;
        float rho=detailDensity(mass,p,at,ds);
        if (rho<.0005) continue;
        float absorbed=tr*(1.-exp(-CLOUD_EXTINCTION*ds*rho));
        vec3 source=sourceFunction(light,p,cascade,radius,rho,mass.r,at,reflection);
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
    if (skyScale.x<0. || (water.a>.999 && d.y>0.)) return water;
    float t;
    vec4 ice=iceVeil(d,reach,t);
    if (ice.a<=0.) return water;
    bool behind=meanRange>0. && t>meanRange;
    vec4 sum=behind ? water+(1.-water.a)*ice : ice+(1.-ice.a)*water;
    float iceWeight=ice.a*(behind?1.-water.a:1.);
    meanRange=mix(meanRange,t,iceWeight/max(.0001,sum.a));
    return sum;
}
