// Periodic integer lattice, used only during procedural field generation.
uint lattice(ivec3 cell, int count, uint salt) {
    ivec3 wrapped = (cell + count) % count;
    uvec3 c = uvec3(wrapped);
    uint n = c.x*0x8da6b343u ^ c.y*0xd8163841u ^ c.z*0xcb1ab31fu ^ salt;
    n = (n^(n>>16))*0x7feb352du;
    n = (n^(n>>15))*0x846ca68bu;
    return n^(n>>16);
}

vec3 randomVector(uint n) {
    return vec3(uvec3(n,n>>10,n>>20)&1023u)*(1./1024.)+.5/1024.;
}
