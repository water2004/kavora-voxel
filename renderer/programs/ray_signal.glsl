// A pair is two diametrically opposed points on the light disk.
// With TAA off the
// non-rotating pattern must cover the disk within one frame.
int solarPairs() { return int(quality.shadow_rays)/2*(temporalEnabled>.5 ? 1 : 3); }
layout(binding=102,rgba16f) uniform image2D sunSignal;
layout(binding=103,rgba16f) uniform image2D sunGuide;
layout(binding=106,rgba16f) uniform image2D spatialSun;
