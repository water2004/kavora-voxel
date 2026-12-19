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

// Both noise families are centred at zero so a mixed detail type does
// not bias the mean erosion over the lifetime of a parcel.
float grain(vec4 n,float profile,float kind) {
    float billow=mix(n.x,n.y,.40*sqrt(sqrt(profile)))-.39;
    float wisp=mix(n.z,n.w,profile)-.61;
    return mix(wisp,billow,kind);
}

float detailDensity(vec4 v,vec3 p,float t,float width) {
    float profile=v.r;
    if (profile<.026) return 0.;
    float kind=saturate(v.b/profile);
    vec2 xz=p.xz+mod(cloudPhase.xz,1000.);
    float h=p.y-cloudPhase.y;
    vec3 point=vec3(xz.x+.19*p.y,xz.y-.08*p.y,h);
    float footprint=max(.65,t*.0012);
    float lod=log2(footprint*.256);
    vec4 large=textureLod(billowTex,point*.002,max(0.,lod));
    float textureValue=grain(large,profile,kind);
    if (t<6400.) {
        vec4 small=textureLod(billowTex,point.zyx*.009,max(0.,lod+2.17));
        float sharp=grain(small,profile,kind);
        float hf=abs(2.*abs(2.*mix(small.w,small.y,kind)-1.)-1.);
        sharp+=.25*(hf*hf-.35)*(1.-smoothstep(30.,166.,t));
        textureValue+=.21*sharp*(1.-smoothstep(2100.,6400.,t));
    }
    float erosion=clamp(.45-1.48*textureValue,.09,.84);
    float fine=saturate((profile-erosion)/(1.-erosion));
    float water=saturate(v.g/profile);
    float scale=mix(mix(.21,.48,kind),1.,sqrt(water));
    float density=pow(fine,.36+.19*water)*scale;
    return mix(density,bulkWater(v),smoothstep(110.,260.,width));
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

float sunDensity(vec3 q,float t,float width) {
    float r=length(q.xz);
    vec4 mass=materialAt(cloudLevel(r),q.xz,heightCell(q.y),r);
    return detailDensity(mass,q,t,width);
}

vec3 sourceFunction(Incident light,vec3 p,float rho,
                    float profile,float t,float width,bool reflection) {
    vec3 sun=mainLight();
    float local=mix(23.,78.,smoothstep(400.,4400.,t));
    vec3 q=p+sun*local;
    // Integrate just the first interval at the resolved erosion scale.
    // The remaining column comes from the interleaved 3D light volume.
    float close=rho;
    if (!reflection && t<6700.) {
        float fine=sunDensity(p+sun*(.20*local),t,width);
        if (cloudQuality>0 && t<4100.) {
            float coarse=sunDensity(p+sun*(.67*local),t,width);
            fine=mix(fine,coarse,.58*(1.-smoothstep(2600.,4100.,t)));
        }
        close=mix(fine,rho,smoothstep(3800.,6700.,t));
    }
    float k=heightCell(q.y);
    float r=length(q.xz);
    int level=cloudLevel(r);
    vec2 depth=opticalDepth(level,q.xz,k);
    float blend=smoothstep(CLOUD_JOIN[level],CLOUD_END[level],r);
    if (level<3 && blend>0.) depth=mix(depth,opticalDepth(level+1,q.xz,k),blend);
    float tau=depth.x+local*close*CLOUD_EXTINCTION;
    float height=saturate((p.y-CLOUD_BASE)/CLOUD_EXTENT);
    vec3 beam=mix(light.beamLow,light.beamHigh,height);
    float direct=light.single*exp(-tau);
    // The thin outer scattering lobe is sensitive to the adjacent
    // billow. Inside the profile the same column becomes more diffuse.
    float band=(.082+.064*light.back+.12*light.forward)*exp(-.86*tau);
    float interior=smoothstep(.34,.96,profile);
    float relaxation=mix(.25,.052,light.forward*interior);
    float diffusion=(.29+.12*light.forward)*profile*exp(-relaxation*tau);
    float open=exp(-.32*depth.y);
    float skylight=1.05*sqrt(max(0.,1.-profile))*open;
    // Apply a short-range visibility term also to the skylight. A sun
    // sample behind a second lobe sees less of the bright sky around it.
    float aperture=exp(-.85*close-.46*rho);
    float fill=mix(.064,.57,aperture)*(1.-.55*profile);
    float bounce=(.11+.33*aperture)*(1.-.76*open)*(1.-.52*profile);
    vec3 scattered=beam*(direct/(1.+.065*direct)+band+diffusion);
    return scattered+light.sky*(skylight*aperture+fill)+light.ground*bounce;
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
    for (int i=0;i<832 && t<end;i++) {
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
        float width=ratio*(2.5+.009*t);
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
