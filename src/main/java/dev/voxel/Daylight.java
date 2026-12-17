package dev.voxel;

/** The sky follows the actual orbits. Cast shadows from the centre of the visible part of the sun. */
public record Daylight(float x, float y, float lightX, float lightY, boolean moon, float weight) {
    public static final float RADIUS = .0265f;

    public static Daylight at(float angle) {
        float x = (float)-Math.sin(angle), y = (float)Math.cos(angle);
        if (y >= RADIUS) return new Daylight(x, y, x, y, false, 1);

        // At first or last contact switch the shared shadow map when its
        // contribution is zero. Moon and sun radiance are still integrated
        // independently over the sky and along unoccluded paths.
        float gap = y + RADIUS;
        if (gap < 0) return new Daylight(x, y, -x, -y, true, ease(-gap / .022f));

        float centre = .5f * gap;
        float horizontal = Math.copySign((float)Math.sqrt(1 - centre * centre), x);
        return new Daylight(x, y, horizontal, centre, false, ease(gap / .010f));
    }

    private static float ease(float t) {
        t = Math.min(1, t);
        return t * t * (3 - 2 * t);
    }
}
