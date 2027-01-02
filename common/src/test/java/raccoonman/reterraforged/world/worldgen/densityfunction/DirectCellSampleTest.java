package raccoonman.reterraforged.world.worldgen.densityfunction;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.QuartPos;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.SyntheticOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler.Field;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TestTiles;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.structure.StrongholdRingLookup;

/** What the samplers behind {@code randomState.sampler()} cost and answer: one cell for all fields, with the values of a cell worked out for each. */
class DirectCellSampleTest {
	/** The middle of the overlay's land, with a channel, a lake and a bump around it. */
	private static final int CENTER = 60000, CENTER_CHUNK = CENTER >> 4, FAR_CHUNK = CENTER_CHUNK + 64;
	/** Dry land of the overlay in the middle's tile. In the channel itself the filters change nothing. */
	private static final int LAND_X = CENTER - 60, LAND_Z = CENTER + 20;
	private static final int THREADS = 4;
	/** These worlds manage no biomes, so their samples keep neither the territory nor what comes after it. */
	private static final Field[] FIELDS = Arrays.copyOf(Field.values(), Field.TERRITORY.ordinal());
	private static final Field[] CLIMATE = {Field.TEMPERATURE, Field.MOISTURE, Field.CONTINENT, Field.EROSION, Field.HEIGHT, Field.WEIRDNESS};

	private int farTiles;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void aClimateSampleWorksOutOneCellAndARepeatedPositionNone() throws Exception {
		var context = world(false);
		try {
			var lookup = new Counting(context);
			var climate = climate(lookup);
			int quart = QuartPos.fromBlock(CENTER);
			var first = climate.sample(quart, 16, quart);
			assertEquals(1, lookup.cells.get(), "all fields read one cell");
			assertEquals(first, climate.sample(quart, 16, quart));
			climate.sample(quart, 40, quart);
			assertEquals(1, lookup.cells.get(), "the same position, also at another height");
			climate.sample(quart + 1, 16, quart);
			climate.sample(quart, 16, quart);
			assertEquals(2, lookup.cells.get(), "a neighbour takes a cell of its own and leaves the first one");
			try (var workers = Executors.newFixedThreadPool(THREADS)) {
				List<Future<Climate.TargetPoint>> samples = new ArrayList<>();
				for (int i = 0; i < THREADS; i++) samples.add(workers.submit(() -> climate.sample(quart, 16, quart)));
				for (var sample : samples) assertEquals(first, TestDeadlines.get(sample, 60, TimeUnit.SECONDS));
			}
			assertEquals(2, lookup.cells.get(), "other threads read the same cell");

			var other = new Counting(context);
			assertEquals(first, climate(other).sample(quart, 16, quart));
			assertEquals(1, other.cells.get(), "another lookup works out its own");
			assertEquals(2, lookup.cells.get());
		} finally {
			context.close();
		}
	}

	@Test
	void aNonLoadingLastCellFollowsItsTileThroughPublicationAndEviction() {
		var context = world(false);
		try {
			var lookup = new Counting(context);
			var cache = new CellSampler.Cache2d();
			cache.getAndUpdate(lookup, CENTER, CENTER, true);
			assertFalse(cache.fromTile);
			cache.getAndUpdate(lookup, CENTER, CENTER, true);
			assertEquals(1, lookup.cells.get());
			context.cache.provideAtChunk(CENTER_CHUNK, CENTER_CHUNK);
			cache.getAndUpdate(lookup, CENTER, CENTER, true);
			assertTrue(cache.fromTile);
			forgetTile(context);
			cache.getAndUpdate(lookup, CENTER, CENTER, true);
			assertFalse(cache.fromTile);
			assertEquals(3, lookup.cells.get());
		} finally {
			context.close();
		}
	}

	@Test
	void aSampleLastsUntilATileComesOrGoesThere() {
		var context = world(false);
		try {
			var lookup = new Counting(context);
			float[] raw = sampled(lookup, CENTER, CENTER);
			context.cache.provideAtChunk(FAR_CHUNK, CENTER_CHUNK);
			assertArrayEquals(raw, sampled(lookup, CENTER, CENTER));
			assertEquals(1, lookup.cells.get(), "a tile elsewhere");

			context.cache.provideAtChunk(CENTER_CHUNK, CENTER_CHUNK);
			float[] filtered = sampled(lookup, CENTER, CENTER);
			assertEquals(2, lookup.cells.get(), "its own tile");
			assertArrayEquals(fresh(lookup, CENTER, CENTER), filtered);
			assertFalse(Arrays.equals(raw, filtered), "the tile's filters change nothing here: nothing tested");

			forgetTile(context);
			assertArrayEquals(raw, sampled(lookup, CENTER, CENTER), "without its tile");
		} finally {
			context.close();
		}
	}

