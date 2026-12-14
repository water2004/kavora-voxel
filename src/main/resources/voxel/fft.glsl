// Stockham inverse FFT of two independent complex series. The caller
// writes one line into stages[0..FFT_SIZE) with Fourier series normalization.
// This transform is shared by the water surface and the weather spectrum.
const int FFT_LANES = int(gl_WorkGroupSize.x*gl_WorkGroupSize.y);
shared vec4 stages[2*FFT_SIZE];

int indexInLine() { return int(gl_LocalInvocationIndex); }

vec2 multiply(vec2 a, vec2 b) {
    return vec2(a.x*b.x-a.y*b.y,a.x*b.y+a.y*b.x);
}

int inverseFFT() {
    int from = 0;
    for (int span=1;span<FFT_SIZE;span*=2) {
        barrier();
        int to = from^FFT_SIZE;
        for (int j=indexInLine();j<FFT_SIZE/2;j+=FFT_LANES) {
            int k = j & (span-1);
            float phase = 3.14159265359*float(k)/float(span);
            vec2 w = vec2(cos(phase),sin(phase));
            vec4 a = stages[from+j];
            vec4 b = stages[from+j+FFT_SIZE/2];
            vec4 v = vec4(multiply(b.xy,w),multiply(b.zw,w));
            int dst = to+2*j-k;
            stages[dst] = a+v;
            stages[dst+span] = a-v;
        }
        from = to;
    }
    barrier();
    return from;
}
