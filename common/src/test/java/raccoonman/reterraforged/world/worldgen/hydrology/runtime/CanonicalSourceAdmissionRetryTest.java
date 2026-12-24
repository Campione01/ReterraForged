package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialQueryOrigin;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionWatch;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;

/**
 * Review A M3 on the world's synchronous lookup: the source only refuses; the overlay takes the shared collection once it
 * holds neither the source's monitor, its own locate lock nor the region build lock, reads again and retries once. A refusal of
 * the source's geometry store is no lookup's: the source's publisher meets it, holding no lock (review 2, MAJOR 1).
 */
class CanonicalSourceAdmissionRetryTest {
	private static final long SEED = 42L, SHORT = 1L << 20, AMPLE = 1L << 30, WAIT = TestDeadlines.nanos(60, TimeUnit.SECONDS);

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void arrivalDiscoveryCollectsEvenWhenAnotherRequestJustUsedTheInterval() throws Exception {
		var watch = new AdmissionWatch();
		watch.collector().reread(() -> AMPLE, SHORT);
		var source = source(() -> watch.collections() == 1 ? SHORT : AMPLE, watch);
		try (var overlay = overlay(source, watch);
				var origin = FluvialQueryOrigin.arrival()) {
			assertFalse(discover(overlay, 0, 0).isEmpty());
			assertEquals(2, watch.collections());
			assertEquals(List.of(), watch.violations());
		}
	}

	@Test
	void lookupIsAdmittedWhenTheCollectionFreesEnough() throws Exception {
		var calls = new AtomicInteger();
		var watch = new AdmissionWatch();
		var source = source(() -> calls.getAndIncrement() == 0 ? SHORT : AMPLE, watch);
		try (var overlay = overlay(source, watch)) {
			assertFalse(discover(overlay, 0, 0).isEmpty());
			assertEquals(3, calls.get(), "refused, read again after the collection, then admitted");
			assertEquals(1, watch.collections());
			assertEquals(List.of(), watch.violations(), "no collection while a named lock is held");
		}
	}

	@Test
	void aGenuineShortageIsRefusedAndCostsOneCollectionPerInterval() throws Exception {
		var calls = new AtomicInteger();
		var watch = new AdmissionWatch();
		var source = source(() -> {
			calls.incrementAndGet();
			return SHORT;
		}, watch);
		try (var overlay = overlay(source, watch)) {
			for (int cell = 0; cell < 4; cell++) {
				int x = cell;
				var refused = assertThrows(LandmassUnavailableException.class, () -> discover(overlay, x, 0));
				assertTrue(refused.memoryRefusal(), refused.getMessage());
				assertEquals(2L * (cell + 1), calls.get(), "one fresh reading per refused chunk request, no second retry");
			}
			assertEquals(1, watch.collections(), "chunk requests inside the interval read again without collecting");
			watch.advance(AdmissionCollector.INTERVAL_NANOS);
			assertThrows(LandmassUnavailableException.class, () -> discover(overlay, 4, 0));
			assertEquals(2, watch.collections());
			assertEquals(List.of(), watch.violations());
		}
	}

	@Test
	void theSourceItselfNeverCollects() {
		var watch = new AdmissionWatch();
		var source = source(() -> SHORT, watch);
		try {
			var refused = assertThrows(LandmassUnavailableException.class, () -> source.locate(0, 0));
			assertTrue(refused.memoryRefusal());
			assertEquals(0, watch.collections(), "a refusal under the source's monitor only refuses");
		} finally {
			source.close();
		}
	}

	/**
	 * Follow-up 7 and review 2, MAJOR 1: the geometry store the source writes to only refuses (it has no collector). Its refusal of
	 * a region's write fails no request: the region is answered from memory, and the publisher, which holds no named lock, reads the
	 * same supply again after the shared collection before its next try, and writes the region then.
	 */
	@Test
	void aWriteTheStoreRefusesForHeapFailsNoRequestAndIsReadAgainAfterTheCollection(@TempDir Path directory) throws Exception {
		var watch = new AdmissionWatch();
		var clock = new AtomicLong();
		var source = source(() -> AMPLE, watch);
		source.storeHeap(() -> watch.collections() > 0 ? AMPLE : 1L);
		source.publisherClock(clock::get);
		source.attachStore(store(directory));
		try (var overlay = overlay(source, watch)) {
			assertFalse(discover(overlay, 0, 0).isEmpty(), "the request answered although the store refused the write");
			assertTrue(source.awaitPublications(WAIT), TestDeadlines::load);
			assertEquals(new StorePublisher.Counts(0, 1, 0, 0), source.publications());
			assertEquals(0, watch.collections(), "the store only refuses");
			// The next request inside the topology leaves it once the write has waited: the publisher tries again.
			clock.addAndGet(StorePublisher.RETRY_DELAY_NANOS);
			assertFalse(discover(overlay, 1, 1).isEmpty());
			assertTrue(source.awaitPublications(WAIT), TestDeadlines::load);
			assertEquals(new StorePublisher.Counts(1, 1, 0, 0), source.publications(), "written after the collection");
			assertEquals(1, watch.collections());
			assertEquals(List.of(), watch.violations(), "no collection while a named lock is held");
		}
	}

