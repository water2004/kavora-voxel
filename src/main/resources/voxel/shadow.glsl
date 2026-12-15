#include "actor_visibility.glsl"
#include "ridge.glsl"

// Solar and lunar directions lie in world XY in the 26.3 Overworld.
// Use the orthogonal heading in XY and exact Z to index light columns.
// Quantized, unsigned, 1/384 m. 65535 is farther than the entire clip.
layout(binding=44,rgba16ui) uniform uimage2D shadowAtlas;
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

vec3 evaluateColumn(uvec4 entry, float depth) {
    float z = depth*shadowUnits;
    if (float(entry.x)<z) return vec3(0.);
    if (float(entry.y)>=z) return vec3(1.);
    vec3 tr = unpackVisibility(entry.w);
    if (float(entry.z)<=z) return tr;
    float fraction = (z-float(entry.y))/max(float(entry.z)-float(entry.y),1.);
    return pow(max(tr,vec3(.0001)),vec3(fraction));
}

float shadowDensity() { return float(imageSize(shadowAtlas).y)/128.; }

vec3 columnVisibility(vec3 p,vec3 lightDir) {
    vec3 c = shadowSpace(p,lightDir);
    ivec2 texel = ivec2(floor(c.xy*shadowDensity()));
    if (any(greaterThanEqual(uvec2(texel),uvec2(imageSize(shadowAtlas))))) return vec3(1.);
    return evaluateColumn(imageLoad(shadowAtlas,texel),c.z-.004)*ridgeBeyondLocal(p,lightDir);
}

// A neighbouring light ray can hit the same plane metres closer to
// the sun at grazing incidence. Clipping that negative offset produces
// one false shadow stripe per shadow texel. Never move the comparison
// behind the plane. Limit only extrapolation away from the light.
float receiverDepth(float center,vec2 slope,vec2 offset,float density) {
    return center+min(dot(slope,offset),length(offset))/density-.008;
}

vec3 filteredShadow(vec3 p,vec3 n,vec3 lightDir) {
    vec3 c = shadowSpace(p,lightDir);
    float density = shadowDensity();
    vec2 texel = c.xy*density-.5;
    ivec2 at = ivec2(floor(texel));
    vec2 f = fract(texel);
    float angle = dot(n,lightDir);
    vec2 tangent = vec2(dot(n.xy,vec2(lightDir.y,-lightDir.x)),n.z);
    vec2 slope = angle==0. ? vec2(0.) : tangent/angle;
    vec3 sum = vec3(0.);
    float nearest = 8., occluded = 0., spread = 0.;
    for (int i=0;i<4;i++) {
        ivec2 offset = ivec2(i&1,i>>1);
        vec2 uv = vec2(offset)-f;
        vec2 w = 1.-abs(uv);
        ivec2 q = clamp(at+offset,ivec2(0),imageSize(shadowAtlas)-1);
        uvec4 entry = imageLoad(shadowAtlas,q);
        float receiver = receiverDepth(c.z,slope,uv,density);
        float separation = receiver-float(entry.x)/shadowUnits;
        if (separation>0.) {
            nearest = min(nearest,separation);
            occluded += w.x*w.y;
        }
        // Use the first attenuating layer for leaves and coloured glass.
        // Interpolate the radius as well as visibility across texels.
        float blocker = float(min(entry.x,entry.y))/shadowUnits;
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
            ivec2 q = clamp(at+offset,ivec2(0),imageSize(shadowAtlas)-1);
            float receiver = receiverDepth(c.z,slope,uv,density);
            soft += weight*evaluateColumn(imageLoad(shadowAtlas,q),receiver);
            mass += weight;
        }
        sum = soft/mass;
    }
    // Fixed-size PCF over-blurs contacting objects. Use exact, short
    // visibility near a mixed edge and keep the colour of the open taps.
    float contactWeight = 1.-smoothstep(16.,27.,length(p-eye));
    if (occluded>.0001 && occluded<.9999 && nearest<3.4 && contactWeight>0.) {
        Hit contact = trace(p,lightDir,4,true);
        vec3 hard = kind(contact.data)==0u ? min(vec3(1.),sum/(1.-occluded)) : vec3(0.);
        sum = mix(sum,hard,contactWeight*(1.-smoothstep(.35,3.4,nearest)));
    }
    return sum*actorVisibility(p,n,lightDir)*ridgeBeyondLocal(p,lightDir);
}
