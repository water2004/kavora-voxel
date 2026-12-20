// NASA SVS Deep Star Maps 2020. See /sky/NOTICE.txt and tools/PackSky.java.
layout(binding=82) uniform sampler2D galacticBand;

float stellarVisibility(vec3 d) {
    float night = (1.-smoothstep(-.25,-.055,solar.y))*(1.-weather)*(1.-weather);
    float elevation = smoothstep(.007,.21,d.y);
    float moon = smoothstep(-.99936,-.994,dot(d,solar));
    return night*elevation*moon;
}

// Rotate both layers with Minecraft's celestial clock. The orientation at
// midnight is artistic. X points to the core, Y to the north galactic pole.
vec3 galacticDirection(vec3 d) {
    vec3 core = normalize(vec3(.98163,.488,.19081));
    vec3 east = normalize(vec3(-.19081,0.,.98163));
    vec3 north = normalize(cross(east,core)+.65*east);
    d.xy = mat2(-solar.y,-solar.x,solar.x,-solar.y)*d.xy;
    return vec3(dot(d,core),dot(d,north),dot(d,cross(core,north)));
}

vec3 milkyWay(vec3 g, float angle) {
    if (abs(g.y)>=.38268343) return vec3(0.);
    vec2 uv = .5+vec2(atan(g.z,g.x)*.159154943,-asin(g.y)*1.27323954);
    float edge = 1.-smoothstep(.28,.5,abs(uv.y-.5));
    // Angular footprint matches the source's 8192 samples per full circle.
    // Retrieve a broader band separately for a bounded local contrast boost.
    float lod = max(0.,log2(1303.797*angle)-.46);
    vec2 pair = textureLod(galacticBand,uv,lod).rg;
    float middle = textureLod(galacticBand,uv,max(1.6,lod)).r;
    float wide = textureLod(galacticBand,uv,max(4.45,lod)).r;
    float l = .5*pair.x*pair.x;
    float ratio = clamp((middle+.037)/(wide+.037),.55,1.53);
    float chroma = (pair.y-.28)/.45;
    vec3 colour = vec3(.83,.935,1.22)+chroma*vec3(.89,-.13,-.76);
    float radiance = max(0.,l-.002)*mix(.66,1.41,smoothstep(.075,.37,middle));
    return max(vec3(.17),colour)*quality.galaxy*edge*radiance*ratio/(1.+1.37*l);
}
