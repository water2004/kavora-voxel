// The atlas stores 48 spherical shells, ending at 124 m or 508 m in the End. Using radial
// distance keeps the integration length independent of FOV and screen UV.
layout(binding=42,rgba16f) uniform image2D fogAtlas;
layout(binding=43) uniform sampler2D fogTex;

const ivec2 fogLayout = ivec2(8,6);
const int fogSteps = 48;
ivec2 fogCells() { return (screen+int(quality.fog_pixel)-1)/int(quality.fog_pixel); }
ivec2 fogTile(int i) { return ivec2(i&7,i>>3); }

float fogOctaves() { return inEnd && !immersed ? 7. : 5.; }
float fogRange(float bin) { return 4.*(exp2((fogOctaves()/float(fogSteps))*bin)-1.); }
float fogLayer(float range) { return (float(fogSteps)/fogOctaves())*log2(1.+range*.25); }

vec4 fogSlice(vec2 xy,int i) {
    if (i<0) return vec4(0.,0.,0.,1.);
    vec2 size = fogCells();
    vec2 p = vec2(fogTile(i)) + clamp(xy*size,vec2(.5),size-.5)/size;
    return textureLod(fogTex,p/vec2(fogLayout),0.);
}

vec4 fogAt(vec2 uv,float range) {
    float layer = clamp(fogLayer(range),0.,float(fogSteps));
    int i = min(int(layer),fogSteps-1);
    return mix(fogSlice(uv,i-1),fogSlice(uv,i),layer-float(i));
}
