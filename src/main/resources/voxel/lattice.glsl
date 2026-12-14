// Fixed quadrature used both by the block probes and by the sky
// integral. Adjacent world cells alternate among eight orientations.
vec3 probeDirection(int layer,int i) {
    float height = (float(i/4)+.32+.36*float(layer&1))/3.;
    float phi = .28 + float(layer)*.589049 + float(i/4)*2.40 + float(i%4)*1.5707963;
    return vec3(cos(phi)*sqrt(1.-height*height),height,sin(phi)*sqrt(1.-height*height));
}
