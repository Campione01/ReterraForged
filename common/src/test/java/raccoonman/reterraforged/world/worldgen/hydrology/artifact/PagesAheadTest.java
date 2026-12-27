package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.NamedArray;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.Vectors;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.LiveWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFactsStreamTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

import static org.junit.jupiter.api.Assertions.*;

/** One worker takes the single pass, 16 take the pages ahead. Bytes, grants, verdicts and failures must be the same. */
class PagesAheadTest {
	private static final int ROWS = AdaptiveSegments.PAGE / 12;
	private static final Vectors VECTORS = new Vectors("c".repeat(RasterContainer.DOMAIN_ID_LENGTH),
		ArtifactFingerprint.hashUtf8("segment-raster"), List.of(new NamedArray("first", new int[] {3, 1, 2})));
	private static final VectorsArtifactSerializer WIRE = new VectorsArtifactSerializer();
	private static HydrologyScheduler scheduler;

	@BeforeAll
	static void open() {
		scheduler = HydrologyScheduler.production(16);
	}

	@AfterAll
	static void close() {
		scheduler.closeAndAwait();
	}

	/** Counts the leaves that a worker accepted. A busy pool accepts none, so that the owner does every step itself. */
	private static class Workers implements HydrologyParallelism {
		private final boolean busy;
		private final AtomicInteger accepted = new AtomicInteger();

		Workers(boolean busy) {
			this.busy = busy;
		}

		@Override public int workers() {
			return 16;
		}

		@Override public void forEach(int from, int to, BooleanSupplier cancelled, RangeTask task) {
			scheduler.forEach(from, to, cancelled, task);
		}

		@Override public boolean tryStart(Runnable leaf) {
			if (this.busy || !scheduler.tryStart(leaf)) return false;
			this.accepted.incrementAndGet();
			return true;
		}
	}

	/** Every step ends on a worker before the owner goes on, so a step that fails has failed there. */
	private static final class Eager extends Workers {
		Eager() {
			super(false);
		}

		@Override public boolean tryStart(Runnable leaf) {
			var ended = new CountDownLatch(1);
			boolean started = super.tryStart(() -> {
				try {
					leaf.run();
				} finally {
					ended.countDown();
				}
			});
			try {
				if (started) ended.await();
			} catch (InterruptedException stopped) {
				throw new AssertionError(stopped);
			}
			return started;
		}
	}

	/** Takes as many bytes as it has room for and then fails. */
	private static final class Limited extends OutputStream {
		private final ByteArrayOutputStream taken = new ByteArrayOutputStream();
		private final int room;

		Limited(int room) {
			this.room = room;
		}

		@Override public void write(int value) throws IOException {
			this.write(new byte[] {(byte) value}, 0, 1);
		}

		@Override public void write(byte[] bytes, int offset, int length) throws IOException {
			int n = Math.min(length, this.room - this.taken.size());
			this.taken.write(bytes, offset, n);
			if (n < length) throw new IOException("No room behind " + this.room);
		}
	}

	private record Outcome(byte[] bytes, boolean different, List<Long> grants, String failure) {
		static Outcome of(AdaptiveFacts expected, byte[] payload, HydrologyParallelism workers) {
			var grants = new ArrayList<Long>();
			var codec = AdaptiveSegments.checking(expected, grants::add, workers);
			byte[] written = null;
			String failure = null;
			try {
				var value = codec.deserialize(payload);
				assertSame(expected, value.facts());
				if (!codec.different()) written = codec.serialize(value);
			} catch (IOException | RuntimeException thrown) {
				failure = thrown + " / " + thrown.getCause();
			}
			return new Outcome(written, codec.different(), grants, failure);
		}

		/** The bytes that a write leaves in an output of this size. */
		static Outcome ofWrite(AdaptiveFacts facts, int room, HydrologyParallelism workers) {
			var grants = new ArrayList<Long>();
			var output = new Limited(room);
			String failure = null;
			try {
				AdaptiveSegments.checking(facts, grants::add, workers).writeTo(new AdaptiveSegments.Value(VECTORS, facts), output);
			} catch (IOException | RuntimeException thrown) {
				failure = named(thrown);
			}
			requireLeft(PagesAhead.class);
			return new Outcome(output.taken.toByteArray(), false, grants, failure);
		}

