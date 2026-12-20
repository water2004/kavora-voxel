// Shared primary and secondary cloud integrator. Inputs are camera-relative
// in XZ; altitude, material and incident optical depths are view-independent.
#include "cloud_material.glsl"
#include "cirrus.glsl"
layout(binding=91) uniform sampler3D billowTex;
layout(binding=154) uniform sampler3D opticalTex;

vec2 opticalDepth(int level,vec2 p,float k) {
    vec3 coord=vec3(cloudGridXZ(level,p),clamp(k,1.,127.)+float(level*128))/vec3(256.,256.,512.);
    vec2 depth=textureLod(opticalTex,coord,0.).rg;
    return vec2(48.,192.)*depth*depth;
}

// Schneider, Nubis Cubed (2023), notes p. 125 and VoxelCloudSampler.cg.
// RG store curled wisps, BA billows. All channels encode erosion.
// Return (visible extinction, intrinsic density). Softening the near
// clip must not change the solar and sky paths at a fixed world point.
vec2 detailDensity(vec4 v,vec3 p,float t) {
    float profile=v.r;
    if (profile<.001) return vec2(0.);
    float kind=saturate(v.b/profile);
    float water=saturate(v.g/profile);
    vec3 point=vec3(p.xz+cloudPhase.xz,p.y);
    float lod=log2(1.+t*.00058);
    // The skew tilts filaments with the prevailing shear. Whole turns
    // per kilometre keep the wrapped XZ material phase continuous.
    vec3 km=point*.001;
    vec3 coord=mat3(7.,-3.,1., 3.,7.,2., -1.67,-1.42,7.46)*km;
    vec3 large=vec3(cloudGridXZ(0,p.xz)*(1./256.),km.z);
    vec3 phase=mat3(6.,-5.,2., 5.,6.,5., -.8,.8,2.1)*large;
    vec3 u=abs(2.*fract(phase)-1.);
    coord+=.30*(u*u*(3.-2.*u)-.5);
    vec4 n=textureLod(billowTex,coord,max(0.,lod-.39));
    float rootP=sqrt(profile);
    float extra=smoothstep(.16,.34,profile)*(1.-smoothstep(.7,1.7,lod));
    float wisp=mix(n.r,n.g,mix(profile,rootP,extra));
    float billow=.3*mix(n.b,n.a,sqrt(rootP));

    float erosion=min(.999,mix(wisp,billow,kind)*mix(1.13,1.86,kind));
    float fine=saturate((profile-erosion)/max(.00001,1.-erosion));
    float scale=water*water;
    scale*=scale;
    float exponent=mix(.3,.6,max(.00001,scale));
    float intrinsic=pow(fine*scale,exponent);
    if (t>=150.) return vec2(intrinsic);
    float range=saturate((t-50.)*.01);
    vec2 f=abs(2.*abs(2.*n.ga-1.)-1.);
    f*=f;
    float detail=mix(1.-f.x*f.x,f.y,kind);
    erosion=mix(detail,erosion,.9+.1*range);
    fine=saturate((profile-erosion)/max(.00001,1.-erosion));
    float visible=pow(fine*scale,exponent*mix(.5,1.,range))*mix(.666,1.,range);
    return vec2(visible*mix(.25,1.,saturate((t-10.)/110.)),intrinsic);
}

vec2 columnAt(vec3 p,int level,float r,float k) {
    vec2 depth=opticalDepth(level,p.xz,k);
    float blend=smoothstep(CLOUD_JOIN[level],CLOUD_END[level],r);
    if (level<3 && blend>0.) depth=mix(depth,opticalDepth(level+1,p.xz,k),blend);
    return depth;
}

struct Incident {
    vec3 beamLow,beamHigh,sky,ground;
    float single,forward,alignment,multiple;
};

// The broad sun lobe, forward peak and weak return lobe form a
// normalized angular mixture. The weights and gains below are calibrated
// for the sky irradiance units of this renderer.
Incident incident(vec3 d) {
    vec3 sun=cloudLight();
    float mu=clamp(dot(d,sun),-1.,1.);
    float wide=.96*pow(1.04-.4*mu,-1.5);
    float silver=.3916*pow(1.6084-1.56*mu,-1.5);
    float backward=.84*pow(1.16+.8*mu,-1.5);
    // Redistribute the single-scattering lobe without adding flux.
    float peak=.19*quality.silver_lining;
    float phase=.07957747*((.91-peak)*wide+peak*silver+.09*backward);
    vec3 upper=airLight(4)*quality.sky_light;
    // Map the g=.2 HG lobe from its back and forward extrema onto
    // the calibrated secondary scattering gain.
    float secondary=1.76+.46*(wide-.55555556)*.75789474;
    vec3 bounce=ALBEDO*(.80*airDiffuse()+directLight()*max(0.,mainLight().y));
    return Incident(airLight(7)*quality.sun,airLight(8)*quality.sun,
                    upper,.4*bounce,phase,exp2(-4.8*(1.-mu)),saturate(mu/.9),secondary);
}

