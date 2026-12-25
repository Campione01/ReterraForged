package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.biome.Humidity;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.WaterFixtureOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;

/**
 * Our river and lake cells against the game's own overworld parameter table (OverworldBiomeBuilder): the real cell fields of a wide
 * channel and of a lake of the water fixture, as the climate sampler reads them (fake water and beach rules included, depth 0),
 * with temperature and humidity swept over the table's five levels each. A wide channel resolves to the river or the frozen river
 * at all 25 climates. A lake's interior takes the river biome where the land biome it has without the rule does not freeze water
 * at the lake's top block, and keeps exactly that land biome where it does (FluvialMarks.afterClimate, the game's base temperature
 * and altitude term).
 */
class FluvialBiomeTableTest {
	@BeforeAll
	static void setUp() {
		FluvialWaterPlacementTest.setUp();
	}

	@AfterEach
	void closeContexts() {
		FluvialWaterPlacementTest.fixture.bindLandTemperature(null);
		FluvialWaterPlacementTest.CONTEXTS.forEach(GeneratorContext::close);
		FluvialWaterPlacementTest.CONTEXTS.clear();
	}

	/** The world's land temperature with the game's overworld table: the base temperature of the biome at a climate point. */
	static LandTemperature vanillaLand(Climate.ParameterList<ResourceKey<Biome>> table) {
		HolderGetter<Biome> registry = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		return target -> registry.getOrThrow(table.findValue(target)).value().getBaseTemperature();
	}

	static Climate.TargetPoint target(Cell cell, Heightmap heightmap) {
		return Climate.target(CellSampler.Field.TEMPERATURE.read(cell, heightmap), CellSampler.Field.MOISTURE.read(cell, heightmap),
			CellSampler.Field.CONTINENT.read(cell, heightmap), CellSampler.Field.EROSION.read(cell, heightmap), 0.0F, CellSampler.Field.WEIRDNESS.read(cell, heightmap));
	}

	/** The cell at (x, z) with temperature and humidity set to the middle of each level of the table, in order. */
	static List<Cell> sweep(GeneratorContext context, int x, int z, byte landform) {
		Cell cell = new CellSampler.Cache2d().getAndUpdate(context.lookup, x, z, true);
		assertEquals(landform, cell.fluvialLandform, "the fixture's cell at " + x + "," + z);
		return sweep(cell);
	}

	private static List<Cell> sweep(Cell cell) {
		List<Cell> cells = new ArrayList<>();
		for (Temperature temperature : Temperature.values()) {
			for (Humidity humidity : Humidity.values()) {
				Cell swept = new Cell();
				swept.copyFrom(cell);
				swept.temperature = (temperature.min() + temperature.max()) / 2.0F;
				swept.moisture = (humidity.min() + humidity.max()) / 2.0F;
				cells.add(swept);
			}
		}
		return cells;
	}

	@Test
	void wideChannelsResolveToRiversAndLakesFollowTheirLandsFreeze() throws Exception {
		Climate.ParameterList<ResourceKey<Biome>> table = RealIslandFreezerCacheTest.overworld();
		LandTemperature land = vanillaLand(table);
		WaterFixtureOverlay fixture = FluvialWaterPlacementTest.fixture;
		// The lake cells as they are without the rule: every land counts as freezing, so each keeps the land's climate.
		fixture.bindLandTemperature(target -> -1.0F);
		GeneratorContext context = FluvialWaterPlacementTest.context(fixture);
		Heightmap heightmap = context.generator.getHeightmap();
		int ox = fixture.originX(), oz = fixture.originZ();
		// The middle of the trunk, which is 10 blocks wide, and the middle of the lake.
		int channelX = ox + Math.round((WaterFixtureOverlay.TRUNK_X0 + WaterFixtureOverlay.TRUNK_X1) / 2.0F);
		int channelZ = oz + Math.round((WaterFixtureOverlay.TRUNK_Z0 + WaterFixtureOverlay.TRUNK_Z1) / 2.0F);
		int lakeX = ox + Math.round(WaterFixtureOverlay.LAKE_X), lakeZ = oz + Math.round(WaterFixtureOverlay.LAKE_Z);
		Map<String, Integer> channelBiomes = new TreeMap<>(), lakeBiomes = new TreeMap<>();
		for (Cell cell : sweep(context, channelX & ~3, channelZ & ~3, FluvialLandform.CHANNEL)) {
			ResourceKey<Biome> biome = table.findValue(target(cell, heightmap));
			channelBiomes.merge(biome.location().getPath(), 1, Integer::sum);
			assertTrue(biome == Biomes.RIVER || biome == Biomes.FROZEN_RIVER, "a wide channel in " + biome.location());
		}
		int top = WaterSurfaceResolver.topBlock(new CellSampler.Cache2d().getAndUpdate(context.lookup, lakeX, lakeZ, true).fluvialWaterLevel, context.levels);
		assertEquals(fixture.lakeLevel, top, "the lake's top block as the rule reads it");
		int river = 0, kept = 0;
		for (Cell cell : sweep(context, lakeX & ~3, lakeZ & ~3, FluvialLandform.LAKE)) {
			assertFalse(cell.fluvialRiverClimate, "the lake was marked under freezing land");
			ResourceKey<Biome> landBiome = table.findValue(target(cell, heightmap));
			boolean freezes = FluvialMarks.freezes(land.baseTemperature(target(cell, heightmap)), top);
			cell.fluvialRiverClimate = true;
			FluvialMarks.afterClimate(cell, heightmap, land);
			ResourceKey<Biome> biome = table.findValue(target(cell, heightmap));
			lakeBiomes.merge(biome.location().getPath(), 1, Integer::sum);
			if (freezes) {
				assertEquals(landBiome, biome, "a lake under freezing land keeps the land's biome");
				assertFalse(cell.fluvialRiverClimate);
				kept++;
			} else {
				assertTrue(biome == Biomes.RIVER || biome == Biomes.FROZEN_RIVER, "a lake under " + landBiome.location() + " in " + biome.location());
				assertTrue(cell.fluvialRiverClimate);
				river++;
			}
		}
		System.out.println("[biome table] wide channel over 25 climates: " + channelBiomes + "; lake at top block " + top + ": " + lakeBiomes + " (" + river
			+ " river, " + kept + " keep a freezing land biome)");
		assertTrue(channelBiomes.containsKey("river") && channelBiomes.containsKey("frozen_river"), "the sweep reaches both river biomes: " + channelBiomes);
		assertTrue(river > 0 && kept > 0, "the sweep reaches both sides of the rule");
	}

