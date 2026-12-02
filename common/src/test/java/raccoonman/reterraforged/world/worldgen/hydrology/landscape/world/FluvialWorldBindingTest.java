package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.OverworldTerrainOverride;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.MirrorFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialWorldBinding.FallbackReason;

/** The world-binding decision table (W7a), one test per row, without a server. */
class FluvialWorldBindingTest {
	static final long SEED = 0x1234_5678_9ABC_DEF0L;
	static final String OVERWORLD = FluvialOverlayRegistry.OVERWORLD;
	static final String NETHER_LIKE = "reterraforged_test:otherworld";
	static final Object SERVER = new Object();
	static Preset realistic, flat;
	static Holder<NoiseGeneratorSettings> overworldSettings;

	@BeforeAll
	static void setUp() {
		TestContexts.bootstrapMinecraft();
		flat = TestContexts.preset();
		realistic = TestContexts.preset();
		realistic.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		overworldSettings = VanillaRegistries.createLookup().lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
	}

	static FluvialOverlayRequest request(String dimension, long seed, Preset preset) {
		return new FluvialOverlayRequest(Path.of("test-world"), ResourceManager.Empty.INSTANCE, dimension, seed, preset);
	}

	static final class TestOverlay implements FluvialOverlay {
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
	}

	static final class RecordingSource implements FluvialOverlaySource {
		final AtomicInteger calls = new AtomicInteger();
		@Nullable
		final FluvialOverlay overlay;
		@Nullable
		final FluvialOverlayUnavailableException.Reason failure;

		RecordingSource(@Nullable FluvialOverlay overlay, @Nullable FluvialOverlayUnavailableException.Reason failure) {
			this.overlay = overlay;
			this.failure = failure;
		}

		@Override
		public FluvialOverlay load(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException {
			this.calls.incrementAndGet();
			if (this.failure != null) {
				throw new FluvialOverlayUnavailableException(this.failure, "test source for " + request.dimension());
			}
			return this.overlay;
		}
	}

	static final FluvialOverlaySource FAILING_SOURCE = request -> {
		throw new AssertionError("the source was asked for " + request.dimension());
	};

	/** A registry that fails on any use. */
	static final class FailingRegistry extends FluvialOverlayRegistry {
		FailingRegistry() {
			super(message -> {
				throw new AssertionError(message);
			});
		}

		@Override
		public Registration register(FluvialOverlay overlay, long seed, String dimension, Preset preset, Object server) {
			throw new AssertionError("register");
		}

		@Override
		public void unregister(Registration registration) {
			throw new AssertionError("unregister");
		}

		@Override
		public Registration overworldOf(Object server) {
			throw new AssertionError("overworldOf");
		}

		@Override
		public FluvialOverlay lookup(Preset preset, int seed) {
			throw new AssertionError("lookup");
		}
	}

	final List<String> warnings = new ArrayList<>();
	final List<String> infos = new ArrayList<>();

	FluvialWorldBinding binding(FluvialOverlaySource source, FluvialOverlayRegistry registry) {
		return new FluvialWorldBinding(source, registry, this.warnings::add, this.infos::add);
	}

	FluvialOverlayRegistry registry() {
		return new FluvialOverlayRegistry(this.warnings::add);
	}

	@Test
	void theOverworldOfAPersistentRealisticWorldUsesAndRegistersTheDeliveredOverlay() {
		TestOverlay overlay = new TestOverlay();
		RecordingSource source = new RecordingSource(overlay, null);
		FluvialOverlayRegistry registry = this.registry();
		FluvialWorldBinding.Result result = this.binding(source, registry).bind(true, true, true, SERVER, request(OVERWORLD, SEED, realistic));
		assertSame(overlay, result.overlay());
		assertNotNull(result.registration());
		assertEquals(1, source.calls.get());
		assertSame(overlay, registry.lookup(realistic, (int) SEED), "registered for add-ons");
		assertSame(result.registration(), registry.overworldOf(SERVER));
		assertTrue(this.warnings.isEmpty());
	}

