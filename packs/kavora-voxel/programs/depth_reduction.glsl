// Reverse Z maxima. Each group reduces a 16×16 block of the previous
// level. SPAN reads HIZ's 16-pixel tiles after a compute barrier.
shared float nearest[64];

float depthTap(ivec2 p,int base) {
    if (base==0) return texelFetch(solidDepth,min(p,screen-1),0).r;
    ivec2 size = (screen+15)/16;
    return texelFetch(hierarchyTex,min(p,size-1)+shelf(4),0).r;
}

void reduceDepth(int base) {
    ivec2 me = ivec2(gl_LocalInvocationID.xy);
    ivec2 tile = ivec2(gl_GlobalInvocationID.xy);
    ivec2 p = tile*2;
    float z = max(max(depthTap(p,base),depthTap(p+ivec2(1,0),base)),
                  max(depthTap(p+ivec2(0,1),base),depthTap(p+ivec2(1),base)));
    if (base==0 || all(lessThan(tile,(screen+31)/32)))
        imageStore(hierarchyImage,tile+shelf(base+1),vec4(z));
    int index = me.x + me.y*8;
    nearest[index] = z;
    for (int level=2;level<=4;level++) {
        int i = 1<<(level-2);
        barrier();
        if (((me.x|me.y)&(i*2-1))==0) {
            z = max(max(z,nearest[index+i]),max(nearest[index+8*i],nearest[index+9*i]));
            // No other writer reads this invocation's entry in this reduction.
            nearest[index] = z;
            ivec2 at = tile/(i*2);
            if (base==0 || all(lessThan(at,(screen+32*i*2-1)/(32*i*2))))
                imageStore(hierarchyImage,at+shelf(base+level),vec4(z));
        }
    }
}
