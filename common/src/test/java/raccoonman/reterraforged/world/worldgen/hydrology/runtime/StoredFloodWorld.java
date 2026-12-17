package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExploredLandscape;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation;

/**
 * A canonical source over synthetic land, opened the way the game opens a world: its store attached through
 * {@link ExploredLandscape}, whose overlay gives the source the exploration's own sampling pool (real threads at the production
 * priority). The caller has bootstrapped Minecraft. Tests of the region flood use it so that they run with a store and a pool.
 */
final class StoredFloodWorld implements AutoCloseable {
	static final long SEED = 42L, AMPLE = 2L << 30;
	static final String SAMPLER_THREADS = "RTF-Fluvial-Flood-Sampler";
	final CanonicalLandmassSource source;
	final LandmassPreparation preparation;
	final HeapReservations reservations;
	final LandmassStore store;
	final ExploredLandscape world;
	/** How often the source's probe context was closed. */
	final AtomicInteger probeCloses;

	private StoredFloodWorld(CanonicalLandmassSource source, LandmassPreparation preparation, HeapReservations reservations, LandmassStore store, ExploredLandscape world,
		AtomicInteger probeCloses) {
		this.source = source;
		this.preparation = preparation;
		this.reservations = reservations;
		this.store = store;
		this.world = world;
		this.probeCloses = probeCloses;
	}

	static Preset preset() {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		return preset;
	}

	static StoredFloodWorld open(Path directory, CanonicalWorldFixture.Land land) throws Exception {
		return open(directory, land, () -> AMPLE, new AtomicInteger());
	}

	/**
	 * @param directory the world's store; created when empty, reopened otherwise
	 * @param heap the free heap every lookup of the source reads
	 * @param probeCloses counts the closes of the source's probe context
	 */
	static StoredFloodWorld open(Path directory, CanonicalWorldFixture.Land land, LongSupplier heap, AtomicInteger probeCloses) throws Exception {
		return open(directory, land, heap, probeCloses, null, () -> {});
	}

	/**
	 * @param storeHeap the free heap the attached geometry store reads before it decodes geometry, or null for plenty: what the
	 *        test JVM's heap happens to hold when a region is verified is not what these tests are about
	 * @param probeClosing runs when the source's probe context is being closed
	 */
	static StoredFloodWorld open(Path directory, CanonicalWorldFixture.Land land, LongSupplier heap, AtomicInteger probeCloses, LongSupplier storeHeap, Runnable probeClosing)
		throws Exception {
		return open(directory, land, heap, probeCloses, storeHeap, probeClosing, System::nanoTime);
	}

	/** @param publisherClock what the source's publisher measures the wait before a failed write's next try with */
	static StoredFloodWorld open(Path directory, CanonicalWorldFixture.Land land, LongSupplier heap, AtomicInteger probeCloses, LongSupplier storeHeap, Runnable probeClosing,
		LongSupplier publisherClock) throws Exception {
		Preset preset = preset();
		var identity = FluvialRepository.Identity.of(preset, SEED);
		Files.createDirectories(directory);
		try (var listed = Files.list(directory)) {
			if (listed.findAny().isEmpty()) LandmassStore.create(directory, identity, FluvialQuality.DRAFT.nodeBudget()).finish();
		}
		var store = LandmassStore.open(directory, identity, ignored -> {});
		// Its own collector and account: the shared collector's interval belongs to the tests of memory refusals.
		var collector = new AdmissionCollector(System::nanoTime, () -> {});
		var reservations = new HeapReservations(collector);
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> AMPLE, land, new AtomicInteger());
		var source = new CanonicalLandmassSource(preset, SEED, CanonicalWorldFixture.context(preset, SEED, land, probeCloses, probeClosing), preparation, heap, collector, reservations);
		source.storeHeap(storeHeap != null ? storeHeap : () -> AMPLE);
		source.publisherClock(publisherClock);
		var world = new ExploredLandscape(store, source, source.bitmap(), store.identity().unitsPerNormalized(), FluvialQuality.DRAFT, 4, ignored -> {}, ignored -> {});
		return new StoredFloodWorld(source, preparation, reservations, store, world, probeCloses);
	}

	CanonicalLandmassResolver.SharedCache topology() { return this.preparation.topology(); }

	/** As the overlay asks: a memory refusal is tried once more after {@link CanonicalLandmassSource#admitAgain}. */
	LandmassSource.CellDiscovery discover(int cellX, int cellZ) {
		try {
			return this.source.discoverCell(cellX, cellZ, LocalSeaRules.PROVISIONAL.trigger());
		} catch (LandmassUnavailableException refused) {
			if (!this.source.admitAgain(refused)) throw refused;
			return this.source.retry(refused, () -> this.source.discoverCell(cellX, cellZ, LocalSeaRules.PROVISIONAL.trigger()));
		}
	}

	static String describe(LandmassSource.CellDiscovery discovery) {
		var exact = discovery.exactOwnership();
		return discovery.plans().stream().map(LandmassSource.Plan::id).sorted().toList() + " " + (exact == null ? "-" : Arrays.toString(exact.owners()));
	}

	/** Calls {@code writer} with the writing thread's name at the start of every geometry publication to the source's store. */
	void onStoreWrite(java.util.function.Consumer<String> writer) throws ReflectiveOperationException {
		var field = CanonicalLandmassSource.class.getDeclaredField("geometryStore");
		field.setAccessible(true);
		Object store = field.get(this.source);
		var probe = store.getClass().getDeclaredMethod("probe", java.util.function.Consumer.class);
		probe.setAccessible(true);
		probe.invoke(store, (java.util.function.Consumer<Object>) stage -> {
			if (stage.toString().equals("GEOMETRY_VERIFIED")) writer.accept(Thread.currentThread().getName());
		});
	}

	/** Until the source's publisher has nothing left to try. */
	void awaitPublications() throws InterruptedException {
		if (!this.source.awaitPublications(TestDeadlines.nanos(60, java.util.concurrent.TimeUnit.SECONDS))) throw new AssertionError("the publisher did not settle; " + TestDeadlines.load());
	}

	static boolean onPublisher() { return Thread.currentThread().getName().equals(CanonicalLandmassSource.PUBLISHER_THREAD); }

	/** Shared workers currently running sampler work. */
	static List<Thread> samplers() {
		return Thread.getAllStackTraces().keySet().stream().filter(thread -> thread.isAlive() && thread.getName().startsWith(SAMPLER_THREADS)).toList();
	}

	static boolean onSampler() { return Thread.currentThread().getName().startsWith(SAMPLER_THREADS); }

	@Override
	public void close() {
		this.world.close();
	}
}
