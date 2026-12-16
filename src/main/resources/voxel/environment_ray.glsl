// The same ray parameterization serves the predicted field and composition.
vec3 environmentRay(ivec2 p,ivec2 size) {
    vec2 uv=(vec2(p)+vec2(-.5,.5))/vec2(size-ivec2(2,0));
    float phi=(uv.x-.5)*6.2831853;
    float theta=uv.y*(.4+.6*uv.y)*1.5707963;
    return vec3(cos(phi)*cos(theta),sin(theta),sin(phi)*cos(theta));
}
