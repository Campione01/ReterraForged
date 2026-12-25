package raccoonman.reterraforged.world.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.SyntheticOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlacement;

class HydrologySearchWorldgenTest {
	private static final int SEED = 42;
	private static final int MIN_Y = 64;
	private static final int HEIGHT = 32;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void warmSamplersCannotSkipLazyReadinessOrTheSearchDeadline() {
		class Decisions implements FluvialOverlay, FluvialOverlay.Lazy {
			boolean available = true;
			@Override public boolean owns(float x, float z) { return false; }
			@Override public void mark(Cell cell, float x, float z) { throw new AssertionError(); }
			@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError(); }
			@Override public boolean ready(int x0, int z0, int x1, int z1) { return available; }
			@Override public void request(int x0, int z0, int x1, int z1, Priority priority) { throw new AssertionError(); }
			@Override public void requireSearchReady(int x, int z) {
				if (!available) throw HydrologySearch.unavailable();
			}
		}
		var overlay = new Decisions();
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), SEED,
			TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		try {
			var clock = new AtomicLong();
			var shared = new CellSampler.Cache2d();
			var explicit = FluvialWaterPlacement.tileCells();
			float cold;
			try (var search = HydrologySearch.open(overlay, true, clock::get)) {
				cold = shared.getAndUpdate(context.lookup, 0, 0, true).height;
				assertThrows(HydrologySearch.Unavailable.class, () -> explicit.getAndUpdate(context.lookup, 0, 0, true));
				assertTrue(HydrologySearch.incomplete());
			}
			assertNull(context.cache.provideIfPresent(0, 0));
			var reader = context.cache.provideAtChunk(0, 0).getChunkReader(0, 0);
			var sampler = new CellSampler(() -> context.lookup, CellSampler.Field.HEIGHT);
			var local = sampler.new CacheChunk(reader, null, 0, 0);
			var at = new DensityFunction.SinglePointContext(0, 64, 0);
			float formal = shared.getAndUpdate(context.lookup, 0, 0, true).height;
			try (var search = HydrologySearch.open(overlay, false, clock::get)) {
				assertFalse(context.lookup.applyCell(new Cell(), 0, 0, false, true));
				assertEquals(cold, shared.getAndUpdate(context.lookup, 0, 0, true).height);
				assertEquals(formal, explicit.getAndUpdate(context.lookup, 0, 0, true).height);
				assertEquals(cold, sampler.compute(at));
				assertFalse(HydrologySearch.incomplete());
				overlay.available = false;
				assertThrows(HydrologySearch.Unavailable.class, () -> shared.getAndUpdate(context.lookup, 0, 0, true));
				assertThrows(HydrologySearch.Unavailable.class, () -> local.compute(at));
				assertThrows(HydrologySearch.Unavailable.class, () -> sampler.compute(at));
				assertTrue(HydrologySearch.incomplete());
				overlay.available = true;
				assertEquals(cold, shared.getAndUpdate(context.lookup, 0, 0, true).height);
				assertEquals(cold, sampler.compute(at));
				clock.set(TimeUnit.SECONDS.toNanos(1));
				assertThrows(HydrologySearch.Limit.class, () -> shared.getAndUpdate(context.lookup, 0, 0, true));
				assertThrows(HydrologySearch.Limit.class, () -> explicit.getAndUpdate(context.lookup, 0, 0, true));
				assertThrows(HydrologySearch.Limit.class, () -> local.compute(at));
				assertThrows(HydrologySearch.Limit.class, () -> sampler.compute(at));
			}
			assertEquals(formal, shared.getAndUpdate(context.lookup, 0, 0, true).height);
		} finally {
			context.close();
		}
	}

	@Test
	void aSearchBetweenTwoReadsOfOneColumnReadsItsOwnTerrainAndLeavesThatOfGeneration() {
		var overlay = new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return false; }
			@Override public void mark(Cell cell, float x, float z) { throw new AssertionError(); }
			@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError(); }
		};
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), SEED,
			TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		try {
			int chunkX = 3, chunkZ = -7, minX = chunkX << 4, minZ = chunkZ << 4;
			var reader = context.cache.provideAtChunk(chunkX, chunkZ).getChunkReader(chunkX, chunkZ);
			var local = new CellSampler(() -> context.lookup, CellSampler.Field.HEIGHT).new CacheChunk(reader, null, chunkX, chunkZ);
			int ownDifferent = 0, besideDifferent = 0;
			// The corners of the chunk's noise cells; those at 16 lie in the next chunks.
			for (int x = minX; x <= minX + 16; x += 4) {
				for (int z = minZ; z <= minZ + 16; z += 4) {
					var at = new DensityFunction.SinglePointContext(x, 64, z);
					double generated = context.cache.provideAtChunk(x >> 4, z >> 4).lookup(x, z).height;
					assertEquals(generated, local.compute(at));
					double searched;
					try (var search = HydrologySearch.open(overlay, false, () -> 0L)) {
						searched = local.compute(at);
						assertEquals((double) new CellSampler.Cache2d().getAndUpdate(context.lookup, x, z, true).height, searched);
					}
					assertEquals(generated, local.compute(at));
					if (searched == generated) continue;
					if (x == minX + 16 || z == minZ + 16) besideDifferent++;
					else ownDifferent++;
				}
			}
			assertTrue(ownDifferent > 0 && besideDifferent > 0, "terrain that the tile filters leave alone would hide which one was read");
		} finally {
			context.close();
		}
	}

	@Test
	void aStructureSearchReadsTheTerrainOfGenerationOrTheLandAndLeavesNoTileBehind() {
		class Decisions implements FluvialOverlay, FluvialOverlay.Lazy {
			boolean available;
			@Override public boolean owns(float x, float z) {
				requireSearchReady((int) x, (int) z);
				return false;
			}
			@Override public boolean intersects(float x0, float z0, float x1, float z1) {
				requireSearchReady((int) x0, (int) z0);
				return false;
			}
			@Override public RangeStatus classifyRange(int x0, int z0, int x1, int z1) {
				return available ? RangeStatus.DECISIONS_READY : RangeStatus.NEEDS_PREPARATION;
			}
			@Override public void mark(Cell cell, float x, float z) { throw new AssertionError(); }
			@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError(); }
			@Override public boolean ready(int x0, int z0, int x1, int z1) { return available; }
			@Override public void request(int x0, int z0, int x1, int z1, Priority priority) { throw new AssertionError(); }
			@Override public void requireSearchReady(int x, int z) {
				if (!available && HydrologySearch.active()) throw HydrologySearch.unavailable();
			}
		}
		var overlay = new Decisions();
		var preset = TestContexts.preset();
		var noise = TestContexts.noise(preset);
		var context = GeneratorContext.makeCached(preset, noise, SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, true, overlay);
		var control = GeneratorContext.makeCached(preset, noise, SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		try {
			var sampler = new CellSampler(() -> context.lookup, CellSampler.Field.HEIGHT);
			var unbound = sampler.new CacheChunk(null, null, 0, 0);
			var at = new DensityFunction.SinglePointContext(200, 64, 200);
			var land = new Cell();
			control.generator.getHeightmap().applyLand(land, 200, 200, true);
			float generated = control.cache.provideAtChunk(12, 12).lookup(200, 200).height;

			try (var search = HydrologySearch.open(overlay, true, () -> 0L)) {
				context.cache.queueAtChunk(12, 12);
			}
			try (var search = HydrologySearch.openStructureLocate(null, overlay, () -> false)) {
				context.cache.queueAtChunk(12, 12);
				assertThrows(HydrologySearch.Unavailable.class, () -> context.cache.provideAtChunk(12, 12));
				assertThrows(HydrologySearch.Unavailable.class, () -> sampler.compute(at));
				try (var scope = HydrologySearch.readLand()) {
					assertEquals(land.height, (float) sampler.compute(at));
					assertEquals(land.height, (float) unbound.compute(at));
				}
				assertThrows(HydrologySearch.Unavailable.class, () -> sampler.compute(at));
				overlay.available = true;
				var workers = context.generator.getExecutor();
				context.generator.setExecutor(batch -> { throw new AssertionError("a search keeps the workers that chunks wait for"); });
				assertEquals(generated, context.cache.provideAtChunk(12, 12).lookup(200, 200).height);
				assertEquals(generated, (float) sampler.compute(at));
				context.generator.setExecutor(workers);
			}
			assertNull(context.cache.provideAtChunkIfPresent(12, 12), "a search leaves no tile, finished or failed, to generation");
			assertEquals(generated, context.cache.provideAtChunk(12, 12).lookup(200, 200).height);
			try (var search = HydrologySearch.openStructureLocate(null, overlay, () -> true)) {
				assertThrows(HydrologySearch.Limit.class, () -> context.cache.provideAtChunk(0, 0));
			}
		} finally {
			try {
				control.close();
			} finally {
				context.close();
			}
		}
	}

	@Test
	void suspendedSameThreadWorldgenMatchesEveryControlBlockAndTheChannelCell() throws ReflectiveOperationException {
		var preset = TestContexts.preset();
		var noise = TestContexts.noise(preset);
		var world = preset.world().properties;
		var overlay = new SyntheticOverlay(SyntheticOverlay.Mode.FULL, 0, 0, new Levels(world.terrainScaler(), world.seaLevel));
		var control = GeneratorContext.makeCached(preset, noise, SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		var nested = GeneratorContext.makeCached(preset, noise, SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		try {
			var expected = generate(control);
			var clock = new AtomicLong();
			Generated actual;
			try (var search = HydrologySearch.open(overlay, true, clock::get)) {
				var token = HydrologySearch.token();
				assertThrows(HydrologySearch.Unavailable.class, () -> nested.lookup.applyCell(new Cell(), 0, 0, true, true));
				clock.set(TimeUnit.SECONDS.toNanos(1));
				assertThrows(HydrologySearch.Limit.class, () -> nested.lookup.applyCell(new Cell(), 0, 0, false, true));
				try (var worker = HydrologySearch.suspend()) {
					actual = generate(nested);
				}
				assertTrue(HydrologySearch.owns(token));
				assertTrue(HydrologySearch.incomplete());
				assertThrows(HydrologySearch.Limit.class, HydrologySearch::checkTime);
			}
			assertFalse(HydrologySearch.active());
			assertEquals(FluvialLandform.CHANNEL, expected.center().fluvialLandform);
			assertEquals(overlay.channelBed(), expected.center().height);
			assertEquals(overlay.channelWater(), expected.center().fluvialWaterLevel);
			assertEquals(expected.center().fluvialLandform, actual.center().fluvialLandform);
			assertEquals(expected.center().terrain, actual.center().terrain);
			assertEquals(expected.center().height, actual.center().height);
			assertEquals(expected.center().fluvialWaterLevel, actual.center().fluvialWaterLevel);
			assertEquals(expected.center().temperature, actual.center().temperature);
			assertEquals(expected.center().moisture, actual.center().moisture);
			assertBlocksMatch(expected.chunk(), actual.chunk());
		} finally {
			try {
				control.close();
			} finally {
				nested.close();
			}
		}
	}

	private static Generated generate(GeneratorContext context) throws ReflectiveOperationException {
		var dummy = NoiseGeneratorSettings.dummy();
		var shape = NoiseSettings.create(MIN_Y, HEIGHT, dummy.noiseSettings().noiseSizeHorizontal(), dummy.noiseSettings().noiseSizeVertical());
		var caller = Thread.currentThread();
		var reads = new AtomicInteger();
		var cellHeight = new CellSampler(() -> {
			assertSame(caller, Thread.currentThread());
			reads.incrementAndGet();
			return context.lookup;
		}, CellSampler.Field.HEIGHT);
		DensityFunction vertical = DensityFunctions.yClampedGradient(MIN_Y, MIN_Y + HEIGHT, 1.0, -1.0);
		DensityFunction height = DensityFunctions.cache2d(cellHeight.clamp(0.0, 1.0));
		DensityFunction density = DensityFunctions.interpolated(DensityFunctions.add(vertical,
			DensityFunctions.mul(height, DensityFunctions.constant(0.5))));
		DensityFunction zero = DensityFunctions.zero();
		var router = new NoiseRouter(zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, density, zero, zero, zero);
		var settings = new NoiseGeneratorSettings(shape, dummy.defaultBlock(), dummy.defaultFluid(), router,
			dummy.surfaceRule(), dummy.spawnTarget(), MIN_Y, false, false, false, false);
		var registries = VanillaRegistries.createLookup();
		var biomes = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		var plains = registries.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS).value();
		var biome = biomes.register(Biomes.PLAINS, plains, RegistrationInfo.BUILT_IN);
		biomes.freeze();
		var random = RandomState.create(settings, registries.lookupOrThrow(Registries.NOISE), SEED);
		var generator = new NoiseBasedChunkGenerator(new FixedBiomeSource(biome), Holder.direct(settings));
		var chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(MIN_Y, HEIGHT), biomes, null);

		// Supply the fixture's NoiseChunk so the native fill can run synchronously without a ServerLevel or structures.
		var pickerFactory = NoiseBasedChunkGenerator.class.getDeclaredMethod("createFluidPicker", NoiseGeneratorSettings.class);
		pickerFactory.setAccessible(true);
		var picker = (Aquifer.FluidPicker) pickerFactory.invoke(null, settings);
		chunk.getOrCreateNoiseChunk(ignored -> new NoiseChunk(16 / shape.getCellWidth(), random, 0, 0, shape,
			DensityFunctions.BeardifierMarker.INSTANCE, settings, picker, Blender.empty()));
		var fill = NoiseBasedChunkGenerator.class.getDeclaredMethod("doFill", Blender.class, StructureManager.class,
			RandomState.class, ChunkAccess.class, int.class, int.class);
		fill.setAccessible(true);
		assertSame(chunk, fill.invoke(generator, Blender.empty(), null, random, chunk, MIN_Y / shape.getCellHeight(), HEIGHT / shape.getCellHeight()));
		assertTrue(reads.get() > 0, "the native fill must read RTF cells on this thread");
		assertSame(settings.defaultBlock(), chunk.getBlockState(new BlockPos(0, MIN_Y, 0)));
		assertTrue(chunk.getBlockState(new BlockPos(0, MIN_Y + HEIGHT - 1, 0)).isAir());
		var center = new Cell();
		context.lookup.applyCell(center, 0, 0, false, true);
		return new Generated(chunk, center);
	}

	private static void assertBlocksMatch(ProtoChunk expected, ProtoChunk actual) {
		var pos = new BlockPos.MutableBlockPos();
		for (int y = MIN_Y; y < MIN_Y + HEIGHT; y++) {
			for (int z = 0; z < 16; z++) {
				for (int x = 0; x < 16; x++) {
					pos.set(x, y, z);
					assertSame(expected.getBlockState(pos), actual.getBlockState(pos), () -> "block state at " + pos);
				}
			}
		}
	}

	private record Generated(ProtoChunk chunk, Cell center) {}
}
