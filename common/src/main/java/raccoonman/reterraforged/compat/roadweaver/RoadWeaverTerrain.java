package raccoonman.reterraforged.compat.roadweaver;

import java.util.Arrays;
import java.util.BitSet;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.biome.territory.Site;
import raccoonman.reterraforged.world.worldgen.biome.territory.SurfaceBiomes;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.climate.ClimateModule;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.TerrainBatch;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.ShoreSmoothing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SideSteps;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

/** Sparse terrain for RoadWeaver's initial corridor search. Final road placement still needs the generated surface. */
public final class RoadWeaverTerrain {
	public static final byte DRY = 0, RIVER = 1, LAKE = 2, SEA = 3;
	public static final int NO_WATER = WaterSurfaceResolver.NO_WATER;
	private static final int BATCH = 256;
	// A bluff reaches nine blocks from a channel. One further row is needed for the seal beside water.
	private static final int RADIUS = 10, SIDE = 2 * RADIUS + 1;

	private RoadWeaverTerrain() {}

	/**
	 * Caller-owned arrays in row order. The floor and water surface are the highest solid and water blocks respectively.
	 * Dry points have {@link #NO_WATER}. The surface holders are optional: the array is null without a managed biome table
	 * and a slot can be null if no biome covers it. Water depth and biome tags answer different questions.
	 */
	public record Grid(int[] floorY, int[] waterY, byte[] kind, @Nullable Holder<Biome>[] biomes) {}

	/**
	 * Samples (originX + column * step, originZ + row * step) in blocks, including any margin the caller needs.
	 * Width and height are positive point counts. A steep bank can read ten blocks past a point. A shore within
	 * half a block of the top sea block also reads a neighbourhood sized by the preset's smoothing passes.
	 * Call from workers only. This is safe on concurrent workers, but on the server thread it would stop ticks while
	 * waiting for undecided land. Preparation failures propagate. A bounded structure search retains its non-waiting rules.
	 * No result or workspace is shared between requests.
	 *
	 * @return null if this level has no RTF terrain
	 */
	@Nullable
	public static Grid sample(ServerLevel level, int originX, int originZ, int width, int height, int step) {
		var state = level.getChunkSource().randomState();
		if (!((Object) state instanceof RTFRandomState random)) return null;
		var context = random.generatorContext();
		return context == null ? null : sample(context, SurfaceBiomes.of(state), originX, originZ, width, height, step);
	}

	static Grid sample(GeneratorContext context, @Nullable SurfaceBiomes biomes, int x, int z, int width, int height, int step) {
		if (width <= 0 || height <= 0 || step <= 0) throw new IllegalArgumentException("Expected positive point counts and step");
		int count = Math.multiplyExact(width, height);
		int lastX = Math.toIntExact(x + (long) (width - 1) * step);
		int lastZ = Math.toIntExact(z + (long) (height - 1) * step);
		var overlay = context.fluvialOverlay();
		try (var lease = overlay == null ? null : overlay.retain(x, z, lastX, lastZ)) {
			boolean search = overlay != null && HydrologySearch.active(overlay);
			if (overlay != null && !search) overlay.intersects(x, z, lastX, lastZ);
			return read(context.generator.getHeightmap(), overlay, context.generator.marksShores(), biomes, search,
				x, z, width, count, step, context.preset.filters());
		}
	}

	@SuppressWarnings("unchecked")
	private static Grid read(Heightmap map, @Nullable FluvialOverlay overlay, boolean shores, @Nullable SurfaceBiomes biomes,
			boolean search, int x, int z, int width, int count, int step, FilterSettings filters) {
		var result = new Grid(new int[count], new int[count], new byte[count], biomes == null ? null : (Holder<Biome>[]) new Holder<?>[count]);
		var banks = new BitSet(count);
		var coast = new Coast(map, overlay, shores, search, filters);
		sampleColumns(map, overlay, shores, search, x, z, width, count, step, null, (i, bx, bz, cell, owned) -> {
			coast.smooth(cell, bx, bz);
			write(result, i, cell, map.levels(), owned);
			if (owned && result.kind[i] == DRY && cell.fluvialLandform == FluvialLandform.BANK) banks.set(i);
			if (biomes != null) {
				if ((cell.terrain == TerrainType.COAST || cell.terrain == TerrainType.ISLAND_BEACH)
						&& cell.height > map.levels().water && cell.height <= map.levels().water(5)) cell.terrain = TerrainType.BEACH;
				result.biomes[i] = biomes.surfaceBiome(cell, map, bx, bz, owned, false, false, null, Site.NONE);
			}
		});
		if (overlay != null && !banks.isEmpty()) {
			shapeBluffs(result, banks, map, overlay, shores, search, x, z, width, step);
		}
		return result;
	}

