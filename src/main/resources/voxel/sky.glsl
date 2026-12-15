#include "atmosphere.glsl"

// Four lattice corners at once. Keep world XZ and wind periodic over 65536 m.
vec4 cloudHash(ivec3 cell, int period) {
    uvec4 x = uvec4(cell.x + ivec4(0, 1, 0, 1)) & uint(period - 1);
    uvec4 z = uvec4(cell.z + ivec4(0, 0, 1, 1)) & uint(period - 1);
    uvec4 n = x * 0x73b48d13u ^ z * 0x8da6b343u ^ uint(cell.y) * 0xd8163841u;
    n = (n ^ (n >> 16)) * 0x7feb352du;
    return vec4(n ^ (n >> 13)) * (1.0 / 4294967296.0);
}

float cloudNoise(vec3 p, int period, bool volume) {
    ivec3 i = ivec3(floor(p));
    vec3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    vec4 v = cloudHash(i, period);
    if (volume) v = mix(v, cloudHash(i + ivec3(0, 1, 0), period), f.y);
    vec2 columns = mix(v.xz, v.yw, f.x);
    return mix(columns.x, columns.y, f.z);
}

#include "formation.glsl"
layout(binding=73) uniform sampler2D cloudShadowTex;

// The cache is generated for the current frame's time and dominant light.
float cloudLight(vec3 worldPos,vec3 light,float seconds,float rain) {
    if (skyScale.x<0. || skyScale.y==0.) return 1.;
    if (!terrestrial) return 1.;
    if (worldPos.y>=CLOUD_BASE+CLOUD_EXTENT || light.y<=.04) return 1.;
    vec3 local = worldPos-positionTime.xyz;
    vec2 uv = (local*cloudPlane(light))/(CLOUD_PITCH*vec2(textureSize(cloudShadowTex,0)));
    float weight = 1.-smoothstep(.425,.50,max(abs(uv.x),abs(uv.y)));
    vec4 t = textureLod(cloudShadowTex,.5+uv,0.);
    float y = max(0.,worldPos.y-CLOUD_BASE);
    vec4 levels = CLOUD_LEVELS;
    vec4 w = clamp((y-levels)/(vec4(levels.yzw,CLOUD_EXTENT)-levels),0.,1.);
    float visibility = mix(t.r,t.g,w.x);
    visibility = mix(visibility,t.b,w.y);
    visibility = mix(visibility,t.a,w.z);
    visibility = mix(visibility,1.,w.w);
    float strength = .87*smoothstep(.04,.085,light.y)*(1.-.53*rain);
    return mix(1.,visibility,strength*weight*skyScale.y);
}

#include "cloud_response.glsl"

// Six growing intervals resolve the optical skin of the local cloud.
// Beyond it, use the same macro volume with a softer reconstruction.
float cloudBeamDepth(vec3 p, float rho, vec3 light, vec2 threshold, float footprint) {
    float span = min(1680.,(CLOUD_EXTENT-p.y)/max(.001,light.y));
    float sum = 0., a = 0.;
    for (int i=1;i<=6;i++) {
        float b = span*((exp2(float(i)*.875)-1.)/(exp2(5.25)-1.));
        float width = b-a;
        vec3 q = p+light*(a+.44*width);
        float there = cloudDensity(q,threshold,max(.78*footprint,width*.53));
        if (i==1) there = mix(there,rho,.20);
        sum += width*there;
        a = b;
    }
    float tau = CLOUD_EXTINCTION*sum;
    if (tau>=14. || light.y<=0.) return tau;
    float extra = 0.;
    for (int i=0;i<5;i++) {
        if (p.y+a*light.y>=CLOUD_EXTENT) break;
        float b = a*1.38;
        vec3 q = p+light*(.5*(a+b));
        vec4 state = cloudState(q,threshold,(b-a)*.36);
        if (state.z>.05) extra += (b-a)*cloudProfile(state.xyz).b;
        a = b;
    }
    return tau+CLOUD_EXTINCTION*extra*smoothstep(0.,.053,light.y)*(1.-smoothstep(8.,14.,tau));
}

