package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TestTiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.DrawnLoop;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverGrowth;

@Isolated
class RiverPlantsTest {
	private static final BlockPos SOIL = new BlockPos(8, 64, 8), WATER = SOIL.east();
	private static Holder<Biome> plains;
	private static GeneratorContext context;
	private static Tags<Block> blocks;
	private static Tags<Fluid> fluids;

	static final class Tags<T> implements AutoCloseable {
		private final Field field = MappedRegistry.class.getDeclaredField("tags");
		private final Map<TagKey<T>, List<Holder<T>>> saved = new IdentityHashMap<>();
		private final Registry<T> registry;
		private final Object sets;

		Tags(Registry<T> registry, TagKey<T> key, T element) throws ReflectiveOperationException {
			this.registry = registry;
			this.field.setAccessible(true);
			this.sets = this.field.get(registry);
			registry.getTags().forEach(tag -> this.saved.put(tag.getFirst(), tag.getSecond().stream().toList()));
			var current = new IdentityHashMap<>(this.saved);
			current.put(key, List.of(registry.getHolderOrThrow(registry.getResourceKey(element).orElseThrow())));
			registry.bindTags(current);
		}

		@Override public void close() throws IllegalAccessException {
			this.field.set(this.registry, this.sets);
			this.registry.bindTags(this.saved);
		}
	}

	@BeforeAll static void start() throws Exception {
		TestContexts.bootstrapMinecraft();
		plains = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
		context = TestContexts.cached(42);
		blocks = new Tags<>(BuiltInRegistries.BLOCK, BlockTags.DIRT, Blocks.DIRT);
		fluids = new Tags<>(BuiltInRegistries.FLUID, FluidTags.WATER, Fluids.WATER);
	}

	@AfterAll static void finish() throws Exception {
		if (fluids != null) fluids.close();
		if (blocks != null) blocks.close();
		if (context != null) context.close();
	}

	private static class Bank extends RiverPlants.Patch {
		final Cell ground = new Cell();
		boolean snow;

		Bank() { this(new FreezeTestChunk(new ChunkPos(0, 0), plains), RiverPlantsTest.context); }

		Bank(FreezeTestChunk chunk, GeneratorContext context) {
			super(0, 0, 42, context, chunk.reader(), chunk);
			ground.fluvialFlags = Cell.RIVER_SURFACE | Cell.RIVER_PLANTS;
			chunk.setBlockState(SOIL, Blocks.DIRT.defaultBlockState(), false);
			chunk.setBlockState(WATER, Blocks.WATER.defaultBlockState(), false);
			chunk.setBlockState(WATER.below(), Blocks.MUD.defaultBlockState(), false);
		}

		@Override Cell cell(int x, int z) { return ground; }
		@Override int water(int x, int z) { return x == 9 && z == 8 ? 64 : WaterSurfaceResolver.NO_WATER; }
		@Override int floor(int x, int z) { return water(x, z) == 64 ? 63 : 64; }
		@Override boolean cold(int x, int z) { return snow; }
		boolean reeds() { return RiverVegetation.reeds(this, 8, 64, 8, state(8, 64, 8), 2); }
	}

	@Test void reedsTouchStillWaterAtTheGroundLevelOnly() {
		var p = new Bank();
		assertFalse(RiverVegetation.reeds(p, 7, 64, 8, Blocks.DIRT.defaultBlockState(), 1));
		assertFalse(RiverVegetation.reeds(p, 8, 64, 8, Blocks.GRAVEL.defaultBlockState(), 1));
		p.chunk.setBlockState(WATER.above(), Blocks.WATER.defaultBlockState(), false);
		assertFalse(p.reeds());
		p.chunk.setBlockState(WATER.above(), Blocks.AIR.defaultBlockState(), false);
		assertTrue(p.reeds());
		assertTrue(p.state(8, 66, 8).is(Blocks.SUGAR_CANE));
		assertTrue(p.state(9, 64, 8).getFluidState().isSourceOfType(Fluids.WATER));
	}

