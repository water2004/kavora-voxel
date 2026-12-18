float randomCell(ivec2 p, int period) {
    uvec2 q = uvec2(p) & uint(period - 1);
    uint h = q.x * 1597334677u + q.y * 3812015801u;
    h = (h ^ (h >> 16u)) * 2246822519u;
    h = (h ^ (h >> 13u)) * 3266489917u;
    return float(h ^ (h >> 16u)) * (1.0 / 4294967296.0);
}
