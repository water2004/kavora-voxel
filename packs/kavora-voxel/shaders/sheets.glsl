bool isSheet(uvec2 v) { return (v.x&0x10000u)!=0u; }

// Only the low 12 bits of the position seed (bits 16..27 of the
// polynomial) are needed, so 32-bit wrapping arithmetic is sufficient.
vec3 plantOffset(ivec3 cell, vec2 range) {
    ivec3 xyz = cell+originFrame.xyz;
    uint a = uint(xyz.x)*3129871u ^ uint(xyz.z)*116129781u;
    uint seed = (a*a*42317861u+a*11u)>>16u;
    vec3 f = vec3((uvec3(seed)>>uvec3(0,4,8))&15u)/15.;
    vec2 xz = clamp(.5*f.xz-.25,-range.xx,range.xx);
    return vec3(xz.x,(f.y-1.)*range.y,xz.y);
}

bool sheetHit(uvec2 v,ivec3 cell,vec3 origin,vec3 d,float end,inout Hit h) {
    uint id = worldModel(v);
    int count = int((palette[id].info.z>>22u)&7u);
    vec2 offsets = unpackUnorm4x8(palette[id].boxes[0].y&0x7fffffffu).zw*(255./240.);
    vec3 o = origin-vec3(cell);
    if (offsets.x>0. || offsets.y>0.) o -= plantOffset(cell,offsets);
    float nearest = end;
    for (int i=0;i<count;i++) {
        uvec4 edges = palette[id].boxes[i>>1];
        uvec2 axis = (i&1)==0 ? edges.xy : edges.zw;
        vec4 line = unpackUnorm4x8(axis.x)*(255./240.);
        vec2 ab = line.zw-line.xy;
        vec2 n = vec2(ab.y,-ab.x);
        float cosine = dot(n,d.xz);
        if (abs(cosine)<.0001) continue;
        float t = dot(n,line.xy-o.xz)/cosine;
        if (t<h.t || t>=nearest) continue;
        vec3 local = o+t*d;
        vec2 y = unpackUnorm4x8(axis.y).xy*(255./240.);
        vec2 f = vec2(dot(local.xz-line.xy,ab)/dot(ab,ab),(local.y-y.x)/max(.001,y.y-y.x));
        if (any(greaterThan(abs(f-.5),vec2(.5)))) continue;
        // The opposite face repeats the sprite along the reversed edge.
        if (cosine<0.) f.x = 1.-f.x;
        uvec4 region = palette[id].uv[i>>1];
        uvec2 bounds = (i&1)==0 ? region.xy : region.zw;
        vec2 a = unpackUnorm2x16(bounds.x)*(65535./32768.);
        vec2 b = unpackUnorm2x16(bounds.y)*(65535./32768.);
        vec2 size = textureSize(blockAtlas,0);
        vec2 scale = max(vec2(length(ab),y.y-y.x),vec2(1e-5));
        float span = pixelSpan(length(origin-eye+t*d));
        float lod = atlasMip(abs(a-b)/scale,span);
        vec2 margin = min(abs(a-b)*.5,.51*exp2(ceil(lod))/size);
        vec2 uv = clamp(mix(a,b,f),min(a,b)+margin,max(a,b)-margin);
        vec4 texel = textureLod(blockAtlas,uv,lod);
        if (texel.a<.5) continue;
        nearest = t;
        h.sheet = texel.rgb;
        if ((axis.y&0x80000000u)!=0u) h.sheet *= unpackUnorm4x8(palette[id].info.y).rgb;
        h.normal = normalize(vec3(n.x,0.,n.y))*(-sign(cosine));
    }
    if (nearest>=end) return false;
    if (worldKind(v)==3u) h.wet += nearest-h.t;
    h.t = nearest;
    h.data = v;
    return true;
}
