package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Raster access of the read layer, implemented by the caller (in memory in the lab, lazily loaded tiles behind a bounded
 * cache in the mod). Must be safe for concurrent calls when the reader is shared between threads.
 */
@FunctionalInterface
public interface TileSource {
    /** Tile (tx, tz), or null when it is absent: no owned node, correction zero, no water. */
    StoredForm.Tile tile(int tx, int tz);
}