		void requireEqual(Outcome other, String name) {
			assertEquals(this.failure, other.failure, name);
			assertEquals(this.different, other.different, name);
			assertEquals(this.grants, other.grants, name);
			assertArrayEquals(this.bytes, other.bytes, name);
		}
	}

	/** Two pages without a free byte in the last one. */
	private static AdaptiveFacts twoFullPages() {
		long bytes = 2L * AdaptiveSegments.PAGE;
		var facts = AdaptiveFactsStreamTest.runs(1 + (int) ((bytes - AdaptiveFactsStreamTest.runs(1, 0).encodedBytes()) / 12), 0);
		assertEquals(bytes, facts.encodedBytes());
		return facts;
	}

	private static Outcome both(AdaptiveFacts facts, byte[] payload, String name) {
		var single = Outcome.of(facts, payload, HydrologyParallelism.direct());
		single.requireEqual(Outcome.of(facts, payload, new Workers(false)), name);
		return single;
	}

	@Test
	void anyNumberOfWorkersGivesTheBytesAndGrantsOfTheSinglePass() throws IOException {
		// Two pages. Seven, of which the later ones outgrow a sixth and a third of the shared buffer. A last page of a few bytes.
		for (var facts : List.of(AdaptiveFactsStreamTest.runs(ROWS + 1, 0), AdaptiveFactsStreamTest.runs(ROWS * 5 / 2, ROWS * 9 / 2),
				AdaptiveFactsStreamTest.runs(2 * ROWS, 1), twoFullPages())) {
			var value = new AdaptiveSegments.Value(VECTORS, facts);
			byte[] single = AdaptiveSegments.CURRENT.serialize(value);
			for (boolean busy : new boolean[] {false, true}) {
				var workers = new Workers(busy);
				var grants = new ArrayList<Long>();
				byte[] ahead = AdaptiveSegments.checking(facts, grants::add, workers).serialize(value);
				assertArrayEquals(single, ahead);
				assertEquals(List.of(AdaptiveSegments.actualPageBytes(facts.encodedBytes(), false), 0L), grants);
				assertEquals(busy, workers.accepted.get() == 0);
			}
			var read = both(facts, single, "stored pages");
			assertNull(read.failure());
			assertFalse(read.different());
			assertArrayEquals(single, read.bytes());
		}
	}

	@Test
	void aFailedOutputOrPageStepEndsLikeTheSinglePass() throws IOException {
		int rows = ROWS * 7 / 2;
		var facts = AdaptiveFactsStreamTest.runs(rows, 0);
		byte[] whole = AdaptiveSegments.CURRENT.serialize(new AdaptiveSegments.Value(VECTORS, facts));
		// The frame of a page begins with the two length bytes of its name.
		int second = new String(whole, StandardCharsets.ISO_8859_1).indexOf(AdaptiveSegments.PART + 1) - 2;
		assertTrue(second > 0);
		for (int room : new int[] {second, second + 1000}) {
			var single = Outcome.ofWrite(facts, room, HydrologyParallelism.direct());
			assertNotNull(single.failure());
			assertArrayEquals(Arrays.copyOf(whole, room), single.bytes());
			single.requireEqual(Outcome.ofWrite(facts, room, new Workers(false)), "output fails at " + room);
		}
		// Two broken pages: the pages before the lower one are written, and its failure is the one that is reported.
		for (int run : new int[] {ROWS / 2, ROWS * 5 / 2}) {
			var broken = AdaptiveFactsStreamTest.runs(rows, 0);
			AdaptiveFactsStreamTest.breakAt(broken, run);
			AdaptiveFactsStreamTest.breakAt(broken, ROWS * 13 / 4);
			var single = Outcome.ofWrite(broken, Integer.MAX_VALUE, HydrologyParallelism.direct());
			assertEquals(NullPointerException.class.getName(), single.failure());
			for (var workers : List.of(new Workers(false), new Eager())) {
				single.requireEqual(Outcome.ofWrite(broken, Integer.MAX_VALUE, workers), "step fails at run " + run);
				assertTrue(workers.accepted.get() > 0);
			}
		}
	}

