ivec4 labEntry(int i) {
    int width=textureSize(u_LabIndex,0).x;
    return ivec4(texelFetch(u_LabIndex,ivec2(i&(width-1),i/width),0));
}

// Root and child addresses are packed four per texel. A negative entry
// selects a finer tile. Each descent halves the remaining pixel extent.
int labMaterial(ivec2 pixel) {
    ivec3 info=labEntry(0).xyz;
    ivec2 tile=pixel/info.x;
    int at=tile.x+tile.y*info.y;
    int id=labEntry(info.z+(at>>2))[at&3];
    for (int halfSize=info.x>>1; id<0; halfSize>>=1) {
        ivec2 quadrant=(pixel & halfSize);
        int child=int(quadrant.x!=0)+2*int(quadrant.y!=0);
        id=labEntry(info.z+((-id)>>2))[child];
    }
    return id;
}
