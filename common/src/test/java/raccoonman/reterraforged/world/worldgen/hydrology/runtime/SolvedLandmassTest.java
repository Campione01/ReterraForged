package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.StoredFloodWorld.AMPLE;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.StoredFloodWorld.SEED;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassCommitReceipt;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreSteps;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.WorldRecord;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;

@ExtendWith(TestDeadlines.class)
@Timeout(value = TestDeadlines.WATCHDOG_MULTIPLIER * 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class SolvedLandmassTest {
	private static final CanonicalWorldFixture.Land ISLAND = (x, z) -> Math.abs(x) <= 160 && Math.abs(z) <= 160;

	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	private enum AtReady { UNDISTURBED, NO_FREE_HEAP, CANCEL }

	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void onlyCancellationStopsTheSolvedLandmassBeforeCommit(boolean quick, @TempDir Path root) throws Exception {
		var profile = quick ? ComputationProfile.FAST : ComputationProfile.STANDARD;
		var normal = run(root.resolve("normal"), profile, AtReady.UNDISTURBED);
		var pressed = run(root.resolve("pressed"), profile, AtReady.NO_FREE_HEAP);
		assertEquals(normal.size(), pressed.size());
		for (int i = 0; i < normal.size(); i++) {
			Path expected = normal.get(i), actual = pressed.get(i);
			assertEquals(expected.getFileName(), actual.getFileName());
			assertEquals(-1L, Files.mismatch(expected, actual), expected.toString());
		}
		run(root.resolve("cancelled"), profile, AtReady.CANCEL);
	}

	private static List<Path> run(Path root, ComputationProfile profile, AtReady event) throws Exception {
		var preset = StoredFloodWorld.preset();
		preset.rivers().rillsEnabled = true;
		preset.fluvialErosion().fastMode = profile.isFast();
		var identity = FluvialRepository.Identity.of(preset, SEED);
		var domain = IslandDomainFingerprint.from(preset);
		var transport = FluvialTransportIdentities.active(new FluvialOverlayRequest(root, null, WorldFluvialBinding.DIMENSION_ID, SEED, preset));
		var seal = new WorldRecord.Seal(transport, ArtifactFingerprint.hashUtf8("solved island"));
		LandmassStore.createSealed(root, identity, FluvialQuality.DRAFT.nodeBudget(), seal).finish();
		var store = LandmassStore.openSealed(root, identity, domain, transport, ignored -> {});
		var collector = new AdmissionCollector(System::nanoTime, () -> {});
		var account = new HeapReservations(collector);
		var heap = new CommitHeap(account, event);
		var solves = new AtomicInteger();
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, heap::available, ISLAND, solves, collector, true);
		var keeper = new StoredLandmassKeeper(store, 4, collector, heap::available);
		var exploration = Exploration.stored(store, FluvialQuality.DRAFT, 4).withKeeper(keeper).withWorkers(2, 2, 2);
		String id;
		try (var source = new CanonicalLandmassSource(preset, SEED, CanonicalWorldFixture.context(preset, SEED, ISLAND, new AtomicInteger()),
				preparation, heap::available, collector, account)) {
			source.storeHeap(heap::geometry);
			source.attachStore(store);
			source.beforeCommitGrant(() -> {
				heap.ready();
				if (event == AtReady.CANCEL) source.cancelPending();
			});
			StoreSteps.watch(store, heap::step);
			try (var overlay = new LazyFluvialOverlay(source.bitmap(), source, LocalSeaRules.PROVISIONAL, identity.unitsPerNormalized(), exploration)) {
				var scan = overlay.manualScan(new RequestKey(0, 0, 0));
				assertTrue(scan.advance(1, () -> true));
				var target = scan.targets().getFirst();
				id = target.id();
				// A sealed commit must read back the region that discovery put on disk.
				assertTrue(source.awaitPublications(TestDeadlines.nanos(60, TimeUnit.SECONDS)));
				assertTrue(source.publications().written() > 0);
				overlay.offerManual(target);
				TestDeadlines.await(() -> !target.computing(), 60, TimeUnit.SECONDS, "the manual island settled");
				assertEquals(1, solves.get());
				assertEquals(1, heap.finished);
				assertTrue(heap.solved > 0, "the completed solve still owns its reservation");
				assertEquals(0L, account.reserved());
				assertEquals(0, account.live());
				assertEquals(0, heap.geometryReads, "covered geometry asked for free heap");
				assertEquals(0, heap.reads, "covered commit asked for free heap");
				var flights = overlay.stats().flights().stream().map(LazyOverlayStats.Flight::result).toList();
				if (event == AtReady.CANCEL) {
					assertEquals(List.of("STOPPED"), flights);
					assertNull(target.kept());
					assertEquals(0, heap.steps);
					assertEquals(0L, keeper.committed());
					assertEquals(LandmassStore.State.ABSENT, store.lookup(id).state());
					return List.of();
				}
				assertEquals(List.of("READY"), flights);
				assertNotNull(target.island());
				assertEquals(1L, keeper.committed());
				assertEquals(1, heap.writers);
				assertTrue(heap.writing > 0 && heap.writing < heap.solved, "the writer gives the retired solver workspace back");
				assertEquals(heap.writing, heap.published);
				assertEquals(heap.peak, account.peakReserved(), "the commit must not raise the peak");
				if (event == AtReady.NO_FREE_HEAP) {
					System.out.println("RTF_KEEP mode=" + (profile.isFast() ? "Quick" : "Full") + " solvedBytes=" + heap.solved
						+ " writingBytes=" + heap.writing + " peakBytes=" + heap.peak + " geometryReads=" + heap.geometryReads
						+ " admissionReads=" + heap.reads + " endBytes=" + account.reserved());
				}
			}
		}
		return files(LandmassStore.openSealed(root, identity, domain, transport, ignored -> {}), id, profile);
	}

	private static List<Path> files(LandmassStore store, String id, ComputationProfile profile) throws IOException {
		var lookup = store.lookup(id);
		assertEquals(LandmassStore.State.COMMITTED, lookup.state());
		var entry = lookup.entry();
		assertTrue(entry.ready());
		assertEquals(profile, entry.profile());
		assertNotNull(entry.rills());
		var directory = store.directory();
		var receipt = LandmassCommitReceipt.read(directory, id, entry.identityKey());
		assertNotNull(receipt);
		receipt.requireEntry(entry);
		assertFalse(receipt.geometry().isEmpty());
		var files = new ArrayList<Path>();
		files.add(directory.resolve(entry.fileName()));
		files.add(directory.resolve(entry.storedForm().raster().fileName()));
		files.add(directory.resolve(entry.storedForm().vectors().fileName()));
		files.add(directory.resolve(entry.rills().fileName()));
		files.add(LandmassCommitReceipt.path(directory, id));
		for (var proof : receipt.geometry()) files.add(directory.resolve(proof.key().fileName()));
		return files;
	}

	/** Keep discovery and the independent geometry publisher out of the refusal. Opening may ask again once the entry is durable. */
	private static final class CommitHeap {
		private final HeapReservations account;
		private final AtReady event;
		private volatile Thread writer;
		private int finished, steps, writers, reads, geometryReads;
		private long solved, peak, writing, published;

		CommitHeap(HeapReservations account, AtReady event) {
			this.account = account;
			this.event = event;
		}

		void ready() {
			this.finished++;
			this.solved = this.account.reserved();
			this.peak = this.account.peakReserved();
			this.writer = Thread.currentThread();
		}

		long available() {
			if (this.writer == null) return AMPLE;
			this.reads++;
			return this.event == AtReady.UNDISTURBED ? AMPLE : 0L;
		}

		long geometry() {
			if (this.writer != Thread.currentThread()) return AMPLE;
			this.geometryReads++;
			return this.event == AtReady.UNDISTURBED ? AMPLE : 0L;
		}

		void step(String step) {
			this.steps++;
			if (step.equals("BEGIN")) {
				this.writers = this.account.live();
				this.writing = this.account.reserved();
			}
			if (step.equals("PUBLISHED")) {
				this.published = this.account.reserved();
				this.writer = null;
			}
		}
	}
}
