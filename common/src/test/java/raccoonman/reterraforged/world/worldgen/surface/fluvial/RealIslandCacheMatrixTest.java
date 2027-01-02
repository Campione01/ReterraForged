package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import net.minecraft.world.level.ChunkPos;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealIslandFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;

/**
 * The cache-state matrix on the real island: the water plan (nothing freezing and everything freezing), the carver shield and the
 * feature guard's wetted columns of every chunk with water, and of the chunks around them, are the same whatever the tile cache
 * holds: every tile missing, every tile present, every tile dropped from the cache and built again, and every other tile present
 * (so that chunks on both sides of a tile line, at negative x and positive z, plan across a seam between a cached and a missing
 * tile). The carver shield takes the same ground in every state, so only the cells differ. The dry landforms the shield reads come
 * from the overlay's compose, which reads the reader at the cell's height of each path; they are counted.
 */
class RealIslandCacheMatrixTest {
	static final int TILE_CHUNKS = 1 << TestContexts.TILE_SIZE;

	record Chunk(WaterPlan still, WaterPlan frozen, FluvialCarverShield shield, long[] wetted) {
	}

	static Map<Long, Chunk> plans(GeneratorContext context, Set<Long> chunks, Map<Long, int[]> ground) {
		Map<Long, Chunk> plans = new HashMap<>();
		Cell cell = new Cell();
		for (long key : chunks) {
			ChunkPos pos = new ChunkPos(key);
			int minX = pos.getMinBlockX(), minZ = pos.getMinBlockZ();
			int[] top = ground.get(key);
			long[] wetted = new long[4];
			for (int column = 0; column < WaterPlan.COLUMNS; column++) {
				if (FluvialFeatureGuard.wetted(context, cell, minX + column % 16, minZ + column / 16)) {
					wetted[column >> 6] |= 1L << (column & 63);
				}
			}
			plans.put(key, new Chunk(FluvialWaterPlacement.plan(context, minX, minZ, FluvialWaterPlanner.Freezer.NEVER),
				FluvialWaterPlacement.plan(context, minX, minZ, (x, y, z) -> true),
				FluvialCarverShield.plan(context, minX, minZ, (x, z) -> top[x + z * 16], context.fluvialOverlay()::owns,
					FluvialCarverShield.surfaces(context.fluvialOverlay())), wetted));
		}
		return plans;
	}

	static void dropAll(TileCache cache, Set<Long> tiles) {
		for (long tile : tiles) {
			int tx = ChunkPos.getX(tile), tz = ChunkPos.getZ(tile);
			cache.drop(tx, tz);
			assertNull(cache.provideIfPresent(tx, tz), "tile " + tx + "," + tz + " still cached");
		}
	}

