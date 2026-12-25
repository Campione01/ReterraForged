package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
import net.minecraft.world.level.levelgen.Heightmap;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SurfaceSettings;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.feature.ColumnDecorator;
import raccoonman.reterraforged.world.worldgen.feature.SurfaceErosion;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** Every row of the surface page, from the preset's value to the blocks of a generated chunk. */
@SuppressWarnings("deprecation")
class SurfaceErosionTest {
	private static final int DEPTH = 32;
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
		var preset = TestContexts.preset().forNewWorld();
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
		return Holder.direct(new Biome.BiomeBuilder().hasPrecipitation(true).temperature(0.15F + (middle - 80) * 0.05F / 40).downfall(0.5F)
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
		int first = 3;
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
