package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.SurfaceRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceMaterial;

class FluvialSurfaceRuleTest {
	private static final int UNITS = 256;
	private static final int SPACING = 8;
	private static final int X = 400;
	private static final int GORGE_Z = 512;
	private static final int TREAD_Z = 413;
	private static final double JOIN_HEIGHT = 150.25;
	private static final Levels LEVELS = new Levels(UNITS, 64);

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void aDirtFaceKeepsItsGrassCapAndRockWhileDressingOnlyTheExposedEarth() {
		var dirt = Blocks.DIRT.defaultBlockState();
		var turf = Blocks.GRASS_BLOCK.defaultBlockState();
		var stone = Blocks.STONE.defaultBlockState();
		var rule = new FluvialSurfaceRule((x, y, z) -> y == 83 ? turf : y == 81 ? stone : dirt,
			stone, new RealisticFluvialOverlay(List.of(), UNITS), LEVELS, (cell, x, z) -> {
				cell.height = LEVELS.scale(83);
				cell.fluvialFlags = Cell.BLUFF;
				cell.fluvialClass = ColumnClass.earthFace(3);
			});
		assertSame(turf, rule.tryApply(1, 83, 3));
		assertTrue(rule.tryApply(1, 82, 3) != dirt);
		assertSame(stone, rule.tryApply(1, 81, 3));
		assertSame(dirt, rule.tryApply(1, 80, 3));
	}

	@Test
	void aLevelBankKeepsPocketsOfSoilOnlyJustBelowTheTurf() {
		var preset = TestContexts.preset();
		var old = new Levels(TestContexts.withRules(preset, WorldRules.RIVER_FACE_COVER));
		var now = new Levels(TestContexts.withRules(preset, WorldRules.BANK_SOIL_DEPTH));
		var turf = Blocks.GRASS_BLOCK.defaultBlockState();
		var dirt = Blocks.DIRT.defaultBlockState();
		var stone = Blocks.STONE.defaultBlockState();
		SurfaceRules.SurfaceRule base = (x, y, z) -> y == 83 ? turf : y == 81 ? stone : dirt;
		FluvialSurfaceRule.ColumnReader bank = (cell, x, z) -> {
			cell.height = now.scale(83) + now.unit * .25F;
			cell.fluvialFlags = Cell.BLUFF | Cell.RIVER_SURFACE;
			cell.fluvialClass = ColumnClass.earthFace(4);
			cell.fluvialLandform = FluvialLandform.BANK;
			cell.biome = z == 0 ? BiomeType.GRASSLAND : BiomeType.TUNDRA;
		};
		var legacy = new FluvialSurfaceRule(base, stone, null, old, bank);
		var trial = new FluvialSurfaceRule(base, stone, null, now, bank);
		int pockets = 0, rock = 0;
		for (int x = -64; x < 64; x++) {
			for (int z = 0; z <= 1; z++) {
				for (int y = 83; y >= 79; y--) {
					var was = legacy.tryApply(x, y, z);
					var exposed = trial.tryApply(x, y, z);
					if (z == 0 && y == 82 && was == stone && exposed == dirt) pockets++;
					else {
						assertSame(was, exposed, "snow, cap, gravel, existing rock and deeper face");
						if (z == 0 && y == 82 && exposed == stone) rock++;
					}
				}
			}
		}
		assertTrue(pockets > 0 && rock > 0);
	}

