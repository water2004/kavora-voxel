layout(binding=KV_BIND_DEPTH) uniform sampler2D mainDepth;
layout(location=0) in vec2 local;
layout(location=1) flat in vec2 strength;
layout(location=0) out vec4 color;

void main() {
    float z = texelFetch(mainDepth, ivec2(gl_FragCoord.xy), 0).r;
    if (gl_FragCoord.z <= z) discard;
    float alpha = strength.x * (1.0 - smoothstep(0.18, 1.0, dot(local, local)));
    vec3 tint = mix(vec3(0.42, 0.55, 0.72), vec3(0.92, 0.96, 1.0), strength.y);
    color = vec4(tint * alpha, alpha);
}
