package raccoonman.reterraforged.world.worldgen.structure;

import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSamples;

/**
 * The cell lookup of a world with REALISTIC on. On a thread that is placing the rings of a structure set, and only while it is (see
 * {@link #forRings}), it answers from RTF's own terrain without the overlay, exactly as the lookup of REALISTIC off answers before any
 * tile exists; everywhere else it is the world's lookup unchanged. That holds for the structure sets of every mod that are placed in
 * concentric rings, not for strongholds alone.
 * <p>
 * The rings are placed at every start of a world by a biome search around each of their points, for strongholds 128 points out to about
 * 24,000 blocks. Through the overlay that search has to compute every landmass near a point before the first chunk of a new world is
 * there; from RTF's own biomes the rings lie where they lie with REALISTIC off. The chunk biome stage, structures and every other search
 * keep reading through the overlay, and /locate biome wherever it is decided. So no biome of a chunk depends on the rings, and a structure
 * whose place turns out to have a biome the structure does not allow on the finished land is not generated, by the game's own check.
 */
public final class StrongholdRingLookup extends WorldLookup {
	private static final ThreadLocal<StrongholdRingLookup> PLACING = new ThreadLocal<>();

	private final float waterLevel;
	private final float beachLevel;
	/** Of RTF's own terrain, apart from the world's samples. No tile ever gives one. */
	private final CellSamples terrainSamples = new CellSamples(false, null);

	public StrongholdRingLookup(GeneratorContext context) {
		super(context);
		this.waterLevel = context.levels.water;
		this.beachLevel = context.levels.water(5);
	}

	@Override
	public boolean applyCell(Cell cell, int x, int z, boolean load, boolean applyClimate) {
		if (PLACING.get() != this) {
			return super.applyCell(cell, x, z, load, applyClimate);
		}
		// WorldLookup's path without an overlay and without a tile: the world's tiles hold the overlay.
		this.getHeightmap().apply(cell, x, z, applyClimate);
		if (cell.terrain == TerrainType.COAST && cell.height > this.waterLevel && cell.height <= this.beachLevel) {
			cell.terrain = TerrainType.BEACH;
		}
		if (cell.terrain == TerrainType.ISLAND_BEACH && cell.height > this.waterLevel && cell.height <= this.beachLevel) {
			cell.terrain = TerrainType.BEACH;
		}
		return false;
	}

	@Override
	public @Nullable CellSamples samples() {
		return PLACING.get() == this ? this.terrainSamples : super.samples();
	}

	/** Whether the calling thread is placing rings now. */
	public static boolean placing() {
		return PLACING.get() != null;
	}

	/**
	 * The search for one ring position, as the game hands it to its background executor: unchanged unless the world's lookup is this
	 * one; then it answers from RTF's own terrain on whichever thread runs it, for as long as it runs. Its samples are kept apart
	 * ({@link #samples}), so no answer crosses the boundary.
	 */
	public static <T> Supplier<T> forRings(@Nullable WorldLookup lookup, Supplier<T> search) {
		if (!(lookup instanceof StrongholdRingLookup)) {
			return search;
		}
		return () -> fromTerrain(lookup, search);
	}

	/**
	 * Runs a search on this thread from RTF's own terrain for the given world's lookup. The REALISTIC spawn search uses the same
	 * scope as the rings. A nested search restores the caller's lookup when it exits.
	 */
	public static <T> T fromTerrain(@Nullable WorldLookup lookup, Supplier<T> search) {
		if (!(lookup instanceof StrongholdRingLookup ringLookup)) {
			return search.get();
		}
		StrongholdRingLookup previous = PLACING.get();
		CellSampler.clearThreadLocalCache();
		PLACING.set(ringLookup);
		try {
			return search.get();
		} finally {
			if (previous == null) {
				PLACING.remove();
			} else {
				PLACING.set(previous);
			}
			CellSampler.clearThreadLocalCache();
		}
	}
}