	private static boolean highFace(Grid grid, int floor, int neighbour) {
		return grid.kind[neighbour] == RIVER && floor - grid.waterY[neighbour] > 4;
	}

	/** Only a visible bank high above its river needs the detailed dry ledges. Reuse one small neighbourhood per request. */
	private static void shapeBluffs(Grid grid, BitSet banks, Heightmap map, FluvialOverlay overlay, boolean shores,
			boolean search, int x, int z, int width, int step) {
		BankPatch patch = null;
		for (int i = banks.nextSetBit(0); i >= 0; i = banks.nextSetBit(i + 1)) {
			int floor = grid.floorY[i], col = i % width;
			boolean steep = col > 0 && highFace(grid, floor, i - 1) || col + 1 < width && highFace(grid, floor, i + 1)
					|| i >= width && highFace(grid, floor, i - width)
					|| i < grid.kind.length - width && highFace(grid, floor, i + width);
			if (!steep) continue;
			if (patch == null) patch = new BankPatch();
			Cell bank = patch.read(map, overlay, shores, search, x + col * step, z + i / width * step);
			if (bank != null) grid.floorY[i] = WaterSurfaceResolver.floorY(bank, map.levels());
		}
	}

	static final class BankPatch {
		private final Cell[] cells = new Cell[SIDE * SIDE];

		BankPatch() {
			Arrays.setAll(cells, j -> new Cell());
		}

		/** The centre of a unit-spaced tile, valid until the next read. */
		@Nullable Cell read(Heightmap map, FluvialOverlay overlay, boolean shores, boolean search, int x, int z) {
			int left = x - RADIUS, north = z - RADIUS;
			int right = left + SIDE - 1, south = north + SIDE - 1;
			try (var lease = overlay.retain(left, north, right, south)) {
				if (!search) overlay.intersects(left, north, right, south);
				var scratch = overlay.newScratch();
				SideSteps steps = SideSteps.tile(scratch, cells, SIDE, left, north, map.levels());
				if (steps == null) return null;
				sampleColumns(map, overlay, shores, search, left, north, SIDE, cells.length, 1,
					new Face(steps, scratch), (j, bx, bz, cell, owned) -> cells[j].copyFrom(cell));
				SideSteps.finish(scratch);
				return cells[cells.length / 2];
			}
		}
	}

	private record Face(SideSteps steps, Object scratch) {}

	@FunctionalInterface
	private interface Sink {
		void accept(int i, int x, int z, Cell cell, boolean owned);
	}

	private static void sampleColumns(Heightmap map, @Nullable FluvialOverlay overlay, boolean shores, boolean search,
			int x, int z, int width, int count, int step, @Nullable Face face, Sink sink) {
		int capacity = Math.min(count, BATCH);
		var cells = new Cell[capacity];
		Arrays.setAll(cells, i -> new Cell());
		float[] xs = new float[capacity], zs = new float[capacity];
		var terrain = map.terrainBatch(capacity);
		var climate = map.climate().biomeNoise().batch(capacity);
		var view = climate == null ? map : map.withClimateBatch(climate);
		Object scratch = face != null ? face.scratch : overlay == null ? null : overlay.newScratch();
		for (int first = 0; first < count; ) {
			int n = Math.min(count - first, capacity);
			for (int i = 0; i < n; i++) {
				xs[i] = x + (first + i) % width * step;
				zs[i] = z + (first + i) / width * step;
				cells[i].reset();
			}
			terrain.filters(cells, xs, zs, n);
			Heightmap weather = climate != null && terrain.locate(climate, xs, zs, n) ? view : map;
			for (int i = 0; i < n; i++) {
				int bx = (int) xs[i], bz = (int) zs[i];
				Cell cell = cells[i];
				boolean owned = shape(map, overlay, scratch, cell, bx, bz, search);
				map.finishTerrain(cell, bx, bz);
				weather.applyClimate(cell, bx, bz, true);
				if (owned) {
					FluvialMarks.afterClimate(overlay, cell, map, bx, bz);
					// Ordinary points compose wet beds and shores without asking for the surrounding dry terrain.
					if (face != null) face.steps.column(first + i);
					if (shores) overlay.composeWithShores(cell, bx, bz, scratch);
					else overlay.compose(cell, bx, bz, scratch);
				}
				sink.accept(first + i, bx, bz, cell, owned);
			}
			first += n;
		}
	}

