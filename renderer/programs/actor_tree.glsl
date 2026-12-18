#ifndef ACTOR_TREE
#define ACTOR_TREE
// Complete binary heap. Leaves are consecutive packets of eight triangles.
// Packet order tracks submission order so the triangles of a model part
// tend to stay together. The first internal node has index one.
const uint PACKET=8u;
struct ActorBounds {
    vec3 lo;
    uint begin;
    vec3 hi;
    uint end;
};
struct ActorTriangle {
    vec3 point;
    uint draw;
    vec3 edge1;
    uint primitive;
    vec3 edge2;
    uint item;
};
#ifdef BUILD_ACTORS
#define TREE_ACCESS coherent
#else
#define TREE_ACCESS readonly
#endif
layout(std430,binding=134) TREE_ACCESS buffer ActorTree {
    uvec4 summary;
    ActorBounds nodes[];
} actors;
layout(std430,binding=135) TREE_ACCESS buffer ActorFaces {
    ActorTriangle faces[];
} dynamicMesh;
#undef TREE_ACCESS
#endif
