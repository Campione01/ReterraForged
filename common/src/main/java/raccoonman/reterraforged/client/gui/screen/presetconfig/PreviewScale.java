package raccoonman.reterraforged.client.gui.screen.presetconfig;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

public final class PreviewScale {
    public static final double MIN_ZOOM = 1.0D;
    public static final double MAX_ZOOM = 100.0D;
    public static final int MAP_TILE_FACTOR = 4;
    public static final int MAP_SAMPLE_RESOLUTION = (1 << 4) << MAP_TILE_FACTOR;
    public static final int ISOMETRIC_TILE_FACTOR = MAP_TILE_FACTOR;
    public static final int ISOMETRIC_SAMPLE_RESOLUTION = MAP_SAMPLE_RESOLUTION;

    private PreviewScale() {
    }

    public static int sampleScale(double zoom) {
        return Math.max(1, worldSpan(zoom) / MAP_SAMPLE_RESOLUTION);
    }

    public static float isometricSampleScale(double zoom, int viewportWidth) {
        int visibleSamples = isometricVisibleSamples(viewportWidth, ISOMETRIC_SAMPLE_RESOLUTION);
        return worldSpan(zoom) / (float) visibleSamples;
    }

    public static int isometricVisibleSamples(int viewportWidth, int tileSize) {
        return Math.min(tileSize, Math.max(1, viewportWidth / isometricHalfWidth(viewportWidth, tileSize)));
    }

    public static int isometricHalfWidth(int viewportWidth, int tileSize) {
        float rawBlockWidth = (float) viewportWidth / tileSize * 0.85F;
        return Math.max(1, (int) (rawBlockWidth / 2.0F));
    }

    public static int isometricHalfHeight(int viewportWidth, int tileSize) {
        return Math.max(1, isometricHalfWidth(viewportWidth, tileSize) / 2);
    }

    public static int worldSpan(double zoom) {
        double clamped = clamp(zoom);
        int referenceScale = NoiseUtil.round(1.5F * (101.0F - (float) clamped));
        return MAP_SAMPLE_RESOLUTION * referenceScale;
    }

    public static float heightScaleFactor(double zoom) {
        float progress = (float) ((clamp(zoom) - MIN_ZOOM) / (MAX_ZOOM - MIN_ZOOM));
        return NoiseUtil.lerp(3.0F, 35.0F, progress * progress);
    }

    private static double clamp(double zoom) {
        return Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoom));
    }
}
