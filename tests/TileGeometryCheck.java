package io.mikudream.nativedesk.hooks;

/** Host-side regression check for TileGeometry; no device or Android stubs needed. */
public final class TileGeometryCheck {
    private static void check(int actual, int expected, String scenario) {
        if (actual != expected) {
            throw new AssertionError(scenario + ": expected " + expected + ", got " + actual);
        }
    }

    private static void expectInvalid(int px, float scale, String scenario) {
        try {
            TileGeometry.logicalExtent(px, scale);
            throw new AssertionError(scenario + ": expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // Expected boundary rejection.
        }
    }

    public static void main(String[] args) {
        check(TileGeometry.logicalExtent(960, 1.0f), 960, "scale 1.0");
        check(TileGeometry.logicalExtent(960, 0.5f), 1920, "scale 0.5");
        check(TileGeometry.logicalExtent(1000, 0.75f), 1333, "scale 0.75");
        check(TileGeometry.logicalExtent(1920, 1.01f), 1901, "scale 1.01");

        expectInvalid(0, 1.0f, "zero physicalPixels");
        expectInvalid(-100, 1.0f, "negative physicalPixels");
        expectInvalid(16385, 1.0f, "oversized physicalPixels");
        expectInvalid(960, 0.24f, "scale below 0.25");
        expectInvalid(960, 1.02f, "scale above 1.01");
        expectInvalid(960, Float.NaN, "NaN scale");
        expectInvalid(960, Float.POSITIVE_INFINITY, "Infinity scale");

        System.out.println("PASS: TileGeometry scaling and boundary guards verified");
    }
}