	/** A column below the sea near a coast whose climate region lies at the coast too, so that the climate makes ocean of new land there. */
	private static int[] seaOfACoastalRegion(Heightmap heightmap) {
		for (int i = 0; i < 400_000; i++) {
			int x = (int) (i * 7919L % 60_013) - 30_000, z = (int) (i * 104_729L % 60_017) - 30_000;
			Cell cell = new Cell();
			heightmap.applyTerrainForFilters(cell, x, z);
			if (cell.height >= heightmap.levels().water || cell.continentEdge <= heightmap.controlPoints().shallowOcean) {
				continue;
			}
			FluvialMarks.delta(cell);
			heightmap.applyClimate(cell, x, z, true);
			if (cell.terrain.isShallowOcean()) {
				return new int[] { x, z };
			}
		}
		throw new AssertionError("no sea in a coastal climate region");
	}

	private static Cell afterClimate(Heightmap heightmap, int[] place, Consumer<Cell> mark) {
		Cell cell = new Cell();
		heightmap.applyTerrainForFilters(cell, place[0], place[1]);
		mark.accept(cell);
		heightmap.applyClimate(cell, place[0], place[1], true);
		FluvialMarks.afterClimate(cell, heightmap, null);
		return cell;
	}

	// New land of a delta and an arm too narrow for the river biome keep their wetland in the sea of a coastal climate region. Vanilla has
	// no swamp in its coldest climates, so those are left out. A river's own narrow mouth keeps the biome of the sea.
	@Test
	void aDeltaInACoastalClimateRegionIsSwampOrMangrove() throws Exception {
		Climate.ParameterList<ResourceKey<Biome>> table = RealIslandFreezerCacheTest.overworld();
		Heightmap heightmap = FluvialWaterPlacementTest.heightmap;
		int[] place = seaOfACoastalRegion(heightmap);
		float narrow = Math.nextDown(FluvialMarks.RIVER_BIOME_MIN_WIDTH);
		Map<String, Consumer<Cell>> marks = Map.of("new land", FluvialMarks::delta, "a narrow arm", cell -> FluvialMarks.deltaArm(cell, narrow));
		marks.forEach((name, mark) -> {
			String where = name + " at " + place[0] + "," + place[1];
			Cell cell = afterClimate(heightmap, place, mark);
			assertSame(TerrainType.WETLAND, cell.terrain, where);
			List<Cell> cells = sweep(cell);
			int humidities = Humidity.values().length;
			for (int i = humidities; i < cells.size(); i++) {
				boolean warm = i / humidities >= Temperature.LEVEL_3.ordinal();
				assertEquals(warm ? Biomes.MANGROVE_SWAMP : Biomes.SWAMP, table.findValue(target(cells.get(i), heightmap)),
					where + ", temperature " + Temperature.values()[i / humidities]);
			}
		});
		assertTrue(afterClimate(heightmap, place, cell -> FluvialMarks.channel(cell, narrow)).terrain.isShallowOcean(), "a river's narrow mouth");
	}

