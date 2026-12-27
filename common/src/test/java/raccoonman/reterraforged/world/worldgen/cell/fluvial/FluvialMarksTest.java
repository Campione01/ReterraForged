package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.Continentalness;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/**
 * Biome marks of fluvial landforms (W8) on the water fixture, through the Tile path and the uncached path: a channel wide enough
 * gets exactly the biome parameters a legacy river cell gets there, a lake's interior the lake terrain with the river's erosion and
 * weirdness, a narrow channel and every other landform keep the climate RTF gives the spot without a channel.
 */
class FluvialMarksTest {
	static final int SEED = 0;
	static final int TILE_BLOCKS = 16 << TestContexts.TILE_SIZE;
	static final CellSampler.Field[] BIOME_FIELDS = { CellSampler.Field.CONTINENT, CellSampler.Field.EROSION, CellSampler.Field.WEIRDNESS,
		CellSampler.Field.TEMPERATURE, CellSampler.Field.MOISTURE, CellSampler.Field.BIOME_REGION };
	static Preset preset;
	static Levels levels;
	static Heightmap heightmap;
	static WaterFixtureOverlay fixture;
	static boolean flipActive;
	static final List<GeneratorContext> CONTEXTS = new ArrayList<>();

	@BeforeAll
	static void setUp() {
		TestContexts.bootstrapMinecraft();
		preset = TestContexts.preset();
		GeneratorContext probe = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT);
		levels = probe.levels;
		heightmap = probe.generator.getHeightmap();
		long centre = heightmap.continent().getNearestCenter(0, 0);
		int[] site = WaterFixtureOverlay.findSite(heightmap, levels, TILE_BLOCKS, PosUtil.unpackLeft(centre), PosUtil.unpackRight(centre));
		fixture = new WaterFixtureOverlay(heightmap, levels, site[0], site[1]);
		flipActive = site[2] == 1;
		System.out.println("[marks] water fixture at " + site[0] + "," + site[1] + ", lake level " + fixture.lakeLevel + ", macro-biome flip on the trunk " + flipActive);
	}

	@AfterEach
	void closeContexts() {
		CONTEXTS.forEach(GeneratorContext::close);
		CONTEXTS.clear();
	}

	static GeneratorContext context() {
		GeneratorContext context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, fixture);
		CONTEXTS.add(context);
		return context;
	}

	@Test
	void wideChannelsAndLakesTakeRiverClimateAndEverythingElseKeepsItsOwn() {
		GeneratorContext tiles = context();
		GeneratorContext lookups = context();
		int ox = fixture.originX(), oz = fixture.originZ();
		for (int tz = Math.floorDiv(oz - 40, TILE_BLOCKS); tz <= Math.floorDiv(oz + 80, TILE_BLOCKS); tz++) {
			for (int tx = Math.floorDiv(ox - 90, TILE_BLOCKS); tx <= Math.floorDiv(ox + 90, TILE_BLOCKS); tx++) {
				tiles.cache.provide(tx, tz);
			}
		}
		int[] counts = new int[8];
		Cell tile = new Cell(), plain = new Cell(), reference = new Cell();
		for (int dz = -40; dz <= 80; dz++) {
			for (int dx = -90; dx <= 90; dx++) {
				int x = ox + dx, z = oz + dz;
				if (!fixture.owns(x, z)) {
					continue;
				}
				tiles.lookup.applyCell(tile.reset(), x, z, false, true);
				lookups.lookup.applyCell(plain.reset(), x, z, false, true);
				byte landform = fixture.landform(dx, dz);
				String where = " at " + x + "," + z;
				assertEquals(landform, tile.fluvialLandform, "tile landform" + where);
				assertEquals(landform, plain.fluvialLandform, "uncached landform" + where);
				boolean wide = landform == FluvialLandform.CHANNEL && fixture.width(dx, dz) >= FluvialMarks.RIVER_BIOME_MIN_WIDTH;
				// What RTF gives the spot: a legacy river cell for a wide channel, the bare owned cell otherwise.
				heightmap.applyTerrain(reference.reset(), x, z);
				if (wide) {
					reference.terrain = TerrainType.RIVER;
					reference.riverMask = 0.0F;
				} else if (landform == FluvialLandform.LAKE) {
					// As a legacy lake: the terrain type is set before climate, which reads its category.
					reference.terrain = TerrainType.LAKE;
				}
				heightmap.applyClimate(reference, x, z, true);
				if (landform == FluvialLandform.LAKE) {
					// The fixture's lake cells are all interior: they take the river's erosion and weirdness, as a wide channel does.
					reference.erosion = FluvialMarks.RIVER_EROSION;
					reference.weirdness = FluvialMarks.RIVER_WEIRDNESS;
				}
				if (wide) {
					assertSame(TerrainType.RIVER, tile.terrain, "tile terrain on a wide channel" + where);
					assertSame(TerrainType.RIVER, plain.terrain, "uncached terrain on a wide channel" + where);
					counts[0]++;
					if (reference.macroBiomeId > 0.5F) {
						counts[1]++;
					}
				} else if (landform == FluvialLandform.CHANNEL) {
					assertNotSame(TerrainType.RIVER, tile.terrain, "a narrow channel took the river terrain" + where);
					assertNotSame(TerrainType.RIVER, plain.terrain, "a narrow channel took the river terrain" + where);
					assertSame(reference.terrain, plain.terrain, "a narrow channel changed the terrain" + where);
					counts[2]++;
				} else if (landform == FluvialLandform.LAKE) {
					assertSame(TerrainType.LAKE, tile.terrain, "tile terrain on a lake" + where);
					assertSame(TerrainType.LAKE, plain.terrain, "uncached terrain on a lake" + where);
					counts[3]++;
				} else {
					counts[landform == FluvialLandform.FLOODPLAIN ? 4 : landform == FluvialLandform.WALL ? 5 : 6]++;
				}
				for (CellSampler.Field field : BIOME_FIELDS) {
					float expected = read(field, reference);
					assertBits(expected, read(field, tile), "tile " + field + " on landform " + landform + where);
					assertBits(expected, read(field, plain), "uncached " + field + " on landform " + landform + where);
				}
			}
		}
		System.out.printf("[marks] wide channel %d (macro-biome flip undone on %d), narrow channel %d, lake %d, floodplain %d, wall %d, other owned %d%n",
			counts[0], counts[1], counts[2], counts[3], counts[4], counts[5], counts[6]);
		for (int index : new int[] { 0, 2, 3, 4, 5, 6 }) {
			assertTrue(counts[index] > 0, "the fixture misses case " + index);
		}
		if (flipActive) {
			assertTrue(counts[1] > 0, "the site promised the macro-biome flip on the trunk");
		}
	}

	@Test
	void surfaceAndMouthFitInTheExistingCellAlignment() {
		// Compressed references and class pointer, 8-byte object alignment.
		int bytes = 12;
		for (var field : Cell.class.getDeclaredFields()) {
			if (Modifier.isStatic(field.getModifiers())) continue;
			var type = field.getType();
			bytes += type == boolean.class || type == byte.class ? 1 : type == short.class || type == char.class ? 2
				: type == long.class || type == double.class ? 8 : 4;
		}
		assertTrue(bytes <= 176, "cell header and fields " + bytes);
		var from = new Cell();
		var copy = new Cell();
		for (byte flags = 0; flags < 4; flags++) {
			from.fluvialFlags = flags;
			copy.copyFrom(from);
			assertEquals((flags & 1) != 0, copy.fluvialSurface());
			assertEquals((flags & 2) != 0, copy.fluvialMouthWater());
		}
		assertEquals(0, copy.reset().fluvialFlags);
	}

	@Test
	void wideMouthWaterUsesTheOceanClimateWithoutChangingWhoPlacesIt() {
		Cell cell = new Cell();
		for (byte mark : new byte[] { FluvialLandform.CHANNEL, FluvialLandform.SEA }) {
			cell.reset();
			cell.height = levels.scale(levels.waterY - 2);
			if (mark == FluvialLandform.CHANNEL) FluvialMarks.deltaArm(cell, 3);
			else FluvialMarks.dry(cell, mark);
			cell.fluvialFlags = Cell.RIVER_SURFACE | Cell.MOUTH_WATER;
			FluvialMarks.mouthWater(cell);
			heightmap.applyClimate(cell, fixture.originX(), fixture.originZ(), true);
			FluvialMarks.afterClimate(fixture, cell, heightmap, fixture.originX(), fixture.originZ());
			assertSame(TerrainType.SHALLOW_OCEAN, cell.terrain);
			assertFalse(cell.fluvialWetland);
			assertEquals(mark, cell.fluvialLandform);
			float continent = read(CellSampler.Field.CONTINENT, cell);
			assertTrue(continent >= Continentalness.OCEAN.min() && continent <= Continentalness.OCEAN.max());
		}
		assertFalse(cell.reset().fluvialMouthWater());
		assertFalse(cell.fluvialSurface());
	}

	@Test
	void newMouthLandBorrowsTheShoreInWarmAndColdClimates() {
		int x = fixture.originX(), z = fixture.originZ();
		Cell donor = new Cell();
		heightmap.applyLand(donor, x, z, true);
		assertTrue(donor.height > levels.water(5));
		var shore = new DeltaShore(x, z);
		FluvialOverlay overlay = new FluvialOverlay() {
			@Override public boolean owns(float bx, float bz) { return true; }
			@Override public void mark(Cell cell, float bx, float bz) { FluvialMarks.delta(cell); }
			@Override public boolean compose(Cell cell, float bx, float bz) { return false; }
			@Override public DeltaShore deltaShore(float bx, float bz) { return shore; }
			@Override public LandTemperature landTemperature() { return target -> 0.5F; }
		};
		for (float temperature : new float[] { -0.9F, 0.8F }) {
			Cell flat = new Cell();
			overlay.mark(flat, x, z);
			flat.height = levels.water;
			flat.temperature = temperature;
			flat.weirdness = Weirdness.VALLEY.mid();
			FluvialMarks.afterClimate(overlay, flat, heightmap, x, z);
			assertEquals(temperature, flat.temperature, "an older delta without a river match keeps its own climate");
			flat.fluvialFlags = Cell.RIVER_SURFACE;
			FluvialMarks.afterClimate(overlay, flat, heightmap, x, z);
			for (CellSampler.Field field : BIOME_FIELDS) assertBits(read(field, donor), read(field, flat), field.name());
			assertEquals(donor.macroBiomeId, flat.macroBiomeId);
			assertEquals(donor.regionTemperature, flat.regionTemperature);
			assertEquals(levels.water, flat.height);
			assertEquals(FluvialLandform.DELTA, flat.fluvialLandform);
		}
	}

	@Test
	void theWidthRuleSitsAtTheRiverBiomeWidth() {
		Cell cell = new Cell();
		FluvialMarks.channel(cell.reset(), FluvialMarks.RIVER_BIOME_MIN_WIDTH);
		assertSame(TerrainType.RIVER, cell.terrain);
		assertTrue(cell.erosionMask);
		assertEquals(FluvialLandform.CHANNEL, cell.fluvialLandform);
		FluvialMarks.channel(cell.reset(), Math.nextDown(FluvialMarks.RIVER_BIOME_MIN_WIDTH));
		assertSame(new Cell().terrain, cell.terrain);
		assertEquals(1.0F, cell.riverMask);
		FluvialMarks.lake(cell.reset());
		assertSame(TerrainType.LAKE, cell.terrain);
		assertEquals(1.0F, cell.riverMask);
	}

	// A copy, so a read that refreshes the fake water target does not change the cell under test.
	static float read(CellSampler.Field field, Cell cell) {
		Cell copy = new Cell();
		copy.copyFrom(cell);
		return field.read(copy, heightmap);
	}

	static void assertBits(float expected, float actual, String message) {
		assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(actual), () -> message + ": expected " + expected + " but was " + actual);
	}
}
