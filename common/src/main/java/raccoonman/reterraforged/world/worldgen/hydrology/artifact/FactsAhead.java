package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.zip.Inflater;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFactsAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * Reads the independent pages of {@link AdaptiveSegments} into facts. The calling thread keeps the stream that carries the pages, the
 * workers unpack each page to where its bytes stay and check what has arrived. The facts are those of the single pass. The packed
 * pages and all scratch fit into the grant of the single pass, unless one page and the sections in front of the blocks need more.
 */
final class FactsAhead implements AutoCloseable {
	private static final int PIECE_BYTES = 64 << 10;
	/** The streams of the sections in front of the blocks, which are read at once. */
	private static final int SECTION_BUFFER_BYTES = 64 << 10;
	/** Above it the owner helps with the checks behind which the assembly lets go of unpacked rows. More can lie there while they run. */
	private static final long MAX_PASSING_BYTES = 8L * AdaptiveSegments.PAGE;

	private final DataInputStream in;
	private final long total, passingLimit;
	private final int pages;
	private final HydrologyParallelism workers;
	private final AdaptiveFactsAssembly assembly;
	private final ArrayDeque<Page> held = new ArrayDeque<>();
	private final ArrayDeque<EarlyJob> checks = new ArrayDeque<>();
	private final ArrayDeque<EarlyJob> unofferedPages = new ArrayDeque<>(), unofferedChecks = new ArrayDeque<>();
	private final ConcurrentLinkedQueue<Unpacker> unpackers = new ConcurrentLinkedQueue<>();
	private EarlyJob finding;
	private long heldBytes, room, arrived, found;
	private int read;
	private boolean placedAll;

	private static final class Page {
		final long from;
		final int bytes, packedBytes;
		byte[] packed;
		EarlyJob job;
		boolean inOrder;

		Page(long from, int bytes, byte[] packed) {
			this.from = from;
			this.bytes = bytes;
			this.packed = packed;
			this.packedBytes = packed.length;
		}
	}

	private static final class Unpacker {
		final byte[] piece = new byte[PIECE_BYTES];
		final Inflater inflater = new Inflater();
	}

	private FactsAhead(DataInputStream in, long total, HydrologyParallelism workers, AdaptiveFactsAssembly assembly, long passingLimit) {
		this.passingLimit = passingLimit;
		this.in = in;
		this.total = total;
		this.pages = (int) Math.ceilDiv(total, AdaptiveSegments.PAGE);
		this.workers = workers;
		this.assembly = assembly;
	}

	static boolean worthwhile(long total, HydrologyParallelism workers) {
		return workers.workers() > 1 && total > AdaptiveSegments.PAGE;
	}

	/**
	 * Upper bound of all arrays that are no part of the facts, for any number of workers. The facts have to be worthwhile(). With a
	 * lattice each worker has arrays beside it in which it makes pages of rows, from a quarter of a megabyte on.
	 */
	static long bytes(AdaptiveFacts facts, long total) {
		long sections = facts.assemblyBytes(), pieces = (HydrologyWorkers.capacity() + 1) * StoredFormFiles.arrayBytes(PIECE_BYTES);
		// The single pass goes on behind the first page, which stays held.
		if (sections == 0) return AdaptiveSegments.pageBytes(total, true) + StoredFormFiles.arrayBytes(AdaptiveSegments.MAX_ENCODED);
		return sections + Math.max(AdaptiveSegments.pageBytes(total, true) - sections,
			StoredFormFiles.arrayBytes(AdaptiveSegments.MAX_ENCODED) + pieces) + SECTION_BUFFER_BYTES;
	}

	/**
	 * Takes the first page, which the caller has read. Null when its facts have a version that only the single pass reads. The lattice,
	 * or null, is that of the single pass.
	 */
	static AdaptiveFacts read(DataInputStream in, long total, byte[] first, HydrologyParallelism workers, StoredForm.Header lattice)
		throws IOException {
		var assembly = begin(total, first, lattice);
		return assembly == null ? null : read(in, total, first, workers, assembly, MAX_PASSING_BYTES);
	}

	static AdaptiveFactsAssembly begin(long total, byte[] first, StoredForm.Header lattice) throws IOException {
		var head = new Unpacker();
		try {
			head.inflater.setInput(first);
			AdaptiveSegments.fill(head.inflater, head.piece, AdaptiveFactsAssembly.HEAD_BYTES);
			return AdaptiveFactsAssembly.begin(Arrays.copyOf(head.piece, AdaptiveFactsAssembly.HEAD_BYTES), total, lattice);
		} finally {
			head.inflater.end();
		}
	}

	/** The owner helps with the checks while the assembly holds more bytes of unpacked rows than the limit. */
	static AdaptiveFacts read(DataInputStream in, long total, byte[] first, HydrologyParallelism workers, AdaptiveFactsAssembly assembly,
		long passingLimit) throws IOException {
		try (var ahead = new FactsAhead(in, total, workers, assembly, passingLimit)) {
			ahead.hold(first);
			return ahead.read();
		}
	}

