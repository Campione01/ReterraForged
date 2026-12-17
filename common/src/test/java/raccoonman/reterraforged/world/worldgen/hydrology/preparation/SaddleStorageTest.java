package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMemoryProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochDrainage;

class SaddleStorageTest {
	private static final int RESIDENT = 1024 * 1024, NODES = RESIDENT + 1;
	private static final int WORDS = 4096 * 5, PAGE = WORDS * Integer.BYTES;

	@Test
	void failedBindingKeepsRefusalAndCancellationAheadOfCleanup(@TempDir Path root) {
		for (boolean interrupt : new boolean[] { false, true }) {
			var refusal = new LandmassPreparation.HeapRefusal("saddles", "", new LandmassPreparation.Budget(NODES),
				PAGE, 0, true);
			var interrupted = new ClosedByInterruptException();
			var calls = new AtomicInteger();
			var scratch = new TerrainScratch(root, ArtifactFingerprint.hashUtf8("recheck"), dir -> {
				if (calls.incrementAndGet() == 1) return 32L << 30;
				if (interrupt) throw interrupted;
				throw refusal;
			});
			var refund = new IllegalStateException("file refund");
			var credits = new AtomicInteger();
			try (var store = new SaddleStorage(scratch, bytes -> {}, bytes -> {
				credits.incrementAndGet();
				throw refund;
			})) {
				var primary = assertThrows(RuntimeException.class, () -> store.bind(NODES));
				if (interrupt) {
					assertTrue(primary instanceof CancellationException);
					assertSame(interrupted, primary.getCause());
				} else {
					assertSame(refusal, primary);
				}
				assertArrayEquals(new Throwable[] { refund }, primary.getSuppressed());
				assertEquals(0, store.reservedBytes());
				assertEquals(0, store.bytes());
			}
			assertEquals(1, credits.get());
		}
	}

	@Test
	void failedFileCloseStillRefundsTheFileAndRemainingRows(@TempDir Path root) throws IOException {
		var directory = new AtomicReference<Path>();
		var scratch = new TerrainScratch(root, ArtifactFingerprint.hashUtf8("close"), dir -> {
			directory.set(dir);
			return 32L << 30;
		});
		var failure = new IllegalStateException("file refund");
		var refunds = new ArrayList<Long>();
		var drained = new AtomicInteger();
		try (var store = new SaddleStorage(scratch, bytes -> {}, bytes -> {
			refunds.add(bytes);
			if (refunds.size() == 1) throw failure;
		}, drained::incrementAndGet)) {
			assertTrue(store.bind(NODES));
			long file = store.bytes();
			store.reserve(PAGE);
			// The lease closes its own channel and checks the attempt path without the account lock.
			Path folder = directory.get();
			UncheckedIOException close;
			if (folder.getFileSystem().getSeparator().equals("\\")) {
				Path attempt;
				try (var files = Files.newDirectoryStream(folder, "*.frames")) {
					attempt = files.iterator().next();
				}
				Files.setAttribute(attempt, "dos:readonly", true);
				try {
					close = assertThrows(UncheckedIOException.class, store::close);
				} finally {
					Files.setAttribute(attempt, "dos:readonly", false);
				}
			} else {
				// A non-directory parent fails the attribute lookup even for a privileged test runner.
				Files.move(folder, folder.resolveSibling("saved-scratch"));
				Files.createFile(folder);
				close = assertThrows(UncheckedIOException.class, store::close);
			}
			assertEquals("Saddle segment close", close.getMessage());
			assertArrayEquals(new Throwable[] { failure }, close.getSuppressed());
			assertEquals(0, store.reservedBytes());
			assertEquals(PAGE, store.bytes());
			assertEquals(0, drained.get());
			store.release(PAGE);
			assertEquals(List.of(file, (long) PAGE), refunds);
			assertEquals(0, store.bytes());
		}
		assertEquals(1, drained.get());
	}

	@Test
	void epochKeepsTheLedgerThroughTheLastRunFileAndRowRefund(@TempDir Path root) {
		var balances = new ArrayList<Long>();
		try (var owner = new EpochWorkspace(scratch(root), NODES, budget -> {}, () -> {}, balances::add)) {
			owner.bind(1);
			var lease = owner.saddleLease();
			long file = owner.live();
			assertTrue(file > 0);
			lease.reserve(PAGE);
			try (var first = lease.openRun(); var last = lease.openRun()) {
				first.write(0, page(1));
				last.write(0, page(2));
				long held = owner.live();
				balances.clear();
				owner.close();
				owner.close();
				assertEquals(held, owner.live());
				assertThrows(IllegalStateException.class, lease::openRun);
				first.close();
				first.close();
				long remaining = owner.live();
				assertTrue(remaining < held && remaining > PAGE + file);
				assertEquals(3L * PAGE, owner.saddleReservation());
				var words = new int[WORDS];
				last.read(0, words);
				assertArrayEquals(page(2), words);
				last.close();
				assertEquals(0, owner.saddleReservation());
				assertEquals(PAGE, owner.live());
				lease.release(PAGE);
				assertEquals(0, owner.live());
			}
		}
		assertTrue(balances.isEmpty(), "late refunds must not reach the retired outer lease");
	}

