package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;

class ReadyLeaseTest {
	private static final CanonicalWorldFixture.Land LAND = (x, z) ->
		Math.abs(z) <= 96 && (Math.abs(x) <= 128 || Math.abs(x - 512) <= 96);

	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	private static FluvialPreparationRequest request(int islands) {
		var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
		preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.world().continent.continentScale = 600;
		preset.fluvialErosion().maximumComputedIslands = islands;
		preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
		preset.fluvialErosion().fastMode = false;
		preset.rivers().rillsEnabled = true;
		return FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), 0x7a11_0000_0000_002aL);
	}

	private static FluvialPreparationService service(Path directory) throws IOException {
		return CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 1, () -> 2L << 30, LAND, new AtomicInteger());
	}

	@Test
	void previewHandoffEmptiesTheCapturedSlotEvenIfValidationFails() {
		var lattice = new PreparationLattice(-8, -8, 8, 3, 3, true);
		float[][] slot = {new float[9]};
		slot[0][4] = 17.5F;
		var preview = FluvialPreparationService.takePreviewFlow(lattice, slot);
		assertNull(slot[0]);
		assertEquals(17.5F, preview.at(0, 0));
		slot[0] = new float[8];
		assertThrows(IllegalArgumentException.class, () -> FluvialPreparationService.takePreviewFlow(lattice, slot));
		assertNull(slot[0]);
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void standardMembersStayLeasedThroughReadyWithoutChargingFastOrRestoredMembers(boolean fallback, @TempDir Path directory) throws Exception {
		var request = request(2);
		var service = service(directory.resolve("cache/reterraforged/hydrology-preview"));
		var heap = HeapReservations.shared();
		var before = heap.ranks();
		long baseline = heap.reserved();
		var ranks = new ArrayList<>(before);
		var peaks = new LinkedHashMap<String, Long>();
		var last = new LinkedHashMap<String, Long>();
		var ready = new AtomicBoolean();
		var neighbor = new AtomicBoolean();
		service.computeForTest((plan, ordinal) -> {
			if (ordinal == 1) {
				neighbor.set(true);
				assertEquals(ranks, heap.ranks());
				assertTrue(heap.reserved() > baseline, "the first manifest entry is still live");
				if (fallback && !plan.profile().isFast()) {
					return LandmassPreparation.Refused.of(FluvialPreparationRefusedException.fullModeTooLarge());
				}
			}
			return null;
		});
		service.publicationForTest((part, bytes) -> {
			if (bytes > 0) {
				if (neighbor.get() && fallback) assertEquals("publish", part, "FAST cannot use the preceding island's lease");
				var live = heap.ranks();
				if (live.size() > ranks.size()) {
					assertEquals("write", part);
					ranks.add(live.getLast());
				}
				assertEquals(ranks, live);
				assertTrue(heap.reserved() > baseline);
				peaks.merge(part, bytes, Math::max);
			}
			last.put(part, bytes);
		});
		var result = service.prepare(request, () -> false, event -> {
			if (event.stage() == Stage.READY) {
				assertEquals(before.size() + (fallback ? 1 : 2), ranks.size());
				assertEquals(ranks, heap.ranks());
				assertTrue(last.get("publish") > 0);
				ready.set(true);
			}
		});
		assertTrue(ready.get());
		assertTrue(neighbor.get());
		assertEquals(2, result.islands().size());
		if (!fallback) {
			for (var entry : result.manifest().islands()) {
				assertNotNull(service.readPreviewFlow(entry.rasterKey()), "both STANDARD members publish the detached flow");
			}
		}
		assertEquals(fallback, result.canonicalLandmasses().get(result.manifest().island(1).domainId()).profile().isFast());
		assertEquals(List.of("write", "rill-write", "geometry-write", "verify", "geometry-verify", "publish"), List.copyOf(peaks.keySet()));
		assertEquals(peaks.get("geometry-write"), peaks.get("geometry-verify"));
		long references = result.canonicalLandmasses().values().stream().mapToLong(value -> value.geometryKeys().size()).sum();
		assertEquals(ReadyLeases.publishBytes(2, references), peaks.get("publish").longValue());
		assertTrue(last.values().stream().allMatch(bytes -> bytes == 0));
		assertEquals(before, heap.ranks());
		assertEquals(baseline, heap.reserved());

		service.computeForTest((plan, ordinal) -> fail("both members should restore"));
		service.publicationForTest((part, bytes) -> fail("cache hit acquired a workspace for " + part));
		assertEquals(result.manifestKey(), service.prepare(request, () -> false, ignored -> {}).manifestKey());
		assertEquals(before, heap.ranks());
	}

	@Test
	void readbackRefusalIsTypedAndReleasesTheOriginalLease(@TempDir Path directory) throws Exception {
		var service = service(directory);
		var before = HeapReservations.shared().ranks();
		service.publicationForTest((part, bytes) -> {
			if ("verify".equals(part) && bytes > 0) {
				throw new LandmassPreparation.HeapRefusal("Readback", "", new LandmassPreparation.Named(FluvialQuality.DRAFT),
					91L << 20, 90L << 20, true);
			}
		});
		var failure = assertThrows(IOException.class, () -> service.prepare(request(1), () -> false, ignored -> {}));
		var refusal = FluvialPreparationRefusedException.find(failure);
		assertNotNull(refusal);
		assertEquals(FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY, refusal.kind());
		assertEquals(FluvialPreparationRefusedException.Scope.MACHINE_OR_SESSION, refusal.scope());
		assertEquals(91, refusal.memory().requiredMiB());
		assertEquals(90, refusal.memory().availableMiB());
		assertEquals(before, HeapReservations.shared().ranks());
		assertUnpublished(directory);
	}

	@Test
	void firstReleaseFailureDoesNotStrandOtherMembers() {
		var account = new HeapReservations(new AdmissionCollector(() -> 0L, () -> {}));
		var first = account.open();
		var second = account.open();
		var third = account.open();
		var failed = new UncheckedIOException(new IOException("first member"));
		var later = new IllegalStateException("second member");
		var cleanup = new ReadyLeases.Cleanup();
		cleanup.add(() -> { first.close(); throw failed; });
		cleanup.add(() -> { second.close(); throw later; });
		cleanup.add(third::close);
		assertSame(failed, assertThrows(UncheckedIOException.class, cleanup::close));
		assertEquals(0, account.live());
		assertEquals(List.of(later), List.of(failed.getSuppressed()));
		cleanup.close();
	}

	@Test
	void cleanupFailureAfterReadyKeepsTheCommittedSet(@TempDir Path directory) throws Exception {
		var service = service(directory);
		var before = HeapReservations.shared().ranks();
		var ready = new AtomicBoolean();
		var released = new AtomicBoolean();
		service.publicationForTest((part, bytes) -> {
			if ("publish".equals(part) && bytes == 0) {
				assertTrue(ready.get());
				assertEquals(before.size() + 2, HeapReservations.shared().live());
				released.set(true);
				throw new UncheckedIOException(new IOException("release after READY"));
			}
		});
		var result = service.prepare(request(2), () -> false, event -> {
			if (event.stage() == Stage.READY) ready.set(true);
		});
		assertTrue(released.get());
		assertEquals(2, result.islands().size());
		assertTrue(Files.isRegularFile(result.storeDirectory().resolve(result.manifestKey().fileName())));
		assertEquals(before, HeapReservations.shared().ranks());
	}

	@Test
	void publicationRefusalKeepsItsTypeAndSuppressedCleanupFailure(@TempDir Path directory) throws Exception {
		var service = service(directory);
		var before = HeapReservations.shared().ranks();
		var failure = new LandmassPreparation.HeapRefusal("Publish", "", new LandmassPreparation.Named(FluvialQuality.DRAFT),
			91L << 20, 90L << 20, true);
		var cleanup = new UncheckedIOException(new IOException("release during refusal"));
		service.publicationForTest((part, bytes) -> {
			if ("publish".equals(part)) throw bytes > 0 ? failure : cleanup;
		});
		var refused = assertThrows(FluvialPreparationRefusedException.class, () -> service.prepare(request(1), () -> false, ignored -> {}));
		assertEquals(FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY, refused.kind());
		assertSame(failure, refused.getCause());
		assertEquals(List.of(cleanup), List.of(failure.getSuppressed()));
		assertEquals(before, HeapReservations.shared().ranks());
		assertUnpublished(directory);
	}

	@Test
	void cancellationBeforeCommitClosesThePublicationWorkspace(@TempDir Path directory) throws Exception {
		var service = service(directory);
		var before = HeapReservations.shared().ranks();
		var cancelled = new AtomicBoolean();
		var cleanup = new UncheckedIOException(new IOException("release during cancellation"));
		service.publicationForTest((part, bytes) -> {
			if ("publish".equals(part) && bytes > 0) cancelled.set(true);
			if ("publish".equals(part) && bytes == 0) throw cleanup;
		});
		var stopped = assertThrows(CancellationException.class, () -> service.prepare(request(1), cancelled::get, ignored -> {}));
		assertEquals(List.of(cleanup), List.of(stopped.getSuppressed()));
		assertTrue(cancelled.get());
		assertEquals(before, HeapReservations.shared().ranks());
		assertUnpublished(directory);
	}

	private static void assertUnpublished(Path directory) throws IOException {
		try (var files = Files.walk(directory)) {
			assertFalse(files.anyMatch(Files::isRegularFile));
		}
	}
}