// As in Kavora, query the optical length ahead of the interaction
// along the view direction, independently of the distance to the light.
float inwardDepth(vec3 p,vec3 ray,vec2 threshold) {
    float height = ray.y>=0. ? CLOUD_EXTENT-p.y : p.y;
    float span = min(height/max(abs(ray.y),.0001),CLOUD_EXTENT/max(.5,abs(ray.y)));
    float stepSize = span/9.;
    float sum = 0.;
    for (int i=0;i<3;i++) {
        float t = float(i)+.5;
        sum += 2.*t*cloudDensity(p+ray*(t*t*stepSize),threshold,0.);
    }
    return stepSize*sum*CLOUD_EXTINCTION;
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

vec4 cloudySky(vec3 d, vec3 sun, float rain, out float meanDistance) {
    meanDistance = 0.;
    vec3 air = skyAir(d,sun,rain);
    if (skyScale.x<0.) return vec4(air,1.);
    float curvature = max(1e-9,(1.-d.y*d.y)/(2.*6371000.));
    vec3 origin = cloudOrigin();
    vec2 threshold = cloudThreshold(rain);
    vec2 limits = cloudLimits(origin.y,d.y,curvature,CLOUD_EXTENT,CLOUD_RANGE);
    if (limits.y<=limits.x) return vec4(air,1.);

    vec3 lightDir = sun.y < -0.07 ? -sun : sun;
    float c = clamp(dot(d, lightDir), -1.0, 1.0);
    CloudAngle angle = cloudAngle(c,d.y,false);
    vec3 baseLight = airLight(7);
    vec3 topLight = airLight(8);
    vec3 upper = airLight(4);
    // Approximate the broad diffuse field at cloud altitude. Desaturate
    // to account for repeated air/cloud exchange without a blue underside.
    upper = mix(upper,vec3(luminance(upper)),.42);
    vec3 radiance = vec3(0.0);
    float tr = 1.0;
    // A bright, partly hidden disc can reveal even tiny residuals.
    float cutoff = mix(.002,.00015,smoothstep(.93,.995,c));
    // Use a single sequence of distances for sky and reflections. Varying its
    // phase with camera height moves distant samples even for a static deck.
    const float ratio = exp2(CLOUD_STEP);
    float shell = firstCloudShell(limits.x);
    float dist = 0.;
    // Bound even a tangent ray travelling through the entire deck.
    const int limit = 2+int(ceil(log2(1.+CLOUD_RANGE/CLOUD_BIAS)/CLOUD_STEP));
    for (int i=0;i<limit;++i) {
        float front = shell-CLOUD_BIAS;
        if (front>=limits.y) break;
        shell *= ratio;
        float nearT = max(front,limits.x);
        float farT = min(shell-CLOUD_BIAS,limits.y);
        float ds = max(0.,farT-nearT);
        float t = .5*(nearT+farT);
        float footprint;
        vec3 p = origin+t*d;
        p.y += t*t*curvature;
        vec2 column;
        float rho = cloudCell(p,d,ds,threshold,footprint,column);
        if (rho<.00002) continue;
        float tau = cloudBeamDepth(p,rho,lightDir,threshold,footprint);
        vec3 beam = mix(baseLight,topLight,clamp(p.y/CLOUD_EXTENT,0.,1.));
        float inward = inwardDepth(p,d,threshold);
        vec3 scatter = cloudSource(p.xz,p.y/CLOUD_EXTENT,column,tau,inward,angle,false,upper,beam);
        float alpha = 1.-exp(-CLOUD_EXTINCTION*ds*rho);
        radiance += tr*alpha*scatter;
        dist += tr*alpha*t;
        tr *= 1.-alpha;
        if (tr<cutoff) break;
    }
    meanDistance = dist/max(1.-tr,.0001);
    float fade = 1.-smoothstep(15200.,23900.,meanDistance);
    float visibility = exp(-meanDistance*(.000041+.000142*rain))*fade;
    float clear = mix(1.,tr,fade);
    if (clear>.9999) meanDistance = 0.;
    // The aerosol aureole between the camera and an opaque cloud also
    // loses its direct beam when the view is close to the light direction.
    float alignment = exp(-26.*(1.-c));
    float power = .84*smoothstep(0.,.07,sun.y)+.26*smoothstep(.07,.18,-sun.y);
    float shade = power*alignment*(1.-tr)*(1.-visibility);
    vec3 color = mix(air,radiance+tr*air,visibility)-air*shade*(1.-clear);
    return vec4(color,clear);
}

vec4 environment(vec3 d) {
    if (inNether) return vec4(0.);
    vec2 res = textureSize(environmentTex,0);
    // Inverse of the horizon-weighted elevation map, with a longitude texel
    // of wraparound at both sides. The solar disc is integrated separately.
    float u = atan(d.z,d.x+1e-7) * .159154943 + .5;
    if (inEnd) {
        float v = asin(clamp(d.y,-1.,1.))*.318309886+.5;
        return textureLod(environmentTex,vec2((1.+u*(res.x-2.))/res.x,v),0.);
    }
    float h = asin(clamp(d.y,0.,1.))*.63661977;
    float v = (sqrt(.16+2.4*h)-.4)/1.2;
    return textureLod(environmentTex,vec2((1.+u*(res.x-2.))/res.x,v),0.);
}

// Convolve a finite square sun with the band of unresolved normal slopes.
// The difference of two CDFs widens the glint without increasing its integral.
vec3 reflectedSky(vec3 dir, float sigma) {
    vec4 env = environment(dir);
    if (!terrestrial) return env.rgb;
    if (dot(dir,solar)<.93) return env.rgb+env.a*skyDiscs(dir,solar,weather);
    vec3 t = vec3(solar.y,-solar.x,0.);
    vec2 u = abs(vec2(dot(dir,t),dir.z));
    // At grazing angles a tilt perpendicular to the plane of incidence
    // has less effect on the reflected direction.
    vec2 w = 2.5*sigma*vec2(1.,max(.53,abs(solar.y)));
    vec2 prob = smoothstep(-w,w,u+.0265)-smoothstep(-w,w,u-.0265);
    vec3 glint = solarDisc(solar,weather)*prob.x*prob.y;
    return env.rgb + glint*env.a;
}