	@Test
	void failedOwnerCloseAlsoDetachesTheOuterLease(@TempDir Path root) {
		var failure = new CancellationException("cancelled on file refund");
		var balances = new ArrayList<Long>();
		try (var owner = new EpochWorkspace(scratch(root), NODES, budget -> {}, () -> {}, bytes -> {
			balances.add(bytes);
			if (bytes == PAGE) throw failure;
		})) {
			owner.bind(1);
			assertTrue(owner.saddleReservation() > 0);
			var lease = owner.saddleLease();
			lease.reserve(PAGE);
			balances.clear();
			assertSame(failure, assertThrows(CancellationException.class, owner::close));
			assertEquals(0, owner.saddleReservation());
			lease.release(PAGE);
			assertEquals(0, owner.live());
		}
		assertEquals(List.of((long) PAGE), balances);
	}

	@Test
	void lastRunStillClosesTheFileWhenBothRefundsFail(@TempDir Path root) {
		var primary = new IllegalStateException("run refund");
		var secondary = new IllegalStateException("file refund");
		var refunds = new ArrayList<Long>();
		var drained = new AtomicInteger();
		try (var store = new SaddleStorage(scratch(root), bytes -> {}, bytes -> {
			refunds.add(bytes);
			throw refunds.size() == 1 ? primary : secondary;
		}, drained::incrementAndGet)) {
			assertTrue(store.bind(NODES));
			long file = store.bytes();
			try (var run = store.openRun()) {
				long held = store.bytes();
				store.close();
				assertEquals(0, drained.get());
				assertSame(primary, assertThrows(IllegalStateException.class, run::close));
				assertArrayEquals(new Throwable[] { secondary }, primary.getSuppressed());
				assertEquals(List.of(held - file, file), refunds);
				assertEquals(0, store.reservedBytes());
				assertEquals(0, store.bytes());
			}
		}
		assertEquals(2, refunds.size());
		assertEquals(1, drained.get());
	}

	@Test
	void reusingABandSlotPreservesTheIncumbentAndTheResult(@TempDir Path root) {
		var account = new Account();
		try (var store = account.storage(scratch(root))) {
			assertTrue(store.bind(NODES));
			assertEquals(3L * PAGE, store.reservedBytes());
			assertEquals(1024, store.inMemoryPages());
			assertEquals(SaddleStorage.boundedHeapBytes(NODES), store.heapBound(NODES));
			assertEquals(4096, account.live);
			try (var old = store.openRun(); var band = store.openRun(); var result = store.openRun()) {
				var words = page(1);
				old.write(0, words);
				Arrays.fill(words, 0);
				band.write(0, page(2));
				result.write(0, page(3));
				assertThrows(IllegalStateException.class, () -> result.write(1, words));
				assertThrows(IllegalArgumentException.class, () -> old.write(0, words));
				assertThrows(IndexOutOfBoundsException.class, () -> result.read(1, words));
				assertThrows(IllegalArgumentException.class, () -> result.read(0, new int[WORDS - 1]));
				band.close();
				assertThrows(IllegalStateException.class, () -> band.read(0, words));
				try (var replacement = store.openRun()) {
					replacement.write(0, page(4));
					old.read(0, words);
					assertArrayEquals(page(1), words);
					result.read(0, words);
					assertArrayEquals(page(3), words);
					replacement.read(0, words);
					assertArrayEquals(page(4), words);
				}
			}
			assertEquals(4096, account.live);
			assertTrue(store.bind(NODES));
			try (var belt = store.openRun()) {
				belt.write(0, page(5));
				store.close();
				assertEquals(3L * PAGE, store.reservedBytes(), "a borrowed run still owns the file");
				int[] destination = new int[WORDS];
				belt.read(0, destination);
				assertArrayEquals(page(5), destination);
			}
			assertEquals(0, store.reservedBytes());
			assertEquals(5L * PAGE, store.writtenBytes());
			assertEquals(4L * PAGE, store.readBytes());
			assertEquals(account.peak, store.peakBytes());
			assertEquals(0, store.bytes());
		}
		assertEquals(0, account.live);
	}

	@Test
	void aRefusedIndexBlockDoesNotPublishOrConsumeAPage(@TempDir Path root) {
		var account = new Account();
		try (var store = account.storage(scratch(root))) {
			assertTrue(store.bind(RESIDENT + 257 * 1024));
			account.limit = account.live;
			assertSame(account.refusal, assertThrows(IllegalStateException.class, store::openRun));
			assertEquals(4096, store.bytes());
			account.limit = Long.MAX_VALUE;
			try (var run = store.openRun()) {
				var data = page(0);
				for (int i = 0; i < 256; i++) {
					data[0] = i;
					run.write(i, data);
				}
				long held = store.bytes();
				account.limit = held + 32 + 256 * Long.BYTES - 1;
				assertSame(account.refusal, assertThrows(IllegalStateException.class, () -> run.write(256, data)));
				assertEquals(256L * PAGE, store.writtenBytes());
				assertEquals(held, account.live);
				assertEquals(held, store.bytes());
				account.limit++;
				run.write(256, page(256));
				assertEquals(account.limit, store.bytes());
				run.read(256, data);
				assertArrayEquals(page(256), data);
				run.read(255, data);
				assertEquals(255, data[0]);
				run.read(0, data);
				assertEquals(0, data[0]);
			}
		}
		assertEquals(0, account.live);
	}

