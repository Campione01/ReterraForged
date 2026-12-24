package raccoonman.reterraforged.world.worldgen.structure.locate;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting.Snapshot;

class LocateTickAccountingTest {
	@Test
	void sharesFiveMillisecondsBetweenSeparateEntriesAndRestoresItNextTick() {
		AtomicLong clock = new AtomicLong();
		LocateTickAccounting accounting = new LocateTickAccounting(12, clock::get);
		try (var preparation = accounting.open()) {
			clock.set(3_000_000L);
			assertEquals(2_000_000L, accounting.remainingNanos(clock.get()));
		}
		clock.set(20_000_000L);
		try (var delivery = accounting.open()) {
			clock.set(22_000_000L);
			assertEquals(0L, accounting.remainingNanos(clock.get()));
		}
		accounting.advanceTo(13);
		assertEquals(5_000_000L, accounting.remainingNanos(clock.get()));
	}

	@Test
	void countsTheUnionOfNestedAndOverlappingScopes() {
		AtomicLong clock = new AtomicLong();
		LocateTickAccounting accounting = new LocateTickAccounting(42, clock::get);
		var outer = accounting.open();
		clock.set(10);
		try (var nested = accounting.open()) {
			clock.set(20);
			assertEquals(new Snapshot(42, 20, -1, 0, 20), accounting.snapshot());
		}
		clock.set(25);
		try (var overlapping = accounting.open()) {
			clock.set(30);
			outer.close();
			outer.close();
			clock.set(38);
		}
		clock.set(59);
		try (var separate = accounting.open()) {
			clock.set(62);
		}
		clock.set(99);

		assertEquals(new Snapshot(42, 41, -1, 0, 41), accounting.snapshot());
	}

	@Test
	void preservesCompletedTotalsAndPeakAcrossStartupIdleAndShutdown() {
		AtomicLong clock = new AtomicLong(10);
		LocateTickAccounting accounting = new LocateTickAccounting(0, clock::get);
		try (var startup = accounting.open()) {
			clock.set(25);
		}
		clock.set(30);
		accounting.advanceTo(1);
		assertEquals(new Snapshot(1, 0, 0, 15, 15), accounting.snapshot());

		clock.set(37);
		try (var early = accounting.open()) {
			clock.set(39);
		}
		accounting.advanceTo(1);
		clock.set(55);
		try (var betweenTickTasks = accounting.open()) {
			clock.set(64);
		}
		accounting.advanceTo(2);
		assertEquals(new Snapshot(2, 0, 1, 11, 15), accounting.snapshot());

		accounting.advanceTo(3);
		assertEquals(new Snapshot(3, 0, 2, 0, 15), accounting.snapshot());
		try (var last = accounting.open()) {
			clock.set(83);
		}
		accounting.finish();
		assertEquals(new Snapshot(3, 19, 3, 19, 19), accounting.snapshot());
		accounting.finish();
		clock.set(108);
		assertEquals(new Snapshot(3, 19, 3, 19, 19), accounting.snapshot());
	}

	@Test
	void splitsAnOpenIntervalAtTheTickBoundary() {
		AtomicLong clock = new AtomicLong(100);
		LocateTickAccounting accounting = new LocateTickAccounting(10, clock::get);
		try (var crossing = accounting.open()) {
			clock.set(110);
			accounting.advanceTo(11);
			assertEquals(new Snapshot(11, 0, 10, 10, 10), accounting.snapshot());
			clock.set(123);
		}

		assertEquals(new Snapshot(11, 13, 10, 10, 13), accounting.snapshot());
	}

	@Test
	void keepsSeparateServersIndependent() {
		AtomicLong clock = new AtomicLong();
		LocateTickAccounting first = new LocateTickAccounting(4, clock::get);
		LocateTickAccounting second = new LocateTickAccounting(9, clock::get);
		try (var firstServer = first.open()) {
			clock.set(12);
			try (var secondServer = second.open()) {
				clock.set(15);
			}
			clock.set(29);
		}
		first.advanceTo(5);

		assertEquals(new Snapshot(5, 0, 4, 29, 29), first.snapshot());
		assertEquals(new Snapshot(9, 3, -1, 0, 3), second.snapshot());
	}
}
