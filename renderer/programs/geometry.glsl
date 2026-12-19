vec3 difference(sampler2D depths,vec3 center, ivec2 p, ivec2 stepPx) {
    ivec2 a = clamp(p+stepPx,ivec2(0),screen-1);
    ivec2 b = clamp(p-stepPx,ivec2(0),screen-1);
    vec3 v = reconstruct(pixelUv(a),texelFetch(depths,a,0).r)-center;
    vec3 w = center-reconstruct(pixelUv(b),texelFetch(depths,b,0).r);
    // A clamped neighbour coincides with the center at the viewport edge.
    if (a==p) return w;
    if (b==p) return v;
    return dot(v,v)<dot(w,w) ? v : w;
}

vec3 surfaceNormal(sampler2D depths,ivec2 p,vec3 pos) {
    vec3 dx = difference(depths,pos,p,ivec2(1,0));
    vec3 dy = difference(depths,pos,p,ivec2(0,1));
    vec3 n = cross(dx,dy);
    if (dot(n,n)<1e-18) return -normalize(pos-eyeDisplacement());
    n = normalize(n);
    return dot(n,pos)>0. ? -n : n;
}
