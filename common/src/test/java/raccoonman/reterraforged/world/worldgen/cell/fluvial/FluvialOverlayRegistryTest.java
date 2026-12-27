package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;

/** The in-process overlay registry for add-ons (W7a). */
class FluvialOverlayRegistryTest {
	static final long SEED = 0x7766_5544_0000_3039L;
	static final int LOW = (int) SEED;
	static Preset realistic;

	@BeforeAll
	static void setUp() {
		TestContexts.bootstrapMinecraft();
		realistic = realisticPreset();
	}

	static Preset realisticPreset() {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		return preset;
	}

	/** A separately decoded copy: another instance with the same canonical JSON. */
	static Preset decodedCopy(Preset preset) {
		JsonElement json = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow();
		return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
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

	final List<String> warnings = new CopyOnWriteArrayList<>();

	FluvialOverlayRegistry registry() {
		return new FluvialOverlayRegistry(this.warnings::add);
	}

	@Test
	void exactLookupNeverBorrowsAWorldWithTheSameTerrainSeed() {
		var registry = this.registry();
		var first = new TestOverlay();
		var second = new TestOverlay();
		long other = SEED ^ Long.MIN_VALUE;
		registry.register(first, SEED, FluvialOverlayRegistry.OVERWORLD, realistic, null);
		assertNull(registry.lookup(realistic, other));
		assertSame(first, registry.lookup(realistic, LOW));
		registry.register(second, other, FluvialOverlayRegistry.OVERWORLD, realistic, null);
		assertSame(first, registry.lookup(decodedCopy(realistic), SEED));
		assertSame(second, registry.lookup(realistic, other));
		assertTrue(this.warnings.isEmpty());
		assertNull(registry.lookup(realistic, LOW));
		assertEquals(1, this.warnings.size());
	}

	@Test
	void theSamePresetInstanceMatchesWithoutAFingerprint() {
		FluvialOverlayRegistry registry = this.registry();
		TestOverlay overlay = new TestOverlay();
		registry.register(overlay, SEED, FluvialOverlayRegistry.OVERWORLD, realistic, null);
		assertSame(overlay, registry.lookup(realistic, LOW));
		assertEquals(0, registry.lookupFingerprintCount(), "an identical preset needs no fingerprint");
	}

	@Test
	void aSeparatelyDecodedEqualPresetMatchesByFingerprintComputedOnce() {
		FluvialOverlayRegistry registry = this.registry();
		TestOverlay overlay = new TestOverlay();
		registry.register(overlay, SEED, FluvialOverlayRegistry.OVERWORLD, realistic, null);
		Preset copy = decodedCopy(realistic);
		assertNotSame(realistic, copy);
		assertSame(overlay, registry.lookup(copy, LOW));
		assertSame(overlay, registry.lookup(copy, LOW));
		assertEquals(1, registry.lookupFingerprintCount(), "one fingerprint per non-identical preset instance");
	}

	@Test
	void theFutureFastPreferenceDoesNotChangeLookup() {
		FluvialOverlayRegistry registry = this.registry();
		TestOverlay overlay = new TestOverlay();
		Preset fast = decodedCopy(realistic);
		fast.fluvialErosion().fastMode = true;
		registry.register(overlay, SEED, FluvialOverlayRegistry.OVERWORLD, fast, null);
		assertSame(overlay, registry.lookup(realistic, LOW));
		assertSame(overlay, registry.lookup(decodedCopy(fast), LOW));
	}

	@Test
	void otherPresetDifferencesAreMismatches() {
		FluvialOverlayRegistry registry = this.registry();
		registry.register(new TestOverlay(), SEED, FluvialOverlayRegistry.OVERWORLD, realistic, null);
		List<Consumer<Preset>> changes = List.of(
			p -> p.world().properties.seaLevel += 1,
			p -> p.rivers().riverCount += 1,
			p -> p.rivers().seedOffset += 1,
			p -> p.climate().temperature.seedOffset += 1
		);
		for (int i = 0; i < changes.size(); i++) {
			Preset changed = decodedCopy(realistic);
			changes.get(i).accept(changed);
			assertNull(registry.lookup(changed, LOW), "change " + i);
		}
	}

	@Test
	void theSeedMatchesOnItsLow32Bits() {
		FluvialOverlayRegistry registry = this.registry();
		TestOverlay overlay = new TestOverlay();
		registry.register(overlay, SEED, FluvialOverlayRegistry.OVERWORLD, realistic, null);
		assertSame(overlay, registry.lookup(realistic, LOW));
		assertNull(registry.lookup(realistic, LOW + 1));
		assertNull(registry.lookup(realistic, (int) (SEED >>> 32)));
	}

	@Test
	void twoDistinctOverlaysForOneKeyGiveNullAndOneWarning() {
		FluvialOverlayRegistry registry = this.registry();
		TestOverlay first = new TestOverlay(), second = new TestOverlay();
		registry.register(first, SEED, FluvialOverlayRegistry.OVERWORLD, realistic, null);
		registry.register(first, SEED, "test:other", realistic, null);
		assertSame(first, registry.lookup(realistic, LOW), "one overlay registered twice is no conflict");
		registry.register(second, SEED, FluvialOverlayRegistry.OVERWORLD, decodedCopy(realistic), new Object());
		assertNull(registry.lookup(realistic, LOW));
		assertEquals(1, this.warnings.size(), String.valueOf(this.warnings));
	}

	@Test
	void unregisterAndReinitialization() {
		FluvialOverlayRegistry registry = this.registry();
		TestOverlay first = new TestOverlay(), second = new TestOverlay();
		Object server = new Object();
		FluvialOverlayRegistry.Registration registration = registry.register(first, SEED, FluvialOverlayRegistry.OVERWORLD, realistic, server);
		registry.unregister(registration);
		assertNull(registry.lookup(realistic, LOW));
		assertNull(registry.overworldOf(server));
		registry.unregister(registration);
		registry.unregister(null);
		// A level initializing again unbinds and binds anew.
		registration = registry.register(first, SEED, FluvialOverlayRegistry.OVERWORLD, realistic, server);
		registry.unregister(registration);
		registry.register(second, SEED, FluvialOverlayRegistry.OVERWORLD, realistic, server);
		assertSame(second, registry.lookup(realistic, LOW));
		assertSame(second, registry.overworldOf(server).overlay());
		assertEquals(1, registry.liveRegistrations());
	}

	@Test
	void theOverlayOfALevelIsFoundByItsServerAndDimension() {
		FluvialOverlayRegistry registry = this.registry();
		TestOverlay overworld = new TestOverlay(), elsewhere = new TestOverlay();
		Object server = new Object(), other = new Object();
		String extra = "reterraforged_test:otherworld";
		FluvialOverlayRegistry.Registration registration = registry.register(overworld, SEED, FluvialOverlayRegistry.OVERWORLD, realistic, server);
		registry.register(overworld, SEED, extra, realistic, server);
		registry.register(elsewhere, SEED, FluvialOverlayRegistry.OVERWORLD, realistic, other);
		assertSame(overworld, registry.overlayOf(server, FluvialOverlayRegistry.OVERWORLD));
		assertSame(overworld, registry.overlayOf(server, extra), "a dimension that shares the Overworld's overlay");
		assertSame(elsewhere, registry.overlayOf(other, FluvialOverlayRegistry.OVERWORLD), "the level of another server");
		assertNull(registry.overlayOf(server, "minecraft:the_nether"), "a dimension that registered nothing");
		assertNull(registry.overlayOf(other, extra));
		registry.unregister(registration);
		assertNull(registry.overlayOf(server, FluvialOverlayRegistry.OVERWORLD), "a level that unbound");
		assertSame(overworld, registry.overlayOf(server, extra));
	}

	@Test
	void realisticOffLooksAtNothing() {
		FluvialOverlayRegistry registry = this.registry();
		Preset flat = TestContexts.preset();
		registry.register(new TestOverlay(), SEED, FluvialOverlayRegistry.OVERWORLD, flat, null);
		assertNull(registry.lookup(flat, LOW));
		assertNull(registry.lookup(decodedCopy(flat), LOW));
		assertEquals(0, registry.lookupFingerprintCount(), "no fingerprint with REALISTIC off");
	}

	@Test
	void anUnreferencedOverlayDisappears() throws Exception {
		FluvialOverlayRegistry registry = this.registry();
		Object server = new Object();
		registry.register(new TestOverlay(), SEED, FluvialOverlayRegistry.OVERWORLD, realistic, server);
		long deadline = System.nanoTime() + TestDeadlines.nanos(30, TimeUnit.SECONDS);
		while (registry.liveRegistrations() > 0) {
			assertTrue(System.nanoTime() < deadline, "the registry pins an overlay nobody holds; " + TestDeadlines.load());
			System.gc();
			Thread.sleep(50);
		}
		assertNull(registry.lookup(realistic, LOW));
		assertNull(registry.overworldOf(server));
	}

	@Test
	void concurrentRegisterLookupAndUnregister() throws Exception {
		FluvialOverlayRegistry registry = this.registry();
		int threads = 8, rounds = 300;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch start = new CountDownLatch(1);
		List<Future<?>> futures = new ArrayList<>();
		Preset copy = decodedCopy(realistic);
		try {
			for (int t = 0; t < threads; t++) {
				long seed = SEED + t;
				futures.add(pool.submit(() -> {
					start.await();
					for (int round = 0; round < rounds; round++) {
						TestOverlay mine = new TestOverlay();
						FluvialOverlayRegistry.Registration registration = registry.register(mine, seed, FluvialOverlayRegistry.OVERWORLD, realistic, null);
						if (registry.lookup(round % 2 == 0 ? realistic : copy, (int) seed) != mine) {
							throw new AssertionError("lost my overlay in round " + round);
						}
						registry.unregister(registration);
						if (registry.lookup(realistic, (int) seed) == mine) {
							throw new AssertionError("unregistered overlay still found in round " + round);
						}
					}
					return null;
				}));
			}
			start.countDown();
			for (Future<?> future : futures) {
				TestDeadlines.get(future, 60, TimeUnit.SECONDS);
			}
		} finally {
			pool.shutdownNow();
		}
		assertEquals(0, registry.liveRegistrations());
		assertTrue(this.warnings.isEmpty(), String.valueOf(this.warnings));
	}
}
