package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * RealisticFluvialOverlay on a real island solved in memory (RealIslandFixture). Everything is checked against the read layer
 * itself, so the tests hold for any revision of the v2 core; counts are printed, not asserted.
 */
class RealisticFluvialOverlayTest {
	static final int TILE_BLOCKS = RealIslandFixture.TILE_BLOCKS;
	static RealIslandFixture fixture;

	@org.junit.jupiter.api.AfterAll
	static void releaseFixture() {
		fixture = null;
	}
	static List<int[]> waterTiles;
	final List<GeneratorContext> contexts = new ArrayList<>();

	@BeforeAll
	static void setUp() {
		fixture = RealIslandFixture.get();
		waterTiles = waterTiles(fixture, 4);
		System.out.printf("[reader] island lattice %d x %d, land nodes %d, owned nodes %d, streams %d, lakes %d, owned box %d,%d .. %d,%d; tiles with wetted cells checked %d%n",
			fixture.width, fixture.height, fixture.landNodes(), fixture.ownedNodes(), fixture.result.stored.vectors.streamCount,
			fixture.result.stored.vectors.lakeCount, fixture.box[0], fixture.box[1], fixture.box[2], fixture.box[3], waterTiles.size());
	}

	@AfterEach
	void close() {
		this.contexts.forEach(GeneratorContext::close);
		this.contexts.clear();
	}

	GeneratorContext keep(GeneratorContext context) {
		this.contexts.add(context);
		return context;
	}

	/** Up to {@code limit} tiles holding wetted cells, preferring tiles next to each other so a channel crosses a tile border. */
	static List<int[]> waterTiles(RealIslandFixture f, int limit) {
		BlockSample sample = new BlockSample();
		Set<Long> tiles = new LinkedHashSet<>();
		for (int z = f.box[1]; z <= f.box[3]; z += 2) {
			for (int x = f.box[0]; x <= f.box[2]; x += 2) {
				f.reader.sample(x, z, 200.0, sample);
				if (sample.landform == BlockSample.CHANNEL || sample.landform == BlockSample.LAKE) {
					tiles.add(((long) Math.floorDiv(x, TILE_BLOCKS) << 32) | (Math.floorDiv(z, TILE_BLOCKS) & 0xffffffffL));
				}
			}
		}
		List<int[]> all = new ArrayList<>();
		for (long key : tiles) {
			all.add(new int[] { (int) (key >> 32), (int) key });
		}
		List<int[]> chosen = new ArrayList<>();
		for (int[] tile : all) {
			for (int[] other : all) {
				if (other[0] == tile[0] + 1 && other[1] == tile[1] && chosen.size() + 2 <= limit) {
					chosen.add(tile);
					chosen.add(other);
				}
			}
			if (chosen.size() >= 2) {
				break;
			}
		}
		for (int[] tile : all) {
			if (chosen.size() >= limit) {
				break;
			}
			if (chosen.stream().noneMatch(c -> c[0] == tile[0] && c[1] == tile[1])) {
				chosen.add(tile);
			}
		}
		return chosen;
	}