	/** The owner has returned, so no thread may still be in the code of this class. */
	private static void requireLeft(Class<?> type) {
		String name = type.getName();
		for (var thread : Thread.getAllStackTraces().entrySet()) {
			for (var frame : thread.getValue()) {
				assertFalse(frame.getClassName().equals(name) || frame.getClassName().startsWith(name + "$"),
					() -> thread.getKey() + " is still in " + frame);
			}
		}
	}

	/** The JVM drops the text of an implicit exception that a compiled loop throws, so a broken generator counts by its type. */
	private static String named(Exception failure) {
		return failure instanceof NullPointerException ? failure.getClass().getName() : failure + " / " + failure.getCause();
	}

	/** The hash or the failure of the pass over the facts, which stays inside the grant of the pages. */
	private static String digest(AdaptiveFacts facts, HydrologyParallelism workers) throws NoSuchAlgorithmException {
		long room = AdaptiveSegments.actualPageBytes(facts.encodedBytes(), true);
		var payload = new DigestAhead(facts, room, workers);
		assertTrue(payload.bytes() <= room);
		assertEquals(workers.workers() > 1, payload.bytes() > 0);
		var digest = MessageDigest.getInstance("SHA-256");
		try {
			payload.update(facts, digest);
		} catch (IOException | RuntimeException failure) {
			requireLeft(DigestAhead.class);
			return named(failure);
		}
		return HexFormat.of().formatHex(digest.digest());
	}

	@Test
	void theDigestTakesThePiecesOfAnyWorkerInOrder() throws Exception {
		// A short last piece, a full one, and one that cannot be generated.
		var broken = AdaptiveFactsStreamTest.runs(ROWS, ROWS / 2);
		AdaptiveFactsStreamTest.breakAt(broken, ROWS);
		var results = new ArrayList<String>();
		for (var facts : List.of(AdaptiveFactsStreamTest.runs(ROWS, ROWS / 2), twoFullPages(), broken)) {
			String single = digest(facts, HydrologyParallelism.direct());
			var live = new Unsteady();
			for (var workers : List.of(new Workers(false), new Workers(true), new Eager(), new LiveWorkers(scheduler, live))) {
				assertEquals(single, digest(facts, workers));
			}
			assertTrue(live.pauses() > 0, "the owner never waited");
			results.add(single);
		}
		assertEquals(NullPointerException.class.getName(), results.getLast());
		// The first piece fails while workers are still at the next ones.
		AdaptiveFactsStreamTest.breakAt(broken, 0);
		assertEquals(results.getLast(), digest(broken, new Workers(false)));
	}

	/** Changes the allowance at every probe, as a busy game does. A pause (zero) lasts until the owner waits for its end. */
	static final class Unsteady implements LiveWorkers.Allowance {
		private static final int[] ALLOWED = {16, 16, 3, 0, 1, 2, 16, 0, 16};
		private int probes, pauses;

		@Override public synchronized int checkpoint(boolean await) {
			if (await) {
				this.pauses++;
				this.probes++;
			}
			int allowed = ALLOWED[this.probes % ALLOWED.length];
			if (allowed != 0) this.probes++;
			return allowed;
		}

		synchronized int pauses() {
			return this.pauses;
		}
	}

