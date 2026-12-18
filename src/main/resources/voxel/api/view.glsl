#ifndef KV_VIEW_GLSL
#define KV_VIEW_GLSL
// Include after the frame.camera block. A camera-relative point includes
// view bob. Subtract the optical offset only when forming a direction.
vec3 kvViewPosition(vec2 uv,float depth) {
    vec4 p=inverseVP*vec4(uv*2.-1.,depth,1.);
    return p.xyz/max(p.w,1e-5);
}
vec3 kvOpticalOffset() { return kvEyeOffset; }
vec3 kvViewRay(vec2 uv) { return normalize(kvViewPosition(uv,1.)-kvOpticalOffset()); }
// Minecraft folds view bob into the projection. Extract its rigid part
// before using diagonal perspective equations. Keep depth in [1,0].
mat4 kvPerspective(mat4 projection) {
    mat4 rows=transpose(projection);
    float c=dot(rows[2].xyz,-rows[3].xyz);
    mat4 p=mat4(0.);
    p[0].x=length(rows[0].xyz);
    p[1].y=length(rows[1].xyz);
    p[2].zw=vec2(c,-1.);
    p[3].z=rows[2].w+c*rows[3].w;
    return p;
}
mat4 kvOpticalView(mat4 projection,mat4 rotation) {
    mat4 rows=transpose(projection);
    mat3 axes=mat3(normalize(rows[0].xyz),normalize(rows[1].xyz),-rows[3].xyz);
    return mat4(transpose(axes))*rotation;
}
vec3 kvPreviousOpticalOffset() { return previousOpticalOffset; }
vec3 kvOpticalDelta() {
    return viewDelta+kvOpticalOffset()-kvPreviousOpticalOffset();
}
#endif
