package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Scope;

/**
 * Review A M2/M3: every memory preflight of the preparation path refuses, then takes the shared collection outside the region
 * build lock, reads free heap again and retries once; a genuine shortage is still refused and costs one collection per interval.
 */
class GeodesicAdmissionRetryTest {
	private static final long SEED = 42L, SHORT = 1L << 20, AMPLE = 1L << 30;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void resolveIsAdmittedWhenTheCollectionFreesEnough() {
		var collectionsAtRead = new ArrayList<Long>();
		var watch = new AdmissionWatch();
		var preparation = preparation(() -> {
			long collections = watch.collections();
			collectionsAtRead.add(collections);
			return collections == 0 ? SHORT : AMPLE;
		}, watch);
		assertInstanceOf(LandmassPreparation.Resolved.class, resolve(preparation));
		assertEquals(List.of(0L, 1L), collectionsAtRead, "the original geometry allowance and one fresh reading after collection");
		assertEquals(1, watch.collections());
		assertEquals(List.of(), watch.violations(), "the collection waits until the region build lock is released");
	}

	@Test
	void aGenuineShortageIsRefusedAndCostsOneCollectionPerInterval() {
		var calls = new AtomicInteger();
		var watch = new AdmissionWatch();
		var preparation = preparation(() -> {
			calls.incrementAndGet();
			return SHORT;
		}, watch);
		for (int attempt = 1; attempt <= 3; attempt++) {
			var refused = assertInstanceOf(LandmassPreparation.Refused.class, resolve(preparation));
			assertEquals(LandmassPreparation.FailureKind.NOT_ENOUGH_MEMORY, refused.kind());
			assertEquals(Scope.MACHINE_OR_SESSION, refused.scope());
			assertEquals(SHORT, refused.memory().availableBytes(), "the refusal reports the fresh reading");
			assertEquals(2L * attempt, calls.get(), "one fresh reading per refusal, and no second retry");
		}
		assertEquals(1, watch.collections(), "refusals inside the interval read again without collecting");
		watch.advance(AdmissionCollector.INTERVAL_NANOS);
		assertInstanceOf(LandmassPreparation.Refused.class, resolve(preparation));
		assertEquals(2, watch.collections(), "the next interval collects once more");
		assertEquals(List.of(), watch.violations());
	}

	@Test
	void computeIsAdmittedWhenTheCollectionFreesEnough() {
		var heap = new AtomicLong(AMPLE);
		var reads = new AtomicInteger();
		var watch = new AdmissionWatch();
		var preparation = preparation(() -> {
			reads.incrementAndGet();
			return watch.collections() > 0 ? AMPLE : heap.get();
		}, watch);
		var plan = plan(preparation);
		// Garbage fills the heap until the collection.
		heap.set(SHORT);
		reads.set(0);
		assertInstanceOf(LandmassPreparation.Computed.class, preparation.compute(plan, PreparationWork.fixed(1, 4, () -> false)));
		assertEquals(3, reads.get(), "the first reading, the one after the refusal and the one after the collection");
		assertEquals(1, watch.collections());
		assertEquals(List.of(), watch.violations());
	}

	@Test
	void aGenuineComputeShortageIsRefused() {
		var heap = new AtomicLong(AMPLE);
		var watch = new AdmissionWatch();
		var preparation = preparation(heap::get, watch);
		var plan = plan(preparation);
		heap.set(SHORT);
		var refused = assertInstanceOf(LandmassPreparation.Refused.class, preparation.compute(plan, PreparationWork.fixed(1, 4, () -> false)));
		assertEquals(LandmassPreparation.FailureKind.NOT_ENOUGH_MEMORY, refused.kind());
		assertEquals(Scope.MACHINE_OR_SESSION, refused.scope());
		assertInstanceOf(LandmassPreparation.Refused.class, preparation.compute(plan, PreparationWork.fixed(1, 4, () -> false)));
		assertEquals(1, watch.collections(), "two refused computations inside one interval collect once");
	}

