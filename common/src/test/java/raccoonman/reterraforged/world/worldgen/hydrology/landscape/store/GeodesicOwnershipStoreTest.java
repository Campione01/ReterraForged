package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CoarseLandObservations;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.NearestCoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

@Timeout(120)
class GeodesicOwnershipStoreTest {
	private static final long SEED = 0x6000_0000_0000_002aL;
	private static final IslandDomainFingerprint PRESET = new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("geodesic terrain fixture").value());
	private static final ArtifactFingerprint WORLD = ArtifactFingerprint.hashUtf8("geodesic world rule 6");
	@TempDir Path temp;
	final AtomicInteger samples = new AtomicInteger();

	@Test
	void codecRestoresTheFullCertificateAndRejectsAnotherWorldKeyRuleOrDistance() throws Exception {
		var value = this.field(line(-16, 17, 0), -16, 0, true);
		var codec = new GeodesicOwnershipCodec(value.key(), SEED, PRESET);
		byte[] bytes = codec.serialize(value);
		this.samples.set(0);
		GeodesicOwnership restored = codec.deserialize(bytes);
		assertEquals(value.key(), restored.key());
		assertEquals(value.region().nodeCount(), restored.region().nodeCount());
		for (int i = 0; i < value.region().nodeCount(); i++) {
			assertEquals(value.region().node(i), restored.region().node(i));
			assertEquals(value.region().sourceOrdinalAtNode(i), restored.region().sourceOrdinalAtNode(i));
			assertEquals(value.region().distanceStepsAtNode(i), restored.region().distanceStepsAtNode(i));
		}
		assertThrows(IOException.class, () -> new GeodesicOwnershipCodec(SEED + 1, PRESET).deserialize(bytes));
		assertThrows(IOException.class, () -> new GeodesicOwnershipCodec(SEED, new IslandDomainFingerprint("0".repeat(64))).deserialize(bytes));
		assertThrows(IOException.class, () -> new GeodesicOwnershipCodec(new ArtifactKey(ArtifactKind.DOMAIN, 6, ArtifactFingerprint.hashUtf8("other key")), SEED, PRESET).deserialize(bytes));
		byte[] future = bytes.clone(); ByteBuffer.wrap(future).putInt(8, 7);
		assertThrows(UnsupportedArtifactVersionException.class, () -> codec.deserialize(future));
		byte[] wrongDistance = bytes.clone(); ByteBuffer.wrap(wrongDistance).putInt(wrongDistance.length - Integer.BYTES, 0);
		assertThrows(IOException.class, () -> codec.deserialize(wrongDistance));
		assertEquals(0, this.samples.get());
	}

	@Test
	void coldPointReadsUseOnlyTheIndexedPageAndOwnerAndHandleNegativePageEdges() throws Exception {
		LongOpenHashSet cross = line(-272, 272, -16);
		for (int z = -272; z <= 272; z++) cross.add(pack(-16, z));
		GeodesicOwnership value = this.field(cross, -16, -16, false);
		HydrologyArtifactStore artifacts = this.reader("negative-pages");
		try (var store = this.store(artifacts)) {
			assertFalse(Files.exists(index(artifacts)));
			assertEquals(0, store.stats().catalogReads());
			store.publish(value);
		}
		this.samples.set(0);
		try (var reopened = this.store(artifacts)) {
			assertEquals(0, reopened.stats().pageReads());
			for (int[] point : new int[][] { {-4096, -256}, {-256, -4096}, {-16, -256}, {-256, -16}, {4096, -256}, {-256, 4096} }) {
				assertPoint(value, reopened.findPoint(point[0], point[1]).orElseThrow(), point[0], point[1]);
			}
			assertEquals(0, reopened.stats().geometryLoads(), "normal indexed reads decoded the whole ownership field");
			assertEquals(1, reopened.coarseSample(0, -1));
			assertEquals(0, reopened.coarseSample(0, 0));
			for (int i = 100; i < 120; i++) {
				assertTrue(reopened.findPoint(i * 4096, 0).isEmpty());
				assertEquals(-1, reopened.coarseSample(i * 16, 0));
			}
			assertTrue(reopened.stats().cachedPages() <= 8);
			assertEquals(0, reopened.stats().geometryLoads(), "unknown ocean queries scanned full field files");
			assertThrows(IllegalArgumentException.class, () -> reopened.findPoint(1, 0));
			assertEquals(value.key(), reopened.findContaining(-16, -256).orElseThrow().key());
		}
		assertEquals(0, this.samples.get());
	}

	@Test
	void multipleRegionsSurviveAnotherScopedWriterAndConflictsPublishNothing() throws Exception {
		LongOpenHashSet all = line(0, 32, 0); all.addAll(line(256, 288, 32)); all.addAll(line(512, 544, 64));
		GeodesicOwnership a = this.field(all, 0, 0, false), b = this.field(all, 256, 32, false), c = this.field(all, 512, 64, false);
		HydrologyArtifactStore artifacts = this.reader("multiple");
		try (var first = this.store(artifacts); var second = this.store(artifacts)) {
			first.publish(a); second.publish(b); first.publish(c);
		}
		try (var reopened = this.store(artifacts)) {
			assertPoint(a, reopened.findPoint(0, 0).orElseThrow(), 0, 0);
			assertPoint(b, reopened.findPoint(4096, 512).orElseThrow(), 4096, 512);
			assertPoint(c, reopened.findPoint(8192, 1024).orElseThrow(), 8192, 1024);
			Map<String, String> before = tree(artifacts.directory());
			var overlapping = this.field(all, 0, 0, true);
			assertThrows(IOException.class, () -> reopened.publish(overlapping));
			assertEquals(before, tree(artifacts.directory()));
			var contradictory = this.field(new LongOpenHashSet(new long[] {pack(8, 1)}), 8, 1, false);
			assertThrows(IOException.class, () -> reopened.publish(contradictory));
			assertEquals(before, tree(artifacts.directory()));
		}
	}

	@Test
	void missingAndCorruptDerivedFilesRebuildWithoutTerrainOrHydrology() throws Exception {
		GeodesicOwnership value = this.field(line(0, 32, 0), 0, 0, false);
		assertTrue(value.key().fileName().endsWith(".domain.rtfh"), "the geometry fixture uses the current artifact name");
		for (String damage : List.of("missing-page", "corrupt-page", "missing-owner", "corrupt-owner", "missing-catalog", "corrupt-catalog")) {
			HydrologyArtifactStore artifacts = this.reader(damage);
			try (var store = this.store(artifacts)) { store.publish(value); }
			Path target = damage.endsWith("page") ? index(artifacts).resolve("pages/0_0.page") : index(artifacts).resolve("catalog.bin");
			if (damage.endsWith("owner")) try (var files = Files.list(index(artifacts).resolve("owners"))) { target = files.findFirst().orElseThrow(); }
			ArtifactFingerprint geometry = ArtifactFingerprint.hash(Files.readAllBytes(artifacts.directory().resolve(value.key().fileName())));
			if (damage.startsWith("missing")) Files.delete(target); else flipLast(target);
			this.samples.set(0);
			try (var reopened = this.store(artifacts)) {
				String recovery = "geometry recovery reads the .rtfh source for " + damage;
				var recovered = assertDoesNotThrow(() -> reopened.findPoint(16, 0), recovery);
				assertTrue(recovered.isPresent(), recovery);
				assertPoint(value, recovered.orElseThrow(), 16, 0);
			}
			assertTrue(Files.isRegularFile(target), damage);
			assertEquals(geometry, ArtifactFingerprint.hash(Files.readAllBytes(artifacts.directory().resolve(value.key().fileName()))));
			assertEquals(0, this.samples.get(), damage);
		}
	}

	/**
	 * Review 2, minor 8: after a crash during a publication a region's pages may be missing. The first reader that rebuilds one of
	 * them from the region's geometry writes the region's other missing pages with the same reading of the geometry, so the
	 * readers after it read page files instead of decoding the geometry again for each page. The pages are the ones a complete
	 * publication writes.
	 */
	@Test
	void theMissingPagesOfARegionAreRebuiltFromOneReadOfItsGeometry() throws Exception {
		GeodesicOwnership wide = this.field(line(0, 600, 0), 0, 0, false);
		HydrologyArtifactStore artifacts = this.reader("missing-pages");
		try (var store = this.store(artifacts)) { store.publish(wide); }
		Path pages = index(artifacts).resolve("pages");
		Map<String, String> written = tree(pages);
		assertTrue(written.size() >= 3, "the region lies on several pages: " + written.keySet());
		try (var files = Files.list(pages)) { for (Path page : files.toList()) Files.delete(page); }
		this.samples.set(0);
		try (var reopened = this.store(artifacts)) {
			assertPoint(wide, reopened.findPoint(16, 0).orElseThrow(), 16, 0);
			assertPoint(wide, reopened.findPoint(16 * 590, 0).orElseThrow(), 16 * 590, 0);
			assertEquals(1, reopened.stats().geometryLoads(), "a missing page was rebuilt from another read of the region's geometry");
		}
		assertEquals(written, tree(pages), "the pages rebuilt differ from the ones the publication wrote");
		assertEquals(0, this.samples.get());
	}

	/** Two readers of missing pages of one region: the one that waited for the other's rebuild reads the page that one wrote. */
	@Test
	void aReaderThatWaitedForAnotherReadersRebuildReadsThePageItWrote() throws Exception {
		GeodesicOwnership wide = this.field(line(0, 600, 0), 0, 0, false);
		HydrologyArtifactStore artifacts = this.reader("missing-pages-two-readers");
		try (var store = this.store(artifacts)) { store.publish(wide); }
		Path pages = index(artifacts).resolve("pages");
		try (var files = Files.list(pages)) { for (Path page : files.toList()) Files.delete(page); }
		var decoding = new java.util.concurrent.CountDownLatch(1);
		var decode = new java.util.concurrent.CountDownLatch(1);
		var first = new java.util.concurrent.atomic.AtomicReference<Thread>();
		// The first reader's read of the region's geometry waits until the second reader waits for the write lock.
		java.util.function.LongSupplier heap = () -> {
			if (Thread.currentThread() == first.get() && decoding.getCount() > 0) {
				decoding.countDown();
				try { decode.await(60, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
			}
			return 1L << 40;
		};
		var failures = new java.util.concurrent.ConcurrentLinkedQueue<Throwable>();
		var answers = new java.util.concurrent.ConcurrentHashMap<Integer, GeodesicOwnershipStore.Point>();
		try (var reopened = new GeodesicOwnershipStore(artifacts, WORLD, SEED, PRESET, heap)) {
			Thread a = new Thread(() -> {
				try { answers.put(16, reopened.findPoint(16, 0).orElseThrow()); } catch (Throwable thrown) { failures.add(thrown); }
			}, "first-reader");
			first.set(a);
			a.start();
			assertTrue(decoding.await(60, java.util.concurrent.TimeUnit.SECONDS), "the first reader rebuilds its page");
			Thread b = new Thread(() -> {
				try { answers.put(16 * 590, reopened.findPoint(16 * 590, 0).orElseThrow()); } catch (Throwable thrown) { failures.add(thrown); }
			}, "second-reader");
			b.start();
			awaitParkedIn(b, "ReentrantLock$Sync");
			decode.countDown();
			a.join(60_000);
			b.join(60_000);
			assertTrue(failures.isEmpty(), failures.toString());
			assertPoint(wide, answers.get(16), 16, 0);
			assertPoint(wide, answers.get(16 * 590), 16 * 590, 0);
			assertEquals(1, reopened.stats().geometryLoads(), "the reader that waited decoded the region again");
		} finally {
			decode.countDown();
		}
	}

	@Test
	void interruptedPublicationRecoversCompleteGeometryAndRetiresOnlyAnEmptyIntent() throws Exception {
		GeodesicOwnership value = this.field(line(0, 32, 0), 0, 0, false);
		for (var stage : GeodesicOwnershipStore.Stage.values()) {
			HydrologyArtifactStore artifacts = this.reader("interrupted-" + stage);
			try (var store = this.store(artifacts)) {
				store.probe(at -> { if (at == stage) throw new CancellationException("test interruption"); });
				assertThrows(CancellationException.class, () -> store.publish(value));
			}
			Path pending = index(artifacts).resolve("publication.pending");
			assertTrue(Files.isRegularFile(pending));
			this.samples.set(0);
			try (var reopened = this.store(artifacts)) {
				if (stage == GeodesicOwnershipStore.Stage.INTENT_WRITTEN) {
					assertTrue(reopened.findPoint(0, 0).isEmpty());
					assertEquals(-1, reopened.coarseSample(0, 0));
					assertFalse(Files.exists(pending));
					reopened.publish(value);
				}
				assertPoint(value, reopened.findPoint(0, 0).orElseThrow(), 0, 0);
			}
			assertFalse(Files.exists(pending));
			assertEquals(0, this.samples.get());
		}
	}

	@Test
	void foreignAndFutureDerivedDataAreProtectedAndNeverBecomeUnowned() throws Exception {
		GeodesicOwnership value = this.field(line(0, 32, 0), 0, 0, false);
		for (boolean future : new boolean[] { false, true }) {
			HydrologyArtifactStore artifacts = this.reader("protected-" + future);
			try (var store = this.store(artifacts)) { store.publish(value); }
			Path page = index(artifacts).resolve("pages/0_0.page");
			byte[] changed = Files.readAllBytes(page);
			if (future) ByteBuffer.wrap(changed).putInt(4, 2); else changed[12] ^= 1;
			rehash(changed); Files.write(page, changed);
			try (var reopened = this.store(artifacts)) { assertThrows(IOException.class, () -> reopened.findPoint(0, 0)); }
			assertArrayEquals(changed, Files.readAllBytes(page));
			try (var foreign = new GeodesicOwnershipStore(artifacts, ArtifactFingerprint.hashUtf8("another world"), SEED, PRESET)) {
				assertThrows(IOException.class, () -> foreign.findPoint(0, 0));
			}
		}
	}

	@Test
	void lowHeapRefusesBeforeFullDecodeAndDoesNotRetireACompletedPendingGeometry() throws Exception {
		GeodesicOwnership value = this.field(line(0, 32, 0), 0, 0, false);
		HydrologyArtifactStore artifacts = this.reader("low-heap");
		try (var store = this.store(artifacts)) {
			store.probe(at -> { if (at == GeodesicOwnershipStore.Stage.GEOMETRY_VERIFIED) Thread.currentThread().interrupt(); });
			try { assertThrows(CancellationException.class, () -> store.publish(value)); }
			finally { Thread.interrupted(); }
		}
		Map<String, String> before = tree(artifacts.directory());
		try (var limited = new GeodesicOwnershipStore(artifacts, WORLD, SEED, PRESET, () -> 0L)) {
			var refusal = assertThrows(GeodesicOwnershipStore.MemoryRefusedException.class, () -> limited.load(value.key()));
			assertTrue(refusal.requiredBytes() > refusal.availableBytes());
			assertEquals(0L, refusal.availableBytes());
			assertEquals(0, limited.stats().geometryLoads());
			assertThrows(GeodesicOwnershipStore.MemoryRefusedException.class, () -> limited.findPoint(0, 0));
			assertEquals(before, tree(artifacts.directory()));
		}
		try (var reopened = this.store(artifacts)) { assertPoint(value, reopened.findPoint(0, 0).orElseThrow(), 0, 0); }
	}

	@Test
	void sourceFreeUnownedLandIsPresentAndDistinctFromAnUnknownPoint() throws Exception {
		GeodesicOwnership value = this.field(new LongOpenHashSet(new long[] {pack(1, 1), pack(2, 1)}), 1, 1, false);
		assertNull(value.isolatedOwner());
		HydrologyArtifactStore artifacts = this.reader("unowned");
		try (var store = this.store(artifacts)) { store.publish(value); }
		try (var reopened = this.store(artifacts)) {
			var point = reopened.findPoint(16, 16).orElseThrow();
			assertNull(point.owner()); assertNull(point.coarseSite()); assertEquals(-1, point.distanceSteps());
			assertTrue(reopened.findPoint(16, 32).isEmpty());
			assertEquals(0, reopened.coarseSample(0, 0));
		}
	}

	/**
	 * Follow-up 6: free heap counts uncollected garbage, so a store used without a lock others wait on takes the shared admission
	 * collection once before it refuses a geometry read; a lasting shortage is still refused.
	 */
	@Test
	void aShortReadingTakesTheSharedCollectionOnceBeforeItRefuses() throws Exception {
		GeodesicOwnership value = this.field(line(0, 32, 0), 0, 0, false);
		HydrologyArtifactStore artifacts = this.reader("collected-heap");
		try (var store = this.store(artifacts)) { store.publish(value); }
		AtomicLong heap = new AtomicLong();
		var collector = new AdmissionCollector(System::nanoTime, () -> heap.set(1L << 30));
		try (var collecting = new GeodesicOwnershipStore(artifacts, WORLD, SEED, PRESET, heap::get, collector)) {
			assertEquals(value.key(), collecting.load(value.key()).key());
			assertEquals(1, collector.collections());
		}
		heap.set(0);
		var lasting = new AdmissionCollector(System::nanoTime, () -> {});
		try (var refused = new GeodesicOwnershipStore(artifacts, WORLD, SEED, PRESET, heap::get, lasting)) {
			assertThrows(GeodesicOwnershipStore.MemoryRefusedException.class, () -> refused.load(value.key()));
			assertEquals(1, lasting.collections());
		}
	}

	/**
	 * Review M1: a publication holds no lock a reader takes. It is held here at every stage in turn, and at each one another
	 * thread reads points of an earlier region, of the region being published and of unknown ground, a coarse sample, and the
	 * earlier region's complete geometry. Until the catalog is renamed the readers see the store as it was; from then on they see
	 * the new region, on pages the publication has not written yet too.
	 */
	@Test
	void readersAnswerAtEveryStageOfAPublication() throws Exception {
		LongOpenHashSet all = line(0, 32, 0);
		all.addAll(line(0, 32, 64));
		GeodesicOwnership earlier = this.field(all, 0, 0, false), published = this.field(all, 0, 64, false);
		HydrologyArtifactStore artifacts = this.reader("readers-during-publication");
		var reached = new java.util.concurrent.LinkedBlockingQueue<Object>();
		var proceed = new java.util.concurrent.LinkedBlockingQueue<Boolean>();
		Object done = new Object();
		var readers = java.util.concurrent.Executors.newSingleThreadExecutor();
		List<GeodesicOwnershipStore.Stage> stages = new ArrayList<>();
		try (var store = this.store(artifacts)) {
			store.publish(earlier);
			store.probe(stage -> {
				reached.add(stage);
				try { proceed.take(); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
			});
			var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
			Thread writer = new Thread(() -> {
				try { store.publish(published); } catch (Throwable thrown) { failure.set(thrown); } finally { reached.add(done); }
			}, "publishing");
			writer.start();
			try {
				for (Object at = reached.poll(60, java.util.concurrent.TimeUnit.SECONDS); at != done; at = reached.poll(60, java.util.concurrent.TimeUnit.SECONDS)) {
					assertNotNull(at, "the publication reached its next stage");
					var stage = (GeodesicOwnershipStore.Stage) at;
					stages.add(stage);
					boolean committed = stage.compareTo(GeodesicOwnershipStore.Stage.CATALOG_PUBLISHED) >= 0;
					// The publication is parked inside its stage, with whatever it holds: a reader on another thread must not need it.
					var read = readers.submit(() -> {
						// First what needs no owner record: a region shown before its catalog entry would send the reader on to its owner.
						assertEquals(committed ? 1 : -1, store.coarseSample(0, 4), "the region was readable before its catalog entry (its coarse sample) at " + stage);
						assertEquals(1, store.coarseSample(0, 0));
						assertPoint(earlier, store.findPoint(16, 0).orElseThrow(), 16, 0);
						var point = store.findPoint(16, 64 * 16);
						if (committed) assertPoint(published, point.orElseThrow(), 16, 64 * 16);
						else assertTrue(point.isEmpty(), "the region was readable before its catalog entry: " + stage);
						assertTrue(store.findPoint(50 * 4096, 0).isEmpty());
						assertEquals(earlier.key(), store.load(earlier.key()).key());
						return null;
					});
					try {
						read.get(60, java.util.concurrent.TimeUnit.SECONDS);
					} catch (java.util.concurrent.ExecutionException failed) {
						if (failed.getCause() instanceof AssertionError assertion) throw assertion;
						throw failed;
					}
					proceed.add(Boolean.TRUE);
				}
			} finally {
				for (int i = 0; i < 16; i++) proceed.add(Boolean.TRUE);
				writer.join(60_000);
				readers.shutdownNow();
			}
			assertNull(failure.get());
			assertEquals(List.of(GeodesicOwnershipStore.Stage.INTENT_WRITTEN, GeodesicOwnershipStore.Stage.GEOMETRY_VERIFIED, GeodesicOwnershipStore.Stage.CATALOG_PUBLISHED),
				stages.subList(0, 3));
			assertTrue(stages.size() >= 4 && stages.subList(3, stages.size()).stream().allMatch(stage -> stage == GeodesicOwnershipStore.Stage.PAGE_PUBLISHED), stages.toString());
			assertPoint(published, store.findPoint(16, 64 * 16).orElseThrow(), 16, 64 * 16);
		}
		this.samples.set(0);
		try (var reopened = this.store(artifacts)) {
			assertPoint(earlier, reopened.findPoint(16, 0).orElseThrow(), 16, 0);
			assertPoint(published, reopened.findPoint(16, 64 * 16).orElseThrow(), 16, 64 * 16);
			assertEquals(0, reopened.stats().geometryLoads(), "every page was written: nothing is rebuilt from geometry");
		}
		assertEquals(0, this.samples.get());
	}

	/**
	 * Review 2, mutant N09: a publication that fails after its catalog rename leaves nothing of itself standing in for the files.
	 * The view is read again from them, the region is answered from what is on disk, and no projection of the failed publication
	 * stays in memory. (The canonical source's publisher tries a failed write again; that retry finds the region catalogued and
	 * writes nothing, so a projection kept now would stand in for the unwritten pages, holding the region, until the next region.)
	 */
	@Test
	void aPublicationThatFailsAfterItsCatalogRenameIsReadAgainFromTheFiles() throws Exception {
		LongOpenHashSet all = line(0, 32, 0);
		all.addAll(line(0, 32, 64));
		GeodesicOwnership earlier = this.field(all, 0, 0, false), published = this.field(all, 0, 64, false);
		HydrologyArtifactStore artifacts = this.reader("failed-after-rename");
		try (var store = this.store(artifacts)) {
			store.publish(earlier);
			store.probe(stage -> {
				if (stage == GeodesicOwnershipStore.Stage.PAGE_PUBLISHED) throw new IllegalStateException("the disk is full");
			});
			assertThrows(IllegalStateException.class, () -> store.publish(published));
			store.probe(stage -> { });
			assertFalse(store.publicationInFlight(), "the failed publication still stands in for the files");
			long catalogReads = store.stats().catalogReads();
			assertPoint(published, store.findPoint(16, 64 * 16).orElseThrow(), 16, 64 * 16);
			assertEquals(catalogReads + 1, store.stats().catalogReads(), "the view was not read again from the files");
			assertPoint(earlier, store.findPoint(16, 0).orElseThrow(), 16, 0);
			assertEquals(published.key(), store.publish(published), "a retry finds the region catalogued");
			assertFalse(store.publicationInFlight());
		}
		try (var reopened = this.store(artifacts)) {
			assertPoint(earlier, reopened.findPoint(16, 0).orElseThrow(), 16, 0);
			assertPoint(published, reopened.findPoint(16, 64 * 16).orElseThrow(), 16, 64 * 16);
		}
	}

	/**
	 * A reader that finds its page and its owner cached takes no lock: with many chunk threads on one store, a thread descheduled
	 * inside the store's monitor would otherwise hold up every other reader. The monitor is held here for as long as the readers run.
	 */
	@Test
	void aCachedPageAndOwnerAnswerWhileTheStoresMonitorIsHeld() throws Exception {
		GeodesicOwnership field = this.field(line(0, 32, 0), 0, 0, false);
		var readers = java.util.concurrent.Executors.newSingleThreadExecutor();
		try (var store = this.store(this.reader("lock-free-hits"))) {
			store.publish(field);
			assertPoint(field, store.findPoint(16, 0).orElseThrow(), 16, 0);
			assertEquals(1, store.coarseSample(0, 0));
			long pageReads = store.stats().pageReads(), ownerReads = store.stats().ownerReads();
			synchronized (store) {
				readers.submit(() -> {
					for (int x = 0; x <= 32; x++) assertPoint(field, store.findPoint(x * 16, 0).orElseThrow(), x * 16, 0);
					assertEquals(1, store.coarseSample(0, 0));
					assertTrue(store.findPoint(16, 16 * 40).isEmpty());
					return null;
				}).get(60, java.util.concurrent.TimeUnit.SECONDS);
			}
			assertEquals(pageReads, store.stats().pageReads(), "the readers found their page cached");
			assertEquals(ownerReads, store.stats().ownerReads());
		} finally {
			readers.shutdownNow();
		}
	}

	/**
	 * Readers read page and owner files outside every lock a publication holds for long, so a read and a rename of the same file
	 * can meet; on Windows the rename of a file that is open fails. They are kept apart: a reader's file read waits for a rename
	 * in flight, and a rename waits for the reads in flight. Shown by holding each side of the lock that does it.
	 */
	@Test
	void aFileReadAndARenameOfTheSameFileNeverMeet() throws Exception {
		LongOpenHashSet all = line(0, 32, 0);
		all.addAll(line(0, 32, 64));
		GeodesicOwnership first = this.field(all, 0, 0, false), second = this.field(all, 0, 64, false);
		HydrologyArtifactStore artifacts = this.reader("read-and-rename");
		try (var store = this.store(artifacts)) { store.publish(first); }
		try (var store = this.store(artifacts)) {
			// A rename is in flight (the write side is held): a reader that must read its page file waits for it.
			var answer = new java.util.concurrent.atomic.AtomicReference<java.util.Optional<GeodesicOwnershipStore.Point>>();
			var readFailure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
			Thread reader = new Thread(() -> {
				try { answer.set(store.findPoint(16, 0)); } catch (Throwable thrown) { readFailure.set(thrown); }
			}, "reader");
			store.files.writeLock().lock();
			try {
				reader.start();
				awaitParkedIn(reader, "ReentrantReadWriteLock$ReadLock");
				assertNull(answer.get(), "the reader read a file while a rename was in flight");
				assertNull(readFailure.get());
			} finally { store.files.writeLock().unlock(); }
			reader.join(60_000);
			assertNull(readFailure.get());
			assertPoint(first, answer.get().orElseThrow(), 16, 0);

			// A read is in flight (the read side is held): the publication's first rename waits for it.
			List<GeodesicOwnershipStore.Stage> stages = new java.util.concurrent.CopyOnWriteArrayList<>();
			store.probe(stages::add);
			var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
			Thread writer = new Thread(() -> {
				try { store.publish(second); } catch (Throwable thrown) { failure.set(thrown); }
			}, "writer");
			store.files.readLock().lock();
			try {
				writer.start();
				awaitParkedIn(writer, "ReentrantReadWriteLock$WriteLock");
				assertEquals(List.of(), stages, "a file was renamed while a read was in flight");
			} finally { store.files.readLock().unlock(); }
			writer.join(60_000);
			assertNull(failure.get());
			assertPoint(second, store.findPoint(16, 64 * 16).orElseThrow(), 16, 64 * 16);
		}
	}

	/** Returns when the thread is parked inside the named lock class, or has ended: a state it stays in until the test acts. */
	private static void awaitParkedIn(Thread thread, String lockClass) {
		while (thread.isAlive()) {
			var state = thread.getState();
			if ((state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING)
				&& Arrays.stream(thread.getStackTrace()).anyMatch(frame -> frame.getClassName().endsWith(lockClass))) return;
			Thread.onSpinWait();
		}
	}

	/** Nine pages through a cache of eight: the page read longest ago is dropped, and one hit since keeps a page. */
	@Test
	void thePageCacheDropsThePageHitLongestAgo() throws Exception {
		int pageBlocks = 4096;
		LongOpenHashSet nodes = new LongOpenHashSet();
		for (int page = 0; page < 9; page++) nodes.add(pack(page * pageBlocks / 16, 0));
		HydrologyArtifactStore artifacts = this.reader("page-cache");
		List<GeodesicOwnership> fields = new ArrayList<>();
		try (var store = this.store(artifacts)) {
			for (int page = 0; page < 9; page++) {
				var field = this.field(nodes, page * pageBlocks / 16, 0, false);
				fields.add(field);
				store.publish(field);
			}
		}
		try (var store = this.store(artifacts)) {
			for (int page = 0; page < 8; page++) assertPoint(fields.get(page), store.findPoint(page * pageBlocks, 0).orElseThrow(), page * pageBlocks, 0);
			assertEquals(8, store.stats().pageReads());
			assertEquals(8, store.stats().cachedPages());
			// Page 0 is hit again, then a ninth page comes in: page 1 is now the one hit longest ago.
			assertPoint(fields.get(0), store.findPoint(0, 0).orElseThrow(), 0, 0);
			assertPoint(fields.get(8), store.findPoint(8 * pageBlocks, 0).orElseThrow(), 8 * pageBlocks, 0);
			assertEquals(9, store.stats().pageReads());
			assertEquals(8, store.stats().cachedPages());
			assertPoint(fields.get(0), store.findPoint(0, 0).orElseThrow(), 0, 0);
			assertEquals(9, store.stats().pageReads(), "the page hit before the ninth came in was dropped");
			assertPoint(fields.get(1), store.findPoint(pageBlocks, 0).orElseThrow(), pageBlocks, 0);
			assertEquals(10, store.stats().pageReads(), "the page hit longest ago stayed");
		}
	}

	private HydrologyArtifactStore reader(String name) throws Exception {
		return HydrologyArtifactStore.at(Files.createDirectories(this.temp.resolve(name)), LandmassStore.LIMITS, HydrologyArtifactCodecs.production(),
			CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.WORLD);
	}
	// A geometry read is admitted against the free heap of the moment, garbage included, and the shared collection may not run
	// then: in a test JVM after heavy tests that refused a publication's 8 MB verification read. The tests that are about heap
	// give their store a supply of their own; for the others, what the heap happens to hold is not what they read for.
	private GeodesicOwnershipStore store(HydrologyArtifactStore artifacts) { return new GeodesicOwnershipStore(artifacts, WORLD, SEED, PRESET, () -> Long.MAX_VALUE); }
	/** Review B m2: the codec admits regions up to the fine-region ceiling (decision 15), beyond the coarse identity limit. */
	@Test
	void theCodecBoundIsTheFineRegionCeiling() throws Exception {
		var value = this.field(line(-16, 17, 0), -16, 0, true);
		var codec = new GeodesicOwnershipCodec(value.key(), SEED, PRESET);
		byte[] bytes = codec.serialize(value);
		int ceiling = CanonicalLandmassResolver.Limits.PRODUCTION.maxFineRegionNodes();
		for (int nodes : new int[] {CanonicalLandmassResolver.Limits.PRODUCTION.maxClassifiedNodes() + 1, ceiling, ceiling + 1}) {
			byte[] prefix = Arrays.copyOf(bytes, Math.min(512, bytes.length));
			// Magic, versions, seed, preset, key and bounds precede the node count.
			ByteBuffer.wrap(prefix).putInt(4 + 4 + 4 + 8 + 2 + PRESET.value().length() + ArtifactFingerprint.BYTE_LENGTH + 16, nodes);
			int raw = 20 * ceiling + (1 << 20);
			var header = new ArtifactStreams.Header(value.key(), CompressionCodec.NONE, raw, raw, ArtifactFingerprint.hashUtf8("fixture"), 0);
			if (nodes <= ceiling) assertTrue(codec.requiredReadHeapBytes(header, prefix) > 0, nodes + " nodes");
			else assertThrows(IOException.class, () -> codec.requiredReadHeapBytes(header, prefix), nodes + " nodes");
		}
	}

	/**
	 * Review B m6: the owner-record bound follows the fine-region ceiling. The record size formula is checked against a
	 * written record, then applied to a fine-only descriptor at the ceiling, which the old 64 MiB bound refused.
	 */
	@Test
	void theOwnerRecordBoundFitsAFineOnlyDescriptorAtTheCeiling() throws Exception {
		GeodesicOwnership value = this.field(line(-16, 17, 0), -16, 0, false);
		HydrologyArtifactStore artifacts = this.reader("owner-bound");
		try (var store = this.store(artifacts)) {
			store.publish(value);
		}
		List<Path> records;
		try (var listed = Files.list(index(artifacts).resolve("owners"))) {
			records = listed.toList();
		}
		assertEquals(1, records.size());
		assertEquals(GeodesicOwnershipStore.ownerRecordBytes(value.owner(0).coarseLandMask().length), Files.size(records.getFirst()));
		int ceiling = CanonicalLandmassResolver.Limits.PRODUCTION.maxFineRegionNodes();
		assertTrue(GeodesicOwnershipStore.ownerRecordBytes(ceiling) <= GeodesicOwnershipStore.MAX_OWNER_BYTES,
			"a fine-only descriptor at the ceiling fits the owner-record bound");
	}

	private static Path index(HydrologyArtifactStore artifacts) { return artifacts.directory().resolve(GeodesicOwnershipStore.INDEX_DIRECTORY); }
	private static long pack(int x, int z) { return HydrologyDomainDescriptor.pack(x, z); }
	private static LongOpenHashSet line(int from, int to, int z) {
		LongOpenHashSet points = new LongOpenHashSet(); for (int x = from; x <= to; x++) points.add(pack(x, z)); return points;
	}
	private GeodesicOwnership field(LongOpenHashSet allLand, int seedX, int seedZ, boolean split) {
		TerrainSurfaceSampler sampler = (x, z, sample) -> {
			this.samples.incrementAndGet();
			int land = x % 16 == 0 && z % 16 == 0 && allLand.contains(pack(x / 16, z / 16)) ? 1 : 0;
			sample.set(land, land, .25F, .5F, 0, 0);
		};
		GeodesicLandRegion region = new GeodesicLandRegions(sampler, () -> false).regionAt(seedX * 16, seedZ * 16).orElseThrow();
		CoarseLandObservations observations = CoarseLandObservations.capture(region.bounds(), sampler, () -> false, ignored -> {});
		List<HydrologyDomainDescriptor> owners = new ArrayList<>();
		if (region.coarseSourceCount() > 0) {
			long[] sources = new long[region.coarseSourceCount()]; for (int i = 0; i < sources.length; i++) sources[i] = region.coarseSource(i);
			if (split && sources.length > 1) { owners.add(descriptor(LandmassKind.COARSE, Arrays.copyOf(sources, 1))); owners.add(descriptor(LandmassKind.COARSE, Arrays.copyOfRange(sources, 1, sources.length))); }
			else owners.add(descriptor(LandmassKind.COARSE, sources));
		}
		return GeodesicOwnership.restore(SEED, PRESET, region, owners, source -> split && source > 0 ? 1 : 0, null, observations, ignored -> {});
	}
	private static HydrologyDomainDescriptor descriptor(LandmassKind kind, long[] nodes) {
		Arrays.sort(nodes);
		long anchor = nodes[0];
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (long node : nodes) {
			if (NearestCoarseLand.compareSigned(node, anchor) < 0) anchor = node;
			int x = HydrologyDomainDescriptor.unpackX(node) * kind.spacing(), z = HydrologyDomainDescriptor.unpackZ(node) * kind.spacing();
			minX = Math.min(minX, x); minZ = Math.min(minZ, z); maxX = Math.max(maxX, x); maxZ = Math.max(maxZ, z);
		}
		int x = HydrologyDomainDescriptor.unpackX(anchor) * kind.spacing(), z = HydrologyDomainDescriptor.unpackZ(anchor) * kind.spacing();
		HydrologyBounds exact = new HydrologyBounds(minX, minZ, maxX, maxZ), land = kind == LandmassKind.COARSE ? exact.expand(kind.spacing()) : exact;
		HydrologyBounds sample = land.expand(2 * kind.spacing()); long[] empty = new long[0];
		long hash = HydrologyDomainIntegrity.hash(SEED, PRESET.value(), kind.identityVersion(), x, z, land, sample, kind.spacing(), 16, 2, nodes, empty, empty);
		return new HydrologyDomainDescriptor(HydrologyDomainId.create(SEED, PRESET, x, z, kind.identityVersion()), SEED, PRESET, kind.identityVersion(),
			x, z, land, sample, kind.spacing(), 16, 2, nodes, empty, empty, hash);
	}
	private static void assertPoint(GeodesicOwnership expected, GeodesicOwnershipStore.Point actual, int blockX, int blockZ) {
		assertEquals(expected.key(), actual.key());
		int index = expected.region().indexOfFine(blockX / 16, blockZ / 16), label = expected.region().sourceOrdinalAtNode(index);
		assertEquals(expected.region().distanceStepsAtNode(index), actual.distanceSteps());
		if (label < 0) assertNull(actual.coarseSite()); else assertEquals(Long.valueOf(expected.region().coarseSource(label)), actual.coarseSite());
		var owner = expected.ownerAtNode(index);
		if (owner == null) assertNull(actual.owner()); else { assertNotNull(actual.owner()); assertEquals(owner.id(), actual.owner().id()); assertEquals(owner.contentHash(), actual.owner().contentHash()); }
	}
	private static Map<String, String> tree(Path root) throws Exception {
		Map<String, String> files = new TreeMap<>();
		try (var paths = Files.walk(root)) { for (Path path : paths.filter(Files::isRegularFile).toList()) files.put(root.relativize(path).toString(), ArtifactFingerprint.hash(Files.readAllBytes(path)).value()); }
		return files;
	}
	private static void flipLast(Path path) throws Exception { byte[] bytes = Files.readAllBytes(path); bytes[bytes.length - 1] ^= 1; Files.write(path, bytes); }
	private static void rehash(byte[] bytes) throws Exception {
		MessageDigest hash = MessageDigest.getInstance("SHA-256"); hash.update(bytes, 0, bytes.length - 32); System.arraycopy(hash.digest(), 0, bytes, bytes.length - 32, 32);
	}
}
