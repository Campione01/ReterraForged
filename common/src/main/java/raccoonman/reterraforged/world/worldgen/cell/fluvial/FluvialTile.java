package raccoonman.reterraforged.world.worldgen.cell.fluvial;

/** A column selection belongs to one fill or to placement after all fills have joined. */
public interface FluvialTile extends FluvialOverlay {
	interface Source {
		FluvialOverlay forTile(int chunks);
	}

	FluvialTile forFill();

	/** End this fill, or end the placement view after all accepted fills have settled. */
	default void finish() {}

	boolean selectForMark(float x, float z, int chunkX, int chunkZ, int column);

	boolean selectForPlacement(int x, int z, float worldX, float worldZ);
}
