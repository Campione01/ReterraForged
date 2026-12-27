package raccoonman.reterraforged.world.worldgen.cell.climate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.stream.IntStream;

import net.minecraft.world.level.levelgen.DensityFunction.SinglePointContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainCategory;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler.Field;

/** The climate of worlds whose biomes RTF manages, on RTF's default preset. */
class ContinentalClimateTest {
	private static final int SEED = 42;
	/** Numbers {@link #write} keeps of a column. */
	private static final int VALUES = 8;
	private static final int REGION_TEMPERATURE = 2, REGION_MOISTURE = 3, BIOME_TYPE = 6;
	/** Hash of the warmth and the rain at the seed offsets 0. A world that exists keeps them. */
	private static final int CLIMATE_WITHOUT_OFFSETS = -1347789737;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	/** Without volcanoes, which stand elsewhere in a new world whether its biomes are managed or not. */
	@Test
	void aNewWorldWithTheManagementOffHasTheClimateOfAnExistingOne() {
		Preset existing = preset(biomes -> {}), off = ruled(biomes -> biomes.enabled = false), on = ruled(biomes -> {});
		for (Preset preset : List.of(existing, off, on)) preset.terrain().volcano.weight = 0;
		int[] expected = climate(existing, 96, 128);
		assertArrayEquals(expected, climate(off, 96, 128));
		int[] managed = climate(on, 96, 128);
		int differing = 0;
		for (int i = 0; i < expected.length; i++) {
			if (expected[i] != managed[i]) differing++;
		}
		assertTrue(differing > expected.length / 4, "values that the management changes: " + differing + " of " + expected.length);
	}

	@Test
	void everyClimateHasAboutItsPartOfTheLand() {
		// Percent of Earth's land without the ice of Antarctica: snow, cold, temperate, warm, hot and dry.
		double[] earth = {11.5, 16.0, 22.0, 35.5, 15.0};
		int[] count = new int[earth.length];
		// From the cold end of a belt to the warm one, all belts together.
		int[] eighths = new int[8];
		Set<List<Float>> pairs = new HashSet<>();
		int land = 0;
		GeneratorContext context = context(ruled(biomes -> {}));
		try {
			Heightmap heightmap = context.generator.getHeightmap();
			Cell cell = new Cell();
			for (int z = -240_000; z < 240_000; z += 4_000) {
				for (int x = -240_000; x < 240_000; x += 4_000) {
					heightmap.applyLand(cell.reset(), x, z, true);
					if (cell.height <= heightmap.levels().water || IslandGenerationPolicy.isIslandTerrain(cell.terrain)) continue;
					land++;
					count[level(cell.temperature)]++;
					float place = Field.WARMTH.read(cell, heightmap);
					assertTrue(place >= 0 && place <= 1, "place in the belt: " + place);
					eighths[Math.min((int) (place * eighths.length), eighths.length - 1)]++;
					pairs.add(List.of(cell.temperature, cell.moisture));
				}
			}
		} finally {
			context.close();
		}
		assertTrue(land > 4_000, "land columns: " + land);
		for (int i = 0; i < count.length; i++) {
			assertEquals(earth[i], 100.0 * count[i] / land, 4.0, "percent of the land at " + Temperature.values()[i]);
		}
		for (int i = 0; i < eighths.length; i++) {
			assertEquals(12.5, 100.0 * eighths[i] / land, 4.0, "percent of the land in eighth " + i + " of its belt");
		}
		assertEquals(25, pairs.size(), "pairs of temperature and rain on the land");
	}

