#ifndef KV_WEATHER
#define KV_WEATHER
// Columns as extracted by the game. World-space integer endpoints, texture
// offsets in repeats, and packed block/sky light. Rain precedes snow.
struct WeatherColumn { ivec2 xz; int bottom,top; vec2 uv; uint light,pad; };
layout(std430,binding=KV_INPUT_SCENE_PRECIPITATION) readonly buffer PrecipitationColumns {
    uint rainCount,snowCount;
    int weatherRadius;
    float weatherIntensity;
    WeatherColumn columns[];
};
#endif