	/**
	 * Review A delta D-G03/D-G04: the computation's first reading covers its initial preflight but not its geometry workspace. The
	 * geometry check, which may run inside the region build lock, only refuses; the computation is tried once more after the
	 * shared collection, outside every named lock.
	 */
	@Test
	void aGeometryRefusalAfterTheInitialPreflightIsTriedOnceMoreAfterTheCollection() {
		var watch = new AdmissionWatch();
		var first = new AtomicLong(1L << 40);
		var reads = new AtomicInteger();
		var preparation = preparation(() -> {
			reads.incrementAndGet();
			return watch.collections() > 0 ? 1L << 40 : first.get();
		}, watch);
		var plan = plan(preparation);
		first.set(plan.initialHeapBytes());
		preparation.geometryWorkspaceForTest(plan.initialHeapBytes());
		reads.set(0);
		assertInstanceOf(LandmassPreparation.Computed.class, preparation.compute(plan, PreparationWork.fixed(1, 4, () -> false)));
		assertEquals(3, reads.get(), "the first attempt's reading, the reading after the collection, the second attempt's reading");
		assertEquals(1, watch.collections());
		assertEquals(List.of(), watch.violations(), "no collection while a named lock is held");
	}

	@Test
	void aLastingGeometryShortageAfterThePreflightIsRefusedWithoutASecondAttempt() {
		var watch = new AdmissionWatch();
		var first = new AtomicLong(1L << 40);
		var reads = new AtomicInteger();
		var preparation = preparation(() -> {
			reads.incrementAndGet();
			return first.get();
		}, watch);
		var plan = plan(preparation);
		first.set(plan.initialHeapBytes());
		preparation.geometryWorkspaceForTest(plan.initialHeapBytes());
		reads.set(0);
		var refused = assertInstanceOf(LandmassPreparation.Refused.class, preparation.compute(plan, PreparationWork.fixed(1, 4, () -> false)));
		assertEquals(LandmassPreparation.FailureKind.NOT_ENOUGH_MEMORY, refused.kind());
		assertEquals(2, reads.get(), "the attempt's reading and one fresh reading after the collection");
		assertEquals(1, watch.collections());
	}

	/**
	 * Review A delta: a computation that ends releases what it was admitted for, so the next refusal may collect once inside the
	 * interval (after the floor) although the reading after the last collection was short.
	 */
	@Test
	void aFinishedComputationLetsTheNextRefusalCollectOnce() {
		var watch = new AdmissionWatch();
		var preparation = preparation(() -> AMPLE, watch);
		var plan = plan(preparation);
		assertEquals(SHORT, watch.collector().reread(() -> SHORT, AMPLE));
		assertEquals(1, watch.collections());
		watch.advance(AdmissionCollector.FLOOR_NANOS);
		assertEquals(SHORT, watch.collector().reread(() -> SHORT, AMPLE));
		assertEquals(1, watch.collections(), "before the computation, live data was short: no collection");
		preparation.geometryWorkspaceForTest(AdmissionCollector.LARGE_RELEASE_BYTES);
		assertInstanceOf(LandmassPreparation.Computed.class, preparation.compute(plan, PreparationWork.fixed(1, 4, () -> false)));
		watch.advance(AdmissionCollector.FLOOR_NANOS);
		watch.collector().reread(() -> SHORT, AMPLE);
		assertEquals(2, watch.collections(), "the finished computation's release lets the next refusal collect");
	}

	private static LandmassPreparation preparation(LongSupplier heap, AdmissionWatch watch) {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, heap, (x, z) -> Math.abs(x) <= 160 && Math.abs(z) <= 160,
			new AtomicInteger(), watch.collector());
		watch.buildLock(preparation.topology());
		return preparation;
	}

	private static LandmassPreparation.Resolution resolve(LandmassPreparation preparation) {
		return preparation.resolve(new BlockPos(0, 0, 0), PreparationWork.fixed(1, 4, () -> false));
	}

	private static LandmassPreparation.Plan plan(LandmassPreparation preparation) {
		var resolved = assertInstanceOf(LandmassPreparation.Resolved.class, resolve(preparation));
		return assertInstanceOf(LandmassPreparation.Plan.class, preparation.plan(resolved.descriptor(), new LandmassPreparation.Named(FluvialQuality.DRAFT)));
	}
}