	@Test void aMissingReedDoesNotPutAnHerbAtTheWater() {
		var p = new Bank();
		p.ground.fluvialClass = ColumnClass.of(0, 0, ColumnClass.BAND_WET_EDGE, 0);
		p.chunk.setBlockState(WATER, Blocks.AIR.defaultBlockState(), false);
		RiverVegetation.bank(p, 8, 8, p.ground, 1, 0);
		assertTrue(p.state(8, 65, 8).isAir());
		assertEquals(0, p.plants + p.reeds);
		p.chunk.setBlockState(WATER, Blocks.WATER.defaultBlockState(), false);
		RiverVegetation.bank(p, 8, 8, p.ground, 1, 0);
		assertEquals(1, p.reeds);
		assertTrue(p.state(8, 65, 8).is(Blocks.SUGAR_CANE));
	}

	@Test void reedsOnLakeSoilRequireStillWaterAtTheSameLevel() {
		var p = new Bank();
		p.ground.fluvialFlags = Cell.RIVER_SURFACE | Cell.RIVER_PLANTS;
		p.ground.fluvialReach = RiverDeposit.shore(RiverDeposit.LOW, ColumnClass.GRAIN_MUD);
		p.chunk.setBlockState(WATER, Blocks.AIR.defaultBlockState(), false);
		RiverVegetation.shore(p, 8, 8, p.ground, 1, 0);
		assertTrue(p.state(8, 65, 8).isAir());
		p.chunk.setBlockState(WATER, Blocks.WATER.defaultBlockState(), false);
		RiverVegetation.shore(p, 8, 8, p.ground, 1, 0);
		assertEquals(1, p.reeds);
		assertTrue(p.state(8, 65, 8).is(Blocks.SUGAR_CANE));
		assertTrue(p.state(9, 64, 8).getFluidState().isSourceOfType(Fluids.WATER));
	}

