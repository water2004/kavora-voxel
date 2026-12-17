// The same opaque receiver must be selected for visibility and shading.
int solidReceiver(ivec2 p,vec3 pos,vec4 base,vec4 data,out vec3 ns,out vec3 n) {
    int alpha = int(round(base.a*255.));
    // Banner patterns blend RGB only. Untagged opaque draws can also have a zero material nibble.
    bool actor = hasMaterials && alpha==242 && surfaceId(data)==0;
    int id = actor ? 16 : hasMaterials && alpha<=240 ? solidSurfaceId(data) : 0;
    ns = id != 0 ? decodeNormal(data.xy) : surfaceNormal(solidDepth,p,pos);
    n = geometricNormal(data,id,ns);
    return id;
}

bool foliageReceiver(int id,uvec2 block) {
    return id==2 || id==10 || (id==0 && (worldKind(block)==4u || worldKind(block)==7u));
}
