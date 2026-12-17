package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