	@Test
	void mountainsAndIslandBeachesHaveTheClimateOfTheirPlace() {
		Preset preset = ruled(biomes -> {});
		preset.island().enableArchipelago = true;
		GeneratorContext context = context(preset);
		try {
			int mountains = sameClimateAcross(context, -6_000, -6_000, 12_000, 48,
				cell -> cell.terrain.getCategory() == TerrainCategory.HIGHLAND, cell -> cell.terrain.getCategory() != TerrainCategory.HIGHLAND);
			assertTrue(mountains > 50, "feet of mountains: " + mountains);
			int beaches = sameClimateAcross(context, -7_200, -5_200, 6_000, 24,
				cell -> cell.terrain == TerrainType.ISLAND_BEACH && cell.biome != BiomeType.SAVANNA, cell -> cell.terrain == TerrainType.ISLAND);
			assertTrue(beaches > 20, "beaches beside their island, without those that are savanna by their place: " + beaches);
		} finally {
			context.close();
		}
	}

	/** Compares columns four blocks apart, one of each kind, in the same climate cell, also as biomes read them. Returns how many there were. */
	private static int sameClimateAcross(GeneratorContext context, int minX, int minZ, int blocks, int step, Predicate<Cell> one, Predicate<Cell> other) {
		CellSampler temperature = new CellSampler(() -> context.lookup, Field.TEMPERATURE);
		CellSampler moisture = new CellSampler(() -> context.lookup, Field.MOISTURE), warmth = new CellSampler(() -> context.lookup, Field.WARMTH);
		Heightmap heightmap = context.generator.getHeightmap();
		Cell first = new Cell(), second = new Cell();
		int found = 0;
		for (int z = minZ; z < minZ + blocks; z += step) {
			for (int x = minX; x < minX + blocks; x += step) {
				heightmap.apply(first.reset(), x, z, true);
				if (!one.test(first)) continue;
				for (int side = 0; side < 4; side++) {
					int nextX = x + (side == 0 ? 4 : side == 1 ? -4 : 0), nextZ = z + (side == 2 ? 4 : side == 3 ? -4 : 0);
					heightmap.apply(second.reset(), nextX, nextZ, true);
					// A climate cell has one rain, which tells it from its neighbours; only the ends of the scale belong to many.
					if (!other.test(second) || first.regionMoisture != second.regionMoisture || first.regionMoisture <= 0.0F || first.regionMoisture >= 1.0F) continue;
					var here = new SinglePointContext(x, 0, z);
					var there = new SinglePointContext(nextX, 0, nextZ);
					String place = " at " + x + ", " + z;
					assertEquals(second.temperature, first.temperature, "temperature" + place);
					assertEquals(second.moisture, first.moisture, "moisture" + place);
					assertEquals(temperature.compute(there), temperature.compute(here), "sampled temperature" + place);
					assertEquals(moisture.compute(there), moisture.compute(here), "sampled moisture" + place);
					assertEquals(warmth.compute(there), warmth.compute(here), "sampled place in the belt" + place);
					found++;
				}
			}
		}
		return found;
	}

	@Test
	void theSizeFactorWidensTerritoriesAndLeadingBiomes() {
		int territories = areas(100, cell -> cell.macroBiomeId), wideTerritories = areas(200, cell -> cell.macroBiomeId);
		int leading = areas(100, cell -> cell.biomeRegionId), wideLeading = areas(200, cell -> cell.biomeRegionId);
		assertEquals(0.5, (double) wideTerritories / territories, 0.15, "territories on the way: " + territories + " and " + wideTerritories);
		assertEquals(0.5, (double) wideLeading / leading, 0.15, "leading biomes on the way: " + leading + " and " + wideLeading);
		assertTrue(leading > 1.5 * territories, "a territory holds several leading biomes: " + leading + " and " + territories);
	}

	/** How many different areas a straight way of 1,200 km crosses. */
	private static int areas(int sizePercent, ToDoubleFunction<Cell> number) {
		GeneratorContext context = context(ruled(biomes -> biomes.sizePercent = sizePercent));
		try {
			Set<Double> numbers = new HashSet<>();
			Cell cell = new Cell();
			for (int x = -600_000; x < 600_000; x += 200) {
				context.generator.getHeightmap().applyLand(cell.reset(), x, 1_000, true);
				numbers.add(number.applyAsDouble(cell));
			}
			return numbers.size();
		} finally {
			context.close();
		}
	}

