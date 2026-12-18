layout(binding=5) uniform sampler2D air;
layout(binding=7) uniform sampler2D light;
layout(binding=8,rgba8) uniform writeonly image2D display;
vec3 glowAt(vec2 uv) {
    vec2 texel=1./vec2(textureSize(light,0));
    vec3 sum=vec3(0.);
    float total=0.;
    for (int y=-3;y<=3;y++) for (int x=-3;x<=3;x++) {
        vec2 o=vec2(x,y);
        float weight=exp(-.31*dot(o,o));
        sum+=textureLod(light,uv+o*texel,0.).rgb*weight;
        total+=weight;
    }
    return sum/total;
}
layout(binding=60) uniform sampler2D meter;
vec3 film(vec3 c) {
    float stops = texelFetch(meter, ivec2(0), 0).r;
    vec3 x = c * exposure * exp2(stops * adaptation) * 0.84;
    vec3 mapped=clamp((x*(2.51*x+.03))/(x*(2.43*x+.59)+.14),0.,1.);
    float y=luma(mapped);
    vec3 split=mix(vec3(.83,.98,1.08),vec3(1.12,.99,.84),smoothstep(.04,.76,y));
    // Desaturate intense single-channel primaries before warming the highlights.
    vec3 balanced=mix(vec3(y),mapped,.81)*split;
    return mix(c,balanced,grade);
}
layout(binding=KV_BIND_HAND) uniform sampler2D handLayer;
layout(binding=25,rgba8) uniform writeonly image2D foreground;