	@Test
	void planShieldAndGuardAreTheSameInEveryCacheState() {
		RealIslandFixture f = RealIslandFixture.get();
		BlockSample sample = new BlockSample();
		Set<Long> chunks = new LinkedHashSet<>();
		for (int z = f.box[1]; z <= f.box[3]; z += 8) {
			for (int x = f.box[0]; x <= f.box[2]; x += 8) {
				f.reader.sample(x, z, 200.0, sample);
				if (sample.owned && (sample.landform == BlockSample.CHANNEL || sample.landform == BlockSample.LAKE)) {
					for (int dz = -1; dz <= 1; dz++) {
						for (int dx = -1; dx <= 1; dx++) {
							chunks.add(ChunkPos.asLong((x >> 4) + dx, (z >> 4) + dz));
						}
					}
				}
			}
		}
		Set<Long> tiles = new LinkedHashSet<>();
		int seamChunks = 0;
		for (long key : chunks) {
			ChunkPos pos = new ChunkPos(key);
			for (int dz = -2; dz <= 2; dz++) {
				for (int dx = -2; dx <= 2; dx++) {
					tiles.add(ChunkPos.asLong((pos.x + dx) >> TestContexts.TILE_SIZE, (pos.z + dz) >> TestContexts.TILE_SIZE));
				}
			}
			int ix = Math.floorMod(pos.x, TILE_CHUNKS), iz = Math.floorMod(pos.z, TILE_CHUNKS);
			seamChunks += ix == 0 || ix == TILE_CHUNKS - 1 || iz == 0 || iz == TILE_CHUNKS - 1 ? 1 : 0;
		}
		assertTrue(seamChunks > 0, "no chunk on a tile line");

		// One state at a time: each context is reduced to its plans, shields, guard columns and dry landforms and closed before the
		// next one is built, so that at most one context's tiles are alive.
		// The ground the carver shield gets, the same in every state: the floors of the cached path.
		Map<Long, int[]> ground = new HashMap<>();
		GeneratorContext reference = f.context();
		try {
			Cell cell = new Cell();
			for (long key : chunks) {
				ChunkPos pos = new ChunkPos(key);
				int[] top = new int[WaterPlan.COLUMNS];
				for (int column = 0; column < WaterPlan.COLUMNS; column++) {
					reference.lookup.applyCell(cell.reset(), pos.getMinBlockX() + column % 16, pos.getMinBlockZ() + column / 16, true, false);
					top[column] = WaterSurfaceResolver.floorY(cell, f.levels);
				}
				ground.put(key, top);
			}
		} finally {
			reference.close();
		}
		State whenMissing = state(f, chunks, ground, tiles, CacheState.MISSING);
		State whenPresent = state(f, chunks, ground, tiles, CacheState.PRESENT);
		State whenRebuilt = state(f, chunks, ground, tiles, CacheState.REBUILT);
		State whenCheckered = state(f, chunks, ground, tiles, CacheState.CHECKERED);

		// Dry landforms, tile path against the uncached path.
		int dry = 0, dryLandformsDiffer = 0;
		Map<String, Integer> pairs = new java.util.TreeMap<>();
		for (long key : chunks) {
			ChunkPos pos = new ChunkPos(key);
			byte[] a = whenMissing.landforms().get(key), b = whenPresent.landforms().get(key);
			for (int column = 0; column < WaterPlan.COLUMNS; column++) {
				int x = pos.getMinBlockX() + column % 16, z = pos.getMinBlockZ() + column / 16;
				if (!FluvialLandform.holdsWater(b[column]) && f.overlay.owns(x, z)) {
					dry++;
					if (a[column] != b[column]) {
						dryLandformsDiffer++;
						pairs.merge(a[column] + "->" + b[column], 1, Integer::sum);
					}
				}
			}
		}

		int[] differing = new int[4];
		String first = null;
		String[] names = { "missing", "rebuilt", "checkered" };
		List<Map<Long, Chunk>> states = List.of(whenMissing.plans(), whenRebuilt.plans(), whenCheckered.plans());
		int shields = 0, wettedColumns = 0, planned = 0;
		for (long key : chunks) {
			Chunk expected = whenPresent.plans().get(key);
			shields += expected.shield().closesAnything() ? 1 : 0;
			planned += expected.still().isEmpty() ? 0 : 1;
			for (long word : expected.wetted()) {
				wettedColumns += Long.bitCount(word);
			}
			for (int s = 0; s < states.size(); s++) {
				Chunk actual = states.get(s).get(key);
				String where = names[s] + ", chunk " + new ChunkPos(key);
				if (!expected.still().equals(actual.still())) {
					differing[0]++;
					first = first == null ? where + " still: " + FluvialWaterPlacementTest.difference(expected.still(), actual.still()) : first;
				}
				if (!expected.frozen().equals(actual.frozen())) {
					differing[1]++;
					first = first == null ? where + " frozen: " + FluvialWaterPlacementTest.difference(expected.frozen(), actual.frozen()) : first;
				}
				if (!expected.shield().equals(actual.shield())) {
					differing[2]++;
					first = first == null ? where + " shield" : first;
				}
				if (!Arrays.equals(expected.wetted(), actual.wetted())) {
					differing[3]++;
					first = first == null ? where + " wetted columns" : first;
				}
			}
		}
		System.out.println("[matrix] real island: " + chunks.size() + " chunks (" + seamChunks + " on a tile line, " + planned + " with water, " + shields
			+ " shielded, " + wettedColumns + " wetted columns), " + tiles.size() + " tiles; differing from the present state in the missing, rebuilt and checkered"
			+ " states: plans " + differing[0] + ", frozen plans " + differing[1] + ", shields " + differing[2] + ", guard " + differing[3]
			+ "; dry owned landforms uncached against tile " + dryLandformsDiffer + " of " + dry + " " + pairs);
		assertTrue(planned > 0 && shields > 0 && wettedColumns > 0, "nothing to compare");
		assertEquals(0, differing[0] + differing[1] + differing[2] + differing[3], first);
	}

	enum CacheState {
		MISSING, PRESENT, REBUILT, CHECKERED
	}

	record State(Map<Long, Chunk> plans, Map<Long, byte[]> landforms) {
	}

