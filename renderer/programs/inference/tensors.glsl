// All offsets count eight FP16 values. The activation heap follows the weights.
layout(std430, binding=101) buffer Heap { uvec4 data[]; };
layout(std430, binding=100) buffer CloudIO { uint layerMask; uint values[]; };
layout(push_constant) uniform Arguments { int p[16]; };
bool inactiveLayer() { return (layerMask & (1u<<p[13]))==0u; }
#define W p[0]
#define H p[1]
#define DST p[2]
// Every 16x1 convolution and 8x8 transform lies entirely inside one
// tile at either scale. The decision is uniform before subgroup work.
bool unusedTile(ivec2 q) {
    if(p[14]==0) return false;
    ivec2 tile=q*p[15]/32;
    return values[p[14]+tile.y*(W*p[15]/32)+tile.x]!=3u;
}
int pitch(int w) { return ((w+31)&~31)+2; }
int pixel(ivec2 q, int w) { return (q.y+1)*pitch(w)+q.x+1; }
vec4 decode4(uvec2 x) { return vec4(unpackHalf2x16(x.x), unpackHalf2x16(x.y)); }
uvec2 encode4(vec4 v) { return uvec2(packHalf2x16(v.xy), packHalf2x16(v.zw)); }
vec4 load4(int address, int group) {
    uvec4 v = data[address+group/2];
    return decode4((group&1)==0 ? v.xy : v.zw);
}
