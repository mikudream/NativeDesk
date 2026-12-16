package io.mikudream.nativedesk.hooks;

/** Compensate only the extent of one task. Its physical origin is not scaled by this ROM. */
final class TileGeometry {
    private TileGeometry() {}
    static int logicalExtent(int physicalPixels, float scale) {
        if (physicalPixels <= 0 || physicalPixels > 16384 || !Float.isFinite(scale) || scale < 0.25f || scale > 1.01f)
            throw new IllegalArgumentException("Unverified task geometry");
        return Math.round(physicalPixels / scale);
    }
}
