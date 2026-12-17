#ifndef ACTOR_TRACE
#define ACTOR_TRACE
#include "actor_tree.glsl"
#include "api/actors.glsl"
#include "api/model_textures.glsl"

// Integrate parallel chords of the emitter disk. Clip each chord against
// the three projected edge half-planes and the light plane. The union's
// outer interval approximates small disjoint gaps within one chord.
const vec4 chordY=vec4(-.75,-.25,.25,.75);
const vec4 chordX=vec4(.6614378,.9682458,.9682458,.6614378);

void clipChord(inout vec4 left,inout vec4 right,vec3 plane,mat3 beam,float bias) {
    vec3 h=plane*beam;
    vec4 edge=(bias-h.z-chordY*h.y)/(abs(h.x)>1e-20?h.x:1e-20);
    if (h.x>=0.) left=max(left,edge);
    else right=min(right,edge);
}

void actorCover(ActorTriangle face,vec3 p,mat3 beam,bool carried,inout vec4 low,inout vec4 high) {
    vec3 a=face.point-p;
    vec3 n=cross(face.edge1,face.edge2);
    float offset=dot(a,n);
    // Reject faces outside the finite beam, including the emitting item.
    if (abs(offset)<.001*length(n)) return;
    if (carried && face.item!=0u) {
        vec3 toLight=beam[2]-a;
        if (length(toLight)<max(length(face.edge1),length(face.edge2))+length(beam[0])) return;
    }
    float side=offset>=0.?1.:-1.;
    vec3 e0=cross(a,face.edge1)*side,e2=cross(face.edge2,a)*side;
    n*=side;
    vec4 left=-chordX,right=chordX;
    clipChord(left,right,e0,beam,0.);
    clipChord(left,right,e2,beam,0.);
    clipChord(left,right,n-e0-e2,beam,0.);
    clipChord(left,right,n,beam,abs(offset));
    bvec4 valid=lessThan(left,right);
#ifdef KV_MODEL_INDEXING
    // Sample the visible segment of each chord, not the centre of the
    // triangle. Edge functions are the perspective barycentric numerators.
    if (any(valid)) {
        ActorDraw draw=actorDraw(face.draw);
        uint tex=actorTexture(face.draw,KV_TEXTURE_Sampler0);
        if (tex!=0u && (draw.flags&DRAW_CUTOUT)!=0u && draw.cutoff>0.) {
            uvec3 ids=triangleVertices(draw,face.primitive);
            vec2 uv0=actorVertex(ids.x).uv;
            mat2 basis=mat2(actorVertex(ids.y).uv-uv0,actorVertex(ids.z).uv-uv0);
            for (int k=0;k<4;k++) if (valid[k]) {
                vec3 ray=beam*vec3(.5*(left[k]+right[k]),chordY[k],1.);
                vec2 uv=uv0+basis*(vec2(dot(ray,e2),dot(ray,e0))/dot(ray,n));
                valid[k]=modelSampleLod(tex,uv,0.,vec4(1.)).a>=draw.cutoff;
            }
        }
    }
#endif
    low=mix(low,min(low,left),valid);
    high=mix(high,max(high,right),valid);
}

float actorLight(vec3 p,vec3 delta,vec3 d,float radius,bool carried) {
    uint leaves=actors.summary.x;
    if (leaves==0u) return 1.;
    p-=eye;
    float reach=length(delta);
    vec3 inv=mix(vec3(-1.),vec3(1.),greaterThanEqual(d,vec3(0.)))/max(vec3(1e-20),abs(d));
    vec3 up=abs(d.y)<.9 ? vec3(0.,1.,0.) : vec3(1.,0.,0.);
    vec3 x=normalize(cross(d,up)),y=cross(d,x);
    // Rotate the integration axis away from the prevalent block directions.
    mat3 beam=mat3(radius*(.8*x+.6*y),radius*(.8*y-.6*x),delta);
    vec4 low=chordX,high=-chordX;
    uint node=1u;
    while (node>0u) {
        ActorBounds box=actors.nodes[node];
        vec3 a=(box.lo-p-radius)*inv,b=(box.hi-p+radius)*inv;
        vec3 lo=min(a,b),hi=max(a,b);
        if (box.lo.x<=box.hi.x && max(0.,max(lo.x,max(lo.y,lo.z)))<=min(reach,min(hi.x,min(hi.y,hi.z)))) {
            if (node<leaves) {
                node*=2u;
                continue;
            }
            for (uint j=box.begin;j<box.end;j++)
                actorCover(dynamicMesh.faces[j],p,beam,carried,low,high);
            if (all(greaterThanEqual(high-low,2.*chordX))) return 0.;
        }
        // Ascend past completed right children. No depth limit or per-ray stack.
        while ((node&1u)!=0u) node>>=1u;
        if (node!=0u) node++;
    }
    return 1.-dot(max(high-low,vec4(0.)),vec4(1./6.5187344));
}
#endif