	@Test
	void aWholeColumnReadsOneFaceAndUnderwaterSandDoesNotAskForTheBankBiome() {
		var registry = biomes(List.of(Biomes.PLAINS, Biomes.WOODED_BADLANDS, Biomes.SNOWY_BEACH));
		int[] reads = new int[2];
		var stone = Blocks.STONE.defaultBlockState();
		var rule = new FluvialSurfaceRule((x, y, z) -> y == 81 ? Blocks.BEDROCK.defaultBlockState()
			: y == 80 ? Blocks.SNOW_BLOCK.defaultBlockState() : stone, stone, new RealisticFluvialOverlay(List.of(), UNITS),
			LEVELS, (cell, x, z) -> {
				reads[0]++;
				cell.height = LEVELS.scale(81);
				cell.fluvialFlags = Cell.RIVER_SURFACE;
				cell.fluvialReach = RiverDeposit.DESERT;
				cell.fluvialClass = ColumnClass.of(0, 0, 0, 1);
				cell.fluvialLandform = x == 0 ? FluvialLandform.CHANNEL : FluvialLandform.BANK;
				cell.fluvialWaterLevel = x == 0 ? LEVELS.scale(85) : 0;
			}, null, pos -> {
				reads[1]++;
				return registry.getHolderOrThrow(Biomes.PLAINS);
			});
		for (int x = 0; x < 2; x++) {
			assertTrue(rule.tryApply(x, 81, 0).is(Blocks.BEDROCK));
			assertTrue(rule.tryApply(x, 80, 0).is(x == 0 ? Blocks.SANDSTONE : Blocks.SNOW_BLOCK));
			for (int y = 79; y >= 0; y--) assertSame(stone, rule.tryApply(x, y, 0));
			assertEquals(x + 1, reads[0]);
			assertEquals(x, reads[1]);
		}
	}

	@Test
	void joinedGorgeUsesEachWorldHeight() throws ReflectiveOperationException {
		checkProfile(GORGE_Z, true);
	}

	@Test
	void joinedRiserUsesEachWorldHeight() throws ReflectiveOperationException {
		checkProfile(TREAD_Z, false);
	}

	@Test
	void exactMaterialsUseTheFloorBiome() {
		var keys = List.of(Biomes.DESERT, Biomes.WOODED_BADLANDS, Biomes.SNOWY_PLAINS, Biomes.MANGROVE_SWAMP,
			Biomes.PLAINS, Biomes.SNOWY_BEACH);
		var biomes = biomes(keys);
		var materials = List.of(Material.BED_GRAVEL, Material.TERRACE_GRAVEL, Material.COLLUVIAL_SLOPE,
			Material.ALLUVIAL_PLAIN, Material.OXBOW_WETLAND, Material.WETLAND_MUD);
		Block[][] expected = {
			{ Blocks.SAND, Blocks.SAND, Blocks.SANDSTONE, Blocks.SAND, Blocks.SAND, Blocks.CLAY },
			{ Blocks.RED_SAND, Blocks.RED_SAND, Blocks.TERRACOTTA, Blocks.RED_SAND, Blocks.RED_SAND, Blocks.CLAY },
			{ Blocks.GRAVEL, Blocks.GRAVEL, Blocks.STONE, Blocks.GRAVEL, Blocks.GRAVEL, Blocks.CLAY },
			{ Blocks.CLAY, Blocks.SAND, Blocks.MUD, Blocks.MUD, Blocks.CLAY, Blocks.MUD },
			{ Blocks.GRAVEL, Blocks.SAND, Blocks.COARSE_DIRT, Blocks.DIRT, Blocks.CLAY, Blocks.MUD },
			{ Blocks.SAND, Blocks.SAND, Blocks.SAND, Blocks.SAND, Blocks.SAND, Blocks.SAND }
		};
		int floor = 100;
		BlockState ordinary = Blocks.GRASS_BLOCK.defaultBlockState();
		var chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
		var rule = new FluvialSurfaceRule((x, y, z) -> ordinary, Blocks.STONE.defaultBlockState(),
			new RealisticFluvialOverlay(List.of(), UNITS), LEVELS, (cell, x, z) -> {
				cell.height = LEVELS.scale(floor);
				Material material = materials.get(z);
				WetKind wet = switch (material) {
					case BED_GRAVEL -> WetKind.RIVER;
					case WETLAND_MUD -> WetKind.WETLAND;
					default -> WetKind.DRY;
				};
				cell.fluvialLandform = switch (wet) {
					case RIVER -> FluvialLandform.CHANNEL;
					case WETLAND -> FluvialLandform.LAKE;
					default -> FluvialLandform.FLOODPLAIN;
				};
				int water = wet == WetKind.DRY ? Round6Contracts.NO_Y : floor + 1;
				cell.fluvialBlock = new BlockFacts.Column(x, z, floor, water, wet, material, 2, 0, false, 0, null, List.of());
			}, chunk, pos -> {
				assertEquals(floor, pos.getY());
				return biomes.getHolderOrThrow(keys.get(pos.getX()));
			});
		for (int x = 0; x < keys.size(); x++) {
			for (int z = 0; z < materials.size(); z++) {
				Material material = materials.get(z);
				String column = keys.get(x) + " " + material;
				BlockState palette = expected[x][z].defaultBlockState();
				boolean keepsSurface = material == Material.ALLUVIAL_PLAIN || material == Material.OXBOW_WETLAND
					|| material == Material.TERRACE_GRAVEL;
				assertSame(keepsSurface ? ordinary : palette, rule.tryApply(x, floor, z), column + " exposed top");
				assertSame(palette, rule.tryApply(x, floor - 1, z), column + " second block");
				assertSame(ordinary, rule.tryApply(x, floor - 2, z), column + " below the span");
				if (keepsSurface) {
					chunk.setBlockState(new BlockPos(x, floor + 1, z), Blocks.WATER.defaultBlockState(), false);
					assertSame(palette, rule.tryApply(x, floor, z), column + " submerged top");
				}
			}
		}
	}

