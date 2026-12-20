// Integrate exp(-max(height,0)/scale) along a straight segment. Split
// at sea level before integrating so a descending path through a valley
// does not extrapolate an exponential profile underground.
float hazeColumn(float start,float finish,float distance) {
    float low=min(start,finish)-64., high=max(start,finish)-64.;
    float fraction=clamp(-low/max(.0001,high-low),0.,1.);
    float dh=(max(0.,high)-max(0.,low))/quality.haze_height;
    float mean=dh<.01 ? 1.-.5*dh : (1.-exp(-dh))/dh;
    return distance*mix(exp(-max(0.,low)/quality.haze_height)*mean,1.,fraction);
}

// Apply the remaining low-altitude aerosol to a radiance that already
// includes atmospheric scattering. Only the eye path has a froxel prefix.
vec3 beyondFroxels(vec3 a,vec3 ray,float meters,float fromHeight,bool reflected) {
    float prefix=reflected ? 0. : 124.;
    if (meters<=prefix || quality.fog<=0.) return a;
    float mass=hazeColumn(fromHeight+prefix*ray.y,fromHeight+meters*ray.y,meters-prefix);
    float dawn = smoothstep(-.13,.03,solar.y)*(1.-smoothstep(.17,.56,solar.y));
    vec4 climate=viewerClimate();
    float transmission = exp(-quality.fog*mass*(hazeDensity(climate,weather)+.00065*quality.morning_mist*dawn));
    // A horizontal band of pure sky colour makes successive ridges
    // disappear into each other. The lower atmosphere also sees the land.
    vec3 horizon=skyAir(ray,solar,weather);
    float land=1.-smoothstep(-.4,.14,ray.y);
    vec3 source=mix(horizon,airDiffuse()*.78,land*.48)*hazeTint(climate);
    return mix(source,a,transmission);
}
