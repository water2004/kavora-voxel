// A pair is two diametrically opposed points on the light disk.
// Four rays with temporal reconstruction. With TAA off the
// non-rotating pattern must cover the disk within one frame.
int solarPairs() { return temporalEnabled>.5 ? 2 : 6; }
layout(binding=102,rgba16f) uniform image2D sunSignal;
layout(binding=103,rgba16f) uniform image2D sunGuide;
layout(binding=106,rgba16f) uniform image2D spatialSun;
