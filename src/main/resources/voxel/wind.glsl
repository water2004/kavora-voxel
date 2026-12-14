// The complex lanes encode height + i*vertical speed and slope.x + i*slope.z.
const float tauWave = 6.28318530718;
const int FFT_SIZE = 128;
#include "fft.glsl"

int windResult;
void inverseLine(vec4 first, vec4 second) {
    stages[indexInLine()] = first;
    stages[indexInLine()+FFT_SIZE/2] = second;
    windResult = inverseFFT();
}

vec4 transformed(int i) { return stages[windResult+i]; }
