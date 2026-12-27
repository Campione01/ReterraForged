package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions.FloodStage;

/**
 * One ownership is built per region at a time, by a future the others wait for. A build that fails (reviewer mutant R06) must
 * leave no future behind: the next request for the region builds the ownership itself, on the region the failed request flooded.
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class OwnershipBuildFailureTest {
	private static final long SEED = 7L;
	private static final IslandDomainFingerprint FINGERPRINT = new IslandDomainFingerprint("2".repeat(64));
	private static final TerrainSurfaceSampler ISLAND = (x, z, output) -> {
		boolean dry = Math.abs(x) <= 400 && Math.abs(z) <= 400;
		output.set(dry ? 1 : 0, dry ? .75F : .25F, .25F, .5F, 0, 0);
	};

	@Test
	void aWaitingLookupBuildsTheOwnershipWhenTheIdleBuilderLosesAdmission() throws Exception {
		var cache = new CanonicalLandmassResolver.SharedCache(SEED, FINGERPRINT);
		var published = new AtomicBoolean();
		var building = new CountDownLatch(1);
		var waiting = new CountDownLatch(1);
		cache.probeFloods(stage -> {
			if (stage == FloodStage.PUBLISHED) published.set(true);
		});
		var resolver = new CanonicalLandmassResolver();
		var idle = resolver.scope(IslandDomainResolver.Request.create(SEED, FINGERPRINT, 0, 0, ISLAND), cache, bytes -> {
			if (!published.get()) return;
			building.countDown();
			try {
				assertTrue(TestDeadlines.await(waiting, 30, TimeUnit.SECONDS));
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				throw new AssertionError(interrupted);
			}
			throw new CancellationException("idle admission withdrawn");
		});
		var lookup = resolver.scope(new IslandDomainResolver.Request(SEED, FINGERPRINT, 0, 0, ISLAND, () -> {
			// Release the builder only after the waiter has the same future in hand.
			if (waiting.getCount() != 0 && StackWalker.getInstance().walk(frames ->
					frames.anyMatch(frame -> frame.getMethodName().equals("awaitOwnership")))) waiting.countDown();
			return false;
		}, ignored -> {}), cache);
		try (var worker = Executors.newSingleThreadExecutor()) {
			var first = worker.submit(() -> idle.resolveDetailed(0, 0));
			try {
				assertTrue(TestDeadlines.await(building, 30, TimeUnit.SECONDS));
				assertInstanceOf(CanonicalLandmassResolver.Owned.class, lookup.resolveDetailed(0, 0));
				var failure = assertThrows(ExecutionException.class, () -> TestDeadlines.get(first, 30, TimeUnit.SECONDS));
				assertInstanceOf(CancellationException.class, failure.getCause());
			} finally {
				waiting.countDown();
			}
		}
		assertEquals(1, cache.stats().buildCount());
		assertEquals(1, cache.ownerships().size());
	}

	@Test
	void aFailedOwnershipBuildLeavesNoFutureBehindAndTheNextRequestBuildsIt() {
		var cache = new CanonicalLandmassResolver.SharedCache(SEED, FINGERPRINT);
		var failing = new AtomicBoolean();
		// The flood is published: the next thing the first request does is build the region's ownership, which then finds no heap.
		cache.probeFloods(stage -> {
			if (stage == FloodStage.PUBLISHED) failing.set(true);
		});
		var first = new CanonicalLandmassResolver().scope(new IslandDomainResolver.Request(SEED, FINGERPRINT, 0, 0, ISLAND, () -> false, ignored -> {}), cache, bytes -> {
			if (failing.get()) throw new IllegalStateException("no heap for the ownership");
		});
		assertThrows(IllegalStateException.class, () -> first.resolveDetailed(0, 0));
		assertEquals(1, cache.stats().buildCount(), "the region was flooded and published before the ownership failed");
		assertEquals(0, cache.ownerships().size());
		cache.probeFloods(null);

		// A request that waited on a failed build for ever would poll its cancel signal without end: it is stopped then.
		var polls = new AtomicLong();
		var second = new CanonicalLandmassResolver().scope(new IslandDomainResolver.Request(SEED, FINGERPRINT, 0, 0, ISLAND, () -> polls.incrementAndGet() > 20_000_000L,
			ignored -> {}), cache);
		assertInstanceOf(CanonicalLandmassResolver.Owned.class, second.resolveDetailed(0, 0));
		assertEquals(1, cache.stats().buildCount(), "the second request did not flood the region again");
		assertEquals(1, cache.ownerships().size());
	}
}
