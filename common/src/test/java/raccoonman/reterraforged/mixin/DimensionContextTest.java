package raccoonman.reterraforged.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import com.google.gson.JsonParser;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.MirrorFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.NoiseFunction;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TestTiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlaySource;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialWorldBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialWorldBinding.FallbackReason;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassUnavailableException;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.structure.StrongholdRingLookup;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialLandTemperature;

class DimensionContextTest {
	private static final ResourceKey<net.minecraft.world.level.Level> FIRST = dimension("first");
	private static final ResourceKey<net.minecraft.world.level.Level> SECOND = dimension("second");
	private static final long SEED = 42L;
	private static final BiFunction<Preset, HolderGetter<Noise>, FluvialWorldBinding.Result> NO_OVERLAY = (preset, noises) -> {
		throw new AssertionError("the dimension requested an overlay");
	};
	private static final Method MAP = method("RandomState", NoiseRouter.class, DensityFunction.Visitor.class,
			NoiseGeneratorSettings.class, HolderGetter.class, long.class);
	private static final Method INITIALIZE = method("initializeContext", ResourceKey.class, Holder.class, RegistryAccess.class,
			BiomeSource.class, BiomeSource.class, BiFunction.class);
	private static BiomeSource cold;
	private static BiomeSource hot;
	private static Holder<NoiseGeneratorSettings> overworldSettings;

	@BeforeAll
	static void loadBiomes() {
		TestContexts.bootstrapMinecraft();
		var registries = VanillaRegistries.createLookup();
		var biomes = registries.lookupOrThrow(Registries.BIOME);
		overworldSettings = registries.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
		var zero = Climate.Parameter.point(0.0F);
		var point = new Climate.ParameterPoint(zero, zero, zero, zero, zero, zero, 0L);
		cold = MultiNoiseBiomeSource.createFromList(new Climate.ParameterList<>(List.of(
				Pair.of(point, biomes.getOrThrow(Biomes.SNOWY_PLAINS)))));
		hot = MultiNoiseBiomeSource.createFromList(new Climate.ParameterList<>(List.of(
				Pair.of(point, biomes.getOrThrow(Biomes.DESERT)))));
	}

	@Test
	void auxiliaryVisitsAndNoiseMarkersDoNotGrantContextToAnUnmarkedRouter() throws Exception {
		DensityFunction ordinaryNoise = new NoiseFunction.Marker(Holder.direct(Noises.constant(0.5F)));
		State unmarked = map(SEED, ordinaryNoise);
		var wrapperField = MixinRandomState.class.getDeclaredField("densityFunctionWrapper");
		wrapperField.setAccessible(true);
		var visitor = (DensityFunction.Visitor) wrapperField.get(unmarked.mixin);
		var externalMarker = marker(CellSampler.Field.HEIGHT);
		// This is the visitor reused by tag and TerraBlender traversals. A later visit cannot change ownership.
		assertInstanceOf(CellSampler.class, externalMarker.mapAll(visitor));
		unmarked.mixin.reterraforged$RTFRandomState$initialize(null);
		assertNull(unmarked.context());
		assertSame(externalMarker, unmarked.mixin.reterraforged$RTFRandomState$wrap(externalMarker));
		Noise noise = Noises.simplex(41, 32, 1);
		assertSame(noise, unmarked.mixin.reterraforged$RTFRandomState$seed(noise));
	}

