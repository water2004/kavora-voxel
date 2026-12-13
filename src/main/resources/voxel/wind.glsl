// 128-point Stockham inverse transform. The two complex lanes encode
// height + i*vertical speed and slope.x + i*slope.z. Forward coefficients
// use Fourier series normalization, so there is no final division by N.
const float tauWave = 6.28318530718;
shared vec4 stages[256];
int indexInLine() { return int(gl_LocalInvocationIndex); }

vec2 multiply(vec2 a, vec2 b) {
    return vec2(a.x*b.x-a.y*b.y,a.x*b.y+a.y*b.x);
}

void inverseLine(vec4 first, vec4 second) {
    int j = indexInLine();
    stages[j] = first;
    stages[j+64] = second;
    int from = 0;
    for (int span=1; span<128; span*=2) {
        barrier();
        int k = j & (span-1);
        float phase = (.5*tauWave*float(k))/float(span);
        vec2 w = vec2(cos(phase),sin(phase));
        vec4 a = stages[from+j];
        vec4 b = stages[from+j+64];
        vec4 v = vec4(multiply(b.xy,w),multiply(b.zw,w));
        from ^= 128;
        int dst = from+2*j-k;
        stages[dst] = a+v;
        stages[dst+span] = a-v;
    }
    barrier();
}

vec4 transformed(int i) { return stages[128+i]; }