	@Test
	void pausesAndAChangingAllowanceKeepBytesGrantsAndVerdict() throws IOException {
		var facts = AdaptiveFactsStreamTest.runs(ROWS * 7 / 2, 0);
		var value = new AdaptiveSegments.Value(VECTORS, facts);
		byte[] single = AdaptiveSegments.CURRENT.serialize(value);
		var live = new Unsteady();
		var workers = new LiveWorkers(scheduler, live);
		var grants = new ArrayList<Long>();
		assertArrayEquals(single, AdaptiveSegments.checking(facts, grants::add, workers).serialize(value));
		assertEquals(List.of(AdaptiveSegments.actualPageBytes(facts.encodedBytes(), false), 0L), grants);
		Outcome.of(facts, single, HydrologyParallelism.direct()).requireEqual(Outcome.of(facts, single, workers), "read");
		assertTrue(live.pauses() > 0, "the owner never waited");
	}

	@Test
	void theFirstDamagedPageInOrderIsReported() throws IOException {
		var facts = AdaptiveFactsStreamTest.runs(ROWS * 7 / 2, 0);
		byte[] payload = AdaptiveSegments.CURRENT.serialize(new AdaptiveSegments.Value(VECTORS, facts));
		var arrays = WIRE.deserialize(payload).arrays();
		assertEquals(6, arrays.size(), "one named array, the size and four pages");
		var failures = new ArrayList<String>();
		// Index 2 is page 0. Two bad pages in either order: the lower one is reported, whichever is checked first.
		failures.add(refused(facts, with(arrays, 3, page(arrays, 3, 1), 4, broken(page(arrays, 4, 0))), "excess before damage"));
		failures.add(refused(facts, with(arrays, 3, broken(page(arrays, 3, 0)), 4, page(arrays, 4, 1)), "damage before excess"));
		failures.add(refused(facts, with(arrays, 4, page(arrays, 4, -1)), "short page"));
		failures.add(refused(facts, with(arrays, 2, repacked(arrays, 2, 0, 99), 3, broken(page(arrays, 3, 0))), "unknown version"));
		failures.add(refused(facts, with(arrays, 2, broken(repacked(arrays, 2, 0, 99))), "damage before the version"));
		failures.add(refused(facts, with(arrays, 1, new long[] {facts.encodedBytes() + 1}), "larger size"));
		var swapped = new ArrayList<>(arrays);
		java.util.Collections.swap(swapped, 3, 4);
		failures.add(refused(facts, payload(swapped), "swapped pages"));
		// The payload ends inside page 2 while page 1 is damaged.
		byte[] cut = with(arrays, 3, broken(page(arrays, 3, 0)));
		failures.add(refused(facts, Arrays.copyOf(cut, cut.length - ((byte[]) arrays.get(5).values()).length - 100), "truncated behind damage"));
		failures.add(refused(facts, Arrays.copyOf(payload, payload.length - 10), "truncated"));
		assertTrue(failures.stream().distinct().count() >= 5, failures::toString);
	}

	@Test
	void changedContentIsDifferentOnlyWhenAllPagesAreSound() throws IOException {
		var facts = AdaptiveFactsStreamTest.runs(ROWS * 7 / 2, 0);
		var arrays = WIRE.deserialize(AdaptiveSegments.CURRENT.serialize(new AdaptiveSegments.Value(VECTORS, facts))).arrays();
		for (int page : new int[] {2, 4, 5}) {
			var changed = both(facts, with(arrays, page, repacked(arrays, page, 4096, 7)), "changed page " + page);
			assertNull(changed.failure());
			assertTrue(changed.different());
		}
		refused(facts, with(arrays, 2, repacked(arrays, 2, 4096, 7), 5, broken(page(arrays, 5, 0))), "damage behind a change");
		var shorter = AdaptiveFactsStreamTest.runs(ROWS * 7 / 2 - 1, 0);
		var other = both(shorter, payload(arrays), "another length");
		assertNull(other.failure());
		assertTrue(other.different());
	}

	/** Holds the block rows of everySection. */
	private static final StoredForm.Header LATTICE =
		new StoredForm.Header(StoredForm.VERSION, -1024, -1024, 1024, 2400, 2, 63, new ReadParameters());

	private static AdaptiveFacts read(byte[] payload, HydrologyParallelism workers, StoredForm.Header lattice) throws IOException {
		try {
			return AdaptiveSegments.reading(workers, lattice).deserialize(payload).facts();
		} finally {
			requireLeft(FactsAhead.class);
		}
	}

