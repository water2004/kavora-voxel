#include "emission.glsl"

bool lavaBrick(uvec2 packed) {
    // In the Nether the area flag can also describe lava behind a lamp.
    return brickHasArea(packed) && modelLava(brickModel(packed));
}

// Far receivers see finite source clusters, with the same power and falloff
// as the inner cache. The vanilla light nibble constrains occlusion, not
// the hue. Sampling only the brightest Manhattan shell drops whole groups
// across an otherwise continuous wall.
vec3 brickLighting(vec3 p, vec3 n, float blockLight) {
    if (!(blockLight>0.)) return vec3(0.);
    vec3 direct = vec3(0.);
    vec3 moltenSum = vec3(0.);
    float areaWeight = 0., coverage = 0.;
    // Reject a whole section before reading any of its 4 m summaries.
    // A climate or occlusion record alone never sets an emitter bit.
    const float radius = LAMP_RADIUS+1.;
    // Lava uses a normalized colour over the nearest lit surface, not
    // the sum of the entire volume. Bound only that search by the game's
    // light distance plus the vertex interpolation footprint.
    float reach = 15.*(1.-blockLight)+3.;
    ivec3 areaLo = ivec3(floor((p-reach)*.25));
    ivec3 areaHi = ivec3(floor((p+reach)*.25));
    ivec3 lo = max(worldBrickMin>>2,ivec3(floor((p-radius)/16.)));
    ivec3 hi = min((worldBrickEnd>>2)-1,ivec3(floor((p+radius)/16.)));
    for (int y=lo.y;y<=hi.y;y++) for (int z=lo.z;z<=hi.z;z++) {
        for (int x=lo.x;x<=hi.x;x++) {
            ivec3 section = ivec3(x,y,z);
            int page = worldEmitterPage(section);
            uvec2 mask = worldPointGroups(page);
            uvec2 areas = worldAreaGroups(page);
            if ((areas.x|areas.y)!=0u)
                mask |= areas & worldMask4(areaLo-4*section,areaHi-4*section);
            if ((mask.x|mask.y)==0u) continue;
            vec3 origin = vec3(section*16)-p;
            vec3 edge = max(vec3(0.),abs(origin+8.)-8.);
            if (dot(edge,edge)>=radius*radius) continue;
            while ((mask.x|mask.y)!=0u) {
                int k = worldTakeBit(mask);
                vec3 corner = origin+vec3(4*worldOffset4(k));
                vec3 delta = max(vec3(0.),abs(corner+2.)-2.);
                if (dot(delta,delta)>=radius*radius) continue;
                uvec2 code = worldBrickSummary(page,k);
                uint id = brickModel(code);
                vec3 dir = corner+brickPosition(code,inNether);
                float power = float(modelEmission(id));
                float count = brickCount(code);
                vec3 colour = modelTint(id)*modelPower(id);
                if (lavaBrick(code)) {
                    float nearest = dot(delta,vec3(1.));
                    if (nearest>=reach) continue;
                    float support = 1.-smoothstep(reach-1.,reach,nearest);
                    coverage = max(coverage,support);
                    float w = support*sqrt(count)/(1.+dot(dir,dir));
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
                dir.y += emitterRise(modelEmitterKind(id));
                float r2 = dot(dir,dir);
                float cosine = max(0.,dot(n,dir))*inversesqrt(max(.0001,r2));
                direct += colour*(visibility*count*cosine*lampIntensity(power/15.,r2+spread));
            }
        }
    }
    if (areaWeight>0.) direct += coverage*moltenSum/areaWeight*lampFalloff(max(.77,12.075*(1.-blockLight)-.205));
    return direct*smoothstep(0.,.12,blockLight);
}
