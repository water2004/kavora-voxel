// Orthographic demonstration. XY is centered on the camera, Z increases toward the sun.
vec3 sunClip(vec3 p,vec2 sun) {
    return vec3(p.z/56.,dot(p.xy,vec2(-sun.y,sun.x))/56.,.5+dot(p.xy,sun)/256.);
}
