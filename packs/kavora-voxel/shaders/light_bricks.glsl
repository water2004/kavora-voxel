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
    return (packed&(1u<<30))!=0u && modelLava(brickLamp(packed));
}

// Far receivers see finite source clusters, with the same power and falloff
// as the inner cache. The vanilla light nibble constrains occlusion, not
// the hue. Sampling only the brightest Manhattan shell drops whole groups
// across an otherwise continuous wall.
vec3 brickLighting(vec3 p, vec3 n, float blockLight) {
    if (!(blockLight>0.)) return vec3(0.);
    vec3 direct = vec3(0.);
    vec3 moltenSum = vec3(0.);
    float areaWeight = 0.;
    // Conservative sphere / brick overlap, using the same support as near lamps.
    const float radius = LAMP_RADIUS+1.;
    ivec3 lo = max(BRICK_MIN,ivec3(floor((p-radius)*.25)));
    ivec3 hi = min(BRICK_END-1,ivec3(floor((p+radius)*.25)));
    for (int y=lo.y;y<=hi.y;y++) {
        for (int z=lo.z;z<=hi.z;z++) {
            vec2 edge = max(vec2(0.),abs(vec2(y,z)*4.+2.-p.yz)-2.);
            float span2 = radius*radius-dot(edge,edge);
            if (span2<=0.) continue;
            float dx = sqrt(span2);
            int x0 = max(lo.x,int(floor((p.x-dx)*.25)));
            int x1 = min(hi.x,int(floor((p.x+dx)*.25)));
            for (int x=x0;x<=x1;x++) {
                ivec3 probe = ivec3(x,y,z);
                uint code = lightBrick(probe);
                uint id = brickLamp(code);
                if (id==0u) continue;
                vec3 dir = vec3(probe*4)+brickPosition(code)-p;
                float power = float(modelEmission(id));
                float count = brickCount(code);
                vec3 colour = modelTint(id)*modelPower(id);
                if (lavaBrick(code)) {
                    float w = sqrt(count)/(1.+dot(dir,dir));
                    moltenSum += w*colour;
                    areaWeight += w;
                    continue;
                }
                // A long detour in the game's light volume suggests a wall.
                // Group centroids have up to one brick of positional spread.
                float detour = power-15.*blockLight-dot(abs(dir),vec3(1.));
                float spread = 1.-1./count;
                float visibility = 1.-smoothstep(1.+spread,3.+2.*spread,detour);
                if (visibility<=0.) continue;
                dir.y += emitterRise(brickEmitterKind(id));
                float r2 = dot(dir,dir);
                float cosine = max(0.,dot(n,dir))*inversesqrt(max(.0001,r2));
                direct += colour*(visibility*count*cosine*lampIntensity(power/15.,r2+spread));
            }
        }
    }
    if (areaWeight>0.) direct += moltenSum/areaWeight*lampFalloff(max(.77,12.075*(1.-blockLight)-.205));
    return direct*smoothstep(0.,.12,blockLight);
}