	@Test
	void independentlyMarkedStatesUseTheirOwnDensityClimateAndTileReads() {
		Preset preset = TestContexts.preset();
		var access = access(preset, true);
		DensityFunction graph = DensityFunctions.add(marker(CellSampler.Field.HEIGHT), DensityFunctions.constant(0.25));
		State first = map(SEED, graph);
		State second = map(SEED + 1, graph);
		try {
			open(first, FIRST, access, cold, NO_OVERLAY);
			open(second, SECOND, access, hot, NO_OVERLAY);
			assertNotSame(first.context(), second.context());
			assertNotSame(first.context().cache, second.context().cache);
			assertNotSame(first.context().lookup.cacheIdentity(), second.context().lookup.cacheIdentity());
			assertSame(cold, first.mixin.reterraforged$RTFRandomState$biomeSource());
			assertSame(hot, second.mixin.reterraforged$RTFRandomState$biomeSource());
			read(first);
			read(second);
			var firstTile = first.context().cache.provideAtChunk(-4, -4);
			var secondTile = second.context().cache.provideAtChunk(-4, -4);
			assertNotSame(firstTile, secondTile);
			TestTiles.assertSameValues(firstTile.lookup(-64, -64), firstTile.getChunkReader(-4, -4).getCell(-64, -64), "the same column");
			read(first);
			read(second);
		} finally {
			first.close();
			second.close();
		}
	}

	@Test
	void invalidMarkerAndMissingDependenciesFailWithoutPublishingAContext() {
		assertTrue(CellSampler.Marker.CODEC.codec().parse(JsonOps.INSTANCE,
				JsonParser.parseString("{\"field\":\"bad_marker\"}")).error().isPresent());
		State state = map(SEED, marker(CellSampler.Field.HEIGHT));
		try {
			assertNamedFailure(state, RegistryAccess.EMPTY, RTFRegistries.PRESET.location());
			var preset = TestContexts.preset();
			open(state, FIRST, access(preset, true), cold, NO_OVERLAY);
			assertNotNull(state.context());
			assertNamedFailure(state, access(preset, false), RTFRegistries.NOISE.location());
			assertNull(state.mixin.reterraforged$RTFRandomState$biomeSource());
			open(state, FIRST, access(preset, true), cold, NO_OVERLAY);
			read(state);
		} finally {
			state.close();
		}
	}

	@Test
	void repeatedWorkerLookupsAndCloseAndReopenStayInTheirOwnContext() throws Exception {
		var access = access(TestContexts.preset(), true);
		DensityFunction graph = marker(CellSampler.Field.HEIGHT);
		State first = map(SEED, graph);
		State second = map(SEED + 1, graph);
		try (var worker = Executors.newSingleThreadExecutor()) {
			open(first, FIRST, access, cold, NO_OVERLAY);
			open(second, SECOND, access, hot, NO_OVERLAY);
			GeneratorContext original = first.context();
			long firstPin = worker.submit(() -> read(first)).get();
			long secondPin = worker.submit(() -> read(second)).get();
			assertNotEquals(firstPin, secondPin, "the selected seeds must sample different terrain");
			for (int i = 0; i < 3; i++) {
				assertEquals(firstPin, worker.submit(() -> read(first)).get());
				assertEquals(secondPin, worker.submit(() -> read(second)).get());
			}
			first.close();
			assertNull(first.context());
			assertEquals(secondPin, worker.submit(() -> read(second)).get());
			open(first, FIRST, access, cold, NO_OVERLAY);
			assertNotSame(original, first.context());
			assertEquals(firstPin, worker.submit(() -> read(first)).get());
		} finally {
			first.close();
			second.close();
		}
	}

