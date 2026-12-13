// Axial rectangle emitters on the same 16³ section lattice as the
// receivers. XYZ base, two extents, and an oriented normal fit in 31 bits.
const int LAVA_STRIDE = patches.length()/256;
const vec3 MOLTEN = vec3(1.92,.42,.048);

int lavaList(ivec3 cell) {
    ivec3 section = cell>>4;
    return LAVA_STRIDE*(section.x + 8*section.z + 64*section.y);
}

ivec3 lavaBase(uint code) {
    return ivec3((uvec3(code)>>uvec3(0,14,7))&uvec3(127,63,127));
}

ivec2 lavaSize(uint code) {
    return ivec2((uvec2(code)>>uvec2(20,24))&15u)+1;
}

// Remove only those hits integrated explicitly below. Small fragments
// outside the analytic budget still belong to the diffuse quadrature.
bool integratedFace(int list,ivec3 p,ivec3 normal) {
    int axis = normal.x!=0 ? 0 : normal.y!=0 ? 1 : 2;
    int a = (axis+1)%3, b = (axis+2)%3;
    uint face = uint(2*axis+int(normal[axis]>0));
    int count = int(patches[list]);
    for (int i=1;i<=count;i++) {
        uint code = patches[list+i];
        if ((code>>28u)!=face) continue;
        ivec3 delta = p-lavaBase(code);
        if (delta[axis]==0 && all(lessThan(uvec2(delta[a],delta[b]),uvec2(lavaSize(code))))) return true;
    }
    return false;
}

// Integrate 1/(h²+x²+y²) along one side. The three evaluations are
// the two ends of the other axis and its split at the probe's horizon.
vec3 edgeIntegral(vec3 x,vec2 y,float h) {
    vec3 inv = inversesqrt(x*x+h*h);
    return (atan(y.y*inv)-atan(y.x*inv))*inv;
}

void lavaIrradiance(int list,ivec3 cell,inout mat3 plus,inout mat3 minus) {
    int count = int(patches[list]);
    vec3 p = vec3(cell)+.5;
    for (int i=1;i<=count;i++) {
        uint code = patches[list+i];
        int axis = int(code>>29u);
        int a = (axis+1)%3, b = (axis+2)%3;
        bool positive = (code&(1u<<28u))!=0u;
        vec3 delta = vec3(lavaBase(code))-p;
        delta[axis] += positive ? 1. : 0.;
        float h = positive ? -delta[axis] : delta[axis];
        if (h<=0. || h>=32.) continue;
        vec2 lo = vec2(delta[a],delta[b]);
        vec2 size = vec2(lavaSize(code));
        vec2 hi = lo+size;
        vec2 split = clamp(vec2(0.),lo,hi);
        float r2 = h*h+dot(split,split);
        if (r2>=1024.) continue;
        // Approximate visibility separately. Bias a single shadow ray
        // toward the nearest part of a broad panel at grazing angles.
        vec2 near = clamp(split,lo+.25,hi-.25);
        vec2 center = mix(near,(lo+hi)*.5,min(1.,h/max(size.x,size.y)));
        delta[a] = center.x;
        delta[b] = center.y;
        ivec3 target = ivec3(floor(p+delta));
        if (positive) target[axis]--;
        Hit hit = traceTo(p,normalize(delta),40,true,target);
        // An even-width patch may aim exactly at a voxel edge. The DDA
        // may enter either neighbour at the endpoint. Only earlier hits
        // can occlude it, irrespective of which index won the tie.
        if (kind(hit.data)!=0u && hit.t+.002<length(delta)) continue;
        // dω = h dx dy / r³. Each cosine lobe multiplies by the
        // positive projected coordinate / r. Along x, integrating x/r⁴
        // gives -1/(2r²). Along h apply the planar divergence theorem.
        vec3 sx = edgeIntegral(vec3(lo.x,hi.x,split.x),vec2(lo.y,hi.y),h);
        vec3 sy = edgeIntegral(vec3(lo.y,hi.y,split.y),vec2(lo.x,hi.x),h);
        float parallel = hi.x*sx.y-lo.x*sx.x+hi.y*sy.y-lo.y*sy.x;
        vec3 scale = MOLTEN*transmission(hit)*((1.-smoothstep(400.,1024.,r2))*.1591549431);
        plus[a] += scale*(h*max(0.,sx.z-sx.y));
        minus[a] += scale*(h*max(0.,sx.z-sx.x));
        plus[b] += scale*(h*max(0.,sy.z-sy.y));
        minus[b] += scale*(h*max(0.,sy.z-sy.x));
        if (positive) minus[axis] += scale*max(0.,parallel);
        else plus[axis] += scale*max(0.,parallel);
    }
}
