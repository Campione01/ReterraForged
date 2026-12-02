package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.Field;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.Limits;

/**
 * Publishing a completed region: its index entries are built outside the build lock (owner/30's 4.1 M nodes took 91 ms under
 * it), and two publications of the same region that overlap in time leave one region in the index.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class GeodesicIndexPublicationTest {
	private static GeodesicLandRegion flooded() {
		return new GeodesicLandRegions().regionAt(0, 0, LandGridTest.TERRAIN, LandGridTest.TERRAIN, () -> false, Limits.PRODUCTION, ignored -> {}, ignored -> {})
			.orElseThrow();
	}

	private static ReentrantLock buildLock(GeodesicLandRegions regions) throws ReflectiveOperationException {
		Field field = GeodesicLandRegions.class.getDeclaredField("buildLock");
		field.setAccessible(true);
		return (ReentrantLock) field.get(regions);
	}

	@Test
	void theIndexEntriesAreBuiltOutsideTheBuildLock() throws Exception {
		var regions = new GeodesicLandRegions();
		var lock = buildLock(regions);
		var heldWhileBuilding = new AtomicBoolean();
		regions.remember(flooded(), () -> false, bytes -> {
			if (lock.isHeldByCurrentThread()) heldWhileBuilding.set(true);
		});
		assertFalse(heldWhileBuilding.get(), "the region's index entries were built under the build lock");
		assertEquals(1, regions.regions().size());
	}

	/**
	 * Review B's oracle, run C: a publication that passed the anchor check, then finds the same region published by another
	 * thread while it builds its entries (an adopted islet beside a flood), answers with that region instead of an overlap.
	 */
	@Test
	void aRegionPublishedWhileTheEntriesAreBuiltIsTheAnswerNotAnOverlap() throws Exception {
		var regions = new GeodesicLandRegions();
		GeodesicLandRegion a = flooded(), b = flooded();
		var bPastAnchor = new java.util.concurrent.CountDownLatch(1);
		var aPublished = new java.util.concurrent.CountDownLatch(1);
		var first = new AtomicBoolean(true);
		ExecutorService pool = Executors.newFixedThreadPool(1);
		try {
			// B's first memory call comes after its anchor check and before it checks its nodes against the index.
			var late = pool.submit(() -> regions.remember(b, () -> false, bytes -> {
				if (!first.getAndSet(false)) return;
				bPastAnchor.countDown();
				try { aPublished.await(10, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
			}));
			bPastAnchor.await(10, TimeUnit.SECONDS);
			var held = regions.remember(a);
			aPublished.countDown();
			assertSame(held, late.get(30, TimeUnit.SECONDS));
			assertEquals(1, regions.regions().size());
		} finally {
			aPublished.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void twoPublicationsOfOneRegionAtOnceLeaveOneRegionInTheIndex() throws Exception {
		var regions = new GeodesicLandRegions();
		GeodesicLandRegion a = flooded(), b = flooded();
		// Both publications have built their entries against the same index before either publishes.
		// They meet at every memory callback; the last one comes when the entries are complete, just before publishing.
		var bothBuilt = new CyclicBarrier(2);
		java.util.function.LongConsumer meet = bytes -> {
			try { bothBuilt.await(30, TimeUnit.SECONDS); } catch (Exception broken) { throw new IllegalStateException(broken); }
		};
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			var first = pool.submit(() -> regions.remember(a, () -> false, meet));
			var second = pool.submit(() -> regions.remember(b, () -> false, meet));
			var held = first.get(30, TimeUnit.SECONDS);
			assertSame(held, second.get(30, TimeUnit.SECONDS), "both publications answer with the one indexed region");
			assertEquals(1, regions.regions().size());
		} finally {
			pool.shutdownNow();
		}
	}
}
