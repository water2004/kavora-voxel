// Sodium clips against horizontal and vertical distances independently.
// Keep the very same transition in the mesh producer and its consumer.
float terrainOverlap(vec3 pos) {
    float range=max(abs(pos.y),length(pos.xz));
    return smoothstep(.865,1.020,range/max(48.,terrainDistance));
}