	@Test
	void aRealisticSampleNeedsItsTileOnlyOnce() {
		var context = world(true);
		try {
			var lookup = new Counting(context);
			float[] sample = sampled(lookup, LAND_X, LAND_Z);
			assertNotNull(context.cache.provideAtChunkIfPresent(CENTER_CHUNK, CENTER_CHUNK));
			forgetTile(context);
			assertArrayEquals(sample, sampled(lookup, LAND_X, LAND_Z));
			assertEquals(1, lookup.cells.get());
			assertNull(context.cache.provideAtChunkIfPresent(CENTER_CHUNK, CENTER_CHUNK), "a repeated sample generated the tile again");
			assertArrayEquals(fresh(lookup, LAND_X, LAND_Z), sample, "the tile generated again");
		} finally {
			context.close();
		}
	}

	@Test
	void aSearchKeepsItsColumnAndSharesItWithNobody() {
		var context = world(true);
		try {
			var lookup = new Counting(context);
			float[] generated = sampled(lookup, LAND_X, LAND_Z);
			try (var search = HydrologySearch.open(context.fluvialOverlay(), false)) {
				float[] searched = sampled(lookup, LAND_X, LAND_Z);
				assertEquals(2, lookup.cells.get(), "the search works out its own cell, once");
				assertArrayEquals(searched, sampled(lookup, LAND_X, LAND_Z));
				assertEquals(2, lookup.cells.get());
				assertFalse(Arrays.equals(generated, searched), "the tile's filters change nothing here: nothing tested");
			}
			assertArrayEquals(generated, sampled(lookup, LAND_X, LAND_Z));
			assertEquals(2, lookup.cells.get(), "generation kept its sample");
			try (var search = HydrologySearch.open(context.fluvialOverlay(), false)) {
				sampled(lookup, LAND_X, LAND_Z);
			}
			assertEquals(3, lookup.cells.get(), "the next search starts without the last one's column");
		} finally {
			context.close();
		}
	}

	@Test
	void aRingSearchWorksOutOneCellPerPosition() throws Exception {
		var context = world(true);
		try {
			var terrains = countTerrains(context);
			var lookup = new StrongholdRingLookup(context);
			StrongholdRingLookup.fromTerrain(lookup, () -> {
				lookup.applyCell(new Cell(), CENTER, CENTER, false, true);
				int one = terrains.getAndSet(0);
				assertTrue(one > 0);
				sampled(lookup, CENTER, CENTER);
				assertEquals(one, terrains.get(), "all fields read one cell");
				sampled(lookup, CENTER, CENTER);
				assertEquals(one, terrains.get(), "the same position");
				return null;
			});
		} finally {
			context.close();
		}
	}

	@Test
	void everyFieldEqualsAFreshCellInEveryMode() throws Exception {
		var off = world(false);
		var realistic = world(true);
		try {
			// Some of the places near the middle have a tile, all others are raw terrain.
			off.cache.provideAtChunk(CENTER_CHUNK, CENTER_CHUNK);
			var rings = new StrongholdRingLookup(realistic);
			var near = places(20, 18);
			var wide = places(2000, 18);
			compare(off, off.lookup, near, Runnable::run);
			compare(off, off.lookup, wide, Runnable::run);
			compare(realistic, realistic.lookup, near, Runnable::run);
			compare(realistic, rings, near, reads -> StrongholdRingLookup.fromTerrain(rings, () -> {
				reads.run();
				return null;
			}));
			Mode search = reads -> {
				try (var scope = HydrologySearch.open(realistic.fluvialOverlay(), false)) {
					reads.run();
				}
			};
			compare(realistic, realistic.lookup, near, search);
			compare(realistic, realistic.lookup, wide, search);
		} finally {
			try {
				off.close();
			} finally {
				realistic.close();
			}
		}
	}

	/** Prints what one climate sample at a new position costs with a cell worked out for every field, as it was, and with one for all. */
	@Test
	void theClimateOfAWideAreaIsUnchanged() {
		var context = world(false);
		try {
			var places = places(400, 100);
			float[] before = new float[places.size() * CLIMATE.length], now = new float[before.length];
			long start = 0, middle = 0, end = 0;
			for (int round = 0; round < 2; round++) {
				var lookup = new WorldLookup(context);
				int i = 0, j = 0;
				start = cpuNanos();
				for (int[] at : places) for (Field field : CLIMATE) before[i++] = fresh(lookup, field, at[0], at[1]);
				middle = cpuNanos();
				for (int[] at : places) for (Field field : CLIMATE) now[j++] = sampled(lookup, field, at[0], at[1]);
				end = cpuNanos();
			}
			assertArrayEquals(before, now);
			System.out.printf("CPU of one direct climate sample: %.1f us with a cell for every field, %.1f us with one cell%n",
				(middle - start) / 1000.0 / places.size(), (end - middle) / 1000.0 / places.size());
		} finally {
			context.close();
		}
	}

	@FunctionalInterface
	private interface Mode {
		void read(Runnable reads);
	}

