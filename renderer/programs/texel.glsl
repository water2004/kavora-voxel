// Integrate the magnified pixel over the texel. Raster and ray footprints
// differ, but crossing a screen edge must not change the texture filter.
vec2 filteredTexel(vec2 pixel,vec2 footprint) {
    vec2 center = floor(pixel) + .5;
    vec2 weight = sign(pixel-center) * max(vec2(0.), .5 - (.5-abs(pixel-center))/max(footprint,vec2(1e-5)));
    return mix(center+weight, pixel, smoothstep(vec2(.6), vec2(1.), footprint));
}

// A close-up height proxy for opaque, axis-aligned blocks. No CTM metadata
// required. Sample the live atlas at LOD 0 only under magnification. The one-texel
// gutter supplied by Stitcher covers the 2x2 footprint of ordinary block sprites.
bool addRelief(sampler2D atlas, inout vec3 n, uint id, vec2 du, vec2 dv, vec3 dx, vec3 dy, vec2 uv) {
    if (id!=1u && id!=11u && id!=12u && id!=13u && (id<19u || id>23u) &&
            id!=25u && id!=26u && id!=27u && id!=28u && id!=29u && id!=31u) return false;
    if (dot(abs(n),vec3(1.))>1.00001) return false;
    vec2 size = vec2(textureSize(atlas,0));
    float extent = max(length(du*size),length(dv*size));
    if (extent>=.9) return false;
    float det = du.x*dv.y - du.y*dv.x;
    if (abs(det)<1e-20) return false;
    vec3 t = dx*dv.y-dy*du.y;
    vec3 b = dy*du.x-dx*dv.x;
    if (min(dot(t,t),dot(b,b))<1e-28) return false;
    t = normalize(t)*sign(det);
    b = normalize(b)*sign(det);
    // Gather order: (01,11,10,00). Smoothstep interpolation makes each
    // derivative settle continuously to zero at neighbouring texel centres.
    vec4 h = textureGather(atlas,uv,1);
    vec2 f = fract(uv*size-.5);
    vec2 w = f*f*(3.-2.*f);
    vec2 g = vec2(mix(h.z-h.w,h.y-h.x,w.y),mix(h.x-h.w,h.y-h.z,w.x))*6.*f*(1.-f);
    float strength = id==11u ? .14 : id==19u ? .40 : id==13u ? .24 : .30;
    if (id==12u || id==29u || (id>=20u && id<=26u)) strength = .095;
    float fade = 1.-smoothstep(.28,.9,extent);
    vec2 slope = clamp(g*strength,vec2(-.11),vec2(.11))*fade;
    n = normalize(n-t*slope.x-b*slope.y);
    return true;
}
