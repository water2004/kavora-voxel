// The 192 samples of a complete line belong to one workgroup. Reading
// every texel before the first barrier makes the two scans safe in place.
// Integrate the projected square source with fractional boundary cells.
layout(binding=72,rgba16f) uniform coherent image2D shadowPlane;
shared vec4 prefix[193];

vec4 integral(float at) {
    int i = min(191,int(at));
    return mix(prefix[i],prefix[i+1],at-float(i));
}

vec4 shadowAverage(float center,float radius) {
    float a = max(0.,center-radius), b = min(192.,center+radius);
    return (integral(b)-integral(a))/(b-a);
}

void main() {
    float sine = mainLight().y;
    if (sine<=.04) return;
    int lane = int(gl_LocalInvocationIndex);
    int line = int(gl_WorkGroupID.x);
    int first = 3*lane;
    ivec2 stepDir = ALONG_X ? ivec2(1,0) : ivec2(0,1);
    ivec2 p = first*stepDir + line*stepDir.yx;
    vec4 a = imageLoad(shadowPlane,p);
    vec4 b = a+imageLoad(shadowPlane,p+stepDir);
    vec4 sum = b+imageLoad(shadowPlane,p+2*stepDir);
    memoryBarrierImage();
    if (lane==0) prefix[0] = vec4(0.);
    prefix[first+3] = sum;
    barrier();
    for (int offset=1;offset<64;offset*=2) {
        if (lane>=offset) sum += prefix[first+3-3*offset];
        barrier();
        prefix[first+3] = sum;
        barrier();
    }
    vec4 prior = prefix[first];
    prefix[first+1] = prior+a;
    prefix[first+2] = prior+b;
    barrier();

    // Radii on the plane perpendicular to the light. The first channel
    // spans from sea level to the lower deck, the others start inside it.
    float m = SUN_RADIUS/(sine*CLOUD_PITCH);
    float ground = (CLOUD_BASE-64.+128.)*m;
    float aloft = max(.5,192.*m);
    for (int i=0;i<3;i++) {
        float u = float(first+i)+.5;
        vec4 visibility = vec4(shadowAverage(u,ground).r,shadowAverage(u,aloft).gba);
        imageStore(shadowPlane,p+i*stepDir,clamp(visibility,0.,1.));
    }
}
