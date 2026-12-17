#include "emission.glsl"

// Coordinates are in 4 m cells relative to the fine window's origin.
// Convert to absolute addresses only after testing the outer boundary.
const ivec3 BRICK_MIN = ivec3(-48,-24,-48);
const ivec3 BRICK_END = BRICK_MIN+ivec3(128,64,128);
uint lightBrick(ivec3 q) {
    if (any(greaterThanEqual(uvec3(q-BRICK_MIN),uvec3(BRICK_END-BRICK_MIN)))) return 0u;
    ivec3 p = (q>>2)+(originFrame.xyz>>4);
    int page = (p.y&15) | ((p.x&31)<<4) | ((p.z&31)<<9);
    int cell = (q.x&3) | ((q.z&3)<<2) | ((q.y&3)<<4);
    return quarters[(page<<6)+cell];
}

uint brickLamp(uint packed) { return packed&32767u; }
uint brickEmitterKind(uint id) {
    uint shape = palette[id].info.y>>30;
    return shape==2u ? 7u : shape==1u ? 2u : 6u;
}
float brickCount(uint packed) { return 1.+float((packed>>21)&63u); }
vec3 brickPosition(uint packed) {
    if (inNether && (packed&(1u<<30))!=0u) return vec3(2.);
    return vec3((uvec3(packed)>>uvec3(15,19,17))&3u)+.5;
}
bool lavaBrick(uint packed) {
    // In the Nether the area flag can also describe lava behind a lamp.
    return (packed&(1u<<30))!=0u && (palette[brickLamp(packed)].info.z&(1u<<26))!=0u;
}

// Beyond the voxel window a single lamp retains its exact position and
// power. Use the game's propagated light for visibility, not as a second
// inverse-square law. A group has only a representative colour and count.
vec3 brickLighting(vec3 p, vec3 n, float blockLight) {
    if (!(blockLight>0.)) return vec3(0.);
    // One game light step costs at least one level per axial metre.
    // Allow a face offset and both tangent neighbours for vertex AO.
    // A brick centre can be outside the trilinear footprint even when
    // its emitter is just across the face. Bound by the emitter instead.
    float reach = 15.*(1.-blockLight)+3.;
    vec3 weighted = vec3(0.);
    float weight = 0.;
    vec3 direct = vec3(0.);
    float resolved = 0.;
    int lo = max(BRICK_MIN.y,int(floor((p.y-reach)*.25)));
    int hi = min(BRICK_END.y-1,int(floor((p.y+reach)*.25)));
    for (int y=lo;y<=hi;y++) {
        float row = reach-max(0.,abs(float(y*4+2)-p.y)-1.5);
        if (row<=0.) continue;
        int z0 = max(BRICK_MIN.z,int(floor((p.z-row)*.25)));
        int z1 = min(BRICK_END.z-1,int(floor((p.z+row)*.25)));
        for (int z=z0;z<=z1;z++) {
            float span = row-max(0.,abs(float(z*4+2)-p.z)-1.5);
            if (span<=0.) continue;
            int x0 = max(BRICK_MIN.x,int(floor((p.x-span)*.25)));
            int x1 = min(BRICK_END.x-1,int(floor((p.x+span)*.25)));
            for (int x=x0;x<=x1;x++) {
                ivec3 probe = ivec3(x,y,z);
                uint code = lightBrick(probe);
                uint id = brickLamp(code);
                if (id==0u) continue;
                vec3 dir = vec3(probe*4)+brickPosition(code)-p;
                float power = float(palette[id].info.z>>28);
                float room = reach-(15.-power)-dot(abs(dir),vec3(1.));
                float count = brickCount(code);
                float k = smoothstep(0.,3.,room)*power*power*sqrt(count)/(1.+dot(dir,dir));
                vec3 colour = unpackUnorm4x8(palette[id].info.x).rgb;
                weighted += colour*k;
                weight += k;
                if (count!=1. || lavaBrick(code) || k<=0.) continue;
                resolved += k;
                // A path several steps longer than the unobstructed L1
                // distance has gone around a blocker. Allow a face offset
                // and the two tangent neighbours in the vertex stencil.
                float visibility = smoothstep(0.,2.,room)*(1.-smoothstep(4.,6.,room));
                dir.y += emitterRise(brickEmitterKind(id));
                float r2 = dot(dir,dir);
                float cosine = max(0.,dot(n,dir))*inversesqrt(max(.0001,r2));
                direct += colour*(visibility*cosine*lampIntensity(power/15.,r2));
            }
        }
    }
    // Unknown colour conveys only intensity. Do not invent a warm lamp.
    vec3 hue = (weighted+vec3(.001))/(weight+.001);
    // The game's nibble estimates Manhattan distance. Match the
    // measured falloff at the fringe of LocalLight, with a finite
    // footprint on the first lit texel of an adjacent face.
    float d = max(.77,12.075*(1.-blockLight)-.205);
    vec3 lamps = mix(hue*lampFalloff(d),direct,resolved/(weight+.001));
    return lamps*smoothstep(0.,.07,blockLight);
}
