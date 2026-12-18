// Index extracted columns by position so wind can move a drop across biome boundaries.
layout(std430,binding=141) buffer WeatherGrid { uint precipitationType[]; };

int weatherIndex(ivec2 cell) {
    ivec2 local = cell-ivec2(floor(eye.xz))+rainRadius;
    int width = 2*rainRadius+1;
    if (any(greaterThanEqual(uvec2(local),uvec2(width)))) return -1;
    return local.y*width+local.x;
}