	@Test
	void theSeedOffsetsMoveTheBeltsAndTheRainOnTheSameLand() {
		int side = 96, step = 128;
		int[] original = climate(ruled(biomes -> {}), side, step);
		Preset otherBelts = ruled(biomes -> {}), otherRain = ruled(biomes -> {});
		otherBelts.climate().temperature.seedOffset = 1;
		otherRain.climate().moisture.seedOffset = 1;
		int[] belts = climate(otherBelts, side, step), rain = climate(otherRain, side, step);
		int movedBelts = 0, movedRain = 0, hash = 1;
		for (int column = 0; column < side * side; column++) {
			hash = 31 * (31 * hash + original[column * VALUES + REGION_TEMPERATURE]) + original[column * VALUES + REGION_MOISTURE];
			for (int value = REGION_TEMPERATURE; value < VALUES; value++) {
				int i = column * VALUES + value;
				if (value != REGION_TEMPERATURE && value != BIOME_TYPE) assertEquals(original[i], belts[i], "value " + value + " of column " + column + " with other belts");
				if (value != REGION_MOISTURE && value != BIOME_TYPE) assertEquals(original[i], rain[i], "value " + value + " of column " + column + " with other rain");
			}
			if (original[column * VALUES + REGION_TEMPERATURE] != belts[column * VALUES + REGION_TEMPERATURE]) movedBelts++;
			if (original[column * VALUES + REGION_MOISTURE] != rain[column * VALUES + REGION_MOISTURE]) movedRain++;
		}
		assertEquals(CLIMATE_WITHOUT_OFFSETS, hash, "climate at the offsets 0");
		assertTrue(movedBelts > side * side / 2, "columns with another warmth: " + movedBelts);
		assertTrue(movedRain > side * side / 2, "columns with another rain: " + movedRain);
	}

	@Test
	void theOrderAndTheThreadsDoNotMatter() {
		Preset preset = ruled(biomes -> {});
		int side = 160, step = 96, columns = side * side;
		int[] expected = climate(preset, side, step);
		int[] found = new int[expected.length];
		GeneratorContext context = context(preset);
		try {
			// The factor has no divisor in common with the number of columns: each is met once, and neighbours at different times.
			IntStream.range(0, columns).parallel().map(i -> (int) (i * 7_919L % columns)).forEach(column -> write(context, side, step, column, found));
		} finally {
			context.close();
		}
		assertArrayEquals(expected, found);
	}

	private static int[] climate(Preset preset, int side, int step) {
		int[] out = new int[side * side * VALUES];
		GeneratorContext context = context(preset);
		try {
			for (int column = 0; column < side * side; column++) {
				write(context, side, step, column, out);
			}
		} finally {
			context.close();
		}
		return out;
	}

	private static void write(GeneratorContext context, int side, int step, int column, int[] out) {
		Cell cell = new Cell();
		context.lookup.applyCell(cell, column % side * step, column / side * step, true);
		float[] values = {cell.temperature, cell.moisture, cell.regionTemperature, cell.regionMoisture, cell.biomeRegionId, cell.macroBiomeId};
		for (int i = 0; i < values.length; i++) {
			out[column * VALUES + i] = Float.floatToIntBits(values[i]);
		}
		out[column * VALUES + 6] = cell.biome.ordinal();
		out[column * VALUES + 7] = cell.terrain.getId();
	}

	private static int level(float temperature) {
		for (Temperature level : Temperature.values()) {
			if (level.mid() == temperature) return level.ordinal();
		}
		throw new AssertionError("Not the middle of a level: " + temperature);
	}

	/** In a world whose rules have the management. */
	private static Preset ruled(Consumer<BiomeSettings> change) {
		return TestContexts.withRules(preset(change), WorldRules.BIOME_MANAGEMENT);
	}

	private static Preset preset(Consumer<BiomeSettings> change) {
		Preset preset = TestContexts.preset();
		change.accept(preset.biomes());
		return preset;
	}

	private static GeneratorContext context(Preset preset) {
		return GeneratorContext.makeCached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, null);
	}
}
