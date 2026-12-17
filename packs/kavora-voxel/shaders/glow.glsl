#ifndef VOXEL_GLOW
#define VOXEL_GLOW
// Radiance from small luminous patterns, evaluated on the current animated
// frame. Affine masks preserve a fractional area when the atlas minifies.
// The transfer curves are fitted to the stock sprites in encoded RGB.
const vec3 VEIN_RED  = vec3(1.79,.041,.019);
const vec3 VEIN_BLUE = vec3(.117,.78,1.54);
const vec3 VEIN_END  = vec3(.25,.143,.298);

vec3 veins(vec3 base,bool chorus) {
    if (chorus) {
        float mask = saturate((base.g-.203)*4.35);
        return VEIN_END*mask*(.64+base.g);
    }
    float red = max(0.,base.r-.50*base.g-.277)*4.3;
    float blue = max(0.,base.g-.28*base.r-.30*base.b-.006)*3.92;
    return VEIN_RED*red+VEIN_BLUE*blue;
}

// High byte of the palette mean. Six face bits and a two-bit family.
// Integrate the mask over all five animation frames for the stock stem
// textures. The average green separates the pale flower from its stalk.
uint veinType(uint id,vec3 n) {
    uint info = palette[id].info.w>>24;
    if ((info&(1u<<faceIndex(n)))==0u) return 0u;
    return info>>6;
}

vec3 meanVeins(uint family,vec3 mean) {
    if (family==1u) return VEIN_RED*.267;
    if (family==2u) return VEIN_BLUE*.297;
    if (family==3u) return VEIN_END*mix(.222,.732,smoothstep(.28,.43,mean.g));
    return vec3(0.);
}

#endif
