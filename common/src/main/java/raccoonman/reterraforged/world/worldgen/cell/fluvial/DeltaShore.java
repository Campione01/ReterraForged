package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Comparator;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

/**
 * The nearest dry land where a river left its old coast, one answer for the whole mouth. Older wetland marks use its climate
 * only where the game gives them frozen river. Any thread.
 */
public final class DeltaShore {
	private static final int STEP_BLOCKS = 16;
	private static final int REACH_BLOCKS = 256;
	/** Terrains whose answer is kept: the world's, its mirrors' and those of the far view. */
	private static final int MOST_KEPT = 8;
	/** Places around the mouth, x and z in blocks, the nearest first. */
	private static final int[][] AROUND = around();

	/** The land found on one terrain, null where there is none. The terrain is not kept alive by it. */
	private record Found(WeakReference<Heightmap> heightmap, @Nullable LandTemperature land, @Nullable Cell cell) {
	}

	private final int x;
	private final int z;
	private volatile Found[] found = {};

	/** The place in blocks. */
	public DeltaShore(int x, int z) {
		this.x = x;
		this.z = z;
	}

	private static int[][] around() {
		int steps = REACH_BLOCKS / STEP_BLOCKS;
		return IntStream.rangeClosed(-steps, steps).boxed()
			.flatMap(z -> IntStream.rangeClosed(-steps, steps).mapToObj(x -> new int[] { x * STEP_BLOCKS, z * STEP_BLOCKS }))
			.filter(at -> distance(at) <= REACH_BLOCKS * REACH_BLOCKS)
			.sorted(Comparator.<int[]>comparingInt(DeltaShore::distance).thenComparingInt(at -> at[1]).thenComparingInt(at -> at[0]))
			.toArray(int[][]::new);
	}

	private static int distance(int[] at) {
		return at[0] * at[0] + at[1] * at[1];
	}

	/** Whether a cell lies in the climates that have no swamp. */
	static boolean isColdest(Cell cell) {
		return cell.temperature < Temperature.LEVEL_0.max();
	}

	/**
	 * Gives a column of wetland the climate at the mouth where its own would be a river's. Without land near the mouth, and with a biome
	 * source that has no table, the column stays as it is. Its terrain and height never change.
	 */
	void lend(Cell cell, Heightmap heightmap, LandTemperature land) {
		if (isRiver(cell, heightmap, land)) this.lendLand(cell, heightmap, land);
	}

	/** New mouth flats and spits use the same shore across their whole footprint, also in previews without a biome table. */
	boolean lendLand(Cell cell, Heightmap heightmap, @Nullable LandTemperature land) {
		Cell from = this.land(heightmap, land);
		if (from == null) return false;
		cell.temperature = from.temperature;
		cell.moisture = from.moisture;
		cell.regionTemperature = from.regionTemperature;
		cell.continentEdge = from.continentEdge;
		cell.erosion = from.erosion;
		cell.weirdness = from.weirdness;
		cell.biomeRegionId = from.biomeRegionId;
		cell.macroBiomeId = from.macroBiomeId;
		cell.biome = from.biome;
		if (cell.fluvialSurface()) cell.regionMoisture = from.regionMoisture;
		return true;
	}

	/** Whether the biome source gives a cell the same biome as a river in its climate. */
	private static boolean isRiver(Cell cell, Heightmap heightmap, @Nullable LandTemperature land) {
		if (land == null) return Math.abs(cell.weirdness) <= Weirdness.VALLEY.max();
		Climate.TargetPoint target = FluvialMarks.landClimate(cell, heightmap);
		Biome biome = land.biome(target);
		return biome != null && biome == land.biome(new Climate.TargetPoint(target.temperature(), target.humidity(), target.continentalness(),
			Climate.quantizeCoord(FluvialMarks.RIVER_EROSION), target.depth(), Climate.quantizeCoord(FluvialMarks.RIVER_WEIRDNESS)));
	}

	// Two threads may both search at first. They find the same.
	@Nullable
	private Cell land(Heightmap heightmap, @Nullable LandTemperature land) {
		Found[] known = this.found;
		for (Found one : known) {
			if (one.land == land && one.heightmap.refersTo(heightmap)) {
				return one.cell;
			}
		}
		Cell cell = this.search(heightmap, land);
		this.found = Stream.concat(Stream.of(new Found(new WeakReference<>(heightmap), land, cell)),
			Arrays.stream(known).filter(one -> !one.heightmap.refersTo(null)).limit(MOST_KEPT - 1)).toArray(Found[]::new);
		return cell;
	}

	/** The nearest land that is no beach. Where a flat coast has none within reach, its nearest land. */
	@Nullable
	private Cell search(Heightmap heightmap, @Nullable LandTemperature land) {
		Cell cell = new Cell(), coast = null;
		for (int[] at : AROUND) {
			heightmap.applyLand(cell.reset(), this.x + at[0], this.z + at[1], true);
			boolean beach = canBeBeach(cell, heightmap);
			if (beach && coast != null || !isDryLand(cell, heightmap) || isRiver(cell, heightmap, land)) {
				continue;
			}
			if (!beach) {
				return cell;
			}
			coast = cell;
			cell = new Cell();
		}
		return coast;
	}

	private static boolean isDryLand(Cell cell, Heightmap heightmap) {
		Terrain terrain = cell.terrain;
		return cell.height > heightmap.levels().water && !terrain.isSubmerged() && !terrain.isWetland()
			&& terrain != TerrainType.ISLAND_BEACH && terrain != TerrainType.MUSHROOM_FIELDS;
	}

	/** Whether a coast is so low that its own columns can be beach. Its climate is still that of the land. */
	private static boolean canBeBeach(Cell cell, Heightmap heightmap) {
		return cell.terrain.isCoast() && cell.height + Math.min(0.0F, cell.beachNoise) < heightmap.levels().water(5);
	}
}
