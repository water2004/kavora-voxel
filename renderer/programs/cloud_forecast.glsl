layout(binding=71) uniform sampler2D cloudWeatherTex;

// Use three differently oriented spectra. Reduce the phase with integer
// arithmetic before converting to float, including for negative positions.
vec4 columnClimate(ivec2 b) {
    vec2 origin=forecastOrigin();
    vec2 uv=vec2(b&32767)*(1./32768.)+origin;
    ivec2 a=ivec2(7*b.x-11*b.y,11*b.x+7*b.y);
    vec2 front=vec2(a&1048575)*(1./1048576.)+origin.yx;
    vec4 air=textureLod(cloudWeatherTex,uv+weatherDrift.xy,0.);
    vec4 region=textureLod(cloudWeatherTex,front-weatherDrift.zw,0.);
    vec4 cells=textureLod(cloudWeatherTex,uv.yx+weatherDrift.zw,0.);
    float moisture=.57*air.x+.43*region.x+.13*cells.z;
    float convection=.61*air.y+.39*cells.y+.16*region.w;
    float cover=.48*(cloudCover()-1.);
    // Stratiform water and vertical transport respond differently to rain.
    // Broad fronts and small cells influence both faces of the envelope.
    float rain=saturate(weather);
    float storm=saturate(thunderLevel);
    vec4 rag=textureLod(cloudWeatherTex,uv*8.-weatherDrift.xy*3.,0.);
    float ceiling=mix(1530.,835.,rain)-284.*storm;
    float lapse=365.*(air.y-.48)-230.*(region.x-.45)+94.*cells.w+175.*(rag.y-.51)+37.*rag.z;
    float base=clamp(ceiling+lapse+quality.deck_altitude+quality.rain_deck_altitude*rain,290.,2070.);
    float span=clamp(348.+84.*rain+169.*storm+
                     584.*(air.x-.44)+330.*(cells.y-.47)+91.*air.z+340.*(rag.x-.48)+98.*rag.w,67.,1140.);
    span=min(span*quality.deck_thickness*mix(1.,quality.rain_deck_thickness,rain),CLOUD_BASE+CLOUD_EXTENT-base);
    moisture+=cover+.22*rain+.23*storm;
    convection+=.6*cover+.11*rain+.39*storm;
    vec2 state=clamp(vec2(moisture,convection),0.,1.);
    return vec4(state,base,span);
}