	/** Builds one cache state, reduces it to what the comparison needs and closes its context. */
	static State state(RealIslandFixture f, Set<Long> chunks, Map<Long, int[]> ground, Set<Long> tiles, CacheState mode) {
		GeneratorContext context = f.context();
		try {
			for (long tile : tiles) {
				int tx = ChunkPos.getX(tile), tz = ChunkPos.getZ(tile);
				if (mode == CacheState.PRESENT || mode == CacheState.REBUILT || mode == CacheState.CHECKERED && ((tx + tz) & 1) == 0) {
					context.cache.provide(tx, tz);
				}
			}
			if (mode == CacheState.REBUILT) {
				dropAll(context.cache, tiles);
				for (long tile : tiles) {
					context.cache.provide(ChunkPos.getX(tile), ChunkPos.getZ(tile));
				}
			}
			Map<Long, byte[]> landforms = new HashMap<>();
			Cell cell = new Cell();
			for (long key : chunks) {
				ChunkPos pos = new ChunkPos(key);
				byte[] landform = new byte[WaterPlan.COLUMNS];
				for (int column = 0; column < WaterPlan.COLUMNS; column++) {
					context.lookup.applyCell(cell.reset(), pos.getMinBlockX() + column % 16, pos.getMinBlockZ() + column / 16, false, false);
					landform[column] = cell.fluvialLandform;
				}
				landforms.put(key, landform);
			}
			return new State(plans(context, chunks, ground), landforms);
		} finally {
			context.close();
		}
	}

	// The lake climate rule in every cache state. The real island has no lake, so this runs on the water fixture's lake, with the
	// game's overworld table as the land and with a land that always freezes: tiles present, missing (uncached path) and dropped and
	// built again give every owned cell the same climate fields and flag. On the uncached path the land is asked once per lake cell
	// (all of the fixture's lake cells are interior) and never for any other cell. One context at a time, as above.
	@Test
	void theLakeClimateRuleIsTheSameInEveryCacheState() throws Exception {
		FluvialWaterPlacementTest.setUp();
		var fixture = FluvialWaterPlacementTest.fixture;
		LandTemperature vanilla = FluvialBiomeTableTest.vanillaLand(RealIslandFreezerCacheTest.overworld());
		try {
			for (int run = 0; run < 2; run++) {
				int[] asked = new int[1];
				LandTemperature base = run == 0 ? vanilla : target -> -1.0F;
				fixture.bindLandTemperature(target -> {
					asked[0]++;
					return base.baseTemperature(target);
				});
				int[][] present = lakeClimate(fixture, CacheState.PRESENT, asked), missing = lakeClimate(fixture, CacheState.MISSING, asked),
					rebuilt = lakeClimate(fixture, CacheState.REBUILT, asked);
				int owned = present.length - 1, lakes = 0, riverLakes = 0, extraAsks = missing[owned][0];
				for (int i = 0; i < owned; i++) {
					lakes += present[i][0] & 1;
					riverLakes += present[i][0] >> 1 & 1;
					assertTrue(Arrays.equals(present[i], missing[i]) && Arrays.equals(present[i], rebuilt[i]), "run " + run + ", owned cell " + i + ": present "
						+ Arrays.toString(present[i]) + ", missing " + Arrays.toString(missing[i]) + ", rebuilt " + Arrays.toString(rebuilt[i]));
				}
				System.out.println("[matrix] lake climate, " + (run == 0 ? "overworld table" : "always freezing") + ": " + owned + " owned cells, " + lakes
					+ " lake cells, " + riverLakes + " with the river climate; land asked beyond the lake cells on the uncached path " + extraAsks);
				assertTrue(lakes > 0, "no lake cell");
				assertEquals(0, extraAsks, "the land was asked for a cell that is not a lake interior");
				if (run == 1) {
					assertEquals(0, riverLakes, "a lake under freezing land took the river climate");
				}
			}
		} finally {
			fixture.bindLandTemperature(null);
		}
	}