	@Test
	void ownershipIsTheReadLayersToTheBlockAndFractionsRoundDown() {
		BlockSample sample = new BlockSample();
		FluvialReader reader = fixture.reader;
		long owned = 0, checked = 0, edges = 0;
		for (int z = fixture.box[1] - 40; z <= fixture.box[3] + 40; z++) {
			for (int x = fixture.box[0] - 40; x <= fixture.box[2] + 40; x++) {
				reader.sample(x, z, 0.0, sample);
				boolean mine = fixture.overlay.owns(x, z);
				if (mine != sample.owned) {
					fail("owns " + mine + " but the read layer says " + sample.owned + " at " + x + "," + z);
				}
				if ((x & 7) == 3 && (z & 7) == 5) {
					assertEquals(mine, fixture.overlay.owns(x + 0.999F, z + 0.25F), "fraction at " + x + "," + z);
					assertEquals(mine, fixture.overlay.owns(x + 0.5F, z + 0.999F), "fraction at " + x + "," + z);
				}
				// At an ownership edge a fraction must round down to the block it lies in, also left of zero.
				boolean left = fixture.overlay.owns(x - 1, z);
				if (left != mine) {
					assertEquals(left, fixture.overlay.owns(x - 1 + 0.5F, z + 0.5F), "a fraction at the edge " + (x - 1) + "," + z);
					assertEquals(mine, fixture.overlay.owns(x + 0.5F, z + 0.5F), "a fraction at the edge " + x + "," + z);
					edges++;
				}
				owned += mine ? 1 : 0;
				checked++;
			}
		}
		assertTrue(owned > 0 && owned < checked && edges > 0);
		// Outside the lattice and outside the owned box nothing is owned.
		StoredForm.Header h = reader.header();
		assertFalse(fixture.overlay.owns((float) h.originX - 1.0F, (float) h.originZ + 500));
		assertFalse(fixture.overlay.owns(fixture.box[2] + 1, fixture.box[1] + 10));
		System.out.printf("[reader] ownership equal to the read layer on %d blocks (%d owned)%n", checked, owned);
	}

	@Test
	void intersectsNeverMissesAnOwnedBlock() {
		int falsePositives = 0, boxes = 0;
		for (int z = fixture.box[1] - 96; z <= fixture.box[3] + 96; z += 16) {
			for (int x = fixture.box[0] - 96; x <= fixture.box[2] + 96; x += 16) {
				boolean any = false;
				for (int dz = 0; dz < 16 && !any; dz++) {
					for (int dx = 0; dx < 16 && !any; dx++) {
						any = fixture.overlay.owns(x + dx, z + dz);
					}
				}
				boolean says = fixture.overlay.intersects(x, z, x + 15, z + 15);
				if (any && !says) {
					fail("intersects missed an owned block in " + x + "," + z);
				}
				falsePositives += says && !any ? 1 : 0;
				boxes++;
			}
		}
		System.out.printf("[reader] intersects over %d chunk boxes: %d conservative answers%n", boxes, falsePositives);
	}

	/** Records the cell height each call sees, per block, for one tile at a time. */
	static final class Recording implements FluvialOverlay {
		final FluvialOverlay delegate;
		final Map<Long, Float> markBase = new HashMap<>();
		final Map<Long, Float> composeBase = new HashMap<>();
		final Map<Long, Boolean> marked = new HashMap<>();

		Recording(FluvialOverlay delegate) {
			this.delegate = delegate;
		}

		static long key(float x, float z) {
			return ((long) (int) x << 32) | ((int) z & 0xffffffffL);
		}

		@Override
		public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
			return this.delegate.intersects(minX, minZ, maxX, maxZ);
		}

		@Override
		public boolean owns(float x, float z) {
			return this.delegate.owns(x, z);
		}

		@Override
		public Object newScratch() {
			return this.delegate.newScratch();
		}

		@Override
		public void mark(Cell cell, float x, float z) {
			throw new AssertionError("the generator passes scratch");
		}

		@Override
		public boolean compose(Cell cell, float x, float z) {
			throw new AssertionError("the generator passes scratch");
		}

		@Override
		public synchronized void mark(Cell cell, float x, float z, Object scratch) {
			this.markBase.put(key(x, z), cell.height);
			this.delegate.mark(cell, x, z, scratch);
			this.marked.put(key(x, z), cell.erosionMask);
		}

