#version 450
#pragma shader_stage(vertex)

layout(std140,binding=3) uniform Camera {
    mat4 inverseVP;
    mat4 vp;
    mat4 previousVP;
    vec4 eyeHistory;
    ivec4 originFrame;
    vec4 solarRain;
    vec4 keyBeam;
    vec4 deltaFar;
};
struct Quad { uvec4 position; uvec4 uv; uvec4 info; };
layout(std430,binding=84) readonly buffer Surface {
    uint mask[2048];
    uint peaks[2048];
    uvec2 batches[16384];
    Quad quads[65536];
    uvec2 instances[];
};

layout(location=0) out vec2 uv;
layout(location=1) flat out uvec4 material;
layout(location=2) out vec3 relative;

void main() {
    uvec2 batch = batches[gl_InstanceIndex>>8];
    int i = gl_InstanceIndex&255;
    if (i>=int(batch.x>>16)) {
        gl_Position = vec4(0.,0.,-1.,1.);
        return;
    }
    uvec2 data = instances[(batch.x&65535u)*256u+i];
    // Unwrap signed chunk deltas before conversion to floating point.
    ivec2 delta = ivec2(batch.y,batch.y>>16) - (originFrame.xz>>4);
    ivec2 corner = ((delta<<16)>>16)*16 - (originFrame.xz&15);
    ivec2 xz = corner+ivec2(data.x&15u,(data.x>>4)&15u);
    int y = bitfieldExtract(int(data.x),8,12)-originFrame.y;
    vec2 offset = (vec2((data.x>>24)&15u,data.x>>28)-8.)/24.;
    vec3 block = vec3(vec2(xz)+offset,float(y)).xzy;
    Quad q = quads[data.y&65535u];
    int vertex = gl_VertexIndex^(gl_VertexIndex>>1); // perimeter -> strip
    uvec3 coord = (uvec3(q.position[vertex])>>uvec3(0,10,20))&1023u;
    vec3 local = vec3(coord)*(1./256.)-1.;
    uv = unpackUnorm2x16(q.uv[vertex]);
    material = uvec4(q.info.xyz,(data.y>>16) | ((data.x>>4)&0xf0000u));
    vec3 r = block+local-eyeHistory.xyz;
    relative = r/max(24.,deltaFar.w-24.);
    // Same jitter, rotation and bob translation as Sodium. Infinite
    // reverse depth decouples this draw from the raster far plane.
    gl_Position = vp*vec4(r,1.);
    gl_Position.z = .05;
}
