// Pack 2-pixel blocks above 4, 8, 16, then a vertical strip for
// 32..256. Dimensions are multiples of the number of 16×16 tiles.
ivec2 shelf(int lod) {
    ivec2 g = (screen+15)>>4;
    if (lod==1) return ivec2(0);
    if (lod>4) return ivec2(7,lod+3)*g;
    return ivec2(8-(32>>lod),8)*g;
}
