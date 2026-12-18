// Adapted from shaders/lib/grade.glsl. The option now arrives in pack.parameters.
vec3 softLight(vec3 color,bool sky,float rain,float intensity) {
    if (sky) return color;
    vec3 tint=mix(vec3(1.1,.96,.85),vec3(.80,.96,1.1),rain);
    return mix(color,color*tint,.01*intensity);
}