	@Test
	void unmatchedRealisticAliasesKeepBaseTerrainAndTheOverworldRetainsItsClimateAndSession() {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var access = access(preset, true);
		DensityFunction graph = marker(CellSampler.Field.HEIGHT);
		State overworld = map(SEED, graph);
		var registry = FluvialOverlayRegistry.global();
		var landscape = new TestLandscape();
		var server = new Object();
		var binding = landscape.binding(registry);
		try {
			openRealistic(overworld, net.minecraft.world.level.Level.OVERWORLD, access, cold, binding, server, overworldSettings);
			LandTemperature climate = landscape.overlay.landTemperature();
			assertNotNull(climate);
			var target = Climate.target(0, 0, 0, 0, 0, 0);
			assertTrue(climate.baseTemperature(target) < FluvialLandTemperature.of(hot).baseTemperature(target));
			try (State undetected = map(SEED, graph); State seedMismatch = map(SEED + (1L << 32), graph)) {
				var noKey = openRealistic(undetected, FIRST, access, hot, binding, server, Holder.direct(overworldSettings.value()));
				var wrongSeed = openRealistic(seedMismatch, SECOND, access, hot, binding, server, overworldSettings);
				assertEquals(FallbackReason.NOT_DETECTED, noKey.fallbackReason());
				assertEquals(FallbackReason.SEED_MISMATCH, wrongSeed.fallbackReason());
				for (State alias : List.of(undetected, seedMismatch)) {
					assertSame(hot, alias.mixin.reterraforged$RTFRandomState$biomeSource());
					assertEquals(HydrologyMode.FLAT, alias.context().preset.rivers().hydrologyMode);
					assertNull(alias.context().fluvialOverlay());
					assertNotSame(overworld.context().cache, alias.context().cache);
					assertSame(climate, landscape.overlay.landTemperature());
					assertEquals(HydrologyMode.REALISTIC, preset.rivers().hydrologyMode);
				}
			}
			assertEquals(0, landscape.closed);
			assertSame(landscape.overlay, registry.overworldOf(server).overlay());
		} finally {
			overworld.close();
		}
		assertEquals(1, landscape.closed);
		assertNull(registry.overworldOf(server));
	}