	@Test
	void aDryLooseSlopeKeepsItsBankBlockUnderAir() {
		var biomes = biomes(List.of(Biomes.PLAINS, Biomes.WOODED_BADLANDS, Biomes.SNOWY_BEACH));
		var chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
		var rule = new FluvialSurfaceRule((x, y, z) -> Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.STONE.defaultBlockState(),
			new RealisticFluvialOverlay(List.of(), UNITS), LEVELS, (cell, x, z) -> {
				cell.height = LEVELS.scale(80);
				cell.fluvialFlags = Cell.RIVER_SURFACE;
				cell.fluvialBlock = new BlockFacts.Column(x, z, 80, Round6Contracts.NO_Y, WetKind.DRY,
					x == 0 ? Material.TALUS : Material.COLLUVIAL_SLOPE, 1, Long.MAX_VALUE, false, Round6Contracts.NO_KEY,
					null, List.of(), List.of(), false, true);
			}, chunk, pos -> biomes.getHolderOrThrow(Biomes.PLAINS));
		for (int x = 0; x < 2; x++) assertTrue(rule.tryApply(x, 80, 0).is(Blocks.COARSE_DIRT));
	}

	@Test
	void aDryTreadUsesItsRemainingCoverAcrossTheChunkEdge() throws ReflectiveOperationException {
		var read = new ReadParameters();
		read.riverSurface = read.riverTable = read.c4Hydraulics = true;
		var h = new StoredForm.Header(StoredForm.VERSION, 0, 0, SPACING, StoredForm.TILE, StoredForm.TILE, 62, read);
		int n = StoredForm.EDGE * StoredForm.EDGE;
		byte[] flags = new byte[n], cover = new byte[n];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		Arrays.fill(cover, (byte) (2 / StoredForm.ALLUVIUM_QUANTUM));
		var tile = new StoredForm.Tile(0, 0, new short[n], null, flags, null, null, cover, null);
		var table = RiverTable.of(new int[]{0}, new float[0], new float[0], new byte[RiverTable.Column.ISLAND2_AT.ordinal()][0],
			new int[0], new byte[0], new byte[0]);
		var form = new StoredForm(h, new StoredForm.Tile[]{tile}, vectors(false, 1).withTable(table));
		var rows = new ArrayList<BlockFacts.Column>();
		for (int z : new int[]{8, 9}) rows.add(new BlockFacts.Column(15, z, 80, Round6Contracts.NO_Y,
			WetKind.DRY, Material.TERRACE_GRAVEL, 1, 7, false, 7, null, List.of()));
		try (var reader = new FluvialReader(form.withBlockFacts(BlockFacts.of(rows)))) {
			var overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(reader, 0, 0, 1023, 1023)), UNITS);
			var biomes = biomes(List.of(Biomes.PLAINS, Biomes.WOODED_BADLANDS, Biomes.SNOWY_BEACH));
			var chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
			FluvialSurfaceRule.ColumnReader columns = (cell, x, z) -> {
				cell.height = LEVELS.scale(x == 16 ? 78 : z == 8 ? 80 : 81);
				overlay.compose(cell, x, z);
			};
			var neighbour = new Cell();
			columns.read(neighbour, 16, 8);
			assertEquals(78, LEVELS.scale(neighbour.height));
			var rule = new FluvialSurfaceRule((x, y, z) -> (y == 80 ? Blocks.GRASS_BLOCK : Blocks.STONE).defaultBlockState(),
				Blocks.STONE.defaultBlockState(), overlay, LEVELS, columns, chunk, p -> biomes.getHolderOrThrow(Biomes.PLAINS));
			assertTrue(rule.tryApply(15, 80, 8).is(Blocks.GRASS_BLOCK));
			assertTrue(rule.tryApply(15, 79, 8).is(Blocks.SAND));
			assertTrue(rule.tryApply(15, 78, 8).is(Blocks.STONE));
			assertTrue(rule.tryApply(15, 79, 9).is(Blocks.STONE), "a one-block cut consumed the extra cover");
			assertEquals(1, reader.exactColumn(15, 8).materialDepth(), "stored rows stay independent of the local ground");
		}
	}

	@Test
	void exposedTemperateTerraceKeepsBiomeTopsoilAboveSand() {
		var rule = depositRule(Material.TERRACE_GRAVEL, WetKind.DRY);
		assertSame(Blocks.GRASS_BLOCK.defaultBlockState(), rule.tryApply(0, 100, 0),
			"An exposed dry terrace keeps the plains surface");
		assertSame(Blocks.SAND.defaultBlockState(), rule.tryApply(0, 99, 0),
			"The buried terrace deposit retains its temperate sand");
	}

	@Test
	void temperateAndSwampOxbowsUseClayWhileWetlandsKeepMud() {
		var oxbow = depositRule(Material.OXBOW_WETLAND, WetKind.OXBOW);
		var wetland = depositRule(Material.WETLAND_MUD, WetKind.WETLAND);
		for (int x = 0; x < 2; x++) {
			String biome = x == 0 ? "Plains" : "Swamp";
			assertSame(Blocks.CLAY.defaultBlockState(), oxbow.tryApply(x, 100, 0), biome + " oxbow beds retain fine clay");
			assertSame(Blocks.MUD.defaultBlockState(), wetland.tryApply(x, 100, 0), biome + " wetland mud stays distinct");
		}
	}

	private static FluvialSurfaceRule depositRule(Material material, WetKind wet) {
		var keys = List.of(Biomes.PLAINS, Biomes.SWAMP, Biomes.WOODED_BADLANDS, Biomes.SNOWY_BEACH);
		var biomes = biomes(keys);
		var chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
		boolean dry = wet == WetKind.DRY;
		if (!dry) {
			for (int x = 0; x < 2; x++) chunk.setBlockState(new BlockPos(x, 101, 0), Blocks.WATER.defaultBlockState(), false);
		}
		return new FluvialSurfaceRule((x, y, z) -> Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.STONE.defaultBlockState(),
			new RealisticFluvialOverlay(List.of(), UNITS), LEVELS, (cell, x, z) -> {
				cell.height = LEVELS.scale(100);
				cell.fluvialLandform = dry ? FluvialLandform.FLOODPLAIN : FluvialLandform.LAKE;
				cell.fluvialBlock = new BlockFacts.Column(x, z, 100, dry ? Round6Contracts.NO_Y : 101, wet,
					material, 2, 0, false, 0, null, List.of());
			}, chunk, pos -> biomes.getHolderOrThrow(keys.get(pos.getX())));
	}

	private static MappedRegistry<Biome> biomes(List<ResourceKey<Biome>> keys) {
		var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		var biomes = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		for (var key : keys) biomes.register(key, vanilla.getOrThrow(key).value(), RegistrationInfo.BUILT_IN);
		biomes.freeze();
		biomes.bindTags(Map.of(BiomeTags.IS_BADLANDS, List.of(biomes.getHolderOrThrow(Biomes.WOODED_BADLANDS)),
			BiomeTags.IS_BEACH, List.of(biomes.getHolderOrThrow(Biomes.SNOWY_BEACH))));
		return biomes;
	}

	@Test
	void waterfallPreservesAnExplicitSandBedOnlyAtThePlannedLevel() {
		var biomes = biomes(List.of(Biomes.PLAINS, Biomes.DESERT, Biomes.WOODED_BADLANDS, Biomes.SNOWY_BEACH));
		var chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
		var stone = Blocks.STONE.defaultBlockState();
		var facts = new FluvialWaterPlacement.BedFacts(chunk.getPos(), new RealisticFluvialOverlay(List.of(), UNITS), LEVELS.waterY);
		var plan = new WaterPlan(0, 0);
		for (int x = 0; x < 2; x++) {
			int column = WaterPlan.column(x, 0);
			int water = x == 0 ? 82 : 83;
			facts.record(x, 0, new BlockFacts.Column(x, 0, 80, water, WetKind.RIVER, Material.BED_GRAVEL,
				1, 0, false, 0, null, List.of()));
			plan.setWater(column, 80, 82, FluvialLandform.CHANNEL, WaterColumnType.WATERFALL);
			plan.setProfile(column, new byte[] { WaterPlan.SOURCE, WaterPlan.SOURCE, WaterPlan.FALLING });
			var bed = new BlockPos(x, 80, 0);
			chunk.setBlockState(bed, stone, false);
			chunk.setBlockState(bed.below(), stone, false);
		}
		FluvialWaterPlacement.apply(chunk, null, plan, stone, facts);
		assertTrue(chunk.getBlockState(new BlockPos(0, 83, 0)).is(Blocks.WATER));
		assertSame(stone, chunk.getBlockState(new BlockPos(0, 80, 0)), "Leave the matching bed for the surface rule");
		assertTrue(chunk.getBlockState(new BlockPos(1, 80, 0)).is(Blocks.GRAVEL), "Only the settled top matches");
		var rule = new FluvialSurfaceRule((x, y, z) -> stone, stone, new RealisticFluvialOverlay(List.of(), UNITS),
			LEVELS, (cell, x, z) -> {
				cell.height = LEVELS.scale(80);
				cell.fluvialLandform = FluvialLandform.CHANNEL;
				cell.fluvialBlock = facts.at(WaterPlan.column(x, z));
			}, chunk, pos -> biomes.getHolderOrThrow(Biomes.DESERT));
		assertSame(Blocks.SAND.defaultBlockState(), rule.tryApply(0, 80, 0));
	}

	@Test
	void surveyedBedsKeepNativeWaterAndReachTheBiomeRule() throws ReflectiveOperationException {
		var keys = List.of(Biomes.DESERT, Biomes.WOODED_BADLANDS, Biomes.MANGROVE_SWAMP, Biomes.SNOWY_BEACH, Biomes.PLAINS);
		var biomes = biomes(keys);
		var expected = List.of(Blocks.SAND, Blocks.RED_SAND, Blocks.CLAY, Blocks.SAND, Blocks.GRAVEL);
		int z = 500;
		var form = form(z, true, false);
		var nativeReader = new FluvialReader(form);
		var rows = new java.util.ArrayList<BlockFacts.Column>();
		var sampled = new BlockSample();
		for (int i = 0; i < keys.size(); i++) {
			nativeReader.sample(X + i, z, 145, sampled);
			assertEquals(BlockSample.CHANNEL, sampled.landform);
			int bed = LEVELS.scale((float) (sampled.height / UNITS));
			int water = WaterSurfaceResolver.topBlock((float) (sampled.water / UNITS), LEVELS);
			rows.add(new BlockFacts.Column(X + i, z, bed, water, WetKind.RIVER, Material.BASE, 0, Round6Contracts.NO_KEY,
				false, 0, new BlockFacts.Section(water + 1, bed, 6, 6), List.of(), true));
		}
		var dressed = SurfaceMaterial.finish(form, null, rows, (x, atZ) -> 145, null, SolveControl.NONE);
		var reader = new FluvialReader(form.withBlockFacts(BlockFacts.of(dressed)));
		var overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(reader, 0, 0, 1000, 1000)), UNITS);
		FluvialSurfaceRule.ColumnReader columns = (cell, x, atZ) -> {
			cell.height = 145F / UNITS;
			overlay.compose(cell, x, atZ);
		};
		var chunk = new ProtoChunk(new ChunkPos(X >> 4, z >> 4), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
		var stone = Blocks.STONE.defaultBlockState();
		var facts = new FluvialWaterPlacement.BedFacts(chunk.getPos(), overlay, LEVELS.waterY);
		var plan = new WaterPlan(X, z & ~15);
		for (int i = 0; i < rows.size(); i++) {
			var row = rows.get(i);
			var cell = new Cell();
			columns.read(cell, row.x(), z);
			nativeReader.sample(row.x(), z, 145, sampled);
			assertEquals((float) (sampled.height / UNITS), cell.height);
			assertEquals(row.waterTopY(), WaterSurfaceResolver.surfaceY(cell, LEVELS));
			// List indexing and coordinate lookup decode the packed row independently.
			var dressedColumn = dressed.get(i);
			assertEquals(dressedColumn, cell.fluvialBlock);
			assertEquals(dressedColumn.hashCode(), cell.fluvialBlock.hashCode());
			assertTrue(cell.fluvialBlock.sectionOnly());
			assertEquals(Material.BED_GRAVEL, cell.fluvialBlock.material());
			assertEquals(1, cell.fluvialBlock.layers().size());
			cell.fluvialWaterLevel = (row.waterTopY() + 1F) / UNITS;
			assertEquals(row.waterTopY() + 1, WaterSurfaceResolver.surfaceY(cell, LEVELS));
			int index = WaterPlan.column(i, z & 15);
			facts.record(row.x(), z, cell.fluvialBlock);
			assertSame(cell.fluvialBlock, facts.at(index));
			plan.setWater(index, row.solidTopY(), row.waterTopY(), FluvialLandform.CHANNEL, WaterColumnType.STILL);
			byte[] profile = new byte[row.waterTopY() - row.solidTopY() + (i == 0 ? 1 : 0)];
			Arrays.fill(profile, WaterPlan.SOURCE);
			if (i == 0) profile[profile.length - 1] = WaterPlan.FALLING;
			plan.setProfile(index, profile);
			var pos = new BlockPos(row.x(), row.solidTopY(), z);
			chunk.setBlockState(pos, stone, false);
			chunk.setBlockState(pos.below(), stone, false);
		}
		FluvialWaterPlacement.apply(chunk, null, plan, stone, facts);
		var rule = new FluvialSurfaceRule((x, y, atZ) -> stone, stone, overlay, LEVELS, columns, chunk,
			pos -> biomes.getHolderOrThrow(keys.get(pos.getX() - X)));
		for (int i = 0; i < rows.size(); i++) {
			var row = rows.get(i);
			var pos = new BlockPos(row.x(), row.solidTopY(), z);
			assertSame(stone, chunk.getBlockState(pos));
			assertTrue(chunk.getBlockState(pos.above()).is(Blocks.WATER));
			assertSame(expected.get(i).defaultBlockState(), rule.tryApply(row.x(), pos.getY(), z), keys.get(i).toString());
			assertSame(stone, rule.tryApply(row.x(), pos.getY() - 1, z));
		}
	}

	@Test
	void riverBedsWithoutFactsFollowTheBiomeWhereTheStoredLandmassSaysSo() throws ReflectiveOperationException {
		var keys = List.of(Biomes.DESERT, Biomes.WOODED_BADLANDS, Biomes.MANGROVE_SWAMP, Biomes.SNOWY_BEACH, Biomes.PLAINS);
		var biomes = biomes(keys);
		var beds = List.of(Blocks.SAND, Blocks.RED_SAND, Blocks.CLAY, Blocks.SAND, Blocks.GRAVEL);
		var stone = Blocks.STONE.defaultBlockState();
		int z = 500, river = WaterPlan.column(0, z & 15), lake = WaterPlan.column(1, z & 15);
		for (boolean stored : new boolean[] {false, true}) {
			var form = form(z, true, false);
			form.header.read.biomeRiverBeds = stored;
			var overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(new FluvialReader(form), 0, 0, 1000, 1000)), UNITS);
			for (int i = 0; i < keys.size(); i++) {
				var chunk = new ProtoChunk(new ChunkPos(X >> 4, z >> 4), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
				var plan = new WaterPlan(X, z & ~15);
				for (int column : new int[] {river, lake}) {
					plan.setWater(column, 80, 82, column == river ? FluvialLandform.CHANNEL : FluvialLandform.LAKE, WaterColumnType.STILL);
					plan.setProfile(column, new byte[] {WaterPlan.SOURCE, WaterPlan.SOURCE});
					for (int y = 79; y <= 80; y++) chunk.setBlockState(new BlockPos(X + column % 16, y, z), stone, false);
				}
				var biome = biomes.getHolderOrThrow(keys.get(i));
				FluvialWaterPlacement.apply(chunk, new BiomeManager((x, y, atZ) -> biome, 0L), plan, stone,
					new FluvialWaterPlacement.BedFacts(chunk.getPos(), overlay, LEVELS.waterY));
				String where = keys.get(i) + (stored ? "" : " in a landmass stored without the rule");
				assertSame(stored ? beds.get(i) : Blocks.GRAVEL, chunk.getBlockState(new BlockPos(X, 80, z)).getBlock(), where);
				assertSame(Blocks.GRAVEL, chunk.getBlockState(new BlockPos(X + 1, 80, z)).getBlock(), "the lake in " + where);
			}
		}
	}

	private static void checkProfile(int z, boolean gorge) throws ReflectiveOperationException {
		double raw = gorge ? 145 : 112;
		FluvialReader usual = reader(z, gorge, false);
		BlockSample before = new BlockSample();
		usual.sample(X, z, raw, before);
		assertTrue(before.height < 141, "the exposed hard layer needs the final join height");
		if (!gorge) {
			assertTrue(before.height > raw && before.terraceLevel == 1, "the upper riser already lifts the unjoined ground");
			usual.sample(X, z - 2, raw, before);
			assertEquals(0, before.terraceLevel, "the lower side of the riser is off the tread");
		}

		FluvialReader joined = reader(z, gorge, true);
		int max = (joined.header().width - 1) * SPACING;
		var overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(joined, 0, 0, max, max)), UNITS);
		FluvialSurfaceRule.ColumnReader columns = (cell, x, atZ) -> {
			cell.height = (float) (raw / UNITS);
			overlay.compose(cell, x, atZ);
		};
		Cell column = new Cell();
		columns.read(column, X, z);
		assertEquals(150, WaterSurfaceResolver.floorY(column, LEVELS), "final sparse height");
		assertEquals(gorge, column.fluvialGorgeWall, "composed gorge mark");
		assertEquals(gorge ? 0 : 1, column.fluvialTerraceLevel, "composed terrace level");

		BlockState rock = Blocks.STONE.defaultBlockState();
		BlockState ordinary = Blocks.DIRT.defaultBlockState();
		var surface = new FluvialSurfaceRule((x, y, atZ) -> ordinary, rock, overlay, LEVELS, columns);
		// These mid-layer heights stay in layers 23, 24 and 26 throughout the phase shift.
		// Their hash shares are about 0.014, 0.792 and 0.320. The fixture's hard share is about 0.5.
		assertSame(rock, surface.tryApply(X, 141, z), "hard layer on the final face");
		assertSame(ordinary, surface.tryApply(X, 147, z), "soft layer on the same face");
		assertSame(ordinary, surface.tryApply(X, 159, z), "hard layer above the final ground");
		assertSame(ordinary, surface.tryApply(X, 99, z), "hard layer below the exposed face");
		assertSame(ordinary, surface.tryApply(X, 141, z + 1), "adjacent column uses its own profile");
	}

	private static FluvialReader reader(int z, boolean gorge, boolean join) throws ReflectiveOperationException {
		return new FluvialReader(form(z, gorge, join));
	}

	private static StoredForm form(int z, boolean gorge, boolean join) throws ReflectiveOperationException {
		int nodes = StoredForm.TILE;
		int size = StoredForm.EDGE * StoredForm.EDGE;
		// The ordinary-side switch does not disable the gorge's rock layers.
		var read = new ReadParameters().set("cliffBands", gorge ? "0" : "1");
		var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, SPACING, nodes, nodes, 40, read);
		var flags = new byte[size];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		short[] ground = null;
		byte[] flags2 = null;
		byte[] rock = null;
		if (!gorge) {
			ground = new short[size];
			Arrays.fill(ground, (short) (118 / StoredForm.Z_QUANTUM));
			flags2 = new byte[size];
			int firstTreadRow = 52 + StoredForm.APRON_LO;
			Arrays.fill(flags2, firstTreadRow * StoredForm.EDGE, size, (byte) 1);
			rock = new byte[size];
			Arrays.fill(rock, (byte) 128);
		}
		long key = ((long) z << 32) | (X & 0xffffffffL);
		var joins = join ? new RasterContainer.JoinedColumns(new long[] { key }, new double[] { JOIN_HEIGHT }) : null;
		var raster = new RasterContainer.Tile(new short[size], flags, ground, null, rock, null, flags2, null, null, joins);
		var tile = StoredFormFiles.toStoredTile(0, 0, raster);
		ChannelVectors vectors = vectors(gorge, nodes * SPACING / ChannelVectors.INDEX_CELL);
		return new StoredForm(header, new StoredForm.Tile[] { tile }, vectors);
	}

	private static ChannelVectors vectors(boolean gorge, int cells) throws ReflectiveOperationException {
		if (!gorge) {
			return ChannelVectors.of(new int[] { 0 }, new float[0], new float[0], new float[0], new float[0], new float[0],
				new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
		}
		int[] offsets = new int[cells * cells + 1];
		Arrays.setAll(offsets, i -> i);
		ChannelVectors reach = ChannelVectors.of(new int[] { 0, 2 }, new float[] { 200, 800 }, new float[] { 500, 500 },
			new float[] { 100, 99 }, new float[] { 4, 4 }, new float[] { 12, 12 }, new int[] { 1 }, new int[] { -1 },
			new byte[] { ChannelVectors.END_OCEAN }, new float[0], new int[0], 0, 0, cells, cells, offsets, new int[cells * cells]);
		var coreAccess = Class.forName(StoredFormFiles.class.getPackageName() + ".StoredFormCoreAccess");
		Method withShoulder = coreAccess.getDeclaredMethod("withShoulder", ChannelVectors.class, float[].class);
		withShoulder.setAccessible(true);
		return (ChannelVectors) withShoulder.invoke(null, reach, new float[] { 132, 132 });
	}
}
