// The half-rate ray at 2*tile can feed a neighbouring camera pixel.
// A camera pixel can address a ray just outside its own workgroup.
// Keep the filter radius and the conservative tile expansion together.
const float MAX_GLOSS_RADIUS = 14.;
layout(binding=143,r32ui) uniform uimage2D reflectionDemand;
shared uint requested;

bool coveredByWater(ivec2 p,float solidZ) {
    return hasMaterials && texelFetch(depthTex,p,0).r>solidZ &&
           transparentSurfaceId(texelFetch(translucentMaterial,p,0))==14;
}

// One flag per full-resolution lighting group. A half-resolution group
// covers two such tiles per axis. Rounding taps to even coordinates can
// extend the receiver footprint by one additional pixel.
bool needsReflection() {
    const int halo=int(ceil((MAX_GLOSS_RADIUS+1.)/8.));
    const int side=2+2*halo;
    int lane=int(gl_LocalInvocationIndex);
    if (lane==0) requested=0u;
    barrier();
    for (int i=lane;i<side*side;i+=int(gl_WorkGroupSize.x*gl_WorkGroupSize.y)) {
        ivec2 tile=ivec2(gl_WorkGroupID.xy)*2+ivec2(i%side,i/side)-halo;
        if (all(lessThan(uvec2(tile),uvec2(imageSize(reflectionDemand)))) &&
            imageLoad(reflectionDemand,tile).r!=0u) atomicOr(requested,1u);
    }
    barrier();
    return requested!=0u;
}
