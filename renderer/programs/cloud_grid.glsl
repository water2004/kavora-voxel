// All storage is X, Z, height. Each cascade is a separate torus in XZ
// and a clamped, quadratically stretched stack in altitude. The two spare
// half cells keep trilinear filtering away from the other cascades.
const float CLOUD_RANGE = 24000.;
#define CLOUD_EXTINCTION (.178*cloudDensity())
// Reserve the first 48 m for high frequency self-shadowing. The
// optical grid stores the remaining sun integral at the shading point.
const float CLOUD_NEAR_SUN = 48.;

// Above terrain the upper deck remains sunlit for longer. The beam
// lookup in skyview.comp uses this same solar to lunar transition.
vec3 cloudLight() { return solar.y<-.061 ? -solar : solar; }
const vec4 CLOUD_JOIN = vec4(1190.,3230.,8640.,21000.);
const vec4 CLOUD_END = vec4(1650.,4260.,11520.,24000.);

float cloudHeight(float cell) {
    return CLOUD_BASE+cell*(12.+.09375*cell);
}

float heightCell(float height) {
    float dy=max(0.,height-CLOUD_BASE);
    return 2.*dy/(12.+sqrt(144.+.375*dy));
}

int cloudLevel(float r) {
    return r<CLOUD_END.x ? 0 : r<CLOUD_END.y ? 1 : r<11520. ? 2 : 3;
}

// Position relative to the eye in XZ, absolute altitude in Y. Sampling
// wraps only the physical storage, never the world coordinates used to
// populate it. Low bits are sufficient at the world border.
vec2 cloudGridXZ(int level,vec2 p) {
    vec4 grid=cloudResidual[level];
    return (p+grid.xy)*grid.w+vec2(cloudWindow[level].xy&255);
}

vec3 cloudUVW(int level,vec2 xz,float k) {
    return vec3(xz,clamp(k,.5,127.5)+float(level*128))/vec3(256.,256.,512.);
}

bool cloudRefresh(int level) {
    return cloudRelight!=0 || ((frameNumber-level)&responseMask)==0;
}

bool cloudDirty(int level) {
    return any(notEqual(cloudWindow[level].zw,ivec2(0)));
}

bool cloudNew(ivec2 local,int level) {
    // local is the unsigned cell index in the NEW window. A previous
    // local coordinate outside the old window identifies the exposed L.
    return any(greaterThanEqual(uvec2(local+cloudWindow[level].zw),uvec2(256)));
}

ivec2 cloudBlock(ivec2 cell,int level) {
    int stride=int(cloudResidual[level].z);
    return cell*stride+(stride>>1);
}

// In overcast conditions the gap between convection towers fills
// progressively with layered condensate. Keep this envelope independent
// of the four convective families and use it in every distance band.
float deckFraction() {
    return max(smoothstep(.04,.86,weather),smoothstep(1.07,1.83,cloudCover()));
}

float layerWater(float front,float span) {
    return front*(.39-.14*weather+.085*saturate(thunderLevel))*smoothstep(100.,480.,span);
}

float convectiveGrowth(float k,vec2 state,vec4 mass) {
    float h=smoothstep(15.,78.,k);
    float humidity=mix(state.x,state.y,.19+.54*h);
    return smoothstep(-.17,.075,humidity-mass.w/max(.001,mass.r));
}

vec2 forecastOrigin() {
    return vec2(uvec2(cloudSeed,cloudSeed>>16)&65535u)*(1./65536.);
}

// Distant liquid uses the last snap origin. One column is twice as
// wide as in the fourth ring. An eight-cell shift remains exact.
ivec2 farCell(ivec2 local) {
    return (cloudWindow[3].xy>>1)+local-256;
}

ivec2 farBlock(ivec2 cell) {
    return (cell*2+1)*int(cloudResidual[3].z);
}

bool farNew(ivec2 local) {
    ivec2 shift=cloudWindow[3].zw;
    // A saturated CPU shift may denote a much larger teleport.
    return any(greaterThanEqual(abs(shift),ivec2(256))) ||
           any(greaterThanEqual(uvec2(local+(shift>>1)),uvec2(512)));
}

// Fill only the portion of the sample not already occupied by a plume.
// Keep the condensate and type premultiplied by the new coverage.
void addDeck(inout vec4 field,vec4 air,float k,float front,float water) {
    float z=cloudHeight(k)-air.z;
    float inward=min(z,air.w-z);
    float p=water*smoothstep(0.,min(168.,air.w*.43),inward);
    float layer=p*(1.-field.r);
    field.rgb+=layer*vec3(1.,.295+.03*weather+.025*saturate(thunderLevel),.075+.26*air.g);
    field.a=max(field.a,front*clamp(inward/128.,0.,1.));
}