	/** The facts as they are read, or null when they are refused. */
	private static AdaptiveFacts readUnlessRefused(byte[] payload, HydrologyParallelism workers, StoredForm.Header lattice) {
		try {
			return read(payload, workers, lattice);
		} catch (IOException | IllegalArgumentException | ArithmeticException refused) {
			assertNotNull(refused.getMessage());
			return null;
		}
	}

	@Test
	void factsReadOnWorkersAreThoseOfTheSinglePass() throws IOException {
		// The blocks begin in the first page, or behind it so that nobody can place the pages before the corridors are read, or there are none.
		for (var facts : List.of(AdaptiveFactsStreamTest.everySection(3, 600_000), AdaptiveFactsStreamTest.everySection(600_000, 200_000),
				AdaptiveFactsStreamTest.runs(ROWS * 5 / 2, ROWS), AdaptiveFactsStreamTest.withoutBlocks(1_000_000))) {
			byte[] payload = OlderVectors.CODEC.serialize(new AdaptiveSegments.Value(VECTORS, facts));
			assertTrue(facts.encodedBytes() > 2L * AdaptiveSegments.PAGE);
			for (var lattice : new StoredForm.Header[] {null, LATTICE}) {
				var single = read(payload, HydrologyParallelism.direct(), lattice);
				var helped = new Workers(false);
				for (var workers : List.of(helped, new Workers(true), new Eager(), new LiveWorkers(scheduler, new Unsteady()))) {
					var ahead = read(payload, workers, lattice);
					assertArrayEquals(facts.encode(), ahead.encode());
					assertEquals(single.bytes(), ahead.bytes());
					assertEquals(facts.blockFacts().columns().size(), ahead.blockFacts().columns().size());
				}
				assertTrue(helped.accepted.get() > 0);
			}
		}
	}

	@Test
	void damagedFactsAreRefusedOnWorkersToo() throws IOException {
		// One int after the other of the head, the leaves, the sections and two block rows.
		damagedFactsAreRefused(AdaptiveFactsStreamTest.everySection(3, 250_000), 2, 0);
		// And of the head, the leaves and the coast, then of the last corridor, the events and the landforms.
		var facts = AdaptiveFactsStreamTest.withoutBlocks(500_000);
		damagedFactsAreRefused(facts, 2, 0);
		damagedFactsAreRefused(facts, 3, (int) (facts.encodedBytes() - AdaptiveSegments.PAGE & ~3) - 1200);
	}

	/** Changes the ints from this place on in the array of this index, which is a page. */
	private static void damagedFactsAreRefused(AdaptiveFacts facts, int index, int from) throws IOException {
		byte[] payload = OlderVectors.CODEC.serialize(new AdaptiveSegments.Value(VECTORS, facts));
		var arrays = WIRE.deserialize(payload).arrays();
		assertEquals(4, arrays.size(), "one named array, the size and two pages");
		var workers = new Workers(false);
		assertArrayEquals(facts.encode(), read(payload, workers, null).encode());
		for (byte[] damaged : List.of(with(arrays, 3, broken(page(arrays, 3, 0))), with(arrays, 2, page(arrays, 2, 1)),
				with(arrays, 2, repacked(arrays, 2, 0, 99)), with(arrays, 1, new long[] {facts.encodedBytes() + 1}),
				with(arrays, 1, new long[] {facts.encodedBytes() - 1}), Arrays.copyOf(payload, payload.length - 10))) {
			for (var lattice : new StoredForm.Header[] {null, LATTICE}) {
				assertNull(readUnlessRefused(damaged, HydrologyParallelism.direct(), lattice));
				assertNull(readUnlessRefused(damaged, workers, lattice));
			}
		}
		// Some hold a value that may be another one.
		int refused = 0;
		for (int at = from; at < from + 1200; at += 20) {
			byte[] changed = with(arrays, index, repacked(arrays, index, at, -1));
			var single = readUnlessRefused(changed, HydrologyParallelism.direct(), null);
			if (single == null) refused++;
			for (var ahead : Arrays.asList(readUnlessRefused(changed, workers, null), readUnlessRefused(changed, workers, LATTICE))) {
				assertEquals(single == null, ahead == null, "changed at " + at);
				if (single != null) assertArrayEquals(single.encode(), ahead.encode());
			}
		}
		assertTrue(refused > 10, "refused " + refused);
	}