vec2 sunDensity(vec3 q,float t) {
    if (q.y<=CLOUD_BASE || q.y>=CLOUD_BASE+CLOUD_EXTENT) return vec2(0.);
    float r=length(q.xz);
    vec4 mass=materialAt(cloudLevel(r),q.xz,heightCell(q.y),r);
    return vec2(detailDensity(mass,q,max(t,150.)).y,mass.g);
}

vec3 sourceFunction(Incident light,vec3 p,int level,float radius,float k,float rho,
                    float profile,float inward,float t,bool reflection) {
    if (cloudProbe==1 || cloudProbe==2) return vec3(1.);
    vec2 column=columnAt(p,level,radius,k);
    float tau=column.x;
    if (reflection) {
        tau+=CLOUD_EXTINCTION*CLOUD_NEAR_SUN*profile;
    } else {
        // Nubis Cubed notes p. 129. The exact short-path quadrature is
        // our fit to high resolution paths through independent plumes.
        // Both estimates integrate a constant field over exactly 48 m.
        vec3 sun=cloudLight();
        vec2 local=vec2(rho,profile);
        vec2 segment;
        if (cloudQuality==0) {
            vec2 mid=sunDensity(p+24.*sun,t);
            segment=8.*local+24.*mid+16.*mid.yy;
        } else {
            vec2 first=sunDensity(p+14.*sun,t);
            vec2 second=sunDensity(p+37.*sun,t);
            segment=6.*local+19.*first+23.*second;
        }
        tau+=CLOUD_EXTINCTION*segment.x;

        // When the sun is high, the sky and sun paths nearly coincide.
        // Correct the overhead integral by the local high-frequency residual.
        float delta=mix(14.*(rho-profile),segment.x-segment.y,saturate(sun.y));
        column.y=max(0.,column.y+CLOUD_EXTINCTION*delta);
    }
    float height=saturate((p.y-CLOUD_BASE)/CLOUD_EXTENT);
    vec3 beam=mix(light.beamLow,light.beamHigh,height);
    // Our correction for the difference between the low frequency P*W
    // integral and the nonlinear, eroded density near the interface.
    tau*=1.54;
    vec3 power=beam*(1.34*light.single*exp(-tau));
    if (cloudProbe==3) return power;

    // Page 142. Scattering is progressively more probable inside
    // the profile. Deep, sunward paths attenuate as slowly as exp(-.05 t).
    float decay=mix(.25,.05,light.alignment*inward);
    float multi=profile*exp(-decay*tau);
    float gain=quality.cloud_scattering*1.25*light.multiple*mix(.74,1.,light.alignment);
    power+=beam*(gain*multi);
    if (cloudProbe==4) return power;

    // Page 150. The sky integral already includes the spectrum of the
    // atmosphere. Apply the overhead column before adding ground return.
    float sky=exp(-mix(.112,.049,weather)*column.y);
    // A fit to the thick-deck limit of two-stream transmission.
    // The linear term is 3/4*(1-g) with g=.85. Suppress the thin path
    // already represented by the directed and forward lobes.
    float deck=deckFraction();
    float path=column.y;
    float diffuse=(1.-exp(-.22*path))/(1.+.1125*path);
    power+=light.beamHigh*(quality.cloud_scattering*deck*max(0.,cloudLight().y)*.19*diffuse);
    power+=light.sky*(sqrt(max(0.,1.-profile))*sky);
    if (cloudProbe==5) return power;
    return power+quality.cloud_bounce*light.ground*(1.-.63*profile);
}