	@Test
	void aLastingStoreShortageFailsNoRequestAndIsGivenUpAfterItsTries(@TempDir Path directory) throws Exception {
		var watch = new AdmissionWatch();
		var clock = new AtomicLong();
		AtomicInteger reads = new AtomicInteger();
		var source = source(() -> AMPLE, watch);
		source.storeHeap(() -> {
			reads.incrementAndGet();
			return 1L;
		});
		source.publisherClock(clock::get);
		source.attachStore(store(directory));
		try (var overlay = overlay(source, watch)) {
			assertFalse(discover(overlay, 0, 0).isEmpty(), "the request answered although the store refused the write");
			assertTrue(source.awaitPublications(WAIT), TestDeadlines::load);
			assertEquals(1, reads.get(), "the store's refusal");
			for (int cell = 1; cell < StorePublisher.MAX_TRIES; cell++) {
				clock.addAndGet(StorePublisher.RETRY_DELAY_NANOS);
				assertFalse(discover(overlay, cell, cell).isEmpty());
				assertTrue(source.awaitPublications(WAIT), TestDeadlines::load);
			}
			assertEquals(3, reads.get(), "one fresh reading of the store's supply before each further try, and no write");
			assertEquals(1, watch.collections(), "a lasting shortage costs one collection in the interval");
			assertEquals(new StorePublisher.Counts(0, 3, 1, 0), source.publications(), "given up after its tries");
			assertEquals(List.of(), watch.violations());
		}
	}

	@Test
	void theSourcesGeometryStoreOnlyRefuses(@TempDir Path directory) throws Exception {
		var watch = new AdmissionWatch();
		var source = source(() -> AMPLE, watch);
		source.storeHeap(() -> 1L);
		source.publisherClock(() -> 0L);
		source.attachStore(store(directory));
		try {
			assertFalse(source.locate(0, 0).isEmpty(), "the request answered although the store refused the write");
			assertTrue(source.awaitPublications(WAIT), TestDeadlines::load);
			assertEquals(new StorePublisher.Counts(0, 1, 0, 0), source.publications());
			assertInstanceOf(GeodesicOwnershipStore.MemoryRefusedException.class, source.lastPublicationFailure(), "the store's own refusal");
			assertEquals(0, watch.collections(), "a refusal of the store only refuses");
		} finally {
			source.close();
		}
	}

	private static Preset preset() {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		return preset;
	}

	private static LandmassStore store(Path directory) throws Exception {
		var identity = FluvialRepository.Identity.of(preset(), SEED);
		LandmassStore.create(directory, identity, FluvialQuality.DRAFT.nodeBudget()).finish();
		return LandmassStore.open(directory, identity, ignored -> {});
	}

	private static CanonicalLandmassSource source(LongSupplier heap, AdmissionWatch watch) {
		Preset preset = preset();
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 160 && Math.abs(z) <= 160;
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> 384L << 20, land, new AtomicInteger());
		var source = new CanonicalLandmassSource(preset, SEED, CanonicalWorldFixture.context(preset, SEED, land, new AtomicInteger()),
			preparation, heap, watch.collector());
		watch.monitor("canonical source monitor", source).buildLock(preparation.topology());
		return source;
	}

	private static LazyFluvialOverlay overlay(CanonicalLandmassSource source, AdmissionWatch watch) {
		var overlay = new LazyFluvialOverlay(source.bitmap(), source, LocalSeaRules.PROVISIONAL, SyntheticLandmasses.UNITS, 1);
		watch.monitor("overlay locate lock", AdmissionWatch.field(overlay, LazyFluvialOverlay.class, "locateLock"));
		return overlay;
	}

	/** The overlay's chunk-path discovery of one 16-block cell, without computing what it finds. */
	private static List<?> discover(LazyFluvialOverlay overlay, int cellX, int cellZ) throws Exception {
		Method discover = LazyFluvialOverlay.class.getDeclaredMethod("discover", int.class, int.class);
		discover.setAccessible(true);
		Object found;
		try {
			found = discover.invoke(overlay, cellX, cellZ);
		} catch (InvocationTargetException failure) {
			if (failure.getCause() instanceof RuntimeException thrown) throw thrown;
			throw failure;
		}
		return List.of((Object[]) AdmissionWatch.field(found, found.getClass(), "plans"));
	}
}
