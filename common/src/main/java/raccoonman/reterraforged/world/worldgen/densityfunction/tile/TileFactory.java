package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

public interface TileFactory {
	Tile provide(int tileX, int tileZ);
	
	void queue(int tileX, int tileZ);
	
	/** Forgets a tile at once. Whoever holds it can go on reading it. */
	void drop(int tileX, int tileZ);

	/**
	 * Reports that a chunk has its features. A tile is forgotten when every chunk whose terrain may read it has been reported. With Realistic
	 * Hydrology the carvers of chunks up to 8 away read it for their biomes: one that comes later makes the same tile again.
	 */
	void dropAtChunk(int chunkX, int chunkZ);

	int chunkToTile(int chunkCoord);
	
	default Tile provideAtChunk(int chunkX, int chunkZ) {
		return this.provide(this.chunkToTile(chunkX), this.chunkToTile(chunkZ));
	}

	default void queueAtChunk(int chunkX, int chunkZ) {
		this.queue(this.chunkToTile(chunkX), this.chunkToTile(chunkZ));
	}
}
