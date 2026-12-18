ivec3 waterAddress(ivec3 localCell) {
    int index = worldCellIndex(localCell);
    return ivec3(index & 63, (index >> 6) & 63, index >> 12);
}
