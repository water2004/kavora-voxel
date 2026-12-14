#version 450
#pragma shader_stage(fragment)

layout(binding=27) uniform sampler2D blockAtlas;
layout(location=0) in vec2 uv;
layout(location=1) flat in uvec4 material;
layout(location=2) in vec3 relative;
layout(location=0) out uvec2 gbuffer;

void main() {
    vec2 size = vec2(textureSize(blockAtlas,0));
    vec2 dx = dFdx(uv)*size, dy = dFdy(uv)*size;
    if (dot(relative,relative)<1.) discard;
    vec2 lo = unpackUnorm2x16(material.x), hi = unpackUnorm2x16(material.y);
    vec2 major = dot(dx,dx)>dot(dy,dy) ? dx : dy;
    float spread = max(1.,length(major));
    float area = abs(dx.x*dy.y-dx.y*dy.x);
    float minor = max(1.,area/spread);
    bool oblique = spread>1.55*minor;
    float mip = max(0.,log2(max(minor,oblique ? .5*spread : spread))-.38);
    mip = min(mip,float(textureQueryLevels(blockAtlas)-1));
    vec2 border = min((hi-lo)*.5,.51*exp2(ceil(mip))/size);
    vec2 a = lo+border, b = hi-border;
    // Integrate the texel edge over the pixel only. When zoomed far
    // enough for a texel to cover several pixels its interior stays crisp.
    vec2 width = clamp(abs(dx)+abs(dy),vec2(.05),vec2(1.));
    vec2 tex = uv*size;
    vec2 at = (floor(tex)+.5+clamp((fract(tex)-.5)/width,vec2(-.5),vec2(.5)))/size;
    vec2 stepUv = oblique ? .25*major/size : vec2(0.);
    vec4 texel = textureLod(blockAtlas,clamp(at-stepUv,a,b),mip);
    if (oblique) texel = .5*(texel+textureLod(blockAtlas,clamp(at+stepUv,a,b),mip));
    uint kind = (material.z>>15)&15u;
    // Keep the clear pane open and rasterize the frame and the bright
    // parts of stained glass. No opaque stand-in behind a rejected leaf.
    if (texel.a<(kind==5u ? .52 : kind==4u ? .43 : .38)) discard;
    uint rgb = material.w;
    vec3 tint = vec3((rgb>>11)&31u,(rgb>>5)&63u,rgb&31u)/vec3(31.,63.,31.);
    float open = float(rgb>>16)/15.;
    gbuffer = uvec2(packUnorm4x8(vec4(texel.rgb*tint,open)),material.z);
}
