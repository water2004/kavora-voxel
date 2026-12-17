// The original shader ran with the game's lightmap and blend state. Recover
// linear premultiplied color without treating an already lit draw as albedo.
layout(binding=KV_BIND_FORWARD_COLOR) uniform sampler2D forwardColor;
layout(binding=KV_BIND_FORWARD_DEPTH) uniform sampler2D forwardDepth;

vec3 forwardRadiance(vec3 color) {
    return color*color;
}

vec4 forwardAt(ivec2 p) {
    return hasMaterials ? texelFetch(forwardColor,p,0) : vec4(0.);
}

float forwardCoverage(ivec2 p) {
    vec4 layer = forwardAt(p);
    return max(max(layer.r,layer.g),max(layer.b,layer.a));
}

#ifdef FORWARD_COMPOSITE
vec3 composeForward(ivec2 p,vec3 background,float surfaceZ,vec3 transmission,bool water,float distanceToSurface) {
    vec4 layer = forwardAt(p);
    if (!any(greaterThan(layer,vec4(0.)))) return background;
    float z = texelFetch(forwardDepth,p,0).r;
    // Depth-read-only effects leave the opaque depth unchanged. Do not
    // attach them to a wall behind the effect or infer a water surface.
    bool writesDepth = z>texelFetch(solidDepth,p,0).r;
    vec3 visibility = vec3(1.);
    if (writesDepth && z<surfaceZ) {
        visibility = transmission;
        if (water) {
            float range = length(reconstruct(pixelUv(p),z));
            visibility = exp(-WATER_EXTINCTION*max(0.,range-distanceToSurface));
        }
    }
    float a = layer.a;
    vec3 straight = layer.rgb/max(a,1./255.);
    vec3 light = a>0. ? forwardRadiance(min(vec3(1.),straight))*a
                      + forwardRadiance(max(vec3(0.),layer.rgb-a)) : forwardRadiance(layer.rgb);
    return background*(1.-a*visibility) + light*visibility;
}
#endif
