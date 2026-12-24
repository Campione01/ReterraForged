package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;

/**
 * The tiles of one structure search, on its thread: the same tiles that chunk generation reads, but only where hydrology is decided. A
 * tile that is missing is made for the search alone. A level keeps its tiles for a minute, and a search can look at hundreds.
 */
public final class DecidedTiles {
	/** One place can lie at a corner between four tiles, and the next place usually needs others. */
	private static final int MAX_TILES = 4;

	private record Key(TileCache level, int tileX, int tileZ) { }

	private final Map<Key, Tile> own = new LinkedHashMap<>(MAX_TILES * 2, 0.75F, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<Key, Tile> eldest) {
			// Not closed: that would give its cells to another tile while a structure may still read them.
			return this.size() > MAX_TILES;
		}
	};
	/** By the generator of a level: the one that makes its missing tiles, on workers that no tile of the world waits for. */
	private final Map<TileGenerator, TileGenerator> generators = new HashMap<>();

	/**
	 * @throws HydrologySearch.Unavailable where hydrology is not decided
	 * @throws java.util.concurrent.CompletionException when the tile could not be made
	 */
	Tile provide(TileCache level, int tileX, int tileZ) {
		HydrologySearch.checkTime();
		Tile tile = level.provideIfFinished(tileX, tileZ);
		if (tile != null) return tile;
		var key = new Key(level, tileX, tileZ);
		tile = this.own.get(key);
		if (tile == null) {
			tile = HydrologySearch.await(this.begin(level, tileX, tileZ));
			this.own.put(key, tile);
		}
		return tile;
	}

	/**
	 * Whether the tile is there, so that nothing has to be made to read it.
	 *
	 * @throws HydrologySearch.Unavailable where it could not be made either
	 */
	public boolean holds(TileCache level, int tileX, int tileZ) {
		if (this.own.containsKey(new Key(level, tileX, tileZ)) || level.provideIfFinished(tileX, tileZ) != null) return true;
		try (var lease = retainDecided(level, tileX, tileZ)) {
			return false;
		}
	}

	private CompletableFuture<Tile> begin(TileCache level, int tileX, int tileZ) {
		try (var lease = retainDecided(level, tileX, tileZ)) {
			return this.generators.computeIfAbsent(level.getGenerator(), world -> world.sharing(ThreadPools.BACKGROUND)).generate(tileX, tileZ);
		}
	}

	private static FluvialOverlay.ReadLease retainDecided(TileCache level, int tileX, int tileZ) {
		FluvialOverlay overlay = level.getGenerator().getFluvialOverlay();
		var area = level.getGenerator().hydrologyFootprint(tileX, tileZ);
		var lease = overlay.retainRange(area.minX(), area.minZ(), area.maxX(), area.maxZ());
		boolean decided = false;
		try {
			decided = overlay.classifyRange(area.minX(), area.minZ(), area.maxX(), area.maxZ()) != FluvialOverlay.RangeStatus.NEEDS_PREPARATION;
			if (!decided) throw HydrologySearch.unavailable();
			return lease;
		} finally {
			if (!decided) lease.close();
		}
	}
}