// Returns premultiplied in-scatter and opacity. Distance is an extinction
// centroid, not the midpoint of the deck. Empty pixels have distance zero.
vec4 traceInterior(vec3 d,float reach,vec2 jitter,bool reflection,out float meanRange) {
    meanRange=0.;
    float y=worldPosition.y;
    if (quality.clouds==0. || reach<=0.) return vec4(0.);
    vec3 direction=mix(vec3(-1.),vec3(1.),greaterThanEqual(d,vec3(0.)));
    // A clamped reciprocal is safe for conservative empty steps, but can
    // fabricate an intersection or truncate one in a horizontal slab.
    vec3 invD=1./max(abs(d),vec3(.000001));
    float t=0.,end=reach;
    if (d.y!=0.) {
        float a=(CLOUD_BASE-y)/d.y;
        float b=(CLOUD_BASE+CLOUD_EXTENT-y)/d.y;
        t=max(0.,min(a,b));
        end=min(reach,max(a,b));
    } else if (y<CLOUD_BASE || y>CLOUD_BASE+CLOUD_EXTENT) return vec4(0.);
    if (t>=end) return vec4(0.);
    float horizontal=length(d.xz);
    float invH=1./max(.000001,horizontal);
    Incident light=incident(d);
    vec3 energy=vec3(0.);
    float tr=1.,moment=0.;
    float foot=cloudQuality==2 ? 1.75 : cloudQuality==1 ? 3.85 : 4.60;
    float scale=(cloudQuality==2 ? .00435 : cloudQuality==1 ? .0095 : .0108)/viewMagnification();
    // From high altitude a projected step can span a complete thin
    // voxel and its interpolation footprint. Bound the vertical fall
    // per interval by two of the shortest Y cells. Keep the same ray
    // sequence whether the background is open sky or a mountain.
    float fall=min(CLOUD_RANGE*max(0.,-d.y),max(0.,y-CLOUD_BASE));
    scale=min(scale,(24.-foot*abs(d.y))/max(1.,fall));
    float stop=light.forward>.87?.00045:.004;
    float slope=reflection ? .017 : scale;
    // At smaller slopes the sqrt law can dominate. There we can still
    // avoid sampling empty space, but retain the exact reference steps.
    bool geometric=reflection || (cloudProbe==0 && slope>=.00128);
    // Nubis Cubed notes pp. 172, 174. Jitter only the sample.
    // Use the larger phase to bound all skipped samples in the blend.
    float bound=max(jitter.x,jitter.y);
    vec2 ratios=slope/(1.+slope*vec2(bound,jitter.y));
    // log2(1+b), expanded before adding 1 to avoid losing significant
    // bits of the small slope over hundreds of consecutive steps.
    float growth=1.44269504089*slope*(1.-slope*(.5-slope*(1./3.-.25*slope)));
    float inverseGrowth=1./max(growth,.00001);
    for (int i=0;i<4096 && t<end;i++) {
        // Reference (2023 notes p. 174) remains available for measurement.
        // Increase the interval when a step falls below the projected
        // sample footprint. Limit the last one at a foreground occluder.
        float width=max(1.,.08*sqrt(t));
        if (reflection) width=4.+t*.017;
        else if (cloudProbe==0) width=max(width,foot+scale*t);
        float ds=min(end-t,width);
        float phase=mix(jitter.x,jitter.y,smoothstep(200.,250.,t));
        float at=t+ds*phase;
        vec3 p=vec3(d.x*at,y+d.y*at,d.z*at);
        float radius=at*horizontal;
        int cascade=cloudLevel(radius);
        float k=heightCell(p.y);
        // Query the actual stratified sample. Positive clearance certifies
        // both a zero contribution here and an unoccupied interval ahead.
        float clear=emptyStep(cascade,p.xz,k,invD,direction);
        if (cascade<3 && clear>0.) {
            // Start testing the next torus slightly before the exact
            // join to cover float roundoff at kilometre distances.
            float join=CLOUD_JOIN[cascade]-.004;
            if (radius>=join)
                clear=min(clear,emptyStep(cascade+1,p.xz,k,invD,direction));
            else clear=min(clear,(join-radius)*invH);
            clear=min(clear,(CLOUD_END[cascade]-radius)*invH);
        }
        if (clear>0.) {
            // Preserve the original jittered sequence in empty space.
            // With ds=a+b*t the displacement of sample n relative to
            // sample 0 is ds*(1+b*phase)*((1+b)^n-1)/b. Leave the last
            // five centimetres uncertified to cover rounding over long rays.
            if (clear>2.*width && geometric) {
                // At a phase change the last discarded sample can be
                // later by up to (bound-phase) widths at the origin,
                // in addition to the geometric growth already counted.
                float safe=clear-.05;
                if (t<250.) safe-=(bound-phase)*width;
                float ratio=t<250. ? ratios.x : ratios.y;
                float n=ceil(log2(1.+safe*ratio/width)*inverseGrowth);
                float skip=(exp2(n*growth)-1.)*(width/slope);
                t+=max(ds,skip);
            } else t+=ds;
            continue;
        }
        t+=ds;
        vec4 mass=materialAt(cascade,p.xz,k,radius);
        if (mass.r<.001) continue;
        vec2 density=cloudProbe==1 ? vec2(mass.r) :
                     reflection ? vec2(mass.g) : detailDensity(mass,p,at);
        float rho=density.x;
        if (rho<.0005) continue;
        float absorbed=tr*(1.-exp(-CLOUD_EXTINCTION*ds*rho));
        vec3 source=sourceFunction(light,p,cascade,radius,k,density.y,mass.g,mass.a,at,reflection);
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

layout(binding=174) uniform sampler3D outerTex;

// Keep marching the original ray beyond the detailed rings. The two
// representations overlap between 21 and 24 km. Only a true sky ray
// can travel past the sentinel used by the half-float depth guides.
vec4 traceCumulus(vec3 d,float reach,vec2 jitter,bool reflection,out float meanRange) {
    float horizontal=length(d.xz);
    float invH=1./max(.00001,horizontal);
    float y=worldPosition.y;
    float nearReach=min(reach,CLOUD_END.w*invH);
    vec4 nearLayer=traceInterior(d,nearReach,jitter,reflection,meanRange);
    if (nearLayer.a>.992 || quality.clouds==0.) return nearLayer;
    float t=CLOUD_JOIN.w*invH;
    float end=min(109000.*invH,reach==CLOUD_SKY ? 115000. : reach);
    if (d.y!=0.) {
        float a=(CLOUD_BASE-y)/d.y;
        float b=(CLOUD_BASE+CLOUD_EXTENT-y)/d.y;
        t=max(t,min(a,b));
        end=min(end,max(a,b));
    } else if (y<CLOUD_BASE || y>CLOUD_BASE+CLOUD_EXTENT) return nearLayer;
    if (end<=t) return nearLayer;
    Incident light=incident(d);
    vec3 beam=mix(light.beamLow,light.beamHigh,.34);
    vec2 shift=cloudResidual[3].xy;
    vec2 origin=vec2((cloudWindow[3].xy>>1)&511);
    float pitch=cloudResidual[3].w*.5;
    float tr=1.,moment=0.,irradiance=0.;
    float phase=jitter.y;
    for (int i=0;i<180 && t<end;i++) {
        float ds=min(end-t,min(335.+.012*t,148./max(.001,abs(d.y))));
        float at=t+ds*phase;
        float z=y+at*d.y;
        float k=heightCell(z);
        vec2 grid=origin+(shift+d.xz*at)*pitch;
        vec3 q=vec3(grid,clamp(k*.125,.5,15.5))/vec3(512.,512.,16.);
        vec2 v=textureLod(outerTex,q,0.).rg;
        float a=smoothstep(CLOUD_JOIN.w,CLOUD_END.w,at*horizontal)*v.r;
        float height=8.*(12.+.1875*k);
        float absorb=tr*(1.-pow(1.-min(.9999,a),ds/height));
        moment+=absorb*at;
        irradiance+=absorb*v.g/max(.0001,v.r);
        tr-=absorb;
        t+=ds;
        if (tr<.015) break;
    }
    float opacity=1.-tr;
    if (opacity<.0001) return nearLayer;
    float sun=irradiance/opacity;
    float range=moment/opacity;
    vec3 color=light.sky*(.46+.54*sun)+light.ground*.6+
               beam*(.033+(.095+.81*light.single)*sun);
    float amount=(1.-nearLayer.a)*opacity*(1.-smoothstep(68000.,108000.,range*horizontal));
    float alpha=nearLayer.a+amount;
    meanRange=min(CLOUD_SKY,(nearLayer.a*meanRange+amount*range)/max(.00001,alpha));
    return vec4(nearLayer.rgb+amount*airPerspective(color,d,range),alpha);
}

vec4 traceDecks(vec3 d,float reach,vec2 jitter,bool reflection,out float meanRange) {
    vec4 water=traceCumulus(d,reach,jitter,reflection,meanRange);
    if ((cloudProbe>=1 && cloudProbe<=5) || quality.clouds==0. || (water.a>.999 && d.y>0.)) return water;
    float t;
    vec4 ice=iceVeil(d,reach,t);
    if (ice.a<=0.) return water;
    bool behind=meanRange>0. && t>meanRange;
    vec4 sum=behind ? water+(1.-water.a)*ice : ice+(1.-ice.a)*water;
    float iceWeight=ice.a*(behind?1.-water.a:1.);
    meanRange=min(CLOUD_SKY,mix(meanRange,t,iceWeight/max(.0001,sum.a)));
    return sum;
}

// Weight the haze by the cloud opacity just as the pipeline weights
// the unoccluded background by its complementary transmittance.
vec4 traceClouds(vec3 d,float reach,vec2 jitter,bool reflection,out float meanRange) {
    vec4 layer=traceDecks(d,reach,jitter,reflection,meanRange);
    if (layer.a<.0001) return layer;
    layer.rgb=layer.a*beyondFroxels(layer.rgb/layer.a,d,meanRange,worldPosition.y,reflection);
    return layer;
}