	@Test
	void theOverworldAloneOwnsItsOpenedSession() {
		TestOverlay overlay = new TestOverlay();
		AtomicInteger closed = new AtomicInteger();
		AutoCloseable session = closed::incrementAndGet;
		FluvialOverlaySource source = new FluvialOverlaySource() {
			@Override
			public FluvialOverlay load(FluvialOverlayRequest request) {
				throw new AssertionError("the binding loaded instead of opening");
			}

			@Override
			public Loaded open(FluvialOverlayRequest request) {
				return new Loaded(overlay, session);
			}
		};
		FluvialOverlayRegistry registry = this.registry();
		FluvialWorldBinding.Result result = this.binding(source, registry).bind(true, true, true, SERVER, request(OVERWORLD, SEED, realistic));
		assertSame(overlay, result.overlay());
		assertSame(session, result.session());
		FluvialWorldBinding.Result extra = this.binding(FAILING_SOURCE, registry).bind(false, true, true, SERVER, request(NETHER_LIKE, SEED, realistic));
		assertEquals(FallbackReason.NOT_DETECTED, extra.fallbackReason());
		assertEquals(1, registry.liveRegistrations(), "only the Overworld is registered");
		assertEquals(0, closed.get(), "binding closed the session");
		FluvialWorldBinding.closeQuietly(result.session());
		assertEquals(1, closed.get());
		// Closing never throws into the level's close, and a source that only loads owns nothing.
		FluvialWorldBinding.closeQuietly(() -> {
			throw new IllegalStateException("a session that cannot close");
		});
		FluvialWorldBinding.closeQuietly(null);
		assertNull(this.binding(new RecordingSource(new TestOverlay(), null), this.registry()).bind(true, true, true, SERVER, request(OVERWORLD, SEED, realistic)).session());
		// A source that opens a session but no overlay: the Overworld fails closed and the session is closed.
		FluvialOverlaySource empty = new FluvialOverlaySource() {
			@Override
			public FluvialOverlay load(FluvialOverlayRequest request) {
				throw new AssertionError("load");
			}

			@Override
			public Loaded open(FluvialOverlayRequest request) {
				return new Loaded(null, session);
			}
		};
		assertThrows(IllegalStateException.class, () -> this.binding(empty, this.registry()).bind(true, true, true, SERVER, request(OVERWORLD, SEED, realistic)));
		assertEquals(2, closed.get(), "the session of a failed binding was left open");
	}

	@Test
	void aDetectedMirrorBorrowsOnlyItsExactLiveOwner() {
		var overlay = new TestOverlay();
		var source = new RecordingSource(overlay, null);
		var registry = this.registry();
		var actual = this.binding(source, registry);
		var request = request(NETHER_LIKE, SEED, realistic);
		assertEquals(FallbackReason.OWNER_UNAVAILABLE, actual.bind(false, true, SERVER, overworldSettings, request).fallbackReason());
		var owner = actual.bind(true, true, SERVER, overworldSettings, request(OVERWORLD, SEED, realistic));
		try {
			var bound = actual.bind(false, true, SERVER, overworldSettings, request);
			var mirror = assertInstanceOf(MirrorFluvialOverlay.class, bound.overlay());
			assertNotSame(overlay, mirror);
			assertTrue(mirror.isLiveMirrorOf(overlay));
			assertNull(bound.fallbackReason());
			assertNull(bound.registration());
			assertNull(bound.session());
			assertNull(registry.overlayOf(SERVER, NETHER_LIKE));
			assertSame(overlay, registry.lookup(realistic, (int) SEED));
			assertEquals(1, registry.liveRegistrations());
			assertEquals(1, source.calls.get(), "the alias opened another landscape");
			assertTrue(this.infos.isEmpty(), "the level's census owns its reporting");
		} finally {
			registry.unregister(owner.registration());
		}
	}

