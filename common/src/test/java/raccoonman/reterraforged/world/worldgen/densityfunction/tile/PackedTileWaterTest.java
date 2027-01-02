package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.densityfunction.tile.TestTiles.assertSameValues;
import static raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCacheFixtures.field;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import raccoonman.reterraforged.concurrent.SimpleResource;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.fakewater.FakeWaterBiomeTarget;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlacement;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterPlan;

class PackedTileWaterTest {
	private static final ChunkPos POS = new ChunkPos(3, 4);
	private static final int X = POS.getMinBlockX(), Z = POS.getMinBlockZ();
	private static Biome lakeBiome;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		lakeBiome = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.TAIGA).value();
	}

	private static Tile tile(int size) {
		var blocks = Size.blocks(size, 0);
		var chunks = Size.chunks(size, 0);
		Cell[] cells = new Cell[blocks.arraySize()];
		Arrays.setAll(cells, i -> new Cell());
		return new Tile(0, 0, size, 0, blocks, chunks, new SimpleResource<>(cells, all -> {}),
			new SimpleResource<>(new Tile.Chunk[chunks.arraySize()], all -> {}));
	}

	private static BlockFacts.Column bed(int x, int z) {
		return new BlockFacts.Column(x, z, 59, 62, Round6Contracts.WetKind.RIVER, Round6Contracts.Material.BED_GRAVEL,
			2, 1, false, 3, null, List.of(), List.of(), false, false);
	}

	private static Cell rich(byte form) throws Exception {
		Cell cell = new Cell();
		int value = 1;
		for (var field : TestTiles.CELL_FIELDS) {
			if (field.getType() == float.class) field.setFloat(cell, Float.intBitsToFloat(0x7fc00000 + value++));
			if (field.getType() == int.class) field.setInt(cell, -value++);
			if (field.getType() == boolean.class) field.setBoolean(cell, true);
		}
		cell.terrain = TerrainType.ISLAND_BEACH;
		cell.biome = BiomeType.DESERT;
		cell.fakeWaterBiome = FakeWaterBiomeTarget.RIVER;
		cell.fluvialLandform = form;
		cell.fluvialTerraceLevel = -7;
		cell.fluvialClass = (short) 0xa531;
		cell.fluvialReach = (short) 0x8fed;
		cell.fluvialFlags = Cell.RIVER_SURFACE | Cell.MOUTH_WATER | Cell.BLUFF;
		cell.fluvialGrowth = -21;
		cell.fluvialRill = new RillPlan.Column(form, 0, 60, 61);
		cell.fluvialBlock = bed(form, 0);
		cell.fluvialLakeLandBiome = lakeBiome;
		if ((form & 1) == 0) cell.height = -0.0F;
		else cell.fluvialWaterLevel = -0.0F;
		return cell;
	}

	private static Cell waterFields(Cell full) {
		Cell expected = new Cell().reset();
		expected.height = full.height;
		expected.terrain = full.terrain;
		expected.fluvialWaterLevel = full.fluvialWaterLevel;
		expected.fluvialRill = full.fluvialRill;
		expected.fluvialBlock = full.fluvialBlock;
		expected.fluvialFlags = full.fluvialFlags;
		expected.fluvialLandform = full.fluvialLandform;
		expected.fluvialClass = full.fluvialClass;
		expected.fluvialReach = full.fluvialReach;
		expected.fluvialLakeLandBiome = full.fluvialLakeLandBiome;
		// These five also come from the packed flags word.
		expected.erosionMask = full.erosionMask;
		expected.fluvialGorgeWall = full.fluvialGorgeWall;
		expected.fluvialRiverClimate = full.fluvialRiverClimate;
		expected.fluvialWetland = full.fluvialWetland;
		expected.fluvialTerraceLevel = full.fluvialTerraceLevel;
		return expected;
	}

	@Test
	void waterReadsOnlyEightWordsAndReusesScratch() throws Exception {
		var open = tile(0);
		for (byte form = FluvialLandform.NONE; form <= FluvialLandform.CREEK; form++) {
			open.lookup(form, 0).copyFrom(rich(form));
		}
		var scratch = new Cell.WaterSample();
		try (var packed = PackedTile.of(open)) {
			for (int x = 0; x <= FluvialLandform.CREEK; x++) {
				packed.read(x, 0, scratch.reset());
				assertSameValues(waterFields(packed.lookup(x, 0)), scratch, "at " + x + ",0");
				packed.read(x, 1, scratch.reset());
				assertSameValues(new Cell(), scratch, "at " + x + ",1");
			}
		}
	}

	@Test
	void nullTerrainLeavesTheFullCellForGeneration() throws Exception {
		var open = tile(0);
		Cell expected = rich(FluvialLandform.SEA);
		expected.terrain = null;
		open.lookup(7, 0).copyFrom(expected);
		try (var packed = PackedTile.of(open)) {
			var scratch = new Cell.WaterSample();
			packed.read(7, 0, scratch);
			assertSameValues(expected, scratch, "at 7,0");
		}
	}

	@Test
	void ordinaryAndBiomeReadsKeepEveryField() throws Exception {
		var open = tile(0);
		Cell expected = rich(FluvialLandform.LAKE);
		open.lookup(4, 0).copyFrom(expected);
		try (var packed = PackedTile.of(open)) {
			for (Cell scratch : List.of(new Cell(), new Cell.BiomeSample())) {
				packed.read(4, 0, scratch);
				assertSameValues(expected, scratch, scratch.getClass().getSimpleName());
			}
		}
	}

	private enum Source { PACKED, OPEN, ABSENT, BOUNDED }

	@Test
	void packedPlanRetainsBedsMouthAndChannelPlaces() throws Exception {
		compare(Source.PACKED);
	}

	@Test
	void openTileMatchesFullCells() throws Exception {
		compare(Source.OPEN);
	}

	@Test
	void missingTileGeneratesTheSameWaterWithoutLoading() throws Exception {
		compare(Source.ABSENT);
	}

	@Test
	void boundedSearchUsesFullCellsDespiteAResidentTile() throws Exception {
		compare(Source.BOUNDED);
	}

	private static void compare(Source source) throws Exception {
		var preset = TestContexts.preset();
		var river = new River(preset.world().properties.terrainScaler());
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 0, TestContexts.TILE_SIZE,
			TestContexts.BATCH_COUNT, false, river);
		try {
			if (source == Source.ABSENT) {
				assertNull(context.cache.provideIfPresent(0, 0));
				checkPlan(context, source);
				assertNull(context.cache.provideIfPresent(0, 0));
				return;
			}
			Tile open = tile(TestContexts.TILE_SIZE);
			open.iterate((cell, x, z) -> river.compose(cell, x, z));
			context.cache.close();
			if (source == Source.OPEN) {
				try (open) {
					context.cache = new TileCache(TestContexts.TILE_SIZE, false, context.generator) {
						@Override
						public Tile provideIfPresent(int x, int z) {
							return x == 0 && z == 0 ? open : null;
						}
					};
					checkPlan(context, source);
				}
				return;
			}
			var generator = new TileCacheFixtures.Scripted(context, (x, z) -> CompletableFuture.completedFuture(open));
			context.cache = new TileCache(TestContexts.TILE_SIZE, false, generator);
			assertInstanceOf(PackedTile.class, context.cache.provide(0, 0));
			if (source == Source.BOUNDED) {
				try (var search = HydrologySearch.openStructureLocate(null, river, () -> false);
						var read = HydrologySearch.readUnfiltered()) {
					checkPlan(context, source);
				}
			} else {
				checkPlan(context, source);
			}
		} finally {
			context.close();
		}
	}

	private static void checkPlan(GeneratorContext context, Source source) throws Exception {
		boolean cached = source == Source.PACKED || source == Source.OPEN;
		var full = new WorldLookup(context);
		assertEquals(source == Source.BOUNDED, full.inBoundedSearch());
		var beds = new BlockFacts.Column[WaterPlan.COLUMNS];
		var dressed = new BitSet();
		var mouth = new BitSet();
		var places = new byte[WaterPlan.COLUMNS];
		var scratch = new Cell();
		WaterPlan expected = FluvialWaterPlanner.plan(context.levels, (x, z) -> {
			assertEquals(cached, full.applyCell(scratch.reset(), x, z, false, false));
			if ((x >> 4) == POS.x && (z >> 4) == POS.z) {
				int i = WaterPlan.column(x - X, z - Z);
				beds[i] = scratch.fluvialBlock;
				if (scratch.fluvialLandform == FluvialLandform.CHANNEL) {
					dressed.set(i);
					places[i] = (byte) ColumnClass.place(scratch.fluvialClass);
				}
				if (scratch.fluvialMouthWater()) mouth.set(i);
			}
			return scratch;
		}, X, Z);
		assertFalse(expected.isEmpty());
		assertEquals(32, Arrays.stream(beds).filter(Objects::nonNull).count());
		assertEquals(32, dressed.cardinality());
		assertEquals(4, mouth.cardinality());
		assertEquals(ColumnClass.PLACE_POOL, places[WaterPlan.column(4, 7)]);
		assertEquals(62, expected.surface(WaterPlan.column(4, 7)));

		// A column without its tile is computed alone, without the bluff of a dry bank. A search computes all of it.
		Class<? extends Cell> kind = source == Source.BOUNDED ? Cell.class : cached ? Cell.WaterSample.class : Cell.LandformSample.class;
		context.lookup = new WorldLookup(context) {
			@Override
			public boolean applyCell(Cell cell, int x, int z, boolean load, boolean climate) {
				assertEquals(kind, cell.getClass());
				boolean hit = super.applyCell(cell, x, z, load, climate);
				assertEquals(cached, hit);
				return hit;
			}
		};
		// Only the placement overload used by the chunk also collects bed and freeze protection records.
		Class<?> factsType = Class.forName(FluvialWaterPlacement.class.getName() + "$BedFacts");
		var constructor = factsType.getDeclaredConstructor(ChunkPos.class, FluvialOverlay.class, int.class);
		constructor.setAccessible(true);
		Object facts = constructor.newInstance(POS, context.fluvialOverlay(), context.levels.waterY);
		var plan = FluvialWaterPlacement.class.getDeclaredMethod("plan", GeneratorContext.class, int.class, int.class,
			FluvialWaterPlanner.Freezer.class, factsType);
		plan.setAccessible(true);
		var actual = (WaterPlan) plan.invoke(null, context, X, Z, FluvialWaterPlanner.Freezer.NEVER, facts);
		assertEquals(expected.isEmpty(), actual.isEmpty());
		assertEquals(expected, actual);
		assertArrayEquals(beds, (BlockFacts.Column[]) field(factsType, "columns").get(facts));
		assertEquals(dressed, field(factsType, "dressed").get(facts));
		assertArrayEquals(places, (byte[]) field(factsType, "places").get(facts));
		Object protection = field(factsType, "mouth").get(facts);
		assertNotNull(protection);
		assertEquals(mouth, field(protection.getClass(), "columns").get(protection));
	}

	private record River(int height) implements FluvialOverlay {
		@Override
		public boolean owns(float x, float z) {
			return true;
		}

		@Override
		public void mark(Cell cell, float x, float z) {
			cell.erosionMask = true;
		}

		@Override
		public boolean compose(Cell cell, float x, float z) {
			cell.height = 68.5F / height;
			int dx = (int) x - X, dz = (int) z - Z;
			if (dz < 6 || dz >= 10 || dx < 3 || dx > 11) return true;
			cell.height = 59.5F / height;
			cell.fluvialFlags = Cell.RIVER_SURFACE;
			if (dx == 11) {
				cell.fluvialLandform = FluvialLandform.SEA;
				cell.fluvialFlags |= Cell.MOUTH_WATER;
			} else {
				cell.fluvialLandform = FluvialLandform.CHANNEL;
				cell.fluvialBlock = bed((int) x, (int) z);
				cell.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_COARSE_GRAVEL,
					dx == 4 ? ColumnClass.PLACE_POOL : ColumnClass.PLACE_BED, ColumnClass.BAND_WET_EDGE, 1);
				cell.fluvialReach = RiverDeposit.LARGE;
			}
			return true;
		}
	}
}
