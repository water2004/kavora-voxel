#ifndef WAVES_GLSL
#define WAVES_GLSL
float waveStrength(vec2 x) {
    float gust = .76+.16*sin(dot(x,vec2(.072,.053))-.45*secondsNow)+.08*cos(dot(x,vec2(-.13,.22))-.68*secondsNow);
    return (.69+1.05*weather*quality.storm_waves)*gust*quality.waves;
}
#endif
