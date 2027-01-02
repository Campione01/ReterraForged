package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The exact ground of the columns that a landmass owns. */
@FunctionalInterface
public interface OwnedBase {
    /** Exact reader base in blocks. NaN denotes absent or uncertified owned support. */
    double height(int x, int z);

    /** Whether the column is owned. Workers ask this too: override it where {@link #height} belongs to the solving thread. */
    default boolean owns(int x, int z) { return Double.isFinite(height(x, z)); }
}