	@Test
	void aMirrorRefusesHighSeedBitsForeignHolderAndDifferentPresetInstance() {
		var registry = this.registry();
		var owns = this.binding(new RecordingSource(new TestOverlay(), null), registry);
		var owner = owns.bind(true, true, SERVER, overworldSettings, request(OVERWORLD, SEED, realistic));
		var mirror = this.binding(FAILING_SOURCE, registry);
		try {
			var otherSettings = settings(NoiseGeneratorSettings.OVERWORLD);
			assertSame(overworldSettings.value(), otherSettings.value(), "the registries expose the same value through different holders");
			assertEquals(FallbackReason.SEED_MISMATCH, mirror.bind(false, true, SERVER, overworldSettings,
				request(NETHER_LIKE, SEED ^ (1L << 63), realistic)).fallbackReason());
			assertEquals(FallbackReason.SETTINGS_MISMATCH, mirror.bind(false, true, SERVER, otherSettings,
				request(NETHER_LIKE, SEED, realistic)).fallbackReason());
			assertEquals(FallbackReason.PRESET_MISMATCH, mirror.bind(false, true, SERVER, overworldSettings,
				request(NETHER_LIKE, SEED, realistic.copy())).fallbackReason());
			assertEquals(FallbackReason.NOT_PERSISTENT, mirror.bind(false, false, SERVER, overworldSettings,
				request(NETHER_LIKE, SEED, realistic)).fallbackReason());
			assertEquals(FallbackReason.OWNER_UNAVAILABLE, mirror.bind(false, true, new Object(), overworldSettings,
				request(NETHER_LIKE, SEED, realistic)).fallbackReason());
		} finally {
			registry.unregister(owner.registration());
		}
	}

	@Test
	void theActualSettingsKeyControlsDetectionAndOverridesCannotAddMissingStems() {
		var runtime = this.binding(FAILING_SOURCE, new FailingRegistry());
		ResourceLocation id = ResourceLocation.parse(NETHER_LIKE);
		var configured = realistic.withOverworldTerrainOverrides(Map.of(id, OverworldTerrainOverride.DEFAULT));
		var request = request(NETHER_LIKE, SEED, configured);
		var privateKey = ResourceKey.create(Registries.NOISE_SETTINGS, ResourceLocation.parse("d297:overworld"));
		assertEquals(FallbackReason.NOT_DETECTED, runtime.bind(false, true, SERVER, null, request).fallbackReason());
		assertEquals(FallbackReason.NOT_DETECTED, runtime.bind(false, true, SERVER, Holder.direct(overworldSettings.value()), request).fallbackReason());
		assertEquals(FallbackReason.NOT_DETECTED, runtime.bind(false, true, SERVER, settings(privateKey), request).fallbackReason());
		for (var kind : OverworldTerrainOverride.Kind.values()) {
			var excluded = realistic.withOverworldTerrainOverrides(Map.of(id, new OverworldTerrainOverride(kind, true)));
			assertEquals(FallbackReason.EXCLUDED, runtime.bind(false, true, SERVER, overworldSettings,
				request(NETHER_LIKE, SEED, excluded)).fallbackReason());
		}
		var terrain = realistic.withOverworldTerrainOverrides(Map.of(id, new OverworldTerrainOverride(OverworldTerrainOverride.Kind.TERRAIN, false)));
		assertEquals(FallbackReason.TERRAIN_OVERRIDE, runtime.bind(false, true, SERVER, overworldSettings,
			request(NETHER_LIKE, SEED, terrain)).fallbackReason());
		assertTrue(this.infos.isEmpty(), "the level's census owns its reporting");
	}

	private static Holder<NoiseGeneratorSettings> settings(ResourceKey<NoiseGeneratorSettings> key) {
		var registry = new MappedRegistry<>(Registries.NOISE_SETTINGS, Lifecycle.stable());
		var holder = registry.register(key, overworldSettings.value(), RegistrationInfo.BUILT_IN);
		registry.freeze();
		return holder;
	}

	@Test
	void theOverworldFailsClosedForEveryReason() {
		for (FluvialOverlayUnavailableException.Reason reason : FluvialOverlayUnavailableException.Reason.values()) {
			RecordingSource source = new RecordingSource(null, reason);
			FluvialOverlayRegistry registry = this.registry();
			IllegalStateException thrown = assertThrows(IllegalStateException.class,
				() -> this.binding(source, registry).bind(true, true, true, SERVER, request(OVERWORLD, SEED, realistic)), reason.name());
			assertTrue(thrown.getMessage().contains(OVERWORLD), thrown.getMessage());
			assertTrue(thrown.getMessage().contains(reason.name()), thrown.getMessage());
			assertTrue(thrown.getMessage().contains("needs its precomputed landscape"), thrown.getMessage());
			assertEquals(1, source.calls.get());
			assertEquals(0, registry.liveRegistrations(), "nothing registered after " + reason);
			assertNull(registry.overworldOf(SERVER));
		}
	}

