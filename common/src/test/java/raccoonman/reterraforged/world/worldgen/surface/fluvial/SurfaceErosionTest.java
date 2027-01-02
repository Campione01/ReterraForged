package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.JsonOps;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import raccoonman.reterraforged.concurrent.SimpleResource;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SurfaceSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TestTiles;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Steepness;
import raccoonman.reterraforged.world.worldgen.feature.ColumnDecorator;
import raccoonman.reterraforged.world.worldgen.feature.DecorateSnowTestAccess;
import raccoonman.reterraforged.world.worldgen.feature.SnowErosion;
import raccoonman.reterraforged.world.worldgen.feature.SurfaceErosion;
import raccoonman.reterraforged.world.worldgen.hydrology.PresetFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.surface.RockBeds;

/** Every row of the surface page, from the preset's value to the blocks of a generated chunk. */
@SuppressWarnings("deprecation")
class SurfaceErosionTest {
	/** Rock counts from this depth to that of {@link #DEPTH}. */
	private static final int SOIL = 3, DEPTH = 32;
	// The noise adds up to this much to a height, in 255ths, and to a slope.
	private static final float HEIGHT_NOISE = 6.0F, SLOPE_NOISE = 3.0F / 255.0F;
	private static final int NEVER = 100_000;
	private static GeneratorContext context;
	private static StrataTerrainFixture terrain;
	private static StrataInputs inputs;
	private static CacheBlockStages stages;
	/** The chunk with the most relief in a part of the default world, of those with sediment on their slopes. */
	private static ChunkPos pos;
	private static List<Column> columns;
	private static int line;
	private static float middleSlope;

	/** A column whose ground can be eroded, with the blocks from its top down as the surface rules leave them. */
	private record Column(int x, int z, int top, float height, float slope, float sediment, List<BlockState> blocks) {}

