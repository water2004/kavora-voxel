// Local climate is a mixture, never an interpolated biome ID. Channels
// represent wetland cover, airborne mineral dust, frost and sea spray.
// Neutral has no cast. The same field drives sky fill, water and aerosols.
vec4 biomeClimate(uint id) {
    if (id==KV_DRY) return vec4(0,quality.biome_dry,0,0);
    if (id==KV_SWAMP) return vec4(quality.biome_wetland,0,0,0);
    if (id==KV_LUSH) return vec4(.83*quality.biome_wetland,0,0,0);
    if (id==KV_RIVER) return vec4(.46,0,0,.18)*quality.biome_river;
    if (id==KV_WOODLAND) return vec4(.38*quality.biome_forest,0,0,0);
    if (id==KV_OCEAN) return vec4(0,0,0,quality.biome_ocean);
    if (id==KV_FROST) return vec4(0,0,quality.biome_snow,0);
    return vec4(0.);
}

vec4 viewerClimate() {
    vec4 a=habitats[0], b=habitats[1];
    return terrestrial ? quality.biome_strength*(a.y*biomeClimate(KV_DRY)+a.z*biomeClimate(KV_SWAMP)
        +a.w*biomeClimate(KV_LUSH)+b.x*biomeClimate(KV_RIVER)+b.y*biomeClimate(KV_WOODLAND)
        +b.z*biomeClimate(KV_OCEAN)+b.w*biomeClimate(KV_FROST)) : vec4(0.);
}

// Interpolate the region already collected for light queries. Use world
// coordinates relative to the section origin so negative positions work.
vec4 localClimate(vec3 p) {
    vec4 outer=viewerClimate();
    if (!terrestrial || quality.biome_strength==0.) return outer;
    vec3 q=p*.25-.5;
    vec3 margin=min(q-vec3(worldBrickMin),vec3(worldBrickEnd-1)-q);
    float fade=smoothstep(0.,4.,min(margin.x,min(margin.y,margin.z)));
    if (fade==0.) return outer;
    ivec3 base=ivec3(floor(q));
    vec3 f=fract(q);
    vec4 climate=vec4(0.);
    float support=0.;
    for(int i=0;i<8;i++) {
        ivec3 offset=(ivec3(i)>>ivec3(0,1,2))&1;
        vec3 k=mix(1.-f,f,vec3(offset));
        uvec2 brick=worldBrickSummary(base+offset);
        float w=brickHasClimate(brick) ? k.x*k.y*k.z : 0.;
        climate+=w*biomeClimate(brickClimate(brick));
        support+=w;
    }
    return outer+fade*(quality.biome_strength*climate-support*outer);
}

// Spectral balance of the diffuse sky. Direct, emissive and local lights
// retain their own colour. Bright ground increases the return over snow.
vec3 skyReturn(vec4 c) {
    return vec3(1.)+c.x*vec3(-.17,.055,-.09)+c.y*vec3(.21,.065,-.13)
        +c.z*vec3(.08,.235,.37)+c.w*vec3(-.095,.05,.12);
}

vec3 hazeTint(vec4 c) {
    return vec3(1.)+c.x*vec3(-.12,.035,-.045)+c.y*vec3(.21,.01,-.22)
        +c.z*vec3(-.045,.025,.095)+c.w*vec3(-.12,.04,.105);
}

// Extinction at sea level in inverse blocks. The analytic continuation
// and the participating medium share the same background aerosol.
float hazeDensity(vec4 c,float rain) {
    return quality.haze*(.00072+dot(c,vec4(.00076,.00048,.00025,.00054)))
        +.0035*quality.rain_fog*rain*(1.-.85*c.y+.24*c.z);
}

// Relative dissolved matter and suspended sediment. Vary in-scattering
// independently of absorption so deep swamp water does not turn neon.
vec3 waterAttenuation(vec4 c) {
    return vec3(quality.water_red,quality.water_green,quality.water_blue)*(vec3(.153,.071,.047)+vec3(.028,.026,.128)*c.x*c.x
          +vec3(.049,.032,.054)*c.y-vec3(.037,.022,.014)*c.z
          -vec3(.012,.021,.012)*c.w)*quality.absorption;
}
float waterParticles(vec4 c) {
    return .0119*quality.water_scatter*quality.absorption*(1.+dot(c,vec4(.86,.57,-.35,-.18)));
}

#define WATER_EXTINCTION waterAttenuation(viewerClimate())
#define WATER_SCATTERING waterParticles(viewerClimate())
