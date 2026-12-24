package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * A height source that can read many block columns in one call. It is owned by one thread, like every sampler from
 * {@link TerraceDrainage.ParallelHeightSource#pointSampler()}. A caller must also accept a plain
 * {@link TerraceDrainage.HeightSource}, because a list read is only a cheaper way to the same values.
 */
public interface HeightColumns extends TerraceDrainage.HeightSource {
    /** Columns of one world square of this edge, aligned to multiples of it, are cheapest when they follow each other. */
    int PAGE = 32;

    /** Bytes a lane sets aside for the scratch behind its list reads. */
    long SCRATCH_BYTES = 192L << 10;

    /**
     * Writes to {@code heights[i]} the exact value of {@link #height(int, int)} for column {@code (x[i], z[i])},
     * for every {@code i < count}. Positions are world blocks and must be distinct, heights are blocks, NaN means that
     * the base has no sample there. The arrays belong to the caller and are never null. When the call throws, the
     * content of {@code heights} is undefined.
     */
    void heights(int[] x, int[] z, int count, float[] heights);
}
