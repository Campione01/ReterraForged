package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/**
 * The FluvialOverlay seam with a synthetic overlay (SyntheticOverlay) on the default preset: both cell paths agree, cells the
 * overlay does not touch stay as they were, the generator does no overlay work it does not need, and contexts release the
 * overlay on close.
 */
class FluvialOverlaySeamTest {
	static final int SEED = 0;
	static final int TILE_BLOCKS = 16 << TestContexts.TILE_SIZE;
	static Preset preset;
	static Levels levels;
	static int centerX, centerZ;
	static int centerTileX, centerTileZ;
	static final List<GeneratorContext> CONTEXTS = new ArrayList<>();

	@BeforeAll
	static void setUp() {
		TestContexts.bootstrapMinecraft();
		preset = TestContexts.preset();
		GeneratorContext probe = context(null);
		levels = probe.levels;
		Heightmap heightmap = probe.generator.getHeightmap();
		long nearest = heightmap.continent().getNearestCenter(0, 0);
		// The region sits on land, centred on a tile, so it crosses tile borders on every side.
		int[] candidate = findLandTile(heightmap, PosUtil.unpackLeft(nearest), PosUtil.unpackRight(nearest));
		centerTileX = candidate[0];
		centerTileZ = candidate[1];
		centerX = centerTileX * TILE_BLOCKS + TILE_BLOCKS / 2;
		centerZ = centerTileZ * TILE_BLOCKS + TILE_BLOCKS / 2;
		System.out.println("[seam] synthetic region centre " + centerX + "," + centerZ + " (tile " + centerTileX + "," + centerTileZ + ")");
	}

	// Each test's contexts hold their tiles until it ends; closing them keeps the shared test JVM within its heap.
	@AfterEach
	void closeContexts() {
		for (GeneratorContext context : CONTEXTS) {
			context.close();
		}
		CONTEXTS.clear();
	}

	static GeneratorContext context(FluvialOverlay overlay) {
		GeneratorContext context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		CONTEXTS.add(context);
		return context;
	}

