package raccoonman.reterraforged.world.worldgen.structure.locate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.Continentalness;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.structure.PresetStructurePlacement;

/** What a structure search leaves out must never be a place where the game would start a structure. */
@Timeout(value = 90 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class StartChecksTest {
	private static final int TILE_BLOCKS = 128;

	@TempDir
	static Path folder;
	private static StructureLocateWorld world;

	@BeforeAll
	static void buildWorld() throws Exception {
		world = new StructureLocateWorld(folder);
	}

	@AfterAll
	static void closeWorld() throws Exception {
		world.close();
	}

	@Test
	void surfaceStructuresKeepTheRuleExceptForTheFiveExemptTypes() {
		var structures = world.registries.registryOrThrow(Registries.STRUCTURE);
		var old = TestContexts.withRules(world.context.preset, WorldRules.STRUCTURE_PLACES - 1);
		var current = TestContexts.withRules(old, WorldRules.CURRENT);
		var surface = Set.of(BuiltinStructures.VILLAGE_PLAINS, BuiltinStructures.PILLAGER_OUTPOST,
			BuiltinStructures.DESERT_PYRAMID, BuiltinStructures.IGLOO, BuiltinStructures.WOODLAND_MANSION);
		for (var key : List.of(BuiltinStructures.VILLAGE_PLAINS, BuiltinStructures.PILLAGER_OUTPOST,
				BuiltinStructures.DESERT_PYRAMID, BuiltinStructures.IGLOO, BuiltinStructures.WOODLAND_MANSION,
				BuiltinStructures.SWAMP_HUT, BuiltinStructures.STRONGHOLD, BuiltinStructures.OCEAN_MONUMENT,
				BuiltinStructures.OCEAN_RUIN_COLD, BuiltinStructures.SHIPWRECK, BuiltinStructures.MINESHAFT,
				BuiltinStructures.BURIED_TREASURE, BuiltinStructures.TRAIL_RUINS, BuiltinStructures.ANCIENT_CITY,
				BuiltinStructures.TRIAL_CHAMBERS)) {
			var structure = structures.getOrThrow(key);
			assertTrue(PresetStructurePlacement.usesStructureRules(old, structure), key.toString());
			assertEquals(surface.contains(key), PresetStructurePlacement.usesStructureRules(current, structure), key.toString());
		}
		var bastion = structures.getOrThrow(BuiltinStructures.BASTION_REMNANT);
		assertTrue(PresetStructurePlacement.usesStructureRules(old, bastion));
		assertEquals(bastion.step() == GenerationStep.Decoration.SURFACE_STRUCTURES,
			PresetStructurePlacement.usesStructureRules(current, bastion));
	}

	@Test
	void onlyCoveredUndergroundStartsMayCrossTheWaterFootprint() {
		var structures = world.registries.registryOrThrow(Registries.STRUCTURE);
		var old = TestContexts.withRules(world.context.preset, WorldRules.STRUCTURE_PLACES - 1);
		var current = TestContexts.withRules(old, WorldRules.CURRENT);
		for (var key : List.of(BuiltinStructures.ANCIENT_CITY, BuiltinStructures.TRIAL_CHAMBERS)) {
			var structure = structures.getOrThrow(key);
			assertFalse(PresetStructurePlacement.checksCover(old, world.registries, structure));
			assertTrue(PresetStructurePlacement.checksCover(current, world.registries, structure));
		}
		assertFalse(PresetStructurePlacement.checksCover(current, world.registries, structures.getOrThrow(BuiltinStructures.VILLAGE_PLAINS)));
	}

	@Test
	void trailRuinsCanLeaveAColumnThatHasNoMatchingBiome() {
		world.use();
		var ruins = world.registries.registryOrThrow(Registries.STRUCTURE).getOrThrow(BuiltinStructures.TRAIL_RUINS);
		var preset = world.context.preset;
		var place = new ChunkPos(1500, 1500);
		var questions = new ArrayList<BlockPos>();
		var accepted = ruins.biomes().stream().findFirst().orElseThrow();
		var source = new BiomeSource() {
			boolean cornerFits;

			@Override
			public Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler sampler) {
				int dx = QuartPos.toBlock(x) - place.getMinBlockX();
				int dz = QuartPos.toBlock(z) - place.getMinBlockZ();
				questions.add(new BlockPos(dx, QuartPos.toBlock(y), dz));
				return this.cornerFits && dx == 32 && dz == 32 ? accepted : world.nowhere;
			}

			@Override
			protected Stream<Holder<Biome>> collectPossibleBiomes() {
				return Stream.of(world.nowhere, accepted);
			}

			@Override
			protected MapCodec<? extends BiomeSource> codec() {
				throw new UnsupportedOperationException();
			}
		};
		var generator = new NoiseBasedChunkGenerator(source, world.generator.generatorSettings());
		try (var search = HydrologySearch.openStructureLocate(world.level, world.hydrology, () -> false)) {
			world.context.preset = TestContexts.withRules(preset, WorldRules.STRUCTURE_PLACES - 1);
			var old = new StartChecks(world.level, world.context, generator, world.random, StructureLocateWorld.SEED, Set.of());
			world.context.preset = TestContexts.withRules(preset, WorldRules.CURRENT);
			var current = new StartChecks(world.level, world.context, generator, world.random, StructureLocateWorld.SEED, Set.of());
			assertFalse(old.biomeCanFit(ruins, place));
			assertTrue(current.biomeCanFit(ruins, place));
			questions.clear();
			assertFalse(current.pass(ruins, place));
			assertEquals(9, questions.size(), "one first place and eight surface biomes");
			var offsets = new LinkedHashSet<BlockPos>();
			for (var question : questions.subList(1, 9)) offsets.add(question.atY(0));
			for (int dz : new int[] {-32, 0, 32}) {
				for (int dx : new int[] {-32, 0, 32}) {
					if (dx != 0 || dz != 0) assertTrue(offsets.contains(new BlockPos(dx, 0, dz)));
				}
			}
			source.cornerFits = true;
			assertTrue(current.pass(ruins, place), "the far corner can admit a start outside the first biome");
		} finally {
			world.context.preset = preset;
		}
	}

	@Test
	void everyStructureOfTheGamePassesWhereItsOwnChecksPass() {
		var possible = world.generator.getBiomeSource().possibleBiomes();
		var structures = new ArrayList<>(world.registries.registryOrThrow(Registries.STRUCTURE).holders()
			.filter(structure -> structure.value().biomes().stream().anyMatch(possible::contains)).toList());
		assertTrue(structures.size() > 25);
		int starts = 0;
		for (boolean decided : new boolean[] {false, true}) {
			world.use();
			world.hydrology.decided = decided;
			for (int i = 0; i < 12; i++) {
				// Each place in another tile, and other structures first, which are then judged before the tile is made.
				var place = new ChunkPos(1500 + 97 * i, 1500 - 61 * i);
				Collections.rotate(structures, 5);
				try (var search = HydrologySearch.openStructureLocate(world.level, world.hydrology, () -> false);
						var land = decided ? null : HydrologySearch.readLand()) {
					var checks = new StartChecks(world.level, world.context, world.generator, world.random, StructureLocateWorld.SEED,
						StartChecks.OTHER_MODS_START_IN_ONE_COLUMN);
					Map<Holder<Structure>, Boolean> passed = new LinkedHashMap<>();
					for (var structure : structures) passed.put(structure, checks.pass(structure.value(), place));
					for (var structure : structures) {
						boolean start = world.gameChecks(structure.value(), place);
						assertEquals(start, passed.get(structure), () -> structure + " in " + place);
						if (start) starts++;
					}
				}
			}
		}
		assertTrue(starts > 50, "too few structures start in these places");
	}

	@Test
	void noBiomeOfATileIsMissingBeforeTheTileIsMade() {
		world.use();
		int beaches = 0, waters = 0, changed = 0;
		for (BlockPos corner : coastalTiles(4)) {
			try (var search = HydrologySearch.openStructureLocate(world.level, world.hydrology, () -> false)) {
				var columns = columnBiomes(world.random.sampler());
				Map<BlockPos, Set<Holder<Biome>>> foreseen = new LinkedHashMap<>(), unfiltered = new LinkedHashMap<>();
				int tilesMade = world.hydrology.tiles.get();
				for (int x = 0; x < TILE_BLOCKS; x += 12) {
					for (int z = 0; z < TILE_BLOCKS; z += 12) {
						var column = corner.offset(x, 0, z);
						foreseen.put(column, new LinkedHashSet<>(columns.at(column.getX(), column.getZ())));
						try (var terrain = HydrologySearch.readUnfiltered()) {
							unfiltered.put(column, everyHeight(column));
						}
					}
				}
				assertEquals(tilesMade, world.hydrology.tiles.get());

				var tiles = world.context.cache;
				var tile = tiles.provideAtChunk(corner.getX() >> 4, corner.getZ() >> 4);
				for (var column : foreseen.keySet()) {
					Set<Holder<Biome>> generated = everyHeight(column);
					assertTrue(foreseen.get(column).containsAll(generated), () -> "the tile has other biomes at " + column);
					assertTrue(columnBiomes(world.random.sampler()).at(column.getX(), column.getZ()).containsAll(generated));
					if (!unfiltered.get(column).containsAll(generated)) changed++;
					Cell cell = tile.lookup(column.getX() & ~3, column.getZ() & ~3);
					if (cell.terrain == TerrainType.BEACH) beaches++;
					if (cell.terrain.isRiver() || cell.terrain.isLake()) waters++;
				}
			}
		}
		assertTrue(beaches > 0 && waters > 0 && changed > 0, beaches + " beaches, " + waters + " rivers and lakes, " + changed + " changed");
	}

	@Test
	void bothBiomesCountWhereTwoFitEquallyWell() {
		world.use();
		// The coast of a cold forest, with the continentalness that RTF gives to many beaches.
		var climate = new Climate.Sampler(DensityFunctions.constant(-0.7), DensityFunctions.constant(0.6),
			DensityFunctions.constant(Continentalness.COAST.max()), DensityFunctions.constant(0.0), world.random.sampler().depth(),
			DensityFunctions.constant(-0.15), List.of());
		var biomes = world.registries.registryOrThrow(Registries.BIOME);
		var both = List.of(biomes.getHolderOrThrow(Biomes.SNOWY_BEACH), biomes.getHolderOrThrow(Biomes.TAIGA));
		try (var search = HydrologySearch.openStructureLocate(world.level, world.hydrology, () -> false)) {
			assertTrue(columnBiomes(climate).at(0, 0).containsAll(both));
			try (var land = HydrologySearch.readLand()) {
				assertTrue(columnBiomes(climate).at(0, 0).containsAll(both));
			}
		}
		assertEquals(0, world.hydrology.tiles.get());
	}

	private static ColumnBiomes columnBiomes(Climate.Sampler climate) {
		return new ColumnBiomes(world.generator, climate, world.context);
	}

	private static Set<Holder<Biome>> everyHeight(BlockPos column) {
		Set<Holder<Biome>> biomes = new LinkedHashSet<>();
		for (int quartY = QuartPos.fromBlock(world.level.getMinBuildHeight()); quartY <= QuartPos.fromBlock(world.level.getMaxBuildHeight()); quartY++) {
			biomes.add(world.generator.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(column.getX()), quartY, QuartPos.fromBlock(column.getZ()),
				world.random.sampler()));
		}
		return biomes;
	}

	/** Tiles with a coast in their middle, with rivers and lakes of the hydrology in them. */
	private static List<BlockPos> coastalTiles(int count) {
		List<BlockPos> tiles = new ArrayList<>();
		try (var search = HydrologySearch.openStructureLocate(world.level, world.hydrology, () -> false); var terrain = HydrologySearch.readUnfiltered()) {
			for (int z = 0; tiles.size() < count; z += 2 * TILE_BLOCKS) {
				for (int x = 0; x < 1024 && tiles.size() < count; x += TILE_BLOCKS) {
					var cell = new Cell();
					world.context.lookup.applyCell(cell, x + TILE_BLOCKS / 2, z + TILE_BLOCKS / 2, false);
					if (cell.terrain.isCoast()) tiles.add(new BlockPos(x, 0, z));
				}
			}
		}
		return tiles;
	}
}
