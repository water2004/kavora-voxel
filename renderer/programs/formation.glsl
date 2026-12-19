layout(binding=69) uniform sampler3D cloudBodyTex; // ground mist and End sky
layout(binding=71) uniform sampler2D cloudWeatherTex;

float cloudCurvature(float mu) {
    return max(1e-9,(1.-mu*mu)/(2.*6371000.));
}

// Solve y(t) = y(0)+mu*t+curvature*t^2 for a bounded spherical deck.
// Handle observers in, below or above the layer, including a tangent flight.
vec2 cloudLimits(float y, float mu, float curvature, float thickness, float reach) {
    vec2 delta = vec2(-y,thickness-y);
    vec2 q = vec2(mu*mu)+4.*curvature*delta;
    if (q.y<0. || (y>thickness && mu>=0.)) return vec2(0.);
    vec2 roots = sqrt(max(vec2(0.),q));
    float t0 = 0., t1 = 0.;
    if (mu>=0.) {
        vec2 t = 2.*delta/max(vec2(1e-7),mu+roots);
        t0 = max(0.,t.x);
        t1 = t.y;
    } else {
        t0 = max(0.,-2.*delta.y/(-mu+roots.y));
        t1 = (-mu+roots.y)/(2.*curvature);
        if (q.x>=0.) {
            // At grazing incidence two intervals may intersect the shell.
            // Keep both and let the density test discard the empty gap.
            float again = (-mu+roots.x)/(2.*curvature);
            if (y<0.) t0 = again;
            else if (again>=reach) t1 = min(t1,2.*y/(-mu+roots.x));
        }
    }
    return clamp(vec2(t0,t1),0.,reach);
}

// Orthographic projection onto the light plane centred on the observer.
// Camera-relative coordinates preserve the 65536 m weather wrap.
mat2x3 cloudPlane(vec3 light) {
    vec3 z = abs(light.z)<.98 ? vec3(0,0,1) : vec3(1,0,0);
    vec3 u = normalize(cross(light,z));
    return mat2x3(u,cross(light,u));
}