	// The rule on single cells: an interior cell under warm land takes the river's erosion and weirdness, under freezing land and on the
	// shore it keeps the land's; the land is asked for interior cells only.
	@Test
	void onlyAWarmLakesInteriorTakesTheRiverClimate() {
		Heightmap heightmap = FluvialWaterPlacementTest.context(FluvialWaterPlacementTest.fixture).generator.getHeightmap();
		float level = heightmap.levels().scale(100);
		for (float base : new float[] { 0.8F, 0.0F }) {
			for (boolean interior : new boolean[] { true, false }) {
				int[] asked = new int[1];
				LandTemperature land = target -> {
					asked[0]++;
					return base;
				};
				Cell cell = new Cell();
				FluvialMarks.lake(cell, interior, level);
				cell.erosion = 0.4F;
				cell.weirdness = 0.5F;
				FluvialMarks.afterClimate(cell, heightmap, land);
				boolean river = interior && base > 0.15F;
				String where = "base " + base + ", interior " + interior;
				assertEquals(interior ? 1 : 0, asked[0], "land asked, " + where);
				assertEquals(river ? FluvialMarks.RIVER_EROSION : 0.4F, cell.erosion, "erosion, " + where);
				assertEquals(river ? FluvialMarks.RIVER_WEIRDNESS : 0.5F, cell.weirdness, "weirdness, " + where);
				assertEquals(river, cell.fluvialRiverClimate, "flag, " + where);
				Cell copy = new Cell();
				copy.copyFrom(cell);
				assertEquals(river, copy.fluvialRiverClimate, "the flag survives a copy");
				assertFalse(copy.reset().fluvialRiverClimate, "and a reset clears it");
			}
		}
	}

	// The freeze decision for a cold land biome (taiga, base 0.25) below and above its snow line (y 160: 0.25 - 80 x 0.05 / 40 = 0.15,
	// not below 0.15), through the whole rule; and the decision against the game's own test where the game adds no noise (y <= 80).
	@Test
	void theFreezeDecisionFollowsTheGamesSnowLine() {
		Heightmap heightmap = FluvialWaterPlacementTest.context(FluvialWaterPlacementTest.fixture).generator.getHeightmap();
		HolderGetter<Biome> registry = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		float taiga = registry.getOrThrow(Biomes.TAIGA).value().getBaseTemperature();
		assertEquals(0.25F, taiga);
		assertFalse(FluvialMarks.freezes(taiga, 160));
		assertTrue(FluvialMarks.freezes(taiga, 161));
		for (int y : new int[] { 150, 160, 161, 192 }) {
			Cell cell = new Cell();
			FluvialMarks.lake(cell, true, (y + 0.5F) / heightmap.levels().worldHeight);
			FluvialMarks.afterClimate(cell, heightmap, target -> taiga);
			assertEquals(y <= 160, cell.fluvialRiverClimate, "a taiga lake with its top at y " + y);
		}
		int compared = 0;
		for (ResourceKey<Biome> key : List.of(Biomes.TAIGA, Biomes.SNOWY_PLAINS, Biomes.SNOWY_TAIGA, Biomes.PLAINS, Biomes.DESERT, Biomes.GROVE, Biomes.OLD_GROWTH_SPRUCE_TAIGA,
			Biomes.WINDSWEPT_HILLS, Biomes.FROZEN_PEAKS, Biomes.SAVANNA)) {
			Biome biome = registry.getOrThrow(key).value();
			for (int y : new int[] { 40, 64, 80 }) {
				assertEquals(biome.coldEnoughToSnow(new BlockPos(0, y, 0)), FluvialMarks.freezes(biome.getBaseTemperature(), y), key.location() + " at y " + y);
				compared++;
			}
		}
		assertEquals(30, compared);
	}

	// The land temperature the random state binds: for a multi-noise source, the base temperature of the biome it gives the climate
	// point; for a source without a climate table (or none), null, so every lake interior takes the river climate.
	@Test
	void theWorldsBiomeSourceGivesTheLandTemperature() throws Exception {
		Climate.ParameterList<ResourceKey<Biome>> table = RealIslandFreezerCacheTest.overworld();
		HolderGetter<Biome> registry = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		List<com.mojang.datafixers.util.Pair<Climate.ParameterPoint, net.minecraft.core.Holder<Biome>>> entries = new ArrayList<>();
		table.values().forEach(entry -> entries.add(com.mojang.datafixers.util.Pair.of(entry.getFirst(), registry.getOrThrow(entry.getSecond()))));
		LandTemperature land = FluvialLandTemperature.of(net.minecraft.world.level.biome.MultiNoiseBiomeSource.createFromList(new Climate.ParameterList<>(entries)));
		Map<Float, Integer> temperatures = new TreeMap<>();
		for (Temperature temperature : Temperature.values()) {
			for (Humidity humidity : Humidity.values()) {
				Climate.TargetPoint target = Climate.target((temperature.min() + temperature.max()) / 2.0F, (humidity.min() + humidity.max()) / 2.0F, 0.5F, 0.0F, 0.0F, 0.4F);
				float expected = registry.getOrThrow(table.findValue(target)).value().getBaseTemperature();
				assertEquals(expected, land.baseTemperature(target), "at " + temperature + ", " + humidity);
				temperatures.merge(expected, 1, Integer::sum);
			}
		}
		assertTrue(temperatures.size() > 2, "the sweep reaches several base temperatures: " + temperatures);
		assertEquals(null, FluvialLandTemperature.of(null));
		assertEquals(null, FluvialLandTemperature.of(new net.minecraft.world.level.biome.FixedBiomeSource(registry.getOrThrow(Biomes.PLAINS))));
	}
}
