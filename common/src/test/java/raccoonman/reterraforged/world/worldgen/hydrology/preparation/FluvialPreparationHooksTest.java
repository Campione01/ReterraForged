package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Kind;

class FluvialPreparationHooksTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void publicHeapSupplierControlsWhetherTheSameRequestCanRun(@TempDir Path directory) throws IOException {
		var heap = new AtomicLong(1);
		var phase = new AtomicReference<Stage>();
		var reads = new ArrayList<Stage>();
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 4, () -> {
			reads.add(phase.get());
			return heap.get();
		}, (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96, new AtomicInteger());
		var request = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false);
		assertFalse(service.isRunning());
		var refused = assertThrows(IOException.class, () -> service.prepare(request, () -> false, event -> {
			phase.set(event.stage());
			assertTrue(service.isRunning());
		}));
		var detail = FluvialPreparationRefusedException.find(refused);
		assertNotNull(detail);
		assertEquals(Kind.NOT_ENOUGH_MEMORY, detail.kind());
		assertEquals(0, detail.memory().availableMiB());
		assertFalse(service.isRunning());
		// A geometry refusal takes one fresh reading even when the shared collector is not due.
		assertEquals(List.of(Stage.DOMAIN, Stage.DOMAIN), reads, "geometry admission refuses before allocating a solve lattice");
		reads.clear();
		heap.set(2L << 30);
		var reachedReady = new AtomicBoolean();
		var ready = service.prepare(request, () -> false, event -> {
			phase.set(event.stage());
			assertTrue(service.isRunning(), event.stage().toString());
			if (event.stage() == Stage.READY) reachedReady.set(true);
		});
		assertEquals(request.inputFingerprint(), ready.inputFingerprint());
		assertTrue(reachedReady.get());
		assertFalse(service.isRunning());
		// The selected spawn is the search centre. Its completed ownership suffices for this
		// plan without a border check. Only the solve needs another allowance.
		assertEquals(List.of(Stage.DOMAIN, Stage.LATTICE), reads, "one geometry allowance and an independent lattice allowance");
	}

	@Test
	void aDifferentSelectedColumnStillNeedsItsOwnLookup(@TempDir Path directory) throws IOException {
		var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
		var request = new FluvialPreparationRequest(preset, TestContexts.noise(preset), 42, new BlockPos(0, 0, 2048));
		var reads = new AtomicInteger();
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 1,
			() -> { reads.incrementAndGet(); return 2L << 30; },
			(x, z) -> Math.abs(x) <= 96 && (Math.abs(z) <= 96 || Math.abs(z - 2048) <= 96), new AtomicInteger());
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		assertEquals(Kind.SPAWN_NOT_ON_ISLAND, FluvialPreparationRefusedException.find(failure).kind());
		assertEquals(2, reads.get());
	}

	@Test
	void planningAfterAnOwnershipMissTakesANewBudgetAndRetriesOnlyOnRefusal() {
		var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
		var reads = new AtomicInteger();
		var collector = new AdmissionCollector(() -> 0L, () -> {});
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), 42,
			() -> reads.incrementAndGet() == 1 ? 2L << 30 : 1L, () -> fail("no solve"), collector);
		var scope = preparation.geometryScope(new IslandDomainResolver.Request(42, IslandDomainFingerprint.from(preset),
			0, 0, (x, z, sample) -> {
				boolean land = Math.abs(x) <= 96 && Math.abs(z) <= 96;
				sample.set(land ? 1 : 0, land ? .75F : .25F, .25F, .5F, 0, 0);
			}, () -> false, ignored -> {}));
		var island = assertInstanceOf(CanonicalLandmassResolver.Owned.class, scope.admitted(() -> scope.scope().resolveDetailed(0, 0)));
		assertEquals(1, reads.get());
		assertEquals(0, collector.collections());
		preparation.topology().clear();
		var rule = new LandmassPreparation.Named(FluvialQuality.DRAFT);
		var refused = assertThrows(LandmassPreparation.HeapRefusal.class,
			() -> scope.plan(island.descriptor(), rule, ComputationProfile.STANDARD, true));
		assertEquals(1L, refused.outcome().memory().availableBytes());
		assertEquals(3, reads.get());
		assertEquals(1, collector.collections());
	}

	@Test
	void publicRunningQueryClearsAfterCancellationAndFailure(@TempDir Path directory) throws IOException {
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 1, () -> 256L << 20,
			(x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96, new AtomicInteger());
		var request = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false);
		var cancelled = new AtomicBoolean();
		assertFalse(service.isRunning());
		assertThrows(CancellationException.class, () -> service.prepare(request, cancelled::get, event -> {
			assertTrue(service.isRunning());
			cancelled.set(true);
		}));
		assertTrue(cancelled.get());
		assertFalse(service.isRunning());
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, event -> {
			assertTrue(service.isRunning());
			throw new IllegalStateException("injected progress failure");
		}));
		assertEquals("Fluvial anchor: injected progress failure", failure.getMessage());
		assertNull(FluvialPreparationRefusedException.find(failure));
		assertFalse(service.isRunning());
	}
}
