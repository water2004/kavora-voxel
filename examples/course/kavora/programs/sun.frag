layout(location=0) in vec2 uv;
layout(location=1) flat in uint handle;
layout(location=2) flat in float cutoff;
#ifdef DYNAMIC
#include "api/model_textures.glsl"
#else
layout(binding=KV_INPUT_GAME_BLOCKS) uniform sampler2D atlas;
#endif
void main() {
#ifdef DYNAMIC
    float a=modelSampleLod(handle,uv,0.,vec4(1.)).a;
#else
    float a=texture(atlas,uv).a;
#endif
    if (a<cutoff) discard;
}
