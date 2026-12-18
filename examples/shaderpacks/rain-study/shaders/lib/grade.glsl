#define INTENSITY 60 // [0 30 60 100]
vec3 softLight(vec3 color,bool sky,float rain) {
    if (sky) return color;
    vec3 tint=mix(vec3(1.1,.96,.85),vec3(.80,.96,1.1),rain);
    return mix(color,color*tint,.01*float(INTENSITY));
}