	@Test void waterloggedRootsNeverCreateASpringOrCoverAFall() {
		var p = new Bank();
		assertFalse(RiverVegetation.root(p, 9, 65, 8));
		p.chunk.setBlockState(WATER.south(), Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 3), false);
		assertFalse(RiverVegetation.root(p, 9, 64, 8));
		assertFalse(p.reeds());
		p.chunk.setBlockState(WATER.south(), Blocks.AIR.defaultBlockState(), false);
		assertTrue(RiverVegetation.root(p, 9, 64, 8));
		assertTrue(p.state(9, 64, 8).is(Blocks.MANGROVE_ROOTS));
		assertTrue(p.state(9, 64, 8).getFluidState().isSourceOfType(Fluids.WATER));
		assertTrue(p.state(9, 65, 8).isAir());
		assertFalse(RiverVegetation.root(p, 9, 64, 8));
		p.chunk.setBlockState(WATER.east(), Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 3), false);
		assertFalse(p.reeds());
		p.chunk.setBlockState(WATER.east(), Blocks.AIR.defaultBlockState(), false);
		assertTrue(p.reeds());
	}

	@Test void reedsLeaveRillSourcesAloneEvenWhenWaterlogged() {
		var preset = TestContexts.preset();
		var ctx = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, 1,
			TestContexts.BATCH_COUNT, new FluvialOverlay() {
				@Override public boolean owns(float x, float z) { return x == WATER.getX() && z == WATER.getZ(); }
				@Override public void mark(Cell cell, float x, float z) { cell.fluvialLandform = FluvialLandform.RILL; }
				@Override public boolean compose(Cell cell, float x, float z) { return false; }
			});
		try {
			var p = new Bank(new FreezeTestChunk(new ChunkPos(0, 0), plains), ctx);
			assertFalse(p.reeds());
			p.chunk.setBlockState(WATER, Blocks.MANGROVE_ROOTS.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true), false);
			assertFalse(p.reeds());
		} finally {
			ctx.close();
		}
	}

	@Test void glacierLakeRefusesPadsAndSubmergedPlantsButStillSuppliesCane() {
		var preset = TestContexts.preset().forNewWorld();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.glaciers().enabled = true;
		for (boolean contact : new boolean[] {true, false}) {
			var ctx = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, 1,
				TestContexts.BATCH_COUNT, new FluvialOverlay() {
					@Override public boolean owns(float x, float z) { return true; }
					@Override public void mark(Cell cell, float x, float z) { cell.fluvialLandform = FluvialLandform.LAKE; }
					@Override public boolean compose(Cell cell, float x, float z) { return false; }
					@Override public boolean iceLake(int x, int z, Heightmap map) {
						return contact && z == WATER.getZ() && (x == WATER.getX() || x == SOIL.getX());
					}
				});
			try {
				var p = new Bank(new FreezeTestChunk(new ChunkPos(0, 0), plains), ctx);
				assertTrue(p.reeds());
				assertTrue(p.chunk.getBlockState(SOIL.above()).is(Blocks.SUGAR_CANE));
				assertEquals(!contact, p.put(9, 65, 8, Blocks.LILY_PAD.defaultBlockState()));
				assertTrue(p.chunk.getBlockState(WATER.above()).is(contact ? Blocks.AIR : Blocks.LILY_PAD));
				assertEquals(!contact, p.immerse(9, 64, 8, Blocks.SEAGRASS.defaultBlockState()));
				assertTrue(p.chunk.getBlockState(WATER).is(contact ? Blocks.WATER : Blocks.SEAGRASS));
				var roots = new Bank(new FreezeTestChunk(new ChunkPos(0, 0), plains), ctx);
				assertEquals(!contact, RiverVegetation.root(roots, 9, 64, 8));
				assertTrue(roots.chunk.getBlockState(WATER).is(contact ? Blocks.WATER : Blocks.MANGROVE_ROOTS));
			} finally {
				ctx.close();
			}
		}
	}

	@Test void reedsAndRootsSurviveEitherChunkOrder() {
		var soil = new BlockPos(15, 64, 8);
		var water = soil.east();
		// Both columns draw a stand here, with a three-block cane and a root in the shallows.
		var ctx = TestContexts.cached(8);
		try {
			TestTiles.edit(ctx, tile -> {
				var bank = tile.lookup(soil.getX(), soil.getZ()).reset();
				bank.fluvialFlags = Cell.RIVER_SURFACE | Cell.RIVER_PLANTS;
				bank.fluvialGrowth = RiverGrowth.BELT;
				bank.fluvialLandform = FluvialLandform.BANK;
				bank.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_LEAVE, ColumnClass.PLACE_NONE, ColumnClass.BAND_WET_EDGE, 0);
				bank.height = ctx.levels.scale(soil.getY());
				var bed = tile.lookup(water.getX(), water.getZ()).reset();
				bed.fluvialFlags = Cell.RIVER_SURFACE | Cell.RIVER_PLANTS;
				bed.fluvialGrowth = RiverGrowth.BELT;
				bed.fluvialLandform = FluvialLandform.CHANNEL;
				bed.fluvialClass = ColumnClass.of(ColumnClass.GRAIN_MUD, ColumnClass.PLACE_BED, ColumnClass.BAND_NONE, 0);
				bed.fluvialReach = RiverDeposit.SWAMP;
				bed.height = ctx.levels.scale(water.getY() - 1);
				bed.fluvialWaterLevel = ctx.levels.scale(water.getY());
			});
			var tile = ctx.cache.provideAtChunk(0, 0);
			for (boolean bankFirst : new boolean[] {true, false}) {
				var bank = new FreezeTestChunk(new ChunkPos(soil), plains);
				var bed = new FreezeTestChunk(new ChunkPos(water), plains);
				bank.setBlockState(soil, Blocks.DIRT.defaultBlockState(), false);
				bed.setBlockState(water.below(), Blocks.MUD.defaultBlockState(), false);
				bed.setBlockState(water, Blocks.WATER.defaultBlockState(), false);
				var level = neighbours(bank, bed);
				for (var chunk : bankFirst ? List.of(bank, bed) : List.of(bed, bank)) {
					var patch = RiverPlants.place(tile.getChunkReader(chunk.getPos().x, 0), ctx, level, chunk);
					assertNotNull(patch);
					assertEquals(1, chunk == bank ? patch.reeds : patch.roots, "bank first: " + bankFirst);
				}
				for (int i = 1; i <= 3; i++) assertTrue(bank.getBlockState(soil.above(i)).is(Blocks.SUGAR_CANE));
				assertTrue(bed.getBlockState(water).is(Blocks.MANGROVE_ROOTS));
				assertTrue(bed.getFluidState(water).isSourceOfType(Fluids.WATER));
				assertTrue(bed.getBlockState(water.above()).isAir());
			}
		} finally {
			ctx.close();
		}
	}

	private static WorldGenLevel neighbours(FreezeTestChunk bank, FreezeTestChunk bed) {
		return (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(), new Class<?>[] { WorldGenLevel.class },
			(proxy, method, args) -> {
				var pos = (BlockPos) args[0];
				var chunk = pos.getX() < bed.getPos().getMinBlockX() ? bank : bed;
				return switch (method.getName()) {
					case "getBiome" -> plains;
					case "getBlockState" -> chunk.getBlockState(pos);
					case "getFluidState" -> chunk.getFluidState(pos);
					case "isWaterAt" -> chunk.getFluidState(pos).is(FluidTags.WATER);
					default -> throw new AssertionError(method);
				};
			});
	}

	@Test void snowAndBareBarsHaveNoRiverPlants() {
		var p = new Bank();
		p.snow = true;
		assertFalse(p.reeds());
		assertFalse(RiverVegetation.root(p, 9, 64, 8));
		p.snow = false;
		p.ground.fluvialClass = ColumnClass.of(1, ColumnClass.PLACE_BAR, ColumnClass.BAND_WET_EDGE, 0);
		p.ground.fluvialFlags = Cell.RIVER_SURFACE | Cell.RIVER_PLANTS;
		p.ground.fluvialGrowth = 6;
		RiverVegetation.place(p);
		assertEquals(0, p.plants + p.roots + p.reeds);
	}

	@Test void guestReedsAndAnIsolatedShrubShareTheExistingPlantPass() {
		var p = new Bank();
		RiverVegetation.oasis(p, 8, 8, 1, 0);
		assertEquals(1, p.reeds);
		assertTrue(p.state(8, 65, 8).is(Blocks.SUGAR_CANE));
		for (int x : new int[] {3, 4}) {
			p.chunk.setBlockState(new BlockPos(x, 64, 4), Blocks.DIRT.defaultBlockState(), false);
			RiverVegetation.oasis(p, x, 4, 1, 0);
		}
		assertEquals(1, p.shrubs);
		assertTrue(p.state(3, 65, 4).is(Blocks.AZALEA));
		assertTrue(p.state(4, 65, 4).is(Blocks.SHORT_GRASS));
	}

	@Test void aDrawnLoopSiltsAtBothEndsAndGrowsOverInTheWarmPlain() {
		try (var reader = DrawnLoop.reader(true, true); var old = DrawnLoop.reader(false, false)) {
			var sample = new BlockSample();
			for (int z : new int[]{40, 88}) {
				old.sampleForPlacement(16, z, 77.625, sample);
				assertEquals(BlockSample.OXBOW, sample.landform);
				assertEquals(74.625, sample.water);
				assertEquals(72.625, sample.bed);
				reader.sampleForPlacement(16, z, 77.625, sample);
				assertTrue(Double.isNaN(sample.water));
				assertEquals(76.625, sample.height);
				reader.sampleForPlacement(24, z, 77.625, sample);
				assertTrue(Double.isNaN(sample.water));
				assertEquals(BlockSample.WETLAND, sample.landform);
				assertTrue(RiverDeposit.silt(RiverDeposit.describe(reader, sample, 24, z)));
				int first = 0, deep = 0;
				for (int x = 25; x <= 72; x++) {
					reader.sampleForPlacement(x, z, 77.625, sample);
					if (Double.isNaN(sample.water)) continue;
					assertEquals(74.625, sample.water);
					if (first == 0) {
						first = x;
						assertEquals(1, sample.water - sample.bed);
					}
					if (sample.water - sample.bed >= 2) deep++;
				}
				assertTrue(first >= 30 && first <= 39);
				assertTrue(deep > 0);
			}
			reader.sampleForPlacement(97, 64, 77.625, sample);
			assertTrue(sample.water - sample.bed >= 3);
			var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 127, 127);
			var overlay = new RealisticFluvialOverlay(List.of(island), 256);
			var warm = plantsOnLoop(overlay, BiomeType.SAVANNA);
			assertTrue(warm[0] > 0 && warm[1] > 0 && warm[2] > 0, java.util.Arrays.toString(warm));
			assertArrayEquals(new int[3], plantsOnLoop(overlay, BiomeType.TUNDRA));
		}
	}

	private static int[] plantsOnLoop(RealisticFluvialOverlay overlay, BiomeType climate) {
		var levels = new Levels(256, 41);
		var scratch = overlay.newScratch();
		int[] totals = new int[3];
		for (int cz : new int[]{2, 5}) for (int cx = 1; cx <= 4; cx++) {
			var chunk = new FreezeTestChunk(new ChunkPos(cx, cz), plains);
			var loopCells = new Cell[256];
			var p = new RiverPlants.Patch(cx << 4, cz << 4, 42, context, chunk.reader(), chunk) {
				@Override Cell cell(int x, int z) { return loopCells[(z & 15) * 16 + (x & 15)]; }
				@Override int floor(int x, int z) { return WaterSurfaceResolver.floorY(cell(x, z), levels); }
				@Override int water(int x, int z) { return WaterSurfaceResolver.surfaceY(cell(x, z), levels); }
				@Override Holder<Biome> biome(int x, int z) { return plains; }
			};
			for (int i = 0; i < 256; i++) {
				int x = p.x0 + (i & 15), z = p.z0 + (i >> 4);
				Cell cell = loopCells[i] = new Cell();
				cell.biome = climate;
				cell.height = 77.625F / 256;
				overlay.compose(cell, x, z, scratch);
				int bed = p.floor(x, z);
				chunk.setBlockState(new BlockPos(x, bed, z), Blocks.DIRT.defaultBlockState(), false);
				for (int y = bed + 1; y <= p.water(x, z); y++) {
					chunk.setBlockState(new BlockPos(x, y, z), Blocks.WATER.defaultBlockState(), false);
				}
			}
			RiverVegetation.place(p);
			for (int i = 0; i < 256; i++) {
				int x = p.x0 + (i & 15), z = p.z0 + (i >> 4);
				if (p.state(x, 75, z).is(Blocks.SUGAR_CANE)) totals[0]++;
				if (p.state(x, 75, z).is(Blocks.LILY_PAD)) totals[1]++;
				if (p.state(x, p.floor(x, z) + 1, z).is(Blocks.SEAGRASS)) totals[2]++;
			}
		}
		return totals;
	}

	@Test void aWetHollowHasPlantsWithoutARiverRowAndCaneOnlyAtStillWater() {
		var p = new Bank();
		var c = p.ground;
		c.fluvialFlags = Cell.RIVER_SURFACE | Cell.RIVER_PLANTS;
		c.fluvialReach = RiverDeposit.shore(RiverDeposit.SWAMP, ColumnClass.GRAIN_LEAVE);
		c.fluvialGrowth = RiverGrowth.BELT;
		assertTrue(RiverPlants.classified(c));
		assertSame(Blocks.MUD, RiverCover.choose(c, false, false, false, false, 0, 0));
		assertNull(RiverCover.choose(c, false, true, false, false, 0, 0));
		RiverVegetation.oldBed(p, 8, 8, c, 1, 0);
		assertEquals(1, p.reeds);
		assertTrue(p.state(8, 65, 8).is(Blocks.SUGAR_CANE));
		assertTrue(p.state(9, 64, 8).getFluidState().isSourceOfType(Fluids.WATER));
		p.chunk.setBlockState(new BlockPos(4, 64, 4), Blocks.DIRT.defaultBlockState(), false);
		RiverVegetation.oldBed(p, 4, 4, c, 1, 0);
		assertEquals(1, p.reeds);
		assertEquals(1, p.plants);
	}

	@Test void aGullyWithoutRiverRowsGetsItsCoverButNoWater() {
		var p = new Bank();
		var c = p.ground;
		c.fluvialRill = new RillPlan.Column(8, 8, 64, 64, RillPlan.Role.DRY_GULLY);
		c.fluvialFlags = 0;
		assertFalse(RiverPlants.classified(c));
		assertFalse(RiverCover.applies(c));
		c.fluvialFlags = Cell.RIVER_SURFACE;
		assertTrue(RiverCover.applies(c));
		assertFalse(RiverPlants.classified(c));
		assertFalse(p.clear(8, 65, 8));
		c.fluvialFlags = Cell.RIVER_SURFACE | Cell.RIVER_PLANTS;
		assertTrue(RiverPlants.classified(c));
		assertTrue(RiverCover.applies(c));
		int turf = 0;
		for (int x = 1; x <= 12; x++) for (int z = 1; z <= 12; z++) {
			var pos = new BlockPos(x, 64, z);
			if (pos.equals(WATER)) continue;
			var soil = CreekCover.bed(c, false, 42, x, z);
			assertTrue(soil == Blocks.GRASS_BLOCK || soil == Blocks.COARSE_DIRT || soil == Blocks.GRAVEL);
			if (soil == Blocks.GRASS_BLOCK) turf++;
			p.chunk.setBlockState(pos, Blocks.DIRT.defaultBlockState(), false);
			CreekCover.plant(p, x, z, c);
			assertTrue(p.state(x, 65, z).getFluidState().isEmpty());
		}
		assertTrue(turf > 0 && turf < 143);
		assertTrue(p.plants > 0 && p.plants < 143);
		assertTrue(p.boulders > 0 && p.boulders <= 3);
		assertNull(CreekCover.bed(c, true, 42, 8, 8));
	}

	@Test void aSpringHasMossyStoneAndAWetMeadowHasSoil() {
		Cell c = new Cell();
		c.fluvialFlags = Cell.RIVER_SURFACE | Cell.RIVER_PLANTS;
		c.fluvialRill = new RillPlan.Column(8, 8, 63, 64, RillPlan.Role.SPRING);
		assertTrue(RiverPlants.classified(c));
		assertSame(Blocks.MOSSY_COBBLESTONE, CreekCover.bed(c, false, 42, 8, 8));
		c.fluvialRill = new RillPlan.Column(8, 8, 63, 64, RillPlan.Role.WET_MEADOW);
		assertTrue(RiverPlants.classified(c));
		var bed = CreekCover.bed(c, false, 42, 8, 8);
		assertTrue(bed == Blocks.MUD || bed == Blocks.CLAY);
		assertEquals(64, c.fluvialRill.waterY());
		c.fluvialRill = new RillPlan.Column(8, 8, 63, 64, RillPlan.Role.CREEK);
		assertFalse(RiverPlants.classified(c));
	}

	@Test void aChunkWithoutAClassReturnsBeforeAnyWorldAccess() {
		var ctx = TestContexts.cached(42);
		try {
			TestTiles.edit(ctx, tile -> {
				var spot = tile.lookup(31, 15);
				spot.fluvialFlags = Cell.RIVER_SURFACE | Cell.RIVER_PLANTS;
				spot.fluvialClass = ColumnClass.of(1, ColumnClass.PLACE_STEP, 0, 4);
				spot.fluvialGrowth = (byte) (RiverGrowth.ROCKS | 5);
			});
			var tile = ctx.cache.provideAtChunk(0, 0);
			var empty = tile.getChunkReader(0, 0);
			assertFalse(empty.hasRiverClass());
			assertNull(RiverPlants.place(empty, null, null, null));
			var other = tile.getChunkReader(1, 0);
			assertTrue(other.hasRiverClass());
			assertEquals(RiverGrowth.ROCKS | 5, other.getCell(31, 15).fluvialGrowth);
		} finally {
			ctx.close();
		}
	}
}
