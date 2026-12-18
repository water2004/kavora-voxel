layout(binding=16) uniform sampler2D sourceHDR;
vec2 motion(ivec2 p,float z,out bool valid) {
    vec2 uv=(vec2(p)+.5)/vec2(viewSize);
    vec4 q=inverseVP*vec4(uv*2.-1.,z,1.);
    vec4 prev=previousVP*vec4(q.xyz+viewDelta*q.w,q.w);
    vec2 old=prev.xy/max(prev.w,1e-6)*.5+.5;
    valid=previousFrameAvailable!=0 && prev.w>0. && all(greaterThanEqual(old,vec2(0.))) && all(lessThan(old,vec2(1.)));
    return (old-uv)*vec2(viewSize)+jitterPixels.zw-jitterPixels.xy;
}
