// Primary rays stop at rasterized terrain, the open water surface, or
// a registered hit from HORIZON. Transparent panes transmit their opaque
// background and are applied on the eye side of the clouds by WATER.
float cloudEndpoint(ivec2 pixel,float tag) {
    float z=texelFetch(solidDepth,pixel,0).r;
    float front=texelFetch(depthTex,pixel,0).r;
    if (front>z && hasMaterials && transparentSurfaceId(texelFetch(translucentMaterial,pixel,0))==14)
        z=front;
    if (z>0.) return min(CLOUD_SKY-32.,length(reconstruct(pixelUv(pixel),z)-eyeDisplacement()));
    return tag>=5.?clamp(tag-5.,0.,CLOUD_SKY-32.):CLOUD_SKY;
}

vec2 cloudOffset() {
    // Shift the ray lattice, not the world grid. Reconstruct uses the
    // same offset. No temporal dither if the player has disabled TAA.
    return temporalEnabled>.5 ? .84*(fract(vec2(.754877666,.569840291)*float(frameNumber&63)+.5)-.5) : vec2(0.);
}

float acceptEndpoint(float stop,vec2 meta) {
    // Separate disocclusions from changes behind the optically active
    // segment. A thin foreground object can never borrow a sky sample.
    float tol=3.+.06*min(stop,meta.y);
    float agree=1.-smoothstep(.35*tol,2.*tol,abs(stop-meta.y));
    float clear=meta.x>0.?smoothstep(1.08,1.52,min(stop,meta.y)/meta.x):0.;
    return max(agree,clear);
}
