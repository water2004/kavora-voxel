package dev.kavora.shaders.vk;

/** A pack-produced, tightly packed stream of float XYZ triangles or
 * min/max XYZ boxes, already in the coordinate space of the pack's rays. */
record PrimitivePlan(int binding,Type type,String count,boolean opaque) {
    enum Type {
        triangles(36), aabbs(24);
        final int bytes;
        Type(int bytes) { this.bytes=bytes; }
    }
}
