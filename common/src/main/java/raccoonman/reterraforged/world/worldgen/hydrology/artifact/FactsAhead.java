package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.zip.Inflater;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFactsAssembly;

/**
 * Reads the independent pages of {@link AdaptiveSegments} into facts. The calling thread keeps the stream that carries the pages, the
 * workers unpack each page to where its bytes stay and check what has arrived. The facts are those of the single pass. The packed
 * pages and all scratch fit into the grant of the single pass, unless one page and the sections in front of the blocks need more.
 */
final class FactsAhead implements AutoCloseable {
	private static final int PIECE_BYTES = 64 << 10;
	/** The streams of the sections in front of the blocks, which are read at once. */
	private static final int SECTION_BUFFER_BYTES = 64 << 10;

	private final DataInputStream in;
	private final long total;
	private final int pages;
	private final HydrologyParallelism workers;
	private final AdaptiveFactsAssembly assembly;
	private final ArrayDeque<Page> held = new ArrayDeque<>();
	private final List<EarlyJob> checks = new ArrayList<>();
	private final ArrayDeque<EarlyJob> unoffered = new ArrayDeque<>();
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

	private FactsAhead(DataInputStream in, long total, HydrologyParallelism workers, AdaptiveFactsAssembly assembly) {
		this.in = in;
		this.total = total;
		this.pages = (int) Math.ceilDiv(total, AdaptiveSegments.PAGE);
		this.workers = workers;
		this.assembly = assembly;
	}

	static boolean worthwhile(long total, HydrologyParallelism workers) {
		return workers.workers() > 1 && total > AdaptiveSegments.PAGE;
	}

	/** Upper bound of all arrays that are no part of the facts, for any number of workers. The facts have to be worthwhile(). */
	static long bytes(AdaptiveFacts facts, long total) {
		long sections = facts.assemblyBytes(), pieces = (HydrologyWorkers.capacity() + 1) * StoredFormFiles.arrayBytes(PIECE_BYTES);
		// Without blocks the single pass goes on behind the first page, which stays held.
		if (sections == 0) return AdaptiveSegments.pageBytes(total, true) + StoredFormFiles.arrayBytes(AdaptiveSegments.MAX_ENCODED);
		return sections + Math.max(AdaptiveSegments.pageBytes(total, true) - sections,
			StoredFormFiles.arrayBytes(AdaptiveSegments.MAX_ENCODED) + pieces) + SECTION_BUFFER_BYTES;
	}

	/** Takes the first page, which the caller has read. Null when its facts have a version that only the single pass reads. */
	static AdaptiveFacts read(DataInputStream in, long total, byte[] first, HydrologyParallelism workers) throws IOException {
		var head = new Unpacker();
		AdaptiveFactsAssembly assembly;
		try {
			head.inflater.setInput(first);
			AdaptiveSegments.fill(head.inflater, head.piece, AdaptiveFactsAssembly.HEAD_BYTES);
			assembly = AdaptiveFactsAssembly.begin(Arrays.copyOf(head.piece, AdaptiveFactsAssembly.HEAD_BYTES), total);
		} finally {
			head.inflater.end();
		}
		if (assembly == null) return null;
		try (var ahead = new FactsAhead(in, total, workers, assembly)) {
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
		while (this.finding != null) this.find();
		for (EarlyJob check : this.checks) {
			this.offer();
			check.take();
		}
		return this.assembly.finish();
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
			this.unoffered.add(page.job);
			if (page.inOrder) return;
		}
	}

	private void offer() {
		while (!this.unoffered.isEmpty() && (this.unoffered.peek().done() || this.unoffered.peek().offer(this.workers))) {
			this.unoffered.remove();
		}
	}

	private void take() throws IOException {
		Page page = this.held.peek();
		page.job.take();
		this.held.remove();
		this.heldBytes -= page.packedBytes;
		this.arrived = page.from + page.bytes;
		if (this.placedAll) {
			this.find();
			return;
		}
		this.found = this.arrived;
		this.assembly.arrived(this.arrived);
		this.collect();
		this.placedAll = this.assembly.placeable() == this.total;
	}

	/** Has a worker look through what has arrived, one at a time. Until its step is taken the assembly belongs to it. */
	private void find() throws IOException {
		if (this.finding != null) {
			if (!this.finding.done() && this.arrived < this.total) return;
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
			this.unoffered.add(check);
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