	private AdaptiveFacts read() throws IOException {
		int length = 0;
		while (this.read < this.pages || !this.held.isEmpty()) {
			this.workers.pausePoint();
			this.place();
			this.offer();
			this.letPass();
			if (this.held.isEmpty() || !this.held.peek().job.done()) {
				if (this.read < this.pages && length == 0) length = AdaptiveSegments.readFrame(this.in, this.read, this.bytes(this.read));
				if (length != 0 && (this.held.isEmpty() || this.heldBytes + length <= this.room)) {
					byte[] packed = new byte[length];
					this.in.readFully(packed);
					this.hold(packed);
					length = 0;
					continue;
				}
			}
			this.take();
		}
		while (this.finding != null) this.find(true);
		while (!this.checks.isEmpty()) {
			this.offer();
			this.takeCheck();
		}
		return this.assembly.finish();
	}

	private void letPass() throws IOException {
		while (this.assembly.passingBytes() > this.passingLimit && (this.finding != null || !this.checks.isEmpty())) {
			if (this.checks.isEmpty()) this.find(true);
			else this.takeCheck();
			this.offer();
		}
	}

	private void takeCheck() throws IOException {
		this.checks.peek().take();
		this.checks.remove();
	}

	private int bytes(int page) {
		return (int) Math.min(AdaptiveSegments.PAGE, this.total - (long) page * AdaptiveSegments.PAGE);
	}

	private void hold(byte[] packed) {
		this.held.add(new Page((long) this.read * AdaptiveSegments.PAGE, this.bytes(this.read), packed));
		this.heldBytes += packed.length;
		this.read++;
	}

	/** Lets every held page begin whose bytes have a known place. The first one can always begin: it finds the place as it goes. */
	private void place() {
		if (!this.held.isEmpty() && this.held.peek().inOrder) return; // That page has the assembly to itself until it is taken.
		if (this.finding == null) {
			long pieces = (this.workers.workers() + 1) * StoredFormFiles.arrayBytes(PIECE_BYTES);
			this.room = AdaptiveSegments.pageBytes(this.total, true) - pieces - this.assembly.scratchBytes();
		}
		for (Page page : this.held) {
			if (page.job != null) continue;
			if (!this.placedAll && page.from + page.bytes > this.assembly.placeable()) {
				if (page != this.held.peek()) return;
				page.inOrder = true;
			}
			page.job = EarlyJob.waiting(goesOn -> this.unpack(page));
			this.unofferedPages.add(page.job);
			if (page.inOrder) return;
		}
	}

	/** Checks go first, because they make room for the rows of the next pages. */
	private void offer() {
		while (this.offerFirst(this.unofferedChecks) || this.offerFirst(this.unofferedPages));
	}

	private boolean offerFirst(ArrayDeque<EarlyJob> jobs) {
		EarlyJob first = jobs.peek();
		if (first == null || !first.done() && !first.offer(this.workers)) return false;
		jobs.remove();
		return true;
	}

	private void take() throws IOException {
		Page page = this.held.peek();
		page.job.take();
		this.held.remove();
		this.heldBytes -= page.packedBytes;
		this.arrived = page.from + page.bytes;
		if (this.placedAll) {
			this.find(this.arrived == this.total);
			return;
		}
		this.found = this.arrived;
		this.assembly.arrived(this.arrived);
		this.collect();
		this.placedAll = this.assembly.placeable() == this.total;
	}

	/** Has a worker look through what has arrived, one at a time. Until its step is taken the assembly belongs to it. */
	private void find(boolean wait) throws IOException {
		if (this.finding != null) {
			if (!this.finding.done() && !wait) return;
			this.finding.take();
			this.finding = null;
			this.collect();
		}
		long end = this.arrived;
		if (this.found == end) return;
		this.found = end;
		this.finding = EarlyJob.start(this.workers, goesOn -> this.assembly.arrived(end));
	}

	private void collect() {
		for (AdaptiveFactsAssembly.Step step; (step = this.assembly.nextStep()) != null;) {
			AdaptiveFactsAssembly.Step body = step;
			EarlyJob check = EarlyJob.waiting(goesOn -> body.run());
			this.checks.add(check);
			this.unofferedChecks.add(check);
		}
	}

	private void unpack(Page page) throws IOException {
		Unpacker free = this.unpackers.poll();
		Unpacker unpacker = free == null ? new Unpacker() : free;
		try {
			unpacker.inflater.setInput(page.packed);
			long end = page.from + page.bytes;
			for (long at = page.from; at < end;) {
				int count = (int) Math.min(PIECE_BYTES, end - at);
				AdaptiveSegments.fill(unpacker.inflater, unpacker.piece, count);
				this.assembly.put(at, unpacker.piece, 0, count);
				at += count;
				if (page.inOrder) this.assembly.arrived(at);
			}
			AdaptiveSegments.requireEnd(unpacker.inflater, unpacker.piece);
		} finally {
			page.packed = null;
			unpacker.inflater.reset();
			this.unpackers.add(unpacker);
		}
	}

	@Override public void close() {
		for (Page page : this.held) if (page.job != null) page.job.abandon();
		if (this.finding != null) this.finding.abandon();
		for (EarlyJob check : this.checks) check.abandon();
		for (Unpacker unpacker : this.unpackers) unpacker.inflater.end();
	}
}
