#include "actor_visibility.glsl"
#include "ridge.glsl"
#include "terrain_sun.glsl"

// Solar and lunar directions lie in world XY in the 26.3 Overworld.
// Use the orthogonal heading in XY and exact Z to index light columns.
// Quantized, unsigned, 1/384 m. 65535 is farther than the entire clip.
layout(binding=44,rgba16ui) uniform uimage2D shadowAtlas;
layout(binding=97,rgba32ui) uniform uimage2D sunPool;
const float shadowUnits = 384.;

vec3 shadowSpace(vec3 p,vec3 lightDir) {
    vec2 off = p.xy - vec2(64.,32.);
    return vec3(72.+dot(off,vec2(lightDir.y,-lightDir.x)),p.z,72.-dot(off,lightDir.xy));
}

uint packVisibility(vec3 tr) {
    uvec3 c = uvec3(round(sqrt(clamp(tr,vec3(0.),vec3(1.)))*vec3(31.,63.,31.)));
    return c.x | (c.y<<5u) | (c.z<<11u);
}

vec3 unpackVisibility(uint word) {
    vec3 c = vec3((uvec3(word)>>uvec3(0,5,11))&uvec3(31,63,31))/vec3(31.,63.,31.);
    return c*c;
}

// Both caches describe the same three depths. Convert the compact
// local encoding before applying the common receiver-plane filter.
SunColumn readColumn(ivec2 q,bool paged) {
    uvec4 entry;
    vec3 z;
    if (paged) {
        entry=imageLoad(sunPool,q);
        z=uintBitsToFloat(entry.xyz);
    } else {
        entry=imageLoad(shadowAtlas,clamp(q,ivec2(0),imageSize(shadowAtlas)-1));
        z=vec3(entry.xyz)/shadowUnits;
    }
    return SunColumn(z.x,z.y,z.z,unpackVisibility(entry.w));
}

vec3 evaluateColumn(SunColumn col,float depth) {
    if (depth>col.solid) return vec3(0.);
    if (depth<=col.first) return vec3(1.);
    if (depth>=col.last) return col.through;
    float fraction=(depth-col.first)/(col.last-col.first);
    return pow(max(col.through,vec3(.0001)),vec3(fraction));
}

float shadowDensity() { return float(imageSize(shadowAtlas).y)/128.; }

vec3 columnVisibility(vec3 p,vec3 lightDir) {
    vec3 c = shadowSpace(p,lightDir);
    ivec2 texel = ivec2(floor(c.xy*shadowDensity()));
    if (any(greaterThanEqual(uvec2(texel),uvec2(imageSize(shadowAtlas))))) return vec3(1.);
    vec3 tr=evaluateColumn(readColumn(texel,false),c.z-.004);
    return inEnd ? tr*ridgeBeyondLocal(p,lightDir) : tr;
}

// A neighbouring light ray can hit the same plane metres closer to
// the sun at grazing incidence. Clipping that negative offset produces
// one false shadow stripe per shadow texel. Never move the comparison
// behind the plane. Limit only extrapolation away from the light.
float receiverDepth(float center,vec2 slope,vec2 offset,float density) {
    return center+min(dot(slope,offset),length(offset))/density-.008;
}

vec3 filterShadow(vec3 p,vec3 n,vec3 lightDir,ivec2 at,vec2 f,float depth,float density,bool paged) {
    float angle = dot(n,lightDir);
    vec2 tangent = vec2(dot(n.xy,vec2(lightDir.y,-lightDir.x)),n.z);
    vec2 slope = angle==0. ? vec2(0.) : tangent/angle;
    vec3 sum = vec3(0.);
    float nearest = 8., occluded = 0., spread = 0.;
    for (int i=0;i<4;i++) {
        ivec2 offset = ivec2(i&1,i>>1);
        vec2 uv = vec2(offset)-f;
        vec2 w = 1.-abs(uv);
        SunColumn entry = readColumn(at+offset,paged);
        float receiver = receiverDepth(depth,slope,uv,density);
        float separation = receiver-entry.solid;
        if (separation>0.) {
            nearest = min(nearest,separation);
            occluded += w.x*w.y;
        }
        // Use the first attenuating layer for leaves and coloured glass.
        // Interpolate the radius as well as visibility across texels.
        float blocker = min(entry.solid,entry.first);
        spread += w.x*w.y*clamp((receiver-blocker)*density*SUN_RADIUS,0.,1.5);
        sum += (w.x*w.y)*evaluateColumn(entry,receiver);
    }
    // Stable receiver-plane filter for resolved penumbrae. Begin with
    // the original bilinear footprint. Extend its tent by up to one texel.
    if (spread>.45 && !inEnd) {
        float radius = 1.+smoothstep(.45,1.5,spread);
        vec3 soft = vec3(0.);
        float mass = 0.;
        for (int i=0;i<16;i++) {
            ivec2 offset = ivec2(i&3,i>>2)-1;
            vec2 uv = vec2(offset)-f;
            vec2 w = max(vec2(0.),radius-abs(uv));
            float weight = w.x*w.y;
            if (weight<=0.) continue;
            float receiver = receiverDepth(depth,slope,uv,density);
            soft += weight*evaluateColumn(readColumn(at+offset,paged),receiver);
            mass += weight;
        }
        sum = soft/mass;
    }
    // Fixed-size PCF over-blurs contacting objects. Use exact, short
    // visibility near a mixed edge and keep the colour of the open taps.
    float contactWeight = 1.-smoothstep(16.,27.,length(p-eye));
    if (!paged && occluded>.0001 && occluded<.9999 && nearest<3.4 && contactWeight>0.) {
        Hit contact = trace(p,lightDir,4,true);
        vec3 hard = worldKind(contact.data)==0u ? min(vec3(1.),sum/(1.-occluded)) : vec3(0.);
        sum = mix(sum,hard,contactWeight*(1.-smoothstep(.35,3.4,nearest)));
    }
    return sum;
}

vec3 filteredShadow(vec3 p,vec3 n,vec3 lightDir) {
    vec3 c=shadowSpace(p,lightDir);
    float density=shadowDensity();
    vec2 texel=c.xy*density-.5;
    vec3 sum=filterShadow(p,n,lightDir,ivec2(floor(texel)),fract(texel),c.z,density,false);
    if (inEnd) sum*=ridgeBeyondLocal(p,lightDir);
    return sum*actorVisibility(p,n,lightDir);
}

#ifdef RAY_SHADOWS
// The receiver pass resolves terrain alone. Actors and moving cloud
// shadows remain independent and never enter the terrain history.
#include "ray_signal.glsl"
vec3 terrainShadow(vec3 p,vec3 n,vec3 L) {
    return imageLoad(sunSignal,ivec2(gl_GlobalInvocationID.xy)).rgb;
}

vec3 surfaceShadow(vec3 p,vec3 n,vec3 L,float local,bool secondary) {
    return terrainShadow(p,n,L)*actorVisibility(p,n,L);
}
#else
#include "sun_pages.glsl"

vec3 surfaceShadow(vec3 p,vec3 n,vec3 L,float local,bool secondary) {
    vec3 tr=vec3(1.);
    if (local<1.) tr=secondary ? terrainBeam(p,L) : terrainShadow(p,n,L);
    if (local>0.) {
        vec3 cached=secondary ? columnVisibility(p,L) : filteredShadow(p,n,L);
        tr=mix(tr,cached,local);
    }
    return tr;
}
#endif