	/**
	 * Per owned cell of the fixture's area, in order: { lake | river flag << 1, raw bits of the five climate fields }; one last row
	 * holds the land's asks beyond one per lake cell while the cells were read. The context is closed before this returns.
	 */
	static int[][] lakeClimate(raccoonman.reterraforged.world.worldgen.cell.fluvial.WaterFixtureOverlay fixture, CacheState mode, int[] asked) {
		int tileBlocks = 16 << TestContexts.TILE_SIZE;
		int ox = fixture.originX(), oz = fixture.originZ();
		GeneratorContext context = FluvialWaterPlacementTest.context(fixture);
		try {
			Set<Long> tiles = new LinkedHashSet<>();
			for (int tz = Math.floorDiv(oz - 40, tileBlocks); tz <= Math.floorDiv(oz + 80, tileBlocks); tz++) {
				for (int tx = Math.floorDiv(ox - 90, tileBlocks); tx <= Math.floorDiv(ox + 90, tileBlocks); tx++) {
					tiles.add(ChunkPos.asLong(tx, tz));
				}
			}
			if (mode != CacheState.MISSING) {
				for (long tile : tiles) {
					context.cache.provide(ChunkPos.getX(tile), ChunkPos.getZ(tile));
				}
			}
			if (mode == CacheState.REBUILT) {
				dropAll(context.cache, tiles);
				for (long tile : tiles) {
					context.cache.provide(ChunkPos.getX(tile), ChunkPos.getZ(tile));
				}
			}
			Heightmap heightmap = context.generator.getHeightmap();
			CellSampler.Field[] fields = { CellSampler.Field.TEMPERATURE, CellSampler.Field.MOISTURE, CellSampler.Field.CONTINENT, CellSampler.Field.EROSION,
				CellSampler.Field.WEIRDNESS };
			List<int[]> rows = new ArrayList<>();
			Cell cell = new Cell();
			int extraAsks = 0;
			for (int z = oz - 40; z <= oz + 80; z++) {
				for (int x = ox - 90; x <= ox + 90; x++) {
					if (!fixture.owns(x, z)) {
						continue;
					}
					int before = asked[0];
					context.lookup.applyCell(cell.reset(), x, z, false, true);
					boolean lake = cell.fluvialLandform == FluvialLandform.LAKE;
					extraAsks += asked[0] - before - (lake ? 1 : 0);
					int[] row = new int[1 + fields.length];
					row[0] = (lake ? 1 : 0) | (cell.fluvialRiverClimate ? 2 : 0);
					for (int i = 0; i < fields.length; i++) {
						row[1 + i] = Float.floatToRawIntBits(fields[i].read(cell, heightmap));
					}
					rows.add(row);
				}
			}
			rows.add(new int[] { mode == CacheState.MISSING ? extraAsks : 0 });
			return rows.toArray(new int[0][]);
		} finally {
			context.close();
			FluvialWaterPlacementTest.CONTEXTS.remove(context);
		}
	}

	// The cell sampler remembers its last cell; the remembered cell belongs to one lookup (one world): another lookup at the same
	// position gets its own cell, not the one remembered for the first.
	@Test
	void theSamplersRememberedCellIsTiedToItsLookup() {
		RealIslandFixture f = RealIslandFixture.get();
		BlockSample sample = new BlockSample();
		// A channel can cover its quart origin too. Find one whose origin is a bank
		// on the actual terrain before asking either lookup for the remembered cell.
		Cell base = new Cell();
		int[] bank = null;
		for (int z = f.box[1]; z <= f.box[3] && bank == null; z += 8) {
			for (int x = f.box[0]; x <= f.box[2] && bank == null; x += 8) {
				f.reader.sample(x, z, 200.0, sample);
				if (sample.owned && sample.landform == BlockSample.CHANNEL) {
					int bx = x & ~3, bz = z & ~3;
					f.heightmap.applyTerrain(base.reset(), bx, bz);
					f.reader.sample(bx, bz, base.height * (double) f.levels.worldHeight, sample);
					if (sample.owned && sample.landform == BlockSample.BANK) bank = new int[] { bx, bz };
				}
			}
		}
		assertNotNull(bank, "no channel with an aligned bank on the island");
		assertTrue(sample.owned, "the aligned point is owned by the overlay");
		assertEquals(BlockSample.BANK, sample.landform, "the reader marks the aligned point as a bank");
		GeneratorContext realistic = f.context();
		GeneratorContext off = GeneratorContext.makeCached(f.preset, f.noise, RealIslandFixture.SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, null);
		try {
			CellSampler.Cache2d sampler = new CellSampler.Cache2d();
			Cell first = sampler.getAndUpdate(realistic.lookup, bank[0], bank[1], true);
			assertNotEquals(FluvialLandform.NONE, first.fluvialLandform, "the aligned point has an overlay mark");
			assertEquals(FluvialLandform.BANK, first.fluvialLandform, "the overlay at the aligned point");
			float overlayHeight = first.height;
			Cell second = sampler.getAndUpdate(off.lookup, bank[0], bank[1], true);
			assertSame(first, second, "the sampler keeps one cell object");
			assertEquals(FluvialLandform.NONE, second.fluvialLandform, "the same position in a world without the overlay");
			assertNotEquals(overlayHeight, second.height, "the height remembered for the other world");
			Cell again = sampler.getAndUpdate(realistic.lookup, bank[0], bank[1], true);
			assertEquals(FluvialLandform.BANK, again.fluvialLandform, "back in the first world");
		} finally {
			realistic.close();
			off.close();
		}
	}
}