	/** The most bytes of unpacked rows that lie there at the start of a round of the owner, which gets no worker. */
	private static long mostPassing(int rows, long limit) throws IOException {
		var facts = AdaptiveFactsStreamTest.everySection(3, rows);
		var arrays = WIRE.deserialize(OlderVectors.CODEC.serialize(new AdaptiveSegments.Value(VECTORS, facts))).arrays();
		byte[] first = page(arrays, 2, 0);
		var others = new ByteArrayOutputStream();
		for (int page = 1; page < arrays.size() - 2; page++) {
			byte[] packed = page(arrays, 2 + page, 0);
			AdaptiveSegments.writeFrame(new DataOutputStream(others), page, packed, 0, packed.length);
		}
		var assembly = FactsAhead.begin(facts.encodedBytes(), first, LATTICE);
		var most = new AtomicLong();
		var workers = new Workers(true) {
			@Override public void pausePoint() {
				most.accumulateAndGet(assembly.passingBytes(), Math::max);
			}
		};
		var read = FactsAhead.read(new DataInputStream(new ByteArrayInputStream(others.toByteArray())), facts.encodedBytes(), first, workers, assembly, limit);
		assertArrayEquals(facts.encode(), read.encode());
		// The rows have been let go. As many runs of 12 bytes lie behind them, in whole pages that stay.
		assertEquals(12.0 * rows, assembly.passingBytes(), 1 << 19);
		return most.get();
	}

	@Test
	void theOwnerChecksRowsBeforeMoreOfThemThanTheLimitLieThere() throws IOException {
		// One more page arrives before the owner looks again.
		long limited = mostPassing(900_000, AdaptiveSegments.PAGE);
		assertTrue(limited > AdaptiveSegments.PAGE && limited < 5L * AdaptiveSegments.PAGE / 2, limited + " bytes");
		long unlimited = mostPassing(900_000, Long.MAX_VALUE);
		assertTrue(unlimited > 7L * AdaptiveSegments.PAGE / 2, unlimited + " bytes");
	}

	@Test
	void factsWithoutBlockRowsKeepTheirBytes() throws IOException {
		var rows = AdaptiveFactsStreamTest.everySection(3, 5);
		for (var facts : List.of(AdaptiveFacts.EMPTY, AdaptiveFactsStreamTest.runs(ROWS + 1, 0), rows.withoutRows())) {
			var value = new AdaptiveSegments.Value(VECTORS, facts);
			assertArrayEquals(OlderVectors.CODEC.serialize(value), AdaptiveSegments.CURRENT.serialize(value));
		}
		var value = new AdaptiveSegments.Value(VECTORS, rows);
		assertFalse(Arrays.equals(OlderVectors.CODEC.serialize(value), AdaptiveSegments.CURRENT.serialize(value)));
	}

