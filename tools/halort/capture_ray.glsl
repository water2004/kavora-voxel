// Both the traced paths and the network inputs must see exactly the same ray.
vec3 captureRay(ivec2 p,ivec2 size) {
#ifdef PT_ENVIRONMENT
    return environmentRay(p,size);
#else
    vec2 uv=(vec2(p)+.5)/vec2(size);
#ifdef PT_FORWARD
    // Orient a narrow crop at the emitter. Vary pixel pitch between the
    // half- and full-resolution cloud views at 1080p and 70 degrees FOV.
    vec3 light=solar.y<-.07 ? -solar : solar;
    vec3 right=vec3(0.,0.,1.);
    float rows=mix(540.,1080.,fract(secondsNow*.61803399));
    vec2 delta=(uv-.5)*vec2(size)*(2.*tan(radians(35.))/rows);
    return normalize(light+delta.x*right+delta.y*cross(right,light));
#else
    return viewRay(uv-jitterPixels.xy/vec2(screen));
#endif
#endif
}
