#include "water_motion.glsl"

// Distances are camera-relative metres. Motion is current -> previous in
// unjittered render pixels. Keep the original history UV to avoid rounding
// through a second normalize when sampling at a silhouette.
struct Reprojection {
    vec3 position;
    vec3 previous;
    vec2 historyUV;
    vec2 pixels;
    float optical;
    bool inFront;
    bool sky;
    bool actor;
    bool tracked;
    bool liquid;
};

Reprojection reprojectPixel(ivec2 p, vec2 uv, float tag) {
    // History lives at unjittered output centres. Cancel the two raster
    // sample offsets before evaluating velocity or filtering the old image.
    float depth = texelFetch(depthTex,p,0).r;
    vec3 pos = reconstruct(uv-jitterPixels.xy/vec2(screen),depth);
    bool sky = tag<0.;
    if (!sky && tag>=5.) pos = normalize(pos)*max(.01,tag-5.);
    bool actor = tag==.5;
    // 4 is a window, 5 + range is a remote or transmitted surface.
    bool liquid = tag>1.5 && tag<4. && depth>0.;
    vec3 before = sky ? pos : pos+viewDelta;
    if (tag < -1.) {
        // Use the same temporal reconstruction as geometry, with the
        // cloud extinction centroid and the previous advected position.
        vec3 relative = normalize(pos)*(4096./(-1.-tag));
        before = relative+viewDelta;
        before.xz -= cloudAdvection(worldPosition.y+relative.y)*simulationDelta;
    } else if (sky && terrestrial && !immersed && tag > -1.) {
        // Track the stellar sphere even if the player stands still.
        vec2 turn = mix(vec2(0.,1.),vec2(sin(solarDelta),cos(solarDelta)),2.*(tag+1.));
        before.xy = mat2(turn.y,turn.x,-turn.x,turn.y)*before.xy;
    }
    bool tracked = actor && previousActorPosition(p,before);
    float optical = 1.;
    if (liquid && (dot(viewDelta,viewDelta)>1e-10 || simulationDelta>0.))
        before.xz += opticalOffset(pos,tag-2.,optical);
    vec4 oldClip = previousVP * vec4(before,1.);
    vec2 oldUV = oldClip.xy/oldClip.w*.5+.5+jitterPixels.zw/vec2(screen);
    return Reprojection(pos, before, oldUV, (oldUV-uv)*screen, optical,
                        oldClip.w>0., sky, actor, tracked, liquid);
}
