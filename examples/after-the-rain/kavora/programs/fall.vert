layout(std140, binding=KV_BIND_CAMERA) uniform Camera {
#include "api/camera.glsl"
};
layout(location=0) in vec4 center;
layout(location=1) in vec4 dimensions;
layout(location=0) out vec2 local;
layout(location=1) flat out vec2 strength;

void main() {
    local = vec2(gl_VertexIndex & 1, gl_VertexIndex >> 1) * 2.0 - 1.0;
    vec3 right = transpose(mat3(viewRotation)) * vec3(1.0, 0.0, 0.0);
    vec3 vertical = mix(vec3(0.09, 1.0, 0.0),
                        transpose(mat3(viewRotation)) * vec3(0.0, 1.0, 0.0), dimensions.z);
    vec3 offset = right * local.x * dimensions.x + vertical * local.y * dimensions.y;
    gl_Position = vp * vec4(center.xyz + offset, 1.0);
    strength = vec2(center.w, dimensions.z);
}
