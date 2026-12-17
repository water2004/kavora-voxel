bool inLocalVolume(ivec3 local) {
    return all(lessThan(uvec3(local),uvec3(128,64,128)));
}

bool editedSection(ivec3 local) {
    if (!inLocalVolume(local)) return false;
    ivec3 page=((local+originFrame.xyz)>>4)&ivec3(7,3,7);
    int index=page.x+8*page.z+64*page.y;
    return (editedPages[index>>7][(index>>5)&3]&(1u<<(index&31)))!=0u;
}
