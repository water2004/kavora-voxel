#include "api/geometry.glsl"
layout(binding=KV_BIND_ATLAS) uniform sampler2D atlas;

float meshVisibility(vec3 pos, vec3 dir) {
    vec3 origin = pos + vec3(viewOrigin - rays.anchor.xyz);
    rayQueryEXT ray;
    rayQueryInitializeEXT(ray, rayScene, gl_RayFlagsTerminateOnFirstHitEXT,
                          255u, origin, 0.002, dir, 56.0);
    while (rayQueryProceedEXT(ray)) {
        uint instance = rayQueryGetIntersectionInstanceCustomIndexEXT(ray, false);
        uint geometry = rayQueryGetIntersectionGeometryIndexEXT(ray, false);
        uint triangle = rayQueryGetIntersectionPrimitiveIndexEXT(ray, false);
        RayFace f = rayFace(instance, geometry, triangle);
        vec2 uv = rayUv(f, rayQueryGetIntersectionBarycentricsEXT(ray, false));
        if (textureLod(atlas, uv, 0.0).a > 0.5) rayQueryConfirmIntersectionEXT(ray);
    }
    bool miss = rayQueryGetIntersectionTypeEXT(ray, true) == gl_RayQueryCommittedIntersectionNoneEXT;
    return miss ? 1.0 : 0.0;
}
