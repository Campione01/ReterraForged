package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.test.TestDeadlines;

@ExtendWith(TestDeadlines.class)
@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class SparsePagesTest {
	private record Page(int x, int z) {}

	/**
	 * A far view asks from near to far, 8 new pages a round, and between two rounds the 8 pages round the player are read. They were made
	 * first of all, and none of them may ever have to be made again.
	 */
	@ParameterizedTest
	@ValueSource(ints = {1, 8})
	void aWalkThatGoesAwayKeepsThePagesThatAreStillRead(int threads) throws Exception {
		int near = 8, rounds = 200, limit = 3 * near;
		var pages = new SparsePages<Page>(limit);
		var nearMade = new AtomicInteger();
		SparsePages.Factory<Page> nearby = (x, z) -> {
			nearMade.incrementAndGet();
			return new Page(x, z);
		};
		var first = new Page[near];
		for (int x = 0; x < near; x++) first[x] = pages.getOrCreate(x, 0, nearby);
		var barrier = new CyclicBarrier(threads);
		var pool = Executors.newFixedThreadPool(threads);
		try {
			var walks = new ArrayList<Future<?>>();
			for (int t = 0; t < threads; t++) {
				int lane = t;
				walks.add(pool.submit(() -> {
					for (int round = 1; round <= rounds; round++) {
						for (int x = 0; x < near; x++) assertSame(first[x], pages.getOrCreate(x, 0, nearby), "the near page was dropped in round " + round);
						TestDeadlines.await(barrier, 10, TimeUnit.SECONDS);
						for (int x = lane; x < near; x += threads) {
							assertEquals(new Page(x, round), pages.getOrCreate(x, round, Page::new));
							// While the others drop pages and publish new tables.
							assertSame(first[x], pages.get(x, 0));
						}
						TestDeadlines.await(barrier, 10, TimeUnit.SECONDS);
					}
					return null;
				}));
			}
			for (var walk : walks) TestDeadlines.get(walk, 30, TimeUnit.SECONDS);
		} finally {
			pool.shutdownNow();
		}
		assertEquals(near, nearMade.get());
		assertEquals(limit, pages.size());
		for (int x = 0; x < near; x++) {
			assertNotNull(pages.get(x, rounds), "the newest far page");
			assertNull(pages.get(x, 1), "the first far page, which nobody has read since");
		}
	}

	@Test
	void aPinnedPageStaysAndGoesFirstWhenItIsReleasedUnread() {
		var pages = new SparsePages<Page>(3);
		var held = pages.getOrCreate(0, 0, Page::new);
		try (var lease = pages.retain(0, 0, 0, 0)) {
			for (int x = 1; x <= 5; x++) pages.getOrCreate(x, 0, Page::new);
			assertEquals(3, pages.size());
			assertNull(pages.get(3, 0));
		}
		assertSame(held, pages.get(0, 0), "a release within the limit drops nothing");
		pages.getOrCreate(6, 0, Page::new);
		assertSame(held, pages.get(0, 0), "it has just been read");
		assertNull(pages.get(4, 0));
		var lease = pages.retain(0, 0, 0, 0);
		for (int x = 7; x <= 9; x++) pages.getOrCreate(x, 0, Page::new);
		lease.close();
		pages.getOrCreate(10, 0, Page::new);
		assertNull(pages.get(0, 0), "nobody has read it for longest");
	}
}
