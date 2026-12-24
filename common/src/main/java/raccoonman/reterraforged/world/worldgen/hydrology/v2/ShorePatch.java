package raccoonman.reterraforged.world.worldgen.hydrology.v2;

// One 16x16 field of nearest wet offsets. Each row, including the
// search halo, fits in 48 bits. A hit pairs the 10-bit offset index
// (796 offsets) with the lake number from this raster. No terrain
// heights, tile references or results of applying a floor are cached.
final class ShorePatch {
    static final int SLOTS = 64;
    static final long BYTES = AdaptiveLeaves.arrayBytes(8L * SLOTS)
        + SLOTS * (64L + AdaptiveLeaves.arrayBytes(8L * 48) + AdaptiveLeaves.arrayBytes(4L * 256));
    final long[] wet = new long[48];
    final int[] nearest = new int[256];
    int x, z;
    double reach;

    static ShorePatch[] create() {
        ShorePatch[] patches = new ShorePatch[SLOTS];
        for (int i = 0; i < patches.length; i++) patches[i] = new ShorePatch();
        return patches;
    }
}
