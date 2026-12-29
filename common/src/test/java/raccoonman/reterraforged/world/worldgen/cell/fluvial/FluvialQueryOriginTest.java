package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;

import com.sun.management.ThreadMXBean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class FluvialQueryOriginTest {
	private static final String FAR_VIEW = "Far-view terrain query interrupted", ARRIVAL = "Arrival hydrology preparation interrupted";

	@AfterEach
	void theThreadIsLeftAsItWas() {
		assertFalse(Thread.interrupted());
		assertNoOrigin();
	}

	@Test
	void anotherOriginInsideIsRestoredInBothDirections() {
		try (var outer = FluvialQueryOrigin.farView()) {
			assertFarView();
			try (var inner = FluvialQueryOrigin.arrival()) {
				assertArrival();
				try (var third = FluvialQueryOrigin.farView()) {
					assertFarView();
				}
				assertArrival();
			}
			assertFarView();
		}
		assertNoOrigin();
		try (var outer = FluvialQueryOrigin.arrival()) {
			assertArrival();
			try (var inner = FluvialQueryOrigin.farView()) {
				assertFarView();
			}
			assertArrival();
		}
		assertNoOrigin();
	}

	@Test
	void theSameOriginInsideEndsOnlyWithTheOuterOne() {
		for (Supplier<FluvialQueryOrigin.Scope> enter : List.<Supplier<FluvialQueryOrigin.Scope>>of(
				FluvialQueryOrigin::farView, FluvialQueryOrigin::arrival)) {
			try (var outer = enter.get()) {
				boolean farView = FluvialQueryOrigin.isFarView();
				for (int i = 0; i < 2; i++) {
					try (var inner = enter.get()) {
						assertEquals(farView, FluvialQueryOrigin.isFarView());
						assertEquals(!farView, FluvialQueryOrigin.isArrival());
					}
					assertEquals(farView, FluvialQueryOrigin.isFarView());
					assertEquals(!farView, FluvialQueryOrigin.isArrival());
				}
			}
			assertNoOrigin();
		}
	}

	@Test
	void anInterruptedQueryLeavesEveryScope() {
		var farView = assertThrows(CancellationException.class, () -> {
			try (var outer = FluvialQueryOrigin.arrival(); var inner = FluvialQueryOrigin.farView()) {
				FluvialQueryOrigin.checkInterrupted();
				Thread.currentThread().interrupt();
				FluvialQueryOrigin.checkInterrupted();
			}
		});
		assertEquals(FAR_VIEW, farView.getMessage());
		assertNoOrigin();
		// The mark of the interrupt stays for the caller, who asks without an origin.
		assertDoesNotThrow(FluvialQueryOrigin::checkInterrupted);
		var arrival = assertThrows(CancellationException.class, () -> {
			try (var outer = FluvialQueryOrigin.arrival()) {
				try (var inner = FluvialQueryOrigin.farView()) {
					assertFarView();
				}
				FluvialQueryOrigin.checkInterrupted();
			}
		});
		assertEquals(ARRIVAL, arrival.getMessage());
		assertTrue(Thread.interrupted());
	}

	@Test
	void theOriginStaysOnItsThread() throws Exception {
		try (var outer = FluvialQueryOrigin.farView()) {
			var failure = new Throwable[1];
			var other = new Thread(FluvialQueryOriginTest::assertNoOrigin);
			other.setUncaughtExceptionHandler((thread, thrown) -> failure[0] = thrown);
			other.start();
			other.join();
			assertNull(failure[0]);
			assertFarView();
		}
	}

	@Test
	void queriesOfOneThreadShareItsEntry() {
		var threads = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
		assumeTrue(threads != null && threads.isThreadAllocatedMemorySupported() && threads.isThreadAllocatedMemoryEnabled(),
			"requires per-thread allocation counts");
		int queries = 100_000;
		this.ask(1);
		long before = threads.getCurrentThreadAllocatedBytes();
		assertTrue(before > 0);
		this.ask(queries);
		long allocated = threads.getCurrentThreadAllocatedBytes() - before;
		assertTrue(allocated < queries, () -> queries + " queries allocated " + allocated + " bytes");
	}

	private void ask(int queries) {
		for (int i = 0; i < queries; i++) {
			try (var outer = FluvialQueryOrigin.farView(); var inner = FluvialQueryOrigin.farView()) {
				FluvialQueryOrigin.checkInterrupted();
			}
		}
	}

	private static void assertFarView() {
		assertTrue(FluvialQueryOrigin.isFarView());
		assertFalse(FluvialQueryOrigin.isArrival());
	}

	private static void assertArrival() {
		assertTrue(FluvialQueryOrigin.isArrival());
		assertFalse(FluvialQueryOrigin.isFarView());
	}

	private static void assertNoOrigin() {
		assertFalse(FluvialQueryOrigin.isFarView());
		assertFalse(FluvialQueryOrigin.isArrival());
	}
}