	/** Rows with other facts behind them and without any, in one frame and in several. */
	@Test
	void anyNumberOfWorkersWritesAndReadsTheSameFramesOfRows() throws IOException {
		for (var facts : List.of(AdaptiveFactsStreamTest.rivers(), AdaptiveFactsStreamTest.everySection(3, 600_000), AdaptiveFactsStreamTest.unlike(5))) {
			var value = new AdaptiveSegments.Value(VECTORS, facts);
			byte[] single = AdaptiveSegments.CURRENT.serialize(value), older = OlderVectors.CODEC.serialize(value);
			assertTrue(single.length < older.length);
			for (var workers : List.of(new Workers(false), new Workers(true), new Eager(), new LiveWorkers(scheduler, new Unsteady()))) {
				var grants = new ArrayList<Long>();
				assertArrayEquals(single, AdaptiveSegments.checking(facts, grants::add, workers).serialize(value));
				assertEquals(AdaptiveSegments.actualPageBytes(facts.encodedBytes(), false), Collections.max(grants));
				assertEquals(0L, grants.getLast());
				for (var lattice : new StoredForm.Header[] {null, AdaptiveFactsStreamTest.RIVER_LATTICE}) {
					assertArrayEquals(facts.encode(), read(single, workers, lattice).encode());
				}
			}
			for (byte[] payload : List.of(single, older)) {
				var checked = both(facts, payload, "stored rows");
				assertNull(checked.failure());
				assertArrayEquals(single, checked.bytes());
			}
		}
	}

	@Test
	void aFrameThatNeedsMoreThanItsShareGetsItAlone() throws IOException {
		var facts = AdaptiveFactsStreamTest.unlike(400_000);
		var value = new AdaptiveSegments.Value(VECTORS, facts);
		byte[] single = AdaptiveSegments.CURRENT.serialize(value);
		for (var workers : List.of(new Workers(false), new Workers(true))) {
			var grants = new ArrayList<Long>();
			assertArrayEquals(single, AdaptiveSegments.checking(facts, grants::add, workers).serialize(value));
			long pages = AdaptiveSegments.actualPageBytes(facts.encodedBytes(), false);
			assertTrue(Collections.max(grants) > pages, "no frame above its share");
			// The share comes back behind each such frame.
			assertEquals(pages, grants.get(grants.size() - 2));
			assertEquals(0L, grants.getLast());
			var checked = Outcome.of(facts, single, workers);
			assertNull(checked.failure());
			assertArrayEquals(single, checked.bytes());
			// What is left is granted for the vectors.
			assertEquals(checked.grants().getFirst(), checked.grants().getLast());
			assertArrayEquals(facts.encode(), read(single, workers, AdaptiveFactsStreamTest.RIVER_LATTICE).encode());
		}
	}

	@Test
	void theFirstDamagedFrameOfRowsInOrderIsReported() throws IOException {
		var facts = AdaptiveFactsStreamTest.rivers();
		byte[] payload = AdaptiveSegments.CURRENT.serialize(new AdaptiveSegments.Value(VECTORS, facts));
		var arrays = WIRE.deserialize(payload).arrays();
		int[] counts = (int[]) arrays.get(1).values();
		assertEquals(facts.blockFacts().columns().size(), counts[0]);
		assertTrue(counts[1] > 2 && arrays.size() == 2 + counts[1] + 2, "one named array, the counts, the frames, the size and a page");
		var swapped = new ArrayList<>(arrays);
		Collections.swap(swapped, 2, 3);
		var failures = new ArrayList<String>();
		for (byte[] damaged : List.of(with(arrays, 3, page(arrays, 3, 1), 4, broken(page(arrays, 4, 0))),
				with(arrays, 3, broken(page(arrays, 3, 0)), 4, page(arrays, 4, 1)), with(arrays, 2, page(arrays, 2, -1)), payload(swapped),
				with(arrays, 1, new int[] {counts[0], counts[1] - 1}), with(arrays, 1, new int[] {counts[0], arrays.size()}),
				with(arrays, 1, new int[] {0, counts[1]}), Arrays.copyOf(payload, payload.length / 2))) {
			failures.add(refused(facts, damaged, "damage " + failures.size()));
			for (var lattice : new StoredForm.Header[] {null, AdaptiveFactsStreamTest.RIVER_LATTICE}) {
				assertNull(readUnlessRefused(damaged, HydrologyParallelism.direct(), lattice));
				assertNull(readUnlessRefused(damaged, new Workers(false), lattice));
			}
		}
		assertTrue(failures.stream().distinct().count() >= 5, failures::toString);
		// Sound frames that are not those of the facts.
		byte[] fewer = with(arrays, 1, new int[] {counts[0] - 1, counts[1]});
		assertNull(readUnlessRefused(fewer, new Workers(false), AdaptiveFactsStreamTest.RIVER_LATTICE));
		var others = AdaptiveFactsStreamTest.everySection(2, 200_000);
		for (var other : List.of(both(facts, fewer, "fewer rows"), both(others, payload, "other rows"))) {
			assertNull(other.failure());
			assertTrue(other.different());
		}
	}

