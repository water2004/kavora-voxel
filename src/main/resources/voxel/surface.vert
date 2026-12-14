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
    vec4 positionTime;
    ivec4 sizeFlags;
};
layout(std430,binding=84) readonly buffer Surface {
    uint floors[32768];
    uint peaks[2048];
    uint words[];

};

layout(location=0) out vec2 uv;
layout(location=1) flat out uvec2 material;
layout(location=3) flat out vec4 bounds;
layout(location=2) out vec3 relative;

void main() {
    int base = (gl_InstanceIndex>>8)*2;
    uint batch = words[base+1];
    int i = gl_InstanceIndex&255;
    if (i>int(batch>>24)) {
        gl_Position = vec4(0.,0.,-1.,1.);
        return;
    }
    uint address = words[base]+3u*i;
    uvec3 data = uvec3(words[address],words[address+1],words[address+2]);
    // Unwrap signed chunk deltas before conversion to floating point.
    ivec2 delta = ivec2(batch,batch>>12) - (originFrame.xz>>4);
    ivec2 corner = ((delta<<20)>>20)*16 - (originFrame.xz&15);
    ivec2 xz = corner+ivec2(data.x&15u,(data.x>>4)&15u);
    int y = bitfieldExtract(int(data.x),8,12)-originFrame.y;
    vec2 offset = (vec2((data.x>>24)&15u,data.x>>28)-8.)/24.;
    vec3 block = vec3(vec2(xz)+offset,float(y)).xzy;
    int vertex = gl_VertexIndex^(gl_VertexIndex>>1);
    uint a = data.y+5*vertex;
    vec3 local = uintBitsToFloat(uvec3(words[a],words[a+1],words[a+2]));
    uv = uintBitsToFloat(uvec2(words[a+3],words[a+4]));
    uint b = data.y+20;
    bounds = uintBitsToFloat(uvec4(words[b],words[b+1],words[b+2],words[b+3]));
    material = uvec2(words[b+4] | (uint(sizeFlags.z&16384)<<17),
                     data.z | (((data.x>>20)&15u)*17u<<24));
    vec3 r = block+local-eyeHistory.xyz;
    relative = r/max(24.,deltaFar.w-24.);
    // Same jitter, rotation and bob translation as Sodium. Infinite
    // reverse depth decouples this draw from the raster far plane.
    gl_Position = vp*vec4(r,1.);
    gl_Position.z = .05;
}
