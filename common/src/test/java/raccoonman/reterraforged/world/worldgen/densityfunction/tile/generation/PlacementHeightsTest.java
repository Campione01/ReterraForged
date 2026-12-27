package raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation;

import static java.lang.Float.floatToRawIntBits;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

/** The renderer of bare heights against the whole tile with its cells, climate and object filters, on real terrain. */
class PlacementHeightsTest {
	private static final int CHUNKS = 1, BORDER = 1, SIDE = 32;
	private static GeneratorContext context;
	/** Tiles in pairs of neighbours: anywhere, on the coast, on weak ground, and where the climate turns weak ground into coast. */
	private static List<int[]> tiles;
	private static List<float[]> expected;

	@BeforeAll
	static void sites() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, CHUNKS, BORDER, 1, null);
		var heightmap = context.generator.getHeightmap();
		assertTrue(heightmap.needsTerrainFinish(), "the preset must shape its shores");
		int[] coast = null, weak = null, turned = null;
		for (int i = 0; i < 400_000 && (coast == null || weak == null || turned == null); i++) {
			int x = (int) (i * 7919L % 60_013) - 30_000, z = (int) (i * 104_729L % 60_017) - 30_000;
			var cell = new Cell();
			heightmap.applyTerrainForFilters(cell, x, z);
			boolean ground = cell.terrain.erosionModifier() != 1.0F && cell.terrain.isOverground();
			if (ground && weak == null) weak = new int[]{Math.floorDiv(x, SIDE), Math.floorDiv(z, SIDE)};
			if (ground && turned == null) {
				heightmap.applyClimate(cell, x, z, true);
				if (cell.terrain.erosionModifier() == 1.0F) turned = new int[]{Math.floorDiv(x, SIDE), Math.floorDiv(z, SIDE)};
			}
			if (coast == null && cell.height < heightmap.levels().water && cell.height > heightmap.levels().water(-2)
					&& cell.continentEdge > heightmap.controlPoints().shallowOcean) {
				coast = new int[]{Math.floorDiv(x, SIDE), Math.floorDiv(z, SIDE)};
			}
		}
		assertNotNull(coast, "coast");
		assertNotNull(weak, "weak ground");
		assertNotNull(turned, "weak ground that the climate turns into coast");
		tiles = new ArrayList<>();
		for (int[] site : new int[][]{{0, 0}, coast, weak, turned}) {
			tiles.add(site);
			tiles.add(new int[]{site[0] + 1, site[1]});
			tiles.add(new int[]{site[0] + 1, site[1] + 1});
		}
		expected = former(new Marks(), tiles);
	}

	@AfterAll
	static void close() { if (context != null) context.close(); }

	/** Channels and lakes lock their cells against the filters; the last strip is not owned and may keep its rivers. */
	private static class Marks implements FluvialOverlay {
		final AtomicInteger marked = new AtomicInteger();

		@Override public boolean owns(float x, float z) { return Math.floorMod((int) x, 97) < 80; }
		@Override public boolean suppressesLegacyRivers(Cell cell, float x, float z) { return Math.floorMod((int) z, 53) < 9; }
		@Override public void mark(Cell cell, float x, float z) {
			this.marked.incrementAndGet();
			int band = Math.floorMod((int) x + 2 * (int) z, 61);
			if (band < 3) FluvialMarks.channel(cell, band * 5.0F);
			else if (band < 6) FluvialMarks.lake(cell, band == 4, 0.3F);
			else if (band < 9) FluvialMarks.floodplain(cell);
		}
		@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError(); }
	}

	private static List<float[]> former(FluvialOverlay overlay, List<int[]> tiles) {
		var cores = new ArrayList<float[]>();
		var filters = new WorldFilters(context);
		int wet = 0, locked = 0, weak = 0;
		try {
			var generator = new TileGenerator(context.generator.getHeightmap(), filters, CHUNKS, BORDER, 1);
			for (int[] at : tiles) {
				var core = new float[SIDE * SIDE];
				try (var tile = generator.generatePlacementBase(at[0], at[1], overlay, () -> {})) {
					var size = tile.getBlockSize();
					for (int i = 0; i < core.length; i++) {
						Cell cell = tile.getCellRaw(size.border() + i % SIDE, size.border() + i / SIDE);
						core[i] = cell.height;
						if (cell.height < context.levels.water) wet++;
						if (cell.erosionMask) locked++;
						if (cell.terrain.erosionModifier() != 1.0F && cell.terrain != TerrainType.NONE) weak++;
					}
				}
				cores.add(core);
			}
		} finally {
			filters.close();
		}
		assertTrue(wet > 0 && locked > 0 && weak > 0, "wet " + wet + ", locked " + locked + ", weak " + weak);
		return cores;
	}

	private static PlacementHeights lane(PlacementChunks chunks) {
		return new PlacementHeights(context, chunks, CHUNKS, BORDER);
	}

	private static PlacementChunks chunks(FluvialOverlay overlay, int capacity) {
		return new PlacementChunks(context.generator.getHeightmap(), overlay, capacity);
	}

	private static void assertTile(int index, float[] actual) {
		float[] wanted = expected.get(index);
		for (int i = 0; i < wanted.length; i++) {
			assertEquals(floatToRawIntBits(wanted[i]), floatToRawIntBits(actual[i]),
				"tile " + tiles.get(index)[0] + "," + tiles.get(index)[1] + " at " + i % SIDE + "," + i / SIDE);
		}
	}

	@Test
	void phacelleMatchesTheTileAcrossCutsAndTheCoast() {
		var preset = TestContexts.preset().copy();
		preset.filters().erosion.phacelle = new FilterSettings.Phacelle();
		preset.filters().smoothing.iterations = 2;
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, CHUNKS, BORDER, 1, null);
		var overlay = new Marks() {
			@Override public void mark(Cell cell, float x, float z) {
				super.mark(cell, x, z);
				if (Math.floorMod((int) x, 17) == 0) FluvialMarks.wall(cell);
			}
		};
		try {
			var map = terrain.generator.getHeightmap();
			var lane = new PlacementHeights(terrain, new PlacementChunks(map, overlay, 24), CHUNKS, BORDER);
			float[] core = new float[SIDE * SIDE];
			int walls = 0;
			for (int[] at : tiles) {
				assertTrue(lane.render(at[0], at[1], core, () -> {}));
				try (var tile = terrain.generator.generatePlacementBase(at[0], at[1], overlay, () -> {})) {
					int border = tile.getBlockSize().border();
					for (int i = 0; i < core.length; i++) {
						var c = tile.getCellRaw(border + i % SIDE, border + i / SIDE);
						assertEquals(floatToRawIntBits(c.height), floatToRawIntBits(core[i]));
						if (c.fluvialLandform == raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform.WALL) {
							walls++;
							assertTrue(c.erosionMask);
							assertEquals(-0.5F, c.sediment);
						}
					}
				}
			}
			assertTrue(walls > 0);
		} finally {
			terrain.close();
		}
	}

	@Test
	void everyHeightEqualsTheTileWithOrWithoutSharedChunks() {
		int[] marked = new int[2];
		for (int way = 0; way < 2; way++) {
			var overlay = new Marks();
			var lane = lane(chunks(overlay, way == 0 ? 0 : 1024));
			for (int i = 0; i < tiles.size(); i++) {
				var core = new float[SIDE * SIDE];
				assertTrue(lane.render(tiles.get(i)[0], tiles.get(i)[1], core, () -> {}));
				assertTile(i, core);
			}
			marked[way] = overlay.marked.get();
		}
		// Three such tiles of 4 by 4 chunks have 32 distinct chunks, not 48. Wet columns are sampled again either way.
		assertTrue(marked[0] - marked[1] > marked[0] / 5, marked[1] + " of " + marked[0] + " columns");
	}

	@Test
	void sixteenLanesOnOneSmallStoreRenderTheSameHeights() throws Exception {
		var store = chunks(new Marks(), 24);
		var next = new AtomicInteger();
		int jobs = 4 * tiles.size();
		var cores = new float[jobs][SIDE * SIDE];
		try (var pool = Executors.newFixedThreadPool(16)) {
			var lanes = new ArrayList<Future<?>>();
			for (int l = 0; l < 16; l++) {
				lanes.add(pool.submit(() -> {
					var lane = lane(store);
					for (int job; (job = next.getAndIncrement()) < jobs;) {
						int[] at = tiles.get(job % tiles.size());
						lane.render(at[0], at[1], cores[job], () -> {});
					}
				}));
			}
			for (var lane : lanes) TestDeadlines.get(lane, 60, TimeUnit.SECONDS);
		}
		for (int job = 0; job < jobs; job++) assertTile(job % tiles.size(), cores[job]);
	}

	@Test
	void aFailedOrCancelledTileLeavesNothingBehind() {
		var refused = new IllegalStateException("no marks here");
		var failing = new AtomicInteger(1);
		var overlay = new Marks() {
			@Override public void mark(Cell cell, float x, float z) {
				if (this.marked.get() == 700 && failing.getAndDecrement() > 0) throw refused;
				super.mark(cell, x, z);
			}
		};
		var lane = lane(chunks(overlay, 1024));
		int land = 6;
		int[] at = tiles.get(land);
		var core = new float[SIDE * SIDE];
		assertSame(refused, assertThrows(IllegalStateException.class, () -> lane.render(at[0], at[1], core, () -> {})));

		int all = 0;
		for (int stop = 1; stop < 2000; stop = stop * 2 + 1) {
			var cancelled = new CancellationException("check " + stop);
			int last = stop;
			var checks = new AtomicInteger();
			try {
				lane.render(at[0], at[1], core, () -> { if (checks.incrementAndGet() == last) throw cancelled; });
				all = checks.get();
				break;
			} catch (CancellationException seen) {
				assertSame(cancelled, seen);
			}
		}
		assertTrue(all > context.preset.filters().erosion.dropletsPerChunk, "a check in every pass of the drops");
		assertTile(land, core);
	}
}