	private static boolean shape(Heightmap map, @Nullable FluvialOverlay overlay, Object scratch, Cell cell,
			int x, int z, boolean search) {
		if (search) {
			HydrologySearch.checkTime();
			if (overlay instanceof FluvialOverlay.Lazy lazy) lazy.requireSearchReady(x, z);
		}
		boolean owned = overlay != null && overlay.owns(x, z);
		if (owned) {
			FluvialMarks.mark(overlay, map, cell, x, z, scratch);
			VolcanoPopulator.modifyVolcanoType(cell, map.levels());
		} else if (overlay != null && overlay.suppressesLegacyRivers(cell, x, z)) {
			VolcanoPopulator.modifyVolcanoType(cell, map.levels());
		} else {
			map.applyRivers(cell, x, z, map.continent().getRivermap(cell));
		}
		return owned;
	}

	/** Only a column close enough to change sides of the water line asks for its neighbours. */
	private static final class Coast {
		private final Heightmap map;
		private final @Nullable FluvialOverlay overlay;
		private final boolean shores, search;
		private final FilterSettings filters;
		private final ClimateModule.LastRegion region = new ClimateModule.LastRegion();
		private ShoreSmoothing window;
		private Cell[] cells;
		private float[] xs, zs;
		private TerrainBatch terrain;
		private Object scratch;

		Coast(Heightmap map, @Nullable FluvialOverlay overlay, boolean shores, boolean search, FilterSettings filters) {
			this.map = map;
			this.overlay = overlay;
			this.shores = shores;
			this.search = search;
			this.filters = filters;
		}

		void smooth(Cell centre, int x, int z) {
			var levels = map.levels();
			if (Math.abs(centre.height * levels.worldHeight - levels.waterY) > 0.5F || centre.erosionMask
					|| centre.fluvialRill != null || FluvialLandform.holdsWater(centre.fluvialLandform)
					|| filters.smoothing.iterations <= 0 || filters.smoothing.smoothingRadius <= 1 || filters.smoothing.smoothingRate == 0) return;
			if (window == null) {
				window = new ShoreSmoothing(filters, levels);
				int capacity = Math.min(BATCH, window.size() * window.size());
				cells = new Cell[capacity];
				Arrays.setAll(cells, i -> new Cell());
				xs = new float[capacity];
				zs = new float[capacity];
				terrain = map.terrainBatch(capacity);
				scratch = overlay == null ? null : overlay.newScratch();
			}
			int radius = window.size() / 2;
			try (var lease = overlay == null ? null : overlay.retain(x - radius, z - radius, x + radius, z + radius)) {
				if (overlay != null && !search) overlay.intersects(x - radius, z - radius, x + radius, z + radius);
				fill(centre, x - radius, z - radius);
				centre.height = window.centre();
				map.finishTerrain(centre, x, z);
				if (overlay != null && overlay.owns(x, z)) {
					if (shores) overlay.composeWithShores(centre, x, z, scratch);
					else overlay.compose(centre, x, z, scratch);
				}
			}
		}

		private void fill(Cell centre, int left, int north) {
			int side = window.size(), count = side * side;
			for (int first = 0; first < count; first += cells.length) {
				int n = Math.min(cells.length, count - first);
				for (int i = 0; i < n; i++) {
					xs[i] = left + (first + i) % side;
					zs[i] = north + (first + i) / side;
					cells[i].reset();
				}
				terrain.filters(cells, xs, zs, n);
				for (int i = 0; i < n; i++) {
					int x = (int) xs[i], z = (int) zs[i];
					Cell cell = cells[i];
					boolean owned = shape(map, overlay, scratch, cell, x, z, search);
					if (first + i == count / 2) {
						map.applyClimate(cell, x, z, true);
						if (owned) FluvialMarks.afterClimate(overlay, cell, map, x, z);
						centre.copyFrom(cell);
					} else {
						map.climate().applyCoast(cell, x, z, region);
					}
					window.put(first + i, cell);
				}
			}
		}
	}

	private static void write(Grid out, int i, Cell cell, Levels levels, boolean owned) {
		int floor = WaterSurfaceResolver.floorY(cell, levels);
		int top = WaterSurfaceResolver.surfaceY(cell, levels);
		byte kind;
		if (top > floor) {
			kind = cell.fluvialLandform == FluvialLandform.LAKE ? LAKE : RIVER;
		} else if (floor < levels.waterY) {
			top = levels.waterY;
			kind = !owned && cell.terrain.isLake() ? LAKE : !owned && cell.terrain.isRiver() ? RIVER : SEA;
		} else {
			kind = DRY;
			top = NO_WATER;
		}
		out.floorY[i] = floor;
		out.waterY[i] = top;
		out.kind[i] = kind;
	}
}
