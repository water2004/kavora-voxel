#ifndef VOXEL_FINISH
#define VOXEL_FINISH
// Roughness is perceptual, F0 and albedo are linear. Apply r*r exactly once when computing GGX alpha.
// The dry controls are art-directed defaults for unannotated art, not measured surface properties.
struct DryMaterial {
    vec3 f0;
    float roughness;
    float metallic;
    float porosity;
};

#include "lab.glsl"

DryMaterial dryMaterial(int id, vec3 linearAlbedo) {
    // x = perceptual roughness, y = dielectric F0, z = porosity
    vec3 m = vec3(.83,.041,.55);
    if      (id== 2) m = vec3(.62,.030,.20); // leaves
    else if (id== 3) m = vec3(.88,.033,.80); // turf
    else if (id== 4 || id==5) m = vec3(.08,.041,.0);
    else if (id== 6) m = vec3(.20,.018,.0);  // ice
    else if (id== 7) m = vec3(.78,.024,.65);
    else if (id== 8) m = vec3(.94,.041,1.);
    else if (id== 9) m = vec3(.49,.040,.13);
    else if (id==10) m = vec3(.70,.030,.32);
    else if (id==11) m = vec3(.375,.042,.10); // polished stone
    else if (id==13) m = vec3(.65,.036,.43); // milled timber
    else if (id==14) m = vec3(.06,.0204,.0);
    else if (id==15) m = vec3(.46,.045,.0);
    else if (id==16) m = vec3(.73,.036,.36); // actor fallback
    else if (id==17) m = vec3(.96,.033,.92); // earth
    else if (id==18) m = vec3(.94,.034,.80); // cloth
    else if (id==19) m = vec3(.90,.034,.71); // bark
    else if (id==23) m = vec3(.74,.049,.37); // patina
    else if (id==24) m = vec3(.21,.067,.01); // decorative crystal
    else if (id==25) m = vec3(.22,.043,.03); // glazed tile
    else if (id==26) m = vec3(.27,.052,.01); // obsidian
    else if (id==27) m = vec3(.81,.043,.67); // fired brick
    else if (id==28) m = vec3(.80,.041,.62); // concrete
    else if (id==30) m = vec3(.17,.029,.02); // gel
    else if (id==31) m = vec3(.87,.044,.86); // sandstone
    else if (id==12 || id==20 || id==21 || id==22 || id==29) {
        // Linear conductor colour with a small art-texture contribution.
        vec3 conductor = id==20 ? vec3(.98,.75,.34) : id==21 || id==22 ?
                vec3(.94,.64,.54) : id==29 ? vec3(.28,.25,.26) : vec3(.56,.57,.58);
        float r = id==20 ? .23 : id==21 ? .285 : id==22 ? .49 : id==29 ? .395 : .32;
        // Worn edges and oxidation in the block texture affect coverage as
        // well as the conductor colour. Values are artistic material priors.
        float brightness = luminance(linearAlbedo);
        float mean = id==20 ? .66 : id==21 ? .28 : id==22 ? .32 : id==29 ? .075 : .68;
        float relief = clamp(brightness/mean-1.,-.7,.5);
        float metal = id==22 ? .48 : .94;
        vec3 tint = min(vec3(.998),mix(conductor,linearAlbedo,.51)*(1.+.31*relief));
        vec3 f0 = mix(vec3(.043),tint,metal);
        return DryMaterial(f0,saturate(quality.base_roughness*(r-.11*relief)),metal,id==22 ? .12 : .0);
    }
    // A small amount of finish variation follows the source texture at
    // its sampled mip level. No noise tied to the camera or atlas size.
    float grain=smoothstep(.09,.48,luminance(linearAlbedo))-.5;
    if (id==11 || id==13 || id==25 || id==26) m.x-=.10*grain;
    return DryMaterial(vec3(m.y),saturate(m.x*quality.base_roughness),0.,m.z);
}

vec3 filmFresnel(DryMaterial mat,float film) {
    return mix(mat.f0,vec3(.0204),film*(1.-mat.metallic));
}

struct Highlight {
    vec3 normal;
    vec3 view;
    vec3 f0;
    float alpha2;
};

Highlight diffuseOnly() { return Highlight(vec3(0.),vec3(0.),vec3(0.),0.); }

// Return the specular BRDF times pi. Light intensities use E/pi for white
// Lambertian reflection. Widen the half-vector lobe by the finite emitter
// radius, retaining a normalized distribution as the emitter approaches.
vec3 ggx(Highlight h, vec3 l, float radius2) {
    float nl = dot(h.normal,l);
    if (h.alpha2<=0. || nl<=.001) return vec3(0.);
    float nv = max(.001,dot(h.normal,h.view));
    float a2 = h.alpha2+.25*radius2;
    vec3 m = normalize(h.view+l);
    float nh = saturate(dot(h.normal,m));
    float d = a2*nh*nh+(1.-nh*nh);
    float tv = sqrt(a2+(1.-a2)*nv*nv);
    float tl = sqrt(a2+(1.-a2)*nl*nl);
    float smith = .5/(nl*tv+nv*tl);
    float edge = 1.-saturate(dot(h.view,m));
    float edge2 = edge*edge;
    return mix(h.f0,vec3(1.),edge*edge2*edge2)*(smith*a2/(d*d));
}

layout(binding=75) uniform sampler2D integralTex;
vec4 lobe(float nv,float roughness) {
    return textureLod(integralTex,vec2(sqrt(saturate(nv)),roughness),0.);
}

vec3 reflectedFraction(vec4 integral,vec3 f0) {
    // Return the missing energy of a perfect white conductor as a broad
    // lobe. Two Fresnel events give a conservative tint to that estimate.
    return f0*integral.x+integral.y+f0*f0*max(0.,1.-integral.x-integral.y);
}

// A rough highlight still has a preferred direction. At grazing angles a
// surface reflects a larger part of the environment into a narrow strip.
// Keep the VNDF integral as the energy budget and redistribute within it.
vec3 sharpFraction(vec4 integral,vec3 f0,float dist,float roughness) {
    vec3 k = f0*integral.z+integral.w;
    float footprint = 2.*dist*length(inverseVP[1].xyz)/float(screen.y);
    float weight = smoothstep(.005,.023,max(k.r,max(k.g,k.b)))*(1.-smoothstep(.05,.125,footprint));
    float shoulder=1.-smoothstep(.31,.56,roughness);
    vec3 energy=reflectedFraction(integral,f0);
    return min(energy,k+.27*shoulder*max(energy-k,vec3(0.)))*weight*shoulder;
}

vec3 visibleNormal(vec3 n,vec3 ns,vec3 v) {
    return normalize(mix(n,ns,smoothstep(.01,.17,dot(ns,v))));
}
#endif