	static GeneratorContext uncachedContext(FluvialOverlay overlay) {
		GeneratorContext context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, tileBorder(), TestContexts.BATCH_COUNT, overlay);
		CONTEXTS.add(context);
		return context;
	}

	static int tileBorder() {
		return Math.max(1, (raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Erosion.requiredRadius(preset.filters()) + 15) / 16);
	}

	static SyntheticOverlay overlay(SyntheticOverlay.Mode mode) {
		return new SyntheticOverlay(mode, centerX, centerZ, levels);
	}

	// Proof 2: the overlay's result reads the same through a Tile and without one.
	@Test
	void bothPathsAgreeOnTheOverlay() {
		SyntheticOverlay full = overlay(SyntheticOverlay.Mode.FULL);
		GeneratorContext tiles = context(full);
		GeneratorContext lookups = context(full);
		GeneratorContext uncached = uncachedContext(full);
		GeneratorContext markTiles = context(overlay(SyntheticOverlay.Mode.MARK_ONLY));
		GeneratorContext markLookups = context(overlay(SyntheticOverlay.Mode.MARK_ONLY));

		List<Tile> generated = new ArrayList<>();
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				tiles.cache.provide(centerTileX + dx, centerTileZ + dz);
				markTiles.cache.provide(centerTileX + dx, centerTileZ + dz);
				generated.add(uncached.generator.generate(centerTileX + dx, centerTileZ + dz).join());
			}
		}
		Tile zoomed = uncached.generator.generateZoomed(centerX, centerZ, 1.0F, false).join();
		// A tile cache forgets a tile a minute after it was last read. Under load the tiles generated first are gone before the
		// comparison reaches them, and a lookup that does not load then reads the uncached path, which has no tile filters. The
		// tile contexts are read with load, and one of them loses its tiles here, so that case is compared on every run.
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				forget(markTiles, centerTileX + dx, centerTileZ + dz);
			}
		}
		int zoomOriginX = centerX - TILE_BLOCKS / 2;
		int zoomOriginZ = centerZ - TILE_BLOCKS / 2;

		int reach = (int) SyntheticOverlay.REGION_MAX_RADIUS + 8;
		int[] counts = new int[8];
		Cell tile = new Cell(), mark = new Cell(), plain = new Cell(), plainMark = new Cell();
		try {
			for (int z = centerZ - reach; z <= centerZ + reach; z++) {
				for (int x = centerX - reach; x <= centerX + reach; x++) {
					tiles.lookup.applyCell(tile.reset(), x, z, true, true);
					markTiles.lookup.applyCell(mark.reset(), x, z, true, true);
					lookups.lookup.applyCell(plain.reset(), x, z, false, true);
					markLookups.lookup.applyCell(plainMark.reset(), x, z, false, true);
					int tileX = x >> 4 >> TestContexts.TILE_SIZE;
					int tileZ = z >> 4 >> TestContexts.TILE_SIZE;
					Cell generatedCell = generated.get((tileZ - centerTileZ + 1) * 3 + tileX - centerTileX + 1).lookup(x, z);
					String where = " at " + x + "," + z;

					assertSameCell(tiles.cache.provide(tileX, tileZ).lookup(x, z), generatedCell, "cached and uncached contexts give different tiles" + where);
					boolean owned = full.owns(x, z);
					byte expected = owned ? full.landform(x, z) : FluvialLandform.NONE;
					checkAgreement(full, owned, expected, tile, plain, where);
					if (x >= zoomOriginX && x < zoomOriginX + TILE_BLOCKS && z >= zoomOriginZ && z < zoomOriginZ + TILE_BLOCKS) {
						checkAgreement(full, owned, expected, zoomed.lookup(x - zoomOriginX, z - zoomOriginZ), plain, where + " (zoomed tile)");
					}
					if (expected == FluvialLandform.NONE || expected == FluvialLandform.FLOODPLAIN) {
						float bump = owned ? full.bump(x, z) : 0.0F;
						assertBits(bump == 0.0F ? mark.height : mark.height + bump, tile.height, "tile height is not the mark-only height plus the correction" + where);
						assertBits(bump == 0.0F ? plainMark.height : plainMark.height + bump, plain.height, "uncached height is not the mark-only height plus the correction" + where);
					}
					if (owned) {
						counts[expected]++;
						if (!full.owns(x + 1, z) || !full.owns(x - 1, z) || !full.owns(x, z + 1) || !full.owns(x, z - 1)) {
							counts[6]++;
						}
						int localX = Math.floorMod(x, TILE_BLOCKS);
						int localZ = Math.floorMod(z, TILE_BLOCKS);
						if (localX == 0 || localZ == 0 || localX == TILE_BLOCKS - 1 || localZ == TILE_BLOCKS - 1) {
							counts[7]++;
						}
					}
				}
			}
		} finally {
			zoomed.close();
			generated.forEach(Tile::close);
		}
		System.out.printf("[seam] agreement over owned cells: none %d, floodplain %d, channel %d, lake %d; region edge %d; tile border %d%n",
			counts[FluvialLandform.NONE], counts[FluvialLandform.FLOODPLAIN], counts[FluvialLandform.CHANNEL], counts[FluvialLandform.LAKE], counts[6], counts[7]);
		for (int index : new int[] { FluvialLandform.NONE, FluvialLandform.FLOODPLAIN, FluvialLandform.CHANNEL, FluvialLandform.LAKE, 6, 7 }) {
			assertTrue(counts[index] > 0, "the synthetic layout misses case " + index);
		}
	}

	// Takes a tile out of a context's cache, as its expiry does: every chunk of it reported done.
	static void forget(GeneratorContext context, int tileX, int tileZ) {
		for (int drops = 0; context.cache.provideIfPresent(tileX, tileZ) != null; drops++) {
			assertTrue(drops < 4096, "tile " + tileX + "," + tileZ + " does not leave the cache");
			context.cache.drop(tileX, tileZ);
		}
	}

	private static void checkAgreement(SyntheticOverlay full, boolean owned, byte expected, Cell tile, Cell plain, String where) {
		assertEquals(expected, tile.fluvialLandform, "tile landform" + where);
		assertEquals(expected, plain.fluvialLandform, "uncached landform" + where);
		float water = expected == FluvialLandform.CHANNEL ? full.channelWater() : expected == FluvialLandform.LAKE ? full.lakeWater() : 0.0F;
		assertBits(water, tile.fluvialWaterLevel, "tile water level" + where);
		assertBits(water, plain.fluvialWaterLevel, "uncached water level" + where);
		if (expected == FluvialLandform.CHANNEL || expected == FluvialLandform.LAKE) {
			float bed = expected == FluvialLandform.CHANNEL ? full.channelBed() : full.lakeBed();
			assertBits(bed, tile.height, "tile bed" + where);
			assertBits(bed, plain.height, "uncached bed" + where);
			assertTrue(tile.erosionMask && plain.erosionMask, "flagged cell without erosion mask" + where);
			Object terrain = expected == FluvialLandform.CHANNEL ? TerrainType.RIVER : TerrainType.LAKE;
			assertSame(terrain, tile.terrain, "tile terrain" + where);
			assertSame(terrain, plain.terrain, "uncached terrain" + where);
		} else if (owned) {
			assertEquals(plain.erosionMask, tile.erosionMask, "owned unflagged erosion mask" + where);
		}
	}

	// After compose the steepness and beach filters describe the final heights of the whole tile: running them once more
	// changes nothing. The last owned cell of the tile composes nothing, so a re-run keyed to the last compose call would be missed.
	@Test
	void composeLeavesTheRequiredFiltersCurrent() {
		SyntheticOverlay full = overlay(SyntheticOverlay.Mode.FULL);
		GeneratorContext context = context(full);
		WorldFilters filters = new WorldFilters(context);
		int border = tileBorder() << 4;
		int total = TILE_BLOCKS + 2 * border;
		int originX = centerTileX * TILE_BLOCKS - border;
		int originZ = centerTileZ * TILE_BLOCKS - border;
		int lastOwned = -1;
		for (int i = 0; i < total * total; i++) {
			if (full.owns(originX + i % total, originZ + i / total)) {
				lastOwned = i;
			}
		}
		int lastX = originX + lastOwned % total, lastZ = originZ + lastOwned / total;
		assertEquals(FluvialLandform.NONE, full.landform(lastX, lastZ), "the last owned cell must compose nothing for this check");
		assertEquals(0.0F, full.bump(lastX, lastZ), "the last owned cell must compose nothing for this check");
		try (Tile tile = context.generator.generate(centerTileX, centerTileZ).join()) {
			Cell[] cells = tile.getBacking();
			int[] gradients = new int[cells.length];
			Object[] terrain = new Object[cells.length];
			for (int i = 0; i < cells.length; i++) {
				gradients[i] = Float.floatToRawIntBits(cells[i].gradient);
				terrain[i] = cells[i].terrain;
			}
			filters.reapplyRequiredFilters(tile);
			int stale = 0;
			for (int i = 0; i < cells.length; i++) {
				if (gradients[i] != Float.floatToRawIntBits(cells[i].gradient) || terrain[i] != cells[i].terrain) {
					stale++;
				}
			}
			assertEquals(0, stale, "cells whose steepness or beach did not follow the composed heights");
		}
	}

	// Proof 3: tiles the overlay does not reach are bit-identical to no overlay; tiles where it owns nodes but marks and corrects
	// nothing are bit-identical to an overlay that only owns (MASK_ONLY), which separates legacy-river removal (by design) from
	// mark and compose.
	@Test
	void untouchedCellsStayBitIdentical() {
		SyntheticOverlay full = overlay(SyntheticOverlay.Mode.FULL);
		GeneratorContext none = context(null);
		GeneratorContext mask = context(overlay(SyntheticOverlay.Mode.MASK_ONLY));
		GeneratorContext fullContext = context(full);
		int border = tileBorder() << 4;
		int beachReach = 8;
		int[] tilesByKind = new int[4];
		long compared = 0;
		long maskVersusNoneDiffering = 0;
		long outsideDifferingInOwnedTiles = 0;
		for (int dz = -2; dz <= 2; dz++) {
			for (int dx = -2; dx <= 2; dx++) {
				int tileX = centerTileX + dx;
				int tileZ = centerTileZ + dz;
				// Generated and closed one at a time (the same generator code as the cache), so three tiles are alive at most.
				try (Tile noneTile = none.generator.generate(tileX, tileZ).join();
					Tile maskTile = mask.generator.generate(tileX, tileZ).join();
					Tile fullTile = fullContext.generator.generate(tileX, tileZ).join()) {
					int originX = tileX * TILE_BLOCKS - border;
					int originZ = tileZ * TILE_BLOCKS - border;
					int total = TILE_BLOCKS + 2 * border;
					boolean owned = false, flagged = false, corrected = false;
					for (int z = 0; z < total; z++) {
						for (int x = 0; x < total; x++) {
							if (full.owns(originX + x, originZ + z)) {
								owned = true;
								byte landform = full.landform(originX + x, originZ + z);
								flagged |= landform == FluvialLandform.CHANNEL || landform == FluvialLandform.LAKE;
								corrected |= full.bump(originX + x, originZ + z) != 0.0F;
							}
						}
					}
					Cell[] noneCells = noneTile.getBacking();
					Cell[] maskCells = maskTile.getBacking();
					Cell[] fullCells = fullTile.getBacking();
					for (int z = 0; z < total; z++) {
						for (int x = 0; x < total; x++) {
							int index = z * total + x;
							int worldX = originX + x;
							int worldZ = originZ + z;
							String where = " at " + worldX + "," + worldZ + " in tile " + tileX + "," + tileZ;
							if (!owned) {
								assertSameCell(noneCells[index], fullCells[index], "a tile without owned nodes changed" + where);
								assertSameCell(noneCells[index], maskCells[index], "a tile without owned nodes changed under MASK_ONLY" + where);
								compared++;
								continue;
							}
							if (!differs(noneCells[index], maskCells[index]).isEmpty()) {
								maskVersusNoneDiffering++;
							}
							if (!full.owns(worldX, worldZ) && !differs(noneCells[index], fullCells[index]).isEmpty()) {
								outsideDifferingInOwnedTiles++;
							}
							if (!flagged && !nearCorrection(worldX, worldZ, beachReach)) {
								assertSameCell(maskCells[index], fullCells[index], "a cell away from the correction in a tile without flagged cells changed" + where);
								compared++;
							}
						}
					}
					tilesByKind[!owned ? 0 : flagged ? 3 : corrected ? 2 : 1]++;
				}
			}
		}
		System.out.printf("[seam] tiles: not owned %d, owned and quiet %d, corrected only %d, flagged %d; cells compared bit for bit %d%n",
			tilesByKind[0], tilesByKind[1], tilesByKind[2], tilesByKind[3], compared);
		System.out.printf("[seam] in owned tiles: %d cells differ between MASK_ONLY and no overlay (legacy rivers removed, by design); "
			+ "%d cells outside the region differ between FULL and no overlay (tile filters carry changes across the tile)%n",
			maskVersusNoneDiffering, outsideDifferingInOwnedTiles);
		assertTrue(maskVersusNoneDiffering > 0, "the region holds no legacy river, so the MASK_ONLY separation is untested");
		for (int kind = 0; kind < 4; kind++) {
			assertTrue(tilesByKind[kind] > 0, "the synthetic layout misses tile kind " + kind);
		}
	}

	// Conservative: within reach (Chebyshev) of the bump's disk, owned or not.
	private static boolean nearCorrection(int x, int z, int reach) {
		float dx = x - centerX - SyntheticOverlay.BUMP_X;
		float dz = z - centerZ - SyntheticOverlay.BUMP_Z;
		float limit = SyntheticOverlay.BUMP_RADIUS + reach * 1.5F;
		return dx * dx + dz * dz < limit * limit;
	}

	// Proof 1 (counting part): an overlay that owns nothing near a tile is never asked about its cells, its tiles equal tiles
	// without an overlay, and tile generation makes no WorldLookup calls with or without an overlay.
	@Test
	void anOverlayFarAwayDoesNoCellWork() {
		CountingOverlay far = new CountingOverlay(new SyntheticOverlay(SyntheticOverlay.Mode.FULL, centerX + 100_000, centerZ + 100_000, levels));
		GeneratorContext counted = context(far);
		GeneratorContext none = context(null);
		CountingLookup noneLookups = new CountingLookup(none);
		CountingLookup farLookups = new CountingLookup(counted);
		none.lookup = noneLookups;
		counted.lookup = farLookups;
		int tiles = 0;
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				Tile with = counted.cache.provide(centerTileX + dx, centerTileZ + dz);
				Tile without = none.cache.provide(centerTileX + dx, centerTileZ + dz);
				for (int i = 0; i < with.getBacking().length; i++) {
					assertSameCell(without.getBacking()[i], with.getBacking()[i], "far overlay changed tile " + dx + "," + dz + " cell " + i);
				}
				tiles++;
			}
		}
		try (Tile zoomed = counted.generator.generateZoomed(centerX, centerZ, 4.0F, true).join()) {
			tiles++;
		}
		assertEquals(tiles, far.intersects.get(), "one intersects call per tile");
		assertEquals(0, far.owns.get(), "owns calls");
		assertEquals(0, far.mark.get(), "mark calls");
		assertEquals(0, far.compose.get(), "compose calls");
		assertEquals(0, noneLookups.calls, "WorldLookup calls during tile generation without an overlay");
		assertEquals(0, farLookups.calls, "WorldLookup calls during tile generation with an overlay");
	}

	static final class CountingLookup extends WorldLookup {
		volatile long calls;

		CountingLookup(GeneratorContext context) {
			super(context);
		}

		@Override
		public boolean applyCell(Cell cell, int x, int z, boolean load, boolean applyClimate) {
			this.calls++;
			return super.applyCell(cell, x, z, load, applyClimate);
		}
	}

	// Proof 4 (seam part): every overload carries the overlay, the old ones carry none, and close() releases it while lookups
	// keep answering.
	@Test
	void contextsCarryAndReleaseTheOverlay() {
		Preset p = preset;
		var noise = TestContexts.noise(p);
		int size = TestContexts.TILE_SIZE, batch = TestContexts.BATCH_COUNT;
		List<Function<FluvialOverlay, GeneratorContext>> makers = List.of(
			o -> GeneratorContext.makeCached(p, noise, SEED, size, batch, false, o),
			o -> GeneratorContext.makeBackground(p, noise, SEED, size, batch, false, o),
			o -> GeneratorContext.makeUncached(p, noise, SEED, size, tileBorder(), batch, o),
			o -> new GeneratorContext(p, noise, SEED, size, tileBorder(), batch, null, o)
		);
		for (GeneratorContext plain : List.of(GeneratorContext.makeCached(p, noise, SEED, size, batch, false),
				GeneratorContext.makeBackground(p, noise, SEED, size, batch, false),
				GeneratorContext.makeUncached(p, noise, SEED, size, tileBorder(), batch))) {
			assertNull(plain.fluvialOverlay());
			assertNull(plain.generator.getFluvialOverlay());
			plain.close();
		}
		float channelX = centerX + 10, channelZ = centerZ + 4;
		SyntheticOverlay full = overlay(SyntheticOverlay.Mode.FULL);
		assertEquals(FluvialLandform.CHANNEL, full.landform(channelX, channelZ));
		for (Function<FluvialOverlay, GeneratorContext> maker : makers) {
			CountingOverlay counting = new CountingOverlay(full);
			GeneratorContext context = maker.apply(counting);
			assertSame(counting, context.fluvialOverlay());
			assertSame(counting, context.generator.getFluvialOverlay());
			context.close();
			assertEquals(1, counting.release.get(), "close releases the overlay once");
			if (context.cache != null) {
				Cell cell = new Cell();
				context.lookup.applyCell(cell, (int) channelX, (int) channelZ, false, true);
				assertEquals(FluvialLandform.CHANNEL, cell.fluvialLandform, "a closed context still answers with its overlay");
				assertBits(full.channelBed(), cell.height, "a closed context still composes");
			}
		}
	}

	// Legacy rivers carry VolcanoPopulator.modifyVolcanoType; owned nodes skip them but must still resolve the volcano type.
	@Test
	void ownedNodesResolveTheVolcanoType() {
		GeneratorContext probe = context(null);
		Heightmap heightmap = probe.generator.getHeightmap();
		int[] ocean = findDeepOcean(heightmap);
		FluvialOverlay pipes = new FluvialOverlay() {
			@Override
			public boolean owns(float x, float z) {
				return Math.abs(x - ocean[0]) < 64 && Math.abs(z - ocean[1]) < 64;
			}

			@Override
			public void mark(Cell cell, float x, float z) {
				cell.terrain = TerrainType.VOLCANO_PIPE;
			}

			@Override
			public boolean compose(Cell cell, float x, float z) {
				return false;
			}
		};
		GeneratorContext context = context(pipes);
		GeneratorContext lookups = context(pipes);
		context.cache.provide(context.cache.chunkToTile(ocean[0] >> 4), context.cache.chunkToTile(ocean[1] >> 4));
		Cell tile = new Cell(), plain = new Cell();
		context.lookup.applyCell(tile, ocean[0], ocean[1], false, true);
		lookups.lookup.applyCell(plain, ocean[0], ocean[1], false, true);
		assertTrue(plain.height < levels.water, "probe point is not under water");
		assertSame(TerrainType.VOLCANO, plain.terrain, "uncached path left a pipe under water");
		assertSame(TerrainType.VOLCANO, tile.terrain, "tile path left a pipe under water");
	}

	static int[] findLandTile(Heightmap heightmap, int startX, int startZ) {
		Cell cell = new Cell();
		int startTileX = Math.floorDiv(startX, TILE_BLOCKS);
		int startTileZ = Math.floorDiv(startZ, TILE_BLOCKS);
		List<int[]> candidates = new ArrayList<>();
		for (int dz = -12; dz <= 12; dz++) {
			for (int dx = -12; dx <= 12; dx++) {
				candidates.add(new int[] { startTileX + dx, startTileZ + dz });
			}
		}
		candidates.sort(Comparator.comparingInt(c -> Math.abs(c[0] - startTileX) + Math.abs(c[1] - startTileZ)));
		float floor = levels.water(12);
		int reach = (int) SyntheticOverlay.REGION_MAX_RADIUS + 48;
		search:
		for (int[] candidate : candidates) {
			int cx = candidate[0] * TILE_BLOCKS + TILE_BLOCKS / 2;
			int cz = candidate[1] * TILE_BLOCKS + TILE_BLOCKS / 2;
			for (int z = -reach; z <= reach; z += 8) {
				for (int x = -reach; x <= reach; x += 8) {
					heightmap.applyTerrain(cell.reset(), cx + x, cz + z);
					if (cell.height < floor) {
						continue search;
					}
				}
			}
			// A legacy river through the region makes the MASK_ONLY comparison show what ownership removes.
			for (int z = -100; z <= 100; z += 4) {
				for (int x = -100; x <= 100; x += 4) {
					heightmap.apply(cell.reset(), cx + x, cz + z, true);
					if (cell.terrain.isRiver()) {
						return candidate;
					}
				}
			}
		}
		throw new IllegalStateException("No inland area with a legacy river for the synthetic region near the continent centre");
	}

	static int[] findDeepOcean(Heightmap heightmap) {
		Cell cell = new Cell();
		float ceiling = levels.water(-20);
		for (int radius = 1024; radius < 200_000; radius += 1024) {
			for (int step = 0; step < 32; step++) {
				double angle = step * Math.PI / 16.0;
				int x = (int) (radius * Math.cos(angle));
				int z = (int) (radius * Math.sin(angle));
				boolean deep = true;
				for (int dz = -96; dz <= 96 && deep; dz += 16) {
					for (int dx = -96; dx <= 96 && deep; dx += 16) {
						heightmap.apply(cell.reset(), x + dx, z + dz, true);
						deep = cell.height < ceiling && cell.terrain.isDeepOcean();
					}
				}
				if (deep) {
					return new int[] { x, z };
				}
			}
		}
		throw new IllegalStateException("No deep ocean found");
	}

	static void assertBits(float expected, float actual, String message) {
		if (Float.floatToRawIntBits(expected) != Float.floatToRawIntBits(actual)) {
			fail(message + ": expected " + expected + " but was " + actual);
		}
	}

	static void assertSameCell(Cell expected, Cell actual, String message) {
		List<String> differences = differs(expected, actual);
		if (!differences.isEmpty()) {
			fail(message + ": " + differences);
		}
	}

	static final List<Field> FIELDS = cellFields();

	static List<String> differs(Cell a, Cell b) {
		List<String> differences = new ArrayList<>();
		try {
			for (Field field : FIELDS) {
				Object x = field.get(a);
				Object y = field.get(b);
				boolean same = x instanceof Float fx && y instanceof Float fy ? Float.floatToRawIntBits(fx) == Float.floatToRawIntBits(fy) : java.util.Objects.equals(x, y);
				if (!same) {
					differences.add(field.getName() + " " + x + " -> " + y);
				}
			}
		} catch (IllegalAccessException e) {
			throw new IllegalStateException(e);
		}
		return differences;
	}

	private static List<Field> cellFields() {
		List<Field> fields = new ArrayList<>();
		for (Field field : Cell.class.getDeclaredFields()) {
			if (!Modifier.isStatic(field.getModifiers())) {
				field.setAccessible(true);
				fields.add(field);
			}
		}
		return fields;
	}
}