	@Test
	void anUnsupportedVersionFailsClosedWithItsOwnReason() {
		FluvialOverlayRegistry registry = this.registry();
		IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> this.binding(new RecordingSource(null,
			FluvialOverlayUnavailableException.Reason.UNSUPPORTED_VERSION), registry).bind(true, true, true, SERVER, request(OVERWORLD, SEED, realistic)));
		assertTrue(thrown.getMessage().contains("UNSUPPORTED_VERSION"), thrown.getMessage());
		assertEquals(0, registry.liveRegistrations());
	}

	@Test
	void anOverworldSourceReturningNullFailsClosedToo() {
		FluvialOverlayRegistry registry = this.registry();
		IllegalStateException thrown = assertThrows(IllegalStateException.class,
			() -> this.binding(new RecordingSource(null, null), registry).bind(true, true, true, SERVER, request(OVERWORLD, SEED, realistic)));
		assertTrue(thrown.getMessage().contains("needs its precomputed landscape"));
		assertEquals(0, registry.liveRegistrations());
	}

	@Test
	void theProcessDefaultIsTheWorldLoaderAndATestMayReplaceIt() throws Exception {
		// NOT_INSTALLED is a source only tests install.
		FluvialOverlayUnavailableException thrown = assertThrows(FluvialOverlayUnavailableException.class,
			() -> FluvialOverlaySources.NOT_INSTALLED.load(request(OVERWORLD, SEED, realistic)));
		assertEquals(FluvialOverlayUnavailableException.Reason.NOT_INSTALLED, thrown.reason());
		assertSame(WorldFluvialRepositoryLoader.standard(), FluvialOverlaySources.current(), "the process default is the world loader");
		FluvialOverlaySource mine = new RecordingSource(new TestOverlay(), null);
		FluvialOverlaySource previous = FluvialOverlaySources.install(mine);
		try {
			assertSame(null, previous, "nothing was installed before");
			assertSame(mine, FluvialOverlaySources.current());
		} finally {
			FluvialOverlaySources.install(previous);
		}
		assertSame(WorldFluvialRepositoryLoader.standard(), FluvialOverlaySources.current());
	}

	@Test
	void anOverworldThatIsNotPersistentNeverAsksTheSource() {
		FluvialWorldBinding.Result result = this.binding(FAILING_SOURCE, new FailingRegistry()).bind(true, false, true, SERVER, request(OVERWORLD, SEED, realistic));
		assertNull(result.overlay());
		assertNull(result.registration());
		assertTrue(this.warnings.isEmpty());
	}

	@Test
	void otherDimensionsNeverLookForAnOverlayAndLogOnce() {
		for (boolean persistent : new boolean[] {true, false}) {
			for (long seed : new long[] {SEED, SEED + (1L << 32)}) {
				this.infos.clear();
				var extra = this.binding(FAILING_SOURCE, new FailingRegistry())
						.bind(false, persistent, true, SERVER, request(NETHER_LIKE, seed, realistic));
				assertEquals(FallbackReason.NOT_DETECTED, extra.fallbackReason());
				assertEquals(List.of(FluvialWorldBinding.overworldOnlyMessage(NETHER_LIKE)), this.infos);
				assertTrue(this.warnings.isEmpty());
			}
		}
	}

	@Test
	void realisticOffTouchesNeitherSourceNorRegistryInAnyPosition() {
		for (boolean overworld : new boolean[] { true, false }) {
			for (boolean persistent : new boolean[] { true, false }) {
				FluvialWorldBinding.Result result = this.binding(FAILING_SOURCE, new FailingRegistry())
					.bind(overworld, persistent, false, SERVER, request(overworld ? OVERWORLD : NETHER_LIKE, SEED, flat));
				assertSame(FluvialWorldBinding.Result.NONE, result);
			}
		}
		assertTrue(this.warnings.isEmpty() && this.infos.isEmpty());
	}
}