	@Test
	void mirrorContextsUseTheirOwnCachesAndTheOwnersClimateThroughCloseAndReopen() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var access = access(preset, true);
		var registry = FluvialOverlayRegistry.global();
		var landscape = new TestLandscape();
		var server = new Object();
		var binding = landscape.binding(registry);
		var graph = marker(CellSampler.Field.HEIGHT);
		try (State owner = map(SEED, graph); State alias = map(SEED, graph)) {
			openRealistic(owner, net.minecraft.world.level.Level.OVERWORLD, access, cold, binding, server, overworldSettings);
			var ownerClimate = landscape.overlay.landTemperature();
			var bound = openRealistic(alias, SECOND, access, hot, binding, server, overworldSettings);
			var mirror = assertInstanceOf(MirrorFluvialOverlay.class, bound.overlay());
			assertSame(mirror, alias.context().fluvialOverlay());
			assertTrue(mirror.isLiveMirrorOf(landscape.overlay));
			assertSame(ownerClimate, mirror.landTemperature());
			assertSame(hot, alias.mixin.reterraforged$RTFRandomState$biomeSource());
			assertSame(preset, alias.context().preset);
			assertNull(bound.registration());
			assertNull(bound.session());
			assertNotSame(owner.context().cache, alias.context().cache);
			assertNotSame(owner.context().lookup.cacheIdentity(), alias.context().lookup.cacheIdentity());
			long ownerPin = read(owner);
			assertEquals(ownerPin, read(alias), "the real contexts disagree on identical terrain inputs");
			assertEquals(1, landscape.overlay.binds);

			mirror.bindLandTemperature(FluvialLandTemperature.of(hot));
			alias.close();
			assertSame(ownerClimate, landscape.overlay.landTemperature());
			assertEquals(0, landscape.overlay.releases);
			assertEquals(0, landscape.closed);
			assertEquals(1, landscape.opened);
			var reopened = openRealistic(alias, SECOND, access, hot, binding, server, overworldSettings);
			assertNotSame(mirror, reopened.overlay());
			assertTrue(assertInstanceOf(MirrorFluvialOverlay.class, reopened.overlay()).isLiveMirrorOf(landscape.overlay));
			assertSame(ownerClimate, reopened.overlay().landTemperature());
			assertEquals(ownerPin, read(alias), "the reopened mirror must read the same terrain from its new cache");
		}
		assertEquals(1, landscape.opened);
		assertEquals(1, landscape.closed);
		assertEquals(1, landscape.overlay.binds);
		assertEquals(1, landscape.overlay.releases);
		assertNull(registry.overworldOf(server));
	}

	@Test
	void ownerCloseRefusesWarmDensityTileRingAndOverlayReads() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var access = access(preset, true);
		var registry = FluvialOverlayRegistry.global();
		var landscape = new TestLandscape();
		var server = new Object();
		var binding = landscape.binding(registry);
		var graph = marker(CellSampler.Field.HEIGHT);
		try (State owner = map(SEED, graph); State alias = map(SEED, graph)) {
			openRealistic(owner, net.minecraft.world.level.Level.OVERWORLD, access, cold, binding, server, overworldSettings);
			var result = openRealistic(alias, SECOND, access, hot, binding, server, overworldSettings);
			var mirror = assertInstanceOf(MirrorFluvialOverlay.class, result.overlay());
			var context = alias.context();
			var sampler = assertInstanceOf(CellSampler.class, alias.router.finalDensity());
			var point = new DensityFunction.SinglePointContext(-64, 64, -64);
			sampler.compute(point);
			var warmTile = context.cache.provideAtChunk(-4, -4);
			assertSame(warmTile, context.cache.provideAtChunkIfPresent(-4, -4));
			var cachedNoise = sampler.new CacheChunk(warmTile.getChunkReader(-4, -4), null, -4, -4);
			cachedNoise.compute(point);

			owner.close();
			assertEquals(1, landscape.closed);
			assertFalse(mirror.isLiveMirrorOf(landscape.overlay));
			assertThrows(LandmassUnavailableException.class, () -> sampler.compute(point), "a same-quart cached density read");
			assertThrows(LandmassUnavailableException.class, () -> cachedNoise.compute(point), "an existing noise chunk reader");
			assertThrows(LandmassUnavailableException.class, () -> context.cache.provideAtChunk(-4, -4), "a warm tile read");
			assertThrows(LandmassUnavailableException.class, () -> context.cache.provideAtChunkIfPresent(-4, -4), "a nonloading tile read");
			assertThrows(LandmassUnavailableException.class, () -> context.lookup.applyCell(new Cell(), -64, -64, false), "a warm cell read");
			assertThrows(LandmassUnavailableException.class, () -> StrongholdRingLookup.fromTerrain(context.lookup,
				() -> context.lookup.applyCell(new Cell(), -64, -64, false)), "a ring-scope cell read");
			assertThrows(LandmassUnavailableException.class, () -> FluvialOverlay.ready(mirror, -64, -64, -64, -64));
			assertThrows(LandmassUnavailableException.class, () -> FluvialOverlay.request(mirror, -64, -64, -64, -64, FluvialOverlay.Priority.ARRIVAL));

			openRealistic(owner, net.minecraft.world.level.Level.OVERWORLD, access, cold, binding, server, overworldSettings);
			assertFalse(mirror.isLiveMirrorOf(landscape.overlay), "the old borrow must not acquire the new registration even for the same overlay object");
			assertThrows(LandmassUnavailableException.class, () -> sampler.compute(point));
		}
	}

	@Test
	void aNonPersistentOverworldKeepsItsPresetWithoutOpeningARealisticSession() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var landscape = new TestLandscape();
		var binding = landscape.binding(FluvialOverlayRegistry.global());
		try (var owner = map(SEED, marker(CellSampler.Field.HEIGHT))) {
			var result = open(owner, net.minecraft.world.level.Level.OVERWORLD, access(preset, true), cold, (selected, noises) -> {
				var request = new FluvialOverlayRequest(Path.of("test-world"), ResourceManager.Empty.INSTANCE,
					"minecraft:overworld", owner.seed, selected, noises);
				return binding.bind(true, false, new Object(), overworldSettings, request);
			});
			assertEquals(FluvialWorldBinding.FallbackReason.NOT_PERSISTENT, result.fallbackReason());
			assertSame(preset, owner.context().preset);
			assertNull(owner.context().fluvialOverlay());
			assertEquals(0, landscape.opened);
		}
	}

	@Test
	void aFailedOverworldInitWithdrawsTheRegistrationAndClosesItsSession() {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		State state = map(SEED, marker(CellSampler.Field.HEIGHT));
		var registry = FluvialOverlayRegistry.global();
		var server = new Object();
		var closed = new AtomicInteger();
		var overlay = new TestOverlay(true);
		var error = assertThrows(IllegalStateException.class, () -> open(state, net.minecraft.world.level.Level.OVERWORLD,
				access(preset, true), hot, (selected, noises) -> new FluvialWorldBinding.Result(overlay,
						registry.register(overlay, SEED, "minecraft:overworld", selected, server), closed::incrementAndGet)));
		assertTrue(error.getMessage().contains("minecraft:overworld"));
		assertTrue(error.getMessage().contains("fixture bind failure"));
		assertNull(state.context());
		assertNull(registry.overworldOf(server));
		assertEquals(1, closed.get());
		state.close();
		assertEquals(1, closed.get());
	}

	private static void assertNamedFailure(State state, RegistryAccess access, ResourceLocation missing) {
		var error = assertThrows(IllegalStateException.class, () -> open(state, FIRST, access, cold, NO_OVERLAY));
		assertTrue(error.getMessage().contains(FIRST.location().toString()), error.getMessage());
		assertTrue(error.getMessage().contains(missing.toString()), error.getMessage());
		assertNull(state.context());
	}

	private static long read(State state) {
		var context = state.context();
		var fields = context.generator.getHeightmap();
		boolean filtered = context.fluvialOverlay() != null
			&& Boolean.parseBoolean(System.getProperty("rtf.fluvial.filteredSamplers", "true"));
		long pin = 1;
		for (int x : new int[] {-16384, -4096, -64, 0, 1024, 16388}) {
			int z = x / 4 * 4;
			var point = new DensityFunction.SinglePointContext(x, 64, z);
			var cell = new Cell.BiomeSample();
			if (!filtered) context.lookup.applyCell(cell, x, z, false, true);
			// Sample before inspecting the tile. Preloading it to compute the expectation would
			// hide a cold fallback or a mirror routed to the owner's cache at the same seed.
			double sampledHeight = state.router.barrierNoise().compute(point);
			if (filtered) {
				var tile = context.cache.provideAtChunkIfPresent(x >> 4, z >> 4);
				assertNotNull(tile, "the router must populate its own dimension's tile at " + x + "," + z);
				cell.copyFrom(tile.lookup(x, z));
			}
			assertEquals((double) CellSampler.Field.TEMPERATURE.read(cell, fields), state.router.temperature().compute(point));
			assertEquals((double) CellSampler.Field.HEIGHT.read(cell, fields), sampledHeight);
			double height = state.router.finalDensity().compute(point);
			pin = 31 * pin + Double.doubleToRawLongBits(height);
		}
		return pin;
	}

	private static DensityFunction marker(CellSampler.Field field) {
		return new CellSampler.Marker(field);
	}

	private static State map(long seed, DensityFunction finalDensity) {
		DensityFunction zero = DensityFunctions.zero();
		var router = new NoiseRouter(marker(CellSampler.Field.HEIGHT), zero, zero, zero, marker(CellSampler.Field.TEMPERATURE),
				zero, zero, zero, zero, zero, zero, finalDensity, zero, zero, zero);
		// A router with only the given density is needed for the negative control.
		if (finalDensity instanceof NoiseFunction.Marker) {
			router = new NoiseRouter(zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, finalDensity, zero, zero, zero);
		}
		var state = new MixinRandomState();
		return new State(state, (NoiseRouter) invoke(MAP, state, router, (DensityFunction.Visitor) function -> function, null, null, seed), seed);
	}

	private static FluvialWorldBinding.Result open(State state, ResourceKey<net.minecraft.world.level.Level> key, RegistryAccess registries, BiomeSource biomes,
			BiFunction<Preset, HolderGetter<Noise>, FluvialWorldBinding.Result> binding) {
		return (FluvialWorldBinding.Result) invoke(INITIALIZE, state.mixin, key, null, registries, biomes, biomes, binding);
	}

	private static FluvialWorldBinding.Result openRealistic(State state, ResourceKey<net.minecraft.world.level.Level> dimension,
			RegistryAccess registries, BiomeSource biomes, FluvialWorldBinding binding, Object server, Holder<NoiseGeneratorSettings> settings) {
		return open(state, dimension, registries, biomes, (preset, noises) -> {
			var request = new FluvialOverlayRequest(Path.of("test-world"), ResourceManager.Empty.INSTANCE,
				dimension.location().toString(), state.seed, preset, noises);
			return binding.bind(dimension.equals(net.minecraft.world.level.Level.OVERWORLD), true, server, settings, request);
		});
	}

	private static RegistryAccess access(Preset preset, boolean withNoise) {
		var presets = new MappedRegistry<>(RTFRegistries.PRESET, Lifecycle.stable());
		presets.register(Preset.KEY, preset, RegistrationInfo.BUILT_IN);
		var functions = new MappedRegistry<>(Registries.DENSITY_FUNCTION, Lifecycle.stable()).freeze();
		List<Registry<?>> registries = new ArrayList<>(List.of(presets.freeze(), functions));
		if (withNoise) {
			var lookup = (HolderLookup.RegistryLookup<Noise>) TestContexts.noise(preset);
			var noises = new MappedRegistry<>(RTFRegistries.NOISE, Lifecycle.stable());
			lookup.listElements().forEach(holder -> noises.register(holder.key(), holder.value(), RegistrationInfo.BUILT_IN));
			registries.add(noises.freeze());
		}
		return new RegistryAccess.ImmutableRegistryAccess(registries).freeze();
	}

	private static ResourceKey<net.minecraft.world.level.Level> dimension(String name) {
		return ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("d297", name));
	}

	private static Method method(String name, Class<?>... arguments) {
		try {
			var method = MixinRandomState.class.getDeclaredMethod(name, arguments);
			method.setAccessible(true);
			return method;
		} catch (ReflectiveOperationException error) {
			throw new AssertionError(error);
		}
	}

	private static Object invoke(Method method, MixinRandomState state, Object... arguments) {
		try {
			return method.invoke(state, arguments);
		} catch (InvocationTargetException error) {
			if (error.getCause() instanceof RuntimeException failure) throw failure;
			if (error.getCause() instanceof Error failure) throw failure;
			throw new AssertionError(error.getCause());
		} catch (ReflectiveOperationException error) {
			throw new AssertionError(error);
		}
	}

	private record State(MixinRandomState mixin, NoiseRouter router, long seed) implements AutoCloseable {
		GeneratorContext context() {
			return this.mixin.reterraforged$RTFRandomState$generatorContext();
		}

		@Override
		public void close() {
			this.mixin.reterraforged$RTFRandomState$closeGeneratorContext();
		}
	}

	private static final class TestOverlay implements FluvialOverlay {
		private final boolean fail;
		private LandTemperature climate;
		private int binds;
		private int releases;

		TestOverlay(boolean fail) {
			this.fail = fail;
		}

		@Override
		public boolean owns(float x, float z) {
			return false;
		}

		@Override
		public void mark(Cell cell, float x, float z) {
		}

		@Override
		public boolean compose(Cell cell, float x, float z) {
			return false;
		}

		@Override
		public void bindLandTemperature(LandTemperature climate) {
			if (this.fail) throw new IllegalStateException("fixture bind failure");
			this.climate = climate;
			this.binds++;
		}

		@Override
		public LandTemperature landTemperature() {
			return this.climate;
		}

		@Override
		public void release() {
			this.releases++;
		}
	}

	private static final class TestLandscape implements FluvialOverlaySource {
		private final TestOverlay overlay = new TestOverlay(false);
		private int opened;
		private int closed;

		FluvialWorldBinding binding(FluvialOverlayRegistry registry) {
			return new FluvialWorldBinding(this, registry, message -> { }, message -> { });
		}

		@Override
		public FluvialOverlay load(FluvialOverlayRequest request) {
			throw new AssertionError("the world binding must open its landscape");
		}

		@Override
		public Loaded open(FluvialOverlayRequest request) {
			assertEquals(FluvialOverlayRegistry.OVERWORLD, request.dimension());
			this.opened++;
			return new Loaded(this.overlay, () -> this.closed++);
		}
	}
}
