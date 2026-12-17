bool inLocalVolume(ivec3 local) {
    return worldContains(local);
}

bool editedSection(ivec3 local) {
    if (!inLocalVolume(local)) return false;
    int index=worldPage(local);
    return (editedPages[index>>7][(index>>5)&3]&(1u<<(index&31)))!=0u;
}
