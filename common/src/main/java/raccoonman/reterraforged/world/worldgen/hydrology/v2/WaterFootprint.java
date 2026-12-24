package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Caller-provided, reusable result of {@link FluvialReader#footprint}: water inside a square of blocks (for previews). */
public final class WaterFootprint {
    /** Some block of the square is owned. */
    public boolean owned;
    /** A channel's wetted band reaches the square (conservative: it may only clip a corner between block centres). */
    public boolean channel;
    /** A lake node lies within 1.5 spacings of the square (conservative; lake outlines are resolved to the lattice here). */
    public boolean lake;
    /** BlockSample.LAKE when a lake reaches the square, else BlockSample.CHANNEL when a channel does, else BlockSample.NONE. */
    public byte water;
    /** Level of that water: the lake's level, or the level of the reaching channel nearest the square's centre; NaN if none. */
    public double level;
    /** Widest reaching channel, blocks; NaN when none. */
    public double width;
    public int stream;
    public int lakeIndex;
}
