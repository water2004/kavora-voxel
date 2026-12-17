// Only the hardware primary-lighting pipeline declares these resources.
// Instance custom indices address the same section table used for coverage.
layout(buffer_reference, std430, buffer_reference_align=4) readonly buffer ShadowFaces { uint words[]; };
struct RaySlot {
    ivec4 section;
    ShadowFaces faces;
};
layout(binding=98) uniform accelerationStructureEXT casters;
layout(std430,binding=99) readonly buffer RayInstances {
    ivec4 anchor;
    vec4 extent;
    RaySlot slots[];
} rays;

bool meshPresent(ivec3 section) {
    uint h=uint(section.x)*0x8da6b343u ^ uint(section.y)*0xd8163841u ^ uint(section.z)*0xcb1ab31fu;
    uint mask=uint(rays.anchor.w);
    for (;;) {
        ivec4 tag=rays.slots[h&mask].section;
        if (tag.w==0) return false;
        if (all(equal(section,tag.xyz))) return true;
        h++;
    }
}

// Sodium may defer occluded or off-screen sections. Find the first
// populated section missing from the TLAS. Resolve only the remaining
// segment using the resident voxel tree, once for the solar disk.
vec3 outsideBeam(vec3 p,vec3 L) {
    if (terrain.ring.z==0) return vec3(1.);
    ivec2 stepDir=ivec2(L.x<0. ? -1 : 1,1);
    ivec2 edge=max(stepDir,ivec2(0));
    vec2 inv=vec2(stepDir)/max(abs(L.xy),vec2(1e-20));
    ivec3 cell=(ivec3(floor(p))+originFrame.xyz)>>4;
    float t=0.;
    while (cell.y*16<terrain.ring.w && cell.x>=terrain.known.x && cell.x<terrain.known.z) {
        int page=terrainPage(cell.xz);
        if (page>=0) {
            int layer=cell.y-int(terrain.words[page]);
            if (uint(layer)<terrain.words[page+1] && terrain.words[page+8+3*layer]!=0u && !meshPresent(cell))
                return terrainBeam(p+L*t,L);
        }
        precise vec2 planes=(vec2((cell.xy+edge)*16-originFrame.xy)-p.xy)*inv;
        t=min(planes.x,planes.y);
        cell.xy+=stepDir*ivec2(lessThanEqual(planes,vec2(t)));
    }
    return vec3(1.);
}

vec2 shadowUV(uint raw) {
    return vec2((uvec2(raw)>>uvec2(0,16))&32767u)/32768.;
}

vec3 traceDiskRay(vec3 p, vec3 L) {
    vec3 origin=p+vec3(originFrame.xyz-rays.anchor.xyz);
    rayQueryEXT query;
    rayQueryInitializeEXT(query,casters,gl_RayFlagsTerminateOnFirstHitEXT,255u,
                          origin,0.,L,length(origin)+rays.extent.x);
    vec3 tr=vec3(1.);
    while (rayQueryProceedEXT(query)) {
        // Only the non-opaque triangle geometry reports candidates. A
        // primitive index is relative to its geometry, two per Sodium quad.
        uint triangle=rayQueryGetIntersectionPrimitiveIndexEXT(query,false);
        uint index=rayQueryGetIntersectionInstanceCustomIndexEXT(query,false);
        ShadowFaces faces=rays.slots[index].faces;
        uint at=(triangle>>1)*5u;
        uint material=faces.words[at+4u];
        // A closed leaf block or tinted pane has two exterior faces.
        // Count transmission once. Crossed plants remain two sided.
        if ((material==2u || (material>=4u && material<=6u)) &&
                !rayQueryGetIntersectionFrontFaceEXT(query,false)) continue;
        if (material>=4u && material<=6u) {
            float t=rayQueryGetIntersectionTEXT(query,false);
            vec3 pos=p+(t+.002)*L;
            uvec2 v=atPoint(pos);
            if (kind(v)!=5u) {
                Octant o=residentCell(ivec3(floor(pos)));
                if (o.kind==5) v=uvec2((5u<<24)|(o.paint>>16),0u);
            }
            if (kind(v)==5u) {
                tr*=glassTransmission(v);
                continue;
            }
        }
        uint i=at+2u*(triangle&1u);
        vec2 b=rayQueryGetIntersectionBarycentricsEXT(query,false);
        vec2 uv=shadowUV(faces.words[i])*(1.-b.x-b.y)+shadowUV(faces.words[i+1u])*b.x
               +shadowUV(faces.words[at+((i-at+2u)&3u)])*b.y;
        vec4 texel=textureLod(blockAtlas,uv,0.);
        if (material>=4u && material<=6u) {
            tr*=pow(mix(vec3(.08),vec3(.98),texel.rgb),vec3(materialScale.w));
        } else if (texel.a>.1) {
            if (material==2u) tr*=mix(vec3(1.),vec3(.26,.43,.16),texel.a);
            else rayQueryConfirmIntersectionEXT(query);
        }
    }
    return rayQueryGetIntersectionTypeEXT(query,true)==gl_RayQueryCommittedIntersectionNoneEXT ? tr : vec3(0.);
}

vec3 terrainShadow(vec3 p,vec3 n,vec3 L) {
    // Antipodal pairs cancel the first angular moment of the disk.
    // The inner and outer rings exchange radius over eight camera phases.
    // At a mixed edge interleave a second pattern rotated by 45 degrees.
    // Without TAA the entire quadrature is fixed in a single frame.
    bool temporal=gradeScale.w>.5;
    float phase=temporal ? float(originFrame.w&7) : 0.;
    vec2 pixel=vec2(gl_GlobalInvocationID.xy);
    float shuffle=noise(pixel.yx);
    float radial=temporal ? fract(.0625+phase*.375+shuffle) : .5;
    float rotation=noise(pixel)+.61803399*phase;
    vec3 lateral=vec3(L.y,-L.x,0.);
    vec3 sum=vec3(0.),first=vec3(0.);
    bool mixed=false;
    int samples=temporal ? 8 : 12;
    for (int i=0;i<samples;i++) {
        int pair=i>>1;
        float angle, ring;
        if (temporal) {
            angle=rotation+.5*float(pair&1)+.25*float(pair>>1);
            ring=.5*(float(pair&1)+(pair<2 ? radial : fract(radial+.5)));
        } else {
            angle=rotation+.61803399*float(pair);
            ring=(float(pair)+.5)/6.;
        }
        angle*=3.14159265;
        float radius=SUN_RADIUS*sqrt(ring);
        vec2 d=vec2(cos(angle),sin(angle))*((i&1)==0 ? radius : -radius);
        vec3 dir=normalize(L+lateral*d.x+vec3(0.,0.,d.y));
        vec3 tr=traceDiskRay(p,dir);
        if (i==0) first=tr;
        mixed=mixed || any(notEqual(first,tr));
        sum+=tr;
        if (temporal && i==3 && !mixed) break;
    }
    if (all(equal(sum,vec3(0.)))) return vec3(0.);
    return (temporal && !mixed ? first : sum/float(samples))*outsideBeam(p,L);
}

vec3 surfaceShadow(vec3 p,vec3 n,vec3 L,float local,bool secondary) {
    return terrainShadow(p,n,L)*actorVisibility(p,n,L);
}