		@Override
		public synchronized boolean compose(Cell cell, float x, float z, Object scratch) {
			this.composeBase.put(key(x, z), cell.height);
			return this.delegate.compose(cell, x, z, scratch);
		}
	}

	// The read layer's answer for a base height in normalised units, converted as the overlay must convert it.
	static void expect(int x, int z, float base, BlockSample sample) {
		fixture.reader.sample(x, z, base * (double) fixture.levels.worldHeight, sample);
	}

	static void assertComposed(Cell cell, FluvialReader reader, int x, int z, BlockSample sample, String where) {
		double seaLevel = reader.header().seaLevel;
		int units = fixture.levels.worldHeight;
		double sampledHeight = sample.height;
		byte landform = RealisticFluvialOverlay.landform(sample);
		float water = FluvialLandform.holdsWater(landform) ? (float) (sample.water / units) : 0.0F;
		double height = RealisticFluvialOverlay.shoreHeight(reader, x, z, sample, cell.beachNoise * units);
		assertBits((float) (height / units), cell.height, "height" + where);
		if (height != sampledHeight) {
			landform = height < seaLevel ? FluvialLandform.SEA : FluvialLandform.NONE;
		}
		assertEquals(landform, cell.fluvialLandform, "landform" + where);
		assertBits(water, cell.fluvialWaterLevel, "water level" + where);
	}

	// A finished tile lifts a lone lock between dry banks to the lowest of its four neighbours. A column asked alone keeps its own height.
	private static Cell beforeLift(Tile tile, int dx, int dz, double composed, String where) {
		int x = tile.getBlockSize().border() + dx, z = tile.getBlockSize().border() + dz;
		Cell placed = tile.getCellRaw(x, z);
		float own = (float) (composed / fixture.levels.worldHeight);
		if (!placed.erosionMask || placed.height == own) return placed;
		float rim = Float.POSITIVE_INFINITY;
		for (int[] side : new int[][] {{0, -1}, {0, 1}, {-1, 0}, {1, 0}}) {
			Cell next = tile.getCellRaw(x + side[0], z + side[1]);
			if (next.erosionMask || next.fluvialRill != null || next.fluvialLandform == FluvialLandform.SEA || FluvialLandform.holdsWater(next.fluvialLandform)) return placed;
			rim = Math.min(rim, next.height);
		}
		if (rim <= own) return placed;
		assertBits(rim, placed.height, "a lone lock stands at the lowest of its neighbours" + where);
		Cell before = new Cell();
		before.copyFrom(placed);
		before.height = own;
		return before;
	}

	@Test
	void bothCellPathsGiveTheReadLayersCellsAndAgreeOnEveryAbsoluteCell() {
		Recording recording = new Recording(fixture.overlay), uncached = new Recording(fixture.overlay);
		GeneratorContext tiles = this.keep(GeneratorContext.makeCached(fixture.preset, fixture.noise, RealIslandFixture.SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, recording));
		GeneratorContext lookups = this.keep(GeneratorContext.makeCached(fixture.preset, fixture.noise, RealIslandFixture.SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, uncached));
		BlockSample sample = new BlockSample();
		Cell plain = new Cell(), reference = new Cell();
		int[] counts = new int[6];
		for (int[] t : waterTiles) {
			for (Recording r : List.of(recording, uncached)) {
				r.markBase.clear();
				r.composeBase.clear();
				r.marked.clear();
			}
			try (Tile tile = tiles.generator.generate(t[0], t[1]).join()) {
				for (int dz = 0; dz < TILE_BLOCKS; dz++) {
					for (int dx = 0; dx < TILE_BLOCKS; dx++) {
						int x = t[0] * TILE_BLOCKS + dx, z = t[1] * TILE_BLOCKS + dz;
						String where = " at " + x + "," + z;
						Cell cell = tile.lookup(x, z);
						lookups.lookup.applyCell(plain.reset(), x, z, false, true);
						fixture.heightmap.applyTerrain(reference.reset(), x, z);
						if (!fixture.overlay.owns(x, z)) {
							assertEquals(FluvialLandform.NONE, cell.fluvialLandform, "unowned tile landform" + where);
							assertEquals(FluvialLandform.NONE, plain.fluvialLandform, "unowned landform" + where);
							counts[0]++;
							continue;
						}
						long key = Recording.key(x, z);
						Float composeBase = recording.composeBase.get(key);
						Float markBase = recording.markBase.get(key);
						assertTrue(composeBase != null && markBase != null, "tile cell not marked and composed" + where);
						assertBits(reference.height, markBase, "mark sees the base terrain" + where);
						Float uncachedMarkBase = uncached.markBase.remove(key);
						assertTrue(uncachedMarkBase != null, "uncached cell not marked" + where);
						assertBits(reference.height, uncachedMarkBase, "uncached mark sees the base terrain" + where);
						expect(x, z, composeBase, sample);
						cell = beforeLift(tile, dx, dz, sample.height, where);
						assertComposed(cell, fixture.reader, x, z, sample, " (tile)" + where);
						boolean absolute = sample.absolute;
						expect(x, z, reference.height, sample);
						assertComposed(plain, fixture.reader, x, z, sample, " (uncached)" + where);
						// Protection: whatever mark found absolute keeps its base through the filters, so both paths agree there.
						expect(x, z, markBase, sample);
						if (sample.absolute) {
							assertTrue(recording.marked.get(key), "an absolute cell was not protected" + where);
							assertBits(markBase, composeBase, "the filters moved a protected cell" + where);
							assertBits(plain.height, cell.height, "paths disagree on an absolute height" + where);
							assertEquals(plain.fluvialLandform, cell.fluvialLandform, "paths disagree on an absolute landform" + where);
							assertBits(plain.fluvialWaterLevel, cell.fluvialWaterLevel, "paths disagree on a water level" + where);
							counts[1]++;
						} else {
							counts[absolute ? 3 : 2]++;
						}
						if (FluvialLandform.holdsWater(cell.fluvialLandform)) {
							counts[4]++;
							Object terrain = cell.fluvialLandform == FluvialLandform.LAKE ? TerrainType.LAKE : null;
							if (terrain != null) {
								assertSame(terrain, plain.terrain, "uncached lake terrain" + where);
							}
							if (cell.terrain != plain.terrain) {
								counts[5]++;
							}
						}
					}
				}
			}
		}
		System.out.printf("[reader] tile path vs read layer vs uncached path: unowned %d, absolute and protected %d, relative %d, raised to a floor only after the filters %d; wetted %d, wetted with another terrain in the tile (tile filters) %d%n",
			counts[0], counts[1], counts[2], counts[3], counts[4], counts[5]);
		assertTrue(counts[1] > 0 && counts[4] > 0, "the checked tiles hold no water");
	}

	@Test
	void locksGiveTheHeightFiltersWhatTheMarksGiveThem() {
		var filters = raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Modifier.range(0.0F, 0.0F);
		Object marks = fixture.overlay.newScratch(), locks = fixture.overlay.newScratch();
		Cell marked = new Cell(), locked = new Cell();
		int open = 0, channels = 0, lakes = 0, floors = 0;
		for (int[] t : waterTiles) {
			for (int i = 0; i < TILE_BLOCKS * TILE_BLOCKS; i++) {
				int x = t[0] * TILE_BLOCKS + i % TILE_BLOCKS, z = t[1] * TILE_BLOCKS + i / TILE_BLOCKS;
				if (!fixture.overlay.owns(x, z)) continue;
				String where = " at " + x + "," + z;
				fixture.heightmap.applyTerrainForFilters(marked.reset(), x, z);
				fixture.heightmap.applyTerrainForFilters(locked.reset(), x, z);
				FluvialMarks.mark(fixture.overlay, fixture.heightmap, marked, x, z, marks);
				FluvialMarks.lock(fixture.overlay, fixture.heightmap, locked, x, z, locks);
				assertEquals(marked.erosionMask, locked.erosionMask, "mask" + where);
				assertBits(marked.height, locked.height, "height" + where);
				if (!marked.erosionMask) {
					assertSame(marked.terrain, locked.terrain, "terrain" + where);
					assertBits(filters.modify(marked, 1.0F), filters.modify(locked, 1.0F), "strength" + where);
					open++;
				} else if (marked.fluvialLandform == FluvialLandform.CHANNEL) channels++;
				else if (marked.fluvialLandform == FluvialLandform.LAKE) lakes++;
				else floors++;
			}
		}
		System.out.printf("[reader] locks equal to the marks: %d open cells, %d of channels, %d of lakes, %d of floors%n", open, channels, lakes, floors);
		assertTrue(open > 0 && channels + lakes > 0, "the checked tiles hold no water");
	}

	@Test
	void tilesWithoutAnOwnedNodeAreBitIdenticalToNoOverlay() {
		GeneratorContext with = this.keep(fixture.context());
		GeneratorContext without = this.keep(GeneratorContext.makeCached(fixture.preset, fixture.noise, RealIslandFixture.SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, null));
		int border = Math.min(2, Math.max(1, fixture.preset.filters().erosion.dropletLifetime / 16)) << 4;
		int compared = 0;
		// The overlay also reaches the sea of its lattice (the legacy river rule), so look a few tiles further out.
		int z0 = Math.floorDiv(fixture.box[1], TILE_BLOCKS) - 4, z1 = Math.floorDiv(fixture.box[3], TILE_BLOCKS) + 4;
		int x0 = Math.floorDiv(fixture.box[0], TILE_BLOCKS) - 4, x1 = Math.floorDiv(fixture.box[2], TILE_BLOCKS) + 4;
		for (int tz = z0; tz <= z1 && compared < 4; tz++) {
			for (int tx = x0; tx <= x1 && compared < 4; tx++) {
				float minX = tx * TILE_BLOCKS - border, minZ = tz * TILE_BLOCKS - border;
				if (fixture.overlay.intersects(minX, minZ, minX + TILE_BLOCKS + 2 * border - 1, minZ + TILE_BLOCKS + 2 * border - 1)) {
					continue;
				}
				try (Tile a = with.generator.generate(tx, tz).join(); Tile b = without.generator.generate(tx, tz).join()) {
					for (int i = 0; i < a.getBacking().length; i++) {
						assertSameCell(b.getBacking()[i], a.getBacking()[i], "tile " + tx + "," + tz + " cell " + i);
					}
				}
				compared++;
			}
		}
		assertTrue(compared > 0, "no tile around the island without owned nodes");
	}

	@Test
	void theFirstIslandThatOwnsABlockDecidesIt() {
		StoredForm stored = fixture.result.stored;
		// A second island: the same lattice two blocks higher everywhere it is solved.
		StoredForm.Tile[] raised = new StoredForm.Tile[stored.tiles.length];
		for (int i = 0; i < raised.length; i++) {
			StoredForm.Tile t = stored.tiles[i];
			if (t != null) {
				short[] dz = t.dz.clone();
				for (int k = 0; k < dz.length; k++) {
					dz[k] += 64;
				}
				raised[i] = new StoredForm.Tile(t.tx, t.tz, dz, t.zFinal, t.flags, t.lake);
			}
		}
		FluvialReader second = new FluvialReader(stored.header, new StoredForm(stored.header, raised, stored.vectors).source(), stored.vectors);
		int[] b = fixture.box;
		int split = (b[0] + b[2]) / 2;
		RealisticFluvialOverlay.Island first = new RealisticFluvialOverlay.Island(fixture.reader, b[0], b[1], b[2], b[3]);
		RealisticFluvialOverlay.Island west = new RealisticFluvialOverlay.Island(fixture.reader, b[0], b[1], split, b[3]);
		RealisticFluvialOverlay.Island other = new RealisticFluvialOverlay.Island(second, b[0], b[1], b[2], b[3]);
		RealisticFluvialOverlay ab = new RealisticFluvialOverlay(List.of(first, other), fixture.levels.worldHeight);
		RealisticFluvialOverlay ba = new RealisticFluvialOverlay(List.of(other, first), fixture.levels.worldHeight);
		RealisticFluvialOverlay westFirst = new RealisticFluvialOverlay(List.of(west, other), fixture.levels.worldHeight);
		BlockSample expected = new BlockSample();
		Cell cell = new Cell();
		int[] decided = new int[3];
		for (int z = b[1]; z <= b[3]; z += 7) {
			for (int x = b[0]; x <= b[2]; x += 7) {
				if (!fixture.overlay.owns(x, z)) {
					continue;
				}
				fixture.heightmap.applyTerrain(cell.reset(), x, z);
				float base = cell.height;
				for (int order = 0; order < 3; order++) {
					RealisticFluvialOverlay overlay = order == 0 ? ab : order == 1 ? ba : westFirst;
					FluvialReader winner = order == 0 ? fixture.reader : order == 1 ? second : x <= split ? fixture.reader : second;
					assertSame(winner, overlay.islandAt(x, z).reader());
					cell.height = base;
					overlay.compose(cell, x, z);
					// The winning island supplies its finished valley sides and lake shore at placement.
					winner.sampleForPlacement(x, z, base * (double) fixture.levels.worldHeight, expected);
					assertComposed(cell, winner, x, z, expected, " order " + order + " at " + x + "," + z);
					decided[order]++;
				}
			}
		}
		assertTrue(decided[0] > 0);
	}

	@Test
	void releaseKeepsEveryAnswer() {
		Cell before = new Cell(), after = new Cell();
		List<float[]> answers = new ArrayList<>();
		for (int z = fixture.box[1]; z <= fixture.box[3]; z += 31) {
			for (int x = fixture.box[0]; x <= fixture.box[2]; x += 31) {
				fixture.heightmap.applyTerrain(before.reset(), x, z);
				fixture.overlay.compose(before, x, z);
				answers.add(new float[] { before.height, before.fluvialWaterLevel, before.fluvialLandform });
			}
		}
		fixture.overlay.release();
		fixture.overlay.release();
		int i = 0;
		for (int z = fixture.box[1]; z <= fixture.box[3]; z += 31) {
			for (int x = fixture.box[0]; x <= fixture.box[2]; x += 31) {
				fixture.heightmap.applyTerrain(after.reset(), x, z);
				fixture.overlay.compose(after, x, z);
				float[] a = answers.get(i++);
				assertBits(a[0], after.height, "height after release");
				assertBits(a[1], after.fluvialWaterLevel, "water after release");
				assertEquals(a[2], after.fluvialLandform);
			}
		}
	}

	@Test
	void farFromActionTheHeightIsUntouched() {
		// Away from the shallow shore and the fluvial landforms, a zero correction preserves the exact input height.
		BlockSample sample = new BlockSample();
		Cell cell = new Cell();
		double seaLevel = fixture.reader.header().seaLevel;
		int untouched = 0;
		for (int z = fixture.box[1]; z <= fixture.box[3]; z += 5) {
			for (int x = fixture.box[0]; x <= fixture.box[2]; x += 5) {
				if (!fixture.overlay.owns(x, z)) {
					continue;
				}
				fixture.heightmap.applyTerrain(cell.reset(), x, z);
				float base = cell.height;
				expect(x, z, base, sample);
				if (sample.correction == 0.0 && !sample.absolute && Math.abs(sample.height - seaLevel) > 2.0) {
					fixture.overlay.compose(cell, x, z);
					assertBits(base, cell.height, "zero correction moved the height at " + x + "," + z);
					untouched++;
				}
			}
		}
		assertTrue(untouched > 0, "fixture has ordinary terrain outside the shoreline band");
		System.out.printf("[reader] owned cells with a zero correction, bit-identical after compose: %d%n", untouched);
	}

	static void assertBits(float expected, float actual, String message) {
		if (Float.floatToRawIntBits(expected) != Float.floatToRawIntBits(actual)) {
			fail(message + ": expected " + expected + " but was " + actual);
		}
	}

	static void assertSameCell(Cell expected, Cell actual, String where) {
		for (Field field : Cell.class.getFields()) {
			if (Modifier.isStatic(field.getModifiers())) {
				continue;
			}
			try {
				Object a = field.get(expected), b = field.get(actual);
				boolean same = a instanceof Float fa && b instanceof Float fb ? Float.floatToRawIntBits(fa) == Float.floatToRawIntBits(fb) : java.util.Objects.equals(a, b);
				if (!same) {
					fail(where + ": " + field.getName() + " expected " + a + " but was " + b);
				}
			} catch (IllegalAccessException impossible) {
				throw new AssertionError(impossible);
			}
		}
	}
}
