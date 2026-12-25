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

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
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
		// Review A M3: the geometry refusal reads the free heap once more, after the shared admission collection, then stands.
		assertEquals(List.of(Stage.DOMAIN, Stage.DOMAIN), reads, "geometry admission refuses before allocating a solve lattice");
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
		assertEquals(List.of(Stage.DOMAIN, Stage.DOMAIN, Stage.DOMAIN, Stage.LATTICE), reads, "an admitted run checks both geometry and lattice heap");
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
