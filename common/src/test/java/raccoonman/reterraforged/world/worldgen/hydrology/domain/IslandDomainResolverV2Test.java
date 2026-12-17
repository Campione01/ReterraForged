package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;

class IslandDomainResolverV2Test {
	private static final IslandDomainFingerprint FINGERPRINT = new IslandDomainFingerprint("1".repeat(64));

	@Test
	void coarseOnlyPreservesTheEnclosedLandOfTheOriginalAlgorithm() {
		TerrainSurfaceSampler sampler = (x, z, output) ->
			output.set(1.0F, Math.abs(x) <= 600 && Math.abs(z) <= 800 ? 1.0F : 0.0F, 0.25F, 0.5F, 0, 0);
		var request = IslandDomainResolver.Request.create(42, FINGERPRINT, 0, 0, sampler);
		var old = new IslandDomainResolver(new IslandDomainResolver.Config(256, 16, 2, 500_000, 32)).resolve(request);
		var current = new IslandDomainResolver(IslandDomainResolver.Config.production()).resolve(request);

		assertEquals(1, old.algorithmVersion());
		assertEquals(2, current.algorithmVersion());
		assertNotEquals(old.id(), current.id());
		assertEquals(old.seed(), current.seed());
		assertEquals(old.presetFingerprint(), current.presetFingerprint());
		assertEquals(old.canonicalAnchorX(), current.canonicalAnchorX());
		assertEquals(old.canonicalAnchorZ(), current.canonicalAnchorZ());
		assertEquals(old.coarseSpacing(), current.coarseSpacing());
		assertEquals(old.refinementSpacing(), current.refinementSpacing());
		assertEquals(old.oceanGuardCells(), current.oceanGuardCells());
		assertArrayEquals(old.coarseLandMask(), current.coarseLandMask());
		assertEquals(35, current.coarseLandMask().length);
		assertEquals(new HydrologyBounds(-768, -1024, 768, 1024), current.landBounds());
		assertEquals(current.landBounds().expand(512), current.samplingBounds());
		assertTrue(old.coastline().length > 0 && old.outletBoundary().length > 0);
		assertEquals(0, current.coastline().length);
		assertEquals(0, current.outletBoundary().length);
		assertTrue(HydrologyDomainIntegrity.valid(old));
		assertTrue(HydrologyDomainIntegrity.valid(current));
	}

	@Test
	void openLandFailsBeforeTheClassifiedNodeBudget() {
		var samples = new AtomicInteger();
		TerrainSurfaceSampler sampler = (x, z, output) -> {
			samples.incrementAndGet();
			output.set(1, 1, 0.25F, 0.5F, 0, 0);
		};
		var resolver = new IslandDomainResolver(new IslandDomainResolver.Config(256, 16, 2, 500_000, 32, 2048, true, false));
		var failure = assertThrows(DomainNotEnclosedException.class,
			() -> resolver.resolve(IslandDomainResolver.Request.create(42, FINGERPRINT, 0, 0, sampler)));
		assertEquals(0, failure.anchorX());
		assertEquals(0, failure.anchorZ());
		assertTrue(samples.get() > 0 && samples.get() <= 128, "samples=" + samples.get());
		assertTrue(failure.exploredCoarseLand() <= 100);
		assertTrue(Math.max(failure.exploredBounds().width(), failure.exploredBounds().height()) <= 2305);
		System.out.printf("D1 open-land fixture: %d samples, %d coarse land before extent rejection%n",
			samples.get(), failure.exploredCoarseLand());
	}

	@Test
	void cancellationStopsTheCoarseSampler() {
		var samples = new AtomicInteger();
		TerrainSurfaceSampler sampler = (x, z, output) -> {
			samples.incrementAndGet();
			output.set(1, 1, 0.25F, 0.5F, 0, 0);
		};
		var request = new IslandDomainResolver.Request(42, FINGERPRINT, 0, 0, sampler, () -> samples.get() >= 12, progress -> {});
		assertThrows(java.util.concurrent.CancellationException.class,
			() -> new IslandDomainResolver(IslandDomainResolver.Config.production()).resolve(request));
		assertTrue(samples.get() >= 12 && samples.get() <= 16, "samples=" + samples.get());
	}

	@Test
	void dynamicallyScheduledBandsUseSixteenWorkersAndKeepTheSameOutput() {
		int[] single = bands(1, new CountDownLatch(1));
		int[] parallel = bands(16, new CountDownLatch(16));
		assertArrayEquals(single, parallel);
		assertEquals(1003, parallel.length);
		assertArrayEquals(IntStream.range(0, 1003).map(row -> row * row + 3).toArray(), parallel);
	}

	private static int[] bands(int workers, CountDownLatch started) {
		int[] result = new int[1003];
		var taskThreads = ConcurrentHashMap.<Thread>newKeySet();
		try (var scheduler = new HydrologyScheduler(new HydrologyScheduler.Config("D1-bands", 1, workers, 4, 4))) {
			scheduler.forBands(result.length, 8, () -> false, (from, to) -> {
				if (taskThreads.add(Thread.currentThread())) {
					started.countDown();
					try {
						if (!TestDeadlines.await(started, 5, TimeUnit.SECONDS)) throw new IllegalStateException("Not all band workers started");
					} catch (InterruptedException error) {
						Thread.currentThread().interrupt();
						throw new IllegalStateException(error);
					}
				}
				for (int row = from; row < to; row++) result[row] = row * row + 3;
			});
		}
		assertEquals(workers, taskThreads.size());
		return result;
	}
}
