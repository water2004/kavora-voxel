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

// RGB is direct transmittance, W is the blocker range in metres.
// Traversal order is unspecified. Take the closest committed opaque hit
// or, on a transmitted path, the first attenuating layer along the ray.
vec4 traceShadowSegment(vec3 p,vec3 L,float distanceLimit) {
    vec3 origin=p+vec3(originFrame.xyz-rays.anchor.xyz);
    rayQueryEXT query;
    rayQueryInitializeEXT(query,casters,gl_RayFlagsNoneEXT,255u,
                          origin,0.,L,distanceLimit);
    vec3 tr=vec3(1.);
    float layer=1e30;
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
                layer=min(layer,t);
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
            layer=min(layer,rayQueryGetIntersectionTEXT(query,false));
            tr*=pow(mix(vec3(.08),vec3(.98),texel.rgb),vec3(materialScale.w));
        } else if (texel.a>.1) {
            if (material==2u) {
                layer=min(layer,rayQueryGetIntersectionTEXT(query,false));
                tr*=mix(vec3(1.),vec3(.26,.43,.16),texel.a);
            }
            else rayQueryConfirmIntersectionEXT(query);
        }
    }
    if (rayQueryGetIntersectionTypeEXT(query,true)!=gl_RayQueryCommittedIntersectionNoneEXT)
        return vec4(0.,0.,0.,rayQueryGetIntersectionTEXT(query,true));
    return vec4(tr,layer<1e30 ? layer : 0.);
}