	@Test
	void aChangedByteOfTheRowsIsRefusedOrChangesNothing() throws IOException {
		var facts = AdaptiveFactsStreamTest.everySection(2, 40);
		byte[] payload = AdaptiveSegments.CURRENT.serialize(new AdaptiveSegments.Value(VECTORS, facts)), canonical = facts.encode();
		String text = new String(payload, StandardCharsets.ISO_8859_1);
		int start = text.indexOf(RowFrames.COUNTS) - 2, end = text.indexOf(AdaptiveSegments.SIZE);
		assertTrue(start > 0 && end > start);
		var workers = new Workers(false);
		int refused = 0;
		for (int at = start; at < end; at++) {
			for (int bits : new int[] {1, 128, 255}) {
				byte[] damaged = payload.clone();
				damaged[at] ^= (byte) bits;
				var checked = both(facts, damaged, "byte " + at);
				for (var lattice : new StoredForm.Header[] {null, AdaptiveFactsStreamTest.RIVER_LATTICE}) {
					var read = readUnlessRefused(damaged, workers, lattice);
					if (read != null) assertArrayEquals(canonical, read.encode(), "byte " + at);
					assertEquals(read == null, checked.failure() != null || checked.different(), "byte " + at);
				}
				if (checked.failure() != null) refused++;
			}
		}
		assertTrue(refused > 2 * (end - start), refused + " of " + 3 * (end - start) + " refused");
	}

	private static String refused(AdaptiveFacts facts, byte[] payload, String name) {
		var outcome = both(facts, payload, name);
		assertNotNull(outcome.failure(), name);
		return outcome.failure();
	}

	private static byte[] payload(List<NamedArray> arrays) throws IOException {
		return WIRE.serialize(new Vectors(VECTORS.domainId(), VECTORS.rasterFingerprint(), arrays));
	}

	/** Replaces the values of arrays by index. */
	private static byte[] with(List<NamedArray> arrays, Object... replaced) throws IOException {
		var changed = new ArrayList<>(arrays);
		for (int i = 0; i < replaced.length; i += 2) {
			int index = (Integer) replaced[i];
			changed.set(index, new NamedArray(arrays.get(index).name(), replaced[i + 1]));
		}
		return payload(changed);
	}

	private static byte[] page(List<NamedArray> arrays, int index, int longer) {
		byte[] stored = (byte[]) arrays.get(index).values();
		return Arrays.copyOf(stored, stored.length + longer);
	}

	private static byte[] broken(byte[] stored) {
		Arrays.fill(stored, stored.length / 2, stored.length / 2 + 64, (byte) 0xFF);
		return stored;
	}

	/** A sound page with one changed logical int. */
	private static byte[] repacked(List<NamedArray> arrays, int index, int at, int value) {
		byte[] stored = page(arrays, index, 0), plain = new byte[AdaptiveSegments.PAGE];
		var inflater = new Inflater();
		int length;
		try {
			inflater.setInput(stored);
			length = inflater.inflate(plain);
		} catch (java.util.zip.DataFormatException impossible) {
			throw new AssertionError(impossible);
		} finally {
			inflater.end();
		}
		ByteBuffer.wrap(plain).putInt(at, value);
		var deflater = new Deflater(Deflater.BEST_SPEED);
		try {
			deflater.setInput(plain, 0, length);
			deflater.finish();
			var packed = new ByteArrayOutputStream();
			byte[] block = new byte[1 << 16];
			while (!deflater.finished()) packed.write(block, 0, deflater.deflate(block));
			return packed.toByteArray();
		} finally {
			deflater.end();
		}
	}
}
