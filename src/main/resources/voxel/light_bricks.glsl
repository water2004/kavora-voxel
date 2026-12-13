// Coordinates are in 4 m cells relative to the fine window's origin.
// Convert to absolute addresses only after testing the outer boundary.
uint lightBrick(ivec3 q) {
    if (any(greaterThanEqual(uvec3(q+ivec3(48,24,48)),uvec3(128,64,128)))) return 0u;
    ivec3 p = (q>>2)+(originFrame.xyz>>4);
    int page = (p.y&15) | ((p.x&31)<<4) | ((p.z&31)<<9);
    int cell = (q.x&3) | ((q.z&3)<<2) | ((q.y&3)<<4);
    return quarters[(page<<6)+cell];
}

uint brickLamp(uint packed) { return packed&32767u; }
float brickCount(uint packed) { return 1.+float((packed>>21)&63u); }
vec3 brickPosition(uint packed) {
    if (inNether && (packed&(1u<<30))!=0u) return vec3(2.);
    return vec3((uvec3(packed)>>uvec3(15,19,17))&3u)+.5;
}
bool lavaBrick(uint packed) {
    // In the Nether the area flag can also describe lava behind a lamp.
    return (packed&(1u<<30))!=0u && (palette[brickLamp(packed)].info.z&(1u<<26))!=0u;
}

// The vertex light still constrains visibility beyond the fine field.
// Reconstruct its hue and characteristic size from nearby emitters.
// This is a low-frequency estimate, never a substitute shadow query.
vec3 brickLighting(vec3 p, float blockLight) {
    vec3 base = inEnd ? vec3(.61,.84,1.) : vec3(1.,.51,.19);
    if (blockLight<=0.) return vec3(0.);
    vec3 q = p*.25-.5;
    vec3 f = fract(q);
    vec3 weighted = vec3(0.);
    float weight = 0.;
    for (int i=0;i<8;i++) {
        ivec3 delta = (ivec3(i)>>ivec3(0,1,2))&1;
        ivec3 probe = ivec3(floor(q))+delta;
        uint code = lightBrick(probe);
        uint id = brickLamp(code);
        if (id==0u) continue;
        vec3 dir = vec3(probe*4)+brickPosition(code)-p;
        float size = sqrt(brickCount(code));
        vec3 w = mix(1.-f,f,vec3(delta));
        float power = float(palette[id].info.z>>28)/15.;
        float k = w.x*w.y*w.z*power*power*size/(1.+dot(dir,dir));
        weighted += unpackUnorm4x8(palette[id].info.x).rgb*k;
        weight += k;
    }
    vec3 hue = mix(base,weighted/max(.000001,weight),smoothstep(0.,.005,weight));
    // The game's nibble estimates Manhattan distance. Match the
    // measured falloff at the fringe of LocalLight, with a finite
    // footprint on the first lit texel of an adjacent face.
    float d = max(.77,12.075*(1.-blockLight)-.205);
    return hue*lampFalloff(d)*smoothstep(0.,.07,blockLight);
}
