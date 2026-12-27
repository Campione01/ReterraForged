package raccoonman.reterraforged.world.worldgen.hydrology.v2;

// One 16x16 field of nearest wet offsets. Each row, including the
// search halo, fits in 48 bits. A hit pairs the 10-bit offset index
// (796 offsets) with the lake number from this raster. Four slots can
// also publish the lake mask and water constraints of a placement core.
final class ShorePatch {
    static final int SLOTS = 64;
    static final int BASINS = 4;
    static final long BYTES = bytes(SLOTS);

    static long bytes(int slots) {
        return AdaptiveLeaves.arrayBytes(8L * slots)
            + slots * (64L + AdaptiveLeaves.arrayBytes(8L * 48) + AdaptiveLeaves.arrayBytes(4L * 256))
            + (slots < BASINS ? 0 : BASINS * LakeBasin.Surface.bytes());
    }
    volatile LakeBasin.Surface basin;
    // Signed stream number plus one for the last lake approach at this slot.
    volatile int lakeLink;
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
