// One 8x8 tile includes a one-texel lower and a two-texel upper
// guard band. Every tap of the 4x4 penumbra stays in the same tile.
layout(binding=96,r32ui) uniform uimage2D sunTags;
const int PAGE_STEP=5;
const int PAGE_BORDER=1;
const int PAGE_WAYS=4;

ivec2 pageGrid() { return imageSize(sunPool)/8; }

vec3 sunAnchor() {
    return vec3(ivec3(terrain.ring.x*16,0,terrain.ring.y*16)-originFrame.xyz);
}

vec3 lightCoords(vec3 p,vec3 L) {
    vec3 r=p-sunAnchor();
    return vec3(dot(r.xy,vec2(L.y,-L.x)),r.z,-dot(r.xy,L.xy));
}

vec3 fromLightPlane(vec2 uv,vec3 L) { return sunAnchor()+vec3(vec2(L.y,-L.x)*uv.x,uv.y); }

// Keep the requested texel near a pixel in angular size. Changing the
// projection, including a spyglass, refines the same world-space lattice.
float sunLevel(float range) {
    return log2(max(1.,pixelSpan(range)*shadowDensity()));
}

uint pageKey(ivec2 page,int level) {
    // The 4096 m resident window at 16 texels/m fits in signed 14-bit
    // page coordinates. Unrepresentable keys use the exact traversal.
    if (any(greaterThanEqual(uvec2(page+8192),uvec2(16384))) || level>=15) return 0u;
    return uint(page.x+8192) | (uint(page.y+8192)<<14) | (uint(level+1)<<28);
}

ivec2 pageSlot(uint key,int probe) {
    ivec2 size=pageGrid();
    uint h=(key^(key>>16))*0x7feb352du;
    h=(h^(h>>15))*0x846ca68bu;
    uint index=((h^(h>>16))+uint(probe))%uint(size.x*size.y);
    return ivec2(int(index)%size.x,int(index)/size.x);
}

vec2 pagePosition(vec2 light,int level) {
    return light*(shadowDensity()/float(1<<level))-.5;
}

void requestSunPage(vec2 light,int level) {
    ivec2 page=ivec2(floor(pagePosition(light,level)/float(PAGE_STEP)));
    uint key=pageKey(page,level);
    if (key==0u) return;
    for(int i=0;i<PAGE_WAYS;i++) {
        uint existing=imageAtomicCompSwap(sunTags,pageSlot(key,i),0u,key);
        if (existing==0u || existing==key) return;
    }
}

uvec4 encodeSun(SunColumn col) {
    return uvec4(floatBitsToUint(vec3(col.solid,col.first,col.last)),packVisibility(col.through));
}

bool pagedShadow(vec3 p,vec3 n,vec3 L,vec3 c,int level,out vec3 tr) {
    vec2 texel=pagePosition(c.xy,level);
    ivec2 page=ivec2(floor(texel/float(PAGE_STEP)));
    uint key=pageKey(page,level);
    if (key==0u) return false;
    for (int i=0;i<PAGE_WAYS;i++) {
        ivec2 slotId=pageSlot(key,i);
        if (imageLoad(sunTags,slotId+ivec2(0,pageGrid().y)).x!=key) continue;
        ivec2 tile=slotId*8+ivec2(floor(texel))-page*PAGE_STEP+PAGE_BORDER;
        float density=shadowDensity()/float(1<<level);
        tr=filterShadow(p,n,L,tile,fract(texel),c.z,density,true);
        return true;
    }
    return false;
}

vec3 terrainShadow(vec3 p,vec3 n,vec3 L) {
    if (!terrestrial || terrain.ring.z==0) return vec3(ridgeLight(p,L,0.));
    vec3 c=lightCoords(p,L);
    float lod=sunLevel(length(p-eye));
    vec3 a,b;
    bool valid=pagedShadow(p,n,L,c,int(lod),a);
    if (fract(lod)>0. && pagedShadow(p,n,L,c,int(lod)+1,b))
        return valid ? mix(a,b,fract(lod)) : b;
    // Back-face transmission, pool pressure and missing requests must
    // never substitute a stale occluder. Walk the column once on a miss.
    return valid ? a : terrainBeam(p,L);
}