	@Test
	void failedRecheckReturnsTheWholeSegmentAndKeepsResidentAccounting(@TempDir Path root) {
		var account = new Account();
		var calls = new AtomicInteger();
		long available = TerrainScratch.FREE_FLOOR + 3L * PAGE;
		var scratch = new TerrainScratch(root, ArtifactFingerprint.hashUtf8("failure"),
			dir -> available - (calls.incrementAndGet() == 2 ? 1 : 0));
		try (var store = account.storage(scratch)) {
			assertTrue(store.bind(RESIDENT));
			assertEquals(0, calls.get());
			account.limit = 4095;
			assertSame(account.refusal, assertThrows(IllegalStateException.class, () -> store.bind(NODES)));
			assertEquals(0, calls.get(), "admission must precede opening a file");
			account.limit++;
			assertFalse(store.bind(NODES));
			assertEquals(2, calls.get());
			assertEquals(0, account.live);
			assertEquals(0, store.reservedBytes());
			assertEquals(Integer.MAX_VALUE, store.inMemoryPages());
			assertEquals(EpochDrainage.saddlePeakBytes(NODES, Integer.MAX_VALUE), store.heapBound(NODES));
			assertThrows(IllegalStateException.class, store::openRun);
			store.reserve(121);
			assertEquals(121, account.live);
			store.release(121);
			assertTrue(store.bind(NODES), "the second attempt needs all unspent disk quota");
			assertEquals(4096, account.live);
			assertTrue(store.bind(RESIDENT));
			assertEquals(0, store.reservedBytes());
		}
		assertEquals(0, account.live);
	}

	@Test
	void bootstrapUsesOnlyTheSegmentActuallyBoundToThisEpoch(@TempDir Path root) throws IOException {
		int nodes = 9_604_161;
		long flood = AdaptiveMemoryProjection.floodBytes(nodes);
		var scratch = scratch(root);
		try (var owner = new EpochWorkspace(scratch, nodes, budget -> {}, () -> {}, bytes -> {})) {
			try (var first = scratch.openExact(TerrainScratch.ISLAND_BYTES);
			     var second = scratch.openExact(TerrainScratch.ISLAND_BYTES)) {
				assertNotNull(first);
				assertNotNull(second);
				owner.bind(1);
				assertEquals(0, owner.saddleReservation());
				assertEquals(2_323_254_992L + flood, owner.bootstrap());
			}
			assertEquals(2_323_254_992L + flood, owner.bootstrap(), "free disk is not a held segment");
			owner.bind(1);
			assertEquals(2_053_570_560L, owner.saddleReservation());
			assertEquals(276_130_272L + flood, owner.bootstrap());
		}
	}

	@Test
	void rawBoundsIncludeTheDedicatedProviderOnlyWhenAdmitted() {
		assertEquals(0, SaddleStorage.externalBytes(RESIDENT));
		assertEquals(2_053_570_560L, SaddleStorage.externalBytes(9_604_161));
		assertEquals(1_658_142_720L, SaddleStorage.externalBytes(7_956_745));
		assertEquals(276_130_272L, SaddleStorage.boundedHeapBytes(9_604_161));
		assertEquals(276_064_032L, SaddleStorage.boundedHeapBytes(7_956_745));
		try (var store = new Account().storage(null)) {
			assertFalse(store.bind(9_604_161));
			assertEquals(2_323_254_992L, store.heapBound(9_604_161));
			assertEquals(0, store.bytes());
		}
	}

	private static int[] page(int salt) {
		var words = new int[WORDS];
		for (int i = 0; i < words.length; i++) words[i] = salt * 67 + i;
		words[4] = 0x80000000;
		words[9] = 0x7fc0002a;
		return words;
	}

	private static TerrainScratch scratch(Path root) {
		return new TerrainScratch(root, ArtifactFingerprint.hashUtf8("saddles"), dir -> 32L << 30);
	}

	private static final class Account {
		final IllegalStateException refusal = new IllegalStateException("Saddle grant");
		long live, peak, limit = Long.MAX_VALUE;

		SaddleStorage storage(TerrainScratch scratch) {
			return new SaddleStorage(scratch, bytes -> {
				if (this.live + bytes > this.limit) throw this.refusal;
				this.live += bytes;
				this.peak = Math.max(this.peak, this.live);
			}, bytes -> {
				assertTrue(bytes <= this.live);
				this.live -= bytes;
			});
		}
	}
}