	@BeforeAll
	static void generate() throws Exception {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.SURFACE_SETTINGS);
		context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, true);
		preset.miscellaneous().erosionDecorator = false;
		terrain = new StrataTerrainFixture(context);
		inputs = new StrataInputs(context, terrain.randomState);
		stages = new CacheBlockStages(context, terrain, inputs);
		pos = slidingGround(new ChunkPos(-144, -196));
		var cells = context.cache.provideAtChunk(pos.x, pos.z).getChunkReader(pos.x, pos.z);
		ProtoChunk chunk = surface();
		columns = new ArrayList<>();
		int covered = 0;
		for (int i = 0; i < 256; i++) {
			int x = pos.getBlockX(i & 15), z = pos.getBlockZ(i >> 4), top = top(chunk, x, z);
			Cell cell = cells.getCell(x, z);
			if (cell.terrain.isRiver() || cell.terrain.isWetland() || top < context.levels.waterY) continue;
			var blocks = blocks(chunk, x, z, top);
			if (!blocks.getFirst().is(RTFBlockTags.ERODIBLE)) continue;
			if (top > context.levels.scale(cell.height)) {
				covered++;
				continue;
			}
			columns.add(new Column(x, z, top, cell.height * 255, cell.gradient, cell.sediment * 256, blocks));
		}
		System.out.printf("[erosion] chunk %s: %d columns with soil, %d more stand above their cell%n", pos, columns.size(), covered);
		assertTrue(columns.size() > 150, columns.size() + " columns");
		// Half the noise above the middle, so that some ground is surely above the line and some surely below it.
		line = (int) (columns.stream().map(Column::height).sorted().toList().get(columns.size() / 2) + HEIGHT_NOISE / 2);
		middleSlope = columns.stream().map(Column::slope).sorted().toList().get(columns.size() / 2);
	}

	@AfterAll
	static void restore() {
		if (inputs != null) inputs.close();
	}

	@BeforeEach
	void nothingErodes() {
		var erosion = erosion();
		erosion.rockVariance = erosion.dirtVariance = 0;
		erosion.rockMin = erosion.dirtMin = NEVER;
		erosion.rockSteepness = erosion.dirtSteepness = erosion.screeSteepness = NEVER;
		context.preset.miscellaneous().plainStoneErosion = context.preset.miscellaneous().naturalSnowDecorator = false;
	}

	@Test
	void aboveRockMinTheRockComesToTheTop() {
		erosion().rockMin = line;
		int bare = 0, green = 0;
		var chunk = eroded();
		for (Column column : columns) {
			if (column.height > erosion().rockMin) {
				assertRock(chunk, column, false);
				bare++;
			} else if (column.height + HEIGHT_NOISE <= erosion().rockMin) {
				assertUntouched(chunk, column);
				green++;
			}
		}
		assertTrue(bare > 20 && green > 20, bare + " bare, " + green + " green");
	}

	@Test
	void rockVarianceRaisesTheLineUnevenly() {
		erosion().rockMin = line;
		int even = bare(eroded());
		erosion().rockVariance = 255;
		var chunk = eroded();
		int bare = bare(chunk);
		assertTrue(bare < even, bare + " bare columns, " + even + " without the variance");
		for (Column column : columns) {
			float raised = 255 * ColumnDecorator.sampleNoise(column.x, column.z, erosion().rockVariance, erosion().rockMin);
			if (column.height > raised + 0.01F) assertRock(chunk, column, false);
			else if (column.height + HEIGHT_NOISE < raised) assertUntouched(chunk, column);
		}
	}

	@Test
	void steeperThanRockSteepnessIsRock() {
		erosion().rockSteepness = middleSlope;
		int bare = 0, green = 0;
		var chunk = eroded();
		for (Column column : columns) {
			if (column.slope > middleSlope) {
				assertRock(chunk, column, false);
				bare++;
			} else if (column.slope + SLOPE_NOISE <= middleSlope) {
				assertUntouched(chunk, column);
				green++;
			}
		}
		assertTrue(bare > 20 && green > 20, bare + " bare, " + green + " green");
	}

	@Test
	void highGroundSteeperThanDirtSteepnessIsCoarseDirt() {
		erosion().dirtMin = 0;
		erosion().dirtSteepness = middleSlope;
		int dirt = 0, green = 0;
		var chunk = eroded();
		for (Column column : columns) {
			if (column.slope > middleSlope) {
				dirt += assertDirt(chunk, column);
			} else if (column.slope + SLOPE_NOISE <= middleSlope) {
				assertUntouched(chunk, column);
				green++;
			}
		}
		assertTrue(dirt > 20 && green > 20, dirt + " dirt, " + green + " green");
	}

	@Test
	void steepGroundAboveDirtMinIsCoarseDirtAndTheVarianceRaisesTheLine() {
		erosion().dirtMin = line;
		erosion().dirtSteepness = -1;
		int dirt = 0, green = 0;
		var chunk = eroded();
		for (Column column : columns) {
			if (column.height > line) {
				dirt += assertDirt(chunk, column);
			} else if (column.height + HEIGHT_NOISE <= line) {
				assertUntouched(chunk, column);
				green++;
			}
		}
		assertTrue(dirt > 20 && green > 20, dirt + " dirt, " + green + " green");

		erosion().dirtVariance = 255;
		var uneven = eroded();
		int even = coarse(chunk), left = coarse(uneven);
		assertTrue(left < even, left + " columns of dirt, " + even + " without the variance");
	}

	@Test
	void screeLiesWhereSedimentLiesOnASlope() {
		erosion().screeSteepness = 0.3F;
		int scree = 0, clean = 0;
		var chunk = eroded();
		for (Column column : columns) {
			// More than about half a block of sediment.
			if (column.slope >= 0.3F && column.sediment > 0.55F) {
				assertEquals(Blocks.GRAVEL.defaultBlockState(), block(chunk, column, 0), column.toString());
				assertEquals(Blocks.GRAVEL.defaultBlockState(), block(chunk, column, 1), column.toString());
				assertSameFrom(2, chunk, column);
				scree++;
			} else if (column.slope + SLOPE_NOISE < 0.3F || column.sediment + SLOPE_NOISE <= 0.55F) {
				assertUntouched(chunk, column);
				clean++;
			}
		}
		assertTrue(scree > 5 && clean > 20, scree + " scree, " + clean + " clean");
	}

	@Test
	void dropletPacksIgnoreThePhacelleThresholdInPlacementAndIdentity() {
		var older = context.preset;
		try {
			var preset = context.preset = older.copy();
			preset.miscellaneous().erosionDecorator = true;
			erosion().screeSteepness = 0.4F;
			var original = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow().getAsJsonObject();
			String whole = PresetFingerprints.whole(preset), admission = PresetFingerprints.forAdmission(preset);
			var pack = original.deepCopy();
			var values = pack.getAsJsonObject("surface").getAsJsonObject("erosion");
			values.addProperty("screeValue", 1);
			var decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, pack).getOrThrow();
			assertEquals(0.55F, decoded.surface().erosion().screeValue);
			assertEquals(whole, PresetFingerprints.whole(decoded));
			assertEquals(admission, PresetFingerprints.forAdmission(decoded));
			values.addProperty("screeValue", "unused");
			assertEquals(whole, PresetFingerprints.whole(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, pack).getOrThrow()));

			erosion().screeValue = 1;
			assertEquals(original.toString(), Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow().toString());
			var cell = new Cell();
			cell.height = context.levels.scale(90);
			cell.gradient = 0.5F;
			cell.sediment = 0.003F;
			cell.terrain = TerrainType.FLATS;
			assertEquals(SurfaceErosion.Ground.SCREE, SurfaceErosion.of(context).at(0, 0, cell));
			preset.filters().erosion.phacelle = new FilterSettings.Phacelle();
			cell.sediment = 0.8F;
			assertEquals(SurfaceErosion.Ground.KEEP, SurfaceErosion.of(context).at(0, 0, cell));
			var saved = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow();
			assertEquals(1.0F, Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, saved).getOrThrow().surface().erosion().screeValue);
		} finally {
			context.preset = older;
		}
	}

	@Test
	void screeValueIsOptionalAndSurvivesACopy() {
		var codec = SurfaceSettings.CODEC;
		var json = codec.encodeStart(JsonOps.INSTANCE, TestContexts.preset().surface()).getOrThrow().getAsJsonObject();
		var settings = json.getAsJsonObject("erosion");
		assertFalse(settings.has("screeValue"));
		var original = codec.parse(JsonOps.INSTANCE, json).getOrThrow();
		assertEquals(0.55F, original.erosion().screeValue);
		assertEquals(json.toString(), codec.encodeStart(JsonOps.INSTANCE, original.copy()).getOrThrow().toString());
		settings.addProperty("screeValue", 0.3F);
		var custom = codec.parse(JsonOps.INSTANCE, json).getOrThrow().copy();
		assertEquals(0.3F, custom.erosion().screeValue);
		assertEquals(json, codec.encodeStart(JsonOps.INSTANCE, custom).getOrThrow());
		settings.addProperty("screeValue", -0.1F);
		assertTrue(codec.parse(JsonOps.INSTANCE, json).error().isPresent());
		settings.addProperty("screeValue", 1.1F);
		assertTrue(codec.parse(JsonOps.INSTANCE, json).error().isPresent());
	}

	@Test
	void phacelleNeedsAPositiveDepositAndTheFinishedSlopeAwayFromBanks() {
		var older = context.preset;
		try {
			context.preset = older.copy().forNewWorld();
			context.preset.filters().erosion.phacelle = new FilterSettings.Phacelle();
			context.preset.miscellaneous().erosionDecorator = true;
			int x = pos.getMinBlockX(), z = pos.getMinBlockZ();
			var above = new BlockPos(x, 81, z);
			var top = Blocks.GRASS_BLOCK.defaultBlockState();
			var cell = new Cell();
			cell.terrain = TerrainType.FLATS;
			cell.height = context.levels.scale(90);
			cell.gradient = 0.4F;
			cell.sediment = 0.3F;
			var noise = Noises.white(context.generator.getHeightmap().climate().randomSeed(), 1);
			erosion().screeSteepness = cell.gradient + noise.compute(x, z, 1) * 0.05F;
			erosion().screeValue = cell.sediment + noise.compute(x, z, 2) * 0.05F;
			assertEquals(SurfaceErosion.Ground.KEEP, SurfaceErosion.of(context).at(x, z, cell), "equal deposit");
			erosion().screeValue = Math.nextDown(erosion().screeValue);
			var surface = SurfaceErosion.of(context);
			assertEquals(SurfaceErosion.Ground.SCREE, surface.ground(cell, top, biome(Biomes.PLAINS), above), "equal slope");
			assertEquals(SurfaceErosion.Ground.KEEP, surface.ground(cell, top, biome(Biomes.SNOWY_PLAINS), above));
			cell.fluvialBankBaseHeight = cell.height;
			cell.fluvialBankBaseGradient = 0.1F;
			assertEquals(SurfaceErosion.Ground.SCREE, surface.at(x, z, cell), "deposit follows the finished slope");
			cell.fluvialBankBaseGradient = cell.gradient;
			cell.gradient = 0.1F;
			assertEquals(SurfaceErosion.Ground.KEEP, surface.at(x, z, cell), "a flat finish does not qualify");
			cell.gradient = 0.4F;
			cell.fluvialLandform = FluvialLandform.CHANNEL;
			assertEquals(SurfaceErosion.Ground.KEEP, surface.at(x, z, cell));
			cell.fluvialLandform = FluvialLandform.NONE;
			erosion().rockSteepness = 0.2F;
			surface = SurfaceErosion.of(context);
			assertEquals(SurfaceErosion.Ground.SCREE, surface.at(x, z, cell), "scree covers otherwise exposed rock");
			assertEquals(SurfaceErosion.Ground.SCREE, surface.ground(cell, Blocks.STONE.defaultBlockState(), biome(Biomes.PLAINS), above));
			cell.riverMask = Math.nextDown(1.0F);
			assertEquals(SurfaceErosion.Ground.ROCK, surface.at(x, z, cell), "legacy valley keeps its rock");
			cell.riverMask = 1;
			cell.fluvialLandform = FluvialLandform.BANK;
			cell.fluvialGorgeWall = true;
			assertEquals(SurfaceErosion.Ground.ROCK, surface.at(x, z, cell), "gorge bank keeps its beds");
			cell.fluvialGorgeWall = false;
			assertEquals(SurfaceErosion.Ground.KEEP, surface.at(x, z, cell));
			cell.fluvialLandform = FluvialLandform.NONE;
			erosion().rockSteepness = NEVER;
			erosion().screeValue = 0;
			surface = SurfaceErosion.of(context);
			for (float mark : new float[] { -0.5F, -0.0001F, 0 }) {
				cell.sediment = mark;
				assertEquals(SurfaceErosion.Ground.KEEP, surface.at(x, z, cell), "mark " + mark);
			}
		} finally {
			context.preset = older;
		}
	}

	@Test
	void phacelleKeepsTwoBlocksClearOfFluvialWater() {
		var preset = context.preset.copy().forNewWorld();
		preset.filters().erosion.phacelle = new FilterSettings.Phacelle();
		preset.miscellaneous().erosionDecorator = true;
		preset.surface().erosion().screeSteepness = 0.4F;
		var channel = new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return x == 0; }
			@Override public void mark(Cell cell, float x, float z) { cell.fluvialLandform = FluvialLandform.CHANNEL; }
			@Override public boolean compose(Cell cell, float x, float z) {
				cell.height = 70 / 256F;
				cell.fluvialWaterLevel = 72 / 256F;
				return true;
			}
		};
		var world = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE,
			TestContexts.BATCH_COUNT, false, channel);
		try {
			var surface = SurfaceErosion.of(world);
			var cell = new Cell();
			cell.height = world.levels.scale(80);
			cell.terrain = TerrainType.FLATS;
			cell.sediment = cell.gradient = 1;
			assertEquals(SurfaceErosion.Ground.KEEP, surface.at(2, 0, cell));
			assertEquals(SurfaceErosion.Ground.SCREE, surface.at(3, 0, cell));
		} finally {
			world.close();
		}
	}

	@Test
	void phacelleCoversOnlyTwoBlocksOfBareRockAndLeavesSnowInPlace() {
		context.preset.miscellaneous().erosionDecorator = false;
		var chunk = surface();
		var preset = context.preset.copy().forNewWorld();
		preset.filters().erosion.phacelle = new FilterSettings.Phacelle();
		preset.miscellaneous().erosionDecorator = true;
		preset.miscellaneous().naturalSnowDecorator = true;
		preset.miscellaneous().smoothLayerDecorator = true;
		preset.surface().erosion().rockSteepness = 0.65F;
		preset.surface().erosion().screeSteepness = 0.4F;
		var world = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE,
			TestContexts.BATCH_COUNT, false, null);
		try {
			var marked = columns.subList(0, 5);
			TestTiles.edit(world, tile -> {
				for (var c : marked) {
					Cell cell = tile.lookup(c.x, c.z).reset();
					cell.terrain = TerrainType.MOUNTAINS_1;
					cell.height = world.levels.scale(c.top);
					cell.gradient = 1;
					cell.sediment = 1;
				}
				var bank = marked.get(1);
				tile.lookup(bank.x, bank.z).riverMask = 0.8F;
				var exposed = marked.get(4);
				tile.lookup(exposed.x, exposed.z).sediment = 0;
			});
			var stone = Blocks.GRANITE.defaultBlockState();
			for (var c : marked) {
				for (int i = 0; i < 3; i++) chunk.setBlockState(new BlockPos(c.x, c.top - i, c.z), stone, false);
			}
			var snow = marked.get(2);
			chunk.setBlockState(new BlockPos(snow.x, snow.top, snow.z), Blocks.SNOW_BLOCK.defaultBlockState(), false);
			var exposed = marked.get(4);
			var snowTop = new BlockPos(exposed.x, exposed.top, exposed.z);
			chunk.setBlockState(snowTop, Blocks.SNOW_BLOCK.defaultBlockState(), false);
			var bare = marked.get(3);
			chunk.setBlockState(new BlockPos(bare.x, bare.top, bare.z), Blocks.GRASS_BLOCK.defaultBlockState(), false);
			var warm = rainy(1.4F, 0.1F);
			SurfaceErosion.apply(world, chunk, new BiomeManager((x, y, z) -> warm, 0), stone);
			var hit = marked.getFirst();
			Cell cell = world.cache.provideAtChunk(pos.x, pos.z).lookup(hit.x, hit.z);
			var surface = SurfaceErosion.of(world);
			var above = new BlockPos(hit.x, hit.top + 1, hit.z);
			var material = surface.screeAt(cell, stone, warm, above);
			assertFalse(material.is(Blocks.MOSS_BLOCK));
			assertEquals(material, block(chunk, hit, 0));
			assertEquals(material, block(chunk, hit, 1));
			assertEquals(stone, block(chunk, hit, 2));
			assertEquals(stone, block(chunk, marked.get(1), 0));
			assertTrue(block(chunk, snow, 0).is(Blocks.SNOW_BLOCK));
			assertEquals(SurfaceErosion.Ground.KEEP, surface.ground(cell, stone, biome(Biomes.SNOWY_SLOPES), above));
			assertFalse(SnowErosion.of(world).bares(hit.x, hit.z, cell));
			assertEquals(RockBeds.stoneAt(world, new BlockPos(bare.x, bare.top - 2, bare.z)), block(chunk, bare, 2));
			var dry = world.cache.provideAtChunk(pos.x, pos.z).lookup(exposed.x, exposed.z);
			assertEquals(SurfaceErosion.Ground.ROCK, surface.at(exposed.x, exposed.z, dry));
			assertTrue(chunk.getBlockState(snowTop).is(Blocks.SNOW_BLOCK), "snow stays even without a deposit");
			assertEquals(SurfaceErosion.Ground.KEEP, surface.ground(dry, Blocks.GRASS_BLOCK.defaultBlockState(),
				biome(Biomes.SNOWY_SLOPES), snowTop.above()));
			assertFalse(SnowErosion.of(world).bares(exposed.x, exposed.z, dry));
		} finally {
			world.close();
		}
	}

	@Test
	void withTheNaturalSnowRockAndScreeShowWhereItSnowsButNoCoarseDirt() {
		context.preset.miscellaneous().naturalSnowDecorator = true;
		mixedGround();
		float rocky = erosion().rockSteepness, earthy = erosion().dirtSteepness;
		var mild = erodedIn(biome(Biomes.PLAINS), false);
		var snowy = erodedIn(biome(Biomes.SNOWY_PLAINS), false);
		int rock = 0, dirt = 0, scree = 0, gentle = 0;
		for (Column column : columns) {
			if (column.slope > rocky) {
				assertRock(mild, column, false);
				assertRock(snowy, column, false);
				rock++;
				continue;
			}
			// More than about half a block of sediment.
			boolean slides = column.slope >= 0.3F && column.sediment > 0.55F;
			boolean stays = column.slope + SLOPE_NOISE < 0.3F || column.sediment + SLOPE_NOISE <= 0.55F;
			// Between the lines the noise decides.
			if (column.slope + SLOPE_NOISE > rocky || !slides && !stays) continue;
			if (slides) {
				for (int below = 0; below < 2; below++) {
					assertEquals(Blocks.GRAVEL.defaultBlockState(), block(mild, column, below), column.toString());
					assertEquals(Blocks.GRAVEL.defaultBlockState(), block(snowy, column, below), column.toString());
				}
				assertSameFrom(2, snowy, column);
				scree++;
			} else {
				assertUntouched(snowy, column);
				if (column.slope > earthy) {
					dirt += assertDirt(mild, column);
				} else if (column.slope + SLOPE_NOISE <= earthy) {
					assertUntouched(mild, column);
					gentle++;
				}
			}
		}
		assertTrue(rock > 20 && dirt > 20 && scree > 0 && gentle > 20, rock + " rock, " + dirt + " dirt, " + scree + " scree, " + gentle + " gentle");
	}

	@Test
	void withoutTheNaturalSnowSnowyGroundStaysAtEverySteepness() {
		mixedGround();
		var mild = erodedIn(biome(Biomes.PLAINS), false);
		var snowy = erodedIn(biome(Biomes.SNOWY_PLAINS), false);
		var covered = erodedIn(biome(Biomes.PLAINS), true);
		int rock = 0, dirt = 0, scree = 0;
		for (Column column : columns) {
			assertUntouched(snowy, column);
			assertSnowCovered(covered, column);
			var top = block(mild, column, 0);
			if (top.is(RTFBlockTags.ROCK)) rock++;
			else if (top.is(Blocks.COARSE_DIRT)) dirt++;
			else if (top.is(Blocks.GRAVEL)) scree++;
		}
		assertTrue(rock > 20 && dirt > 20 && scree > 0, rock + " rock, " + dirt + " dirt, " + scree + " scree where it is mild");
	}

	@Test
	void whoeverShowsAColumnWithoutItsChunkGetsTheGroundOfTheChunk() {
		mixedGround();
		var cells = context.cache.provideAtChunk(pos.x, pos.z).getChunkReader(pos.x, pos.z);
		var seen = EnumSet.noneOf(SurfaceErosion.Ground.class);
		for (boolean naturalSnow : new boolean[] { false, true }) {
			context.preset.miscellaneous().naturalSnowDecorator = naturalSnow;
			for (var biome : List.of(snowLine(), biome(Biomes.SNOWY_PLAINS), biome(Biomes.PLAINS), biome(Biomes.DESERT))) {
				var chunk = erodedIn(biome, false);
				var erosion = SurfaceErosion.of(context);
				for (Column column : columns) {
					var ground = erosion.ground(cells.getCell(column.x, column.z), column.blocks.getFirst(), biome, new BlockPos(column.x, column.top + 1, column.z));
					switch (ground) {
						case KEEP -> assertUntouched(chunk, column);
						case ROCK -> assertRock(chunk, column, false);
						case DIRT -> assertDirt(chunk, column);
						case SCREE -> assertEquals(Blocks.GRAVEL.defaultBlockState(), block(chunk, column, 0), column.toString());
					}
					seen.add(ground);
				}
			}
		}
		assertEquals(EnumSet.allOf(SurfaceErosion.Ground.class), seen);
	}

	@Test
	void inANewWorldTheScreeIsAMixtureInTheSamePlacesAndGravelWhereItIsSnowy() {
		mixedGround();
		context.preset.miscellaneous().naturalSnowDecorator = true;
		var older = context.preset;
		var plains = biome(Biomes.PLAINS);
		var gravel = erodedIn(plains, false);
		assertNull(context.screeMaterials(), "a world of older rules");
		try {
			context.preset = TestContexts.withRules(older, WorldRules.SCREE_MATERIALS);
			var erosion = SurfaceErosion.of(context);
			var materials = context.screeMaterials();
			var mixed = erodedIn(plains, false);
			var snowy = erodedIn(biome(Biomes.SNOWY_PLAINS), false);
			assertSame(materials, context.screeMaterials(), "made once for all chunks");
			var cells = context.cache.provideAtChunk(pos.x, pos.z).getChunkReader(pos.x, pos.z);
			int scree = 0;
			for (Column column : columns) {
				var cell = cells.getCell(column.x, column.z);
				var above = new BlockPos(column.x, column.top + 1, column.z);
				if (erosion.ground(cell, column.blocks.getFirst(), plains, above) != SurfaceErosion.Ground.SCREE) {
					assertEquals(block(gravel, column, 1).is(Blocks.GRAVEL), block(mixed, column, 1).is(Blocks.GRAVEL), column.toString());
					continue;
				}
				for (int below = 0; below < 2; below++) {
					assertEquals(Blocks.GRAVEL.defaultBlockState(), block(gravel, column, below), column.toString());
					assertEquals(erosion.screeAt(cell, column.blocks.getFirst(), plains, above), block(mixed, column, below), column.toString());
					assertEquals(Blocks.GRAVEL.defaultBlockState(), block(snowy, column, below), column.toString());
				}
				if (!block(mixed, column, 0).is(Blocks.GRAVEL)) scree++;
			}
			assertTrue(scree > 0, "nothing but gravel");
		} finally {
			context.preset = older;
		}
	}

	@Test
	void mossGrowsOnScreeOnlyWhereItIsCoolOrMoist() {
		var older = context.preset;
		try {
			context.preset = TestContexts.withRules(older, WorldRules.SCREE_MATERIALS);
			context.preset.miscellaneous().erosionDecorator = true;
			var erosion = SurfaceErosion.of(context);
			var grass = Blocks.GRASS_BLOCK.defaultBlockState();
			var cell = new Cell();
			// The temperature and the rain of a hot shrubland and of a cool one, as mods have them.
			var chaparral = rainy(1.6F, 0.4F);
			var heath = rainy(0.4F, 0.3F);
			int places = 90_000, moss = 0, andesite = 0, tuff = 0, gravel = 0, dirt = 0;
			for (int i = 0; i < places; i++) {
				var above = new BlockPos(i % 300 * 7, 80, i / 300 * 7);
				cell.biome = BiomeType.TAIGA;
				var cool = erosion.screeAt(cell, grass, biome(Biomes.FOREST), above);
				assertEquals(cool, erosion.screeAt(cell, grass, heath, above), "little rain, but cool");
				cell.biome = BiomeType.SAVANNA;
				var hot = erosion.screeAt(cell, grass, biome(Biomes.FOREST), above);
				cell.biome = BiomeType.TROPICAL_RAINFOREST;
				assertEquals(cool, erosion.screeAt(cell, grass, biome(Biomes.JUNGLE), above), "warm, but moist");
				assertEquals(hot, erosion.screeAt(cell, grass, biome(Biomes.SAVANNA), above), "a biome without rain");
				assertEquals(hot, erosion.screeAt(cell, grass, biome(Biomes.PLAINS), above), "dry grassland in a moist cell");
				assertEquals(hot, erosion.screeAt(cell, grass, chaparral, above), "a hot biome with some rain");
				if (cool.is(Blocks.MOSS_BLOCK)) {
					moss++;
					assertTrue(hot.is(Blocks.GRAVEL) || hot.is(Blocks.COARSE_DIRT), hot + " in place of moss");
				} else {
					assertEquals(cool, hot);
					if (cool.is(Blocks.ANDESITE)) andesite++;
					else if (cool.is(Blocks.TUFF)) tuff++;
					else if (cool.is(Blocks.GRAVEL)) gravel++;
					else dirt++;
				}
			}
			String parts = gravel + " gravel, " + dirt + " coarse dirt, " + andesite + " andesite, " + tuff + " tuff, " + moss + " moss";
			System.out.println("[scree] " + parts);
			for (int seventh : new int[] { gravel, dirt, moss }) assertEquals(1 / 7F, seventh / (float) places, 0.04F, parts);
			assertEquals(2 / 7F, andesite / (float) places, 0.06F, parts);
			assertTrue(tuff > andesite, parts);
		} finally {
			context.preset = older;
		}
	}

	@Test
	void snowOnTheGroundNeverTurnsToCoarseDirt() {
		erosion().dirtMin = 0;
		erosion().dirtSteepness = -1;
		context.preset.miscellaneous().naturalSnowDecorator = true;
		var chunk = erodedIn(biome(Biomes.PLAINS), true);
		for (Column column : columns) assertSnowCovered(chunk, column);
		assertTrue(SurfaceErosion.snowy(Blocks.SNOW.defaultBlockState(), biome(Biomes.PLAINS), new BlockPos(0, 64, 0)), "a layer of snow");
	}

	@Test
	void theCoarseDirtEndsAtTheSnowLineInsideABiome() {
		erosion().dirtMin = 0;
		erosion().dirtSteepness = -1;
		var biome = snowLine();
		var chunk = erodedIn(biome, false);
		int white = 0, dirt = 0;
		for (Column column : columns) {
			if (biome.value().getPrecipitationAt(new BlockPos(column.x, column.top + 1, column.z)) == Biome.Precipitation.SNOW) {
				assertUntouched(chunk, column);
				white++;
			} else {
				dirt += assertDirt(chunk, column);
			}
		}
		assertTrue(white > 20 && dirt > 20, white + " where it snows, " + dirt + " dirt");
	}

	@Test
	void plainStoneErosionShowsStoneInsteadOfTheLayersRock() {
		erosion().rockMin = 0;
		var layered = eroded();
		context.preset.miscellaneous().plainStoneErosion = true;
		var plain = eroded();
		long otherRock = columns.stream().filter(c -> !block(layered, c, 0).is(Blocks.STONE)).count();
		assertTrue(otherRock > 20, otherRock + " columns with another rock");
		for (Column column : columns) {
			assertRock(layered, column, false);
			assertRock(plain, column, true);
		}
	}

	/** The erosion alone, over ground of the older layers, so that every block it changes shows. */
	@Test
	void whereTheRockLiesInBedsEachHeightOfBareRockShowsItsOwn() {
		erosion().rockMin = 0;
		var older = context.preset;
		try {
			context.preset.miscellaneous().erosionDecorator = false;
			ProtoChunk bare = surface(), plain = surface();
			context.preset = TestContexts.withRules(older, WorldRules.ROCK_BEDS);
			context.preset.miscellaneous().erosionDecorator = true;
			SurfaceErosion.apply(context, bare, terrain.biomeManager(bare), terrain.settings.defaultBlock());
			context.preset.miscellaneous().plainStoneErosion = true;
			SurfaceErosion.apply(context, plain, terrain.biomeManager(plain), terrain.settings.defaultBlock());
			int otherThanBelow = 0;
			for (Column column : columns) {
				assertRock(plain, column, true);
				int rock = SOIL;
				while (!column.blocks.get(rock).is(RTFBlockTags.ROCK)) rock++;
				for (int i = 0; i < rock; i++) {
					var before = column.blocks.get(i);
					var bed = RockBeds.stoneAt(context, new BlockPos(column.x, column.top - i, column.z));
					assertEquals(before.isAir() || !before.getFluidState().isEmpty() ? before : bed, block(bare, column, i), i + " under " + column);
				}
				assertSameFrom(rock, bare, column);
				if (block(bare, column, 0) != column.blocks.get(rock)) otherThanBelow++;
			}
			assertTrue(otherThanBelow > 20, otherThanBelow + " columns with another rock than the uppermost below the soil");
		} finally {
			context.preset = older;
		}
	}

	@Test
	void theErosionSwitchDecidesOverAllOfThem() {
		erosion().rockMin = 0;
		context.preset.miscellaneous().erosionDecorator = false;
		assertNull(SurfaceErosion.of(context));
		assertNull(SurfaceErosion.of(null));
		var chunk = surface();
		for (Column column : columns) assertUntouched(chunk, column);
	}

	@Test
	void theRiverBankSlopeEndsAtWaterAndOnlyTheSurfaceSettingsExposeRock() {
		context.preset.miscellaneous().erosionDecorator = true;
		erosion().rockSteepness = 0.5F;
		var erosion = SurfaceErosion.of(context);
		var flat = bank(0, true, FluvialLandform.BANK, FluvialLandform.CHANNEL);
		var steep = bank(4, true, FluvialLandform.BANK, FluvialLandform.CHANNEL);
		// Eight neighbours across the water, four uphill. The river is six blocks deep.
		assertEquals(10 * context.levels.scale(8 * 7), flat.gradient);
		assertEquals(10 * context.levels.scale(8), flat.fluvialBankBaseGradient);
		assertEquals(10 * context.levels.scale(8 + 4 * 4), steep.fluvialBankBaseGradient);
		assertEquals(SurfaceErosion.Ground.KEEP, erosion.at(7, 7, flat));
		assertEquals(SurfaceErosion.Ground.ROCK, erosion.at(7, 7, steep));
		steep.fluvialBlock = new BlockFacts.Column(7, 7, context.levels.scale(steep.height), Round6Contracts.NO_Y,
			Round6Contracts.WetKind.DRY, Round6Contracts.Material.ALLUVIAL_PLAIN, 2, 0, false, 0, null, List.of());
		assertEquals(SurfaceErosion.Ground.ROCK, erosion.at(7, 7, steep), "also over a stored material");
		var old = bank(4, false, FluvialLandform.BANK, FluvialLandform.CHANNEL);
		assertEquals(steep.gradient, old.gradient);
		assertEquals(0.0F, old.fluvialBankBaseGradient);
		assertEquals(SurfaceErosion.Ground.KEEP, erosion.at(7, 7, old));
		erosion().rockSteepness = NEVER;
		assertEquals(SurfaceErosion.Ground.KEEP, SurfaceErosion.of(context).at(7, 7, steep));
	}

	@Test
	void finalScreeCannotOpenTheWaterSealAboveACave() {
		context.preset.miscellaneous().erosionDecorator = true;
		erosion().screeSteepness = 0.3F;
		var bank = bank(0, true, FluvialLandform.BANK, FluvialLandform.CHANNEL);
		bank.height = context.levels.scale(71);
		bank.fluvialBankBaseGradient = 0.5F;
		bank.sediment = 0.004F;
		var plains = biome(Biomes.PLAINS);
		var chunk = new FreezeTestChunk(new ChunkPos(0, 0), plains);
		chunk.setPersistedStatus(ChunkStatus.NOISE);
		var seal = new BlockPos(7, 70, 7);
		var stone = Blocks.STONE.defaultBlockState();
		chunk.setBlockState(seal.east().below(), stone, false);
		chunk.setBlockState(seal.east(), Blocks.WATER.defaultBlockState(), false);
		chunk.setBlockState(seal.above(), Blocks.GRAVEL.defaultBlockState(), false);
		chunk.setBlockState(seal, Blocks.ANDESITE.defaultBlockState(), false);
		chunk.setBlockState(seal.below(5), stone, false);
		var plan = new WaterPlan(0, 0);
		plan.setSeal(7 * 16 + 7, 70, 70);
		FluvialWaterPlacement.closeSeals(chunk, plan, stone);
		assertEquals(SurfaceErosion.Ground.SCREE, SurfaceErosion.of(context).ground(bank,
			chunk.getBlockState(seal.above()), plains, seal.above(2)));
		onBankTile(bank, () -> SurfaceErosion.apply(context, chunk, new BiomeManager((x, y, z) -> plains, 0), stone));
		assertTrue(chunk.getBlockState(seal.above()).is(Blocks.GRAVEL));
		assertEquals(stone, chunk.getBlockState(seal));
		assertTrue(chunk.getBlockState(seal.east()).is(Blocks.WATER));
		for (int i = 1; i <= 4; i++) assertTrue(chunk.getBlockState(seal.below(i)).isAir());
	}

	private static void onBankTile(Cell bank, Runnable pass) {
		var cells = new Cell[256];
		Arrays.setAll(cells, i -> new Cell());
		cells[7 * 16 + 7].copyFrom(bank);
		var saved = context.cache;
		try (var tile = new Tile(0, 0, 0, 0, Size.blocks(0, 0), Size.chunks(0, 0),
				new SimpleResource<>(cells, all -> {}), new SimpleResource<>(new Tile.Chunk[1], all -> {}))) {
			context.cache = new TileCache(0, false, context.generator) {
				@Override public Tile provide(int x, int z) { return tile; }
			};
			try {
				pass.run();
			} finally {
				context.cache.close();
				context.cache = saved;
			}
		}
	}

	@Test
	void grassOnAWideHardLedgeWinsOverExposure() {
		var saved = context.preset;
		try {
			context.preset = saved.copy().forNewWorld();
			context.preset.miscellaneous().erosionDecorator = true;
			erosion().rockSteepness = 0;
			var cell = bank(4, true, FluvialLandform.BANK, FluvialLandform.CHANNEL);
			var above = new BlockPos(7, context.levels.scale(cell.height) + 1, 7);
			var surface = SurfaceErosion.of(context);
			var grass = Blocks.GRASS_BLOCK.defaultBlockState();
			assertEquals(SurfaceErosion.Ground.ROCK, surface.ground(cell, grass, biome(Biomes.PLAINS), above));
			cell.fluvialClass = ColumnClass.LEDGE;
			assertEquals(SurfaceErosion.Ground.KEEP, surface.ground(cell, grass, biome(Biomes.PLAINS), above));
		} finally {
			context.preset = saved;
		}
	}

	@Test
	void theApronUsesSurfaceScreeOnBothKindsOfErodibleGround() {
		var saved = context.preset;
		try {
			var cell = bank(3, true, FluvialLandform.BANK, FluvialLandform.CHANNEL);
			cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_LEAVE, ColumnClass.PLACE_SCREE, 0, 0);
			var grass = Blocks.GRASS_BLOCK.defaultBlockState();
			var above = new BlockPos(7, context.levels.scale(cell.height) + 1, 7);
			for (boolean slope : new boolean[]{false, true}) {
				context.preset = saved.copy().forNewWorld();
				context.preset.filters().erosion.phacelle = slope ? new FilterSettings.Phacelle() : null;
				context.preset.miscellaneous().erosionDecorator = false;
				context.preset.terrain().stratovolcano.enabled = false;
				assertNull(SurfaceErosion.of(context));
				context.preset.terrain().stratovolcano.enabled = true;
				var cones = SurfaceErosion.of(context);
				var plains = biome(Biomes.PLAINS);
				assertSame(grass, cones.surfaceAt(cell, above, grass, plains, Blocks.AIR.defaultBlockState(), null, null));
				var flank = new Cell();
				flank.height = cell.height;
				flank.terrain = new ConeTerrain.Palette(42, 800).at(.2F, .5F, 0, ConeTerrain.Surface.FRESH_FLOW);
				var crust = cones.surfaceAt(flank, above, grass, plains, Blocks.AIR.defaultBlockState(), null, null);
				assertTrue(crust.is(Blocks.BASALT) || crust.is(Blocks.BLACKSTONE) || crust.is(Blocks.SMOOTH_BASALT));
				context.preset.miscellaneous().erosionDecorator = true;
				context.preset.miscellaneous().naturalSnowDecorator = true;
				var surface = SurfaceErosion.of(context);
				assertEquals(SurfaceErosion.Ground.SCREE, surface.ground(cell, grass, biome(Biomes.PLAINS), above));
				for (var key : List.of(Biomes.DESERT, Biomes.BADLANDS, Biomes.WOODED_BADLANDS, Biomes.ERODED_BADLANDS, Biomes.SNOWY_PLAINS)) {
					assertEquals(SurfaceErosion.Ground.KEEP, surface.ground(cell, grass, biome(key), above));
				}
				assertEquals(SurfaceErosion.Ground.KEEP, surface.ground(cell, Blocks.BEDROCK.defaultBlockState(), biome(Biomes.PLAINS), above));
				assertEquals(SurfaceErosion.Ground.KEEP, surface.ground(cell, grass, biome(Biomes.PLAINS), above.above()));
			}
		} finally {
			context.preset = saved;
		}
	}

	@Test
	void aSteepRiverShoreKeepsItsSnowAndALakeKeepsItsShore() {
		context.preset.miscellaneous().erosionDecorator = true;
		erosion().rockSteepness = 0.5F;
		var river = bank(4, true, FluvialLandform.SHORE, FluvialLandform.CHANNEL);
		var lake = bank(4, true, FluvialLandform.SHORE, FluvialLandform.LAKE);
		var above = new BlockPos(7, context.levels.scale(river.height) + 1, 7);
		var grass = Blocks.GRASS_BLOCK.defaultBlockState();
		for (boolean natural : new boolean[] { false, true }) {
			context.preset.miscellaneous().naturalSnowDecorator = natural;
			var erosion = SurfaceErosion.of(context);
			assertEquals(SurfaceErosion.Ground.KEEP, erosion.ground(lake, grass, biome(Biomes.PLAINS), above));
			assertEquals(SurfaceErosion.Ground.ROCK, erosion.ground(river, grass, biome(Biomes.PLAINS), above));
			assertEquals(SurfaceErosion.Ground.KEEP, erosion.ground(river, grass, biome(Biomes.SNOWY_PLAINS), above));
			assertEquals(SurfaceErosion.Ground.KEEP, erosion.ground(river, Blocks.SNOW_BLOCK.defaultBlockState(), biome(Biomes.PLAINS), above));
		}
		var chunk = new FreezeTestChunk(new ChunkPos(0, 0), biome(Biomes.SNOWY_PLAINS));
		chunk.setPersistedStatus(ChunkStatus.CARVERS);
		chunk.setBlockState(above.below(), grass, false);
		chunk.setBlockState(above, Blocks.SNOW.defaultBlockState(), false);
		assertEquals(above.getY() - 1, chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, 7, 7));
		onBankTile(river, () -> DecorateSnowTestAccess.raise(context, chunk));
		assertTrue(chunk.getBlockState(above).is(Blocks.SNOW));
		assertEquals(grass, chunk.getBlockState(above.below()));
	}

	/** A bank one block above water, rising by the given number of blocks inland. */
	private static Cell bank(int rise, boolean surface, byte shore, byte water) {
		var size = Size.blocks(0, 0);
		var cells = new Cell[size.arraySize()];
		Arrays.setAll(cells, i -> new Cell());
		try (var tile = new Tile(0, 0, 0, 0, size, Size.chunks(0, 0),
			new SimpleResource<>(cells, all -> {}), new SimpleResource<>(new Tile.Chunk[1], all -> {}))) {
			tile.iterate((cell, x, z) -> {
				cell.fluvialFlags = surface ? Cell.RIVER_SURFACE : 0;
				cell.fluvialLandform = x < 8 ? shore : water;
				cell.height = context.levels.water(x < 8 ? 9 + (7 - x) * rise : 2);
				if (x >= 8) cell.fluvialWaterLevel = context.levels.water(8);
				else if (shore == FluvialLandform.BANK) cell.fluvialBankBaseHeight = context.levels.water(12);
			});
			Steepness.make(1, 10.0F, context.levels).visit(tile, tile.lookup(7, 7), 7, 7);
			var result = new Cell();
			tile.read(7, 7, result);
			return result;
		}
	}

	@Test
	void theShoreOfAHighLakeKeepsItsGround() {
		erosion().rockMin = 100;
		context.preset.miscellaneous().erosionDecorator = true;
		var erosion = SurfaceErosion.of(context);
		var overlay = lake(150);
		int cut = 0, rock = 0;
		for (int x = 512; x < 512 + 60; x++) {
			var cell = new Cell();
			cell.height = 170 / 256F;
			cell.terrain = TerrainType.FLATS;
			var sample = new BlockSample();
			overlay.composeWithShores(cell, x, 512, sample);
			if (cell.fluvialLandform == FluvialLandform.LAKE) continue;
			boolean shore = sample.distanceToWater < 6;
			assertEquals(shore ? FluvialLandform.SHORE : FluvialLandform.NONE, cell.fluvialLandform, x + ", " + sample.distanceToWater + " from the water");
			if (cell.height < 170 / 256F) {
				assertTrue(shore, "cut to the lake at " + x);
				cut++;
			}
			assertEquals(shore ? SurfaceErosion.Ground.KEEP : SurfaceErosion.Ground.ROCK, erosion.at(x, 512, cell), "column " + x);
			if (!shore) rock++;
			cell.height = 170 / 256F;
			overlay.compose(cell, x, 512, sample);
			assertEquals(FluvialLandform.NONE, cell.fluvialLandform, "without the mark at " + x);
		}
		assertTrue(cut > 2 && rock > 20, cut + " cut columns, " + rock + " of rock");
	}

	@Test
	void anOlderWorldStaysAsItIs() {
		erosion().rockMin = 0;
		context.preset.miscellaneous().erosionDecorator = true;
		var preset = context.preset;
		// The same settings without the number of the rules, as the world's own file has them.
		context.preset = new Preset(preset.world(), preset.surface(), preset.caves(), preset.climate(), preset.terrain(), preset.island(), preset.fakeWaterBiomes(),
			preset.rivers(), preset.filters(), preset.structures(), preset.miscellaneous(), preset.fluvialErosion());
		try {
			assertNull(SurfaceErosion.of(context));
			var chunk = surface();
			for (Column column : columns) assertUntouched(chunk, column);
			assertEquals(0, shoresInTheTile());
		} finally {
			context.preset = preset;
		}
		assertTrue(shoresInTheTile() > 20, "a new world marks them");
		preset.miscellaneous().erosionDecorator = false;
		assertEquals(0, shoresInTheTile(), "nobody needs them");
	}

	/** Shore columns in the tile of a world made now with the preset and the lake. */
	private static int shoresInTheTile() {
		var preset = context.preset;
		var world = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, true, lake(150));
		try {
			int shores = 0;
			var tile = world.cache.provideAtChunk(32, 32);
			for (int z = 512; z < 544; z++) {
				for (int x = 512; x < 544; x++) {
					if (tile.lookup(x, z).fluvialLandform == FluvialLandform.SHORE) shores++;
				}
			}
			return shores;
		} finally {
			world.close();
		}
	}

	/** A flat land with one square lake around (512, 512). */
	private static RealisticFluvialOverlay lake(int level) {
		var read = new ReadParameters();
		read.c4Hydraulics = true;
		int size = StoredForm.EDGE * StoredForm.EDGE;
		short[] ground = new short[size], lakes = new short[size];
		byte[] flags = new byte[size];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		Arrays.fill(ground, (short) (170 / StoredForm.Z_QUANTUM));
		int nodes = 0;
		for (int z = 62; z <= 66; z++) {
			for (int x = 62; x <= 66; x++) {
				int node = (z + StoredForm.APRON_LO) * StoredForm.EDGE + x + StoredForm.APRON_LO;
				flags[node] |= StoredForm.LAKE;
				lakes[node] = 1;
				ground[node] = (short) ((level - 5) / StoredForm.Z_QUANTUM);
				nodes++;
			}
		}
		var vectors = ChannelVectors.of(new int[] { 0 }, new float[0], new float[0], new float[0], new float[0], new float[0], new int[0], new int[0],
			new byte[0], new float[] { level }, new int[] { nodes }, 0, 0, 1, 1, new int[2], new int[0]);
		var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 8, StoredForm.TILE, StoredForm.TILE, 62, read);
		var tile = new StoredForm.Tile(0, 0, new short[size], ground, flags, lakes);
		var reader = new FluvialReader(new StoredForm(header, new StoredForm.Tile[] { tile }, vectors));
		return new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(reader, 0, 0, 1016, 1016)), 256);
	}

	private static SurfaceSettings.Erosion erosion() {
		return context.preset.surface().erosion();
	}

	private static ChunkPos slidingGround(ChunkPos near) {
		ChunkPos best = null;
		float most = 0;
		for (int dz = 0; dz < 8; dz++) {
			for (int dx = 0; dx < 8; dx++) {
				var at = new ChunkPos(near.x + dx, near.z + dz);
				var cells = context.cache.provideAtChunk(at.x, at.z).getChunkReader(at.x, at.z);
				int count = 0;
				float low = Float.MAX_VALUE, high = 0;
				for (int i = 0; i < 256; i++) {
					Cell cell = cells.getCell(i & 15, i >> 4);
					if (cell.sediment * 256 > 0.55F && cell.gradient >= 0.3F) count++;
					low = Math.min(low, cell.height * 255);
					high = Math.max(high, cell.height * 255);
				}
				if (count >= 20 && low > context.levels.waterY && high - low > most) {
					most = high - low;
					best = at;
				}
			}
		}
		assertTrue(most > 2 * HEIGHT_NOISE, "the steepest chunk with sediment rises by " + most);
		return best;
	}

	/** The chunk after its surface stage, with or without the erosion as the preset says. */
	private static ProtoChunk surface() {
		ProtoChunk chunk = terrain.prepare(pos);
		terrain.noise(chunk);
		stages.surface(chunk);
		return chunk;
	}

	private static ProtoChunk eroded() {
		context.preset.miscellaneous().erosionDecorator = true;
		return surface();
	}

	/** The chunk eroded as if it lay wholly in one biome, on request with four blocks of snow on its ground. */
	private static ProtoChunk erodedIn(Holder<Biome> biome, boolean snowCovered) {
		context.preset.miscellaneous().erosionDecorator = false;
		ProtoChunk chunk = surface();
		if (snowCovered) {
			for (Column column : columns) {
				for (int below = 0; below < 4; below++) chunk.setBlockState(new BlockPos(column.x, column.top - below, column.z), snow(column), false);
			}
		}
		context.preset.miscellaneous().erosionDecorator = true;
		SurfaceErosion.apply(context, chunk, new BiomeManager((x, y, z) -> biome, 0), terrain.settings.defaultBlock());
		return chunk;
	}

	/** Rock on the steepest quarter of the columns, dirt down to the gentlest quarter, scree where sediment lies. */
	private static void mixedGround() {
		var slopes = columns.stream().map(Column::slope).sorted().toList();
		erosion().rockSteepness = slopes.get(columns.size() * 3 / 4);
		erosion().dirtSteepness = slopes.get(columns.size() / 4);
		erosion().dirtMin = 0;
		erosion().screeSteepness = 0.3F;
	}

	/** A biome in which it snows on the higher part of the chunk only. */
	private static Holder<Biome> snowLine() {
		int middle = columns.stream().map(Column::top).sorted().toList().get(columns.size() / 2) + 1;
		// The game cools the air by 0.05 on 40 blocks above y 80, and snow falls below 0.15.
		return rainy(0.15F + (middle - 80) * 0.05F / 40, 0.5F);
	}

	private static Holder<Biome> rainy(float temperature, float downfall) {
		return Holder.direct(new Biome.BiomeBuilder().hasPrecipitation(true).temperature(temperature).downfall(downfall)
			.specialEffects(biome(Biomes.PLAINS).value().getSpecialEffects()).mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build());
	}

	private static void assertSnowCovered(ProtoChunk chunk, Column column) {
		for (int below = 0; below < 4; below++) assertEquals(snow(column), block(chunk, column, below), below + " under " + column);
		assertSameFrom(4, chunk, column);
	}

	private static BlockState snow(Column column) {
		return ((column.x & 1) == 0 ? Blocks.SNOW_BLOCK : Blocks.POWDER_SNOW).defaultBlockState();
	}

	private static Holder<Biome> biome(ResourceKey<Biome> key) {
		return terrain.biomes.getHolderOrThrow(key);
	}

	private static int top(ProtoChunk chunk, int x, int z) {
		return chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
	}

	private static List<BlockState> blocks(ProtoChunk chunk, int x, int z, int top) {
		var blocks = new ArrayList<BlockState>();
		for (int below = 0; below < DEPTH + 4; below++) blocks.add(chunk.getBlockState(new BlockPos(x, top - below, z)));
		return blocks;
	}

	private static BlockState block(ProtoChunk chunk, Column column, int below) {
		return chunk.getBlockState(new BlockPos(column.x, column.top - below, column.z));
	}

	private static int bare(ProtoChunk chunk) {
		return (int) columns.stream().filter(c -> block(chunk, c, 0).is(RTFBlockTags.ROCK)).count();
	}

	private static int coarse(ProtoChunk chunk) {
		return (int) columns.stream().filter(c -> block(chunk, c, 0).is(Blocks.COARSE_DIRT)).count();
	}

	/** Four blocks at most turn to dirt. Counts 1 for a column that had grass. */
	private static int assertDirt(ProtoChunk chunk, Column column) {
		assertSameFrom(4, chunk, column);
		if (!column.blocks.getFirst().is(Blocks.GRASS_BLOCK)) return 0;
		assertEquals(Blocks.COARSE_DIRT.defaultBlockState(), block(chunk, column, 0), column.toString());
		return 1;
	}

	private static void assertUntouched(ProtoChunk chunk, Column column) {
		assertEquals(column.top, top(chunk, column.x, column.z));
		assertSameFrom(0, chunk, column);
	}

	private static void assertSameFrom(int below, ProtoChunk chunk, Column column) {
		for (int i = below; i < column.blocks.size(); i++) assertEquals(column.blocks.get(i), block(chunk, column, i), i + " under " + column);
	}

	/** The first rock at least three blocks down, or plain stone, reaches from there to the top, and nothing below it changed. */
	private static void assertRock(ProtoChunk chunk, Column column, boolean plainStone) {
		int first = SOIL;
		while (first < DEPTH && !column.blocks.get(first).is(RTFBlockTags.ROCK)) first++;
		assertTrue(first < DEPTH, "no rock under " + column);
		var expected = plainStone ? Blocks.STONE.defaultBlockState() : column.blocks.get(first);
		for (int i = 0; i <= first; i++) {
			var before = column.blocks.get(i);
			assertEquals(before.isAir() || !before.getFluidState().isEmpty() ? before : expected, block(chunk, column, i), i + " under " + column);
		}
		assertSameFrom(first + 1, chunk, column);
		assertEquals(column.top, top(chunk, column.x, column.z));
	}
}