	/** Compares all fields at all places, on this thread and then on several at once, while tiles come elsewhere. */
	private void compare(GeneratorContext context, WorldLookup lookup, List<int[]> places, Mode mode) throws Exception {
		compare(lookup, places, mode, 0);
		try (var workers = Executors.newFixedThreadPool(THREADS)) {
			List<Future<?>> runs = new ArrayList<>();
			for (int i = 0; i < THREADS; i++) {
				int from = i * places.size() / THREADS;
				runs.add(workers.submit(() -> compare(lookup, places, mode, from)));
			}
			for (int i = 0; i < THREADS; i++) context.cache.provideAtChunk(FAR_CHUNK + (this.farTiles++ << TestContexts.TILE_SIZE), CENTER_CHUNK);
			for (var run : runs) TestDeadlines.get(run, 60, TimeUnit.SECONDS);
		}
	}

	private static void compare(WorldLookup lookup, List<int[]> places, Mode mode, int from) {
		for (int i = 0; i < places.size(); i++) {
			int[] at = places.get((from + i) % places.size());
			mode.read(() -> assertArrayEquals(fresh(lookup, at[0], at[1]), sampled(lookup, at[0], at[1]), () -> "at " + at[0] + ", " + at[1]));
		}
	}

	/** A square of side x side places around the middle, none of them on a quart position. */
	private static List<int[]> places(int blocksApart, int side) {
		List<int[]> places = new ArrayList<>();
		for (int i = 0; i < side * side; i++) {
			places.add(new int[] {CENTER + (i % side - side / 2) * blocksApart + 1, CENTER + (i / side - side / 2) * blocksApart + 3});
		}
		return places;
	}

	private static float[] sampled(WorldLookup lookup, int x, int z) {
		float[] values = new float[FIELDS.length];
		for (int i = 0; i < values.length; i++) values[i] = sampled(lookup, FIELDS[i], x, z);
		return values;
	}

	private static float sampled(WorldLookup lookup, Field field, int x, int z) {
		return (float) new CellSampler(() -> lookup, field).compute(new DensityFunction.SinglePointContext(x, 64, z));
	}

	private static float[] fresh(WorldLookup lookup, int x, int z) {
		float[] values = new float[FIELDS.length];
		for (int i = 0; i < values.length; i++) values[i] = fresh(lookup, FIELDS[i], x, z);
		return values;
	}

	private static float fresh(WorldLookup lookup, Field field, int x, int z) {
		Cell cell = new CellSampler.Cache2d().sampleQuart(lookup, x, z, true, lookup.requiresSamplerTile(false));
		return field.read(cell, lookup.getHeightmap());
	}

	private static Climate.Sampler climate(WorldLookup lookup) {
		var fields = Arrays.stream(CLIMATE).map(field -> new CellSampler(() -> lookup, field)).toList();
		return new Climate.Sampler(fields.get(0), fields.get(1), fields.get(2), fields.get(3), fields.get(4), fields.get(5), List.of());
	}

	private static void forgetTile(GeneratorContext context) {
		int tile = context.cache.chunkToTile(CENTER_CHUNK);
		TestTiles.finishReaders(context.cache, tile, tile);
		assertNull(context.cache.provideAtChunkIfPresent(CENTER_CHUNK, CENTER_CHUNK));
	}

	/** Of this thread only: process CPU would add the JIT compiler and whatever earlier tests left running. */
	private static long cpuNanos() {
		return ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();
	}

	private static GeneratorContext world(boolean realistic) {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = realistic ? HydrologyMode.REALISTIC : HydrologyMode.FLAT;
		var world = preset.world().properties;
		@Nullable FluvialOverlay overlay = realistic
			? new SyntheticOverlay(SyntheticOverlay.Mode.FULL, CENTER, CENTER, new Levels(world.terrainScaler(), world.seaLevel)) : null;
		return GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
	}

	/** Counts from now on how often the context's terrain is worked out at a place. */
	private static AtomicInteger countTerrains(GeneratorContext context) throws ReflectiveOperationException {
		var count = new AtomicInteger();
		Heightmap map = context.generator.getHeightmap();
		var field = TileGenerator.class.getDeclaredField("heightmap");
		field.setAccessible(true);
		field.set(context.generator, new Heightmap(map.terrain(), (cell, x, z) -> {
			count.incrementAndGet();
			map.region().apply(cell, x, z);
		}, map.continent(), map.climate(), map.levels(), map.controlPoints(), map.terrainFrequency(), map.beachNoise(), map.fakeWaterBiomeResolver(),
			map.skipsIslandRivers(), map.shoreDepth(), map.unclampedSeabed(), map.coastalProfile(), map.oceanCoverage()));
		return count;
	}

	/** Counts the cells it works out, from terrain or from a tile. */
	private static final class Counting extends WorldLookup {
		final AtomicInteger cells = new AtomicInteger();

		Counting(GeneratorContext context) {
			super(context);
		}

		@Override
		public boolean applyCell(Cell cell, int x, int z, boolean load, boolean applyClimate) {
			this.cells.incrementAndGet();
			return super.applyCell(cell, x, z, load, applyClimate);
		}
	}
}
